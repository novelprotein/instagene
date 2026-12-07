package org.instagene.core.project

import org.instagene.core.analysis.GelLayoutFile
import org.instagene.core.io.FileSniffer
import org.instagene.core.io.FileType
import org.instagene.core.io.SeqIO
import org.instagene.core.io.SnapGeneImport
import org.instagene.core.sequence.SequenceIdentity
import org.instagene.core.sequence.Topology
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

enum class ProjectSearchField { NAME, SEQUENCE, FEATURE, PRIMER, METADATA, HISTORY, ALIGNMENT, GEL }

data class ProjectSearchHit(
    val file: File,
    val field: ProjectSearchField,
    val summary: String,
    val position: Int? = null,
    val recordIndex: Int? = null,
    val recordName: String? = null,
    val endExclusive: Int? = null,
    val recordDigest: String? = null,
    val sourceSha256: String? = null,
    val topology: Topology? = null,
)

/** Content-aware search over sequence files in a project folder. */
object ProjectSearch {
    fun search(
        root: File,
        query: String,
        fields: Set<ProjectSearchField> = ProjectSearchField.entries.toSet(),
        limit: Int = Int.MAX_VALUE,
        cancellationRequested: () -> Boolean = { false },
    ): List<ProjectSearchHit> {
        require(root.isDirectory) { "Project root is not a directory" }
        require(limit >= 0) { "Search limit must be non-negative" }
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        return matches(root, needle, fields, cancellationRequested).distinct().take(limit).toList()
    }

    fun searchGrouped(
        root: File,
        query: String,
        limitPerField: Int,
        cancellationRequested: () -> Boolean = { false },
    ): Map<ProjectSearchField, List<ProjectSearchHit>> {
        require(root.isDirectory && limitPerField > 0)
        val needle = query.trim()
        if (needle.isEmpty()) return emptyMap()
        val fields = ProjectSearchField.entries.toSet()
        val groups = fields.associateWith { linkedSetOf<ProjectSearchHit>() }
        for (hit in matches(root, needle, fields, cancellationRequested) { groups.getValue(it).size < limitPerField }) {
            val group = groups.getValue(hit.field)
            if (group.size < limitPerField) group += hit
        }
        return groups.mapValues { it.value.toList() }
    }

