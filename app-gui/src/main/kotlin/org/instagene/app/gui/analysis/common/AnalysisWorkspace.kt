package org.instagene.app.gui.analysis.common

import org.instagene.app.gui.analysis.alignment.AlignmentAnalysisPanel
import org.instagene.app.gui.analysis.alignment.ChromatogramAnalysisPanel
import org.instagene.app.gui.analysis.alignment.ContigAnalysisPanel
import org.instagene.app.gui.analysis.alignment.SangerAlignmentAnalysisPanel
import org.instagene.app.gui.analysis.calculator.CalculatorAnalysisPanel
import org.instagene.app.gui.analysis.enzyme.EnzymeAnalysisPanel
import org.instagene.app.gui.analysis.enzyme.GelAnalysisPanel
import org.instagene.app.gui.analysis.integration.NcbiAnalysisPanel
import org.instagene.app.gui.analysis.integration.PlasmidDatabaseAnalysisPanel
import org.instagene.app.gui.analysis.integration.UniProtAnalysisPanel
import org.instagene.app.gui.analysis.molecular.AssemblyAnalysisPanel
import org.instagene.app.gui.analysis.molecular.PcrAnalysisPanel
import org.instagene.app.gui.analysis.molecular.PrimerThermodynamicsAnalysisPanel
import org.instagene.app.gui.analysis.molecular.SiteDomesticationAnalysisPanel
import org.instagene.app.gui.analysis.sequence.*
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.prefs.Prefs
import org.instagene.core.alignment.ChromatogramRecord
import org.instagene.core.integration.NcbiClient
import org.instagene.core.sequence.Seq
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.tree.*

internal const val PRIMERS_TOOL = "Primers"
internal const val DIGEST_TOOL = "Restriction Digest"
internal const val ENZYME_REPORTS_TOOL = "Enzyme Reports"

