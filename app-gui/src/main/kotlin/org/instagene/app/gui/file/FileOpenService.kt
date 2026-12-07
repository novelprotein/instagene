package org.instagene.app.gui.file

import org.instagene.core.alignment.ChromatogramReader
import org.instagene.core.alignment.ChromatogramRecord
import org.instagene.core.io.GenBank
import org.instagene.core.io.SeqIO
import org.instagene.core.io.SnapGeneImport
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SequenceIdentity
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * A parsed file ready to be applied by the Swing UI.
 *
 * Keeping parsing and routing decisions out of the window makes single-file
 * and batch opening behave identically, and lets all disk work stay off the
 * event-dispatch thread.
 */
sealed interface OpenedFile {
    val file: File

    data class Sequence(override val file: File, val sequence: Seq) : OpenedFile
    data class SequenceRecords(override val file: File, val records: List<Seq>) : OpenedFile
    data class ImportedSequence(override val file: File, val sequence: Seq, val warnings: List<String>) : OpenedFile
    data class Alignment(override val file: File, val sequences: List<Seq>) : OpenedFile
    data class Chromatogram(override val file: File, val record: ChromatogramRecord) : OpenedFile
    data class Gel(override val file: File, val layout: org.instagene.core.analysis.GelLayoutFile) : OpenedFile
    data class Text(override val file: File, val text: String) : OpenedFile
    data class Project(override val file: File) : OpenedFile
    data class System(override val file: File) : OpenedFile
}

/** A file that could not be opened, without aborting the rest of a batch. */
data class FileOpenFailure(val file: File, val message: String)

/** Deterministic summary used by GUI progress reporting and regression tests. */
data class FileOpenBatch(
    val opened: List<OpenedFile>,
    val failures: List<FileOpenFailure>,
    val cancelled: Boolean = false,
) {
    val completed: Int get() = opened.size + failures.size
}

/**
 * Parses supported researcher files and gives a useful conversion-oriented
 * error for unsupported inputs. It has no Swing dependency and never opens a
 * system application itself.
 */
object FileOpenService {

    /** Publishes a complete copy without overwriting any existing directory entry. */
    fun writeGenBankCopy(sequence: Seq, destination: Path) {
        val path = destination.toAbsolutePath().normalize()
        val pending = Files.createTempFile(path.parent, ".instagene-convert-", ".tmp")
        try {
            Files.writeString(pending, GenBank.write(sequence))
            Files.move(pending, path)
        } finally {
            Files.deleteIfExists(pending)
        }
    }

    fun sequenceRecords(opened: OpenedFile): List<Seq> = when (opened) {
        is OpenedFile.Sequence -> listOf(opened.sequence)
        is OpenedFile.SequenceRecords -> opened.records
        is OpenedFile.ImportedSequence -> listOf(opened.sequence)
        else -> emptyList()
    }

    fun locateRecord(
        opened: OpenedFile, index: Int, name: String,
        fingerprint: String? = null, sourceSha256: String? = null,
    ): IndexedValue<Seq>? {
        val records = sequenceRecords(opened)
        val named = records.withIndex().filter { it.value.name == name }
        if (fingerprint == null) return named.singleOrNull()
        val original = records.getOrNull(index)
        if (sourceSha256 != null && original?.metadata?.get("SOURCE_SHA256") == sourceSha256 &&
            original.name == name && SequenceIdentity.recordFingerprint(original) == fingerprint
        ) {
            return IndexedValue(index, original)
        }
        return named.singleOrNull { SequenceIdentity.recordFingerprint(it.value) == fingerprint }
    }

