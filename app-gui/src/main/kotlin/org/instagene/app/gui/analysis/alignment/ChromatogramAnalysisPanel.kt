package org.instagene.app.gui.analysis.alignment

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.instagene.app.gui.analysis.common.BoundAnalysisPanel
import org.instagene.app.gui.component.printVectorView
import org.instagene.app.gui.file.FileOpenService
import org.instagene.app.gui.file.OpenedFile
import org.instagene.core.alignment.ChromatogramRecord
import org.instagene.core.sequence.SequenceIdentity
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.io.File
import javax.swing.*

@Serializable
private data class TraceCorrections(
    val schemaVersion: Int = 1,
    val sequenceSha256: String,
    val calls: Map<Int, Char>,
    val traceSha256: String? = null,
)

internal class ChromatogramAnalysisPanel : BoundAnalysisPanel() {
    private val fileField = JTextField(36).apply { isEditable = false }
    private val output = output()
    private val plot = JPanel(BorderLayout())
    private val position = JSpinner(SpinnerNumberModel(1, 1, 1, 1))
    private val signal = object : JPanel() {
        override fun paintComponent(graphics: Graphics) {
            super.paintComponent(graphics)
            val trace = record?.trace ?: return
            val center = trace.peakPositions.getOrNull((position.value as Int) - 1) ?: return
            val from = (center - 110).coerceAtLeast(0)
            val to = center + 110
            val amplitude = trace.channels.values.maxOfOrNull { channel ->
                channel.subList(from.coerceAtMost(channel.size), (to + 1).coerceAtMost(channel.size))
                    .maxOrNull() ?: 0
            }?.coerceAtLeast(1) ?: 1
            val bottom = height - 24
            fun x(sample: Int) =
                12 + (sample - from).toDouble().times((width - 24).coerceAtLeast(1)).div(to - from).toInt()

            fun y(value: Int) = bottom - (value.toDouble() / amplitude * (bottom - 8)).toInt()
            val colors =
                mapOf('A' to Color(0x19834B), 'C' to Color(0x3975C9), 'G' to Color(0x777777), 'T' to Color(0xD14A4A))
            trace.channels.forEach { (base, channel) ->
                graphics.color = colors[base] ?: foreground
                for (sample in from + 1..minOf(to, channel.lastIndex)) {
                    graphics.drawLine(x(sample - 1), y(channel[sample - 1]), x(sample), y(channel[sample]))
                }
            }
            val current = record ?: return
            val index = (position.value as Int) - 1
            graphics.color = foreground
            graphics.drawLine(x(center), 3, x(center), bottom)
            trace.peakPositions.forEachIndexed { call, peak ->
                val base = current.bases.getOrNull(call)
                if (base != null && peak in from..to) {
                    graphics.color = colors[calls[call] ?: base] ?: foreground
                    graphics.drawString((calls[call] ?: base).toString(), x(peak) - 3, bottom + 15)
                }
            }
            graphics.color = foreground
            val quality = current.qualities.getOrNull(index)?.let { "Q$it" } ?: "quality unavailable"
            graphics.drawString("Call ${index + 1} · $quality", 8, 15)
        }
    }.apply { preferredSize = Dimension(450, 170) }
    private var record: ChromatogramRecord? = null
    private var sourceFile: File? = null
    private var calls: Map<Int, Char> = emptyMap()
    private val undo = java.util.ArrayDeque<Map<Int, Char>>()
    private val editButton = JButton("Correct call…").apply { isEnabled = false }
    private val undoButton = JButton("Undo correction").apply { isEnabled = false }
    private val openCorrections = JButton("Open corrections…").apply { isEnabled = false }
    private val saveCorrections = JButton("Save corrections…").apply { isEnabled = false }
    private val printSignal = JButton("Print trace…").apply { isEnabled = false }

