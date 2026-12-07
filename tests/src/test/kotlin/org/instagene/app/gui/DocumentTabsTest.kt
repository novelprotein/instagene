package org.instagene.app.gui

import org.instagene.app.gui.menu.FileMenu
import org.instagene.app.gui.menu.ViewMenu
import org.instagene.app.gui.prefs.AnalysisDefaults
import org.instagene.app.gui.prefs.Prefs
import org.instagene.core.project.ProjectImportedRecord
import org.instagene.core.project.ProjectLayout
import org.instagene.core.project.SeqProject
import org.instagene.core.sequence.Seq
import java.awt.BorderLayout
import java.awt.event.MouseEvent
import java.io.File
import java.nio.file.Files
import javax.swing.*
import javax.swing.plaf.basic.BasicSplitPaneUI
import kotlin.math.abs
import kotlin.test.*

/**
 * Multi-document editing: tabs open, switch, mark dirty and close, with the
 * shared tool panels rebinding to whichever document is active.
 */
class DocumentTabsTest {

    @Test
    fun segmentedAnnotationsSurviveEditUndoAndGenBankReopen() = onEdt {
        val reverse = org.instagene.core.sequence.Strand.REVERSE
        val segments = listOf(
            org.instagene.core.sequence.FeatureSegment(0, 2, reverse),
            org.instagene.core.sequence.FeatureSegment(6, 8, reverse),
        )
        val feature = org.instagene.core.sequence.Feature(
            "joined", start = 0, end = 8, strand = reverse, segments = segments,
            qualifiers = mapOf("note" to listOf("segmented")),
        )
        val source = Seq(
            name = "roundtrip", bases = "ACGTACGT", topology = org.instagene.core.sequence.Topology.CIRCULAR,
            features = listOf(feature)
        )
        val document = org.instagene.app.gui.document.SeqDocument(source)
        document.mutate("insert") { it.insertAt(4, "AA") }
        assertEquals(listOf(0 to 2, 8 to 10), document.seq.features.single().segments.map { it.start to it.end })
        assertTrue(document.undo())
        assertEquals(source, document.seq)
        assertTrue(document.redo())
        val path = Files.createTempFile("joined-annotation", ".gb").toFile()
        val reopened = try {
            path.writeText(org.instagene.core.io.GenBank.write(document.seq))
            (org.instagene.app.gui.file.FileOpenService.load(path) as org.instagene.app.gui.file.OpenedFile.Sequence).sequence
        } finally {
            path.delete()
        }
        val saved = reopened.features.single()
        assertEquals(feature.name, saved.name)
        assertEquals(reverse, saved.strand)
        assertEquals(document.seq.features.single().segments, saved.segments)
        assertEquals(listOf("segmented"), saved.qualifiers["note"])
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

    /** Pumps the EDT until [condition] holds or the timeout elapses. */
    private fun awaitEdt(timeoutMs: Long = 60_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (SwingUtilities.isEventDispatchThread()) {
                if (condition()) return true
                Thread.sleep(10)
            } else {
                SwingUtilities.invokeAndWait { }
                if (condition()) return true
                Thread.sleep(10)
            }
        }
        return condition()
    }

    /** Moves the browser divider and finishes the same way as a user drag. */
    private fun dragBrowserDividerTo(content: InstaGeneContent, width: Int) {
        content.projectSplit.dividerLocation = width
        val divider = (content.projectSplit.ui as BasicSplitPaneUI).divider
        divider.dispatchEvent(
            MouseEvent(
                divider,
                MouseEvent.MOUSE_RELEASED,
                System.currentTimeMillis(),
                0,
                0,
                0,
                1,
                false,
            ),
        )
    }

