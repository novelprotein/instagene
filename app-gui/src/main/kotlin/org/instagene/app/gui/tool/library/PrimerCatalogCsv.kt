package org.instagene.app.gui.tool.library

import kotlinx.serialization.json.Json
import org.instagene.app.gui.prefs.SavedContext
import org.instagene.app.gui.prefs.SavedItem
import org.instagene.app.gui.prefs.SavedKind
import org.instagene.core.sequence.SeqKind

internal object PrimerCatalogCsv {
    data class ImportRow(val number: Int, val item: SavedItem?, val error: String? = null)
    private val fields = listOf("name", "sequence", "description", "labels", "kind", "source", "start", "end", "tm", "enzymes")

    @JvmOverloads
    fun write(items: List<SavedItem>, delimiter: Char = ','): String = buildString {
        appendLine(fields.joinToString(delimiter.toString()))
        for (item in items.filter { it.kind == SavedKind.PRIMER }) {
            val context = item.context
            val values = listOf(
                item.name, item.bases, item.description, Json.encodeToString(item.labels), item.sequenceKind.name,
                context.sourceName, context.start.toString(), context.end.toString(), context.tm?.toString().orEmpty(),
                Json.encodeToString(context.enzymes),
            )
            appendLine(values.joinToString(delimiter.toString()) { value -> "\"${value.replace("\"", "\"\"")}\"" })
        }
    }

    fun read(text: String): List<SavedItem> = preview(text).map { requireNotNull(it.item) { it.error.orEmpty() } }

    fun preview(text: String, delimiter: Char = ','): List<ImportRow> {
        val rows = parseRows(text.removePrefix("\uFEFF"), delimiter)
        val header = rows.firstOrNull()?.map { it.trim().lowercase() }.orEmpty()
        require(header.containsAll(listOf("name", "sequence")) && header.distinct().size == header.size) {
            "Primer CSV must have distinct name and sequence columns."
        }
        return rows.drop(1).mapIndexed { index, row ->
            val number = index + 2
            runCatching { readRow(header, row, number) }.fold(
                { ImportRow(number, it) },
                { ImportRow(number, null, it.message ?: "Invalid primer row.") },
            )
        }
    }

    private fun readRow(header: List<String>, row: List<String>, number: Int): SavedItem {
        require(row.size == header.size) { "Unexpected column count on primer row $number." }
        val entries = header.zip(row).toMap()
        fun value(field: String) = entries[field].orEmpty()
        fun list(field: String) = value(field).takeIf { it.isNotBlank() }
            ?.let { Json.decodeFromString<List<String>>(it) }.orEmpty()
        val kind = value("kind").ifBlank { "DNA" }.let(SeqKind::valueOf)
        val name = value("name").trim()
        val bases = value("sequence").filterNot(Char::isWhitespace).uppercase()
        val alphabet = if (kind == SeqKind.RNA) "ACGURYSWKMBDHVN" else "ACGTRYSWKMBDHVN"
        require(kind != SeqKind.PROTEIN && name.isNotEmpty() && bases.isNotEmpty() && bases.all { it in alphabet }) {
            "Invalid name or nucleotide sequence on primer row $number."
        }
        return SavedItem(
            kind = SavedKind.PRIMER, name = name, bases = bases, sequenceKind = kind,
            description = value("description"), labels = list("labels"),
            context = SavedContext(
                sourceName = value("source"),
                start = value("start").ifBlank { "0" }.toInt(),
                end = value("end").ifBlank { "0" }.toInt(),
                tm = value("tm").takeIf { it.isNotBlank() }?.toDouble(),
                enzymes = list("enzymes"),
            ),
        )
    }

    private fun parseRows(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var closedQuote = false
        var i = 0
        fun finishField() {
            row += field.toString()
            field.clear()
            closedQuote = false
        }
        fun finishRow() {
            finishField()
            if (row.any { it.isNotEmpty() }) rows += row.toList()
            row.clear()
        }
        while (i < text.length) {
            val char = text[i++]
            when {
                inQuotes && char == '"' && text.getOrNull(i) == '"' -> { field.append('"'); i++ }
                inQuotes && char == '"' -> { inQuotes = false; closedQuote = true }
                inQuotes -> field.append(char)
                char == delimiter -> finishField()
                char == '\r' || char == '\n' -> {
                    if (char == '\r' && text.getOrNull(i) == '\n') i++
                    finishRow()
                }
                char == '"' && field.isEmpty() && !closedQuote -> inQuotes = true
                char == '"' || closedQuote -> error("Invalid quote in primer CSV.")
                else -> field.append(char)
            }
        }
        require(!inQuotes) { "Unclosed quoted field in primer CSV." }
        finishRow()
        return rows
    }
}
