package org.instagene.app.gui.tool.info

import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.prefs.Prefs
import org.instagene.core.analysis.SequenceStatistics
import org.instagene.core.analysis.SequenceStats
import org.instagene.core.enzyme.HostMethylationInferenceRules
import org.instagene.core.enzyme.HostStrainSuggestionEngine
import org.instagene.core.enzyme.HostStrainSuggestionInput
import org.instagene.core.integration.NcbiClient
import org.instagene.core.sequence.*
import java.awt.*
import java.awt.event.*
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.DefaultCaret
import javax.swing.text.JTextComponent

private class SequenceClassComboBoxModel(items: Array<String>) : DefaultComboBoxModel<String>(items) {
    override fun setSelectedItem(anItem: Any?) {
        if (anItem is String && SequenceClassCatalog.isGroupLabel(anItem)) return
        super.setSelectedItem(anItem)
    }
}

/**
 * The Info tab: editable record metadata on the left and expanded sequence
 * statistics/references on the right. Both columns are independently
 * scrollable so a long description or reference list does not consume the
 * entire window.
 */
class InfoPanel(
    initial: SeqDocument,
    private val onOpen: () -> Unit,
    private val ncbiClient: NcbiClient?,
    private val openExternal: (URI) -> Unit,
    private val onStatus: (String) -> Unit,
    private val copyToClipboard: (String) -> Unit = ContextMenus::copyToClipboard,
    private val prefs: Prefs = Prefs(),
    promptForReference: (Component, ReferenceCitations.Entry?) -> SequenceReference? = ReferenceEditor::prompt,
) : JPanel(BorderLayout(0, 6)) {

    constructor(initial: SeqDocument) : this(initial, {}, null, { uri -> openInBrowser(uri) }, {})
    constructor(initial: SeqDocument, onOpen: () -> Unit) : this(initial, onOpen, null, { uri -> openInBrowser(uri) }, {})
    constructor(initial: SeqDocument, onOpen: () -> Unit, ncbiClient: NcbiClient) :
        this(initial, onOpen, ncbiClient, { uri -> openInBrowser(uri) }, {})
    constructor(initial: SeqDocument, onOpen: () -> Unit, ncbiClient: NcbiClient, prefs: Prefs, onStatus: (String) -> Unit = {}) :
        this(initial, onOpen, ncbiClient, { uri -> openInBrowser(uri) }, onStatus, ContextMenus::copyToClipboard, prefs)

    private var doc = initial
    private var docListener: SeqDocument.Listener? = null
    private var loadingFields = false
    private val pendingFields = linkedSetOf<JTextComponent>()
    private var identitySequence: Seq? = null
    private var identity: SequenceIdentity.SeguidV2? = null
    private var choosingCustomHostType = false
    private var statsSequence: Seq? = null
    private var filteringHostSuggestions = false
    private var hostFilterScheduled = false
    private var taxonomyLookupOrganism: String? = null

    private val statsAsyncThreshold = 50_000_000
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
        .withZone(ZoneId.systemDefault())

    val nameField = JTextField(24)
    val descriptionField = JTextArea(2, 24).apply {
        lineWrap = true
        wrapStyleWord = true
    }
    private val descriptionScroll = JScrollPane(descriptionField).apply {
        verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        preferredSize = Dimension(300, 52)
        minimumSize = Dimension(0, 52)
    }

    val typeCombo = JComboBox(SeqKind.entries.toTypedArray())
    val topologyCombo = JComboBox(Topology.entries.toTypedArray())
    val strandednessCombo = JComboBox(Strandedness.entries.toTypedArray())
    val strandOrientationLabel = JLabel("-")
    val orientationAndEndChemistryLabel = JLabel("-")
    val methylationLabel = JLabel("-")
    val phosphorylationLabel = JLabel("-")
    val lengthLabel = JLabel("-")
    val gcLabel = JLabel("-")
    val tmLabel = JLabel("-")
    val mwLabel = JLabel("-")
    val featuresLabel = JLabel("-")
    val primersLabel = JLabel("-")
    val historyLabel = JLabel("-")
    val fileLabel = JLabel("-")
    val openFileButton = JButton("Open File...")
    val identityValue = object : JTextArea("-") {
        override fun getPreferredSize(): Dimension = Dimension(0, super.getPreferredSize().height)
        override fun getMinimumSize(): Dimension = preferredSize
    }.apply {
        isEditable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        font = UIManager.getFont("Label.font")
        (caret as? DefaultCaret)?.updatePolicy = DefaultCaret.NEVER_UPDATE
        addComponentListener(object : ComponentAdapter() {
            private var previousWidth = -1

            override fun componentResized(e: ComponentEvent) {
                if (width == previousWidth) return
                previousWidth = width
                revalidate()
            }
        })
    }
    val copyIdentityButton = JButton("Copy")

    val authorField = JTextField(24)
    /** Kept under its historical name for callers; it is now an editable source field. */
    val ncbiSourceLabel = JTextField(24)
    val ncbiSourceField get() = ncbiSourceLabel
    val openNcbiSourceButton = JButton("Open")
    val commentsArea = JTextArea(4, 24).apply {
        lineWrap = true
        wrapStyleWord = true
        toolTipText = "Record comments from the source file or entered by the researcher; source text is not generated."
    }
    val nucleicAcidCategoryCombo = JComboBox<String>()
    val sequenceClassCombo get() = nucleicAcidCategoryCombo
    val sequenceClassLabel = JLabel("Sequence class")
    val sequenceClassCodeLabel = JLabel("").apply {
        toolTipText = "Three-letter sequence-class code; NCBI where documented, otherwise InstaGene-defined"
    }
    val labHostTypeCombo = JComboBox<String>()
    val customLabHostTypeField = JTextField(16)
    val hostStrainField = JTextField(24)
    val hostStrainCombo = JComboBox<String>()
    val originCombo = JComboBox(SequenceOrigin.entries.toTypedArray())
    val originLockCheck = JCheckBox("Lock sequence editing")
    val createdDateLabel = JLabel("-")
    val modifiedDateLabel = JLabel("-")
    val fileCreatedDateLabel = JLabel("-")
    val fileModifiedDateLabel = JLabel("-")
    val inferMethylationButton = JButton("Infer from host")
    private val methylationSourceLabel = JLabel("-")
    private val damCombo = methylationCombo()
    private val dcmCombo = methylationCombo()
    private val cpgCombo = methylationCombo()
    val damMethylationCombo get() = damCombo
    val dcmMethylationCombo get() = dcmCombo
    val cpgMethylationCombo get() = cpgCombo

    private val originLockRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        add(originLockCheck)
    }

    private val labHostTypeSuggestions = listOf(
        "",
        "E. coli",
        "Bacterial",
        "Mammalian",
        "Insect",
        "Yeast",
        "Plant",
        "Fungal",
        "Archaeal",
        "Cell-free",
        "Environmental",
        "Other",
        "Custom...",
    )

    private val compositionLabel = JLabel("-")
    private val homopolymerLabel = JLabel("-")
    private val gcSkewLabel = JLabel("-")
    private val atSkewLabel = JLabel("-")
    private val ambiguityLabel = JLabel("-")
    private val complexityLabel = JLabel("-")
    private val entropyLabel = JLabel("-")
    private val diversityLabel = JLabel("-")
    private val dinucleotideCounts = countArea()
    private val trinucleotideCounts = countArea()

    private val references = ReferencesPanel({ doc }, ncbiClient, openExternal,
        { copyText(it, "reference link") }, onStatus, promptForReference)

    val referencesList get() = references.list

    internal fun citeFeatures(document: SeqDocument, rows: Set<Int>, create: Boolean) =
        references.citeSelectedFeatures(document, rows, create)

    internal fun citeRange(document: SeqDocument, start: Int, end: Int, create: Boolean) =
        references.citeSelectedRange(document, start, end, create)

    fun configureReferenceNavigation(
        onSelectCitedFeatures: (Set<Int>) -> Unit,
        onRevealCitedFeature: (Int, Int) -> Unit,
    ) {
        references.onSelectCitedFeatures = onSelectCitedFeatures
        references.onRevealCitedFeature = onRevealCitedFeature
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        nucleicAcidCategoryCombo.model = SequenceClassComboBoxModel(SequenceClassCatalog.dropdownItems.toTypedArray())
        nucleicAcidCategoryCombo.isEditable = true
        nucleicAcidCategoryCombo.prototypeDisplayValue = "Sequence class"
        nucleicAcidCategoryCombo.renderer = sequenceClassRenderer()
        val sequenceClassField = nucleicAcidCategoryCombo.editor.editorComponent as JTextField
        nucleicAcidCategoryCombo.addActionListener { commitField(sequenceClassField) }
        labHostTypeCombo.model = DefaultComboBoxModel(labHostTypeSuggestions.toTypedArray())
        labHostTypeCombo.isEditable = false
        customLabHostTypeField.isVisible = false
        originLockCheck.toolTipText = "Temporarily prevents changes to the sequence bases while annotating a natural record."
        originLockRow.isVisible = false
        openFileButton.isVisible = false
        fileLabel.isVisible = false
        fileCreatedDateLabel.isVisible = false
        fileModifiedDateLabel.isVisible = false

        hostStrainCombo.isEditable = true
        hostStrainCombo.prototypeDisplayValue = "Host strain"
        hostStrainCombo.editor = hostStrainEditor()
        hostStrainCombo.maximumRowCount = 8
        hostStrainCombo.toolTipText = "Type to search host strains, or choose a suggestion."
        refreshHostStrainSuggestions()
        hostStrainCombo.addActionListener {
            if (!filteringHostSuggestions) commitField(hostStrainField)
        }
        prefs.addListener { refreshHostStrainSuggestions() }
        hostStrainField.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = suggestHostsOnFocus()
        })
        hostStrainField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = filterHostSuggestions()
            override fun removeUpdate(e: DocumentEvent) = filterHostSuggestions()
            override fun changedUpdate(e: DocumentEvent) = filterHostSuggestions()
        })

        ncbiSourceLabel.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updateNcbiSourceActions()
            override fun removeUpdate(e: DocumentEvent) = updateNcbiSourceActions()
            override fun changedUpdate(e: DocumentEvent) = updateNcbiSourceActions()
        })

        listOf(nameField, descriptionField, ncbiSourceLabel, authorField, sequenceClassField,
            customLabHostTypeField, hostStrainField, commentsArea).forEach(::watchField)

        typeCombo.addActionListener { changeType() }
        topologyCombo.addActionListener {
            if (!loadingFields) doc.mutate("change topology") { it.withTopology(topologyCombo.selectedItem as Topology) }
        }
        strandednessCombo.addActionListener {
            if (!loadingFields && doc.seq.kind != SeqKind.PROTEIN) {
                doc.mutate("change strandedness") {
                    it.copy(molecule = it.molecule.copy(strandedness = strandednessCombo.selectedItem as Strandedness))
                }
            }
        }
        openFileButton.addActionListener { onOpen() }
        openNcbiSourceButton.addActionListener { openNcbiSource() }
        copyIdentityButton.addActionListener { identity?.let { copyText(it.toStandardString(), "SEGUID") } }
        inferMethylationButton.addActionListener { inferMethylationFromHost() }
        originLockCheck.addActionListener {
            if (!loadingFields && doc.seq.recordMetadata.origin == SequenceOrigin.NATURAL) {
                doc.setSequenceEditingLocked(originLockCheck.isSelected)
            }
        }
        originCombo.addActionListener {
            if (!loadingFields) {
                doc.mutate("change origin") {
                    it.withRecordMetadata { copy(origin = originCombo.selectedItem as SequenceOrigin) }
                }
            }
        }
        labHostTypeCombo.addActionListener {
            if (!loadingFields) {
                choosingCustomHostType = labHostTypeCombo.selectedItem == "Custom..."
                customLabHostTypeField.isVisible = choosingCustomHostType
                if (!customLabHostTypeField.isVisible) {
                    pendingFields.remove(customLabHostTypeField)
                    commitHost(hostTypeValue(), doc.seq.recordMetadata.hostStrain)
                }
                customLabHostTypeField.parent?.revalidate()
            }
        }
        listOf(damCombo, dcmCombo, cpgCombo).forEach { combo ->
            combo.addActionListener {
                if (!loadingFields) {
                    doc.mutate("edit methylation") {
                        it.copy(molecule = it.molecule.withMethylation(
                            selectedMethylation(damCombo), selectedMethylation(dcmCombo), selectedMethylation(cpgCombo),
                        ))
                    }
                }
            }
        }

        val left = JScrollPane(buildMetadataColumn()).apply {
            border = null
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            preferredSize = Dimension(360, 480)
            minimumSize = Dimension(0, 0)
        }
        val right = JScrollPane(buildStatisticsColumn()).apply {
            border = null
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            preferredSize = Dimension(400, 480)
            minimumSize = Dimension(0, 0)
        }
        val columns = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right).apply {
            resizeWeight = 0.46
            setDividerLocation(0.46)
            border = null
            minimumSize = Dimension(0, 0)
            preferredSize = Dimension(760, 480)
        }
        add(columns, BorderLayout.CENTER)
        bindDocument(doc)
    }

    private fun buildMetadataColumn(): JPanel = infoColumn(recordPanel())

    private fun recordPanel(): JPanel = JPanel(GridBagLayout()).apply {
        border = BorderFactory.createTitledBorder("Record")
        var y = 0
        fun row(title: String, component: JComponent) {
            add(JLabel(title), constraints(0, y, anchor = GridBagConstraints.NORTHWEST))
            add(component, constraints(1, y, weightX = 1.0, anchor = GridBagConstraints.NORTHWEST))
            y++
        }
        row("Name", nameField)
        row("Description", descriptionScroll)
        row("Type", typeCombo)
        row("Topology", topologyCombo)
        row("Strandedness", strandednessCombo)
        row("End chemistry", orientationAndEndChemistryLabel)
        row("Length", lengthLabel)
        row("Sequence checksum", JPanel(BorderLayout(6, 0)).apply {
            add(identityValue, BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(copyIdentityButton, BorderLayout.NORTH)
            }, BorderLayout.EAST)
        })
        row("Created", createdDateLabel)
        row("Modified", modifiedDateLabel)
        row("NCBI source", JPanel(BorderLayout(6, 0)).apply {
            add(ncbiSourceLabel, BorderLayout.CENTER)
            add(openNcbiSourceButton, BorderLayout.EAST)
        })
        row("Author", authorField)
        add(sequenceClassLabel, constraints(0, y, anchor = GridBagConstraints.NORTHWEST))
        add(JPanel(BorderLayout(6, 0)).apply {
            add(nucleicAcidCategoryCombo, BorderLayout.CENTER)
            add(sequenceClassCodeLabel, BorderLayout.EAST)
        }, constraints(1, y, weightX = 1.0, anchor = GridBagConstraints.NORTHWEST))
        y++
        row("Host type", JPanel(BorderLayout(0, 4)).apply {
            add(labHostTypeCombo, BorderLayout.NORTH)
            add(customLabHostTypeField, BorderLayout.CENTER)
        })
        row("Host strain", JPanel(BorderLayout(6, 0)).apply {
            add(hostStrainCombo, BorderLayout.CENTER)
        })
        row("Methylation", JPanel(GridLayout(0, 1, 0, 3)).apply {
            add(methylationChoice("Dam", damCombo))
            add(methylationChoice("Dcm", dcmCombo))
            add(methylationChoice("CpG", cpgCombo))
            add(inferMethylationButton)
        })
        row("Methylation source", methylationSourceLabel)
        row("Origin", originCombo)
        row("", originLockRow)
        row("Record comments", JScrollPane(commentsArea).apply {
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            preferredSize = Dimension(300, 78)
            minimumSize = Dimension(0, 78)
        })
    }

    private fun buildStatisticsColumn(): JPanel = infoColumn(statisticsPanel(), references)

    private fun infoColumn(vararg sections: JPanel): JPanel = object : JPanel(GridBagLayout()), Scrollable {
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(rect: Rectangle, orientation: Int, direction: Int): Int = 20
        override fun getScrollableBlockIncrement(rect: Rectangle, orientation: Int, direction: Int): Int =
            (rect.height - 20).coerceAtLeast(20)

        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }.apply {
        sections.forEachIndexed { index, section -> add(section, constraints(0, index, weightX = 1.0)) }
        add(Box.createVerticalGlue(), constraints(0, sections.size, weightY = 1.0))
    }

    private fun statisticsPanel(): JPanel = JPanel(GridBagLayout()).apply {
        border = BorderFactory.createTitledBorder("Statistics")
        var y = 0
        fun row(title: String, value: JComponent) {
            add(JLabel(title), constraints(0, y, anchor = GridBagConstraints.NORTHWEST))
            add(value, constraints(1, y, weightX = 1.0, anchor = GridBagConstraints.NORTHWEST))
            y++
        }
        row("GC content", gcLabel)
        row("Melting temp", tmLabel)
        row("Mol. weight", mwLabel)
        row("Composition", compositionLabel)
        row("Longest homopolymer", homopolymerLabel)
        row("GC skew", gcSkewLabel)
        row("AT skew", atSkewLabel)
        row("Ambiguous bases", ambiguityLabel)
        row("Complexity", complexityLabel)
        row("Shannon entropy", entropyLabel)
        row("Simpson diversity", diversityLabel)
        fun counts(title: String, value: JTextArea, height: Int) {
            add(JLabel(title), constraints(0, y++).apply { gridwidth = 2 })
            add(countsScroll(value, height), constraints(0, y++, weightX = 1.0).apply { gridwidth = 2 })
        }
        counts("Dinucleotide counts", dinucleotideCounts, 42)
        counts("Trinucleotide counts", trinucleotideCounts, 76)
        row("Features", featuresLabel)
        row("Primers", primersLabel)
        row("Recorded procedures", historyLabel)
    }

    private fun countArea(): JTextArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        font = UIManager.getFont("Label.font")
    }

    private fun countsScroll(counts: JTextArea, height: Int): JScrollPane = JScrollPane(counts).apply {
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        preferredSize = Dimension(140, height)
        minimumSize = Dimension(0, height)
    }

    /** Binds this panel to another document and refreshes every field. */
    fun bindDocument(newDoc: SeqDocument) {
        if (newDoc !== doc) {
            commitPendingEdits(doc)
            pendingFields.clear()
            choosingCustomHostType = false
            docListener?.let { doc.removeListener(it) }
            doc = newDoc
            docListener?.let { doc.addListener(it) }
        }
        if (docListener == null) {
            val listener = SeqDocument.Listener { _, reason ->
                when (reason) {
                    SeqDocument.Reason.SEQUENCE -> refresh()
                    SeqDocument.Reason.EDITABILITY -> updateOriginLockUi()
                    else -> Unit
                }
            }
            docListener = listener
            doc.addListener(listener)
        }
        refresh()
    }

    /** Refreshes every field from the document without overwriting active edits. */
    fun refresh() {
        val seq = doc.seq
        loadingFields = true
        try {
            loadText(nameField, seq.name)
            loadText(descriptionField, seq.description)
            typeCombo.selectedItem = seq.kind
            topologyCombo.selectedItem = seq.topology
            strandednessCombo.selectedItem = if (seq.kind == SeqKind.PROTEIN) Strandedness.SINGLE else seq.molecule.strandedness
            strandednessCombo.isEnabled = seq.kind != SeqKind.PROTEIN
            strandOrientationLabel.text = when (seq.molecule.strandedness) {
                Strandedness.DOUBLE -> "5′→3′ / 3′→5′"
                Strandedness.SINGLE -> "5′→3′"
            }
            orientationAndEndChemistryLabel.text = listOf(
                strandOrientationLabel.text,
                buildList {
                    if (seq.molecule.fivePrimePhosphorylated) add("5′ phosphorylated")
                    if (seq.molecule.threePrimePhosphorylated) add("3′ phosphorylated")
                }.joinToString(", ").ifBlank { "no phosphorylation" },
            ).joinToString("; ")
            methylationLabel.text = methylationSummary(seq)
            methylationSourceLabel.text = seq.molecule.methylationSource.name.lowercase()
            phosphorylationLabel.text = buildList {
                if (seq.molecule.fivePrimePhosphorylated) add("5′ phosphorylated")
                if (seq.molecule.threePrimePhosphorylated) add("3′ phosphorylated")
            }.joinToString(", ").ifBlank { "none" }
            val unit = if (seq.kind == SeqKind.PROTEIN) "aa" else "bp"
            lengthLabel.text = "${seq.length} $unit"
            refreshIdentity(seq)
            fileLabel.text = doc.file?.absolutePath ?: ""
            featuresLabel.text = seq.features.size.toString()
            primersLabel.text = seq.primers.size.toString()
            historyLabel.text = seq.provenance.size.toString()

            val metadata = seq.recordMetadata
            loadText(ncbiSourceLabel, seq.metadata["ONLINE_URL"] ?: seq.metadata["ONLINE_ACCESSION"].orEmpty())
            updateNcbiSourceActions()
            loadText(authorField, metadata.resolvedAuthor().orEmpty())
            if (nucleicAcidCategoryCombo.editor.editorComponent !in pendingFields) {
                selectComboValue(nucleicAcidCategoryCombo, metadata.nucleicAcidCategory)
            }
            updateSequenceClassCode()
            if (!choosingCustomHostType) setHostTypeUi(metadata.labHostType)
            if (hostStrainField !in pendingFields) selectHostStrainSuggestion(metadata.hostStrain)
            originCombo.selectedItem = metadata.origin
            updateOriginLockUi()
            loadText(commentsArea, metadata.comments.joinToString("\n"))
            damCombo.selectedItem = seq.molecule.damState
            dcmCombo.selectedItem = seq.molecule.dcmState
            cpgCombo.selectedItem = seq.molecule.cpgState
            updateDateLabels(seq)
            references.refresh(doc)
        } finally {
            loadingFields = false
        }
        refreshStats(seq)
    }

    private fun refreshIdentity(seq: Seq) {
        val previous = identitySequence
        if (previous != null && previous.bases === seq.bases && previous.kind == seq.kind &&
            previous.topology == seq.topology && previous.molecule.strandedness == seq.molecule.strandedness
        ) return
        identitySequence = seq
        if (seq.length <= statsAsyncThreshold) {
            renderIdentity(SequenceIdentity.seguidV2Value(seq))
            return
        }
        renderIdentity(null, pending = true)
        object : SwingWorker<SequenceIdentity.SeguidV2?, Unit>() {
            override fun doInBackground(): SequenceIdentity.SeguidV2? = SequenceIdentity.seguidV2Value(seq)

            override fun done() {
                if (identitySequence === seq) renderIdentity(runCatching { get() }.getOrNull())
            }
        }.execute()
    }

    private fun renderIdentity(value: SequenceIdentity.SeguidV2?, pending: Boolean = false) {
        identity = value
        val display = value?.toString()
        identityValue.text = display ?: if (pending) "Calculating..." else "Unavailable"
        identityValue.toolTipText = display ?: if (pending) null else "SEGUID requires a nonempty sequence with a supported alphabet."
        copyIdentityButton.isEnabled = value != null
    }

    private fun openNcbiSource() {
        parseNcbiSourceInput(ncbiSourceLabel.text)?.url?.let { openExternal(URI.create(it)) }
    }

    private fun updateNcbiSourceActions() {
        val sourceUrl = parseNcbiSourceInput(ncbiSourceLabel.text)?.url
        ncbiSourceLabel.toolTipText = sourceUrl ?: "Enter an NCBI accession or nuccore URL."
        openNcbiSourceButton.isEnabled = sourceUrl != null
    }

    private fun parseNcbiSourceInput(value: String?): NcbiSource? {
        val raw = value?.trim().orEmpty()
        if (raw.isBlank()) return null
        val canonical = NcbiClient.canonicalReferenceUrl(raw)
        val uri = runCatching { URI.create(canonical) }.getOrNull() ?: return null
        if (
            !uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("www.ncbi.nlm.nih.gov", ignoreCase = true) ||
            !uri.path.startsWith("/nuccore/")
        ) return null
        val accession = uri.path.removePrefix("/nuccore/").trim('/').takeIf { it.isNotBlank() } ?: return null
        if (!accession.matches(Regex("[A-Za-z0-9_.-]+"))) return null
        return NcbiSource(accession, NcbiClient.nuccoreUrl(accession))
    }

    private fun refreshStats(seq: Seq) {
        val previous = statsSequence
        if (previous != null && previous.bases === seq.bases && previous.kind == seq.kind &&
            previous.topology == seq.topology &&
            previous.molecule.strandedness == seq.molecule.strandedness &&
            previous.molecule.fivePrimePhosphorylated == seq.molecule.fivePrimePhosphorylated &&
            previous.molecule.threePrimePhosphorylated == seq.molecule.threePrimePhosphorylated
        ) return
        statsSequence = seq
        if (seq.length <= statsAsyncThreshold) {
            renderStats(seq, SequenceStatistics.computeStats(seq))
            return
        }
        setStatsPending()
        object : SwingWorker<SequenceStatsHolder, Unit>() {
            override fun doInBackground(): SequenceStatsHolder = SequenceStatsHolder(seq, SequenceStatistics.computeStats(seq))
            override fun done() {
                if (statsSequence !== seq) return
                runCatching { get() }.onSuccess { renderStats(it.seq, it.stats) }
            }
        }.execute()
    }

    private fun openHostSuggestions() {
        if (GraphicsEnvironment.isHeadless()) return
        SwingUtilities.invokeLater {
            if (hostStrainField.isFocusOwner && hostStrainCombo.isShowing && !hostStrainCombo.isPopupVisible) {
                hostStrainCombo.showPopup()
            }
        }
    }

    private fun renderStats(seq: Seq, stats: SequenceStats) {
        gcLabel.text = "%.1f %%".format(SeqOps.gcContent(seq))
        tmLabel.text = if (seq.kind == SeqKind.PROTEIN) "n/a (protein)" else "%.1f C".format(SeqOps.meltingTemp(seq.bases))
        mwLabel.text = if (seq.kind == SeqKind.PROTEIN) "n/a" else "%.0f Da".format(SeqOps.molecularWeightDaltons(seq))
        compositionLabel.text = if (seq.kind == SeqKind.PROTEIN) {
            SequenceStatistics.aminoAcidComposition(seq).take(8).joinToString(", ") { "${it.label}: ${it.value}%" }.ifBlank { "-" }
        } else {
            stats.nucleotideComposition.entries.joinToString(" ") { "${it.key}:${it.value}" }.ifBlank { "-" }
        }
        homopolymerLabel.text = if (stats.longestHomopolymer.second == 0) "-" else "${stats.longestHomopolymer.first} × ${stats.longestHomopolymer.second}"
        gcSkewLabel.text = "%.3f".format(stats.gcSkew)
        atSkewLabel.text = "%.3f".format(stats.atSkew)
        ambiguityLabel.text = stats.ambigCount.toString()
        complexityLabel.text = "%.2f".format(stats.complexityScore)
        entropyLabel.text = "%.3f bits".format(stats.shannonEntropy)
        diversityLabel.text = "%.3f".format(stats.simpsonDiversity)
        dinucleotideCounts.text = stats.dinucleotideCounts.entries.joinToString(" ") { "${it.key}:${it.value}" }.ifBlank { "-" }
        trinucleotideCounts.text = stats.trinucleotideCounts.entries.joinToString(" ") { "${it.key}:${it.value}" }.ifBlank { "-" }
        dinucleotideCounts.caretPosition = 0
        trinucleotideCounts.caretPosition = 0
    }

    private fun setStatsPending() {
        listOf(gcLabel, tmLabel, mwLabel, compositionLabel, homopolymerLabel, gcSkewLabel, atSkewLabel, ambiguityLabel, complexityLabel, entropyLabel, diversityLabel).forEach { it.text = "..." }
        dinucleotideCounts.text = "..."
        trinucleotideCounts.text = "..."
    }

    private fun watchField(field: JTextComponent) {
        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = trackEdit()
            override fun removeUpdate(e: DocumentEvent) = trackEdit()
            override fun changedUpdate(e: DocumentEvent) = trackEdit()

            private fun trackEdit() {
                if (!loadingFields) pendingFields.add(field)
            }
        })
        field.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                if (!e.isTemporary) commitField(field)
            }
        })
        if (field is JTextField) field.addActionListener { commitField(field) }
    }

    private fun loadText(field: JTextComponent, value: String) {
        if (field !in pendingFields && field.text != value) field.text = value
    }

    /** Flushes active editors before choosing a format or capturing the save snapshot. */
    fun commitPendingEdits(document: SeqDocument = doc): Boolean {
        if (document !== doc) return true
        var valid = true
        pendingFields.toList().forEach { field -> if (!commitField(field)) valid = false }
        return valid
    }

    fun discardPendingEdits(document: SeqDocument = doc) {
        if (document !== doc) return
        pendingFields.clear()
        choosingCustomHostType = false
        refresh()
    }

    private fun commitField(field: JTextComponent): Boolean {
        if (loadingFields || field !in pendingFields) return true
        val text = field.text.trim()
        val value = text.ifBlank { null }
        val source = if (field === ncbiSourceField) parseNcbiSourceInput(value) else null
        if (field === nameField && value == null) {
            onStatus("Enter a record name")
            return false
        }
        if (field === ncbiSourceField && value != null && source == null) {
            onStatus("Enter a valid NCBI accession or nuccore URL")
            return false
        }
        pendingFields.remove(field)
        val before = doc.seq
        when (field) {
            nameField -> doc.mutate("rename") { it.withName(text) }
            descriptionField -> doc.mutate("edit description") { it.copy(description = field.text) }
            authorField -> doc.mutate("edit author") {
                if (value == it.recordMetadata.resolvedAuthor()) it
                else it.withRecordMetadata { copy(author = value) }
            }
            ncbiSourceField -> doc.mutate("edit NCBI source") {
                val keys = setOf("ONLINE_URL", "ONLINE_ACCESSION")
                val updated = if (source == null) emptyMap()
                else mapOf("ONLINE_URL" to source.url, "ONLINE_ACCESSION" to source.accession)
                val nextMetadata = it.metadata - keys + updated
                if (nextMetadata == it.metadata) it else it.copy(
                    metadata = nextMetadata,
                    recordMetadata = it.recordMetadata.copy(
                        headerFields = it.recordMetadata.headerFields.filterNot { field -> field.key in keys },
                    ),
                )
            }
            commentsArea -> doc.mutate("edit record comments") {
                val comments = field.text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                if (comments == it.recordMetadata.comments) it else it.copy(
                    metadata = it.metadata - "COMMENT",
                    recordMetadata = it.recordMetadata.copy(
                        comments = comments,
                        headerFields = it.recordMetadata.headerFields.filterNot { field -> field.key == "COMMENT" },
                    ),
                )
            }
            hostStrainField -> {
                commitHost(doc.seq.recordMetadata.labHostType, value)
                rememberHostStrain(value)
            }
            customLabHostTypeField -> {
                choosingCustomHostType = false
                commitHost(value, doc.seq.recordMetadata.hostStrain)
            }
            nucleicAcidCategoryCombo.editor.editorComponent -> doc.mutate("edit sequence class") {
                it.withRecordMetadata { copy(nucleicAcidCategory = selectedSequenceClass()) }
            }
        }
        if (doc.seq === before) refresh()
        return true
    }

    private fun changeType() {
        if (loadingFields) return
        val before = doc.seq
        val target = typeCombo.selectedItem as SeqKind
        if (target == before.kind) return
        val converted = when {
            before.kind == SeqKind.PROTEIN || target == SeqKind.PROTEIN -> before.copy(kind = target)
            target == SeqKind.RNA -> SeqOps.transcribe(before)
            else -> SeqOps.backTranscribe(before)
        }
        val invalid = Alphabet.invalidCharacters(converted.bases, target)
        val incompatible = when (target) {
            SeqKind.DNA -> converted.bases.any { it.equals('U', ignoreCase = true) }
            SeqKind.RNA -> converted.bases.any { it.equals('T', ignoreCase = true) }
            SeqKind.PROTEIN -> false
        }
        if (invalid.isNotEmpty() || incompatible) {
            onStatus("The sequence contains characters outside the ${target.name} alphabet")
            refresh()
            return
        }
        val next = if (target == SeqKind.PROTEIN) {
            converted.copy(molecule = converted.molecule.copy(strandedness = Strandedness.SINGLE))
        } else converted
        if (!doc.mutate("change sequence type") { next }) {
            onStatus("Unlock sequence editing to change the bases")
            refresh()
        }
    }

    private fun commitHost(type: String?, strain: String?) {
        val metadata = doc.seq.recordMetadata
        if (metadata.labHostType == type && metadata.hostStrain == strain) return
        doc.mutate("edit record host") {
            it.copy(
                molecule = moleculeInferredFromHost(it.molecule, type, strain),
                recordMetadata = metadata.copy(labHostType = type, hostStrain = strain),
            )
        }
    }

    private fun moleculeInferredFromHost(molecule: MoleculeProperties, type: String?, strain: String?): MoleculeProperties {
        val inference = HostMethylationInferenceRules.infer(type, strain)
        val profile = inference.profile
        val source = if (inference.matchedHost == null) MethylationSource.UNKNOWN else MethylationSource.INFERRED
        return molecule.withMethylation(profile.dam, profile.dcm, profile.cpg, source)
    }

    private fun inferMethylationFromHost() {
        commitPendingEdits()
        val metadata = doc.seq.recordMetadata
        val inference = HostMethylationInferenceRules.infer(metadata.labHostType, metadata.hostStrain)
        doc.mutate("infer methylation") {
            it.copy(molecule = moleculeInferredFromHost(it.molecule, metadata.labHostType, metadata.hostStrain))
        }
        onStatus(inference.matchedHost?.let { "Inferred methylation from $it" }
            ?: "Host methylation is unknown; choose states manually")
    }

    private fun methylationChoice(label: String, combo: JComboBox<MethylationState>): JPanel = JPanel(BorderLayout(2, 0)).apply {
        add(JLabel(label), BorderLayout.WEST)
        add(combo, BorderLayout.CENTER)
    }

    private fun refreshHostStrainSuggestions() {
        val current = hostStrainField.text
        val values = hostSuggestionValues()
            .distinctBy { it.trim().lowercase() }
            .toTypedArray()
        loadingFields = true
        try {
            hostStrainCombo.model = DefaultComboBoxModel(values)
            selectHostStrainSuggestion(current)
        } finally {
            loadingFields = false
        }
    }

    private fun selectHostStrainSuggestion(value: String?) {
        val match = value?.trim()?.takeIf { it.isNotEmpty() }?.let { requested ->
            (0 until hostStrainCombo.itemCount)
                .map(hostStrainCombo::getItemAt)
                .firstOrNull { it.equals(requested, ignoreCase = true) }
        }
        if (match != null) {
            hostStrainCombo.selectedItem = match
        } else {
            hostStrainCombo.editor.item = value.orEmpty()
        }
    }

    private fun filterHostSuggestions() {
        if (loadingFields || filteringHostSuggestions || !hostStrainField.hasFocus() || hostFilterScheduled) return
        hostFilterScheduled = true
        SwingUtilities.invokeLater {
            hostFilterScheduled = false
            if (loadingFields || filteringHostSuggestions || !hostStrainField.hasFocus()) return@invokeLater
            val query = hostStrainField.text.trim()
            val values = hostSuggestionValues().filter {
                query.isBlank() || it.contains(query, ignoreCase = true)
            }.distinctBy { it.trim().lowercase() }
            filteringHostSuggestions = true
            loadingFields = true
            try {
                val current = hostStrainField.text
                hostStrainCombo.model = DefaultComboBoxModel(values.toTypedArray())
                hostStrainCombo.editor.item = current
            } finally {
                loadingFields = false
                filteringHostSuggestions = false
            }
        }
    }

    private fun hostStrainEditor(): ComboBoxEditor = object : ComboBoxEditor {
        private val listeners = mutableListOf<ActionListener>()

        override fun getEditorComponent() = hostStrainField
        override fun setItem(anObject: Any?) {
            val value = anObject?.toString().orEmpty()
            if (hostStrainField.text != value) hostStrainField.text = value
        }
        override fun getItem(): Any = hostStrainField.text
        override fun selectAll() = hostStrainField.selectAll()
        override fun addActionListener(listener: ActionListener) { listeners += listener }
        override fun removeActionListener(listener: ActionListener) { listeners -= listener }
    }

    private fun rememberHostStrain(value: String?) {
        val strain = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val suggestions = (listOf(strain) + prefs.value.hostStrainSuggestions)
            .distinctBy { it.lowercase() }
            .take(50)
        prefs.update { it.copy(hostStrainSuggestions = suggestions) }
    }

    private fun hostSuggestionValues(taxonomy: List<String> = doc.seq.recordMetadata.taxonomy): List<String> {
        val metadata = doc.seq.recordMetadata
        val ranked = HostStrainSuggestionEngine.suggest(
            HostStrainSuggestionInput(
                sequenceKind = doc.seq.kind,
                hostType = hostTypeValue(),
                hostStrain = hostStrainField.text,
                organism = metadata.organism,
                taxonomy = taxonomy,
                description = doc.seq.description,
            ),
            limit = 20,
        ).map { it.strain }
        return (listOf("") + ranked + prefs.value.hostStrainSuggestions)
            .distinctBy { it.trim().lowercase() }
    }

    private fun suggestHostsOnFocus() {
        refreshHostStrainSuggestions()
        openHostSuggestions()
        val organism = doc.seq.recordMetadata.organism?.trim().orEmpty()
        val client = ncbiClient
        if (client == null || organism.isBlank() || taxonomyLookupOrganism == organism) return
        taxonomyLookupOrganism = organism
        val input = HostStrainSuggestionInput(
            sequenceKind = doc.seq.kind,
            hostType = hostTypeValue(),
            hostStrain = hostStrainField.text,
            organism = organism,
            taxonomy = doc.seq.recordMetadata.taxonomy,
            description = doc.seq.description,
        )
        val savedHosts = prefs.value.hostStrainSuggestions
        object : SwingWorker<List<String>, Unit>() {
            override fun doInBackground(): List<String> {
                val taxonomy = client.fetchTaxonomy(organism)
                val ranked = HostStrainSuggestionEngine.suggest(
                    input.copy(organism = taxonomy.scientificName, taxonomy = input.taxonomy + taxonomy.lineage),
                    limit = 20,
                ).map { it.strain }
                return (listOf("") + ranked + savedHosts).distinctBy { it.trim().lowercase() }
            }

            override fun done() {
                runCatching { get() }.onSuccess { values ->
                    loadingFields = true
                    try {
                        hostStrainCombo.model = DefaultComboBoxModel(values.toTypedArray())
                        selectHostStrainSuggestion(hostStrainField.text)
                    } finally {
                        loadingFields = false
                    }
                }.onFailure {
                    taxonomyLookupOrganism = null
                    onStatus("NCBI taxonomy lookup failed: ${it.message ?: "unknown error"}")
                }
            }
        }.execute()
    }

    private fun updateOriginLockUi() {
        val natural = originCombo.selectedItem == SequenceOrigin.NATURAL
        originLockRow.isVisible = natural
        originLockCheck.isVisible = natural
        originLockCheck.isEnabled = natural
        if (!natural) {
            originLockCheck.isSelected = false
            if (doc.sequenceEditingLocked) doc.setSequenceEditingLocked(false)
        } else {
            originLockCheck.isSelected = doc.sequenceEditingLocked
        }
        originLockRow.parent?.revalidate()
        originLockRow.parent?.repaint()
    }

    private fun setHostTypeUi(value: String?) {
        val known = labHostTypeSuggestions.any { it.equals(value, ignoreCase = true) }
        if (known) {
            labHostTypeCombo.selectedItem = labHostTypeSuggestions.first { it.equals(value, ignoreCase = true) }
            customLabHostTypeField.text = ""
            customLabHostTypeField.isVisible = false
        } else if (value.isNullOrBlank()) {
            labHostTypeCombo.selectedItem = ""
            customLabHostTypeField.text = ""
            customLabHostTypeField.isVisible = false
        } else {
            labHostTypeCombo.selectedItem = "Custom..."
            customLabHostTypeField.text = value
            customLabHostTypeField.isVisible = true
        }
    }

    private fun hostTypeValue(): String? = if (labHostTypeCombo.selectedItem == "Custom...") {
        customLabHostTypeField.text.trim().ifBlank { null }
    } else {
        labHostTypeCombo.selectedItem?.toString()?.trim()?.ifBlank { null }
    }

    private fun updateDateLabels(seq: Seq) {
        createdDateLabel.text = formatDate(seq.recordMetadata.createdAt)
        modifiedDateLabel.text = formatDate(seq.recordMetadata.modifiedAt)
    }

    private fun formatDate(value: Long?): String = value?.let { dateFormatter.format(Instant.ofEpochMilli(it)) } ?: "-"

    private fun copyText(text: String, label: String) {
        runCatching { copyToClipboard(text) }
            .onSuccess { onStatus("Copied $label") }
            .onFailure { onStatus("Copy failed: ${it.message ?: "clipboard unavailable"}") }
    }

    private fun methylationSummary(seq: Seq): String = buildList {
        if (seq.molecule.damState == MethylationState.METHYLATED) add("Dam")
        if (seq.molecule.dcmState == MethylationState.METHYLATED) add("Dcm")
        if (seq.molecule.cpgState == MethylationState.METHYLATED) add("CpG")
        if (seq.molecule.damState == MethylationState.UNKNOWN) add("Dam?")
        if (seq.molecule.dcmState == MethylationState.UNKNOWN) add("Dcm?")
        if (seq.molecule.cpgState == MethylationState.UNKNOWN) add("CpG?")
    }.joinToString(", ").ifBlank { "none" }

    /** Commits a name edit through the same path as the field's Enter action. */
    fun renameTo(newName: String) {
        nameField.text = newName
        commitField(nameField)
    }

    private fun sequenceClassRenderer(): DefaultListCellRenderer = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>,
            value: Any?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean,
        ): Component {
            val rendered = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
            val label = rendered as? JLabel ?: return rendered
            val classLabel = value as? String
            when {
                SequenceClassCatalog.isGroupLabel(classLabel) -> {
                    label.font = label.font.deriveFont(Font.BOLD)
                    label.isEnabled = false
                }
                index >= 0 -> SequenceClassCatalog.option(classLabel)?.let { option ->
                    label.text = option.displayLabel
                }
            }
            return rendered
        }
    }

    private fun selectedSequenceClass(): String? = (nucleicAcidCategoryCombo.editor.item as? String)
        ?.trim()
        ?.ifBlank { null }
        ?.let { SequenceClassCatalog.option(it)?.label ?: it }
        ?.takeUnless(SequenceClassCatalog::isGroupLabel)

    private fun updateSequenceClassCode() {
        sequenceClassCodeLabel.text = SequenceClassCatalog.option(selectedSequenceClass())?.sequenceCode.orEmpty()
    }

    private fun selectComboValue(combo: JComboBox<String>, value: String?) {
        if (value == null && combo.itemCount > 0) combo.selectedItem = combo.getItemAt(0) else combo.selectedItem = value
    }

    private fun methylationCombo(): JComboBox<MethylationState> = JComboBox(MethylationState.entries.toTypedArray())

    private fun selectedMethylation(combo: JComboBox<MethylationState>): Boolean? = when (combo.selectedItem as? MethylationState) {
        MethylationState.METHYLATED -> true
        MethylationState.UNMETHYLATED -> false
        else -> null
    }

    private fun constraints(
        x: Int,
        y: Int,
        weightX: Double = 0.0,
        weightY: Double = 0.0,
        anchor: Int = GridBagConstraints.WEST,
    ): GridBagConstraints =
        GridBagConstraints().apply {
            gridx = x
            gridy = y
            this.weightx = weightX
            this.weighty = weightY
            this.anchor = anchor
            fill = GridBagConstraints.HORIZONTAL
            insets = Insets(3, 6, 3, 6)
        }

    private data class SequenceStatsHolder(val seq: Seq, val stats: SequenceStats)

    private data class NcbiSource(val accession: String, val url: String)

    private companion object {
        fun openInBrowser(uri: URI) {
            if (Desktop.isDesktopSupported()) runCatching { Desktop.getDesktop().browse(uri) }
        }
    }
}