    fun load(file: File): OpenedFile {
        require(file.exists()) { "'${file.path}' no longer exists." }
        if (file.isFile && file.name.endsWith(".instagenegel.json", true)) {
            return OpenedFile.Gel(file, org.instagene.core.analysis.GelLayoutFile.decode(file.readText()))
        }
        if (file.isFile && file.extension.equals("dna", ignoreCase = true)) {
            val imported = try {
                SnapGeneImport.read(file)
            } catch (error: Exception) {
                val detail = error.message ?: "Invalid or truncated SnapGene data."
                throw IllegalArgumentException(
                    "$detail Export the record as GenBank from SnapGene if import fails.",
                    error
                )
            }
            return OpenedFile.ImportedSequence(
                file,
                SequenceIdentity.withSourceFile(imported.sequence, file),
                imported.warnings
            )
        }
        return when (FileTypes.classify(file)) {
            FileType.SEQUENCE -> {
                val sequences = SeqIO.readAll(file)
                require(sequences.isNotEmpty()) { "No sequence found in ${file.name}" }
                val checksum = SequenceIdentity.sourceSha256(file)
                val records =
                    sequences.map { SequenceIdentity.withSourceFile(GenBank.joinParsedAnnotations(it), file, checksum) }
                if (records.size == 1) OpenedFile.Sequence(file, records.single())
                else OpenedFile.SequenceRecords(file, records)
            }
            FileType.ALIGNMENT -> {
                val sequences = runCatching { SeqIO.readAll(file).map { SequenceIdentity.withSourceFile(it, file) } }
                    .getOrElse { error ->
                        if (error.message.orEmpty().contains("different lengths")) {
                            throw IllegalArgumentException(
                                "'${file.name}' is not an aligned file: its rows have different lengths. " +
                                    "Open the records individually and run Alignment, or convert it to aligned FASTA.",
                                error,
                            )
                        }
                        throw error
                    }
                require(sequences.size >= 2) {
                    "'${file.name}' contains one sequence; open it as a sequence instead of an alignment."
                }
                require(sequences.map { it.bases.length }.distinct().size == 1) {
                    "'${file.name}' is not an aligned file: its rows have different lengths. " +
                        "Open the records individually and run Alignment, or convert it to aligned FASTA."
                }
                OpenedFile.Alignment(file, sequences)
            }
            FileType.CHROMATOGRAM -> OpenedFile.Chromatogram(file, readChromatogram(file))
            FileType.TEXT -> OpenedFile.Text(file, file.readText())
            FileType.PROJECT -> OpenedFile.Project(file)
            FileType.IMAGE, FileType.PDF -> OpenedFile.System(file)
            FileType.UNKNOWN -> throw IllegalArgumentException(unsupportedMessage(file))
        }
    }


    /**
     * Opens each distinct existing path independently. One malformed file must
     * never prevent a researcher from opening the remaining selections.
     */
    fun loadAll(
        files: List<File>,
        cancellationRequested: () -> Boolean = { false },
        onResult: (OpenedFile) -> Unit = {},
        onFailure: (FileOpenFailure) -> Unit = {},
    ): FileOpenBatch {
        val opened = mutableListOf<OpenedFile>()
        val failures = mutableListOf<FileOpenFailure>()
        val unique = files.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        for (file in unique) {
            if (cancellationRequested()) return FileOpenBatch(opened, failures, cancelled = true)
            runCatching { load(file) }
                .onSuccess { result -> opened += result; onResult(result) }
                .onFailure { error ->
                    val failure = FileOpenFailure(file, error.message ?: "Unable to open '${file.name}'.")
                    failures += failure
                    onFailure(failure)
                }
        }
        return FileOpenBatch(opened, failures)
    }

    fun unsupportedMessage(file: File): String = buildString {
        append("InstaGene cannot open '${file.name}' as a supported research file.")
        if (file.isDirectory) {
            append(" Select a folder containing .instagene/project.json, or create a new project first.")
        } else {
            append(" Supported sequence inputs include FASTA, GenBank/ApE, GFF3, EMBL/ENA, Swiss-Prot, and Clustal/Stockholm/PHYLIP alignments.")
            if (file.extension.equals("dna", ignoreCase = true)) {
                append(" Try opening this as a SnapGene DNA file. If import fails, export the record as GenBank from SnapGene.")
            }
            append(" For proprietary or legacy formats, configure a converter that emits FASTA, GenBank, EMBL, or GFF3.")
        }
    }

    private fun readChromatogram(file: File): ChromatogramRecord {
        val header = file.inputStream().use { it.readNBytes(4) }
        return when {
            ChromatogramReader.looksLikeAbi(header) -> ChromatogramReader.readAbi(file)
            ChromatogramReader.looksLikeScf(header) -> ChromatogramReader.readScf(file)
            else -> error("'${file.name}' is not a readable ABI/AB1 or SCF chromatogram.")
        }
    }
}
