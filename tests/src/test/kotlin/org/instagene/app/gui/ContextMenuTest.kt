package org.instagene.app.gui

import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.edit.EditHistoryPanel
import org.instagene.app.gui.edit.EditRecorder
import org.instagene.app.gui.prefs.Prefs
import org.instagene.app.gui.prefs.SavedItem
import org.instagene.app.gui.prefs.SavedKind
import org.instagene.app.gui.project.ProjectTreePanel
import org.instagene.app.gui.tool.analysis.AnalysisPanel
import org.instagene.app.gui.tool.enzyme.DigestPanel
import org.instagene.app.gui.tool.feature.FeaturesPanel
import org.instagene.app.gui.tool.library.LibraryPanel
import org.instagene.app.gui.tool.primer.PrimersPanel
import org.instagene.app.gui.tool.sequence.SequenceView
import org.instagene.core.enzyme.Enzymes
import org.instagene.core.project.SeqProject
import org.instagene.core.sequence.*
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.*
import kotlin.test.*

class ContextMenuTest {
    @Test
    fun citationMenusUseEverySelectedFeatureAndUndoTheLinksTogether() = onEdt {
        val content = InstaGeneContent()
        try {
            val doc = content.openSequence(Seq(
                bases = "ACGTACGTACGT",
                features = listOf(
                    Feature("zulu", start = 0, end = 2),
                    Feature("alpha", start = 3, end = 5),
                    Feature("beta", start = 6, end = 8),
                ),
                recordMetadata = SequenceRecordMetadata(references = listOf(SequenceReference("4", title = "Source"))),
            ))
            content.featuresPanel.onCiteFeatures = { target, rows, create ->
                assertSame(doc, target)
                assertEquals(false, create)
                target.mutate("cite features") { ReferenceCitations.setCitedFeatures(it, 4, rows) }
            }
            val table = descendants(content.featuresPanel, JTable::class.java).single()
            table.rowSorter.toggleSortOrder(0)
            table.setRowSelectionInterval(0, 1)
            popupClick(table, 1)
            table.componentPopupMenu.item("Cite with existing reference…").doClick()
            assertEquals(setOf(1, 2), ReferenceCitations.citedFeatures(doc.seq, ReferenceCitations.entries(doc.seq).single()))
            val list = content.infoPanel.referencesList
            list.setSize(240, 150)
            val referenceMenu = popupAt(list, 8, 8)
            assertTrue(referenceMenu.item("Manage cited features…").isEnabled)
            assertTrue(referenceMenu.item("Remove reference").isEnabled)
            assertTrue(doc.undo())
            assertEquals(emptySet(), ReferenceCitations.citedFeatures(doc.seq, ReferenceCitations.entries(doc.seq).single()))
        } finally {
            content.dispose()
        }
    }