internal class AnalysisWorkspace(
    private val onOpenSequence: (Seq) -> Unit,
    private val onReveal: (Int, Int) -> Unit,
    private val ncbiClient: NcbiClient,
    private val ncbiPollIntervalMillis: Long,
    private val prefs: Prefs,
    private val onDetached: (BoundAnalysisPanel, String, () -> Unit) -> Unit,
    private val embeddedPanels: Map<String, JComponent>,
) : JPanel(BorderLayout()) {

    private var doc = SeqDocument(Seq(""))
    private val filter = JTextField().apply {
        name = "analysisToolFilter"
        putClientProperty("JTextField.placeholderText", "Filter tools")
        accessibleContext.accessibleName = "Filter analysis tools"
    }
    private val navigation = JTree().apply {
        name = "analysisToolNavigation"
        isRootVisible = false
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        accessibleContext.accessibleName = "Analysis tools"
        cellRenderer = DefaultTreeCellRenderer().apply {
            openIcon = null
            closedIcon = null
            leafIcon = null
        }
    }
    private val noMatches = JLabel("No tools match", JLabel.CENTER)
    private val cards = JPanel(CardLayout())
    private val toolPaths = mutableMapOf<String, TreePath>()
    private var updatingNavigation = false
    private var activeToolName: String? = null
    var onToolChanged: () -> Unit = {}
    private val detachedPanels = mutableListOf<BoundAnalysisPanel>()

    private val panelFactories: Map<String, () -> BoundAnalysisPanel> = mapOf(
        "Search" to { SearchAnalysisPanel(onReveal) },
        "Alignment" to { AlignmentAnalysisPanel(prefs) },
        "Repeats / Dot Plot" to { RepeatAnalysisPanel(prefs) },
        ENZYME_REPORTS_TOOL to { EnzymeAnalysisPanel() },
        "CpG Methylation" to { CpGAnalysisPanel() },
        "Assembly" to { AssemblyAnalysisPanel(onOpenSequence) },
        "PCR / Mutagenesis" to { PcrAnalysisPanel(onOpenSequence) },
        "Translation / Structure" to { TranslationAnalysisPanel(onOpenSequence) },
        "Virtual Gel" to { GelAnalysisPanel() },
        "Calculators" to { CalculatorAnalysisPanel() },
        "NCBI / BLAST" to { NcbiAnalysisPanel(onOpenSequence, ncbiClient, ncbiPollIntervalMillis, prefs) },
        "UniProt" to { UniProtAnalysisPanel(onOpenSequence) },
        "Chromatogram" to { ChromatogramAnalysisPanel() },
        "CRISPR / gRNA" to { CrisprDesignAnalysisPanel() },
        "Sanger Alignment" to { SangerAlignmentAnalysisPanel(prefs) },
        "Sanger Contigs" to { ContigAnalysisPanel(onOpenSequence) },
        "Primer Thermo" to { PrimerThermodynamicsAnalysisPanel() },
        "Plasmid DB" to { PlasmidDatabaseAnalysisPanel(onOpenSequence) },
        "Site Domestication" to { SiteDomesticationAnalysisPanel() },
        "Statistics / Graphs" to { GraphAnalysisPanel(prefs) },
    )
    private val activePanels = mutableMapOf<String, BoundAnalysisPanel>()

    private val categories = linkedMapOf(
        "Find & Compare" to listOf("Search", "Alignment", "Repeats / Dot Plot", "NCBI / BLAST", "UniProt"),
        "Inspect Sequence" to listOf("Statistics / Graphs", "Translation / Structure", "CpG Methylation"),
        "Design & Clone" to listOf(DIGEST_TOOL, ENZYME_REPORTS_TOOL, "Assembly", "PCR / Mutagenesis", PRIMERS_TOOL,
            "Primer Thermo", "Site Domestication", "CRISPR / gRNA"),
        "Verify Results" to listOf("Virtual Gel", "Chromatogram", "Sanger Alignment", "Sanger Contigs"),
        "References & Utilities" to listOf("Plasmid DB", "Calculators"),
    )

    init {
        val scroll = JScrollPane(navigation)
        val sidebar = JPanel(BorderLayout(0, 5)).apply {
            border = BorderFactory.createEmptyBorder(5, 5, 5, 5)
            preferredSize = Dimension(215, 300)
            add(filter, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(noMatches, BorderLayout.SOUTH)
        }
        navigation.addTreeSelectionListener {
            if (!updatingNavigation) {
                val path = navigation.selectionPath
                val name = (path?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? String
                if (name != null && hasTool(name)) activateTool(name)
            }
        }
        filter.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = rebuildNavigation()
            override fun removeUpdate(e: DocumentEvent) = rebuildNavigation()
            override fun changedUpdate(e: DocumentEvent) = rebuildNavigation()
        })
        filter.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "focusTools")
        filter.actionMap.put("focusTools", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) {
                val path = navigation.selectionPath ?: toolPaths.values.firstOrNull() ?: return
                navigation.selectionPath = path
                navigation.requestFocusInWindow()
            }
        })
        filter.addActionListener {
            toolPaths.keys.firstOrNull()?.let(::selectTool)
        }
        add(sidebar, BorderLayout.WEST)
        add(cards, BorderLayout.CENTER)
        embeddedPanels.forEach { (name, panel) -> cards.add(panel, name) }

        rebuildNavigation()
        val lastTool = canonicalName(prefs.value.analysisDefaults.lastTool)
        selectTool(lastTool.takeIf(::hasTool) ?: "Search")
    }

    private fun rebuildNavigation() {
        val query = filter.text.trim()
        val root = DefaultMutableTreeNode()
        toolPaths.clear()
        for ((group, names) in categories) {
            val matching = names.filter {
                hasTool(it) && (it.contains(query, ignoreCase = true) || group.contains(query, ignoreCase = true))
            }
            if (matching.isEmpty()) continue
            val groupNode = DefaultMutableTreeNode(group)
            root.add(groupNode)
            for (name in matching) {
                val node = DefaultMutableTreeNode(name, false)
                groupNode.add(node)
                toolPaths[name] = TreePath(node.path)
            }
        }
        updatingNavigation = true
        try {
            navigation.model = DefaultTreeModel(root)
            for (index in 0 until root.childCount) {
                val group = root.getChildAt(index) as DefaultMutableTreeNode
                navigation.expandPath(TreePath(group.path))
            }
            navigation.selectionPath = toolPaths[activeToolName]
            noMatches.isVisible = toolPaths.isEmpty()
        } finally {
            updatingNavigation = false
        }
    }

    fun bindDocument(newDoc: SeqDocument) {
        doc = newDoc
        activePanels.values.forEach { it.bindDocument(newDoc) }
        detachedPanels.forEach { it.bindDocument(newDoc) }
    }

    fun selectTool(name: String) {
        val tool = canonicalName(name)
        if (!hasTool(tool)) return
        if (tool !in toolPaths) filter.text = ""
        val path = toolPaths.getValue(tool)
        navigation.scrollPathToVisible(path)
        navigation.selectionPath = path
        activateTool(tool)
    }

    private fun canonicalName(name: String): String = if (name == "Enzymes") ENZYME_REPORTS_TOOL else name

    private fun hasTool(name: String): Boolean = name in panelFactories || name in embeddedPanels

    fun useSearchPattern(pattern: String) {
        selectTool("Search")
        (activePanels.getValue("Search") as SearchAnalysisPanel).usePattern(pattern)
    }

    fun useTranslationRegion(start: Int, end: Int) {
        selectTool("Translation / Structure")
        (activePanels.getValue("Translation / Structure") as TranslationAnalysisPanel).useRegion(start, end)
    }

    fun useBlastRegion() {
        selectTool("NCBI / BLAST")
        (activePanels.getValue("NCBI / BLAST") as NcbiAnalysisPanel).useSelectedRegion()
    }

    /** Routes a trace opened from the common file chooser into its inspector. */
    fun showChromatogram(record: ChromatogramRecord, sourceFile: File? = null) {
        selectTool("Chromatogram")
        (activePanels["Chromatogram"] as? ChromatogramAnalysisPanel)
            ?.showChromatogram(record, sourceFile)
    }

    /** Routes an aligned multi-record file into the alignment viewer. */
    fun showAlignment(sequences: List<Seq>, sourceFile: File? = null) {
        selectTool("Alignment")
        (activePanels["Alignment"] as? AlignmentAnalysisPanel)
            ?.showImportedAlignment(sequences, sourceFile)
    }

    fun showGel(layout: org.instagene.core.analysis.GelLayoutFile) {
        selectTool("Virtual Gel")
        (activePanels["Virtual Gel"] as? GelAnalysisPanel)?.showImportedLayout(layout)
    }

    /** Routes already-parsed chromatogram reads to Sanger verification for the currently bound reference. */
    fun showSangerVerification(records: List<ChromatogramRecord>, sourceFiles: List<File>) {
        selectTool("Sanger Alignment")
        (activePanels["Sanger Alignment"] as? SangerAlignmentAnalysisPanel)
            ?.showDroppedReads(records, sourceFiles)
    }

    private fun activateTool(name: String) {
        if (activeToolName == name) return
        if (name !in embeddedPanels) {
            activePanels.getOrPut(name) {
                val panel = panelFactories.getValue(name).invoke().also { it.bindDocument(doc) }
                val host = JPanel(BorderLayout()).apply {
                    add(ToolHeader(name) { openExternalTool(name) }, BorderLayout.NORTH)
                    add(panel, BorderLayout.CENTER)
                }
                cards.add(host, name)
                panel
            }
        }
        (cards.layout as CardLayout).show(cards, name)
        activeToolName = name
        if (prefs.value.analysisDefaults.lastTool != name) {
            prefs.update { current -> current.copy(analysisDefaults = current.analysisDefaults.copy(lastTool = name)) }
        }
        onToolChanged()
    }

    /**
     * Opens a separate analysis instance instead of moving the selected tab's
     * component. The main tab therefore remains selected and menu actions keep
     * targeting the workflow the user chose.
     */
    internal fun openExternalTool(name: String) {
        val tool = canonicalName(name)
        val panel = panelFactories[tool]?.invoke()?.also { it.bindDocument(doc) } ?: return
        detachedPanels += panel
        onDetached(panel, tool) { detachedPanels.remove(panel) }
    }

    fun toolNames(): List<String> = panelFactories.keys.toList() + embeddedPanels.keys

    fun selectedTool(): String? = activeToolName
}
