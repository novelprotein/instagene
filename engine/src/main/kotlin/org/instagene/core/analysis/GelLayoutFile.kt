package org.instagene.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class GelLayoutFile(
    val schemaVersion: Int = 1,
    val agarosePercent: Double,
    val runMinutes: Int,
    val voltage: Int,
    val buffer: GelBuffer,
    val lanes: List<Lane>,
) {
    @Serializable
    data class Lane(val name: String, val bands: List<Band>)

    @Serializable
    data class Band(val sizeBp: Int, val intensity: Double, val migration: Double)

    fun encode(): String = codec.encodeToString(this)

    companion object {
        private val codec = Json { encodeDefaults = true; prettyPrint = true }

        @JvmStatic
        fun decode(text: String): GelLayoutFile = codec.decodeFromString<GelLayoutFile>(text).also { layout ->
            require(layout.schemaVersion == 1) { "Unsupported gel layout version: ${layout.schemaVersion}" }
            GelSettings(layout.agarosePercent, layout.runMinutes, layout.voltage, layout.buffer)
            require(layout.lanes.all { lane ->
                lane.bands.all { it.sizeBp > 0 && it.intensity.isFinite() && it.intensity >= 0 && it.migration in 0.0..1.0 }
            }) { "Gel layout contains an invalid band." }
        }
    }

    constructor(result: VirtualGelResult) : this(
        agarosePercent = result.settings.agarosePercent,
        runMinutes = result.settings.runMinutes,
        voltage = result.settings.voltage,
        buffer = result.settings.buffer,
        lanes = result.lanes.map { lane ->
            Lane(lane.name, lane.bands.map { Band(it.sizeBp, it.relativeIntensity, result.migration(it.sizeBp)) })
        },
    )
}
