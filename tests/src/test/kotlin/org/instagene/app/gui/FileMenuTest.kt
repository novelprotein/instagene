package org.instagene.app.gui

import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.menu.FileMenu
import org.instagene.app.gui.tool.info.InfoPanel
import org.instagene.core.enzyme.Enzymes
import org.instagene.core.io.SeqIO
import org.instagene.core.sequence.Feature
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SequenceIdentity
import org.instagene.core.sequence.Topology
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.TestMethodOrder
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * File I/O for the desktop app: loading and saving must never block the EDT,
 * and must handle large files. Runs headless, exercising the exact same
 * background-thread path the File menu uses.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class FileMenuTest {
    private companion object {
        const val CROWDED_DIGEST_BASES = 1_200_000
    }


    /** Writes a FASTA containing [bases] of deterministic pseudorandom nucleotide data. */
    private fun largeFasta(name: String, bases: Int): File {
        val alphabet = "ACGT"
        // Do not build millions of intermediate strings with chunked()/joinToString():
        // the 70 Mbp regression fixture must exercise file loading, not exhaust
        // the test worker while manufacturing its input.
        val sb = StringBuilder(bases + bases / 60 + name.length + 16)
        sb.append('>').append(name).append("_large\n")
        // Deterministic pseudo-random so the test is reproducible.
        var x = 123456789
        repeat(bases) { index ->
            x = x * 1664525 + 1013904223 and 0xFFFFFFFF.toInt()
            sb.append(alphabet[Math.floorMod(x, 4)])
            if ((index + 1) % 60 == 0) sb.append('\n')
        }
        if (bases % 60 != 0) sb.append('\n')
        val file = Files.createTempFile(name, ".fasta").toFile()
        file.writeText(sb.toString())
        file.deleteOnExit()
        return file
    }

    /** Writes a large FASTA with a known dense EcoRI pattern. */
    private fun crowdedDigestFasta(): File {
        val name = "digest"
        val bases = CROWDED_DIGEST_BASES
        val motif = "GAATTC"
        val body = motif.repeat((bases + motif.length - 1) / motif.length).take(bases)
            .chunked(60)
            .joinToString("\n")
        val file = Files.createTempFile(name, ".fasta").toFile()
        file.writeText(">${name}_large\n$body\n")
        file.deleteOnExit()
        return file
    }

    /** Pumps the EDT until [condition] holds, or [timeoutMs] elapses. */
    private fun awaitEdt(timeoutMs: Long = 60_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (SwingUtilities.isEventDispatchThread()) {
                if (condition()) return true
                Thread.sleep(10)
            } else {
                // Flush queued events (the background thread's invokeLater runs here).
                SwingUtilities.invokeAndWait { }
                if (condition()) return true
                Thread.sleep(10)
            }
        }
        return condition()
    }

    /** Runs [block] on the EDT, rethrowing any exception it raises. */
    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: T? = null
        var error: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        return result ?: throw IllegalStateException("onEdt produced null")
    }

    @Test
    @Order(1)
    fun loadFromFileLoadsALargeFastaAsynchronously() {
        val expected = 5_000_000
        val file = largeFasta("big", expected)
        val doc = SeqDocument(Seq(bases = ""))
        val menu = FileMenu(null, doc)

        menu.loadFromFile(file)

        // The load runs on a worker thread and completes on the EDT; poll for it.
        assertTrue(
            awaitEdt { doc.file == file && doc.seq.length == expected },
            "Large file was not loaded within the timeout (length=${doc.seq.length})",
        )
        assertEquals(expected, doc.seq.length)
        assertEquals(file, doc.file)
        assertFalse(doc.isDirty)
        assertEquals("big_large", doc.seq.name) // the FASTA header, not the filename
    }

    @Test
    @Order(2)
    fun loadFromFileDoesNotBlockTheCallingThread() {
        val expected = 2_000_000
        val file = largeFasta("quick", expected)
        val doc = SeqDocument(Seq(bases = ""))
        val menu = FileMenu(null, doc)

        val start = System.currentTimeMillis()
        menu.loadFromFile(file)
        // Returns immediately: parsing happens on a background thread.
        assertTrue(System.currentTimeMillis() - start < 2_000, "loadFromFile blocked the caller")

        assertTrue(awaitEdt { doc.seq.length == expected })
    }

    /**
     * The genome-labelling scenario: a 70 Mbp FASTA opened through the full panel
     * stack. Every panel listens for the SEQUENCE notification, so this is where a
     * whole-genome scan on the EDT used to wedge the app: the Digest panel
     * recomputed cut counts for all 49 enzymes over the full sequence on the
     * event thread, freezing the window for minutes.
     */
    @Test
    @Order(4)
    fun hugeGenomeLoadsThroughFullPanelStackWithoutFreezingTheEdt() {
        val expected = 70_000_000
        val file = largeFasta("genome", expected)
        val content = onEdt { InstaGeneContent(null) }

        try {
            val start = System.currentTimeMillis()
            FileMenu(null, content.doc).loadFromFile(file)

            assertTrue(
                awaitEdt(180_000) { content.doc.file == file && content.doc.seq.length == expected },
                "70 Mbp genome was not loaded within the timeout (length=${content.doc.seq.length})",
            )
            assertFalse(content.doc.isDirty)
            // Streaming parsing and inexpensive panel refreshes let the load complete
            // in seconds rather than minutes.
            assertTrue(
                System.currentTimeMillis() - start < 60_000,
                "Loading a 70 Mbp genome took too long to apply on the EDT",
            )
        } finally {
            onEdt { content.dispose() }
        }
    }

    /**
     * The Digest panel's per-enzyme cut counts must land on a background thread:
     * completed rows become available before a whole crowded catalog finishes,
     * never blocking the sequence load.
     */
    @Test
    @Order(3)
    fun digestCutCountsArriveAsynchronouslyForACrowdedGenome() {
        val expected = CROWDED_DIGEST_BASES
        val file = crowdedDigestFasta()
        val ecoRi = Enzymes.require("EcoRI")
        val content = onEdt { InstaGeneContent(null) }

        try {
            FileMenu(null, content.doc).loadFromFile(file)
            assertTrue(awaitEdt { content.doc.seq.length == expected })

            assertTrue(
                awaitEdt(30_000) { content.digestPanel.observedCutCounts()?.get(ecoRi)?.let { it > 0 } == true },
                "Async EcoRI cut counts never arrived for the 1.2 Mbp genome",
            )
        } finally {
            onEdt { content.dispose() }
        }
    }

    @Test
    @Order(5)
    fun saveAnnotatedPlasmidToGenBankAndReloadPreservesEverything() {
        val original = Seq(
            name = "pMini",
            bases = "ATGCATGCATGCATGC",
            topology = Topology.CIRCULAR,
            features = listOf(
                Feature("oris", "rep_origin", 0, 4),
                Feature("ampR", "CDS", 4, 16),
            ),
            description = "mini plasmid with a map",
        )
        val file = Files.createTempFile("plasmid", ".gb").toFile()
        file.deleteOnExit()
        val doc = SeqDocument(original)
        val menu = FileMenu(null, doc)

        menu.saveToFile(file)

        assertTrue(
            awaitEdt { doc.file == file && !doc.isDirty },
            "Save via the File menu's background path never completed",
        )
        val savedText = file.readText()
        assertTrue(savedText.contains("LOCUS"))
        assertTrue(savedText.contains("FEATURES"))
        assertTrue(savedText.contains("/label=\"ampR\""))
        // The writer must not inject a synthetic `source` feature row.
        assertFalse(savedText.contains("mol_type"))

        // Reopen through the same background-load path the app uses.
        val reloaded = SeqDocument(Seq(bases = ""))
        val reloadMenu = FileMenu(null, reloaded)
        reloadMenu.loadFromFile(file)
        assertTrue(awaitEdt { reloaded.file == file && reloaded.seq.length == 16 })
        assertEquals(original.name, reloaded.seq.name)
        assertEquals(original.description, reloaded.seq.description)
        assertEquals(original.bases, reloaded.seq.bases)
        assertEquals(Topology.CIRCULAR, reloaded.seq.topology)
        // GenBank supplies the feature name as a label qualifier. The parser
        // preserves that original qualifier in addition to the convenience
        // `name` field used by the UI.
        assertEquals(
            original.features.map { it.copy(qualifiers = mapOf("label" to listOf(it.name))) },
            reloaded.seq.features,
        )
    }

    @Test
    fun fileSaveFlushesTheActiveNameAndLeavesNewerEditsDirty() {
        val file = Files.createTempFile("info-save", ".gb").toFile()
        try {
            val doc = SeqDocument(Seq(name = "old", bases = "TATGCCAA"), file)
            var completed = false
            SwingUtilities.invokeAndWait {
                val panel = InfoPanel(doc)
                val menu = FileMenu(null, doc, onTitleChanged = { completed = true }, commitSequenceEditors = panel::commitPendingEdits)
                panel.nameField.text = "Name entered just before save"
                menu.saveFile()
                doc.mutate("later edit") { it.withTopology(Topology.CIRCULAR) }
            }
            assertTrue(awaitEdt { completed && doc.isDirty })
            val written = SeqIO.read(file)
            assertEquals("Name entered just before save", written.name)
            assertEquals(Topology.LINEAR, written.topology)
            assertEquals("ldseguid=p88RYs41n0NTej4htM1fJAWI1ME", written.metadata[SequenceIdentity.SEGUID_KEY])
            SwingUtilities.invokeAndWait {
                assertTrue(doc.undo())
                assertFalse(doc.isDirty)
            }
        } finally {
            file.delete()
        }
    }
}
