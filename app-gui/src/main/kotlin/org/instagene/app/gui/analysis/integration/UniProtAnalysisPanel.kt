package org.instagene.app.gui.analysis.integration

import org.instagene.app.gui.analysis.common.BoundAnalysisPanel
import org.instagene.core.integration.UniProtClient
import org.instagene.core.sequence.Seq
import java.awt.BorderLayout
import javax.swing.*

internal class UniProtAnalysisPanel(private val openSequence: (Seq) -> Unit) : BoundAnalysisPanel() {
    private val accession = JTextField(15)
    private val fetch = JButton("Open protein")
    private val status = JLabel(" ")
    private val client by lazy { UniProtClient() }

    init {
        add(row(JLabel("UniProt accession").apply { labelFor = accession }, accession, fetch), BorderLayout.NORTH)
        add(status, BorderLayout.CENTER)
        fetch.addActionListener { importProtein() }
        accession.addActionListener { if (fetch.isEnabled) importProtein() }
    }

    private fun importProtein() {
        val id = accession.text
        fetch.isEnabled = false
        status.text = "Looking up protein…"
        object : SwingWorker<Seq, Unit>() {
            override fun doInBackground(): Seq = client.fetchProtein(id)
            override fun done() {
                fetch.isEnabled = true
                runCatching { get() }.onSuccess { seq ->
                    status.text = "Opened ${seq.name} from ${seq.metadata["SOURCE_DATABASE"]}."
                    openSequence(seq)
                }.onFailure { status.text = it.cause?.message ?: it.message ?: "UniProt import failed." }
            }
        }.execute()
    }
}
