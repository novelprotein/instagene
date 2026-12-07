package org.instagene.app.gui.analysis.alignment

import org.instagene.app.gui.analysis.common.BoundAnalysisPanel
import org.instagene.app.gui.file.FileOpenService
import org.instagene.app.gui.file.OpenedFile
import org.instagene.core.integration.Cap3Assembly
import org.instagene.core.integration.Cap3AssemblyResult
import org.instagene.core.sequence.Seq
import java.awt.BorderLayout
import javax.swing.*

internal class ContigAnalysisPanel(private val openSequence: (Seq) -> Unit) : BoundAnalysisPanel() {
    private val assemble = JButton("Choose reads and assemble…")
    private val open = JButton("Open Contig").apply { isEnabled = false }
    private val status = JLabel("Choose local sequencing reads to assemble with CAP3.")
    private val contigs = JList<String>()
    private var result: Cap3AssemblyResult? = null

    init {
        add(row(assemble, open, status), BorderLayout.NORTH)
        add(JScrollPane(contigs), BorderLayout.CENTER)
        assemble.addActionListener { assembleReads() }
        contigs.addListSelectionListener { open.isEnabled = contigs.selectedIndex >= 0 }
        open.addActionListener { result?.contigs?.getOrNull(contigs.selectedIndex)?.let(openSequence) }
    }

    private fun assembleReads() {
        val chooser = JFileChooser().apply { isMultiSelectionEnabled = true }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val files = chooser.selectedFiles.toList()
        assemble.isEnabled = false
        open.isEnabled = false
        result = null
        contigs.setListData(emptyArray())
        status.text = "Running CAP3…"
        object : SwingWorker<Cap3AssemblyResult, Unit>() {
            override fun doInBackground(): Cap3AssemblyResult {
                val reads = files.flatMap { file ->
                    val opened = FileOpenService.load(file)
                    when (opened) {
                        is OpenedFile.Chromatogram -> listOf(opened.record.toSeq())
                        else -> FileOpenService.sequenceRecords(opened).also {
                            require(it.isNotEmpty()) { "No sequencing reads found in ${file.name}." }
                        }
                    }
                }
                return Cap3Assembly.assemble(reads, cancellationRequested = { isCancelled })
            }

            override fun done() {
                assemble.isEnabled = true
                runCatching { get() }.onSuccess { assembled ->
                    result = assembled
                    contigs.setListData(assembled.contigs.map { "${it.name} (${it.length} bases)" }.toTypedArray())
                    status.text = "${assembled.contigs.size} contig(s); ${assembled.unassembledReads.size} unassembled read(s)."
                    if (assembled.contigs.isNotEmpty()) contigs.selectedIndex = 0
                }.onFailure { status.text = it.cause?.message ?: it.message ?: "CAP3 assembly failed." }
            }
        }.execute()
    }
}