    @Test
    fun tabsOpenSwitchMarkDirtyAndClose() {
        onEdt {
            val content = InstaGeneContent()
            val first = content.activeDocument
            assertEquals(1, content.docTabs.tabCount)
            assertEquals("Untitled", content.tabLabelText(first))

            // Opening a sequence adds a tab and makes it active.
            val second = content.openSequence(Seq(bases = "ACGT", name = "tab2"))
            assertEquals(2, content.docTabs.tabCount)
            assertSame(second, content.activeDocument)
            assertEquals("tab2", content.tabLabelText(second))

            // The shared panels follow the active document.
            assertEquals("4 bp", content.infoPanel.lengthLabel.text)

            // Switching tabs re-binds the panels to the other document.
            content.docTabs.selectedIndex = 0
            assertSame(first, content.activeDocument)
            assertEquals("0 bp", content.infoPanel.lengthLabel.text)
            content.docTabs.selectedIndex = 1
            assertSame(second, content.activeDocument)
            assertEquals("4 bp", content.infoPanel.lengthLabel.text)

            // Unsaved edits mark the tab title.
            second.mutate("edit") { it.insertAt(0, "G") }
            assertEquals("tab2 *", content.tabLabelText(second))

            // Closing removes the tab; the remaining one stays active.
            assertTrue(content.closeTab(second, force = true))
            assertEquals(1, content.docTabs.tabCount)
            assertSame(first, content.activeDocument)
        }
    }

    @Test
    fun inlineSplitToggleSwitchesBetweenSequenceAndSplitView() {
        onEdt {
            val content = InstaGeneContent()
            try {
                content.newDocument()
                content.toolTabs.selectedIndex = content.toolTabs.indexOfTab("Sequence")

                content.toggleSplitView()
                assertEquals("Sequence", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))

                content.toggleSplitView()
                assertEquals("Sequence", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))

                content.toolTabs.selectedIndex = content.toolTabs.indexOfTab("Map")
                content.toggleSplitView()
                assertEquals("Map", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
                content.toggleSplitView()
                assertEquals("Map", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
            } finally {
                content.dispose()
            }
        }
    }

    @Test
    fun fileExitRequestsTheWindowCloseLifecycle() {
        var closeRequests = 0
        val content = onEdt {
            InstaGeneContent(onRequestClose = { closeRequests++ })
        }

        try {
            onEdt {
                val fileMenu = (0 until content.menuBar.menuCount).mapNotNull { content.menuBar.getMenu(it) }
                    .firstOrNull { it.text == "File" } ?: fail("File menu missing")
                val exit = fileMenu.menuComponents
                    .filterIsInstance<JMenuItem>()
                    .firstOrNull { it.text == "Exit" }
                    ?: fail("Exit menu item missing")
                exit.doClick()
                assertEquals(1, closeRequests)
            }
        } finally {
            onEdt { content.dispose() }
        }
    }

    @Test
    fun closingTheLastTabShowsTheWelcomeScreen() {
        onEdt {
            val content = InstaGeneContent()
            // The window starts in the welcome state with nothing open; opening
            // a fresh document moves it to the working view.
            assertEquals(0, content.docTabs.tabCount, "welcome state must start with no tabs")
            val doc = content.newDocument()
            assertEquals(1, content.docTabs.tabCount)
            assertTrue(content.closeTab(doc, force = true))
            assertEquals(0, content.docTabs.tabCount, "closing the last tab must not open a fresh document")
            assertFalse(content.exitPending, "closing the last tab must not exit the program")
        }
    }

    @Test
    fun tabCloseButtonClosesTheTab() {
        onEdt {
            val content = InstaGeneContent()
            val first = content.activeDocument
            content.openSequence(Seq(bases = "ACGT", name = "tab2"))
            assertEquals(2, content.docTabs.tabCount)

            val close = (content.docTabs.getTabComponentAt(1) as JPanel).getComponent(1) as JButton
            close.doClick()

            assertEquals(1, content.docTabs.tabCount, "close button did not remove the tab")
            assertSame(first, content.activeDocument)
        }
    }

    @Test
    fun documentTabsDoNotReserveSpaceBeforeToolTabs() {
        onEdt {
            val content = InstaGeneContent()
            content.newDocument()
            content.setSize(1000, 700)
            content.doLayout()
            content.docTabs.doLayout()

            val tabBounds = content.docTabs.ui.getTabBounds(content.docTabs, 0)
            assertTrue(
                content.docTabs.height <= tabBounds.y + tabBounds.height + 1,
                "document tabs must only occupy their tab strip, not an empty content margin",
            )
        }
    }