    @Test
    fun menusAndCommandPaletteRevealToolsHiddenByTheSidebarFilter() = onEdt {
        val content = InstaGeneContent()
        try {
            content.openSequence(Seq("source", "ACGT"))
            val filter = analysisField(content, "analysisToolFilter", JTextField::class.java)
            val navigation = analysisField(content, "analysisToolNavigation", JTree::class.java)
            filter.text = "alignment"
            val actions = (0 until content.menuBar.menuCount).map(content.menuBar::getMenu).single { it?.text == "Actions" }
            assertNotNull(actions).item("Translation and Codon Design").doClick()
            assertEquals("", filter.text)
            assertEquals("Translation / Structure", navigation.lastSelectedPathComponent.toString())
            assertEquals("Analysis", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))

            filter.text = "plasmid"
            content.commandPaletteCommands().single { it.id == "analysis.virtual gel" }.action()
            assertEquals("", filter.text)
            assertEquals("Virtual Gel", navigation.lastSelectedPathComponent.toString())

            filter.text = "digest"
            assertTrue((0 until navigation.rowCount).any { navigation.getPathForRow(it).lastPathComponent.toString() == "Restriction Digest" })
            val view = (0 until content.menuBar.menuCount).map(content.menuBar::getMenu).single { it?.text == "View" }
            (assertNotNull(view).item("Panels") as JMenu).item("Restriction Digest").doClick()
            assertEquals("Restriction Digest", navigation.lastSelectedPathComponent.toString())
            assertTrue(content.digestPanel.isVisible)

            val primerCommands = content.commandPaletteCommands().filter { it.label == "Open Primers" }
            assertEquals(listOf("panel.primers"), primerCommands.map { it.id })
            primerCommands.single().action()
            assertEquals("", filter.text)
            assertEquals("Primers", navigation.lastSelectedPathComponent.toString())
            assertTrue(content.primersPanel.isVisible)
            assertFalse(content.digestPanel.isVisible)
        } finally {
            content.dispose()
        }
    }

    @Test
    fun restrictionSiteAndPrimerTracksOpenTheirAnalysisCards() = onEdt {
        val content = InstaGeneContent()
        try {
            val primer = PrimerAnnotation("saved primer", "ACGTACGT", 12, 20)
            val doc = content.openSequence(Seq("source", "AAAGAATTCCCCACGTACGTTTT", primers = listOf(primer)))
            val enzyme = Enzymes.require("EcoRI")
            content.digestPanel.selectEnzymes(listOf(enzyme))
            val view = content.sequenceView
            view.setSize(850, 350)
            paint(view)
            for ((name, tool) in listOf("EcoRI" to "Restriction Digest", primer.name to "Primers")) {
                val hit = (0 until 160).asSequence().flatMap { y ->
                    (0 until view.width step 3).asSequence().map { x -> x to y }
                }.first { (x, y) ->
                    view.getToolTipText(MouseEvent(view, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false))
                        .startsWith(name)
                }
                popupAt(view, hit.first, hit.second).item("Open in $tool").doClick()
                assertEquals("Analysis", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
                assertEquals(tool, content.analysisPanel.selectedTool())
                if (tool == "Restriction Digest") assertEquals(enzyme, content.digestPanel.selectedEnzymeInTable())
            }
            assertEquals(listOf(enzyme), doc.mappedEnzymes)
            assertEquals(listOf(primer), doc.seq.primers)
        } finally {
            content.dispose()
        }
    }

    @Test
    fun selectionPopupPreparesEachToolAndExtractsWithoutEditingTheSource() = onEdt {
        val content = InstaGeneContent()
        try {
            val doc = content.openSequence(Seq("source", "CCCATGAAATAAGGG"))
            val view = content.sequenceView
            doc.select(3, 12)
            fun selectionPopup() = popupAt(view)
            fun selectionMenu() = selectionPopup().item("Use Selection In") as JMenu

            assertTrue(selectionPopup().item("Cite with Existing Reference…").isEnabled)
            assertTrue(selectionPopup().item("Add Reference and Cite…").isEnabled)

            selectionMenu().item("Search").doClick()
            assertEquals("Search", content.analysisPanel.selectedTool())
            assertEquals("ATGAAATAA", analysisField(content, "analysisSearchPattern", JTextField::class.java).text)

            selectionMenu().item("Translation / Structure").doClick()
            assertEquals("Translation / Structure", content.analysisPanel.selectedTool())
            assertEquals("Selected bases (4–12)", analysisField(content, "translationInput", JComboBox::class.java).selectedItem)
            assertTrue(descendants(content.analysisPanel, JComboBox::class.java).any { it.selectedItem == "Make protein" })

            selectionMenu().item("NCBI / BLAST").doClick()
            assertEquals("NCBI / BLAST", content.analysisPanel.selectedTool())
            assertEquals("Selected bases", analysisField(content, "ncbiQuerySource", JComboBox::class.java).selectedItem)
            assertTrue(descendants(content.analysisPanel, JButton::class.java).any { it.text == "Run BLAST" && it.isEnabled })
            assertEquals(3 to 12, doc.selectionStart to doc.selectionEnd)

            selectionMenu().item("Primer Target").doClick()
            assertEquals("Analysis", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
            assertEquals("Primers", content.analysisPanel.selectedTool())
            assertEquals("4" to "12", content.primersPanel.rangeFields())

            popupAt(view).item("Open Selection as New Sequence").doClick()
            assertEquals("ATGAAATAA", content.doc.seq.bases)
            assertEquals("CCCATGAAATAAGGG", doc.seq.bases)
            assertEquals("Whole sequence", analysisField(content, "translationInput", JComboBox::class.java).selectedItem)
        } finally {
            content.dispose()
        }
    }

    @Test
    fun featurePopupsUseTheClickedSpanAcrossTheSortedTableSequenceAndMap() = onEdt {
        val content = InstaGeneContent()
        try {
            val feature = Feature("alpha", "CDS", 40, 100, Strand.REVERSE,
                segments = listOf(FeatureSegment(40, 55), FeatureSegment(85, 100)))
            val doc = content.openSequence(Seq("source", "ACGT".repeat(100), topology = Topology.CIRCULAR,
                features = listOf(Feature("zulu", "gene", 10, 20), feature)))
            doc.select(5, 9)
            val table = descendants(content.featuresPanel, JTable::class.java).single()
            table.rowSorter.toggleSortOrder(0)
            assertEquals(1, table.convertRowIndexToModel(0))
            popupClick(table, 0)
            assertEquals(5 to 9, doc.selectionStart to doc.selectionEnd)
            (table.componentPopupMenu.item("Use Feature Span In") as JMenu).item("Primer Target").doClick()
            assertEquals("41" to "100", content.primersPanel.rangeFields())

            val view = content.sequenceView
            view.setSize(850, 400)
            paint(view)
            val track = assertNotNull(view.featureBarHitCenterForTest(feature.name))
            val featureMenu = popupAt(view, track.first, track.second)
            assertEquals(5 to 9, doc.selectionStart to doc.selectionEnd)
            assertTrue(featureMenu.item("Validate Reading Frame").isEnabled)
            featureMenu.item("Open in Features").doClick()
            assertEquals("Features", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
            assertEquals(1, content.featuresPanel.selectedFeatureRow())
            assertEquals(5 to 9, doc.selectionStart to doc.selectionEnd)
            descendants(content.featuresPanel, JButton::class.java).single { it.text == "Design primers…" }.doClick()
            assertEquals("Primers", content.analysisPanel.selectedTool())
            assertEquals("41" to "100", content.primersPanel.rangeFields())
            content.analysisPanel.selectTool("Search")
            val firstTab = content.docTabs.selectedIndex
            content.openSequence(Seq("other", "TGCA".repeat(20)))
            content.docTabs.selectedIndex = firstTab
            content.analysisPanel.selectTool("Primers")
            assertEquals("41" to "100", content.primersPanel.rangeFields())

            val map = content.plasmidMapPanel
            map.setSize(700, 500)
            map.doLayout()
            val canvas = map.canvasForTest()
            canvas.size = canvas.preferredSize
            paint(canvas)
            val arc = assertNotNull(map.featureArcHitCenterForTest(feature.name))
            val label = assertNotNull(map.featureLabelHitCenterForTest(feature.name))
            for ((x, y) in listOf(arc, label)) {
                val menu = popupAt(canvas, x, y)
                assertTrue(menu.item("Edit Feature…").isEnabled)
                (menu.item("Use Feature Span In") as JMenu).item("Search").doClick()
                assertEquals(doc.seq.sub(feature.start, feature.end),
                    analysisField(content, "analysisSearchPattern", JTextField::class.java).text)
                assertEquals(5 to 9, doc.selectionStart to doc.selectionEnd)
            }
        } finally {
            content.dispose()
        }
    }

    @Test
    fun unavailableAndStaleTargetsCannotStartAWorkflow() = onEdt {
        val content = InstaGeneContent()
        try {
            val view = content.sequenceView
            content.openSequence(Seq(""))
            assertTrue(popupAt(view).components.filterIsInstance<JMenu>().isEmpty())

            val protein = content.openSequence(Seq("protein", "MKT", kind = SeqKind.PROTEIN))
            protein.select(0, 3)
            val menu = popupAt(view).item("Use Selection In") as JMenu
            assertEquals(listOf("Search"), menu.menuComponents.filterIsInstance<JMenuItem>().map { it.text })
            val search = menu.item("Search")
            protein.select(0, 2)
            content.toolTabs.selectedIndex = content.toolTabs.indexOfTab("Sequence")
            search.doClick()
            assertEquals("Sequence", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))

            val stale = popupAt(view).item("Open Selection as New Sequence")
            val next = content.openSequence(Seq("next", "ACGT"))
            stale.doClick()
            assertSame(next, content.doc)
        } finally {
            content.dispose()
        }
    }

    @Test
    fun toolTablesExposeContextMenusWithTooltips() = onEdt {
        val prefs = Prefs().apply {
            update { it.copy(digestCuttersOnly = false) }
        }
        val doc = SeqDocument(
            Seq(
                name = "menu-test",
                bases = "GAATTCGGATCCGAATTCACGTACGTACGTACGT",
                features = listOf(Feature("geneA", "gene", 1, 7)),
            )
        )
        val digest = DigestPanel(doc, { _: Seq -> }, { _, _ -> }, prefs)
        val panels = listOf(
            LibraryPanel(prefs, doc, SequenceView(doc)) { _ -> }.apply {
                addItem(SavedItem(SavedKind.FRAGMENT, "insert", "ACGT"))
            },
            FeaturesPanel(doc, prefs) { _, _ -> },
            PrimersPanel(doc, prefs),
            digest,
            AnalysisPanel(doc, {}, { _, _ -> }),
            EditHistoryPanel(EditRecorder().apply {
                val root = Files.createTempDirectory("history-menu").toFile()
                SeqProject.create(root).save()
                setProject(SeqProject.open(root), created = false)
            }),
        )

        val tables = panels.flatMap { descendants(it, JTable::class.java) }
        assertTrue(tables.isNotEmpty(), "expected GUI tables to inspect")
        tables.forEach { table ->
            popupClick(table, if (table.rowCount > 0) 0 else -1)
            val popup = table.componentPopupMenu
            assertNotNull(popup, "table '${table.columnName(0)}' should expose a context menu")
            assertMenuTooltips(popup)
        }
        digest.dispose()
    }

    @Test
    fun tableRightClickSelectsTheClickedRowBeforeShowingMenu() = onEdt {
        val prefs = Prefs()
        val doc = SeqDocument(Seq(bases = "ACGTACGT"))
        val panel = LibraryPanel(prefs, doc, SequenceView(doc)) { _ -> }
        panel.addItem(SavedItem(SavedKind.FRAGMENT, "first", "AAAA"))
        panel.addItem(SavedItem(SavedKind.FRAGMENT, "second", "CCCC"))
        val table = panel.libraryTable

        table.clearSelection()
        popupClick(table, 1)

        assertEquals(1, table.selectedRow)
        assertMenuTooltips(table.componentPopupMenu)
        assertTrue(
            table.componentPopupMenu.components.filterIsInstance<JMenuItem>().any { it.text == "Open as sequence" },
            "library context menu should include row actions",
        )
    }

    @Test
    fun projectTreeContextMenuItemsHaveTooltips() {
        val root = Files.createTempDirectory("project-menu").toFile()
        val file = File(root, "a.fasta").apply { writeText(">a\nAAAA\n") }
        SeqProject.create(root).save()
        val result = java.util.concurrent.CompletableFuture<Unit>()
        onEdt {
            val panel = ProjectTreePanel({}, {}, {}, { emptyList() })
            panel.setProject(SeqProject.open(root))
            panel.whenTreeReady {
                runCatching {
                    panel.reveal(file)
                    popupClick(panel.tree)
                    assertMenuTooltips(panel.tree.componentPopupMenu)
                }.fold({ result.complete(Unit) }, { result.completeExceptionally(it) })
            }
        }
        result.get(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun JTable.columnName(column: Int): String =
        if (column in 0 until columnCount) getColumnName(column) else javaClass.simpleName

    private fun <T : Component> analysisField(content: InstaGeneContent, name: String, type: Class<T>): T =
        descendants(content.analysisPanel, type).single { it.name == name }

    private fun popupAt(component: JComponent, x: Int = 1, y: Int = 1): JPopupMenu {
        val event = MouseEvent(component, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, true, MouseEvent.BUTTON3)
        component.mouseListeners.forEach { it.mouseReleased(event) }
        return assertNotNull(component.componentPopupMenu)
    }

    private fun JPopupMenu.item(name: String): JMenuItem = components.filterIsInstance<JMenuItem>().single { it.text == name }

    private fun JMenu.item(name: String): JMenuItem = popupMenu.item(name)

    private fun paint(component: JComponent) {
        val image = BufferedImage(component.width, component.height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            component.paint(graphics)
        } finally {
            graphics.dispose()
        }
    }

    private fun popupClick(table: JTable, row: Int) {
        table.setSize(600, (table.rowCount.coerceAtLeast(1) + 1) * table.rowHeight)
        val y = if (row >= 0) row * table.rowHeight + table.rowHeight / 2 else table.rowHeight / 2
        val event = MouseEvent(
            table,
            MouseEvent.MOUSE_RELEASED,
            System.currentTimeMillis(),
            0,
            1,
            y,
            1,
            true,
            MouseEvent.BUTTON3,
        )
        table.mouseListeners
            .filter {
                it.javaClass.name.contains("ContextMenus") ||
                    it.javaClass.name.contains("NcbiAnalysisPanel")
            }
            .forEach { it.mouseReleased(event) }
    }

    private fun popupClick(tree: JTree) {
        tree.setSize(600, 400)
        tree.doLayout()
        val row = tree.selectionRows?.firstOrNull() ?: 0
        val bounds = tree.getRowBounds(row)
        val event = MouseEvent(
            tree,
            MouseEvent.MOUSE_RELEASED,
            System.currentTimeMillis(),
            0,
            bounds.x + 2,
            bounds.y + bounds.height / 2,
            1,
            true,
            MouseEvent.BUTTON3,
        )
        tree.dispatchEvent(event)
    }

    private fun assertMenuTooltips(popup: JPopupMenu?) {
        assertNotNull(popup, "context menu should exist")
        val items = popup.components.filterIsInstance<JMenuItem>()
        assertTrue(items.isNotEmpty(), "context menu should contain at least one item")
        items.forEach { item ->
            assertEquals(
                true,
                item.toolTipText?.isNotBlank(),
                "menu item '${item.text}' should have a tooltip",
            )
        }
    }

    private fun <T : Component> descendants(root: Component, type: Class<T>): List<T> {
        val found = ArrayList<T>()
        fun visit(component: Component) {
            if (type.isInstance(component)) found += type.cast(component)
            if (component is Container) component.components.forEach(::visit)
        }
        visit(root)
        return found
    }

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
}
