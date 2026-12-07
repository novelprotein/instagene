package org.instagene.core.sequence

/** Numbered record references and their feature qualifiers. */
object ReferenceCitations {
    const val HIGH_WATER_KEY = "IG_REF_MAX"
    private const val CITATION = "citation"
    private val headerNumber = Regex("""^(?:\[([0-9]+)]|([0-9]+)(?=\s|$))""")
    private val qualifierNumber = Regex("""^(?:\[([0-9]+)]|([0-9]+))$""")
    private val genBankSuffix =
        Regex("""\s*\((?:bases|residues)\s+(\d+\s+to\s+\d+(?:\s*;\s*\d+\s+to\s+\d+)*)\)\s*$""", RegexOption.IGNORE_CASE)
    private val genBankPair = Regex("""(\d+)\s+to\s+(\d+)""", RegexOption.IGNORE_CASE)
    private val emblPair = Regex("""(\d+)\s*-\s*(\d+)""")

    data class Entry(val number: Int, val reference: SequenceReference, val citationText: String, val ambiguous: Boolean)

    fun entries(seq: Seq): List<Entry> {
        val references = seq.recordMetadata.references.map { reference ->
            if (reference.citedRanges.isNotEmpty()) reference
            else reference.copy(citedRanges = parseGenBankRanges(reference.reference).filter { it.end <= seq.length })
        }
        val numbers = references.map { number(it.reference, headerNumber) }
        val duplicates = numbers.filterNotNull().groupingBy { it }.eachCount()
        var last = highestNumber(seq)
        return references.mapIndexed { index, reference ->
            val existing = numbers[index]
            Entry(existing ?: ++last, reference, citationText(reference), duplicates[existing]?.let { it > 1 } ?: false)
        } + seq.recordMetadata.freeformReferences.map {
            Entry(++last, SequenceReference(reference = it), it.trim(), false)
        }
    }

    fun materialize(seq: Seq): Seq {
        val entries = entries(seq)
        val numbered = entries.mapIndexed { index, entry ->
            val reference = entry.reference
            if (index < seq.recordMetadata.references.size && number(reference.reference, headerNumber) != null) {
                reference
            } else {
                val text = reference.reference.trim()
                reference.copy(reference = if (text.isEmpty()) "${entry.number}" else "${entry.number} $text")
            }
        }
        val highest = maxOf(highestNumber(seq), entries.maxOfOrNull(Entry::number) ?: 0)
        return seq.copy(
            metadata = if (highest == 0) seq.metadata else seq.metadata + (HIGH_WATER_KEY to highest.toString()),
            recordMetadata = seq.recordMetadata.copy(references = numbered, freeformReferences = emptyList()),
        )
    }

    fun add(seq: Seq, reference: SequenceReference, featureRows: Set<Int> = emptySet()): Seq {
        val prepared = materialize(seq)
        val next = highestNumber(prepared) + 1
        val header = listOf(next.toString(), reference.reference.trim()).filter(String::isNotEmpty).joinToString(" ")
        val added = prepared.copy(
            metadata = prepared.metadata + (HIGH_WATER_KEY to next.toString()),
            recordMetadata = prepared.recordMetadata.copy(
                references = prepared.recordMetadata.references + reference.copy(reference = header),
            ),
        )
        return if (featureRows.isEmpty()) added else updateQualifiers(added, next, featureRows)
    }

    fun citedFeatures(seq: Seq, entry: Entry): Set<Int> =
        if (entry.ambiguous) emptySet() else seq.features.indices
            .filterTo(linkedSetOf()) { entry.number in citationNumbers(seq.features[it]) }

    fun relatedFeatures(seq: Seq, entry: Entry): Set<Int> = citedFeatures(seq, entry) +
            seq.features.indices.filter { index ->
                seq.features[index].locationSegments.any { segment ->
                    entry.reference.citedRanges.any { it.start < segment.end && segment.start < it.end }
                }
            }

    fun addCitedRanges(seq: Seq, number: Int, ranges: List<CitedRange>): Seq {
        require(ranges.all { it.end <= seq.length })
        val prepared = materialize(seq)
        if (entries(prepared).singleOrNull { it.number == number && !it.ambiguous } == null) return seq
        return prepared.withRecordMetadata {
            copy(references = references.map {
                if (importedNumber(it) == number) it.copy(citedRanges = normalize(it.citedRanges + ranges)) else it
            })
        }
    }

    internal fun rangeOrNull(start: Int, end: Int): CitedRange? =
        if (start >= 0 && end > start) CitedRange(start, end) else null

