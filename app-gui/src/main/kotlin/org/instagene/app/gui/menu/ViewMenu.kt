package org.instagene.app.gui.menu

import org.instagene.app.gui.analysis.common.DIGEST_TOOL
import org.instagene.app.gui.analysis.common.PRIMERS_TOOL
import org.instagene.app.gui.component.printVectorView
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.tool.sequence.SequenceView
import org.instagene.core.sequence.SeqKind
import java.awt.event.KeyEvent
import javax.swing.*

class ViewMenu(
    private val doc: SeqDocument,
    private val sequenceView: SequenceView,
    private val isFileBrowserVisible: () -> Boolean = { true },
    private val onFileBrowserVisible: (Boolean) -> Unit = {},
    private val onSelectToolTab: ((String) -> Unit)? = null,
    private val isSplitViewActive: () -> Boolean = { false },
    private val onToggleSplitView: () -> Unit = {},
) {

    private val complementItem = JCheckBoxMenuItem("Show Complement Strand", true)
    private val translationItem = JCheckBoxMenuItem("Show Translation", false)
    private val historyColorsItem = JCheckBoxMenuItem("Show Recent Change Color", false)
    private val splitViewItem = JCheckBoxMenuItem("Split View").apply {
        toolTipText = "Show the map and sequence editor together."
        addActionListener { onToggleSplitView() }
    }

    init {
        doc.addListener { _, reason ->
            if (reason == SeqDocument.Reason.SEQUENCE) updateEnabled()
        }
        updateEnabled()
    }

    /** Complement and translation tracks only exist for DNA/RNA sequences. */
    private fun updateEnabled() {
        val nucleotide = doc.seq.kind != SeqKind.PROTEIN
        complementItem.isEnabled = nucleotide
        translationItem.isEnabled = nucleotide
    }

    fun create(): JMenu {
        return JMenu("View").apply {
            mnemonic = KeyEvent.VK_V

            add(complementItem.apply {
                addActionListener {
                    sequenceView.showComplement = isSelected
                }
            })
            add(translationItem.apply {
                addActionListener {
                    sequenceView.showTranslation = isSelected
                }
            })
            add(historyColorsItem.apply {
                toolTipText = "Highlight bases changed by the most recent edit, undo, or redo."
                addActionListener { sequenceView.showHistoryColors = isSelected }
            })
            addSeparator()
            add(createZoomInItem())
            add(createZoomOutItem())
            add(createResetZoomItem())
            addSeparator()
            syncSplitView()
            add(splitViewItem)
            add(createPanelsMenu())
            add(JMenuItem("Print Sequence View…").apply {
                addActionListener {
                    onSelectToolTab?.invoke("Sequence")
                    SwingUtilities.invokeLater { printVectorView(sequenceView, doc.seq.name.ifBlank { "Sequence" }) }
                }
            })
            addSeparator()
            syncFileBrowser()
            add(fileBrowserItem)
            addSeparator()
            add(createFullScreenItem())
        }
    }

    /**
     * The "Show File Browser" toggle. A single persistent instance, kept in
     * step with the browser's actual (minimized/expanded) state via
     * [syncFileBrowser].
     */
    private val fileBrowserItem = JCheckBoxMenuItem("Show File Browser", isFileBrowserVisible()).apply {
        accelerator = menuShortcut(KeyEvent.VK_B)
        addActionListener { onFileBrowserVisible(isSelected) }
    }

    /** Reflects the project browser's current state in [fileBrowserItem]. */
    fun syncFileBrowser() {
        fileBrowserItem.isSelected = isFileBrowserVisible()
    }

    /** Reflects the workspace card currently shown by the editor. */
    fun syncSplitView() {
        splitViewItem.isSelected = isSplitViewActive()
    }

    /** Navigation to each of the main tool tabs below the sequence editor. */
    private fun createPanelsMenu(): JMenu = JMenu("Panels").apply {
        listOf(
            "Info", "Map", "Sequence", "Features", "Library",
            "Analysis", "History", PRIMERS_TOOL, DIGEST_TOOL,
        ).forEach { name ->
            add(JMenuItem(name).apply {
                addActionListener { onSelectToolTab?.invoke(name) }
            })
        }
    }

    private fun createZoomInItem(): JMenuItem {
        return JMenuItem("Zoom In", KeyEvent.VK_PLUS).apply {
            accelerator = menuShortcut(KeyEvent.VK_PLUS)
            addActionListener {
                val current = sequenceView.fontSize()
                sequenceView.setFontSize(current + 1)
            }
        }
    }

    private fun createZoomOutItem(): JMenuItem {
        return JMenuItem("Zoom Out", KeyEvent.VK_MINUS).apply {
            accelerator = menuShortcut(KeyEvent.VK_MINUS)
            addActionListener {
                val current = sequenceView.fontSize()
                sequenceView.setFontSize(current - 1)
            }
        }
    }

    private fun createResetZoomItem(): JMenuItem {
        return JMenuItem("Reset Zoom", KeyEvent.VK_0).apply {
            accelerator = menuShortcut(KeyEvent.VK_0)
            addActionListener {
                sequenceView.resetZoom()
            }
        }
    }

    private fun createFullScreenItem(): JMenuItem {
        return JMenuItem("Full Screen", KeyEvent.VK_F11).apply {
            accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0)
            addActionListener {
                JOptionPane.showMessageDialog(
                    null,
                    "Full screen mode is not yet implemented.",
                    "Full Screen",
                    JOptionPane.INFORMATION_MESSAGE,
                )
            }
        }
    }
}
