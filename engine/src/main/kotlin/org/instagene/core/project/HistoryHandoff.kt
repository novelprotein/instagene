package org.instagene.core.project

import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import org.instagene.core.integration.GenericZipElnAdapter
import org.instagene.core.sequence.Seq
import java.io.File
import java.util.zip.ZipFile

/** Chronological links between the checkpoints available for a recorded document. */
@Serializable
data class HistoryCheckpoint(val id: Int, val parentId: Int?, val entry: EditEntry)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class HistoryHandoff(
    val schemaVersion: Int = 1,
    val checkpoints: List<HistoryCheckpoint>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val currentSequence: Seq? = null,
) {
    fun encode(): String = codec.encodeToString(this)

    companion object {
        const val BUNDLE_PATH = "history/checkpoints.json"
        private val codec = Json { prettyPrint = true; encodeDefaults = true }

        fun fromEntries(entries: List<EditEntry>, currentSequence: Seq? = null): HistoryHandoff {
            val previousByDocument = mutableMapOf<String?, Int>()
            val checkpoints = entries.filter { it.snapshotSeq != null || it.snapshotText != null }
                .mapIndexed { id, entry -> HistoryCheckpoint(id, previousByDocument.put(entry.doc, id), entry) }
            return HistoryHandoff(schemaVersion = if (currentSequence == null) 1 else 2,
                checkpoints = checkpoints, currentSequence = currentSequence)
        }

        fun decode(text: String): HistoryHandoff = codec.decodeFromString<HistoryHandoff>(text).also { handoff ->
            when (handoff.schemaVersion) {
                1 -> require(handoff.currentSequence == null &&
                    handoff.checkpoints == fromEntries(handoff.checkpoints.map { it.entry }).checkpoints) {
                    "Invalid checkpoint sequence or parent links."
                }
                2 -> {
                    require(handoff.currentSequence != null) { "History handoff has no current sequence." }
                    val previous = mutableMapOf<Int, HistoryCheckpoint>()
                    handoff.checkpoints.forEach { checkpoint ->
                        val parentId = checkpoint.parentId
                        require(checkpoint.id >= 0 && checkpoint.id !in previous &&
                            (checkpoint.entry.snapshotSeq != null || checkpoint.entry.snapshotText != null) &&
                            (parentId == null || parentId in previous && previous[parentId]?.entry?.doc == checkpoint.entry.doc)) {
                            "Invalid checkpoint ID or parent link."
                        }
                        previous[checkpoint.id] = checkpoint
                    }
                }
                else -> error("Unsupported history handoff version: ${handoff.schemaVersion}")
            }
        }

        fun read(file: File): HistoryHandoff {
            if (!file.extension.equals("zip", true)) return decode(file.readText())
            val validation = GenericZipElnAdapter.verify(file)
            require(validation.valid) { validation.problems.joinToString("\n") }
            require(validation.manifest.artifacts.any { it.path == BUNDLE_PATH }) { "The bundle has no history checkpoints." }
            return ZipFile(file).use { zip ->
                val entry = requireNotNull(zip.getEntry(BUNDLE_PATH)) { "The bundle has no history checkpoints." }
                zip.getInputStream(entry).bufferedReader().use { decode(it.readText()) }
            }
        }
    }
}
