package org.instagene.app.gui

import com.sun.net.httpserver.HttpServer
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.edit.SequenceEditService
import org.instagene.app.gui.prefs.Prefs
import org.instagene.app.gui.tool.info.InfoPanel
import org.instagene.app.gui.tool.info.ReferenceEditor
import org.instagene.core.analysis.SequenceStatistics
import org.instagene.core.integration.NcbiClient
import org.instagene.core.io.SeqIO
import org.instagene.core.sequence.*
import java.awt.event.FocusEvent
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.border.TitledBorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InfoPanelMetadataTest {

    @Test
    fun infoPanelShowsResolvedAuthorAndActualStructuredReferences() {
        onEdt {
            val document = SeqDocument(
                Seq(
                    name = "imported",
                    bases = "ACGT",
                    recordMetadata = SequenceRecordMetadata(
                        author = null,
                        references = listOf(
                            SequenceReference(
                                reference = "[1]",
                                authors = "Researcher A",
                                title = "The source plasmid",
                                journal = "Journal",
                                pubMed = "12345678",
                            ),
                        ),
                    ),
                ),
            )
            val panel = InfoPanel(document)

            assertEquals("Researcher A", panel.authorField.text)
            assertEquals(1, panel.referencesList.model.size)
            assertEquals("The source plasmid", panel.referencesList.model.getElementAt(0).reference.title)
        }
    }

    @Test
    fun infoPanelLeavesNewRecordsBlankWithoutProvenance() {
        onEdt {
            val document = SeqDocument(Seq(name = "new", bases = "ACGT"))
            val panel = InfoPanel(document)

            assertEquals("", panel.authorField.text)
            assertEquals(0, panel.referencesList.model.size)
            assertEquals("", panel.ncbiSourceLabel.text)
            assertEquals(false, panel.openNcbiSourceButton.isEnabled)
        }

    }

    @Test
    fun infoPanelUsesResponsiveSizingWithoutExcessiveMargins() {
        onEdt {
            val panel = InfoPanel(SeqDocument(Seq(name = "sized", bases = "ACGT")))

            assertTrue(panel.preferredSize.width <= 800)
            assertTrue(panel.preferredSize.height <= 500)
            assertTrue(panel.minimumSize.width < panel.preferredSize.width)
            assertTrue(panel.minimumSize.height < panel.preferredSize.height)
        }
    }

    @Test
    fun infoPanelShowsAndOpensOnlyAnExplicitNcbiSourceUrl() {
        onEdt {
            val sourceUrl = "https://www.ncbi.nlm.nih.gov/nuccore/J01749.1"
            val opened = mutableListOf<URI>()
            val panel = InfoPanel(
                SeqDocument(Seq(name = "source", bases = "ACGT", metadata = mapOf("ONLINE_URL" to sourceUrl))),
                {},
                null,
                { opened += it },
                {},
            )

            assertEquals(sourceUrl, panel.ncbiSourceLabel.text)
            assertTrue(panel.openNcbiSourceButton.isEnabled)
            panel.openNcbiSourceButton.doClick()
            assertEquals(listOf(URI.create(sourceUrl)), opened)
        }
    }

    @Test
    fun infoPanelRejectsNonNcbiSourceUrls() {
        onEdt {
            val panel = InfoPanel(
                SeqDocument(Seq(name = "source", bases = "ACGT", metadata = mapOf("ONLINE_URL" to "https://example.org/record"))),
            )

            assertEquals("https://example.org/record", panel.ncbiSourceLabel.text)
            assertEquals(false, panel.openNcbiSourceButton.isEnabled)
        }
    }

    @Test
    fun infoPanelAppliesEditableRecordMetadataAndHostInference() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "AAGATCAA"))
            val panel = InfoPanel(document)

            panel.authorField.text = "Record author"
            panel.nucleicAcidCategoryCombo.selectedItem = "Bacterial"
            panel.labHostTypeCombo.selectedItem = "Bacterial"
            panel.hostStrainField.text = "DH5α"
            panel.originCombo.selectedItem = SequenceOrigin.SYNTHETIC
            panel.originLockCheck.isSelected = true
            panel.commentsArea.text = "first comment\nsecond comment"
            panel.commitPendingEdits()

            assertEquals("Record author", document.seq.recordMetadata.author)
            assertEquals("Bacterial", document.seq.recordMetadata.nucleicAcidCategory)
            assertEquals("Bacterial", document.seq.recordMetadata.labHostType)
            assertEquals("DH5α", document.seq.recordMetadata.hostStrain)
            assertEquals(SequenceOrigin.SYNTHETIC, document.seq.recordMetadata.origin)
            assertEquals(false, document.seq.recordMetadata.originLocked)
            assertEquals(listOf("first comment", "second comment"), document.seq.recordMetadata.comments)
            assertEquals(MethylationState.METHYLATED, document.seq.molecule.damState)
            assertEquals(MethylationState.METHYLATED, document.seq.molecule.dcmState)
            assertEquals(MethylationState.UNKNOWN, document.seq.molecule.cpgState)
            assertEquals(MethylationSource.INFERRED, document.seq.molecule.methylationSource)
            assertNotNull(document.seq.recordMetadata.createdAt)
            assertNotNull(document.seq.recordMetadata.modifiedAt)
        }
    }

    @Test
    fun unknownHostClearsStaleMethylationInference() {
        onEdt {
            val panel = InfoPanel(SeqDocument(Seq(name = "record", bases = "AAGATCAA")))
            panel.labHostTypeCombo.selectedItem = "Bacterial"
            panel.hostStrainField.text = "DH5α"
            panel.inferMethylationButton.doClick()
            assertEquals(MethylationState.METHYLATED, panel.damMethylationCombo.selectedItem)

            panel.hostStrainField.text = "unknown host"
            panel.inferMethylationButton.doClick()
            assertEquals(MethylationState.UNKNOWN, panel.damMethylationCombo.selectedItem)
            assertEquals(MethylationState.UNKNOWN, panel.dcmMethylationCombo.selectedItem)
        }
    }

    @Test
    fun sequenceClassUsesGroupedChoicesButStoresOneExplicitValue() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val panel = InfoPanel(document)

            assertEquals("Sequence class", panel.sequenceClassLabel.text)
            assertEquals(SequenceClassCatalog.dropdownItems, (0 until panel.sequenceClassCombo.itemCount).map(panel.sequenceClassCombo::getItemAt))
            assertTrue(SequenceClassCatalog.dropdownItems.contains("Plant (PLT)"))
            assertTrue(SequenceClassCatalog.dropdownItems.contains("Expressed sequence tag (EST)"))

            panel.sequenceClassCombo.selectedItem = "Biological source"
            assertEquals("", panel.sequenceClassCombo.selectedItem)

            panel.sequenceClassCombo.editor.item = "Biological source"
            panel.commitPendingEdits()
            assertEquals(null, document.seq.recordMetadata.nucleicAcidCategory)

            panel.sequenceClassCombo.selectedItem = "Expressed sequence tag"
            assertEquals("EST", panel.sequenceClassCodeLabel.text)
            panel.commitPendingEdits()
            assertEquals("Expressed sequence tag", document.seq.recordMetadata.nucleicAcidCategory)

            panel.sequenceClassCombo.selectedItem = "Bacterial"
            assertEquals("Bacterial", document.seq.recordMetadata.nucleicAcidCategory)
            assertEquals("BCT", panel.sequenceClassCodeLabel.text)

            panel.sequenceClassCombo.selectedItem = "Plant"
            assertEquals("PLT", panel.sequenceClassCodeLabel.text)
        }
    }

    @Test
    fun sequenceClassPreservesStoredCustomValues() {
        onEdt {
            val document = SeqDocument(
                Seq(
                    name = "record",
                    bases = "ACGT",
                    recordMetadata = SequenceRecordMetadata(nucleicAcidCategory = "Legacy classification"),
                ),
            )
            val panel = InfoPanel(document)

            assertEquals("Legacy classification", panel.sequenceClassCombo.editor.item)
            panel.commitPendingEdits()
            assertEquals("Legacy classification", document.seq.recordMetadata.nucleicAcidCategory)
        }
    }

    @Test
    fun infoPanelConsolidatesPropertiesAndReferencesAndKeepsOnlyRecordDates() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val panel = InfoPanel(document)

            val titles = titledPanels(panel)
            assertTrue("Record" in titles)
            assertTrue("Properties" !in titles)
            assertTrue("Record metadata" !in titles)
            assertTrue("Statistics" in titles)
            assertTrue("References" in titles)
            assertTrue("Methylation" !in titles)
            assertTrue("Scientific references" !in titles)
            assertTrue("File" !in titles)
            assertTrue(panel.damMethylationCombo.isVisible)
            assertTrue(panel.commentsArea.closestTitledPanel("Record"))
            assertTrue(!panel.commentsArea.closestTitledPanel("References"))
            assertTrue(panel.referencesList.closestTitledPanel("References"))
            assertEquals("5′→3′ / 3′→5′; 5′ phosphorylated", panel.orientationAndEndChemistryLabel.text)
            assertEquals("-", panel.createdDateLabel.text)
            assertEquals("-", panel.modifiedDateLabel.text)
            assertTrue(!panel.openFileButton.isVisible)
            assertTrue(!panel.fileLabel.isVisible)
        }
    }

    @Test
    fun bundledExamplesExposeBothRecordDates() {
        onEdt {
            SeqIO.Samples.ALL.forEach { sample ->
                val panel = InfoPanel(SeqDocument(sample))
                assertTrue(panel.createdDateLabel.text != "-", sample.name)
                assertTrue(panel.modifiedDateLabel.text != "-", sample.name)
                assertNotNull(sample.recordMetadata.createdAt, sample.name)
            }
        }
    }

    @Test
    fun infoPanelAppliesAndOpensEditableNcbiAccession() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val opened = mutableListOf<URI>()
            val panel = InfoPanel(document, {}, null, { opened += it }, {}, {}, Prefs())

            panel.ncbiSourceField.text = "J01749.1"
            assertTrue(panel.openNcbiSourceButton.isEnabled)
            panel.openNcbiSourceButton.doClick()
            panel.commitPendingEdits()

            val expected = "https://www.ncbi.nlm.nih.gov/nuccore/J01749.1"
            assertEquals(listOf(URI.create(expected)), opened)
            assertEquals(expected, document.seq.metadata["ONLINE_URL"])
            assertEquals("J01749.1", document.seq.metadata["ONLINE_ACCESSION"])

            panel.ncbiSourceField.text = "https://example.org/not-ncbi"
            panel.commitPendingEdits()
            assertEquals(expected, document.seq.metadata["ONLINE_URL"])
        }
    }

    @Test
    fun hostSuggestionsIncludeCommonValuesAndRememberCustomStrains() {
        onEdt {
            val prefs = Prefs()
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val panel = InfoPanel(document, {}, null, {}, {}, {}, prefs)

            assertTrue((0 until panel.labHostTypeCombo.itemCount).map(panel.labHostTypeCombo::getItemAt).contains("Plant"))
            assertTrue((0 until panel.hostStrainCombo.itemCount).map(panel.hostStrainCombo::getItemAt).contains("DH5α"))
            assertTrue(panel.hostStrainCombo.itemCount > 5)
            panel.hostStrainField.text = "My local host"
            panel.hostStrainField.dispatchEvent(FocusEvent(panel.hostStrainField, FocusEvent.FOCUS_GAINED))
            assertEquals("My local host", panel.hostStrainField.text)
            panel.commitPendingEdits()

            assertTrue(prefs.value.hostStrainSuggestions.contains("My local host"))
            assertTrue((0 until panel.hostStrainCombo.itemCount).map(panel.hostStrainCombo::getItemAt).contains("My local host"))
        }

        @Test
        fun focusingHostFieldRanksTaxonomyMatchedHostsInDropdown() {
            onEdt {
                val document = SeqDocument(
                    Seq(
                        name = "record",
                        bases = "ACGT",
                        recordMetadata = SequenceRecordMetadata(organism = "Escherichia coli"),
                    ),
                )
                val panel = InfoPanel(document)

                panel.hostStrainField.dispatchEvent(FocusEvent(panel.hostStrainField, FocusEvent.FOCUS_GAINED))

                assertEquals("DH5α", panel.hostStrainCombo.getItemAt(1))
            }
        }
    }

    @Test
    fun naturalSequenceLockBlocksBasesButAllowsMetadataAndAnnotations() {
        onEdt {
            val document = SeqDocument(
                Seq(
                    name = "natural",
                    bases = "ACGT",
                    recordMetadata = SequenceRecordMetadata(origin = SequenceOrigin.NATURAL),
                ),
            )
            val panel = InfoPanel(document)

            assertTrue(panel.originLockCheck.isVisible)
            assertEquals(false, panel.originLockCheck.isSelected)
            panel.originLockCheck.doClick()
            assertTrue(document.sequenceEditingLocked)
            assertEquals(false, SequenceEditService.insert(document, "A"))
            assertEquals("ACGT", document.seq.bases)
            assertTrue(document.mutate("add annotation") { it.withComment("annotated") })
            assertEquals(listOf("annotated"), document.seq.recordMetadata.comments)

            panel.originCombo.selectedItem = SequenceOrigin.SYNTHETIC
            assertTrue(!panel.originLockCheck.isVisible)
            assertTrue(!document.sequenceEditingLocked)
            assertTrue(SequenceEditService.insert(document, "A"))
            assertEquals("AACGT", document.seq.bases)
        }
    }

    @Test
    fun copyUsesTheCurrentSeguidAndDescriptionStartsCompact() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val statuses = mutableListOf<String>()
            val copied = mutableListOf<String>()
            val panel = InfoPanel(
                document,
                {},
                null,
                {},
                { statuses += it },
                { copied += it },
            )

            assertEquals(2, panel.descriptionField.rows)
            panel.copyIdentityButton.doClick()
            assertEquals(1, copied.size)
            assertTrue(copied.single().startsWith("ldseguid="))
            assertEquals(copied.single().replace('=', ' '), panel.identityValue.text)
            assertTrue(panel.identityValue.lineWrap)
            assertTrue(descendants(panel).filterIsInstance<javax.swing.JLabel>().any { it.text == "Sequence checksum" })
            assertEquals("Copied SEGUID", statuses.last())

            assertEquals(null, document.seq.metadata[SequenceIdentity.SEGUID_KEY])
            panel.topologyCombo.selectedItem = Topology.CIRCULAR
            panel.strandednessCombo.selectedItem = Strandedness.SINGLE
            panel.copyIdentityButton.doClick()
            assertTrue(copied.last().startsWith("csseguid="))
            assertEquals(copied.last().replace('=', ' '), panel.identityValue.text)
            assertTrue(panel.descriptionField.lineWrap)
        }
    }

    @Test
    fun switchesTypeWithoutChangingCoordinatesAndHonorsTheBaseLock() {
        onEdt {
            val feature = Feature("gene", "gene", 0, 3)
            val document = SeqDocument(Seq(
                name = "record", bases = "ATGC", features = listOf(feature),
                recordMetadata = SequenceRecordMetadata(origin = SequenceOrigin.NATURAL),
            ))
            val panel = InfoPanel(document)
            document.setSequenceEditingLocked(true)
            panel.typeCombo.selectedItem = SeqKind.RNA
            assertEquals(SeqKind.DNA, panel.typeCombo.selectedItem)

            document.setSequenceEditingLocked(false)
            panel.typeCombo.selectedItem = SeqKind.RNA
            assertEquals("AUGC", document.seq.bases)
            panel.typeCombo.selectedItem = SeqKind.PROTEIN
            assertEquals(SeqKind.RNA, document.seq.kind)
            panel.typeCombo.selectedItem = SeqKind.DNA
            panel.typeCombo.selectedItem = SeqKind.PROTEIN
            assertEquals(SeqKind.PROTEIN, document.seq.kind)
            assertEquals("ATGC", document.seq.bases)
            assertEquals(listOf(feature), document.seq.features)
            assertTrue(!panel.strandednessCombo.isEnabled)
            document.undo()
            assertEquals(SeqKind.DNA, panel.typeCombo.selectedItem)
            assertTrue(panel.strandednessCombo.isEnabled)
        }
    }

    @Test
    fun commitsDraftsToTheOldDocumentBeforeSwitching() {
        onEdt {
            val old = SeqDocument(Seq(name = "old", bases = "ACGT"))
            val next = SeqDocument(Seq(name = "next", bases = "AACG"))
            val panel = InfoPanel(old)
            panel.nameField.text = "edited name"
            old.mutate("other change") { it.withTopology(Topology.CIRCULAR) }
            assertEquals("edited name", panel.nameField.text)
            panel.authorField.text = "direct edit"
            panel.authorField.postActionEvent()
            assertEquals("direct edit", old.seq.recordMetadata.author)
            panel.bindDocument(next)
            assertEquals("edited name", old.seq.name)
            assertEquals("next", next.seq.name)
            assertEquals("next", panel.nameField.text)
        }
    }

    @Test
    fun addsEditsAndRemovesNumberedReferencesWithSeparateLinks() {
        onEdt {
            val document = SeqDocument(Seq(name = "record", bases = "ACGT"))
            val opened = mutableListOf<URI>()
            val panel = InfoPanel(document, {}, null, { opened += it }, {}, promptForReference = { _, entry ->
                if (entry == null) SequenceReference(title = "First title", pubMed = "12345678", sourceUrl = "10.1000/example")
                else entry.reference.copy(reference = entry.citationText, title = "Citation title")
            })
            val remove = findButton(panel, "Remove reference")
            assertTrue(!remove.isEnabled)
            findButton(panel, "Add reference\u2026").doClick()
            assertTrue(remove.isEnabled)
            assertEquals(1, panel.referencesList.selectedValue.number)
            findButton(panel, "Open link").doClick()
            findButton(panel, "Open PubMed").doClick()
            assertEquals(listOf(URI.create("https://doi.org/10.1000/example"), URI.create("https://pubmed.ncbi.nlm.nih.gov/12345678/")), opened)
            findButton(panel, "Edit\u2026").doClick()
            assertEquals("Citation title", document.seq.recordMetadata.references.single().title)
            remove.doClick()
            assertEquals(0, panel.referencesList.model.size)
            assertTrue(!remove.isEnabled)
            document.undo()
            assertEquals("Citation title", panel.referencesList.model.getElementAt(0).reference.title)
            assertEquals(1, panel.referencesList.model.getElementAt(0).number)
            assertTrue(remove.isEnabled)

            val duplicateReferences = listOf(
                SequenceReference(reference = "2", title = "First imported reference"),
                SequenceReference(reference = "2", title = "Second imported reference"),
            )
            panel.bindDocument(SeqDocument(Seq(bases = "ACGT", recordMetadata = SequenceRecordMetadata(
                references = duplicateReferences,
            ))))
            assertEquals(2, panel.referencesList.selectedValue.number)
            assertTrue(!remove.isEnabled)
        }
    }

    @Test
    fun referenceActionsNavigateToLinkedFeatures() {
        onEdt {
            val document = SeqDocument(
                Seq(
                    name = "record",
                    bases = "ACGTACGT",
                    features = listOf(
                        Feature("linked", "gene", 1, 4, qualifiers = mapOf("citation" to listOf("[1]"))),
                        Feature("unlinked", "gene", 5, 7),
                    ),
                    recordMetadata = SequenceRecordMetadata(
                        references = listOf(SequenceReference("1", title = "Source")),
                    ),
                )
            )
            val selectedRows = mutableListOf<Set<Int>>()
            val revealedRanges = mutableListOf<Pair<Int, Int>>()
            val panel = InfoPanel(document)
            panel.configureReferenceNavigation(
                onSelectCitedFeatures = { selectedRows += it },
                onRevealCitedFeature = { start, end -> revealedRanges += start to end },
            )
            panel.referencesList.setSelectedIndex(0)

            findButton(panel, "Select in Features").doClick()
            findButton(panel, "Reveal in Sequence").doClick()

            assertEquals(listOf(setOf(0)), selectedRows)
            assertEquals(listOf(1 to 4), revealedRanges)
        }
    }

    @Test
    fun validatesAndNormalizesReferenceInputs() {
        assertEquals(null, ReferenceEditor.validate(SequenceReference(authors = "Author only")).reference)
        assertEquals(ReferenceEditor.Field.LINK,
            ReferenceEditor.validate(SequenceReference(sourceUrl = "ftp://example.org/paper")).field)
        assertEquals(ReferenceEditor.Field.PUBMED,
            ReferenceEditor.validate(SequenceReference(pubMed = "example.org/paper")).field)
        val accepted = requireNotNull(ReferenceEditor.validate(SequenceReference(
            pubMed = "https://www.ncbi.nlm.nih.gov/pubmed/12345678/",
            sourceUrl = "doi:10.1000/paper",
        )).reference)
        assertEquals("12345678", accepted.pubMed)
        assertEquals("https://doi.org/10.1000/paper", accepted.sourceUrl)
        assertEquals("https://publisher.example/paper?id=1", ReferenceEditor.validate(
            SequenceReference(sourceUrl = "publisher.example/paper?id=1"),
        ).reference?.sourceUrl)
        assertEquals(null, ReferenceEditor.validate(
            SequenceReference(sourceUrl = "https://user@publisher.example/paper"),
        ).reference)
    }

    @Test
    fun lookupPromotesAReferenceAndIgnoresResultsAfterSwitchingDocuments() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/esummary.fcgi") { exchange ->
            val id = exchange.requestURI.query.substringAfter("&id=").substringBefore('&')
            if (id == "12345679") {
                entered.countDown()
                release.await(10, SECONDS)
            }
            val response = """{"result":{"$id":{"title":"Resolved title","fulljournalname":"Journal"}}}""".toByteArray()
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val client = NcbiClient(baseUrl = "http://127.0.0.1:" + server.address.port)
            val doc = SeqDocument(Seq(bases = "ACGT", recordMetadata = SequenceRecordMetadata(
                freeformReferences = listOf("PMID: 12345678", "PMID: 12345679"),
            )))
            val next = SeqDocument(Seq(bases = "AACG", recordMetadata = SequenceRecordMetadata(
                freeformReferences = listOf("PMID: 99887766"),
            )))
            val success = CountDownLatch(1)
            val panel = onEdt {
                InfoPanel(doc, {}, client, {}, { if (it == "Resolved PubMed 12345678") success.countDown() }).also {
                    it.referencesList.setSelectedIndex(0)
                    findButton(it, "Resolve NCBI").doClick()
                }
            }
            assertTrue(success.await(10, SECONDS))
            onEdt {
                assertEquals("Resolved title", doc.seq.recordMetadata.references.first().title)
                panel.referencesList.setSelectedIndex(1)
                findButton(panel, "Resolve NCBI").doClick()
            }
            assertTrue(entered.await(10, SECONDS))
            val completedAfterSwitch = CountDownLatch(1)
            onEdt {
                panel.bindDocument(next)
                panel.referencesList.setSelectedIndex(0)
                findButton(panel, "Resolve NCBI").addPropertyChangeListener("enabled") {
                    if (it.newValue == true) completedAfterSwitch.countDown()
                }
            }
            release.countDown()
            assertTrue(completedAfterSwitch.await(10, SECONDS))
            onEdt {
                assertEquals("PMID: 12345679", ReferenceCitations.entries(doc.seq)[1].citationText)
                assertEquals("", doc.seq.recordMetadata.references[1].title)
                assertEquals(listOf("PMID: 99887766"), next.seq.recordMetadata.freeformReferences)
                assertTrue(next.seq.recordMetadata.references.isEmpty())
            }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test
    fun statisticsKeepEveryCountInWrappingTextAreas() {
        onEdt {
            val bases = buildString {
                for (a in "ACGT") for (b in "ACGT") for (c in "ACGT") append("$a$b$c")
            }
            val seq = Seq(bases = bases)
            val panel = InfoPanel(SeqDocument(seq))
            val areas = descendants(panel).filterIsInstance<JTextArea>()
                .filter { it.closestTitledPanel("Statistics") }.toList()
            val stats = SequenceStatistics.computeStats(seq)
            assertEquals(2, areas.size)
            assertTrue(areas.all { it.lineWrap && it.wrapStyleWord })
            assertEquals(stats.dinucleotideCounts.entries.map { it.key + ":" + it.value }, areas[0].text.split(' '))
            assertEquals(stats.trinucleotideCounts.entries.map { it.key + ":" + it.value }, areas[1].text.split(' '))
        }
    }

    private fun findButton(root: JComponent, text: String): JButton =
        descendants(root).filterIsInstance<JButton>().first { it.text == text }

    @Test
    fun importedPubMedNoteStillOpensTheCanonicalLink() {
        onEdt {
            val reference = SequenceReference(reference = "2", pubMed = "2985470 [RefSeq]")
            val document = SeqDocument(Seq(bases = "ACGT", recordMetadata = SequenceRecordMetadata(references = listOf(reference))))
            val opened = mutableListOf<URI>()
            val panel = InfoPanel(document, {}, null, { opened += it }, {})
            panel.referencesList.setSelectedIndex(0)
            assertTrue(panel.commitPendingEdits())
            assertTrue(!document.isDirty)
            findButton(panel, "Open PubMed").doClick()
            assertEquals(listOf(URI.create("https://pubmed.ncbi.nlm.nih.gov/2985470/")), opened)
        }
    }

    private fun descendants(root: java.awt.Component): Sequence<java.awt.Component> = sequence {
        yield(root)
        if (root is java.awt.Container) root.components.forEach { yieldAll(descendants(it)) }
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: T? = null
        var failure: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun titledPanels(root: JComponent): List<String> = buildList {
        fun visit(component: java.awt.Component) {
            val titled = (component as? JComponent)?.border as? TitledBorder
            titled?.title?.let(::add)
            if (component is java.awt.Container) component.components.forEach(::visit)
        }
        visit(root)
    }

    private fun JComponent.closestTitledPanel(title: String): Boolean {
        var current: java.awt.Container? = this
        while (current != null) {
            val titled = (current as? JComponent)?.border as? TitledBorder
            if (titled?.title == title) return true
            current = current.parent
        }
        return false
    }
}
