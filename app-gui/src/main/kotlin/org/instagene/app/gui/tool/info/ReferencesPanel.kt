package org.instagene.app.gui.tool.info

import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.component.ResponsiveToolbar
import org.instagene.app.gui.document.SeqDocument
import org.instagene.core.integration.NcbiClient
import org.instagene.core.integration.NcbiPublication
import org.instagene.core.sequence.CitedRange
import org.instagene.core.sequence.ReferenceCitations
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SequenceReference
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.net.URI
import javax.swing.*
import javax.swing.text.DefaultCaret

internal class ReferencesPanel(
    private val document: () -> SeqDocument,
    private val client: NcbiClient?,
    private val openExternal: (URI) -> Unit,
    private val copy: (String) -> Unit,
    private val status: (String) -> Unit,
    private val prompt: (Component, ReferenceCitations.Entry?) -> SequenceReference?,
) : JPanel(BorderLayout(0, 6)) {
    /** Called when the user asks to synchronize a reference with the Features view. */
    var onSelectCitedFeatures: (Set<Int>) -> Unit = {}

    /** Called when the user asks to reveal the first linked feature in Sequence. */
    var onRevealCitedFeature: (Int, Int) -> Unit = { _, _ -> }
    private var doc: SeqDocument? = null
    private var sequence: Seq? = null
    private var lookupRunning = false
    private val model = DefaultListModel<ReferenceCitations.Entry>()
    val list = object : JList<ReferenceCitations.Entry>(model) {
        override fun getScrollableTracksViewportWidth(): Boolean = true
    }.apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        fixedCellHeight = maxOf(45, getFontMetrics(font).height * 2 + 10)
        cellRenderer = renderer()
    }
    private val details = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        border = BorderFactory.createEmptyBorder(5, 7, 5, 7)
        font = UIManager.getFont("Label.font")
        (caret as? DefaultCaret)?.updatePolicy = DefaultCaret.NEVER_UPDATE
    }
    private val detailsScroll = JScrollPane(details).apply {
        preferredSize = Dimension(255, 122)
        minimumSize = Dimension(0, 94)
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
    }
    private val add = JButton("Add reference…")
    private val edit = JButton("Edit…")
    private val remove = JButton("Remove reference")
    private val resolve = JButton("Resolve NCBI")
    private val open = JButton("Open link")
    private val openPubMed = JButton("Open PubMed")
    private val selectCited = JButton("Select in Features")
    private val revealCited = JButton("Reveal in Sequence")

    init {
        border = BorderFactory.createTitledBorder("References")
        add(ResponsiveToolbar().apply {
            add(this@ReferencesPanel.add)
            add(edit)
            add(remove)
        }, BorderLayout.NORTH)
        add(JPanel(BorderLayout(0, 6)).apply {
            add(JScrollPane(list).apply {
                preferredSize = Dimension(255, 145)
                minimumSize = Dimension(0, 100)
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            }, BorderLayout.NORTH)
            add(detailsScroll, BorderLayout.CENTER)
        }, BorderLayout.CENTER)
        add(ResponsiveToolbar().apply {
            add(selectCited)
            add(revealCited)
            add(open)
            add(openPubMed)
            add(resolve)
        }, BorderLayout.SOUTH)
        add.addActionListener { addReference(document(), emptySet()) }
        edit.addActionListener { editReference() }
        remove.addActionListener { removeReference() }
        resolve.addActionListener { resolveReference() }
        selectCited.addActionListener { selectCitedFeatures() }
        revealCited.addActionListener { revealCitedFeature() }
        open.addActionListener { list.selectedValue?.let(::explicitLink)?.let(openExternal) }
        openPubMed.addActionListener { list.selectedValue?.let(::pubMedLink)?.let(openExternal) }
        list.addListSelectionListener { if (!it.valueIsAdjusting) updateDetails() }
        list.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = showPopup(e)
            override fun mouseReleased(e: MouseEvent) = showPopup(e)
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2 && list.selectedIndex >= 0) editReference()
            }
        })
        updateDetails()
    }

    fun refresh(target: SeqDocument) {
        val next = target.seq
        if (doc === target && sequence === next) return
        val old = sequence
        val sameDocument = doc === target
        val selected = if (sameDocument) list.selectedIndex else -1
        doc = target
        sequence = next
        if (!sameDocument || old == null || old.recordMetadata.references != next.recordMetadata.references ||
            old.recordMetadata.freeformReferences != next.recordMetadata.freeformReferences ||
            old.features !== next.features || old.metadata[ReferenceCitations.HIGH_WATER_KEY] != next.metadata[ReferenceCitations.HIGH_WATER_KEY]
        ) {
            model.clear()
            model.addAll(ReferenceCitations.entries(next))
            if (selected >= 0 && model.size() > 0) list.selectedIndex = selected.coerceAtMost(model.size() - 1)
            else if (model.size() > 0) list.selectedIndex = 0
        }
        updateDetails()
    }

    fun citeSelectedFeatures(target: SeqDocument, rows: Set<Int>, create: Boolean) {
        if (target !== document() || rows.isEmpty()) return
        if (create) {
            addReference(target, rows)
            return
        }
        val snapshot = target.seq
        val choices = ReferenceCitations.entries(snapshot).filterNot { it.ambiguous }
        if (choices.isEmpty()) {
            status("Add a reference to cite the selected features")
            return
        }
        val selection = JList(choices.toTypedArray()).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = renderer()
            selectedIndex = 0
        }
        val content = JScrollPane(selection).apply { preferredSize = Dimension(400, 210) }
        if (JOptionPane.showConfirmDialog(this, content, "Cite with existing reference",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION
        ) return
        val entry = selection.selectedValue ?: return
        if (!isCurrent(target, snapshot)) return
        target.mutate("cite features") {
            ReferenceCitations.setCitedFeatures(it, entry.number, ReferenceCitations.citedFeatures(it, entry) + rows)
        }
    }

    fun citeSelectedRange(target: SeqDocument, start: Int, end: Int, create: Boolean) {
        if (target !== document() || start < 0 || end <= start || end > target.seq.length) return
        val snapshot = target.seq
        val range = CitedRange(start, end)
        if (create) {
            val reference = prompt(this, null) ?: return
            if (!isCurrent(target, snapshot)) return
            target.mutate("add reference and cite selection") {
                val added = ReferenceCitations.add(it, reference)
                val number = ReferenceCitations.entries(added).lastOrNull()?.number
                if (number == null) added else ReferenceCitations.addCitedRanges(added, number, listOf(range))
            }
            return
        }
        val choices = ReferenceCitations.entries(snapshot).filterNot { it.ambiguous }
        if (choices.isEmpty()) {
            status("Add a reference before citing a selection")
            return
        }
        val selection = JList(choices.toTypedArray()).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = renderer()
            selectedIndex = 0
        }
        val content = JScrollPane(selection).apply { preferredSize = Dimension(400, 210) }
        if (JOptionPane.showConfirmDialog(
                this, content, "Cite selection with reference",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE
            ) != JOptionPane.OK_OPTION
        ) return
        val entry = selection.selectedValue ?: return
        if (!isCurrent(target, snapshot)) return
        target.mutate("cite selection") {
            ReferenceCitations.addCitedRanges(it, entry.number, listOf(range))
        }
    }

    private fun addReference(target: SeqDocument, rows: Set<Int>) {
        val snapshot = target.seq
        val reference = prompt(this, null) ?: return
        if (!isCurrent(target, snapshot)) return
        target.mutate(if (rows.isEmpty()) "add reference" else "add reference and cite features") {
            ReferenceCitations.add(it, reference, rows)
        }
        list.selectedIndex = model.size() - 1
        list.ensureIndexIsVisible(list.selectedIndex)
    }

    private fun editReference() {
        val index = list.selectedIndex
        val entry = list.selectedValue ?: return
        val target = document()
        val snapshot = target.seq
        val updated = prompt(this, entry) ?: return
        if (!isCurrent(target, snapshot)) return
        target.mutate("edit reference") { seq ->
            ReferenceCitations.materialize(seq).withRecordMetadata {
                val before = references[index]
                val header = if (updated.reference == entry.citationText) before.reference
                else listOf(entry.number.toString(), updated.reference).filter(String::isNotBlank).joinToString(" ")
                copy(references = references.toMutableList().apply { set(index, updated.copy(reference = header)) })
            }
        }
    }

    private fun manageCitedFeatures() {
        val entry = list.selectedValue ?: return
        val target = document()
        val snapshot = target.seq
        if (entry.ambiguous || snapshot.features.isEmpty()) return
        val selected = ReferenceCitations.citedFeatures(snapshot, entry)
        val choices = snapshot.features.mapIndexed { index, feature ->
            JCheckBox("${feature.name}  ·  ${feature.displayRange()}", index in selected)
        }
        val content = JScrollPane(JPanel(GridLayout(0, 1)).apply { choices.forEach { add(it) } }).apply {
            preferredSize = Dimension(410, 235)
        }
        if (JOptionPane.showConfirmDialog(this, content, "Manage cited features",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION
        ) return
        if (!isCurrent(target, snapshot)) return
        val rows = choices.indices.filterTo(linkedSetOf()) { choices[it].isSelected }
        if (rows != selected) target.mutate("edit feature citations") {
            ReferenceCitations.setCitedFeatures(it, entry.number, rows)
        }
    }

    private fun linkedFeatureRows(entry: ReferenceCitations.Entry): Set<Int> =
        sequence?.let { ReferenceCitations.relatedFeatures(it, entry) }.orEmpty()

    private fun selectCitedFeatures() {
        val entry = list.selectedValue ?: return
        val rows = linkedFeatureRows(entry)
        if (rows.isEmpty()) {
            status("No feature is linked to this reference")
            return
        }
        onSelectCitedFeatures(rows)
    }

    private fun revealCitedFeature() {
        val entry = list.selectedValue ?: return
        val row = linkedFeatureRows(entry).minOrNull()
        if (row == null) {
            status("No feature is linked to this reference")
            return
        }
        val feature = sequence?.features?.getOrNull(row) ?: return
        onRevealCitedFeature(feature.start, feature.end)
    }

    private fun removeReference() {
        val index = list.selectedIndex
        val entry = list.selectedValue ?: return
        if (entry.ambiguous) return
        val target = document()
        val snapshot = target.seq
        val count = ReferenceCitations.citedFeatures(snapshot, entry).size
        if (count > 0 && JOptionPane.showConfirmDialog(this,
                "Remove reference [${entry.number}] and its citations from $count feature${if (count == 1) "" else "s"}?",
                "Remove reference", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION
        ) return
        if (isCurrent(target, snapshot)) target.mutate("remove reference") { ReferenceCitations.remove(it, index) }
    }

    private fun resolveReference() {
        val entry = list.selectedValue ?: return
        val index = list.selectedIndex
        val id = pubMedId(entry) ?: return
        val target = document()
        val metadata = target.seq.recordMetadata
        val ncbi = client ?: return
        if (lookupRunning) return
        lookupRunning = true
        updateDetails()
        object : SwingWorker<NcbiPublication, Unit>() {
            override fun doInBackground() = ncbi.fetchPublication(id)

            override fun done() {
                lookupRunning = false
                updateDetails()
                val current = target.seq.recordMetadata
                if (document() !== target || current.references !== metadata.references ||
                    current.freeformReferences !== metadata.freeformReferences
                ) return
                runCatching { get() }.onSuccess { result ->
                    target.mutate("resolve NCBI reference") { seq ->
                        ReferenceCitations.materialize(seq).withRecordMetadata {
                            val before = references[index]
                            copy(references = references.toMutableList().apply {
                                set(index, before.copy(
                                    authors = before.authors.ifBlank { result.authors },
                                    title = before.title.ifBlank { result.title },
                                    journal = before.journal.ifBlank { result.journal },
                                    pubMed = before.pubMed ?: result.pubMed,
                                ))
                            })
                        }
                    }
                    status("Resolved PubMed ${result.pubMed}")
                }.onFailure { status("NCBI lookup failed: ${it.message.orEmpty()}") }
            }
        }.execute()
    }

    private fun updateDetails() {
        val entry = list.selectedValue
        val reference = entry?.reference
        val explicit = entry?.let(::explicitLink)
        val pubMed = entry?.let(::pubMedLink)
        details.text = if (entry == null || reference == null) "" else buildString {
            appendLine(title(entry))
            if (reference.authors.isNotBlank()) appendLine(reference.authors)
            if (reference.journal.isNotBlank()) appendLine(reference.journal)
            if (reference.title.isNotBlank() && entry.citationText.isNotBlank()) appendLine(entry.citationText)
            explicit?.let { appendLine(it.toString()) }
            pubMed?.let { appendLine(it.toString()) }
            val seq = sequence ?: return@buildString
            val cited = ReferenceCitations.relatedFeatures(seq, entry)
            if (entry.ambiguous) appendLine("Multiple imported references share this citation number.")
            if (cited.isNotEmpty()) {
                appendLine()
                appendLine("Cited features")
                cited.forEach {
                    val feature = seq.features[it]
                    appendLine("${feature.name}  ·  ${feature.displayRange()}")
                }
            }
        }.trimEnd()
        detailsScroll.viewport.viewPosition = Point()
        edit.isEnabled = entry != null
        remove.isEnabled = entry?.ambiguous == false
        val linked = entry?.let(::linkedFeatureRows).orEmpty()
        selectCited.isEnabled = entry != null && !entry.ambiguous && linked.isNotEmpty()
        revealCited.isEnabled = selectCited.isEnabled
        open.isVisible = explicit != null
        openPubMed.isVisible = pubMed != null
        resolve.isEnabled = entry != null && !lookupRunning && client != null && pubMed != null
    }

    private fun showPopup(event: MouseEvent) {
        if (!event.isPopupTrigger) return
        val row = list.locationToIndex(event.point)
        if (row < 0 || !list.getCellBounds(row, row).contains(event.point)) return
        list.selectedIndex = row
        val popup = popupForSelection() ?: return
        list.componentPopupMenu = popup
        if (list.isShowing) popup.show(list, event.x, event.y)
    }

    private fun popupForSelection(): JPopupMenu? {
        val entry = list.selectedValue ?: return null
        return JPopupMenu().apply {
            add(ContextMenus.item("Edit reference…", "Edit the citation fields.") { editReference() })
            add(ContextMenus.item("Manage cited features…", "Choose the features citing this reference.",
                !entry.ambiguous && document().seq.features.isNotEmpty()) { manageCitedFeatures() })
            add(
                ContextMenus.item(
                    "Select in Features", "Select all features linked to this reference.",
                    !entry.ambiguous && linkedFeatureRows(entry).isNotEmpty()
                ) { selectCitedFeatures() })
            add(
                ContextMenus.item(
                    "Reveal in Sequence", "Reveal the first feature linked to this reference.",
                    !entry.ambiguous && linkedFeatureRows(entry).isNotEmpty()
                ) { revealCitedFeature() })
            for ((label, link) in listOf("link" to explicitLink(entry), "PubMed link" to pubMedLink(entry))) {
                if (link == null) continue
                add(ContextMenus.item("Open $label", "Open the reference in your browser.") { openExternal(link) })
                add(ContextMenus.item("Copy $label", "Copy the reference link.") { copy(link.toString()) })
            }
            addSeparator()
            add(ContextMenus.item("Remove reference", "Remove the reference and its feature citations.", !entry.ambiguous) {
                removeReference()
            })
        }
    }

    private fun isCurrent(target: SeqDocument, snapshot: Seq): Boolean {
        if (target === document() && target.seq === snapshot) return true
        status("The document changed. Reopen the reference dialog to continue.")
        return false
    }

    private fun pubMedId(entry: ReferenceCitations.Entry): String? =
        entry.reference.pubMed?.let { ReferenceLinks.pubMed(it, imported = true) }
            ?: entry.reference.sourceUrl?.let(ReferenceLinks::pubMed)
            ?: ReferenceLinks.pubMed(entry.citationText)

    private fun pubMedLink(entry: ReferenceCitations.Entry): URI? = pubMedId(entry)?.let(ReferenceLinks::link)

    private fun explicitLink(entry: ReferenceCitations.Entry): URI? =
        (entry.reference.sourceUrl?.let(ReferenceLinks::link) ?: ReferenceLinks.link(entry.citationText))
            ?.takeUnless { it == pubMedLink(entry) }

    private fun title(entry: ReferenceCitations.Entry): String = entry.reference.title.ifBlank {
        entry.citationText.ifBlank { entry.reference.sourceUrl ?: pubMedId(entry)?.let { "PubMed $it" } ?: "Reference" }
    }

    private fun renderer(): ListCellRenderer<ReferenceCitations.Entry> = ListCellRenderer { view, entry, _, selected, _ ->
        val ink = if (selected) view.selectionForeground else view.foreground
        JPanel(BorderLayout(7, 2)).apply {
            border = BorderFactory.createEmptyBorder(4, 7, 4, 7)
            background = if (selected) view.selectionBackground else view.background
            add(JLabel("[${entry.number}]").apply { foreground = ink }, BorderLayout.WEST)
            add(JPanel(GridLayout(0, 1, 0, 1)).apply {
                isOpaque = false
                add(JLabel(title(entry)).apply {
                    putClientProperty("html.disable", true)
                    foreground = ink
                    font = font.deriveFont(Font.BOLD)
                })
                entry.reference.authors.ifBlank { entry.reference.journal }.takeIf(String::isNotBlank)?.let { authors ->
                    add(JLabel(authors).apply {
                        putClientProperty("html.disable", true)
                        foreground = ink
                    })
                }
            }, BorderLayout.CENTER)
        }
    }
}