    init {
        val choose = JButton("Open chromatogram...")
        choose.addActionListener { open() }
        editButton.addActionListener { editCall() }
        undoButton.addActionListener {
            if (undo.isNotEmpty()) {
                calls = undo.pop()
                render()
            }
        }
        openCorrections.addActionListener { transferCorrections(saving = false) }
        saveCorrections.addActionListener { transferCorrections(saving = true) }
        printSignal.addActionListener { printVectorView(signal, record?.name ?: "Chromatogram") }
        position.addChangeListener { signal.repaint() }
        plot.add(row(JLabel("Center on call"), position), BorderLayout.NORTH)
        plot.add(signal, BorderLayout.CENTER)
        plot.isVisible = false
        add(JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(row(choose, fileField))
            add(row(editButton, undoButton, openCorrections, saveCorrections, printSignal))
        }, BorderLayout.NORTH)
        add(JPanel(BorderLayout()).apply {
            add(plot, BorderLayout.NORTH)
            add(JScrollPane(output), BorderLayout.CENTER)
        }, BorderLayout.CENTER)
    }

    private fun open() {
        val chooser = JFileChooser()
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        output.text = "Opening ${file.name}…"
        Thread {
            runCatching { FileOpenService.load(file) }
                .onSuccess { opened ->
                    SwingUtilities.invokeLater {
                        (opened as? OpenedFile.Chromatogram)?.let { showChromatogram(it.record, file) }
                            ?: run { output.text = "'${file.name}' is not a chromatogram." }
                    }
                }
                .onFailure { error -> SwingUtilities.invokeLater { output.text = error.message ?: "Unable to read chromatogram" } }
        }.apply { isDaemon = true; name = "ChromatogramReader-${file.name}" }.start()
    }

    /** Shows a trace supplied by the unified file-open flow without rereading it on the EDT. */
    internal fun showChromatogram(record: ChromatogramRecord, sourceFile: File? = null) {
        this.record = record
        this.sourceFile = sourceFile
        fileField.text = sourceFile?.absolutePath ?: record.source
        calls = emptyMap()
        undo.clear()
        editButton.isEnabled = record.bases.isNotEmpty()
        openCorrections.isEnabled = true
        saveCorrections.isEnabled = true
        val callCount = minOf(record.bases.length, record.trace?.peakPositions?.size ?: 0)
        position.model = SpinnerNumberModel(1, 1, callCount.coerceAtLeast(1), 1)
        plot.isVisible = callCount > 0 && record.trace?.hasSignal() == true
        printSignal.isEnabled = plot.isVisible
        render()
    }

    private fun editCall() {
        val trace = record ?: return
        val position = JSpinner(SpinnerNumberModel(1, 1, trace.bases.length, 1))
        val base = JComboBox(arrayOf('A', 'C', 'G', 'T', 'N'))
        if (JOptionPane.showConfirmDialog(
                this,
                row(JLabel("Position"), position, JLabel("Call"), base),
                "Correct trace call",
                JOptionPane.OK_CANCEL_OPTION,
            ) != JOptionPane.OK_OPTION
        ) return
        correctCall((position.value as Int) - 1, base.selectedItem as Char)
    }

    private fun correctCall(index: Int, chosen: Char) {
        val trace = record ?: return
        require(index in trace.bases.indices && chosen in "ACGTN") { "Invalid trace position or base." }
        val updated = if (chosen == trace.bases[index]) calls - index else calls + (index to chosen)
        if (updated != calls) {
            undo.push(calls)
            calls = updated
            render()
        }
    }

    private fun transferCorrections(saving: Boolean) {
        if (record == null) return
        val chooser = JFileChooser()
        if (saving) chooser.selectedFile = File("trace-corrections.json")
        val choice = if (saving) chooser.showSaveDialog(this) else chooser.showOpenDialog(this)
        if (choice != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        if (saving && file.exists() &&
            JOptionPane.showConfirmDialog(this, "Replace ${file.name}?", "Save corrections", JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION
        ) return
        runCatching {
            if (saving) saveCorrectionsTo(file) else loadCorrectionsFrom(file)
        }.onFailure { JOptionPane.showMessageDialog(this, it.message, "Trace corrections", JOptionPane.ERROR_MESSAGE) }
    }

    private fun saveCorrectionsTo(file: File) {
        val trace = checkNotNull(record)
        val source = sourceFile
        require(
            source == null || (
                    source.canonicalFile != file.canonicalFile &&
                            !runCatching {
                                java.nio.file.Files.isSameFile(
                                    source.toPath(),
                                    file.toPath()
                                )
                            }.getOrDefault(false)
                    )
        ) { "Choose a separate file for corrections." }
        val hash = SequenceIdentity.sha256(trace.toSeq())
        file.writeText(Json.encodeToString(TraceCorrections(2, hash, calls, traceDigest(trace))))
    }

    private fun loadCorrectionsFrom(file: File) {
        val trace = checkNotNull(record)
        val saved = Json.decodeFromString<TraceCorrections>(file.readText())
        require(
            saved.schemaVersion in 1..2 && saved.sequenceSha256 == SequenceIdentity.sha256(trace.toSeq()) &&
                    (saved.schemaVersion == 1 || saved.traceSha256 == traceDigest(trace))
        ) {
            "Corrections do not match these trace calls."
        }
        require(saved.calls.all { (index, base) -> index in trace.bases.indices && base in "ACGTN" }) {
            "Corrections contain an invalid position or base."
        }
        if (calls != saved.calls) {
            undo.push(calls)
            calls = saved.calls
            render()
        }
    }

    private fun traceDigest(trace: ChromatogramRecord): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = java.nio.ByteBuffer.allocate(Int.SIZE_BYTES)
        fun add(value: Int) {
            buffer.putInt(0, value)
            digest.update(buffer.array())
        }

        fun addAll(values: List<Int>) {
            add(values.size)
            values.forEach(::add)
        }
        addAll(trace.qualities)
        addAll(trace.trace?.peakPositions.orEmpty())
        trace.trace?.channels?.toSortedMap()?.forEach { (channel, samples) ->
            add(channel.code)
            addAll(samples)
        }
        return java.util.HexFormat.of().formatHex(digest.digest())
    }

    private fun render() {
        val record = record ?: return
        undoButton.isEnabled = undo.isNotEmpty()
        signal.repaint()
        output.text = buildString {
            val threshold = 20
            append("${record.name}: ${record.bases.length} called bases\n")
            append("Quality overlay: ! marks bases below Q$threshold\n\n")
            record.bases.forEachIndexed { index, base ->
                val quality = record.qualities.getOrNull(index) ?: 0
                val marker = if (quality < threshold) "!" else " "
                val corrected = calls[index]
                append(
                    "%6d  %c  quality=%3d  %s %s".format(
                        index + 1,
                        corrected ?: base,
                        quality,
                        marker,
                        "#".repeat((quality / 5).coerceAtMost(20))
                    )
                )
                if (corrected != null && corrected != base) append("  [original call: $base]")
                appendLine()
            }
        }
    }
}