    @Test
    fun openingTheSameFileReusesItsTab() {
        val file = Files.createTempFile("seq", ".fasta").toFile()
        file.writeText(">seq\nACGTACGT\n")
        file.deleteOnExit()

        val content = onEdt { InstaGeneContent() }
        onEdt { content.openFileInTab(file) }
        assertTrue(awaitEdt { content.activeDoc?.file == file }, "file was never opened")

        val tab = content.activeDoc
        onEdt { content.openFileInTab(file) }
        assertEquals(1, content.docTabs.tabCount, "re-opening an open file must reuse its tab, not create another")
        assertSame(tab, content.activeDoc)
    }

    @Test
    fun openingMultiRecordFileCreatesSeparateSaveDestinations() {
        val file = Files.createTempFile("records", ".fasta").toFile()
        val copy = Files.createTempFile("record-copy", ".fasta").toFile()
        try {
            val original = ">first\nACGT\n>second\nTGCATG\n"
            file.writeText(original)
            val content = onEdt { InstaGeneContent() }
            onEdt { content.openFileInTab(file) }
            assertTrue(awaitEdt { content.docTabs.tabCount == 2 })
            onEdt {
                for ((index, name) in listOf("first", "second").withIndex()) {
                    content.docTabs.selectedIndex = index
                    assertEquals(name, content.activeDocument.seq.name)
                    assertNull(content.activeDocument.file)
                    assertEquals(file.absoluteFile.normalize().path, content.activeDocument.seq.metadata["SOURCE_FILE"])
                }
                val menu = FileMenu(null, content.activeDocument)
                menu.saveToFile(file)
                menu.saveToFile(copy)
            }
            assertTrue(awaitEdt { content.activeDocument.file == copy })
            assertEquals(original, file.readText())
            assertTrue(copy.readText().contains("TGCATG"))
        } finally {
            file.delete()
            copy.delete()
        }
    }