    private fun matches(
        root: File,
        needle: String,
        fields: Set<ProjectSearchField>,
        cancellationRequested: () -> Boolean,
        fieldAvailable: (ProjectSearchField) -> Boolean = { true },
    ): Sequence<ProjectSearchHit> = sequence {
        fun checkCancelled() {
            if (cancellationRequested()) throw CancellationException("Project search cancelled.")
        }

        val files = root.walkTopDown().onEnter { folder ->
            checkCancelled()
            folder == root || (folder.name != SeqProject.MANIFEST_DIR && !Files.isSymbolicLink(folder.toPath()))
        }
        for (file in files) {
            checkCancelled()
            fun accepts(field: ProjectSearchField) = field in fields && fieldAvailable(field)
            if (!file.isFile) continue
            if (accepts(ProjectSearchField.NAME) && file.name.contains(needle, true)) {
                yield(ProjectSearchHit(file, ProjectSearchField.NAME, file.name))
            }
            if (fields.none { it != ProjectSearchField.NAME && it != ProjectSearchField.HISTORY && fieldAvailable(it) }) continue
            if (file.name.endsWith(".instagenegel.json", true)) {
                if (accepts(ProjectSearchField.GEL)) {
                    val gel = runCatching { GelLayoutFile.decode(file.readText()) }.getOrNull() ?: continue
                    for (lane in gel.lanes) {
                        checkCancelled()
                        if (!accepts(ProjectSearchField.GEL)) break
                        val bands = lane.bands.filter { "${it.sizeBp} bp".contains(needle, true) }
                        if (lane.name.contains(needle, true) || bands.isNotEmpty()) {
                            val summary = (listOf(lane.name) + bands.map { "${it.sizeBp} bp" }).joinToString(" · ")
                            yield(ProjectSearchHit(file, ProjectSearchField.GEL, summary))
                        }
                    }
                }
                continue
            }
            if (SeqIO.formatOf(file).isAlignment) {
                if (accepts(ProjectSearchField.ALIGNMENT)) {
                    val rows = runCatching { SeqIO.readAll(file) }.getOrDefault(emptyList())
                    for (row in rows) {
                        checkCancelled()
                        if (!accepts(ProjectSearchField.ALIGNMENT)) break
                        if (row.name.contains(needle, true) || row.description.contains(
                                needle,
                                true
                            ) || row.bases.contains(needle, true)
                        ) {
                            yield(ProjectSearchHit(file, ProjectSearchField.ALIGNMENT, row.name))
                        }
                    }
                }
                continue
            }
            val records = runCatching {
                when {
                    file.extension.equals("dna", true) -> listOf(SnapGeneImport.read(file).sequence)
                    FileSniffer.typeOf(file) == FileType.SEQUENCE -> SeqIO.readAll(file)
                        .map(org.instagene.core.io.GenBank::joinParsedAnnotations)

                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
            val sourceHash by lazy { runCatching { SequenceIdentity.sourceSha256(file) }.getOrNull() }
            for ((index, seq) in records.withIndex()) {
                checkCancelled()
                val digest by lazy { SequenceIdentity.recordFingerprint(seq) }
                fun hit(field: ProjectSearchField, summary: String, start: Int? = null, end: Int? = null) =
                    ProjectSearchHit(
                        file, field, summary, start, index, seq.name, end, digest, sourceHash,
                        seq.topology.takeUnless { seq.kind == org.instagene.core.sequence.SeqKind.PROTEIN })
                if (accepts(ProjectSearchField.SEQUENCE)) {
                    var at = seq.bases.indexOf(needle, ignoreCase = true)
                    while (at >= 0 && accepts(ProjectSearchField.SEQUENCE)) {
                        checkCancelled()
                        yield(
                            hit(
                                ProjectSearchField.SEQUENCE,
                                "${at + 1}..${at + needle.length}",
                                at,
                                at + needle.length
                            )
                        )
                        at = seq.bases.indexOf(needle, startIndex = at + 1, ignoreCase = true)
                    }
                }
                if (accepts(ProjectSearchField.FEATURE)) seq.features.asSequence()
                    .takeWhile { accepts(ProjectSearchField.FEATURE) }.filter { feature ->
                    feature.name.contains(needle, true) || feature.type.contains(
                        needle,
                        true
                    ) || feature.notes.contains(needle, true) ||
                            feature.qualifiers.any { (key, values) ->
                                key.contains(
                                    needle,
                                    true
                                ) || values.any { it.contains(needle, true) }
                            }
                }
                    .forEach {
                        checkCancelled(); yield(
                        hit(
                            ProjectSearchField.FEATURE,
                            "${it.name} (${it.displayRange()})",
                            it.start,
                            it.end
                        )
                    )
                    }
                if (accepts(ProjectSearchField.PRIMER)) seq.primers.asSequence()
                    .takeWhile { accepts(ProjectSearchField.PRIMER) }
                    .filter { it.name.contains(needle, true) || it.fullSequence.contains(needle, true) }
                    .forEach {
                        checkCancelled(); yield(
                        hit(
                            ProjectSearchField.PRIMER,
                            "${it.name} (${it.bindingStart + 1}..${it.bindingEnd})",
                            it.bindingStart,
                            it.bindingEnd
                        )
                    )
                    }
                if (accepts(ProjectSearchField.METADATA) && (seq.description.contains(
                        needle,
                        true
                    ) || seq.metadata.any { it.key.contains(needle, true) || it.value.contains(needle, true) })
                ) {
                    yield(hit(ProjectSearchField.METADATA, seq.description.ifBlank { "Metadata match" }))
                }
            }
        }
        if (ProjectSearchField.HISTORY in fields && SeqProject.historyFile(root).isFile) {
            val project = SeqProject.open(root)
            for (entry in project.loadHistory().entries) {
                if (!fieldAvailable(ProjectSearchField.HISTORY)) break
                checkCancelled()
                val target = entry.doc?.let { File(root, it) } ?: continue
                if (project.relativePath(target) != null && target.isFile &&
                    listOf(entry.label, entry.detail.orEmpty()).any { it.contains(needle, true) }
                ) {
                    yield(
                        ProjectSearchHit(
                            target,
                            ProjectSearchField.HISTORY,
                            listOfNotNull(entry.label, entry.detail).joinToString(" · ")
                        )
                    )
                }
            }
        }
    }
}
