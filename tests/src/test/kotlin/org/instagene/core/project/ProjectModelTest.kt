package org.instagene.core.project

import org.junit.jupiter.api.Assumptions
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/**
 * The engine project model: manifest load/save round-trips, path resolution
 * safety and the open/active/layout bookkeeping.
 */
class ProjectModelTest {

    @Test
    fun projectSearchStopsAtTheDesktopLimitAndCanCancelMidScan() {
        val root = Files.createTempDirectory("instagene-search-limit").toFile()
        try {
            root.resolve("repeated.fa").writeText(">repeat\n" + "A".repeat(1_500))
            val fields = setOf(ProjectSearchField.SEQUENCE)
            assertEquals(1_000, ProjectSearch.search(root, "A", fields, limit = 1_000).size)
            var checkpoints = 0
            assertFailsWith<java.util.concurrent.CancellationException> {
                ProjectSearch.search(root, "A", fields, cancellationRequested = { ++checkpoints > 50 })
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun searchFindsAlignmentRowsAndGelBandSizes() {
        val root = Files.createTempDirectory("instagene-search-artifacts").toFile()
        try {
            root.resolve("reads.afa").writeText(">marker\nAC-G\n>second\nACTG\n")
            val layout = org.instagene.core.analysis.GelLayoutFile(
                agarosePercent = 1.0,
                runMinutes = 30, voltage = 100, buffer = org.instagene.core.analysis.GelBuffer.TAE,
                lanes = listOf(
                    org.instagene.core.analysis.GelLayoutFile.Lane(
                        "Sample",
                        listOf(org.instagene.core.analysis.GelLayoutFile.Band(250, 1.0, 0.3))
                    )
                )
            )
            root.resolve("sample.instagenegel.json").writeText(layout.encode())
            assertEquals(
                "marker",
                ProjectSearch.search(root, "marker", setOf(ProjectSearchField.ALIGNMENT)).single().summary
            )
            assertTrue(
                ProjectSearch.search(root, "250", setOf(ProjectSearchField.GEL)).single().summary.contains("250 bp")
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun groupedSearchKeepsQualifierAndHistoryHitsWhenSequenceResultsAreFull() {
        val root = Files.createTempDirectory("instagene-grouped-search").toFile()
        try {
            val project = SeqProject.create(root).apply { save() }
            val file = root.resolve("record.gb")
            val feature = org.instagene.core.sequence.Feature(
                "Marker", start = 0, end = 2,
                qualifiers = mapOf("product" to listOf("AA"))
            )
            val seq = org.instagene.core.sequence.Seq("record", "AAAAAA", features = listOf(feature))
            file.writeText(org.instagene.core.io.GenBank.write(seq))
            project.saveHistory(EditHistory(entries = listOf(EditEntry(0, EditKind.EDIT, "record.gb", "AA edit"))))
            val groups = ProjectSearch.searchGrouped(root, "AA", 2)
            assertEquals(2, groups[ProjectSearchField.SEQUENCE]?.size)
            assertEquals(1, groups[ProjectSearchField.FEATURE]?.size)
            assertEquals(file.canonicalFile, groups[ProjectSearchField.HISTORY]?.single()?.file?.canonicalFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun projectSearchFindsOverlappingMatchesAcrossRecords() {
        val root = Files.createTempDirectory("instagene-search").toFile()
        try {
            root.resolve("multi.fa").writeText(">first\nAAAA\n>second\nCAAA\n")
            val hits = ProjectSearch.search(root, "AA", setOf(ProjectSearchField.SEQUENCE))
            assertEquals(listOf(0, 0, 0, 1, 1), hits.map { it.recordIndex })
            assertEquals(listOf(0, 1, 2, 1, 2), hits.map { it.position })
            assertEquals(listOf(2, 3, 4, 3, 4), hits.map { it.endExclusive })
            assertEquals(hits.take(2), ProjectSearch.search(root, "AA", setOf(ProjectSearchField.SEQUENCE), limit = 2))
            assertFailsWith<java.util.concurrent.CancellationException> {
                ProjectSearch.search(root, "AA", cancellationRequested = { true })
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun tempRoot(): File {
        val dir = File.createTempFile("instagene-project", "").let {
            it.delete()
            File(it.absolutePath).apply { mkdirs() }
        }
        return dir
    }

    @Test
    fun openOnBareFolderYieldsEmptyManifestAndIsNotYetAProjectRoot() {
        val root = tempRoot()
        val project = SeqProject.open(root)
        assertTrue(project.manifest.openDocs.isEmpty())
        assertNull(project.manifest.activeDoc)
        assertFalse(SeqProject.isProjectRoot(root))
        root.deleteRecursively()
    }

    @Test
    fun savingWritesManifestAndMarksTheFolderAsAProject() {
        val root = tempRoot()
        val plasmid = File(root, "pMini.gb").apply { writeText(">pMini\nACGT\n") }
        val project = SeqProject.open(root)
        project.addDocument(plasmid)
        project.setActive(plasmid)
        project.setLayout(ProjectLayout(activeToolTab = 3, treeSplitRatio = 0.4))
        project.save()

        assertTrue(SeqProject.isProjectRoot(root))
        val manifest = File(root, ".instagene/project.json")
        assertTrue(manifest.isFile)
        assertTrue(manifest.readText().contains("pMini.gb"))
        root.deleteRecursively()
    }

    @Test
    fun reloadRestoresDocsActiveTabAndLayout() {
        val root = tempRoot()
        val a = File(root, "a.fasta").apply { writeText(">a\nAAAA\n") }
        val b = File(root, "b.gb").apply { writeText(">b\nCCCC\n") }
        SeqProject.open(root).apply {
            addDocument(a)
            addDocument(b)
            setActive(b)
            setLayout(ProjectLayout(activeToolTab = 5, treeSplitRatio = 0.35))
            save()
        }

        val reloaded = SeqProject.open(root)
        assertEquals(listOf("a.fasta", "b.gb"), reloaded.manifest.openDocs)
        assertEquals("b.gb", reloaded.manifest.activeDoc)
        assertEquals(5, reloaded.manifest.layout.activeToolTab)
        assertEquals(0.35, reloaded.manifest.layout.treeSplitRatio)
        assertEquals(listOf(a.canonicalFile, b.canonicalFile), reloaded.openDocuments().map { it.canonicalFile })
        assertEquals(b.canonicalFile, reloaded.activeDocument()?.canonicalFile)
        root.deleteRecursively()
    }

    @Test
    fun corruptManifestFallsBackToDefaults() {
        val root = tempRoot()
        val manifest = SeqProject.manifestFile(root)
        manifest.parentFile.mkdirs()
        manifest.writeText("{ this is not valid json [")
        assertTrue(SeqProject.isProjectRoot(root))

        val project = SeqProject.open(root)
        assertTrue(project.manifest.openDocs.isEmpty())
        assertNull(project.manifest.activeDoc)
        root.deleteRecursively()
    }

    @Test
    fun resolvePathRefusesToEscapeTheProject() {
        val root = tempRoot()
        val project = SeqProject.open(root)
        assertNull(project.resolvePath("../outside.fasta"))
        assertNull(project.resolvePath("../../etc/passwd"))
        assertNull(project.resolvePath(""))
        assertEquals(
            File(root, "sub/file.fasta").absoluteFile.normalize(),
            project.resolvePath("sub/file.fasta"),
        )
        root.deleteRecursively()
    }

    @Test
    fun resolvePathRefusesSymlinkEscapes() {
        val root = tempRoot()
        val outside = File.createTempFile("instagene-outside", ".fasta")
        try {
            val link = File(root, "outside-link")
            try {
                Files.createSymbolicLink(link.toPath(), outside.toPath())
            } catch (e: Exception) {
                // Creating symlinks requires Developer Mode or elevated privileges
                // on Windows (and is unsupported on some filesystems), so the
                // escape scenario cannot be staged here.
                Assumptions.abort("symlink creation not permitted on this platform: ${e.message}")
            }
            assertNull(SeqProject.open(root).resolvePath("outside-link"))
        } finally {
            outside.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun missingDocsAreSkippedByAccessors() {
        val root = tempRoot()
        val present = File(root, "here.fasta").apply { writeText(">here\nGG\n") }
        val project = SeqProject.open(root).apply {
            addDocument(present)
            addDocument(File(root, "gone.fasta"))
            setActive(File(root, "gone.fasta"))
        }
        assertEquals(listOf("here.fasta", "gone.fasta"), project.manifest.openDocs)
        assertEquals(listOf(present.canonicalFile), project.openDocuments().map { it.canonicalFile })
        assertNull(project.activeDocument())
        root.deleteRecursively()
    }

    @Test
    fun addDocumentIsIdempotentAndRemoveClearsActive() {
        val root = tempRoot()
        val doc = File(root, "x.fasta").apply { writeText(">x\nT\n") }
        val project = SeqProject.open(root)
        project.addDocument(doc)
        project.addDocument(doc)
        assertEquals(1, project.manifest.openDocs.size)

        project.setActive(doc)
        project.removeDocument(doc)
        assertTrue(project.manifest.openDocs.isEmpty())
        assertNull(project.manifest.activeDoc)
        root.deleteRecursively()
    }

    @Test
    fun setOpenDocumentsReplacesTheSetAndKeepsOnlyInProjectFiles() {
        val root = tempRoot()
        val a = File(root, "a.fasta").apply { writeText(">a\nAA\n") }
        val b = File(root, "b.fasta").apply { writeText(">b\nCC\n") }
        val outside = File.createTempFile("outside", ".fasta")
        val project = SeqProject.open(root).apply {
            addDocument(a)
            setActive(a)
        }

        project.setOpenDocuments(listOf(b, outside, a))
        assertEquals(listOf("b.fasta", "a.fasta"), project.manifest.openDocs)
        assertEquals("a.fasta", project.manifest.activeDoc)

        project.setOpenDocuments(listOf(b))
        assertEquals(listOf("b.fasta"), project.manifest.openDocs)
        assertNull(project.manifest.activeDoc)
        outside.delete()
        root.deleteRecursively()
    }

    @Test
    fun documentsOutsideTheProjectAreRejected() {
        val root = tempRoot()
        val outside = File.createTempFile("outside", ".fasta")
        val project = SeqProject.open(root)
        try {
            assertNull(project.relativePath(outside))
            assertFailsWith<IllegalArgumentException> {
                project.addDocument(outside)
            }
        } finally {
            outside.delete()
            root.deleteRecursively()
        }
    }
}
