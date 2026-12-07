package org.instagene.app.gui.tool.sequence

import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.document.SeqDocument
import org.instagene.core.sequence.Feature
import org.instagene.core.sequence.SeqKind
import javax.swing.JMenu
import javax.swing.JPopupMenu

internal enum class SequenceContextAction {
    ANNOTATE, EXTRACT, EDIT_FEATURE, REVEAL_FEATURE, OPEN_FEATURES, VALIDATE_FRAME,
    SEARCH, TRANSLATE, BLAST, PRIMER_TARGET, CITE_SELECTION, CITE_SELECTION_NEW,
}

internal class SequenceContextTarget(val document: SeqDocument, val feature: Feature?) {
    val sequence = document.seq
    val start = feature?.start ?: document.selectionStart
    val end = feature?.end ?: document.selectionEnd
    val hasRange get() = start in 0 until end && end <= sequence.length
    val isNucleotide get() = sequence.kind != SeqKind.PROTEIN

    fun isCurrent(active: SeqDocument?): Boolean =
        document === active && document.seq === sequence &&
            (feature != null || (document.selectionStart == start && document.selectionEnd == end))
}

internal fun JPopupMenu.addSequenceContextActions(
    doc: SeqDocument,
    feature: Feature?,
    inFeaturesTable: Boolean = false,
    onAction: ((SequenceContextTarget, SequenceContextAction) -> Unit)?,
) {
    if (onAction == null) return
    val target = SequenceContextTarget(doc, feature)
    if (feature == null && (inFeaturesTable || !target.hasRange)) return

    fun item(action: SequenceContextAction, label: String, tooltip: String) =
        ContextMenus.item(label, tooltip) { onAction(target, action) }

    if (componentCount > 0) addSeparator()
    if (feature != null) {
        add(item(SequenceContextAction.EDIT_FEATURE, "Edit Feature…", "Edit the clicked feature."))
        add(item(SequenceContextAction.REVEAL_FEATURE, "Reveal in Sequence", "Reveal the feature in the sequence view."))
        if (!inFeaturesTable) {
            add(item(SequenceContextAction.OPEN_FEATURES, "Open in Features", "Select this feature in the Features table."))
        }
        if (target.hasRange && target.isNucleotide) {
            add(item(SequenceContextAction.VALIDATE_FRAME, "Validate Reading Frame", "Inspect translation using the annotated segments and strand."))
        }
    } else {
        add(item(SequenceContextAction.ANNOTATE, "Add Feature from Selection…", "Annotate the selected sequence."))
        add(item(SequenceContextAction.EXTRACT, "Open Selection as New Sequence", "Open a copy of the selected sequence in a new tab."))
        add(
            item(
                SequenceContextAction.CITE_SELECTION,
                "Cite with Existing Reference…",
                "Attach an existing reference to the selected base range."
            )
        )
        add(
            item(
                SequenceContextAction.CITE_SELECTION_NEW,
                "Add Reference and Cite…",
                "Create a reference for the selected base range."
            )
        )
    }
    if (!target.hasRange) return

    val input = if (feature == null) "Selection" else "Feature Span"
    add(JMenu("Use $input In").apply {
        toolTipText = "Open a tool with this range prepared as input."
        add(item(SequenceContextAction.SEARCH, "Search", "Use these bases as a pattern in the full source sequence."))
        if (target.isNucleotide) {
            if (feature == null) {
                add(item(SequenceContextAction.TRANSLATE, "Translation / Structure", "Use this range as the translation input."))
            }
            add(item(SequenceContextAction.BLAST, "NCBI / BLAST", "Prepare these bases as the query."))
            add(item(SequenceContextAction.PRIMER_TARGET, "Primer Target", "Set these coordinates as the target in Primers."))
        }
    })
}
