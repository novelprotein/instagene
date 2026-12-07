package org.instagene.app.gui


import org.instagene.app.gui.component.StatusBar
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.document.TextDocument
import org.instagene.app.gui.document.TextEditorView
import org.instagene.app.gui.edit.EditMenu
import org.instagene.app.gui.edit.SequenceEditActions
import org.instagene.app.gui.edit.TextEditActions
import org.instagene.app.gui.enzyme.EnzymeManagerModel
import org.instagene.app.gui.menu.FileMenu
import org.instagene.app.gui.menu.ToolsMenu
import org.instagene.app.gui.menu.ViewMenu
import org.instagene.app.gui.prefs.Prefs
import org.instagene.app.gui.prefs.SavedContext
import org.instagene.app.gui.prefs.SavedItem
import org.instagene.app.gui.prefs.SavedKind
import org.instagene.app.gui.tool.enzyme.DigestPanel
import org.instagene.app.gui.tool.feature.FeaturesPanel
import org.instagene.app.gui.tool.info.InfoPanel
import org.instagene.app.gui.tool.library.LibraryPanel
import org.instagene.app.gui.tool.map.PlasmidMapPanel
import org.instagene.app.gui.tool.primer.PrimersPanel
import org.instagene.app.gui.tool.sequence.SequenceInteraction
import org.instagene.app.gui.tool.sequence.SequenceObject
import org.instagene.app.gui.tool.sequence.SequenceView
import org.instagene.core.TestSequenceFixtures
import org.instagene.core.enzyme.Enzymes
import org.instagene.core.sequence.*
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.swing.*
import kotlin.test.*

/**
 * Headless Swing smoke tests: construct UI on the EDT, exercise model-driven
 * editor APIs, and paint panels into an off-screen buffer.
 */
