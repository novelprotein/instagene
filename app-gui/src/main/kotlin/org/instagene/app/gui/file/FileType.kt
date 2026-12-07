package org.instagene.app.gui.file

import org.instagene.core.io.NativeFileAssociations
import org.instagene.core.io.SeqFormat
import org.instagene.core.project.SeqProject
import org.instagene.core.sequence.Alphabet
import java.io.File
import javax.swing.filechooser.FileNameExtensionFilter

/** The kind of file a project node can be, decided by [FileTypes.classify]. */
enum class FileType {
    /** A FASTA/GenBank/bare-bases molecule, opened as a sequence tab. */
    SEQUENCE,

    /** A multi-record, already aligned FASTA-style file. */
    ALIGNMENT,

    /** A plain-text notes file, opened in the in-app text editor. */
    TEXT,

    /** A raster/vector image, opened with the system app. */
    IMAGE,

    /** A PDF, opened with the system app. */
    PDF,

    /** ABI/SCF sequencing data, opened with a chromatogram viewer. */
    CHROMATOGRAM,

    /** A folder containing InstaGene's project manifest. */
    PROJECT,

    /** Binary or unrecognized content, opened with the system app as a last resort. */
    UNKNOWN,
}

/**
 * Classifies a file by extension first, then by content so that `.txt` files
 * holding bare DNA still open as sequences while prose opens as text.
 */
object FileTypes {

    /** Extensions that make a file eligible for the open-file dialog. */
    val sequenceExtensions = NativeFileAssociations.extensions
    private val alignmentExtensions = SeqFormat.entries.filter(SeqFormat::isAlignment).flatMap(SeqFormat::extensions).toSet()
    private val textExtensions = setOf("md", "markdown", "notes", "log")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "svg", "bmp", "webp", "tif", "tiff")
    private val pdfExtensions = setOf("pdf")
    private val chromatogramExtensions = setOf("ab1", "abi", "scf")

    /** The file filter retained for sequence-only callers. */
    fun sequenceFileFilter(): FileNameExtensionFilter =
        FileNameExtensionFilter("Sequence files", *sequenceExtensions.toTypedArray())

    /** Every regular file that the unified File → Open flow can route. */
    val supportedOpenExtensions: Set<String> =
        (sequenceExtensions + alignmentExtensions + chromatogramExtensions + textExtensions + imageExtensions + pdfExtensions + setOf(
            "dna",
            "json"
        )).toSortedSet()

    /** The file filter for the unified open dialog. Directories remain selectable for projects. */
    fun supportedOpenFileFilter(): FileNameExtensionFilter =
        FileNameExtensionFilter("Supported research files", *supportedOpenExtensions.toTypedArray())

    /** The dominant file type of [file], determined from a small sample. */
    fun classify(file: File): FileType {
        if (file.isDirectory) return if (SeqProject.isProjectRoot(file)) FileType.PROJECT else FileType.UNKNOWN
        val ext = file.extension.lowercase()
        when (ext) {
            in alignmentExtensions -> return FileType.ALIGNMENT
            in sequenceExtensions -> return FileType.SEQUENCE
            in textExtensions -> return FileType.TEXT
            in imageExtensions -> return FileType.IMAGE
            in pdfExtensions -> return FileType.PDF
            in chromatogramExtensions -> return FileType.CHROMATOGRAM
        }
        // `.txt` (and anything else unknown) is decided by content: DNA stays a
        // sequence, prose and notes become text, binary goes to the system app.
        return classifyContent(peek(file))
    }

    /** Classifies an already-read text sample; used by the tests and by the tree panel. */
    fun classifyContent(sample: String): FileType {
        val text = sample.takeIf { !it.contains('\u0000') } ?: return FileType.UNKNOWN
        val trimmed = text.trimStart()
        val looksFasta = trimmed.startsWith(">")
        val looksGenbank = trimmed.startsWith("LOCUS")
        val looksGff = trimmed.startsWith("##gff-version")
        val looksEmbl = trimmed.startsWith("ID   ")
        if (looksFasta || looksGenbank || looksGff || looksEmbl) return FileType.SEQUENCE
        val letters = trimmed.filter { it.isLetter() }
        if (letters.isNotEmpty() && letters.all { Alphabet.isNucleotide(it) } && letters.length >= 40) {
            return FileType.SEQUENCE
        }
        return if (trimmed.isNotEmpty()) FileType.TEXT else FileType.UNKNOWN
    }

    /** The first 8 KiB of [file], or an empty string when it cannot be read. */
    private fun peek(file: File): String =
        runCatching { file.inputStream().use { it.readNBytes(8 * 1024).decodeToString() } }.getOrDefault("")
}
