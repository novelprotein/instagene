package org.instagene.app.gui.tool.info

import org.instagene.core.sequence.ReferenceCitations
import org.instagene.core.sequence.SequenceReference
import java.awt.Component
import java.awt.BorderLayout
import java.awt.Dialog
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.*

object ReferenceEditor {
    fun prompt(parent: Component, entry: ReferenceCitations.Entry?): SequenceReference? {
        val old = entry?.reference ?: SequenceReference()
        val title = JTextField(old.title, 30)
        val citation = JTextField(entry?.citationText.orEmpty(), 30)
        val authors = JTextField(old.authors, 30)
        val journal = JTextField(old.journal, 30)
        val pmid = JTextField(old.pubMed.orEmpty(), 30)
        val link = JTextField(old.sourceUrl.orEmpty(), 30)
        val feedback = JLabel(" ").apply { foreground = UIManager.getColor("Component.error.focusedBorderColor") ?: foreground }
        val form = JPanel(GridBagLayout()).apply {
            val fields = listOf(
                "Title" to title, "Citation text" to citation, "Authors" to authors, "Journal" to journal,
                "PubMed ID or link" to pmid, "DOI or URL" to link,
            )
            fields.forEachIndexed { row, (label, field) ->
                add(JLabel(label).apply { labelFor = field }, constraints(0, row))
                add(field, constraints(1, row))
            }
            add(feedback, constraints(0, fields.size).apply { gridwidth = 2 })
        }
        val heading = if (entry == null) "Add reference" else "Edit reference [${entry.number}]"
        val dialog = JDialog(SwingUtilities.getWindowAncestor(parent), heading, Dialog.ModalityType.APPLICATION_MODAL)
        val accept = JButton(if (entry == null) "Add" else "Save")
        val cancel = JButton("Cancel")
        dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        dialog.add(form, BorderLayout.CENTER)
        dialog.add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(cancel); add(accept) }, BorderLayout.SOUTH)
        dialog.rootPane.defaultButton = accept
        cancel.addActionListener { dialog.dispose() }
        dialog.rootPane.registerKeyboardAction({ dialog.dispose() }, KeyStroke.getKeyStroke("ESCAPE"),
            JComponent.WHEN_IN_FOCUSED_WINDOW)
        var result: SequenceReference? = null
        accept.addActionListener {
            val candidate = old.copy(
                reference = citation.text.trim(),
                title = title.text.trim(),
                authors = authors.text.trim(),
                journal = journal.text.trim(),
                pubMed = pmid.text.trim().ifBlank { null },
                sourceUrl = link.text.trim().ifBlank { null },
            )
            val checked = validate(candidate, entry?.reference)
            if (checked.reference != null) {
                result = checked.reference
                dialog.dispose()
            } else {
                feedback.text = checked.message
                when (checked.field) {
                    Field.PUBMED -> pmid
                    Field.LINK -> link
                    null -> title
                }.requestFocusInWindow()
            }
        }
        dialog.pack()
        dialog.setLocationRelativeTo(parent)
        dialog.isVisible = true
        dialog.dispose()
        return result
    }

    enum class Field { PUBMED, LINK }

    data class Validation(val reference: SequenceReference?, val message: String = "", val field: Field? = null)

    fun validate(candidate: SequenceReference, old: SequenceReference? = null): Validation {
        val pmid = candidate.pubMed?.let { value -> if (value == old?.pubMed) value else ReferenceLinks.pubMed(value)
            ?: return Validation(null, "Enter a PubMed ID or PubMed link.", Field.PUBMED) }
        val url = candidate.sourceUrl?.let { value -> if (value == old?.sourceUrl) value else ReferenceLinks.link(value)?.toString()
            ?: return Validation(null, "Enter a valid DOI or web address.", Field.LINK) }
        if (candidate.reference.isBlank() && candidate.title.isBlank() && pmid == null && url == null) {
            return Validation(null, "Enter a title, citation text, or identifier.")
        }
        return Validation(candidate.copy(pubMed = pmid, sourceUrl = url))
    }

    private fun constraints(x: Int, y: Int): GridBagConstraints = GridBagConstraints().apply {
        gridx = x
        gridy = y
        insets = Insets(4, 5, 4, 5)
        fill = GridBagConstraints.HORIZONTAL
        weightx = if (x == 1) 1.0 else 0.0
    }
}
