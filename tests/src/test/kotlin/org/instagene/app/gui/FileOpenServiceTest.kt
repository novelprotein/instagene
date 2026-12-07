package org.instagene.app.gui

import org.instagene.app.gui.file.FileOpenService
import org.instagene.app.gui.file.OpenedFile
import org.instagene.core.io.GenBank
import org.instagene.core.project.SeqProject
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.Topology
import java.io.DataOutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FileOpenServiceTest {

    @Test
    fun loadsAllSequenceRecordsInSourceOrder() {
        val root = Files.createTempDirectory("instagene-records").toFile().apply { deleteOnExit() }
        val fasta = root.resolve("records.fa").apply { writeText(">first\nACGT\n>second\nTGCATG\n") }
        val circular = Seq(name = "first", bases = "ACGT", topology = Topology.CIRCULAR)
        val linear = Seq(name = "second", bases = "TGCATG")
        val genBank =
            root.resolve("records.gb").apply { writeText(GenBank.write(circular) + "\n" + GenBank.write(linear)) }

        for (source in listOf(fasta, genBank)) {
            val records = assertIs<OpenedFile.SequenceRecords>(FileOpenService.load(source)).records
            assertEquals(listOf("first", "second"), records.map { it.name })
            assertEquals(listOf("ACGT", "TGCATG"), records.map { it.bases })
            assertEquals(setOf(source.absolutePath), records.map { it.metadata["SOURCE_FILE"] }.toSet())
            assertEquals(1, records.map { it.metadata.getValue("SOURCE_SHA256") }.distinct().size)
            if (source == genBank) assertEquals(Topology.CIRCULAR, records.first().topology)
        }
    }

    @Test
    fun loadsSequencesAndAlignedFastaThroughDistinctRoutes() {
        val root = Files.createTempDirectory("instagene-open").toFile().apply { deleteOnExit() }
        val sequence = root.resolve("vector.fasta").apply { writeText(">vector\nACGTACGT\n") }
        val alignment = root.resolve("reads.afa").apply {
            writeText(">reference\nACGT-\n>read\nACGTA\n")
        }

        val loadedSequence = assertIs<OpenedFile.Sequence>(FileOpenService.load(sequence))
        assertEquals("vector", loadedSequence.sequence.name)
        assertEquals("ACGTACGT", loadedSequence.sequence.bases)
        assertEquals(sequence.absolutePath, loadedSequence.sequence.metadata["SOURCE_FILE"])
        assertTrue(loadedSequence.sequence.metadata["SOURCE_SHA256"].orEmpty().matches(Regex("[0-9a-f]{64}")))

        val loadedAlignment = assertIs<OpenedFile.Alignment>(FileOpenService.load(alignment))
        assertEquals(listOf("reference", "read"), loadedAlignment.sequences.map { it.name })
        assertEquals(listOf("ACGT-", "ACGTA"), loadedAlignment.sequences.map { it.bases })
    }

    @Test
    fun batchContinuesPastUnsupportedFilesAndDeduplicatesPaths() {
        val root = Files.createTempDirectory("instagene-batch").toFile().apply { deleteOnExit() }
        val sequence = root.resolve("good.fa").apply { writeText(">good\nACGT\n") }
        val unsupported = root.resolve("bad.binary").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }

        val batch = FileOpenService.loadAll(listOf(sequence, unsupported, sequence))

        assertEquals(1, batch.opened.size)
        assertEquals(1, batch.failures.size)
        assertEquals(sequence, batch.opened.single().file)
        assertTrue(batch.failures.single().message.contains("cannot open", ignoreCase = true))
    }

    @Test
    fun batchReportsMissingFilesAndPreservesCompletedItemsWhenCancelled() {
        val root = Files.createTempDirectory("instagene-cancel").toFile().apply { deleteOnExit() }
        val first = root.resolve("first.fa").apply { writeText(">first\nACGT\n") }
        val second = root.resolve("second.fa").apply { writeText(">second\nTGCA\n") }
        val missing = root.resolve("missing.fa")
        var cancel = false

        val cancelled = FileOpenService.loadAll(
            listOf(first, second),
            cancellationRequested = { cancel },
            onResult = { cancel = true },
        )
        val missingBatch = FileOpenService.loadAll(listOf(missing))

        assertTrue(cancelled.cancelled)
        assertEquals(listOf(first), cancelled.opened.map { it.file })
        assertEquals(1, missingBatch.failures.size)
        assertTrue(missingBatch.failures.single().message.contains("no longer exists"))
    }

    @Test
    fun loadsAnInstaGeneProjectFolder() {
        val root = Files.createTempDirectory("instagene-project").toFile().apply { deleteOnExit() }
        SeqProject.create(root).save()

        assertIs<OpenedFile.Project>(FileOpenService.load(root))
    }

    @Test
    fun rejectsUnequalAlignmentRowsWithActionableGuidance() {
        val file = Files.createTempFile("instagene-unaligned", ".msa").toFile().apply {
            deleteOnExit()
            writeText(">one\nACGT\n>two\nACGTA\n")
        }

        val error = runCatching { FileOpenService.load(file) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("different lengths"))
        assertTrue(error?.message.orEmpty().contains("run Alignment"))
    }

    @Test
    fun conversionPreservesSourcesAndExistingDestinations() {
        val directory = Files.createTempDirectory("instagene-conversion").toFile()
        try {
            val source = directory.resolve("records.fa").apply { writeText(">first\nACGT\n>second\nTATA\n") }
            val before = source.readBytes()
            val opened = assertIs<OpenedFile.SequenceRecords>(FileOpenService.load(source))
            val result = directory.resolve("selected.gb")
            FileOpenService.writeGenBankCopy(opened.records[1], result.toPath())
            assertEquals("TATA", assertIs<OpenedFile.Sequence>(FileOpenService.load(result)).sequence.bases)
            kotlin.test.assertFailsWith<java.nio.file.FileAlreadyExistsException> {
                FileOpenService.writeGenBankCopy(opened.records[0], result.toPath())
            }
            assertEquals("TATA", assertIs<OpenedFile.Sequence>(FileOpenService.load(result)).sequence.bases)
            kotlin.test.assertContentEquals(before, source.readBytes())
            assertEquals(setOf(source.name, result.name), directory.list().orEmpty().toSet())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun restoredIdentityDistinguishesDuplicateNamesAndRejectsAmbiguousMovedRecords() {
        val file = Files.createTempFile("instagene-duplicates", ".fa").toFile()
        try {
            file.writeText(">duplicate\nAAAA\n>duplicate\nCCCC\n")
            val initial = FileOpenService.load(file)
            val selected = FileOpenService.sequenceRecords(initial)[1]
            val digest = org.instagene.core.sequence.SequenceIdentity.recordFingerprint(selected)
            val sourceHash = selected.metadata["SOURCE_SHA256"]
            assertEquals(null, FileOpenService.locateRecord(initial, 1, "duplicate"))
            file.writeText(">duplicate\nCCCC\n>duplicate\nAAAA\n")
            val reordered = FileOpenService.load(file)
            assertEquals(0, FileOpenService.locateRecord(reordered, 1, "duplicate", digest, sourceHash)?.index)
            file.writeText(">duplicate\nCCCC\n>duplicate\nCCCC\n")
            val ambiguous = FileOpenService.load(file)
            assertEquals(null, FileOpenService.locateRecord(ambiguous, 1, "duplicate", digest, sourceHash))
            val currentHash = FileOpenService.sequenceRecords(ambiguous).first().metadata["SOURCE_SHA256"]
            assertEquals(1, FileOpenService.locateRecord(ambiguous, 1, "duplicate", digest, currentHash)?.index)
        } finally {
            file.delete()
        }
    }

    @Test
    fun linearSnapGeneImportRejectsTruncatedPacketsWithoutChangingTheSource() {
        val file = Files.createTempFile("instagene-linear-snapgene", ".dna").toFile()
        try {
            DataOutputStream(file.outputStream()).use { out ->
                out.writeByte(9)
                out.writeInt(14)
                out.write("SnapGene".encodeToByteArray())
                repeat(3) { out.writeShort(1) }
                out.writeByte(0)
                out.writeInt(5)
                out.writeByte(2)
                out.write("ACGT".encodeToByteArray())
            }
            val loaded = assertIs<OpenedFile.ImportedSequence>(FileOpenService.load(file))
            assertEquals(Topology.LINEAR, loaded.sequence.topology)
            assertEquals(org.instagene.core.sequence.Strandedness.DOUBLE, loaded.sequence.molecule.strandedness)
            file.appendBytes(byteArrayOf(6, 0, 0, 0, 8, 0))
            val truncated = file.readBytes()
            kotlin.test.assertFailsWith<IllegalArgumentException> { FileOpenService.load(file) }
            kotlin.test.assertContentEquals(truncated, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test
    fun importsSyntheticSnapGeneFileWithOriginSpanningFeatureAndWarning() {
        val file = Files.createTempFile("instagene-snapgene", ".dna").toFile().apply {
            deleteOnExit()
        }
        DataOutputStream(file.outputStream()).use { output ->
            fun packet(type: Int, contents: ByteArray) {
                output.writeByte(type)
                output.writeInt(contents.size)
                output.write(contents)
            }
            packet(9, "SnapGene".encodeToByteArray() + byteArrayOf(0, 1, 0, 1, 0, 1))
            packet(0, byteArrayOf(1) + "ACGTACGT".encodeToByteArray())
            packet(
                10,
                """<Features><Feature name="Marker" directionality="2"><Segment range="7-2"/></Feature></Features>""".encodeToByteArray()
            )
            packet(
                5,
                """<Primers><Primer name="Example" sequence="ACGT"><BindingSite location="1-3" boundStrand="1" annealedBases="CGT"/></Primer></Primers>""".encodeToByteArray()
            )
            packet(6, "<Notes><Comments>Fixture notes</Comments><UUID>fixture</UUID></Notes>".encodeToByteArray())
        }

        val loaded = assertIs<OpenedFile.ImportedSequence>(FileOpenService.load(file))
        assertEquals(Topology.CIRCULAR, loaded.sequence.topology)
        assertEquals("ACGTACGT", loaded.sequence.bases)
        assertEquals("Fixture notes", loaded.sequence.description)
        val primer = loaded.sequence.primers.single()
        assertEquals("ACGT", primer.fullSequence)
        assertEquals(1 to 4, primer.bindingStart to primer.bindingEnd)
        val feature = loaded.sequence.features.single()
        assertEquals("Marker", feature.name)
        assertEquals(listOf(0 to 2, 6 to 8), feature.segments.map { it.start to it.end })
        assertTrue(loaded.warnings.any { "notes" in it })
    }
}
