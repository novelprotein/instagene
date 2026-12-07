package org.instagene.app.gui.prefs

import kotlinx.serialization.Serializable
import org.instagene.core.enzyme.Enzyme
import org.instagene.core.sequence.SeqKind
import org.instagene.core.sequence.Strand
/** A per-user replacement for the biochemical fields of one built-in enzyme. */
@Serializable
data class EnzymeOverride(
    val name: String,
    val site: String,
    val topCut: Int,
    val bottomCut: Int,
) {
    fun toEnzyme(): Enzyme = Enzyme(name, site, topCut, bottomCut)
}

/** What kind of molecule a [SavedItem] holds. */
@Serializable
enum class SavedKind { PRIMER, FRAGMENT, FEATURE }

/** Annotation details retained when a sequence feature is saved to the library. */
@Serializable
data class SavedFeatureMetadata(
    val type: String = "misc_feature",
    val strand: Strand = Strand.FORWARD,
    val qualifiers: Map<String, List<String>> = emptyMap(),
)

/** Persisted pattern-backed annotation rule used by the feature library UI. */
@Serializable
data class SavedFeatureDefinition(
    val name: String,
    val pattern: String,
    val type: String = "misc_feature",
    val strand: Strand = Strand.FORWARD,
    val color: String? = null,
    val uppercaseOnly: Boolean = false,
    val exclude: Boolean = false,
)

/**
 * Where a saved library item came from, so it can be restored via a
 * "jump to source" action when the originating sequence is still open.
 */
@Serializable
data class SavedContext(
    val sourceName: String = "",
    val start: Int = 0,
    val end: Int = 0,
    val tm: Double? = null,
    val enzymes: List<String> = emptyList(),
)

/** A reusable primer, restriction fragment, or annotated feature kept in the library. */
@Serializable
data class SavedItem(
    val kind: SavedKind,
    val name: String,
    val bases: String,
    val context: SavedContext = SavedContext(),
    val description: String = "",
    val sequenceKind: SeqKind = SeqKind.DNA,
    val feature: SavedFeatureMetadata? = null,
    val labels: List<String> = emptyList(),
) {
    val length: Int get() = bases.length
}

/** Last-used, researcher-controlled defaults for the non-destructive analysis workspaces. */
@Serializable
data class AnalysisDefaults(
    val lastTool: String = "Search",
    val alignmentAlgorithm: String = "BUILTIN",
    val alignmentMismatchPenalty: Double = 0.1,
    val alignmentGapPenalty: Double = 1.5,
    val alignmentGapExtensionPenalty: Double = 0.5,
    val repeatWordSize: Int = 11,
    val repeatMinimumLength: Int = 12,
    val repeatMaxPoints: Int = 20_000,
    val repeatIncludeInverted: Boolean = true,
    val sangerMinimumQuality: Int = 20,
)

/**
 * Everything InstaGene remembers between launches. Field-level defaults make
 * every value optional, so an empty or partial prefs file deserializes cleanly.
 */
@Serializable
data class UserPrefs(
    val detailedSequenceGraphics: Boolean = true,
    val windowX: Int? = null,
    val windowY: Int? = null,
    val windowWidth: Int = 1400,
    val windowHeight: Int = 800,
    val windowMaximized: Boolean = false,
    val recentFiles: List<String> = emptyList(),
    val recentProjects: List<String> = emptyList(),
    val customEnzymes: List<Enzyme> = emptyList(),
    /** Built-in enzyme overrides, keyed by the original lowercase built-in name. */
    val enzymeOverrides: Map<String, EnzymeOverride> = emptyMap(),
    /** User-authored descriptions for built-in and custom enzymes, keyed by lowercase name. */
    val enzymeDescriptions: Map<String, String> = emptyMap(),
    val enabledEnzymes: List<String> = emptyList(),
    val digestFilter: String = "",
    val digestCuttersOnly: Boolean = true,
    val digestUniqueOnly: Boolean = false,
    val selectedEnzymes: List<String> = emptyList(),
    val primerDefaultTm: Double = 60.0,
    val activeTab: Int = 0,
    val library: List<SavedItem> = emptyList(),
    val featureLibrary: List<SavedFeatureDefinition> = emptyList(),
    /** Recently used host strains shown by the Info panel's local suggestion list. */
    val hostStrainSuggestions: List<String> = emptyList(),
    val theme: String = "FlatDarculaLaf",
    /** Null family and zero size follow the selected theme's interface font. */
    val interfaceFontFamily: String? = null,
    val interfaceFontSize: Int = 0,
    val fileBrowserVisible: Boolean = true,
    /** ApE-compatible display and analysis defaults. */
    val inlineFeatureMode: Boolean = true,
    val showSecondStrand: Boolean = true,
    val featureTransparency: Int = 80,
    val defaultSequenceWidth: Int = 60,
    val geneticCode: Int = 1,
    val damMethylationDefault: Boolean = false,
    /** Default controls for the Statistics / Graphs analysis workspace. */
    val graphWindowSize: Int = 100,
    val graphStepSize: Int = 50,
    val graphOrfMinAa: Int = 30,
    val graphOrfWindowSize: Int = 200,
    /** Color scheme used by the graph analysis workspaces. */
    val graphTheme: String = "STANDARD",
    /** Reopened analysis controls use the last explicitly run values. */
    val analysisDefaults: AnalysisDefaults = AnalysisDefaults(),
    /** NCBI response caching stays network-only until the researcher opts in. */
    val onlineCacheMode: String = "NETWORK_ONLY",
    val autosaveEnabled: Boolean = true,
    val autosaveFrequencyMinutes: Int = 5,
    val autosaveMaxVersions: Int = 10,
    val defaultFileExtension: String = "gb",
)
