package org.instagene.core.io

import org.instagene.core.sequence.Feature
import org.instagene.core.sequence.FeatureSegment
import org.instagene.core.sequence.MoleculeProperties
import org.instagene.core.sequence.PrimerAnnotation
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.Strand
import org.instagene.core.sequence.Strandedness
import org.instagene.core.sequence.Topology
import org.w3c.dom.Element
import java.io.File
import java.io.RandomAccessFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

data class SnapGeneImportResult(val sequence: Seq, val warnings: List<String>)

/** Read-only importer for the documented DNA and feature packets. */
object SnapGeneImport {
    fun read(file: File): SnapGeneImportResult = RandomAccessFile(file, "r").use { input ->
        val warnings = linkedSetOf("SnapGene-specific display settings and some molecule properties are not imported.")
        require(input.readUnsignedByte() == 0x09 && input.readInt() == 14 &&
            input.readBytes(8).decodeToString() == "SnapGene") { "Invalid SnapGene file header." }
        input.skipBytes(6)
        var bases: String? = null
        var topology = Topology.LINEAR
        var strandedness = Strandedness.DOUBLE
        val featurePackets = mutableListOf<ByteArray>()
        val primerPackets = mutableListOf<ByteArray>()
        val notesPackets = mutableListOf<ByteArray>()
        while (input.filePointer < input.length()) {
            val type = input.readUnsignedByte()
            val length = input.readInt()
            require(length >= 0 && length.toLong() <= input.length() - input.filePointer) { "Invalid SnapGene packet length." }
            when (type) {
                0 -> {
                    require(bases == null && length > 1) { "Invalid SnapGene DNA packet." }
                    val flags = input.readUnsignedByte()
                    if (flags and 1 != 0) topology = Topology.CIRCULAR
                    strandedness = if (flags and 2 != 0) Strandedness.DOUBLE else Strandedness.SINGLE
                    bases = input.readBytes(length - 1).decodeToString().uppercase()
                    require(bases.all { it in "ACGTRYSWKMBDHVN" }) { "SnapGene DNA packet contains unsupported residues." }
                }
                10 -> featurePackets += input.readBytes(length)
                5 -> primerPackets += input.readBytes(length)
                6 -> notesPackets += input.readBytes(length)
                else -> {
                    warnings += "Skipped unsupported SnapGene packet 0x${type.toString(16).padStart(2, '0')}."
                    input.seek(input.filePointer + length)
                }
            }
        }
        val sequence = requireNotNull(bases) { "No DNA sequence found in ${file.name}." }
        val features = featurePackets.flatMap { bytes ->
            val root = parseXml(bytes, "Features")
            root.elements("Feature").mapNotNull { feature ->
                runCatching { readFeature(feature, sequence.length, topology) }.getOrElse {
                    warnings += "Skipped a feature with an unsupported or invalid location."
                    null
                }
            }
        }
        val primers = primerPackets.flatMap { bytes ->
            runCatching { parseXml(bytes, "Primers") }.getOrElse {
                warnings += "Skipped an invalid SnapGene primer packet."
                return@flatMap emptyList()
            }.elements("Primer").flatMap { primer ->
                val name = primer.getAttribute("name").ifBlank { "Primer" }
                val full = primer.getAttribute("sequence").uppercase()
                val sites = primer.elements("BindingSite")
                if (sites.isEmpty()) warnings += "Skipped an unplaced SnapGene primer."
                sites.mapNotNull { site ->
                    val range = site.getAttribute("location").split('-')
                    val start = range.getOrNull(0)?.toIntOrNull()
                    val last = range.getOrNull(1)?.toIntOrNull()
                    val strand = site.getAttribute("boundStrand")
                    if (range.size != 2 || start == null || last == null ||
                        start !in sequence.indices || last !in start until sequence.length ||
                        full.isEmpty() || full.any { it !in "ACGTRYSWKMBDHVN" } || strand !in setOf("", "0", "1")) {
                        warnings += "Skipped a SnapGene primer with an invalid or unsupported binding site."
                        return@mapNotNull null
                    }
                    val annealed = site.getAttribute("annealedBases").uppercase()
                    val extension = if (annealed.isNotEmpty() && full.endsWith(annealed)) full.removeSuffix(annealed) else ""
                    PrimerAnnotation(name, full.removePrefix(extension), start, last + 1,
                        if (strand == "1") Strand.REVERSE else Strand.FORWARD, extension,
                        primer.firstText("Description").ifBlank { primer.firstText("Notes") })
                }.distinctBy { Triple(it.bindingStart, it.bindingEnd, it.strand) }
            }
        }
        val descriptions = notesPackets.mapNotNull { bytes ->
            runCatching {
                val notes = parseXml(bytes, "Notes")
                val text = listOf("Description", "Comments").map { notes.firstText(it) }.filter(String::isNotBlank).distinct()
                if (notes.childNodes.let { children ->
                        (0 until children.length).any { children.item(it) is Element &&
                            children.item(it).nodeName !in setOf("Description", "Comments") }
                    }) warnings += "Some SnapGene notes fields are not imported."
                text.joinToString("\n").takeIf(String::isNotBlank)
            }.getOrElse {
                warnings += "Skipped an invalid SnapGene notes packet."
                null
            }
        }
        SnapGeneImportResult(Seq(name = file.nameWithoutExtension, bases = sequence, topology = topology,
            features = features, primers = primers, description = descriptions.distinct().joinToString("\n"),
            molecule = MoleculeProperties(strandedness = strandedness)), warnings.toList())
    }

    private fun parseXml(bytes: ByteArray, tag: String): Element {
        val factory = DocumentBuilderFactory.newDefaultInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(bytes.inputStream()).documentElement.also {
            require(it.tagName == tag) { "Invalid SnapGene $tag packet." }
        }
    }

    private fun Element.firstText(tag: String): String =
        getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()

    private fun readFeature(element: Element, length: Int, topology: Topology): Feature {
        val strand = if (element.getAttribute("directionality") == "2") Strand.REVERSE else Strand.FORWARD
        val segments = element.elements("Segment").filterNot { it.getAttribute("type") == "gap" }.flatMap { segment ->
            val coordinates = segment.getAttribute("range").split('-')
            require(coordinates.size == 2)
            val start = coordinates[0].toInt() - 1
            val end = coordinates[1].toInt()
            require(start in 0 until length && end in 1..length)
            if (start < end) listOf(FeatureSegment(start, end, strand))
            else {
                require(topology == Topology.CIRCULAR)
                listOf(FeatureSegment(start, length, strand), FeatureSegment(0, end, strand))
            }
        }.let { if (strand == Strand.REVERSE) it.asReversed() else it }
        require(segments.isNotEmpty())
        val qualifiers = mutableMapOf<String, List<String>>()
        element.elements("Q").forEach { qualifier ->
            val key = qualifier.getAttribute("name")
            if (key.isNotBlank()) {
                qualifiers[key] = qualifiers[key].orEmpty() + qualifier.elements("V").mapNotNull { value ->
                    listOf("text", "predef", "int").firstOrNull(value::hasAttribute)?.let(value::getAttribute)
                }
            }
        }
        return Feature(
            name = element.getAttribute("name").ifBlank { qualifiers["label"]?.firstOrNull() ?: "Feature" },
            type = element.getAttribute("type").ifBlank { "misc_feature" },
            start = segments.minOf { it.start },
            end = segments.maxOf { it.end },
            strand = strand,
            qualifiers = qualifiers,
            segments = segments,
        )
    }

    private fun Element.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }

    private fun RandomAccessFile.readBytes(size: Int): ByteArray = ByteArray(size).also(::readFully)
}
