package org.instagene.app.gui.edit

import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.component.installRowContextMenu
import org.instagene.core.project.EditEntry
import org.instagene.core.project.EditKind
import org.instagene.core.project.HistoryCheckpoint
import org.instagene.core.project.HistoryHandoff
import java.awt.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.*
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableRowSorter
import javax.swing.tree.DefaultMutableTreeNode

/**
 * The Edit History tool tab: a read-only log of every change recorded for the
 * current project, newest first. It is shared across documents like the other
 * tool tabs but bound to the project's [EditRecorder] rather than to the active
 * document, so it always shows the whole project.
 */
class EditHistoryPanel(
    private val recorder: EditRecorder,
    private val onOpenCheckpoint: (EditEntry) -> Unit = {},
) : JPanel(BorderLayout()) {

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private const val CARD_TABLE = "table"
        private const val CARD_HINT = "hint"

        private val KIND_COLORS = mapOf(
            EditKind.EDIT to Color(0x33, 0x77, 0xCC, 0x18),
            EditKind.UNDO to Color(0xE0, 0x8A, 0x2E, 0x18),
            EditKind.REDO to Color(0x3F, 0xA9, 0x6B, 0x18),
            EditKind.NEW to Color(0x2E, 0x8B, 0x57, 0x18),
            EditKind.OPEN to Color(0x99, 0x9C, 0xA0, 0x18),
            EditKind.CLOSE to Color(0xC0, 0x39, 0x2B, 0x10),
            EditKind.SAVE to Color(0x3F, 0xA9, 0x6B, 0x10),
            EditKind.SAVE_AS to Color(0x3F, 0xA9, 0x6B, 0x18),
            EditKind.PROJECT to Color(0x8A, 0x8F, 0x3C, 0x18),
        )
    }

    private val model = object : AbstractTableModel() {
        val rows = ArrayList<EditEntry>()
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = 3
        override fun getColumnName(column: Int): String = arrayOf("Time", "Document", "Change")[column]
        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = false
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any? {
            val entry = rows[rowIndex]
            return when (columnIndex) {
                0 -> TIME_FORMAT.format(Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault()))
                1 -> entry.doc ?: ""
                2 -> if (entry.detail == null) entry.label else "${entry.label} — ${entry.detail}"
                else -> null
            }
        }
    }

    private val filterField = JTextField().apply {
        toolTipText = "Filter history by text"
        columns = 20
    }

    /** The read-only history table; public so tests can inspect its rows. */
    val table = JTable(model).apply {
        val tableModel = this@EditHistoryPanel.model
        autoResizeMode = JTable.AUTO_RESIZE_LAST_COLUMN
        columnModel.getColumn(0).preferredWidth = 130
        columnModel.getColumn(1).preferredWidth = 180
        columnModel.getColumn(2).preferredWidth = 360
        tableHeader.reorderingAllowed = false
        rowHeight = rowHeight.coerceAtLeast(20)
        border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
        installRowContextMenu { row -> historyPopup(row) }
        setDefaultRenderer(Any::class.java, object : javax.swing.table.DefaultTableCellRenderer() {
            override fun getTableCellRendererComponent(
                table: JTable, value: Any?, isSelected: Boolean,
                hasFocus: Boolean, row: Int, column: Int,
            ): Component {
                val c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
                if (!isSelected) {
                    val modelRow = table.convertRowIndexToModel(row)
                    val kind = tableModel.rows.getOrNull(modelRow)?.kind
                    val bg = KIND_COLORS[kind]
                    c.background = bg ?: table.background
                }
                return c
            }
        })
    }

    private val sorter = TableRowSorter(model)

    private val hint = JLabel("No project edits recorded yet.", JLabel.CENTER).apply {
        font = font.deriveFont(Font.ITALIC)
        foreground = Color.GRAY
    }

    private val cards = JPanel(CardLayout()).apply {
        add(JScrollPane(table), CARD_TABLE)
        add(hint, CARD_HINT)
    }

    init {
        table.rowSorter = sorter
        val topBar = JPanel(BorderLayout(4, 0)).apply {
            add(JLabel("Filter:"), BorderLayout.WEST)
            add(filterField, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                add(JButton("Checkpoints").apply {
                    addActionListener { showCheckpoints(HistoryHandoff.fromEntries(recorder.entries)) }
                })
                add(JButton("Export history…").apply { addActionListener { transferHistory(exporting = true) } })
                add(JButton("Open history…").apply { addActionListener { transferHistory(exporting = false) } })
                add(JButton("Print history…").apply {
                    addActionListener {
                        runCatching { table.print() }.onFailure {
                            JOptionPane.showMessageDialog(
                                this@EditHistoryPanel,
                                it.message,
                                "Print history",
                                JOptionPane.ERROR_MESSAGE
                            )
                        }
                    }
                })
            }, BorderLayout.EAST)
            border = BorderFactory.createEmptyBorder(4, 4, 0, 4)
        }
        add(topBar, BorderLayout.NORTH)
        add(cards, BorderLayout.CENTER)
        filterField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = applyFilter()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = applyFilter()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = applyFilter()
        })
        recorder.addListener { refresh() }
        refresh()
    }

    private fun applyFilter() {
        val text = filterField.text.trim()
        if (text.isEmpty()) {
            sorter.rowFilter = null
        } else {
            sorter.rowFilter = RowFilter.regexFilter("(?i)${Regex.escape(text)}")
        }
    }

    private class CheckpointNode(val checkpoint: HistoryCheckpoint) : DefaultMutableTreeNode(
        checkpoint.entry.label.ifBlank { "Checkpoint ${checkpoint.id + 1}" },
    )

    private fun showCheckpoints(handoff: HistoryHandoff) {
        if (handoff.checkpoints.isEmpty() && handoff.currentSequence == null) {
            JOptionPane.showMessageDialog(this, "No restorable checkpoints are available.")
            return
        }
        val root = DefaultMutableTreeNode("History checkpoints")
        val documents = mutableMapOf<String, DefaultMutableTreeNode>()
        val nodes = mutableMapOf<Int, CheckpointNode>()
        for (checkpoint in handoff.checkpoints) {
            val document = checkpoint.entry.doc.orEmpty().ifBlank { "Untitled document" }
            val group = documents.getOrPut(document) { DefaultMutableTreeNode(document).also(root::add) }
            val node = CheckpointNode(checkpoint)
            (nodes[checkpoint.parentId] ?: group).add(node)
            nodes[checkpoint.id] = node
        }
        val tree = JTree(root).apply {
            isRootVisible = false
            showsRootHandles = true
            putClientProperty("JTree.lineStyle", "Angled")
            for (row in 0 until rowCount) expandRow(row)
        }
        val details = JTextArea(4, 32).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            text = "Select a checkpoint to inspect it."
        }
        val reopen = JButton("Open as new document").apply { isEnabled = false }
        tree.addTreeSelectionListener {
            val selected = (tree.lastSelectedPathComponent as? CheckpointNode)?.checkpoint
            reopen.isEnabled = selected != null
            details.text = selected?.let { checkpoint ->
                val parent = checkpoint.parentId?.let(nodes::get)
                listOfNotNull(
                    checkpoint.entry.label, checkpoint.entry.detail,
                    parent?.let { "Parent · $it" },
                    checkpoint.entry.snapshotSeq?.let { "${it.name} · ${it.length} residues" },
                ).filter(String::isNotBlank).joinToString("\n")
            } ?: "Select a checkpoint to inspect it."
        }
        val close = JButton("Close")
        val dialog =
            JDialog(SwingUtilities.getWindowAncestor(this), "History checkpoints", Dialog.ModalityType.MODELESS)
        dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        reopen.addActionListener {
            (tree.lastSelectedPathComponent as? CheckpointNode)?.let { onOpenCheckpoint(it.checkpoint.entry) }
        }
        close.addActionListener { dialog.dispose() }
        dialog.add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(tree), JScrollPane(details)).apply {
            preferredSize = Dimension(680, 340)
            resizeWeight = 0.55
        })
        dialog.add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
            handoff.currentSequence?.let { sequence ->
                add(JButton("Open shared sequence").apply {
                    addActionListener {
                        onOpenCheckpoint(EditEntry(0, EditKind.OPEN, label = sequence.name, snapshotSeq = sequence))
                    }
                })
            }
            add(reopen)
            add(close)
        }, BorderLayout.SOUTH)
        dialog.pack()
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
    }

    private fun transferHistory(exporting: Boolean) {
        val chooser = JFileChooser()
        if (exporting) chooser.selectedFile = File("history.instagene.json")
        val choice = if (exporting) chooser.showSaveDialog(this) else chooser.showOpenDialog(this)
        if (choice != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        if (exporting && file.exists() &&
            JOptionPane.showConfirmDialog(this, "Replace ${file.name}?", "Export history", JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION
        ) return
        runCatching {
            if (exporting) file.writeText(HistoryHandoff.fromEntries(recorder.entries).encode())
            else showCheckpoints(HistoryHandoff.read(file))
        }.onFailure { JOptionPane.showMessageDialog(this, it.message, "History handoff", JOptionPane.ERROR_MESSAGE) }
    }

    /** Refreshes the table from the recorder's entries, newest first. */
    fun refresh() {
        model.rows.clear()
        model.rows += recorder.entries.asReversed()
        model.fireTableDataChanged()
        (cards.layout as CardLayout).show(cards, if (recorder.entries.isEmpty()) CARD_HINT else CARD_TABLE)
        applyFilter()
    }

    private fun historyPopup(row: Int?): JPopupMenu = JPopupMenu().apply {
        val hasRow = row in model.rows.indices
        add(ContextMenus.item(
            "Copy Row",
            "Copy the selected edit history entry as tab-separated text.",
            hasRow,
        ) {
            if (row != null && row in model.rows.indices) {
                ContextMenus.copyToClipboard((0 until model.columnCount).joinToString("\t") { column ->
                    model.getValueAt(row, column).toString()
                })
            }
        })
    }
}