    @Test
    fun originalToolPositionsRestoreAndRoundTripAfterMovingThePanels() = onEdt {
        val prefs = Prefs().apply {
            update { it.copy(activeTab = 8, analysisDefaults = AnalysisDefaults(lastTool = "Enzymes")) }
        }
        val content = InstaGeneContent(prefs = prefs)
        try {
            assertEquals("Analysis", content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
            assertEquals("Restriction Digest", content.analysisPanel.selectedTool())
            content.analysisPanel.selectTool("Primers")
            assertEquals(4, prefs.value.activeTab)
            content.analysisPanel.selectTool("Enzymes")
            assertEquals("Enzyme Reports", content.analysisPanel.selectedTool())
            assertEquals(6, prefs.value.activeTab)
            for ((position, tab, analysisTool) in listOf(
                Triple(4, "Analysis", "Primers"),
                Triple(5, "Library", null),
                Triple(7, "History", null),
                Triple(8, "Analysis", "Restriction Digest"),
            )) {
                val root = Files.createTempDirectory("tool-layout").toFile()
                SeqProject.create(root).apply {
                    setLayout(ProjectLayout(activeToolTab = position))
                    save()
                }
                content.openProjectAt(root)
                assertEquals(tab, content.toolTabs.getTitleAt(content.toolTabs.selectedIndex))
                if (analysisTool != null) assertEquals(analysisTool, content.analysisPanel.selectedTool())
                assertEquals(position, SeqProject.open(root).manifest.layout.activeToolTab)
            }
        } finally {
            content.dispose()
        }
    }

    @Test
    fun openingAProjectRestoresItsDocumentsActiveTabAndLayout() {
        val root = Files.createTempDirectory("proj").toFile()
        val a = File(root, "a.fasta").apply { writeText(">a\nAAAA\n") }
        val b = File(root, "b.fasta").apply { writeText(">b\nCCCC\n") }
        root.deleteOnExit()
        a.deleteOnExit()
        b.deleteOnExit()

        SeqProject.create(root).apply {
            addDocument(a)
            addDocument(b)
            setActive(b)
            setLayout(ProjectLayout(activeToolTab = 3, treeSplitRatio = 0.4))
            save()
        }

        val content = onEdt { InstaGeneContent() }
        onEdt {
            content.setSize(1000, 700)
            content.doLayout()
        }
        content.openProjectAt(root)
        assertTrue(awaitEdt { content.docTabs.tabCount == 2 }, "project documents were not loaded")

        val active = content.activeDocument
        assertEquals("b.fasta", active.file?.name)
        val tabs = (0 until content.toolTabs.tabCount).map { "${it}:${content.toolTabs.getTitleAt(it)}" }
        assertEquals(3, content.toolTabs.selectedIndex, "project layout tab was not restored: tabs=$tabs")
        onEdt {
            content.fileBrowserToggle.doClick()
            content.projectSplit.doLayout()
            assertTrue(
                abs(content.projectSplit.dividerLocation - 400) <= 2,
                "expanding must restore the project's 40% browser split",
            )

            content.setSize(1200, 700)
            content.doLayout()
            content.projectSplit.doLayout()
            assertTrue(
                abs(content.projectSplit.dividerLocation - 400) <= 2,
                "the project ratio must be converted once, then kept as a fixed width",
            )
        }
    }

    @Test
    fun restoresAndReloadsTheSelectedImportedRecordWithoutBindingItsSourceForSave() {
        val root = Files.createTempDirectory("instagene-project-records").toFile()
        val source = root.resolve("reads.fa").apply { writeText(">first\nAAAA\n>chosen\nCCCC\n") }
        val record = ProjectImportedRecord("reads.fa", 1, "chosen", 0)
        SeqProject.create(root).apply { setImportedRecords(listOf(record), record); save() }
        val content = onEdt { InstaGeneContent() }
        try {
            onEdt { content.openProjectAt(root) }
            assertTrue(awaitEdt { content.docTabs.tabCount == 1 })
            val document = onEdt { content.activeDocument }
            assertEquals("chosen", document.seq.name)
            assertNull(document.file)
            source.writeText(">chosen\nCCCC\n>first\nAAAA\n")
            onEdt { content.reloadProjectFromDisk() }
            assertTrue(awaitEdt { SeqProject.open(root).manifest.importedRecords.single().index == 0 })
            assertNull(document.file)
            assertEquals(0, SeqProject.open(root).manifest.importedRecords.single().index)

            source.writeText(">first\nTTTT\n")
            onEdt { content.reloadProjectFromDisk() }
            assertTrue(awaitEdt { content.projectReloadStatus().contains("unavailable") })
            assertEquals("CCCC", document.seq.bases)
        } finally {
            onEdt { content.dispose() }
            root.deleteRecursively()
        }
    }

    @Test
    fun projectManifestPersistsTabSetAndDirtyStateSurvivesInTabs() {
        val root = Files.createTempDirectory("proj").toFile()
        val a = File(root, "a.fasta").apply { writeText(">a\nAAAA\n") }
        root.deleteOnExit()
        a.deleteOnExit()

        SeqProject.create(root).apply {
            addDocument(a)
            setActive(a)
            save()
        }

        val content = onEdt { InstaGeneContent() }
        content.openProjectAt(root)
        assertTrue(awaitEdt { content.activeDoc?.file == a })

        // Editing marks the active tab as dirty, and the marker remains after
        // switching tabs without saving.
        val doc = content.activeDocument
        onEdt { doc.mutate("edit") { it.insertAt(0, "G") } }
        assertTrue(content.tabLabelText(doc).contains("*"))
        assertSame(doc, content.activeDocument)
        assertTrue(doc.isDirty)

        // Reopening the project restores the same document from disk; unsaved
        // edits are never silently persisted.
        val reopened = onEdt { InstaGeneContent() }
        reopened.openProjectAt(root)
        assertTrue(awaitEdt { reopened.activeDoc?.file == a })
        assertEquals("AAAA", reopened.activeDocument.seq.bases)
        assertFalse(reopened.activeDocument.isDirty, "unsaved edits must not be silently persisted")
    }

    @Test
    fun projectReloadRefreshesCleanTabsAndPreservesDirtyConflictTabs() {
        val root = Files.createTempDirectory("instagene-reload-project").toFile()
        val file = File(root, "a.fasta").apply { writeText(">a\nAAAA\n") }
        SeqProject.create(root).apply {
            addDocument(file)
            setActive(file)
            save()
        }
        val content = onEdt { InstaGeneContent() }
        onEdt { content.openProjectAt(root) }
        assertTrue(awaitEdt { content.activeDoc?.file == file }, "project file was not opened")
        val document = content.activeDocument
        onEdt { content.projectTreePanel.stopWatching() }

        val firstRevision = file.lastModified()
        file.writeText(">a\nCCCC\n")
        file.setLastModified(firstRevision + 2_000)
        onEdt { content.reloadProjectFromDisk() }
        assertTrue(
            awaitEdt { document.seq.bases == "CCCC" && content.projectReloadStatus().contains("reloaded 1 clean file") },
            "clean tab was not refreshed from disk: ${content.projectReloadStatus()}",
        )
        assertFalse(document.isDirty)

        onEdt { document.mutate("local edit") { it.insertAt(0, "T") } }
        val secondRevision = file.lastModified()
        file.writeText(">a\nGGGG\n")
        file.setLastModified(secondRevision + 2_000)
        onEdt { content.reloadProjectFromDisk() }
        assertTrue(
            awaitEdt { content.projectReloadStatus().contains("preserved 1 local change") },
            "dirty tab was not reported as a conflict: ${content.projectReloadStatus()}",
        )
        assertEquals("TCCCC", document.seq.bases, "disk content must not overwrite local unsaved edits")
        assertTrue(document.isDirty)
        onEdt { content.dispose() }
    }

    @Test
    fun welcomeStateShowsOpenOptionsAndLeavesWhenADocumentOpens() {
        onEdt {
            val content = InstaGeneContent()
            assertEquals(0, content.docTabs.tabCount, "no file to open means the welcome state")
            assertNull(content.activeDoc)

            // The empty-state menu bar still shows the full set of top-level
            // options; the sequence-only ones are merely disabled.
            val menus = (0 until content.menuBar.menuCount).map { content.menuBar.getMenu(it)!!.text }
            assertEquals(listOf("File", "Edit", "View", "Project", "Tools", "Command", "Actions", "Help"), menus, "all top-level menus must be present")
            val menusByName = (0 until content.menuBar.menuCount).mapNotNull { content.menuBar.getMenu(it) }.associateBy { it.text }
            val edit = menusByName.getValue("Edit")
            val view = menusByName.getValue("View")
            val project = menusByName.getValue("Project")
            val actions = menusByName.getValue("Actions")
            val tools = menusByName.getValue("Tools")
            assertFalse(edit.isEnabled, "Edit must be disabled with no document open")
            assertTrue(view.isEnabled, "View must stay enabled so themes and the file browser can be changed")
            assertTrue(project.isEnabled, "Project menu stays enabled so new projects can be opened")
            assertFalse(actions.isEnabled, "Actions must be disabled with no document open")
            assertFalse(tools.isEnabled, "Tools must be disabled with no document open")
            assertEquals(
                listOf("Show File Browser"),
                view.menuComponents.filterIsInstance<JMenuItem>().map { it.text },
                "welcome View menu must expose the browser control without sequence-only actions",
            )

            // "New Document" moves the window into the working view.
            content.welcomePanel.newDocumentButton.doClick()
            assertEquals(1, content.docTabs.tabCount)
            assertNotNull(content.activeDoc, "New Document must open a fresh document")
        }
    }

    @Test
    fun fileBrowserToggleMinimizesAndRestoresTheTree() {
        onEdt {
            val content = InstaGeneContent()
            // No project is open, so the browser starts minimized: it collapses
            // to a button-wide strip with no margins or divider, and the split
            // never widens on resize (resizeWeight 0), so no blank pane appears.
            assertFalse(content.fileBrowserVisible)
            assertFalse(content.fileBrowserTreeVisible)
            assertSame(content.fileBrowserPanel, content.projectSplit.leftComponent)
            assertEquals(0, content.projectSplit.dividerSize, "a minimized browser must hide the divider")
            assertEquals(0.0, content.projectSplit.resizeWeight, "a minimized browser must not take resize space")
            assertEquals(
                content.fileBrowserHeader.preferredSize.width,
                content.projectSplit.dividerLocation,
                "a minimized browser must collapse to the toggle width",
            )
            assertTrue(content.fileBrowserHeader.layout is BorderLayout, "the search header must use a non-wrapping layout")
            assertTrue(content.fileBrowserToggle.isShowing || content.fileBrowserToggle.isVisible, "the restore toggle must stay")

            content.fileBrowserToggle.doClick()
            assertTrue(content.fileBrowserVisible)
            assertTrue(content.fileBrowserTreeVisible)
            assertSame(content.fileBrowserHeader, content.fileBrowserToggle.parent)
            assertTrue(content.fileBrowserToggle.isShowing || content.fileBrowserToggle.isVisible)
            assertTrue(content.projectSplit.dividerSize > 0, "expanding must bring the divider back")
            assertEquals(0.0, content.projectSplit.resizeWeight, "the expanded browser must keep a fixed width")
            assertEquals(180, content.projectSplit.dividerLocation, "expanding must restore the saved tree width")
            assertTrue(content.fileBrowserHeader.isAncestorOf(content.projectSearchField))

            content.fileBrowserToggle.doClick()
            assertFalse(content.fileBrowserVisible)
            assertFalse(content.fileBrowserTreeVisible)
            assertEquals(0, content.projectSplit.dividerSize, "minimizing must hide the divider again")
            assertEquals(0.0, content.projectSplit.resizeWeight, "minimizing must drop the resize weight again")
            assertTrue(content.fileBrowserHeader.layout is BorderLayout, "the compact header must keep its non-wrapping layout")
        }
    }

    @Test
    fun expandedFileBrowserKeepsItsPixelWidthWhenTheWindowIsResized() {
        val content = onEdt {
            val content = InstaGeneContent()
            content.setSize(900, 600)
            content.doLayout()
            content.fileBrowserToggle.doClick()
            content.projectSplit.doLayout()

            dragBrowserDividerTo(content, 230)
            content.projectSplit.doLayout()
            assertEquals(230, content.projectSplit.dividerLocation)
            assertEquals(0, content.projectSplit.rightComponent.minimumSize.width)
            content
        }
        val initialHeight = onEdt { content.fileBrowserPanel.height }

        onEdt {
            content.setSize(1200, 700)
            content.doLayout()
            content.projectSplit.doLayout()
        }
        assertTrue(awaitEdt { content.projectSplit.dividerLocation == 230 })
        onEdt {
            assertEquals(230, content.projectSplit.dividerLocation, "growing the window must preserve the browser width")
            assertTrue(content.fileBrowserPanel.height > initialHeight, "the browser must fill the added height")

            content.setSize(760, 500)
            content.doLayout()
            content.projectSplit.doLayout()
        }
        assertTrue(awaitEdt { content.projectSplit.dividerLocation == 230 })
        onEdt {
            assertEquals(230, content.projectSplit.dividerLocation, "shrinking the window must preserve the browser width")
            assertTrue(content.fileBrowserPanel.height < initialHeight, "the browser must follow the reduced height")

            // A layout-driven clamp is not a user choice and must not replace
            // the desired width when space becomes available again.
            content.projectSplit.dividerLocation = 62
            content.setSize(1000, 650)
            content.doLayout()
            content.projectSplit.doLayout()
        }
        assertTrue(awaitEdt { content.projectSplit.dividerLocation == 230 })
        onEdt {
            assertEquals(230, content.projectSplit.dividerLocation, "a temporary layout clamp must be restored")

            content.fileBrowserToggle.doClick()
            content.setSize(1050, 650)
            content.doLayout()
            content.projectSplit.doLayout()
            assertEquals(content.fileBrowserHeader.preferredSize.width, content.projectSplit.dividerLocation)

            content.fileBrowserToggle.doClick()
            content.projectSplit.doLayout()
        }
        onEdt {
            assertEquals(230, content.projectSplit.dividerLocation, "restoring after a collapsed resize must preserve the browser width")

            // Theme changes replace the UI delegate and its divider. The drag
            // listener must follow the replacement divider.
            content.projectSplit.updateUI()
            dragBrowserDividerTo(content, 280)
            content.projectSplit.doLayout()
            content.setSize(1100, 700)
            content.doLayout()
            content.projectSplit.doLayout()
        }
        assertTrue(awaitEdt { content.projectSplit.dividerLocation == 280 })
        onEdt {
            assertEquals(280, content.projectSplit.dividerLocation, "a manually selected width must survive later resizes")
        }
    }

    @Test
    fun viewMenuBrowserToggleTracksTheActualBrowserState() {
        onEdt {
            val content = InstaGeneContent()
            val browserItem = showFileBrowserItem(content)

            // Empty state: the browser starts minimized and the View toggle agrees.
            assertFalse(content.fileBrowserVisible)
            assertFalse(browserItem.isSelected)

            // Minimizing via the header toggle flips the View toggle too.
            content.fileBrowserToggle.doClick()
            assertTrue(content.fileBrowserVisible)
            assertTrue(browserItem.isSelected)

            // Unchecking the View toggle minimizes the browser again.
            browserItem.doClick()
            assertFalse(content.fileBrowserVisible)
            assertFalse(content.fileBrowserToggle.isSelected)
        }
    }

    @Test
    fun viewMenuBrowserToggleTracksBrowserStateWithADocumentOpen() {
        onEdt {
            val content = InstaGeneContent()
            content.newDocument()
            val browserItem = showFileBrowserItem(content)

            assertFalse(content.fileBrowserVisible)
            assertFalse(browserItem.isSelected)

            content.fileBrowserToggle.doClick()
            assertTrue(browserItem.isSelected)

            browserItem.doClick()
            assertFalse(content.fileBrowserVisible)
            assertFalse(content.fileBrowserToggle.isSelected)
        }
    }

    private fun showFileBrowserItem(content: InstaGeneContent): JCheckBoxMenuItem {
        val viewMenu = (0 until content.menuBar.menuCount).mapNotNull { content.menuBar.getMenu(it) }
            .firstOrNull { it.text == "View" } ?: fail("View menu missing")
        return viewMenu.menuComponents.filterIsInstance<JCheckBoxMenuItem>()
            .first { it.text == "Show File Browser" }
    }

    @Test
    fun browserToggleLivesInItsHeaderAndTheToolbarIsGone() {
        onEdt {
            val content = InstaGeneContent()

            // The File Browser toggle moved into the toggleable header section
            // at the top of the file browser side panel.
            assertSame(content.fileBrowserToggle, content.fileBrowserHeader.components.first())
            assertSame(content.fileBrowserHeader, content.fileBrowserToggle.parent)
            assertTrue(content.fileBrowserHeader.isAncestorOf(content.projectSearchField))
            assertSame(content.fileBrowserPanel, content.fileBrowserHeader.parent)

            // The top toolbar is gone: the working view's top strip is the tab
            // strip itself, with no New/Open buttons of its own.
            val working = content.docTabs.parent
            val layout = working?.layout as? BorderLayout
            assertEquals(content.docTabs, layout?.getLayoutComponent(BorderLayout.NORTH), "tabs must be the working view's top")
            assertFalse(
                working.components.any { it is AbstractButton },
                "the working view must have no toolbar buttons",
            )
            assertFalse("New" in collectButtonTexts(content), "the New button must be removed")
        }
    }

    /** Every button label found in [container], recursively. */
    private fun collectButtonTexts(container: java.awt.Container): List<String> {
        val texts = ArrayList<String>()
        for (c in container.components) {
            if (c is AbstractButton) texts += c.text
            if (c is java.awt.Container) texts += collectButtonTexts(c)
        }
        return texts
    }

    @Test
    fun viewMenuTogglesTheFileBrowser() {
        onEdt {
            val content = InstaGeneContent()
            val doc = content.newDocument()
            val menu = ViewMenu(
                doc,
                content.sequenceView,
                isFileBrowserVisible = { content.fileBrowserVisible },
                onFileBrowserVisible = { content.setFileBrowserVisible(it) },
            ).create()
            val item = (0 until menu.menuComponentCount)
                .map { menu.getMenuComponent(it) }
                .filterIsInstance<JCheckBoxMenuItem>()
                .firstOrNull { it.text == "Show File Browser" }
            assertNotNull(item, "View menu must contain a Show File Browser item")

            // Selecting the item via the menu fires its action listener with the
            // checkbox's new state; drive the listener directly rather than
            // relying on doClick()'s press/release selection semantics.
            item.isSelected = false
            val listener = item.actionListeners.single()
            listener.actionPerformed(java.awt.event.ActionEvent(item, java.awt.event.ActionEvent.ACTION_PERFORMED, ""))
            assertFalse(content.fileBrowserVisible, "deselecting the View menu item must hide the browser")
        }
    }
}
