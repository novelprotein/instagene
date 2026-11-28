package org.instagene.app.gui.analysis.sequence

import org.instagene.app.gui.analysis.common.BoundAnalysisPanel
import org.instagene.app.gui.document.SeqDocument
import org.instagene.core.feature.FeatureTranslations
import org.instagene.core.molecular.CodonDesign
import org.instagene.core.sequence.SecondaryStructure
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SeqOps
import org.instagene.core.sequence.SequenceProfiles
import java.awt.BorderLayout
import javax.swing.*

internal class TranslationAnalysisPanel(private val onOpenSequence: (Seq) -> Unit) : BoundAnalysisPanel() {
    private val operation = JComboBox(arrayOf(
        "Find ORFs", "Make protein", "Reverse translate", "Optimize codons", "GC profile", "Secondary structure", "Validate CDS features",
    ))
    private val frame = JSpinner(SpinnerNumberModel(1, 1, 3, 1))
    private val profile = JComboBox(CodonDesign.PROFILES.map { it.name }.toTypedArray())
    private val window = JSpinner(SpinnerNumberModel(100, 10, 10_000, 10))
    private val output = output()
    private val input = JComboBox(arrayOf("Whole sequence")).apply {
        name = "translationInput"
        accessibleContext.accessibleName = "Translation input"
    }
    private data class Region(val document: SeqDocument, val sequence: Seq, val start: Int, val end: Int)
    private var region: Region? = null
    private var product: Seq? = null
    private var worker: SwingWorker<Pair<String, Seq?>, Unit>? = null

    init {
        val run = JButton("Analyze").apply {
            toolTipText = "Run the selected translation, codon, GC, or structure analysis."
            addActionListener { execute() }
        }
        val open = JButton("Open product").apply {
            toolTipText = "Open a translated or codon-designed product as a new sequence."
            addActionListener { product?.let(onOpenSequence) }
        }
        add(JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(row(JLabel("Input"), input, JLabel("Operation"), operation))
            add(row(JLabel("Frame"), frame, JLabel("Codon profile"), profile, JLabel("Window"), window, run, open))
        }, BorderLayout.NORTH)
        add(JScrollPane(output), BorderLayout.CENTER)
    }

    fun useRegion(start: Int, end: Int) {
        val replacement = Region(doc, doc.seq, start, end)
        if (region != replacement) clearResult()
        region = replacement
        input.model = DefaultComboBoxModel(arrayOf("Whole sequence", "Selected bases (${start + 1}–$end)"))
        input.selectedIndex = 1
        operation.selectedIndex = 1
        frame.value = 1
    }

    override fun refreshDocument() {
        val prepared = region ?: return
        if (prepared.document !== doc || prepared.sequence !== doc.seq) {
            region = null
            input.model = DefaultComboBoxModel(arrayOf("Whole sequence"))
            clearResult()
        }
    }

    private fun clearResult() {
        worker?.cancel(true)
        worker = null
        product = null
        output.text = ""
    }

    private fun execute() {
        product = null
        val selectedProfile = CodonDesign.PROFILES[profile.selectedIndex]
        val sourceSequence = doc.seq
        val prepared = region.takeIf { input.selectedIndex == 1 }
        val opIndex = operation.selectedIndex
        val frameValue = (frame.value as Number).toInt() - 1
        val windowValue = (window.value as Number).toInt()
        output.text = "Analyzing\u2026"
        worker?.cancel(true)
        worker = object : SwingWorker<Pair<String, Seq?>, Unit>() {
            override fun doInBackground(): Pair<String, Seq?> {
                val seq = prepared?.let { it.sequence.subSeq(it.start, it.end) } ?: sourceSequence
                return when (opIndex) {
                    0 -> SeqOps.findOrfs(seq).joinToString("\n") {
                        "${it.start + 1}..${it.end}\t${it.strand.symbol}\tframe ${it.frame + 1}\t${it.lengthAa} aa"
                    }.ifBlank { "No ORFs found." } to null
                    1 -> CodonDesign.makeProtein(seq, frameValue).let {
                        "${it.name}: ${it.length} aa\n\n${it.bases.chunked(80).joinToString("\n")}" to it
                    }
                    2 -> CodonDesign.reverseTranslate(seq, selectedProfile).let {
                        "${it.name}: ${it.length} bp\n\n${it.bases.chunked(80).joinToString("\n")}" to it
                    }
                    3 -> CodonDesign.optimize(seq, selectedProfile, frameValue).let {
                        "${it.name}: ${it.length} bp\n\n${it.bases.chunked(80).joinToString("\n")}" to it
                    }
                    4 -> SequenceProfiles.gcWindows(seq, windowValue).joinToString("\n") {
                        "${it.start + 1}..${it.end}\t${"%.2f".format(it.gcPercent)}% GC"
                    } to null
                    5 -> SecondaryStructure.predict(seq).let {
                        ("${it.algorithm}: ${it.pairedBases} base pair(s)\n" +
                            (it.estimatedDeltaG?.let { energy -> "ΔG ${"%.1f".format(energy)} kcal/mol" }
                                ?: "Free energy unavailable for this pairing heuristic.") +
                            "\n\n${it.sequence}\n${it.dotBracket}") to null
                    }
                    else -> FeatureTranslations.validateCodingFeatures(seq).joinToString("\n\n") {
                        FeatureTranslations.summary(it, includeCodons = false)
                    }.ifBlank { "No CDS features are annotated on this sequence." } to null
                }
            }

            override fun done() {
                if (worker !== this) return
                worker = null
                runCatching { get() }.onSuccess { (text, seq) ->
                    product = seq
                    output.text = text
                }.onFailure { output.text = it.message ?: "Analysis failed" }
            }
        }.also { it.execute() }
    }
}