class GuiSmokeTest {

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
        return result ?: fail("EDT block returned null")
    }

    private fun paintComponent(component: java.awt.Component, width: Int = 800, height: Int = 600) {
        component.setSize(width, height)
        component.doLayout()
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            component.paint(g)
        } finally {
            g.dispose()
        }
    }

    private fun <T : java.awt.Component> descendants(root: java.awt.Component, type: Class<T>): List<T> {
        val found = ArrayList<T>()
        fun visit(component: java.awt.Component) {
            if (type.isInstance(component)) found += type.cast(component)
            if (component is Container) component.components.forEach(::visit)
        }
        visit(root)
        return found
    }

    /** Pumps the EDT until the digest panel's cut-count scan has landed. */
    private fun awaitDigestCounts(panel: DigestPanel) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            var ready = false
            SwingUtilities.invokeAndWait { ready = panel.computedCutCounts() != null }
            if (ready) return
            Thread.sleep(10)
        }
        fail("digest cut counts never became available")
    }

    @Test
    fun sequenceViewInsertDeleteAndStatus() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGT"))
            val view = SequenceView(doc)
            view.insertBases("tt")
            assertEquals("TTACGTACGT", doc.seq.bases)
            assertTrue(doc.isDirty)

            doc.select(0, 2)
            view.deleteSelection()
            assertEquals("ACGTACGT", doc.seq.bases)

            val status = view.statusText()
            assertTrue(status.contains("8"))
            assertTrue(status.contains("dna", ignoreCase = true) || status.contains("DNA") || status.contains("bp"))

            paintComponent(view, 900, 400)
        }
    }

    @Test
    fun sequenceSelectionAndCutSiteLabelsExplainWhatIsSelected() {
        onEdt {
            val doc = SeqDocument(Seq(name = "label-test", bases = "GAATTCGAATTC"))
            val view = SequenceView(doc)
            doc.setMappedEnzymes(listOf(Enzymes.require("EcoRI")))
            doc.select(0, 6)

            assertTrue(view.statusText().contains("Selected range 1–6 (6 bp"))
            paintComponent(view, 900, 400)
            assertTrue(view.cutSiteLabelsForTest().contains("EcoRI"), "selected enzyme label should remain visible")
        }
    }

    @Test
    fun enzymePanelsIdentifySearchAndWholeSequenceScope() {
        onEdt {
            val doc = SeqDocument(Seq(name = "enzyme-label-test", bases = "GAATTCGAATTC"))
            val prefs = Prefs().also { it.update { current -> current.copy(digestCuttersOnly = false) } }
            val digest = DigestPanel(doc, { _: Seq -> }, { _, _ -> }, prefs)
            val enzyme = Enzymes.require("EcoRI")

            assertTrue(digest.scopeTextForTest().contains("Scope: whole sequence (12 bp)"))
            assertTrue(descendants(digest, JLabel::class.java).any { it.text == "Find enzyme" })
            val filter = descendants(digest, JTextField::class.java).single()
            assertTrue(filter.toolTipText.contains("recognition site"))

            digest.selectEnzymeInTable(enzyme)
            assertTrue(descendants(digest, JLabel::class.java).any { it.text.startsWith("Matches for EcoRI (2)") })

            doc.select(6, 12)
            assertTrue(digest.scopeTextForTest().contains("selected range 7–12 (6 bp; context only)"))

            digest.dispose()

            val content = InstaGeneContent(null, prefs = Prefs())
            try {
                content.openSequence(Seq(name = "analysis-label-test", bases = "GAATTCGAATTC"))
                content.analysisPanel.selectTool("Enzymes")
                assertEquals("Enzyme Reports", content.analysisPanel.selectedTool())
                assertTrue(descendants(content.analysisPanel, JLabel::class.java).any {
                    it.text.startsWith("Analysis target: whole sequence (12 bp)")
                })
                content.activeDocument.select(6, 12)
                assertTrue(descendants(content.analysisPanel, JLabel::class.java).any {
                    it.text.contains("selected range 7–12 (6 bp; context only)")
                })
            } finally {
                content.dispose()
            }
        }
    }

    @Test
    fun sequenceFeatureLabelClickSelectsFeatureAsObject() {
        onEdt {
            val feature = Feature("promoter", "promoter", 4, 20)
            val doc = SeqDocument(Seq(bases = "ACGT".repeat(20), features = listOf(feature)))
            val view = SequenceView(doc)
            paintComponent(view, 900, 400)
            val hit = view.featureLabelHitCenterForTest(feature.name)

            assertTrue(hit != null, "expected painted sequence feature label hit target")
            view.dispatchEvent(
                MouseEvent(view, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, hit.first, hit.second, 1, false, MouseEvent.BUTTON1)
            )

            assertEquals(feature, view.selectedFeature, "label click should select feature as object")
            assertFalse(doc.hasSelection, "label click should not text-select bases")
        }
    }

    @Test
    fun sequenceFeatureBarClickInspectsObjectAndExplicitActionSelectsBases() {
        onEdt {
            val feature = Feature("promoter", "promoter", 4, 20)
            val doc = SeqDocument(Seq(bases = "ACGT".repeat(20), features = listOf(feature)))
            val interaction = SequenceInteraction(doc)
            val view = SequenceView(doc).apply { this.interaction = interaction }
            paintComponent(view, 900, 400)
            val hit = view.featureBarHitCenterForTest(feature.name)

            assertTrue(hit != null, "expected painted sequence feature bar hit target")
            view.dispatchEvent(
                MouseEvent(view, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, hit.first, hit.second, 1, false, MouseEvent.BUTTON1)
            )

            assertFalse(doc.hasSelection, "bar click should inspect the object without selecting bases")
            assertEquals(SequenceObject.Annotation(feature), interaction.selected)
            assertEquals(feature, view.selectedFeature)
            interaction.selectBases()
            assertEquals(feature.start, doc.selectionStart)
            assertEquals(feature.end, doc.selectionEnd)
            view.dispose()
            interaction.dispose()
        }
    }

    @Test
    fun digestAndPlasmidPanelsConstructAndPaint() {
        onEdt {
            val doc = SeqDocument(TestSequenceFixtures.restrictionBackbone)
            val digest = DigestPanel(doc, onExtractFragment = {}, onReveal = { _, _ -> })
            val map = PlasmidMapPanel(doc)
            doc.setMappedEnzymes(listOf(Enzymes.require("EcoRI")))

            paintComponent(digest, 700, 400)
            paintComponent(map, 500, 500)
            assertNotNull(digest)
            assertNotNull(map)
        }
    }

    @Test
    fun statusBarAndMenusConstruct() {
        onEdt {
            val doc = SeqDocument(TestSequenceFixtures.sourceGfpCds)
            val view = SequenceView(doc)
            val digest = DigestPanel(doc, {}, { _, _ -> })

            val status = StatusBar(doc, view)
            assertNotNull(status)

            val fileMenu: JMenu = FileMenu(null, doc).create()
            assertEquals("File", fileMenu.text)
            assertTrue(fileMenu.itemCount > 0)

            val editMenu = EditMenu(null, doc, SequenceEditActions(view, doc)).create()
            assertEquals("Edit", editMenu.text)

            val viewMenu = ViewMenu(doc, view).create()
            assertEquals("View", viewMenu.text)

            val toolsMenu = ToolsMenu(doc, digest).create()
            assertEquals("Tools", toolsMenu.text)

            // The actions live in the menus now (no toolbar); clicking an item
            // still drives the model.
            val undoItem = menuItem(editMenu, "Undo")
            assertFalse(undoItem.isEnabled)
            menuItem(editMenu, "Select All").doClick()
            assertTrue(doc.hasSelection)
            assertEquals(doc.seq.length, doc.selectionEnd)
            doc.mutate("insert 1 base") { it.insertAt(0, "A") }
            assertTrue(undoItem.isEnabled)
            assertEquals("Undo insert 1 base", undoItem.text)
            assertTrue(menuItem(editMenu, "Copy").isEnabled)
        }
    }

    @Test
    fun proteinSelectionCannotBeSavedToTheNucleotideLibrary() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "MEEP", kind = SeqKind.PROTEIN))
            val view = SequenceView(doc)
            val prefs = Prefs()
            val editMenu = EditMenu(null, doc, SequenceEditActions(view, doc), prefs).create()

            doc.selectAll()
            val saveSelection = menuItem(editMenu, "Save Selection to Library...")
            assertFalse(saveSelection.isEnabled)
            saveSelection.doClick()
            assertTrue(prefs.value.library.isEmpty())
        }
    }

    @Test
    fun textEditMenuDrivesTheTextEditor() {
        onEdt {
            val doc = TextDocument("hello")
            val view = TextEditorView(doc)
            val actions = TextEditActions(view)
            val editMenu = EditMenu(null, doc, actions).create()

            val undoItem = menuItem(editMenu, "Undo")
            assertFalse(undoItem.isEnabled)
            menuItem(editMenu, "Select All").doClick()
            assertEquals("hello", view.area.selectedText)
            menuItem(editMenu, "Delete").doClick()
            assertEquals("", doc.text)
            assertTrue(doc.isDirty)
            assertTrue(undoItem.isEnabled)
            assertEquals("Undo edit", undoItem.text)
            undoItem.doClick()
            assertEquals("hello", doc.text)
            assertEquals("hello", view.area.text)
            assertFalse(undoItem.isEnabled)

            assertTrue(actions.findNext("ell"))
            assertEquals(1, view.area.selectionStart)
            assertEquals(4, view.area.selectionEnd)
            assertFalse(actions.findNext("nope"))
        }
    }

    @Test
    fun sequenceFindNextSearchesForwardAndReverseComplement() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGT"))
            val view = SequenceView(doc)
            val actions = SequenceEditActions(view, doc)

            doc.moveCaret(2)
            assertTrue(actions.findNext("ACG"))
            assertEquals(4, doc.selectionStart)
            assertEquals(7, doc.selectionEnd)

            doc.moveCaret(0)
            assertTrue(actions.findNext("CGT"))
            assertEquals(1, doc.selectionStart)
            assertEquals(4, doc.selectionEnd)
            assertFalse(actions.findNext("TTT"))
        }
    }

    @Test
    fun mainContentConstructsInHeadlessMode() {
        // The editor UI must be constructible without a real display (java.awt.headless=true).
        assertTrue(GraphicsEnvironment.isHeadless())
        onEdt {
            val content = InstaGeneContent(null)
            assertNotNull(content.menuBar)
            assertTrue(content.componentCount > 0)
            // Lay out and paint the entire editor off-screen.
            content.setSize(1200, 800)
            content.doLayout()
            paintComponent(content, 1200, 800)
        }
    }

    @Test
    fun savingAFeatureUpdatesTheSharedLibraryPanelImmediately() {
        onEdt {
            val prefs = Prefs()
            val content = InstaGeneContent(null, prefs = prefs)
            try {
                val feature = Feature(
                    name = "saved promoter",
                    type = "promoter",
                    start = 1,
                    end = 5,
                    strand = Strand.REVERSE,
                )
                content.openSequence(Seq(name = "source", bases = "AACCGG", features = listOf(feature)))
                content.featuresPanel.selectFeatureRow(0)

                assertTrue(content.featuresPanel.saveSelectedFeature())
                assertEquals(1, content.libraryPanel.libraryTable.rowCount)
                assertEquals("Feature", content.libraryPanel.libraryTable.model.getValueAt(0, 0))
                assertEquals("saved promoter", content.libraryPanel.libraryTable.model.getValueAt(0, 1))
            } finally {
                content.dispose()
            }
        }
    }

    @Test
    fun viewZoomControls() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGT"))
            val view = SequenceView(doc)
            val initial = view.fontSize()
            view.setFontSize((initial + 2).coerceAtMost(28))
            assertTrue(view.fontSize() >= initial)
            view.setFontSize(14)
            assertEquals(14, view.fontSize())
        }
    }

    @Test
    fun digestPanelGatedBySampleType() {
        onEdt {
            val protein = SeqDocument(Seq(bases = "MEEKLF", kind = SeqKind.PROTEIN))
            val rna = SeqDocument(Seq(bases = "ACGUACGU", kind = SeqKind.RNA))
            val dna = SeqDocument(Seq(bases = "ACGTACGT"))
            val proteinPanel = DigestPanel(protein, {}, { _, _ -> })
            val rnaPanel = DigestPanel(rna, {}, { _, _ -> })
            val dnaPanel = DigestPanel(dna, {}, { _, _ -> })
            assertFalse(proteinPanel.isDigestEnabled())
            assertFalse(rnaPanel.isDigestEnabled())
            assertTrue(dnaPanel.isDigestEnabled())
            assertFalse(proteinPanel.areFragmentActionsEnabled())
            assertFalse(rnaPanel.areFragmentActionsEnabled())
            assertFalse(dnaPanel.areFragmentActionsEnabled(), "DNA with no selected enzymes has no fragment action target")
        }
    }

    @Test
    fun digestPanelDisposesItsBackgroundWorkers() {
        onEdt {
            val panel = DigestPanel(SeqDocument(Seq(bases = "ACGT")), { _: Seq -> }, { _, _ -> })
            assertFalse(panel.isDisposed())
            panel.dispose()
            assertTrue(panel.isDisposed())
        }
    }

    @Test
    fun digestPanelShowsProgressAndCanCancelACrowdedCatalogScan() {
        onEdt {
            val panel = DigestPanel(
                SeqDocument(Seq(bases = "ACGT".repeat(500_000))),
                { _: Seq -> },
                { _, _ -> },
            )
            try {
                panel.refresh()
                assertTrue(panel.isCutCountScanRunning())
                assertTrue(panel.cutCountScanStatus().contains("Scanning restriction sites"))

                panel.cancelCutCountScan()

                assertFalse(panel.isCutCountScanRunning())
                assertEquals("Whole-sequence restriction-site scan cancelled.", panel.cutCountScanStatus())
                assertNull(panel.computedCutCounts())
            } finally {
                panel.dispose()
            }
        }
    }

    @Test
    fun sequenceViewPaintsOnlyTheVisibleRowsForALargeSequence() {
        onEdt {
            val view = SequenceView(SeqDocument(Seq(bases = "ACGT".repeat(500_000))))
            paintComponent(view, 900, 400)

            assertTrue(view.lastViewportPaintedRowCount() in 1..99)
        }
    }

    @Test
    fun mapDoesNotEditTopology() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "NNNGAATTCNNN"))
            val map = PlasmidMapPanel(doc)
            assertFalse(doc.seq.isCircular)
            assertTrue(descendants(map, AbstractButton::class.java).none { it.text == "Circular" })
        }
    }

    @Test
    fun circularDigestFragmentRevealsWholeSequenceWhenWrapping() {
        onEdt {
            val seq = Seq(bases = "NNNGAATTCNNN", topology = Topology.CIRCULAR)
            val doc = SeqDocument(seq)
            var revealed: Pair<Int, Int>? = null
            val digest = DigestPanel(doc, {}, { s, e -> revealed = s to e })
            digest.selectEnzymes(listOf(Enzymes.require("EcoRI")))
            digest.revealFragment(0)
            assertNotNull(revealed)
            assertEquals(0, revealed.first)
            assertEquals(seq.length, revealed.second)
        }
    }

    @Test
    fun digestPanelSortsCuttersToTheTop() {
        // Construct on the EDT; the cut-count scan runs on background threads, so
        // poll for it from the test thread before asserting.
        val panel = onEdt {
            val doc = SeqDocument(Seq(bases = "ACGAATTCGGATCCGAATTCACGT"))
            val prefs = Prefs().apply { update { it.copy(digestCuttersOnly = false) } }
            DigestPanel(doc, {}, { _, _ -> }, prefs)
        }
        awaitDigestCounts(panel)
        onEdt {
            // EcoRI cuts twice, BamHI once, NotI never; with cuttersOnly off the
            // whole catalog is shown but the cutters must come first.
            val counts = panel.computedCutCounts()
            assertEquals(2, counts!![Enzymes.require("EcoRI")])
            assertEquals(1, counts[Enzymes.require("BamHI")])
            assertEquals(0, counts[Enzymes.require("NotI")])

            val shown = panel.displayedEnzymes()
            assertTrue(shown.contains(Enzymes.require("NotI")))
            assertEquals("EcoRI", shown[0].name)
            assertEquals("BamHI", shown[1].name)
            val ordered = shown.map { counts[it] ?: 0 }
            assertEquals(ordered.sortedDescending(), ordered, "cut counts must be non-increasing down the table")
        }
    }

    @Test
    fun enzymeTableShowsOverhangGeometryAndObservedBases() {
        val panel = onEdt {
            val prefs = Prefs().apply { update { it.copy(digestCuttersOnly = false) } }
            DigestPanel(SeqDocument(Seq(bases = "ACGAATTCGGATCCGAATTCACGT")), {}, { _, _ -> }, prefs)
        }
        awaitDigestCounts(panel)
        onEdt {
            val table = descendants(panel, JTable::class.java).single {
                it.getColumnName(0) == "Use"
            }
            val ecoRow = panel.displayedEnzymes().indexOfFirst { it.name == "EcoRI" }
            val bluntRow = panel.displayedEnzymes().indexOfFirst { it.name == "DpnI" }
            assertTrue(ecoRow >= 0)
            assertTrue(bluntRow >= 0)
            assertEquals("5' overhang (4 bp): AATT", table.getValueAt(ecoRow, 3))
            assertEquals("blunt", table.getValueAt(bluntRow, 3))
            assertTrue(table.getValueAt(ecoRow, 3).toString() != "—")
            panel.dispose()
        }
    }

    @Test
    fun digestPanelCuttersOnlyKeepsOnlyCutters() {
        val panel = onEdt {
            DigestPanel(SeqDocument(Seq(bases = "ACGAATTCGGATCCGAATTCACGT")), {}, { _, _ -> })
        }
        awaitDigestCounts(panel)
        onEdt {
            val shown = panel.displayedEnzymes()
            assertTrue(shown.isNotEmpty())
            assertTrue(shown.all { (panel.computedCutCounts()!![it] ?: 0) > 0 })
            assertEquals("EcoRI", shown.first().name)
        }
    }

    @Test
    fun digestPanelOmitsRedundantListSitesButton() {
        onEdt {
            val panel = DigestPanel(SeqDocument(Seq(bases = "ACGAATTCGGATCCGAATTCACGT")), {}, { _, _ -> })
            val buttons = descendants(panel, JButton::class.java)
            assertTrue(buttons.none { it.text == "List sites" })
            assertTrue(buttons.any { it.text == "Diagnostic sites" })
            assertTrue(buttons.any { it.text == "Clear" })
            panel.dispose()
        }
    }

    @Test
    fun digestPanelListsIndividualMatchesForSelectedEnzyme() {
        val panel = onEdt {
            DigestPanel(SeqDocument(Seq(bases = "ACGAATTCGGATCCGAATTCACGT")), {}, { _, _ -> })
        }
        awaitDigestCounts(panel)
        onEdt {
            panel.selectEnzymeInTable(Enzymes.require("EcoRI"))
            val eco = panel.displayedMatches()
            assertEquals(2, eco.size)
            assertEquals(2, eco[0].recognitionStart)
            assertEquals(14, eco[1].recognitionStart)
            assertEquals(Strand.FORWARD, eco[0].strand)

            panel.selectEnzymeInTable(Enzymes.require("BamHI"))
            val bam = panel.displayedMatches()
            assertEquals(1, bam.size)
            assertEquals(8, bam[0].recognitionStart)
        }
    }

    @Test
    fun mergedDigestTableShowsFragmentAndMatchColumns() {
        onEdt {
            val prefs = Prefs().apply { update { it.copy(digestCuttersOnly = false) } }
            val panel = DigestPanel(
                SeqDocument(Seq(name = "merged", bases = "AAAGAATTCCCGAATTCTTT")),
                {},
                { _, _ -> },
                prefs,
            )
            panel.selectEnzymeInTable(Enzymes.require("EcoRI"))
            val table = descendants(panel, JTable::class.java).single {
                it.columnCount == 7 && it.getColumnName(0) == "Length"
            }
            assertEquals(listOf("Length", "Start", "End", "Strand", "Overhang", "Recognition sequence", "Cut type"),
                (0 until table.columnCount).map(table::getColumnName))
            val matchRow = (0 until table.rowCount).first { table.getValueAt(it, 3) == "+" }
            assertTrue(table.getValueAt(matchRow, 0).toString().endsWith("bp"))
            assertTrue(table.getValueAt(matchRow, 1).toString().isNotBlank())
            assertTrue(table.getValueAt(matchRow, 2).toString().isNotBlank())
            assertEquals("5' overhang (4 bp): AATT", table.getValueAt(matchRow, 4))
            assertEquals("GAATTC", table.getValueAt(matchRow, 5))
            assertTrue(table.getValueAt(matchRow, 6).toString().isNotBlank())

            val fragmentOnlyRow = (0 until table.rowCount).first { table.getValueAt(it, 3) == "—" }
            assertTrue(table.getValueAt(fragmentOnlyRow, 0).toString().endsWith("bp"))
            assertTrue(table.getValueAt(fragmentOnlyRow, 1).toString().isNotBlank())
            assertTrue(table.getValueAt(fragmentOnlyRow, 2).toString().isNotBlank())
            assertEquals(listOf("—", "—", "—", "—"), (3..6).map { table.getValueAt(fragmentOnlyRow, it) })
            panel.dispose()
        }
    }

    @Test
    fun digestPanelRevealsIndividualMatch() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "NNNGAATTCNNN"))
            val prefs = Prefs().apply { update { it.copy(digestCuttersOnly = false) } }
            var revealed: Pair<Int, Int>? = null
            val panel = DigestPanel(doc, {}, { s, e -> revealed = s to e }, prefs)

            panel.selectEnzymeInTable(Enzymes.require("EcoRI"))
            assertEquals(1, panel.displayedMatches().size)
            assertEquals(3, panel.displayedMatches()[0].recognitionStart)
            panel.revealMatch(0)
            assertEquals(3 to 9, revealed)
        }
    }

    @Test
    fun plasmidMapPaintsCircularAndLinearProtein() {
        onEdt {
            val circular = SeqDocument(
                Seq(
                    bases = "GAATTCCGTACGAATTCGGTAC",
                    topology = Topology.CIRCULAR,
                    features = listOf(
                        Feature("ampR", start = 2, end = 8),
                        Feature("ori", start = 6, end = 12),
                        Feature("gfp", start = 10, end = 18),
                    ),
                )
            )
            val map = PlasmidMapPanel(circular)
            paintComponent(map, 500, 500)

            val protein = SeqDocument(
                Seq(
                    bases = "MEEKLPFG",
                    kind = SeqKind.PROTEIN,
                    features = listOf(Feature("sig", start = 0, end = 3)),
                )
            )
            val proteinMap = PlasmidMapPanel(protein)
            paintComponent(proteinMap, 500, 300)
        }
    }

    @Test
    fun viewMenuDisablesNucleotideTracksForProtein() {
        onEdt {
            val proteinDoc = SeqDocument(Seq(bases = "MEEKLF", kind = SeqKind.PROTEIN))
            val proteinMenu = ViewMenu(proteinDoc, SequenceView(proteinDoc)).create()
            assertFalse(menuItem(proteinMenu, "Show Complement Strand").isEnabled)
            assertFalse(menuItem(proteinMenu, "Show Translation").isEnabled)

            val dnaDoc = SeqDocument(Seq(bases = "ACGTACGT"))
            val dnaMenu = ViewMenu(dnaDoc, SequenceView(dnaDoc)).create()
            assertTrue(menuItem(dnaMenu, "Show Complement Strand").isEnabled)
        }
    }

    @Test
    fun editMenuExposesFeatureAndPropertiesItems() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGT"))
            val view = SequenceView(doc)
            val features = FeaturesPanel(doc, Prefs()) { _, _ -> }
            val menu = EditMenu(null, doc, SequenceEditActions(view, doc), Prefs(), featuresPanel = features).create()

            val addFeature = menuItem(menu, "Add Feature from Selection...")
            assertFalse(addFeature.isEnabled)
            assertTrue(menuItem(menu, "Edit Name / Properties...").isEnabled)

            doc.select(1, 4)
            assertTrue(addFeature.isEnabled)
            doc.moveCaret(0)
            assertFalse(addFeature.isEnabled)
        }
    }

    @Test
    fun viewMenuPanelsNavigateToToolTabs() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGT"))
            var selected: String? = null
            var split = false
            val menu = ViewMenu(
                doc,
                SequenceView(doc),
                onSelectToolTab = { selected = it },
                isSplitViewActive = { split },
                onToggleSplitView = { split = !split },
            ).create()
            val splitItem = menuItem(menu, "Split View") as JCheckBoxMenuItem
            assertFalse(splitItem.isSelected)
            splitItem.doClick()
            assertTrue(split)
            assertTrue(splitItem.isSelected)
            val panels = submenu(menu, "Panels")
            listOf(
                "Info", "Map", "Sequence", "Features", "Primers", "Library",
                "Analysis", "History", "Restriction Digest",
            ).forEach { assertTrue(menuItem(panels, it).isEnabled) }
            menuItem(panels, "Restriction Digest").doClick()
            assertEquals("Restriction Digest", selected)
        }
    }

    @Test
    fun toolsMenuExposesPanelSubmenusAndSyncsEnabledState() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "AAAGAATTCCCGAATTCTTT"))
            val view = SequenceView(doc)
            val prefs = Prefs()
            val digest = DigestPanel(doc, {}, { _, _ -> }, prefs)
            val features = FeaturesPanel(doc, prefs) { _, _ -> }
            val primers = PrimersPanel(doc, prefs)
            val library = LibraryPanel(prefs, doc, view) { _ -> }
            val tools = ToolsMenu(
                doc, digest, prefs,
                featuresPanel = features,
                primersPanel = primers,
                libraryPanel = library,
            ).create()

            val featuresMenu = submenu(tools, "Features")
            val primersMenu = submenu(tools, "Primers")
            val libraryMenu = submenu(tools, "Library")

            assertFalse(menuItem(featuresMenu, "Add Feature from Selection...").isEnabled)
            assertTrue(menuItem(featuresMenu, "Add Feature Manually...").isEnabled)
            assertTrue(menuItem(featuresMenu, "Auto-annotate...").isEnabled)
            doc.select(1, 4)
            assertTrue(menuItem(featuresMenu, "Add Feature from Selection...").isEnabled)

            doc.mutate("add feature") { it.withFeature(Feature("ori", start = 1, end = 4)) }
            assertFalse(menuItem(featuresMenu, "Edit Element...").isEnabled)
            features.selectFeatureRow(0)
            assertTrue(menuItem(featuresMenu, "Edit Element...").isEnabled)
            assertTrue(menuItem(featuresMenu, "Save Feature to Library").isEnabled)
            assertTrue(menuItem(featuresMenu, "Delete").isEnabled)
            features.selectFeatureRow(-1)
            assertFalse(menuItem(featuresMenu, "Edit Element...").isEnabled)
            assertFalse(menuItem(featuresMenu, "Save Feature to Library").isEnabled)
            assertFalse(menuItem(featuresMenu, "Delete").isEnabled)

            assertTrue(menuItem(primersMenu, "Design Primers...").isEnabled)
            assertTrue(menuItem(primersMenu, "Advanced Candidates...").isEnabled)

            assertTrue(menuItem(libraryMenu, "Add Item...").isEnabled)
            assertFalse(menuItem(libraryMenu, "Insert at Caret").isEnabled)
            assertFalse(menuItem(libraryMenu, "Open as Sequence").isEnabled)
            library.addItem(SavedItem(SavedKind.FRAGMENT, "frag", "AAAA"))
            library.libraryTable.setRowSelectionInterval(0, 0)
            doc.moveCaret(doc.caret)
            assertTrue(menuItem(libraryMenu, "Insert at Caret").isEnabled)
            assertTrue(menuItem(libraryMenu, "Copy").isEnabled)
            assertTrue(menuItem(libraryMenu, "Open as Sequence").isEnabled)
            assertFalse(menuItem(libraryMenu, "Jump to Source").isEnabled)
            assertTrue(menuItem(libraryMenu, "Edit Element...").isEnabled)
            assertTrue(menuItem(libraryMenu, "Delete").isEnabled)

            val diagnostic = menuItem(tools, "Diagnostic Sites...")
            assertFalse(diagnostic.isEnabled)
            digest.selectEnzymes(listOf(Enzymes.require("EcoRI")))
            assertTrue(diagnostic.isEnabled)
        }
    }

    @Test
    fun fragmentTableSelectsAResultAndItsActionsUseThatExactFragment() {
        onEdt {
            val seq = Seq(name = "digest", bases = "AAAGAATTCCCGAATTCTTT")
            val doc = SeqDocument(seq)
            val prefs = Prefs()
            var extracted: Seq? = null
            val digest = DigestPanel(doc, { s -> extracted = s }, { _, _ -> }, prefs)

            assertTrue(digest.displayedFragments().isEmpty())
            assertNull(digest.selectedFragmentInTable())
            assertFalse(digest.areFragmentActionsEnabled())

            digest.selectEnzymes(listOf(Enzymes.require("EcoRI")))

            val fragments = digest.displayedFragments()
            assertTrue(fragments.size >= 2)
            assertEquals(fragments.first(), digest.selectedFragmentInTable())
            assertTrue(digest.areFragmentActionsEnabled())

            val chosen = fragments[1]
            digest.selectFragmentInTable(chosen)
            digest.openSelectedFragment()
            assertNotNull(extracted)
            assertEquals(chosen.bases, extracted.bases)
            assertEquals(Topology.LINEAR, extracted.topology)

            digest.saveSelectedFragment()
            val saved = prefs.value.library.single()
            assertEquals(SavedKind.FRAGMENT, saved.kind)
            assertEquals(chosen.bases, saved.bases)
            assertEquals(seq.name, saved.context.sourceName)
            assertEquals(chosen.start, saved.context.start)
            assertEquals(chosen.end, saved.context.end)
            assertEquals(listOf("EcoRI"), saved.context.enzymes)
            assertTrue(digest.summaryText().contains("Saved"))
            assertTrue(digest.summaryText().contains("Library"))

            // Recomputing the same digest must retain the user's chosen row.
            digest.selectEnzymes(listOf(Enzymes.require("EcoRI")))
            assertEquals(chosen, digest.selectedFragmentInTable())

            digest.selectEnzymes(emptyList())
            assertTrue(digest.displayedFragments().isEmpty())
            assertNull(digest.selectedFragmentInTable())
            assertFalse(digest.areFragmentActionsEnabled())
        }
    }

    @Test
    fun digestUseCheckboxDrivesFragmentsThroughTheRealTableEditor() {
        onEdt {
            val prefs = Prefs().apply { update { it.copy(digestCuttersOnly = false) } }
            val digest = DigestPanel(
                SeqDocument(Seq(name = "digest", bases = "AAAGAATTCCCGAATTCTTT")),
                {},
                { _, _ -> },
                prefs,
            )
            val table = descendants(digest, JTable::class.java).single {
                it.columnCount >= 2 && it.getColumnName(0) == "Use" && it.getColumnName(1) == "Enzyme"
            }
            var ecoRow = digest.displayedEnzymes().indexOfFirst { it.name == "EcoRI" }
            assertTrue(ecoRow >= 0)
            assertEquals(Boolean::class.javaObjectType, table.getColumnClass(0))
            assertNotNull(table.getDefaultEditor(table.getColumnClass(0)))
            assertTrue(table.editCellAt(ecoRow, 0))
            val enableEditor = table.editorComponent as? JCheckBox ?: fail("Use cell must use a checkbox editor")
            assertFalse(enableEditor.isSelected)
            enableEditor.doClick()

            assertEquals(listOf("EcoRI"), digest.selectedEnzymes().map { it.name })
            assertTrue(digest.displayedFragments().size >= 2)
            assertEquals(digest.displayedFragments().first(), digest.selectedFragmentInTable())
            assertTrue(digest.areFragmentActionsEnabled())

            ecoRow = digest.displayedEnzymes().indexOfFirst { it.name == "EcoRI" }
            assertTrue(table.editCellAt(ecoRow, 0))
            val disableEditor = table.editorComponent as? JCheckBox ?: fail("Use cell must use a checkbox editor")
            assertTrue(disableEditor.isSelected)
            disableEditor.doClick()

            assertTrue(digest.selectedEnzymes().isEmpty())
            assertTrue(digest.displayedFragments().isEmpty())
            assertFalse(digest.areFragmentActionsEnabled())
            digest.dispose()
        }
    }

    @Test
    fun openingAFragmentActivatesItsDocumentOnTheSequenceTab() {
        onEdt {
            val content = InstaGeneContent(null, prefs = Prefs())
            try {
                content.openSequence(Seq(name = "digest", bases = "AAAGAATTCCCGAATTCTTT"))
                content.commandPaletteCommands().single { it.id == "panel.enzyme" }.action()
                assertEquals("Restriction Digest", content.analysisPanel.selectedTool())
                content.digestPanel.selectEnzymes(listOf(Enzymes.require("EcoRI")))
                val fragment = content.digestPanel.selectedFragmentInTable() ?: fail("Expected a selected fragment")

                content.digestPanel.openSelectedFragment()

                assertEquals("Sequence", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
                assertEquals(fragment.bases, content.activeDocument.seq.bases)
                assertEquals(Topology.LINEAR, content.activeDocument.seq.topology)
            } finally {
                content.dispose()
            }
        }
    }

    @Test
    fun openingAnAnalysisSequenceActivatesItsDocumentOnTheSequenceTab() {
        val partA = File.createTempFile("instagene-part-a", ".fa").apply {
            writeText(">partA\nAAAACCCCGGGGTTTTACGTACGTACGTACG\n")
        }
        val partB = File.createTempFile("instagene-part-b", ".fa").apply {
            writeText(">partB\nACGTACGTACGTACGTTTTCCCCAAAAGGGG\n")
        }
        try {
            onEdt {
                val content = InstaGeneContent(null, prefs = Prefs())
                try {
                    content.toolTabs.selectedIndex = content.toolTabs.indexOfTab("Analysis")
                    content.analysisPanel.selectTool("Assembly")
                    val partsField = descendants(content.analysisPanel, JTextField::class.java)
                        .single { it.columns == 36 }
                    val assembly = partsField.getParent().getParent() as JPanel

                    descendants(assembly, JTextField::class.java).single { it.columns == 36 }.text =
                        "${partA.absolutePath},${partB.absolutePath}"
                    descendants(assembly, JTextField::class.java).single { it.text == "assembly_product" }.text =
                        "opened_from_analysis"
                    descendants(assembly, JCheckBox::class.java).single { it.text == "Circular product" }.isSelected = false
                    descendants(assembly, JButton::class.java).single { it.text == "Preview" }.doClick()
                    descendants(assembly, JButton::class.java).single { it.text == "Open product" }.doClick()

                    assertEquals("Sequence", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
                    assertEquals("opened_from_analysis", content.activeDocument.seq.name)
                } finally {
                    content.dispose()
                }
            }
        } finally {
            partA.delete()
            partB.delete()
        }
    }

    @Test
    fun toolTabsAreRenamedAndReordered() {
        onEdt {
            val content = InstaGeneContent(null)
            val titles = (0 until content.toolTabs.tabCount).map { content.toolTabs.getTitleAt(it) }
            assertEquals(
                listOf("Info", "Map", "Sequence", "Features", "Library", "Analysis", "History"),
                titles,
            )

            val sequenceIndex = titles.indexOf("Sequence")
            val sequenceTab = content.toolTabs.getComponentAt(sequenceIndex)
            val view = descendants(sequenceTab, JScrollPane::class.java)
                .single { it.viewport.view === content.sequenceView }.viewport.view
            assertSame(content.sequenceView, view)

            content.toggleSplitView()
            val splitWorkspace = content.editorHost
            assertSame(content.plasmidMapPanel, descendants(splitWorkspace, content.plasmidMapPanel.javaClass).single())
            assertSame(content.sequenceView, descendants(splitWorkspace, content.sequenceView.javaClass).single())
            assertEquals(
                titles,
                (0 until content.toolTabs.tabCount).map { content.toolTabs.getTitleAt(it) },
                "Split View must keep the normal tool tabs visible",
            )
            val arrangement = descendants(splitWorkspace, JComboBox::class.java)
                .single { it.itemCount == 2 && it.getItemAt(0) == "Side by side" }
            assertEquals(
                1,
                descendants(splitWorkspace, JToggleButton::class.java)
                    .count { it.text == "Split View" },
                "Split View must have exactly one inline toggle",
            )
            val split = descendants(splitWorkspace, JSplitPane::class.java).first()
            assertEquals(JSplitPane.HORIZONTAL_SPLIT, split.orientation)
            arrangement.selectedIndex = 0
            arrangement.selectedIndex = 1
            assertEquals(1, arrangement.selectedIndex)

            content.toolTabs.selectedIndex = content.toolTabs.indexOfTab("Features")
            assertEquals("Features", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))

            content.toolTabs.selectedIndex = sequenceIndex
            assertSame(content.sequenceView, descendants(sequenceTab, content.sequenceView.javaClass).single())
        }
    }

    @Test
    fun featuresPanelListsAddsAndDeletes() {
        onEdt {
            val doc = SeqDocument(
                Seq(
                    bases = "ACGTACGTACGT",
                    features = listOf(Feature("cds", start = 0, end = 6)),
                )
            )
            var revealed: Pair<Int, Int>? = null
            val panel = FeaturesPanel(doc) { s, e -> revealed = s to e }
            assertEquals(1, doc.seq.features.size)

            panel.revealFeature(0)
            assertEquals(0 to 6, revealed)

            doc.select(6, 9)
            panel.addFeature("promoter", "promoter", "note")
            assertEquals(2, doc.seq.features.size)
            assertEquals(6, doc.seq.features[1].start)
            assertEquals(9, doc.seq.features[1].end)

            panel.deleteFeature(1)
            assertEquals(1, doc.seq.features.size)
            doc.undo()
            assertEquals(2, doc.seq.features.size)
        }
    }

    @Test
    fun primersPanelDesignsForDnaAndDisablesForProtein() {
        onEdt {
            val dna = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT"))
            val panel = PrimersPanel(dna)
            assertTrue(panel.isDesignEnabled())
            panel.designAmplicon(0, 24)
            val primers = panel.lastPrimers()
            assertNotNull(primers)
            assertTrue(primers.first.bases.isNotEmpty())
            assertTrue(primers.second.bases.isNotEmpty())
            assertNotEquals(primers.first.name, primers.second.name)
            assertTrue(primers.first.gc in 0.0..100.0)

            val protein = SeqDocument(Seq(bases = "MEEKLF", kind = SeqKind.PROTEIN))
            assertFalse(PrimersPanel(protein).isDesignEnabled())
        }
    }

    @Test
    fun infoPanelShowsPropertiesAndUpdates() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGT", name = "old", description = "d"))
            val panel = InfoPanel(doc)
            assertEquals("old", panel.nameField.text)
            assertEquals(SeqKind.DNA, panel.typeCombo.selectedItem)
            assertEquals(Topology.LINEAR, panel.topologyCombo.selectedItem)
            assertEquals(doc.seq.molecule.strandedness, panel.strandednessCombo.selectedItem)
            assertEquals("8 bp", panel.lengthLabel.text)
            assertEquals("0", panel.featuresLabel.text)
            assertEquals("0", panel.primersLabel.text)
            assertEquals("0", panel.historyLabel.text)
            assertTrue(panel.identityValue.text.startsWith("ldseguid "))

            panel.renameTo("renamed")
            assertEquals("renamed", doc.seq.name)
            doc.undo()
            assertEquals("old", doc.seq.name)

            doc.mutate("desc") { it.copy(description = "new") }
            assertEquals("new", panel.descriptionField.text)
        }
    }

    @Test
    fun infoPanelOmitsFileSectionAndLeavesFileOpeningToTheFileMenu() {
        onEdt {
            var opened = 0
            val doc = SeqDocument(Seq(bases = "ACGT"))
            val panel = InfoPanel(doc) { opened++ }

            // The Info tab no longer owns file navigation or file metadata.
            assertFalse(panel.openFileButton.isVisible)
            assertFalse(panel.fileLabel.isVisible)
            doc.file = File("/tmp/example.fasta")
            assertFalse(panel.openFileButton.isVisible)
            assertFalse(panel.fileLabel.isVisible)
            assertEquals(0, opened)
        }
    }

    @Test
    fun primersPanelClearsStaleResultOnSequenceChange() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT"))
            val panel = PrimersPanel(doc)
            panel.typeRangeForTest(1, 20)
            assertTrue(panel.design())
            assertNotNull(panel.lastPrimers())
            assertTrue(panel.areResultActionsEnabled())

            // Editing the sequence invalidates the designed pair even after the
            // user has taken ownership of the range fields.
            doc.mutate("edit") { it.insertAt(0, "G") }
            assertNull(panel.lastPrimers())
            assertFalse(panel.areResultActionsEnabled())
        }
    }

    @Test
    fun primersPanelInvalidatesPairWhenDesignInputsChange() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT"))
            val panel = PrimersPanel(doc)
            assertTrue(panel.design())
            assertNotNull(panel.lastPrimers())
            assertTrue(panel.areResultActionsEnabled())

            panel.typeRangeForTest(2, 20)
            assertNull(panel.lastPrimers())
            assertFalse(panel.areResultActionsEnabled())

            assertTrue(panel.design())
            assertNotNull(panel.lastPrimers())
            val targetTm = descendants(panel, JSpinner::class.java).single()
            targetTm.value = (targetTm.value as Double) + 0.5
            assertNull(panel.lastPrimers())
            assertFalse(panel.areResultActionsEnabled())
        }
    }

    @Test
    fun primersPanelWaitsForExplicitDesignOnBind() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT"))
            val panel = PrimersPanel(doc)
            assertNull(panel.lastPrimers())
            assertFalse(panel.areResultActionsEnabled())
            assertTrue(panel.design())
            val primers = panel.lastPrimers()
            assertNotNull(primers)
            assertEquals("1" to "24", panel.rangeFields())
            assertNotEquals(primers.first.name, primers.second.name)
            assertTrue(primers.first.bases.isNotEmpty())
        }
    }

    @Test
    fun primersPanelPopulatesSelectionWithoutAutoDesign() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGT".repeat(12)))
            doc.select(4, 40)
            val panel = PrimersPanel(doc)
            assertNull(panel.lastPrimers())
            assertFalse(panel.areResultActionsEnabled())
            assertEquals("5" to "40", panel.rangeFields())
            doc.select(8, 32)
            assertNull(panel.lastPrimers())
            assertEquals("5" to "40", panel.rangeFields())
            assertTrue(panel.design())
            assertNotNull(panel.lastPrimers())
        }
    }

    @Test
    fun primersPanelDoesNotAutoDesignHugeSequence() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGT".repeat(6000)))
            val panel = PrimersPanel(doc)
            assertNull(panel.lastPrimers())
            assertEquals("1" to "24000", panel.rangeFields())
            assertTrue(panel.summaryText().contains("then Design"))
            assertFalse(panel.areResultActionsEnabled())

            panel.designAmplicon(0, 24)
            assertNotNull(panel.lastPrimers())
            assertTrue(panel.areResultActionsEnabled())
        }
    }

    @Test
    fun primersPanelKeepsManuallyTypedRangeAcrossSelectionMoves() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT"))
            val panel = PrimersPanel(doc)

            panel.typeRangeForTest(1, 10)
            doc.select(15, 20)
            // A manual range represents user intent and must survive selection changes.
            assertEquals("1" to "10", panel.rangeFields())
        }
    }

    @Test
    fun primersPanelSavesPairToLibrary() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT", name = "tgt"))
            val panel = PrimersPanel(doc, prefs)
            panel.designAmplicon(0, 24)
            assertNotNull(panel.lastPrimers())

            panel.savePrimers()
            val library = prefs.value.library
            assertEquals(2, library.size)
            assertTrue(library.all { it.kind == SavedKind.PRIMER })
            assertEquals("tgt", library[0].context.sourceName)
            assertEquals(0, library[0].context.start)
            assertEquals(24, library[0].context.end)
            assertNotNull(library[0].context.tm)
            assertTrue(library.all { it.sequenceKind == doc.seq.kind })
            assertTrue(panel.summaryText().contains("Saved 2 primers"))
        }
    }

    @Test
    fun primerDescriptionsAreDisplayedAndSavedToLibrary() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT", name = "tgt"))
            val panel = PrimersPanel(doc, prefs)
            panel.designAmplicon(0, 24)

            assertTrue(panel.updatePrimerDescription(0, "Forward screening primer"))
            assertTrue(panel.updatePrimerDescription(1, "Reverse screening primer"))
            assertEquals("Forward screening primer", panel.primerDescription(0))
            assertEquals("Reverse screening primer", panel.primerDescription(1))

            panel.savePrimers()
            assertEquals("Forward screening primer", prefs.value.library[0].description)
            assertEquals("Reverse screening primer", prefs.value.library[1].description)
        }
    }

    @Test
    fun primerElementEditRecalculatesMetricsAndFeedsLibraryAndFeatureActions() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT", name = "tgt"))
            val panel = PrimersPanel(doc, prefs)
            panel.designAmplicon(0, 24)

            assertEquals(null, panel.updatePrimerElement(0, "custom_forward", "ACGTACGT", "Hand-tuned primer"))
            val primers = panel.lastPrimers()!!
            assertEquals("custom_forward", primers.first.name)
            assertEquals("ACGTACGT", primers.first.bases)
            assertEquals(8, primers.first.bases.length)
            assertEquals(50.0, primers.first.gc)
            assertTrue(panel.updatePrimerElement(0, "bad", "ACGT!", "") != null)
            assertEquals("ACGTACGT", panel.lastPrimers()!!.first.bases)

            panel.savePrimers()
            assertEquals("custom_forward", prefs.value.library[0].name)
            assertEquals("Hand-tuned primer", prefs.value.library[0].description)
            assertTrue(panel.addPrimersToFeatures())
            assertTrue(doc.seq.features.any { it.name == "custom_forward" && it.length == 8 })
        }
    }

    @Test
    fun enzymeDescriptionsAreVisibleAndPersistedInPreferences() {
        onEdt {
            val prefs = Prefs().also { it.update { current -> current.copy(digestCuttersOnly = false) } }
            val panel = DigestPanel(SeqDocument(Seq(bases = "ACGTACGT")), { _: Seq -> }, { _, _ -> }, prefs)
            val row = panel.displayedEnzymes().indexOfFirst { it.name == "EcoRI" }
            assertTrue(row >= 0)
            assertTrue(panel.enzymeDescription(row).contains("MfeI"))

            assertTrue(panel.updateEnzymeDescription(row, "Standard sticky-end cloning enzyme"))
            assertEquals("Standard sticky-end cloning enzyme", panel.enzymeDescription(row))
            assertEquals("Standard sticky-end cloning enzyme", prefs.value.enzymeDescriptions["ecori"])
        }
    }

    @Test
    fun digestPanelKeepsSelectedEnzymeAcrossUnrelatedPreferenceRefreshes() {
        onEdt {
            val prefs = Prefs().also { it.update { current -> current.copy(digestCuttersOnly = false) } }
            val panel = DigestPanel(SeqDocument(Seq(bases = "GAATTCGGATCC")), { _: Seq -> }, { _, _ -> }, prefs)
            val ecoRi = panel.displayedEnzymes().first { it.name == "EcoRI" }
            panel.selectEnzymeInTable(ecoRi)
            assertEquals(ecoRi, panel.selectedEnzymeInTable())

            // Tool-tab selection is stored in prefs and must not clear the enzyme row.
            prefs.update { current -> current.copy(activeTab = 2) }

            assertEquals(ecoRi, panel.selectedEnzymeInTable())
            assertTrue(panel.displayedMatches().isNotEmpty())
        }
    }

    @Test
    fun digestPanelKeepsSelectedMatchAcrossUnrelatedPreferenceRefreshes() {
        onEdt {
            val prefs = Prefs().also { it.update { current -> current.copy(digestCuttersOnly = false) } }
            val panel = DigestPanel(SeqDocument(Seq(bases = "GAATTCGAATTC")), { _: Seq -> }, { _, _ -> }, prefs)
            panel.selectEnzymeInTable(panel.displayedEnzymes().first { it.name == "EcoRI" })
            val secondMatch = panel.displayedMatches()[1]
            panel.selectMatchInTable(secondMatch)
            assertEquals(secondMatch, panel.selectedMatchInTable())

            // Tool-tab selection is persisted through prefs and rebuilds both tables.
            prefs.update { current -> current.copy(activeTab = 2) }

            assertEquals(secondMatch, panel.selectedMatchInTable())
        }
    }

    @Test
    fun editingSelectedEnzymeRefreshesDigestMappingWithReplacementDefinition() {
        onEdt {
            val prefs = Prefs().also { it.update { current -> current.copy(digestCuttersOnly = false) } }
            val doc = SeqDocument(Seq(bases = "GAATTC"))
            val panel = DigestPanel(doc, { _: Seq -> }, { _, _ -> }, prefs)
            val ecoRi = panel.displayedEnzymes().first { it.name == "EcoRI" }
            panel.selectEnzymes(listOf(ecoRi))
            assertEquals(listOf("EcoRI"), doc.mappedEnzymes.map { it.name })

            val model = EnzymeManagerModel(prefs)
            assertNull(model.editEnzyme(ecoRi, "EditedRI", "CCGG", 0, 2, true, "Changed site"))
            model.commit()

            assertEquals(listOf("EditedRI"), doc.mappedEnzymes.map { it.name })
            assertEquals("CCGG", doc.mappedEnzymes.single().site)
            assertTrue(doc.cutSites.isEmpty(), "the replacement site should no longer cut GAATTC")
        }
    }

    @Test
    fun primersPanelAddsDesignedPrimersToFeatures() {
        onEdt {
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGTACGTACGT", name = "tgt"))
            val panel = PrimersPanel(doc)
            panel.designAmplicon(0, 24)
            val pair = panel.lastPrimers()
            assertNotNull(pair)

            assertTrue(panel.addPrimersToFeatures())
            var primers = doc.seq.features.filter { it.type == "primer_bind" }
            assertEquals(2, primers.size)
            assertNotNull(panel.lastPrimers())
            assertTrue(panel.areResultActionsEnabled())

            val fwd = primers.first { it.name == pair.first.name }
            val rev = primers.first { it.name == pair.second.name }
            // Forward primer at the amplicon start; reverse primer at its end.
            assertEquals(0, fwd.start)
            assertEquals(pair.first.bases.length, fwd.end)
            assertEquals(24 - pair.second.bases.length, rev.start)
            assertEquals(24, rev.end)

            // Re-designing and adding again must not duplicate the annotations.
            panel.designAmplicon(0, 24)
            assertFalse(panel.addPrimersToFeatures())
            primers = doc.seq.features.filter { it.type == "primer_bind" }
            assertEquals(2, primers.size)
            assertEquals(2, doc.seq.primers.size)

            // The annotation is undoable.
            doc.undo()
            assertEquals(0, doc.seq.features.size)
            assertEquals(0, doc.seq.primers.size)
        }
    }

    @Test
    fun libraryPanelInsertsAndJumpsToSource() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGTACGTACGTACGT", name = "src"))
            val view = SequenceView(doc)
            val panel = LibraryPanel(prefs, doc, view) { _ -> }
            panel.addItem(
                SavedItem(
                    kind = SavedKind.FRAGMENT,
                    name = "frag",
                    bases = "TTTT",
                    context = SavedContext("src", start = 2, end = 6),
                )
            )
            assertEquals(1, panel.libraryTable.rowCount)

            doc.select(0, 2)
            panel.insertSelected(0)
            assertEquals("TTTTGTACGTACGTACGT", doc.seq.bases)

            doc.select(0, 0)
            panel.jumpToSource(0)
            assertEquals(2, doc.selectionStart)
            assertEquals(6, doc.selectionEnd)
        }
    }

    @Test
    fun libraryPanelShowsAndEditsSavedItemDescriptions() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGTACGT", name = "src"))
            val panel = LibraryPanel(prefs, doc, SequenceView(doc)) { _ -> }
            panel.addItem(
                SavedItem(
                    kind = SavedKind.PRIMER,
                    name = "screening_primer",
                    bases = "ACGT",
                    context = SavedContext("src", 1, 5),
                    description = "Original screening primer",
                )
            )

            assertEquals("Description", panel.libraryTable.columnModel.getColumn(4).headerValue)
            assertEquals("Original screening primer", panel.libraryTable.model.getValueAt(0, 4))
            assertNull(panel.updateLibraryElement(0, "renamed_primer", "ac gt", "Verification primer"))

            val updated = prefs.value.library.single()
            assertEquals("renamed_primer", updated.name)
            assertEquals("ACGT", updated.bases)
            assertEquals("Verification primer", updated.description)
            assertEquals(SavedContext("src", 1, 5), updated.context)
            assertEquals("Verification primer", panel.libraryTable.model.getValueAt(0, 4))

            assertNotNull(panel.updateLibraryElement(0, "renamed_primer", "AC?T", "Bad edit"))
            assertEquals("Verification primer", prefs.value.library.single().description)
        }
    }

    @Test
    fun libraryPanelDeleteRemovesItem() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGT"))
            val panel = LibraryPanel(prefs, doc, SequenceView(doc)) { _ -> }
            panel.addItem(
                SavedItem(
                    kind = SavedKind.FRAGMENT,
                    name = "frag",
                    bases = "AAAA",
                    context = SavedContext("src", 0, 4),
                )
            )
            assertEquals(1, panel.libraryTable.rowCount)
            panel.deleteSelected(0)
            assertEquals(0, prefs.value.library.size)
        }
    }

    @Test
    fun libraryPanelDeleteRemovesOnlyTheSelectedDuplicate() {
        onEdt {
            val prefs = Prefs()
            val doc = SeqDocument(Seq(bases = "ACGT"))
            val panel = LibraryPanel(prefs, doc, SequenceView(doc)) { _ -> }
            val duplicate = SavedItem(SavedKind.FRAGMENT, "frag", "AAAA")
            panel.addItem(duplicate)
            panel.addItem(duplicate)
            panel.deleteSelected(0)
            assertEquals(1, prefs.value.library.size)
            assertEquals(duplicate, prefs.value.library.single())
        }
    }

    private fun menuItem(menu: JMenu, text: String): JMenuItem =
        menu.menuComponents.filterIsInstance<JMenuItem>().first { it.text == text }

    private fun submenu(menu: JMenu, text: String): JMenu =
        menu.menuComponents.filterIsInstance<JMenu>().first { it.text == text }
}
