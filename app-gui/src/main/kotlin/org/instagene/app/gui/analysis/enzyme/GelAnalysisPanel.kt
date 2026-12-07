package org.instagene.app.gui.analysis.enzyme

import org.instagene.app.gui.analysis.common.BoundAnalysisPanel
import org.instagene.core.analysis.*
import org.instagene.core.enzyme.Enzymes
import java.awt.BorderLayout
import java.io.File
import javax.swing.*

internal class GelAnalysisPanel : BoundAnalysisPanel() {
    private val enzymes = JTextField("EcoRI", 18)
    private val completion = JSpinner(SpinnerNumberModel(100, 0, 100, 5))
    private val ladder = JComboBox(VirtualGel.LADDERS.map { it.name }.toTypedArray())
    private val agarose = JSpinner(SpinnerNumberModel(1.0, 0.3, 5.0, 0.1))
    private val minutes = JSpinner(SpinnerNumberModel(45, 1, 600, 5))
    private val voltage = JSpinner(SpinnerNumberModel(100, 1, 500, 5))
    private val buffer = JComboBox(GelBuffer.entries.toTypedArray())
    private val asPcr = JCheckBox("PCR product lane")
    private val output = output()
    private val save = JButton("Save gel…").apply { isEnabled = false }
    private val lanes = JList<String>().apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private var layoutFile: GelLayoutFile? = null

    init {
        val run = JButton("Run gel")
        run.addActionListener { execute(append = false) }
        val addLane = JButton("Add Current Lane").apply { addActionListener { execute(append = true) } }
        val updateSettings = JButton("Apply Settings").apply {
            addActionListener { layoutFile?.let { showLayout(withSettings(it)) } }
        }
        val open = JButton("Open gel…").apply { addActionListener { openLayout() } }
        val up = JButton("Move Up").apply { addActionListener { changeLane(-1) } }
        val down = JButton("Move Down").apply { addActionListener { changeLane(1) } }
        val remove = JButton("Remove Lane").apply { addActionListener { changeLane(null) } }
        save.addActionListener { saveLayout() }
        add(JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(row(JLabel("Enzymes"), enzymes, JLabel("Completion %"), completion, JLabel("Ladder"), ladder, asPcr, run))
            add(row(JLabel("Agarose %"), agarose, JLabel("Minutes"), minutes, JLabel("Voltage"), voltage, JLabel("Buffer"), buffer))
            add(row(open, save, addLane, updateSettings))
        }, BorderLayout.NORTH)
        add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JPanel(BorderLayout()).apply {
            add(JScrollPane(lanes), BorderLayout.CENTER)
            add(row(up, down, remove), BorderLayout.SOUTH)
        }, JScrollPane(output)).apply { resizeWeight = 0.25 }, BorderLayout.CENTER)
    }

    private fun currentSettings() = GelSettings(
        (agarose.value as Number).toDouble(),
        (minutes.value as Number).toInt(),
        (voltage.value as Number).toInt(),
        buffer.selectedItem as GelBuffer,
    )

    private fun execute(append: Boolean) {
        runCatching {
            val standard = VirtualGel.LADDERS[ladder.selectedIndex]
            val sample = if (asPcr.isSelected) {
                GelLane.PcrProduct(doc.seq.name, doc.seq)
            } else {
                GelLane.Dna(doc.seq.name, doc.seq, Enzymes.parseList(enzymes.text), (completion.value as Number).toInt())
            }
            val prior = layoutFile.takeIf { append }
            val inputs =
                if (prior == null) listOf(GelLane.SizeStandard(standard.name, standard), sample) else listOf(sample)
            val new = GelLayoutFile(VirtualGel.run(inputs, currentSettings()))
            if (prior == null) new else withSettings(prior.copy(lanes = prior.lanes + new.lanes))
        }.onSuccess { layout ->
            showLayout(layout, layout.lanes.lastIndex)
        }.onFailure { output.text = it.message ?: "Gel simulation failed" }
    }

    private fun withSettings(layout: GelLayoutFile): GelLayoutFile {
        val settings = currentSettings()
        val migration = VirtualGelResult(emptyList(), settings)
        return layout.copy(
            agarosePercent = settings.agarosePercent, runMinutes = settings.runMinutes,
            voltage = settings.voltage, buffer = settings.buffer,
            lanes = layout.lanes.map { lane ->
                lane.copy(bands = lane.bands.map { it.copy(migration = migration.migration(it.sizeBp)) })
            },
        )
    }

    private fun changeLane(offset: Int?) {
        val layout = layoutFile ?: return
        val from = lanes.selectedIndex.takeIf { it in layout.lanes.indices } ?: return
        val ordered = layout.lanes.toMutableList()
        val to = offset?.let { from + it }
        if (to != null && to !in ordered.indices) return
        val lane = ordered.removeAt(from)
        if (to != null) ordered.add(to, lane)
        showLayout(layout.copy(lanes = ordered), to ?: from.coerceAtMost(ordered.lastIndex))
    }

    private fun showLayout(layout: GelLayoutFile, selected: Int = lanes.selectedIndex) {
        layoutFile = layout
        save.isEnabled = true
        lanes.setListData(layout.lanes.mapIndexed { index, lane -> "${index + 1}. ${lane.name}" }.toTypedArray())
        if (selected in layout.lanes.indices) lanes.selectedIndex = selected
        val settings =
            "${layout.agarosePercent}% agarose, ${layout.runMinutes} min, ${layout.voltage} V, ${layout.buffer}"
        output.text = settings + "\n\n" + layout.lanes.joinToString("\n\n") { lane ->
            "${lane.name}\n" + lane.bands.joinToString("\n") {
                "  ${it.sizeBp} bp\tintensity=${"%.2f".format(it.intensity)}\tmigration=${"%.3f".format(it.migration)}"
            }
        }
    }

    private fun openLayout() {
        val chooser = JFileChooser()
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        runCatching {
            showImportedLayout(GelLayoutFile.decode(chooser.selectedFile.readText()))
        }.onFailure { JOptionPane.showMessageDialog(this, it.message, "Unable to open gel", JOptionPane.ERROR_MESSAGE) }
    }

    fun showImportedLayout(layout: GelLayoutFile) {
        require(layout.runMinutes in 1..600 && layout.voltage in 1..500) { "Saved settings are outside the editor range." }
        agarose.value = layout.agarosePercent
        minutes.value = layout.runMinutes
        voltage.value = layout.voltage
        buffer.selectedItem = layout.buffer
        showLayout(layout, 0)
    }

    private fun saveLayout() {
        val layout = layoutFile ?: return
        val chooser = JFileChooser().apply { selectedFile = File("gel.instagenegel.json") }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val destination = chooser.selectedFile
        if (destination.exists() && JOptionPane.showConfirmDialog(
                this, "Replace ${destination.name}?", "Save gel", JOptionPane.YES_NO_OPTION,
            ) != JOptionPane.YES_OPTION
        ) return
        runCatching { destination.writeText(layout.encode()) }
            .onFailure {
                JOptionPane.showMessageDialog(
                    this,
                    it.message,
                    "Unable to save gel",
                    JOptionPane.ERROR_MESSAGE
                )
            }
    }
}