    internal fun remapRanges(
        metadata: SequenceRecordMetadata,
        transform: (CitedRange) -> List<CitedRange>
    ): SequenceRecordMetadata {
        if (metadata.references.none { it.citedRanges.isNotEmpty() }) return metadata
        return metadata.copy(references = metadata.references.map {
            if (it.citedRanges.isEmpty()) it
            else it.copy(
                reference = genBankSuffix.replace(it.reference, ""),
                citedRanges = normalize(it.citedRanges.flatMap(transform))
            )
        })
    }

    internal fun parseGenBankRanges(header: String): List<CitedRange> =
        genBankSuffix.find(header)?.groupValues?.get(1)?.split(';')?.let { parsePairs(it, genBankPair) }.orEmpty()

    internal fun parseEmblRanges(text: String): List<CitedRange> = parsePairs(text.split(',', ';'), emblPair)

    private fun parsePairs(parts: List<String>, pattern: Regex): List<CitedRange> =
        normalize(parts.map { part ->
            val match = pattern.matchEntire(part.trim()) ?: return emptyList()
            val start = match.groupValues[1].toIntOrNull() ?: return emptyList()
            val end = match.groupValues[2].toIntOrNull() ?: return emptyList()
            rangeOrNull(start - 1, end) ?: return emptyList()
        })

    internal fun genBankHeader(reference: SequenceReference, kind: SeqKind): String {
        if (reference.citedRanges.isEmpty()) return reference.reference
        val existingRanges = parseGenBankRanges(reference.reference)
        if (existingRanges == normalize(reference.citedRanges)) return reference.reference
        return genBankSuffix.replace(reference.reference, "").trimEnd() +
                " (${if (kind == SeqKind.PROTEIN) "residues" else "bases"} " +
                reference.citedRanges.joinToString("; ") { "${it.start + 1} to ${it.end}" } + ")"
    }

    internal fun normalize(ranges: List<CitedRange>): List<CitedRange> {
        val merged = mutableListOf<CitedRange>()
        for (range in ranges.sortedBy { it.start }) {
            val previous = merged.lastOrNull()
            if (previous != null && range.start <= previous.end) {
                merged[merged.lastIndex] = CitedRange(previous.start, maxOf(previous.end, range.end))
            } else merged += range
        }
        return merged
    }

    fun setCitedFeatures(seq: Seq, number: Int, rows: Set<Int>): Seq {
        val entry = entries(seq).singleOrNull { it.number == number } ?: return seq
        if (entry.ambiguous) return seq
        val prepared = materialize(seq)
        return updateQualifiers(prepared, number, rows)
    }

    fun remove(seq: Seq, index: Int): Seq {
        val entry = entries(seq).getOrNull(index) ?: return seq
        if (entry.ambiguous) return seq
        val prepared = materialize(seq)
        val removed = prepared.withRecordMetadata {
            copy(references = references.filterIndexed { row, _ -> row != index })
        }
        return updateQualifiers(removed, entry.number, emptySet())
    }

    fun citationText(reference: SequenceReference): String =
        if (number(reference.reference, headerNumber) == null) reference.reference.trim()
        else headerNumber.replaceFirst(genBankSuffix.replace(reference.reference.trim(), ""), "").trim()

    fun importedNumber(reference: SequenceReference): Int? = number(reference.reference, headerNumber)

    private fun updateQualifiers(seq: Seq, number: Int, rows: Set<Int>): Seq = seq.copy(
        features = seq.features.mapIndexed { index, feature ->
            val existing = feature.qualifiers[CITATION].orEmpty()
            val cited = existing.any { number(it, qualifierNumber) == number }
            if (cited == (index in rows)) feature else {
                val values = if (index in rows) existing + "[$number]"
                else existing.filterNot { number(it, qualifierNumber) == number }
                feature.copy(qualifiers = if (values.isEmpty()) feature.qualifiers - CITATION
                else feature.qualifiers + (CITATION to values))
            }
        },
    )

    private fun highestNumber(seq: Seq): Int = maxOf(
        seq.metadata[HIGH_WATER_KEY]?.toIntOrNull() ?: 0,
        seq.recordMetadata.references.maxOfOrNull { number(it.reference, headerNumber) ?: 0 } ?: 0,
        seq.features.maxOfOrNull { citationNumbers(it).maxOrNull() ?: 0 } ?: 0,
    )

    private fun citationNumbers(feature: Feature): List<Int> =
        feature.qualifiers[CITATION].orEmpty().mapNotNull { number(it, qualifierNumber) }

    private fun number(value: String, pattern: Regex): Int? =
        pattern.find(value.trim())?.groupValues?.drop(1)?.firstOrNull(String::isNotEmpty)
            ?.toIntOrNull()?.takeIf { it > 0 }
}
