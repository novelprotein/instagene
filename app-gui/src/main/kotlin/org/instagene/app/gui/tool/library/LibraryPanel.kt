@file:Suppress("DuplicatedCode")

package org.instagene.app.gui.tool.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.component.TableLabels
import org.instagene.app.gui.component.installRowContextMenu
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.prefs.*
import org.instagene.app.gui.tool.sequence.SequenceView
import org.instagene.core.sequence.*
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridLayout
import java.io.File
import javax.swing.*
import javax.swing.table.AbstractTableModel

@Serializable
internal data class PortablePrimerCatalog(val schemaVersion: Int = 1, val primers: List<SavedItem>) {
    fun encode(): String = codec.encodeToString(this)

    companion object {
        private val codec = Json { prettyPrint = true; encodeDefaults = true }

        @JvmStatic
        fun decode(text: String): PortablePrimerCatalog =
            codec.decodeFromString<PortablePrimerCatalog>(text).also { catalog ->
                require(catalog.schemaVersion == 1) { "Unsupported primer catalog version: ${catalog.schemaVersion}" }
                require(catalog.primers.all {
                    it.kind == SavedKind.PRIMER && it.name.isNotBlank() &&
                            it.bases.isNotBlank() && it.sequenceKind != SeqKind.PROTEIN
                }) { "Catalog contains an invalid primer." }
            }
    }
}

/**
 * Reusable primers, restriction fragments, and annotated features. Library
 * entries can be created here or saved from the corresponding analysis panel.
 */
class LibraryPanel(
    private val prefs: Prefs,
    initial: SeqDocument,
    private val sequenceView: SequenceView,
    private val choosePrimerSite: ((List<PrimerAnnotation>) -> Int?)? = null,
    private val onOpenSeq: (Seq) -> Unit,
) : JPanel(BorderLayout(0, 6)) {

    /** The document used as the insertion and source-jump context. */
    private var doc = initial
    private var docListener: SeqDocument.Listener? = null

    private val libraryModel = LibraryTableModel()
    val libraryTable = JTable(libraryModel)
    private val summary = JLabel(" ")
    private val addItemButton = JButton("Add Item…")
    private val insertButton = JButton("Insert at caret")
    private val annotatePrimerButton = JButton("Annotate primer…")
    private var primerLookup: SwingWorker<List<PrimerAnnotation>, Unit>? = null
    private val copyButton = JButton("Copy")
    private val openButton = JButton("Open as sequence")
    private val jumpButton = JButton("Jump to source")
    private val editElementButton = JButton("Edit Element…")
    private val deleteButton = JButton("Delete")

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        libraryTable.rowHeight = 20
        libraryTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        libraryTable.selectionModel.addListSelectionListener {
            if (!it.valueIsAdjusting) updateActionState()
        }
        libraryTable.installRowContextMenu { row -> libraryPopup(row) }

        addItemButton.addActionListener { showAddItemDialog() }
        insertButton.addActionListener { insertSelected(libraryTable.selectedRow) }
        annotatePrimerButton.addActionListener { annotateSelectedPrimer() }
        copyButton.addActionListener { copySelected(libraryTable.selectedRow) }
        openButton.addActionListener { openSelected(libraryTable.selectedRow) }
        jumpButton.addActionListener { jumpToSource(libraryTable.selectedRow) }
        editElementButton.addActionListener { editSelected(libraryTable.selectedRow) }
        deleteButton.addActionListener { deleteSelected(libraryTable.selectedRow) }

        prefs.addListener {
            libraryModel.fireTableDataChanged()
            updateActionState()
        }

        val listener = SeqDocument.Listener { _, reason ->
            if (reason == SeqDocument.Reason.SEQUENCE || reason == SeqDocument.Reason.EDITABILITY) updateActionState()
        }
        docListener = listener
        doc.addListener(listener)

        add(buildHeader(), BorderLayout.NORTH)
        add(JScrollPane(libraryTable), BorderLayout.CENTER)
        add(buildActions(), BorderLayout.SOUTH)
        updateActionState()
    }

    /** Binds this panel to another document. */
    fun bindDocument(newDoc: SeqDocument) {
        if (newDoc === doc) return
        val pendingLookup = primerLookup
        primerLookup = null
        pendingLookup?.cancel(true)
        docListener?.let { doc.removeListener(it) }
        doc = newDoc
        docListener?.let { doc.addListener(it) }
        sequenceView.bindDocument(newDoc)
        updateActionState()
    }

    private fun buildHeader(): JPanel = JPanel(BorderLayout(8, 0)).apply {
        add(JLabel("Saved primers, fragments, and features"), BorderLayout.WEST)
        add(JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            add(JButton("Primer Catalog…").apply { addActionListener { showPrimerCatalogActions() } })
            add(addItemButton)
        }, BorderLayout.EAST)
    }

    private fun showPrimerCatalogActions() {
        val actions = arrayOf("Find", "Filter by label", "Edit labels", "Import", "Export")
        when (JOptionPane.showOptionDialog(
            this, "Manage reusable primers", "Primer Catalog", JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE, null, actions, actions[0],
        )) {
            0 -> findCatalogPrimer()
            1 -> filterCatalogByLabel()
            2 -> editPrimerLabels()
            3 -> transferPrimerCatalog(importing = true)
            4 -> transferPrimerCatalog(importing = false)
        }
    }

    private fun findCatalogPrimer() {
        val query = JOptionPane.showInputDialog(this, "Find a primer by name, sequence, or label:")?.trim() ?: return
        showCatalogMatches(findCatalogPrimers(query))
    }

    private fun filterCatalogByLabel() {
        val primers = prefs.value.library.withIndex().filter { it.value.kind == SavedKind.PRIMER }
        val labels = primers.flatMap { it.value.labels }.distinct().sorted()
        if (labels.isEmpty()) {
            summary.text = "No primer labels. Select a primer and add a label."
            return
        }
        val label = JOptionPane.showInputDialog(
            this,
            "Label",
            "Filter primer catalog",
            JOptionPane.PLAIN_MESSAGE,
            null,
            labels.toTypedArray(),
            labels.first(),
        ) ?: return
        showCatalogMatches(primers.filter { label in it.value.labels })
    }

    private fun showCatalogMatches(matches: List<IndexedValue<SavedItem>>) {
        if (matches.isEmpty()) {
            summary.text = "No matching primers."
            return
        }
        val list = JList(matches.map { (_, item) ->
            listOf(item.name, item.labels.joinToString(", ")).filter(String::isNotBlank).joinToString(" — ")
        }.toTypedArray()).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            selectedIndex = 0
            visibleRowCount = minOf(matches.size, 10)
        }
        if (JOptionPane.showConfirmDialog(this, JScrollPane(list), "Primer results", JOptionPane.OK_CANCEL_OPTION)
            != JOptionPane.OK_OPTION
        ) return
        matches.getOrNull(list.selectedIndex)?.let(::revealCatalogPrimer)
    }

    internal fun findCatalogPrimers(query: String): List<IndexedValue<SavedItem>> =
        prefs.value.library.withIndex().filter { (_, item) ->
            item.kind == SavedKind.PRIMER &&
                    (item.name.contains(query, true) || item.bases.contains(
                        query,
                        true
                    ) || item.labels.any { it.contains(query, true) })
        }

    internal fun revealCatalogPrimer(match: IndexedValue<SavedItem>) {
        val row = match.index
        if (prefs.value.library.getOrNull(row) != match.value) {
            summary.text = "The primer catalog changed. Search again."
            return
        }
        libraryTable.setRowSelectionInterval(row, row)
        libraryTable.scrollRectToVisible(libraryTable.getCellRect(row, 0, true))
    }

    private fun editPrimerLabels() {
        val row = libraryTable.selectedRow
        val selected = prefs.value.library.getOrNull(row)?.takeIf { it.kind == SavedKind.PRIMER }
        if (selected == null) {
            summary.text = "Select a primer to edit its labels."
            return
        }
        val labels = JOptionPane.showInputDialog(
            this, "Primer labels (comma separated):", selected.labels.joinToString(", "),
        ) ?: return
        val updated = selected.copy(labels = labels.split(',').map(String::trim).filter(String::isNotEmpty).distinct())
        prefs.update { current ->
            current.copy(library = current.library.mapIndexed { index, item ->
                if (index == row && item == selected) updated else item
            })
        }
    }

    private fun transferPrimerCatalog(importing: Boolean) {
        val jsonFilter = javax.swing.filechooser.FileNameExtensionFilter("InstaGene primer catalog", "json")
        val csvFilter = javax.swing.filechooser.FileNameExtensionFilter("Primer CSV", "csv")
        val tsvFilter = javax.swing.filechooser.FileNameExtensionFilter("Primer TSV", "tsv")
        val chooser = JFileChooser().apply {
            addChoosableFileFilter(csvFilter)
            addChoosableFileFilter(tsvFilter)
            if (importing) addChoosableFileFilter(
                javax.swing.filechooser.FileNameExtensionFilter(
                    "SnapGene DNA",
                    "dna"
                )
            )
            fileFilter = jsonFilter
            if (!importing) selectedFile = File("primers.instagene.json")
        }
        val result = if (importing) chooser.showOpenDialog(this) else chooser.showSaveDialog(this)
        if (result != JFileChooser.APPROVE_OPTION) return
        val selected = chooser.selectedFile
        val file = if (!importing && selected.extension.isEmpty()) {
            val extension = when (chooser.fileFilter) {
                csvFilter -> ".csv"
                tsvFilter -> ".tsv"
                else -> ".instagene.json"
            }
            File(selected.parentFile, selected.name + extension)
        } else selected
        if (!importing && file.exists() && JOptionPane.showConfirmDialog(
                this, "Replace ${file.name}?", "Export primer catalog", JOptionPane.YES_NO_OPTION,
            ) != JOptionPane.YES_OPTION
        ) return
        runCatching {
            val delimiter = when (file.extension.lowercase()) {
                "csv" -> ','
                "tsv" -> '\t'
                else -> null
            }
            if (importing) {
                val imported = when {
                    file.extension.equals("dna", true) -> {
                        val source = org.instagene.core.io.SnapGeneImport.read(file)
                        val rows = source.sequence.primers.mapIndexed { index, primer ->
                            PrimerCatalogCsv.ImportRow(
                                index + 1, SavedItem(
                                    SavedKind.PRIMER, primer.name, primer.fullSequence,
                                    description = primer.description,
                                    context = SavedContext(
                                        sourceName = source.sequence.name,
                                        start = primer.bindingStart,
                                        end = primer.bindingEnd,
                                    ),
                                )
                            )
                        }
                        reviewPrimerRows(rows, source.warnings) ?: return
                    }

                    delimiter != null -> reviewPrimerRows(PrimerCatalogCsv.preview(file.readText(), delimiter))
                        ?: return

                    else -> PortablePrimerCatalog.decode(file.readText()).primers
                }
                prefs.update { it.copy(library = it.library + imported.distinct().filterNot(it.library::contains)) }
                summary.text = "Read ${imported.size} primer(s) from ${file.name}."
            } else {
                val primers = prefs.value.library.filter { it.kind == SavedKind.PRIMER }
                val text = if (delimiter != null) PrimerCatalogCsv.write(primers, delimiter)
                else PortablePrimerCatalog(primers = primers).encode()
                file.writeText(text)
                summary.text = "Exported primer catalog to ${file.name}."
            }
        }.onFailure { error ->
            JOptionPane.showMessageDialog(this, error.message, "Primer catalog", JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun reviewPrimerRows(
        rows: List<PrimerCatalogCsv.ImportRow>,
        warnings: List<String> = emptyList()
    ): List<SavedItem>? {
        fun key(item: SavedItem) = Triple(item.name.lowercase(), item.bases.uppercase(), item.sequenceKind)
        val seen = prefs.value.library.filter { it.kind == SavedKind.PRIMER }.mapTo(mutableSetOf(), ::key)
        val statuses = rows.map { row ->
            val item = row.item
            when {
                item == null -> row.error.orEmpty()
                !seen.add(key(item)) -> "Duplicate name and sequence"
                else -> ""
            }
        }
        val tableModel = object : javax.swing.table.DefaultTableModel(arrayOf("Import", "Row", "Primer", "Status"), 0) {
            override fun getColumnClass(columnIndex: Int): Class<*> =
                if (columnIndex == 0) java.lang.Boolean::class.java else super.getColumnClass(columnIndex)

            override fun isCellEditable(row: Int, column: Int): Boolean = column == 0 && statuses[row].isEmpty()
        }
        rows.forEachIndexed { index, row ->
            tableModel.addRow(
                arrayOf<Any>(
                    statuses[index].isEmpty(), row.number, row.item?.name.orEmpty(),
                    statuses[index].ifEmpty { "Ready" })
            )
        }
        val preview = JPanel(BorderLayout(0, 6)).apply {
            add(JScrollPane(JTable(tableModel)).apply { preferredSize = java.awt.Dimension(630, 280) })
            if (warnings.isNotEmpty() || rows.isEmpty()) {
                val messages =
                    warnings + if (rows.isEmpty()) listOf("No supported primer annotations were found.") else emptyList()
                add(JScrollPane(JTextArea(messages.joinToString("\n"), minOf(4, messages.size), 50).apply {
                    isEditable = false
                    lineWrap = true
                    wrapStyleWord = true
                }), BorderLayout.SOUTH)
            }
        }
        if (JOptionPane.showConfirmDialog(this, preview, "Review primer import", JOptionPane.OK_CANCEL_OPTION)
            != JOptionPane.OK_OPTION
        ) return null
        return rows.mapIndexedNotNull { index, row -> row.item?.takeIf { tableModel.getValueAt(index, 0) == true } }
    }

    private fun buildActions(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(insertButton)
            add(annotatePrimerButton)
            add(copyButton)
            add(openButton)
        })
        add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(jumpButton)
            add(editElementButton)
            add(deleteButton)
        })
        add(JPanel(BorderLayout()).apply {
            border = BorderFactory.createEmptyBorder(0, 6, 0, 6)
            add(summary, BorderLayout.WEST)
        })
    }

    /** Called after the action-button state changes (row selection or library edits), for menu sync. */
    var onStateChanged: (() -> Unit)? = null

    private fun updateActionState() {
        val item = prefs.value.library.getOrNull(libraryTable.selectedRow)
        val hasRow = item != null
        insertButton.isEnabled = hasRow && doc.seq.kind != SeqKind.PROTEIN && !doc.sequenceEditingLocked
        annotatePrimerButton.isEnabled = item?.kind == SavedKind.PRIMER && doc.seq.kind != SeqKind.PROTEIN &&
                doc.seq.length > 0 && primerLookup == null
        copyButton.isEnabled = hasRow
        openButton.isEnabled = hasRow
        jumpButton.isEnabled = item?.context?.sourceName?.isNotBlank() == true
        editElementButton.isEnabled = hasRow
        deleteButton.isEnabled = hasRow
        summary.text = if (libraryModel.rowCount == 0) {
            "Add an item here, or save one from Primers, Restriction Digest, or Features."
        } else {
            "${libraryModel.rowCount} saved item(s)."
        }
        onStateChanged?.invoke()
    }

    private fun annotateSelectedPrimer() {
        val primer =
            prefs.value.library.getOrNull(libraryTable.selectedRow)?.takeIf { it.kind == SavedKind.PRIMER } ?: return
        val target = doc
        val sequence = target.seq
        val bases = normalizeNucleotides(primer.bases, sequence.kind)
        if (bases.isEmpty() || sequence.kind == SeqKind.PROTEIN) return
        val limit = 1_000
        val worker = object : SwingWorker<List<PrimerAnnotation>, Unit>() {
            override fun doInBackground(): List<PrimerAnnotation> = buildList {
                val reverse = Alphabet.reverseComplement(bases, sequence.kind)
                val patterns = listOf(Strand.FORWARD to bases, Strand.REVERSE to reverse).distinctBy { it.second }
                for ((strand, pattern) in patterns) {
                    var at = sequence.bases.indexOf(pattern, ignoreCase = true)
                    while (at >= 0 && !isCancelled) {
                        add(
                            PrimerAnnotation(
                                primer.name,
                                bases,
                                at,
                                at + bases.length,
                                strand,
                                description = primer.description
                            )
                        )
                        if (size > limit) return@buildList
                        at = sequence.bases.indexOf(pattern, startIndex = at + 1, ignoreCase = true)
                    }
                }
            }.sortedBy { it.bindingStart }

            override fun done() {
                if (primerLookup !== this) return
                primerLookup = null
                updateActionState()
                if (isCancelled || doc !== target || target.seq !== sequence) return
                runCatching { get() }.onSuccess { matches ->
                    if (matches.isEmpty()) {
                        summary.text = "No exact match for this primer in the active sequence."
                        return@onSuccess
                    }
                    val chosen = if (matches.size == 1) matches.single() else {
                        chooseAnnotation(matches.take(limit), matches.size > limit) ?: return@onSuccess
                    }
                    if (doc === target && target.seq === sequence && chosen !in sequence.primers) {
                        target.mutate("annotate catalog primer") { it.withPrimer(chosen) }
                    }
                }.onFailure { summary.text = it.cause?.message ?: "Unable to locate this primer." }
            }
        }
        primerLookup = worker
        updateActionState()
        worker.execute()
    }

    private fun chooseAnnotation(sites: List<PrimerAnnotation>, truncated: Boolean): PrimerAnnotation? {
        choosePrimerSite?.let { choose -> return choose(sites)?.let(sites::getOrNull) }
        val options = sites.map { "${it.bindingStart + 1}..${it.bindingEnd} (${it.strand.symbol})" }
        val caption = if (truncated) "Choose from the first 1,000 matching sites." else "Choose a matching site."
        val selected = JOptionPane.showInputDialog(
            this, caption, "Annotate primer", JOptionPane.QUESTION_MESSAGE, null,
            options.toTypedArray(), options.first(),
        ) as? String ?: return null
        return sites.getOrNull(options.indexOf(selected))
    }

    /** Exposed for tests and menus: whether "Insert at caret" can act on the selected row. */
    fun isInsertEnabled(): Boolean = insertButton.isEnabled

    /** Exposed for tests and menus: whether "Copy" can act on the selected row. */
    fun isCopyEnabled(): Boolean = copyButton.isEnabled

    /** Exposed for tests and menus: whether "Open as sequence" can act on the selected row. */
    fun isOpenEnabled(): Boolean = openButton.isEnabled

    /** Exposed for tests and menus: whether "Jump to source" can act on the selected row. */
    fun isJumpToSourceEnabled(): Boolean = jumpButton.isEnabled

    /** Exposed for tests and menus: whether "Edit Element..." can act on the selected row. */
    fun isEditElementEnabled(): Boolean = editElementButton.isEnabled

    /** Exposed for tests and menus: whether "Delete" can act on the selected row. */
    fun isDeleteEnabled(): Boolean = deleteButton.isEnabled

    private fun libraryPopup(row: Int?): JPopupMenu = JPopupMenu().apply {
        val item = row?.let { prefs.value.library.getOrNull(it) }
        val hasRow = item != null
        add(ContextMenus.item(
            "Add Item…",
            "Create a reusable primer, fragment, or feature library item.",
        ) { showAddItemDialog() })
        addSeparator()
        add(ContextMenus.item(
            "Insert at caret",
            "Insert this item's sequence into the active nucleotide document.",
            hasRow && doc.seq.kind != SeqKind.PROTEIN && !doc.sequenceEditingLocked,
        ) { insertSelected(row ?: -1) })
        add(ContextMenus.item(
            "Copy sequence",
            "Copy this item's sequence bases to the clipboard.",
            hasRow,
        ) { copySelected(row ?: -1) })
        add(ContextMenus.item(
            "Open as sequence",
            "Open this saved item as a new sequence tab.",
            hasRow,
        ) { openSelected(row ?: -1) })
        add(ContextMenus.item(
            "Jump to source",
            "Reveal the source region if the originating sequence is active.",
            item?.context?.sourceName?.isNotBlank() == true,
        ) { jumpToSource(row ?: -1) })
        addSeparator()
        add(ContextMenus.item(
            "Edit Element…",
            "Edit this library item's visible fields.",
            hasRow,
        ) { editSelected(row ?: -1) })
        add(ContextMenus.item(
            "Delete",
            "Remove this item from the library.",
            hasRow,
        ) { deleteSelected(row ?: -1) })
    }

    /**
     * Inserts the saved bases at the caret, replacing any selection. Features
     * add their annotation in the same undoable document mutation.
     */
    fun insertSelected(row: Int) {
        val item = prefs.value.library.getOrNull(row) ?: return
        if (doc.seq.kind == SeqKind.PROTEIN) return
        val bases = normalizeNucleotides(item.bases, doc.seq.kind)
        if (bases.isEmpty()) return

        val start = doc.selectionStart
        val end = doc.selectionEnd
        if (item.kind != SavedKind.FEATURE) {
            if (!doc.mutate("insert library item") { seq ->
                if (end > start) seq.replaceRange(start, end, bases) else seq.insertAt(start, bases)
            }) return
            doc.moveCaret(start + bases.length)
            return
        }

        val metadata = item.feature ?: SavedFeatureMetadata()
        val annotation = Feature(
            name = item.name,
            type = metadata.type,
            start = start,
            end = start + bases.length,
            strand = metadata.strand,
            notes = item.description,
            qualifiers = metadata.qualifiers,
        )
        if (!doc.mutate("insert library feature") { seq ->
            val inserted = if (end > start) {
                seq.replaceRange(start, end, bases)
            } else {
                seq.insertAt(start, bases)
            }
            inserted.withFeature(annotation)
        }) return
        doc.moveCaret(start + bases.length)
    }

    /** Adds a prebuilt item to the library (used by other save entry points and tests). */
    fun addItem(item: SavedItem) {
        prefs.update { it.copy(library = it.library + item) }
    }

    /**
     * Validates and adds a context-free item created in this panel. Whitespace
     * and sequence numbering are ignored, and T/U is normalized to [sequenceKind].
     * Returns a user-facing validation error, or null after saving.
     */
    fun addLibraryItem(
        kind: SavedKind,
        name: String,
        sequenceKind: SeqKind,
        bases: String,
        description: String = "",
        featureType: String = "misc_feature",
        strand: Strand = Strand.FORWARD,
    ): String? {
        if (sequenceKind == SeqKind.PROTEIN) return "Library items must use a DNA or RNA molecule."
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return "Library item name cannot be empty."
        val normalized = validateAndNormalizeBases(bases, sequenceKind) ?: return sequenceError(bases)
        val feature = if (kind == SavedKind.FEATURE) {
            SavedFeatureMetadata(
                type = featureType.trim().ifBlank { "misc_feature" },
                strand = strand,
                qualifiers = emptyMap(),
            )
        } else {
            null
        }
        val item = SavedItem(
            kind = kind,
            name = trimmedName,
            bases = normalized,
            context = SavedContext(),
            description = description,
            sequenceKind = sequenceKind,
            feature = feature,
        )
        prefs.update { it.copy(library = it.library + item) }
        val newRow = prefs.value.library.lastIndex
        if (newRow >= 0) {
            libraryTable.setRowSelectionInterval(newRow, newRow)
            libraryTable.scrollRectToVisible(libraryTable.getCellRect(newRow, 0, true))
        }
        summary.text = "Added ${item.name} to Library."
        return null
    }

    /**
     * Replaces every user-editable field while retaining the item's kind and
     * source context. Existing feature qualifiers are also retained.
     */
    fun updateLibraryElement(
        row: Int,
        name: String,
        bases: String,
        description: String,
        sequenceKind: SeqKind? = null,
        featureType: String? = null,
        strand: Strand? = null,
    ): String? {
        val previous = prefs.value.library.getOrNull(row) ?: return "Choose a library item to edit."
        val selectedKind = sequenceKind ?: previous.sequenceKind
        if (selectedKind == SeqKind.PROTEIN) return "Library items must use a DNA or RNA molecule."
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return "Library item name cannot be empty."
        val normalized = validateAndNormalizeBases(bases, selectedKind) ?: return sequenceError(bases)
        val metadata = if (previous.kind == SavedKind.FEATURE) {
            val current = previous.feature ?: SavedFeatureMetadata()
            current.copy(
                type = featureType?.trim()?.ifBlank { "misc_feature" } ?: current.type,
                strand = strand ?: current.strand,
            )
        } else {
            null
        }
        prefs.update { current ->
            current.copy(library = current.library.mapIndexed { index, item ->
                if (index == row) {
                    item.copy(
                        name = trimmedName,
                        bases = normalized,
                        description = description,
                        sequenceKind = selectedKind,
                        feature = metadata,
                    )
                } else {
                    item
                }
            })
        }
        if (row in prefs.value.library.indices) libraryTable.setRowSelectionInterval(row, row)
        summary.text = "Updated $trimmedName."
        return null
    }

    private fun validateAndNormalizeBases(raw: String, kind: SeqKind): String? {
        val cleaned = Alphabet.clean(raw).uppercase()
        if (cleaned.isEmpty()) return null
        if (cleaned.any { !Alphabet.isNucleotide(it) || it == '-' }) return null
        return normalizeNucleotides(cleaned, kind)
    }

    private fun sequenceError(raw: String): String {
        val cleaned = Alphabet.clean(raw).uppercase()
        if (cleaned.isEmpty()) return "Library sequence cannot be empty."
        val invalid = cleaned.filter { !Alphabet.isNucleotide(it) || it == '-' }.toSet()
        return "Library sequence contains invalid nucleotide character(s): ${invalid.sorted().joinToString(" ")}"
    }

    private fun normalizeNucleotides(bases: String, kind: SeqKind): String = when (kind) {
        SeqKind.RNA -> bases.uppercase().replace('T', 'U')
        SeqKind.DNA -> bases.uppercase().replace('U', 'T')
        SeqKind.PROTEIN -> bases.uppercase()
    }

    /** Acts on the currently selected library row; used by the menu bar. */
    fun insertSelectedRow() = insertSelected(libraryTable.selectedRow)

    /** Acts on the currently selected library row; used by the menu bar. */
    fun copySelectedRow() = copySelected(libraryTable.selectedRow)

    /** Acts on the currently selected library row; used by the menu bar. */
    fun openSelectedRow() = openSelected(libraryTable.selectedRow)

    /** Acts on the currently selected library row; used by the menu bar. */
    fun jumpToSourceRow() = jumpToSource(libraryTable.selectedRow)

    /** Acts on the currently selected library row; used by the menu bar. */
    fun editSelectedRow() = editSelected(libraryTable.selectedRow)

    /** Acts on the currently selected library row; used by the menu bar. */
    fun deleteSelectedRow() = deleteSelected(libraryTable.selectedRow)

    fun copySelected(row: Int) {
        val item = prefs.value.library.getOrNull(row) ?: return
        ContextMenus.copyToClipboard(item.bases)
    }

    private fun openSelected(row: Int) {
        val item = prefs.value.library.getOrNull(row) ?: return
        val metadata = item.feature
        val features = if (item.kind == SavedKind.FEATURE) {
            listOf(
                Feature(
                    name = item.name,
                    type = metadata?.type ?: "misc_feature",
                    start = 0,
                    end = item.bases.length,
                    strand = metadata?.strand ?: Strand.FORWARD,
                    notes = item.description,
                    qualifiers = metadata?.qualifiers ?: emptyMap(),
                )
            )
        } else {
            emptyList()
        }
        onOpenSeq(
            Seq(
                name = item.name,
                bases = normalizeNucleotides(item.bases, item.sequenceKind),
                kind = item.sequenceKind,
                topology = Topology.LINEAR,
                features = features,
                description = item.description,
            )
        )
    }

    fun showAddItemDialog() {
        val kindField = JComboBox(SavedKind.entries.toTypedArray())
        val moleculeField = JComboBox(arrayOf(SeqKind.DNA, SeqKind.RNA)).apply {
            selectedItem = doc.seq.kind.takeIf { it != SeqKind.PROTEIN } ?: SeqKind.DNA
        }
        val nameField = JTextField(24)
        val basesField = JTextArea(5, 40).apply { lineWrap = true; wrapStyleWord = true }
        val descriptionField = JTextArea(4, 40).apply { lineWrap = true; wrapStyleWord = true }
        val featureTypeLabel = JLabel("Feature type")
        val featureTypeField = JTextField("misc_feature", 20)
        val strandLabel = JLabel("Strand")
        val strandField = JComboBox(Strand.entries.toTypedArray())
        val details = JPanel(GridLayout(0, 2, 6, 6)).apply {
            add(JLabel("Kind"))
            add(kindField)
            add(JLabel("Name"))
            add(nameField)
            add(JLabel("Molecule"))
            add(moleculeField)
            add(featureTypeLabel)
            add(featureTypeField)
            add(strandLabel)
            add(strandField)
        }
        val form = JPanel(BorderLayout(0, 8)).apply {
            add(details, BorderLayout.NORTH)
            add(JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                add(JLabel("Sequence"))
                add(JScrollPane(basesField))
                add(Box.createVerticalStrut(6))
                add(JLabel("Description"))
                add(JScrollPane(descriptionField))
            }, BorderLayout.CENTER)
        }
        fun updateFeatureControls() {
            val visible = kindField.selectedItem == SavedKind.FEATURE
            featureTypeLabel.isVisible = visible
            featureTypeField.isVisible = visible
            strandLabel.isVisible = visible
            strandField.isVisible = visible
            form.revalidate()
            SwingUtilities.getWindowAncestor(form)?.pack()
        }
        kindField.addActionListener { updateFeatureControls() }
        updateFeatureControls()

        while (true) {
            val result = JOptionPane.showConfirmDialog(
                null,
                form,
                "Add Library Item",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE,
            )
            if (result != JOptionPane.OK_OPTION) return
            val error = addLibraryItem(
                kind = kindField.selectedItem as SavedKind,
                name = nameField.text,
                sequenceKind = moleculeField.selectedItem as SeqKind,
                bases = basesField.text,
                description = descriptionField.text,
                featureType = featureTypeField.text,
                strand = strandField.selectedItem as Strand,
            )
            if (error == null) return
            JOptionPane.showMessageDialog(null, error, "Add Library Item", JOptionPane.ERROR_MESSAGE)
        }
    }

    /** Opens the visible editor for the selected library item. */
    fun editSelected(row: Int) {
        val item = prefs.value.library.getOrNull(row) ?: return
        val nameField = JTextField(item.name, 24)
        val moleculeField = JComboBox(arrayOf(SeqKind.DNA, SeqKind.RNA)).apply {
            selectedItem = item.sequenceKind.takeIf { it != SeqKind.PROTEIN } ?: SeqKind.DNA
        }
        val basesField = JTextArea(item.bases, 4, 40).apply { lineWrap = true; wrapStyleWord = true }
        val descriptionField = JTextArea(item.description, 6, 40).apply { lineWrap = true; wrapStyleWord = true }
        val metadata = item.feature ?: SavedFeatureMetadata()
        val featureTypeField = item.takeIf { it.kind == SavedKind.FEATURE }
            ?.let { JTextField(metadata.type, 20) }
        val strandField = item.takeIf { it.kind == SavedKind.FEATURE }
            ?.let { JComboBox(Strand.entries.toTypedArray()).apply { selectedItem = metadata.strand } }
        val details = JPanel(GridLayout(0, 2, 6, 6)).apply {
            add(JLabel("Kind"))
            add(JLabel(displayKind(item.kind)))
            add(JLabel("Name"))
            add(nameField)
            add(JLabel("Molecule"))
            add(moleculeField)
            if (item.kind == SavedKind.FEATURE) {
                add(JLabel("Feature type"))
                add(featureTypeField)
                add(JLabel("Strand"))
                add(strandField)
            }
        }
        val result = JOptionPane.showConfirmDialog(
            null,
            JPanel(BorderLayout(0, 8)).apply {
                add(details, BorderLayout.NORTH)
                add(JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    add(JLabel("Sequence"))
                    add(JScrollPane(basesField))
                    add(Box.createVerticalStrut(6))
                    add(JLabel("Description"))
                    add(JScrollPane(descriptionField))
                }, BorderLayout.CENTER)
            },
            "Edit Library Item",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (result != JOptionPane.OK_OPTION) return
        updateLibraryElement(
            row = row,
            name = nameField.text,
            bases = basesField.text,
            description = descriptionField.text,
            sequenceKind = moleculeField.selectedItem as SeqKind,
            featureType = featureTypeField?.text,
            strand = strandField?.selectedItem as? Strand,
        )?.let { error ->
            JOptionPane.showMessageDialog(null, error, "Edit Library Item", JOptionPane.ERROR_MESSAGE)
        }
    }

    /** Selects and reveals the source region when the originating sequence is still open. */
    fun jumpToSource(row: Int) {
        val item = prefs.value.library.getOrNull(row) ?: return
        val context = item.context
        if (context.sourceName.isBlank()) return
        val source = doc.seq.name
        val linearRange = context.start in 0..doc.seq.length && context.end in context.start..doc.seq.length
        val wrappingRange = doc.seq.isCircular && context.start in 0 until doc.seq.length &&
            context.end > doc.seq.length && context.end - context.start <= doc.seq.length
        if (context.sourceName == source && (linearRange || wrappingRange)) {
            if (wrappingRange) sequenceView.revealRange(0, doc.seq.length)
            else sequenceView.revealRange(context.start, context.end)
        } else {
            JOptionPane.showMessageDialog(
                null,
                "Saved from '${context.sourceName}' (${context.start + 1}..${context.end}). " +
                    "Open that sequence and try again.",
                "Jump to Source",
                JOptionPane.INFORMATION_MESSAGE,
            )
        }
    }

    /** Removes exactly the item at [row], including when duplicate values exist. */
    fun deleteSelected(row: Int) {
        if (row !in prefs.value.library.indices) return
        prefs.update { current -> current.copy(library = current.library.filterIndexed { index, _ -> index != row }) }
    }

    private inner class LibraryTableModel : AbstractTableModel() {
        private val columns = arrayOf(
            TableLabels.KIND,
            TableLabels.NAME,
            TableLabels.LENGTH,
            TableLabels.SOURCE,
            TableLabels.DESCRIPTION,
        )

        override fun getRowCount(): Int = prefs.value.library.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val item = prefs.value.library[rowIndex]
            val context = item.context
            return when (columnIndex) {
                0 -> displayKind(item.kind)
                1 -> item.name
                2 -> TableLabels.length(item.length, item.sequenceKind)
                3 -> if (context.sourceName.isBlank()) "—" else "${context.sourceName} ${context.start + 1}..${context.end}"
                else -> item.description
            }
        }
    }

    private fun displayKind(kind: SavedKind): String =
        kind.name.lowercase().replaceFirstChar { it.uppercase() }

}
