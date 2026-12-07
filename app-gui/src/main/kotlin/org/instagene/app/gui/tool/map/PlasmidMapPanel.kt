@file:Suppress("DuplicatedCode")

package org.instagene.app.gui.tool.map

import org.instagene.app.gui.component.ContextMenus
import org.instagene.app.gui.component.ResponsiveToolbar
import org.instagene.app.gui.document.SeqDocument
import org.instagene.app.gui.theme.Palette
import org.instagene.app.gui.theme.ThemeRefreshable
import org.instagene.app.gui.tool.feature.FeatureLabelChoice
import org.instagene.app.gui.tool.feature.FeatureLabelMode
import org.instagene.app.gui.tool.feature.FeatureLabelOptions
import org.instagene.app.gui.tool.sequence.SequenceContextAction
import org.instagene.app.gui.tool.sequence.SequenceContextTarget
import org.instagene.app.gui.tool.sequence.addSequenceContextActions
import org.instagene.app.gui.tool.sequence.packLanes
import org.instagene.core.enzyme.CutSite
import org.instagene.core.sequence.Feature
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SeqOps
import org.instagene.core.sequence.Strand
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Arc2D
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.*
import kotlin.math.*

enum class MapPreset(val width: Int, val height: Int) {
    @Suppress("unused")
    PRESENTATION(1600, 1200),
    PAPER(1200, 900),
    NOTEBOOK(900, 700),
}

data class MapExportOptions(
    val preset: MapPreset = MapPreset.PAPER,
    val title: String? = null,
    val showTitle: Boolean = true,
    val showFeatureKey: Boolean = false,
    val showMetadata: Boolean = false,
    @Deprecated("Use showFeatureKey and showMetadata separately")
    val showMapKey: Boolean? = null,
    val showFeatureLabels: Boolean = true,
    val showRestrictionSites: Boolean = true,
    val featureLabelModeId: String = "all",
    val featureType: String? = null,
    val featureLaneSpacing: Int = 12,
    val fontSize: Int = 11,
    val transparentBackground: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
)

/**
 * The plasmid map: a circular (or linear) diagram of features and restriction
 * sites. Clicking a feature selects it in the editor; dragging selects the
 * section between the press and release points. The map follows the sequence's
 * topology and does not edit it.
 */
class PlasmidMapPanel(initial: SeqDocument) : JPanel(BorderLayout(0, 4)), ThemeRefreshable {

    /** The displayed document, rebound when the active tab changes. */
    private var doc = initial
    private var docListener: SeqDocument.Listener? = null

    /** Called when the user clicks a feature or cut site, so the editor can follow. */
    var onSelect: ((Int, Int) -> Unit)? = null
    internal var onContextAction: ((SequenceContextTarget, SequenceContextAction) -> Unit)? = null

    val showFeatureLabels: JCheckBox = JCheckBox("Feature labels", true)
    val showRestrictionSites: JCheckBox = JCheckBox("Restriction sites", true)
    val showFeatureKey: JCheckBox = JCheckBox("Feature key", true)
    val showMetadata: JCheckBox = JCheckBox("Metadata", true)
    @Deprecated("Use showFeatureKey")
    val showMapKey: JCheckBox get() = showFeatureKey
    @Deprecated("Title is configured in the export dialog")
    val showTitle: JCheckBox = JCheckBox("Title", true)
    @Deprecated("Title is configured in the export dialog")
    val titleField = JTextField()
    val mapFontSize = JSpinner(javax.swing.SpinnerNumberModel(14, 9, 24, 1)).apply {
        toolTipText = "Map text font size"
    }
    private var featureChoicesSequence = initial.seq
    private var cachedFeatureChoices = FeatureLabelOptions.choices(initial.seq.features)
    val featureLabelMode = JComboBox(cachedFeatureChoices.toTypedArray()).apply {
        toolTipText = "Choose which annotations receive labels"
        renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?, value: Any?, index: Int,
                isSelected: Boolean, cellHasFocus: Boolean,
            ): Component = super.getListCellRendererComponent(
                list, (value as? FeatureLabelChoice)?.displayName ?: value, index, isSelected, cellHasFocus,
            )
        }
    }

    private data class LinearLabel(
        val text: String,
        val anchorX: Int,
        val lane: Int,
        val colorIndex: Int,
        val feature: Feature,
        val inlineX: Int? = null,
    )

    private data class PlacedLinearLabel(
        val label: LinearLabel,
        val x: Int,
        val row: Int,
        val side: LinearCalloutSide? = null,
    )

    private enum class LinearCalloutSide { LEFT, RIGHT }

    private data class LinearLabelLayout(
        val inline: List<PlacedLinearLabel>,
        val callouts: List<PlacedLinearLabel>,
        val calloutRows: Int,
    )

    private data class LabelHitRegion(
        val bounds: Rectangle,
        val start: Int,
        val end: Int,
        val feature: Feature? = null,
        val priority: Int = 0,
    )

    private data class ArcHitRegion(
        val feature: Feature,
        val ring: Int,
    )

    private data class FeatureLabelKey(
        val text: String,
        val type: String,
        val start: Int,
        val end: Int,
        val strand: Strand,
    )

    private data class LabelVisualState(
        var x: Double,
        var baseline: Double,
        var alpha: Float,
        var targetX: Int,
        var targetBaseline: Int,
        var targetAlpha: Float,
        var lastSeen: Int,
    )

    private data class StaticMapCacheKey(
        val logicalWidth: Int,
        val logicalHeight: Int,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val deviceScaleX: Double,
        val deviceScaleY: Double,
        val zoomPercent: Int,
        val renderScale: Double,
        val featureLabelMode: String,
        val showRestrictionSites: Boolean,
        val showFeatureKey: Boolean,
        val showMetadata: Boolean,
        val fontSize: Int,
        val title: String,
        val cutSiteIdentity: Int,
        val cutSiteCount: Int,
    )

    private data class CircularLayoutSettings(
        val frameWidth: Int,
        val frameHeight: Int,
        val zoomPercent: Int,
        val choice: FeatureLabelChoice,
        val labels: Boolean,
        val sites: Boolean,
        val key: Boolean,
        val metadata: Boolean,
        val fontSize: Int,
        val title: String,
        val laneSpacing: Int,
    )

    private data class CircularTextCacheKey(val height: Int, val viewport: Rectangle)

    private var baseCanvasWidth = 380
    private var baseCanvasHeight = 380
    /** Circular-map frame height before extra space is added for label callouts. */
    private var baseCircularCanvasHeight = 380
    private val mapCanvas = MapCanvas()
    private var renderingExport = false
    private val rotations = java.util.WeakHashMap<SeqDocument, Int>()
    private val rotationControl = JSpinner(SpinnerNumberModel(0, 0, 359, 15)).apply {
        toolTipText = "Rotate the circular map without moving its sequence origin"
    }
    private val rotationRadians: Double
        get() = if (renderingExport) 0.0 else Math.toRadians((rotations[doc] ?: 0).toDouble())
    private val mapScrollPane = JScrollPane(mapCanvas).apply {
        border = BorderFactory.createEmptyBorder()
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
        verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        viewport.scrollMode = JViewport.BLIT_SCROLL_MODE
    }
    private val animationTimer = Timer(16) { mapCanvas.advanceAnimationFrame() }.apply {
        isRepeats = true
    }
    private var viewportAnimationTarget: Point? = null
    private var exportFeatureLaneSpacing: Int? = null
    private var exportTitle: String? = null
    private var exportShowTitle: Boolean? = null
    private var exportShowFeatureKey: Boolean? = null
    private var exportShowMetadata: Boolean? = null
    private var exportFeatureChoiceId: String? = null
    private var exportFontSize: Int? = null
    private var exportTransparentCanvas = false
    private var zoomFactor = 1.0
    private var fitVerticalScrollEnabled = false
    // Retain room for readable label layout, but fit that logical canvas at 100%.
    private var fitScale = 1.0
    private val useScrollableCircularFit: Boolean
        get() = doc.seq.isCircular && doc.seq.length >= 2_000
    private val renderScale: Double
        get() = if (renderingExport) 1.0 else if (zoomFactor > 1.0) {
            // Never let a crowded, vertically scrollable fit shrink a zoomed
            // map below its logical 100% size.
            (zoomFactor * fitScale).coerceAtLeast(1.0)
        } else {
            zoomFactor * fitScale
        }
    private val zoomValues = intArrayOf(50, 75, 100, 125, 150, 200, 300, 400, 600)
    private val zoomLabel = JLabel("100%").apply {
        horizontalAlignment = SwingConstants.CENTER
        preferredSize = Dimension(48, preferredSize.height)
        toolTipText = "Map zoom relative to the fitted view (100% fits the full map)"
    }
    private val zoomControlsPanel = ResponsiveToolbar(FlowLayout.LEFT, 4, 0).apply {
        isOpaque = false
    }

    /** Interactive map zoom preset in percent, constrained to 50%..600%. */
    val zoomPercent: Int get() = (zoomFactor * 100.0).roundToInt()

    init {
        background = Palette.BACKGROUND
        isOpaque = true
        border = BorderFactory.createEmptyBorder(6, 8, 8, 8)

        mapCanvas.onSelect = { start, end -> onSelect?.invoke(start, end) }
        mapScrollPane.viewport.addChangeListener { mapCanvas.viewportChanged() }

        val initialListener = SeqDocument.Listener { _, reason ->
            if (reason == SeqDocument.Reason.SEQUENCE) mapCanvas.clearLabelVisuals()
            if (reason == SeqDocument.Reason.SEQUENCE || reason == SeqDocument.Reason.ENZYMES) mapCanvas.invalidateStaticMapCache()
            mapCanvas.repaint()
            if (reason == SeqDocument.Reason.SEQUENCE) {
                refreshFeatureLabelChoices()
            }
        }
        docListener = initialListener
        doc.addListener(initialListener)
        syncMapControls()

        zoomControlsPanel.add(JLabel("Rotation °").apply { labelFor = rotationControl })
        zoomControlsPanel.add(rotationControl)
        rotationControl.addChangeListener {
            rotations[doc] = (rotationControl.value as Number).toInt()
            mapCanvas.clearLabelVisuals()
            mapCanvas.invalidateStaticMapCache()
            layoutMapViewport()
            mapCanvas.repaint()
        }
        zoomControlsPanel.add(JLabel("Zoom"))
        zoomControlsPanel.add(JButton("−").apply {
            toolTipText = "Zoom out"
            addActionListener { setZoomPercent(neighborZoom(-1)) }
        })
        zoomControlsPanel.add(zoomLabel)
        zoomControlsPanel.add(JButton("+").apply {
            toolTipText = "Zoom in"
            addActionListener { setZoomPercent(neighborZoom(1)) }
        })
        zoomControlsPanel.add(JButton("Reset").apply {
            toolTipText = "Fit the full map in the viewport (100%)"
            addActionListener { setZoomPercent(100) }
        })
        val displaySettings = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
            isOpaque = false
            add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                isOpaque = false
                add(showFeatureLabels)
                add(featureLabelMode)
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                isOpaque = false
                add(showRestrictionSites)
                add(showFeatureKey)
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                isOpaque = false
                add(showMetadata)
                add(JLabel("Font"))
                add(mapFontSize)
            })
        }
        val displayPopup = JPopupMenu().apply {
            border = BorderFactory.createLineBorder(Palette.MAP_LABEL_BORDER)
            add(displaySettings)
        }
        val displayButton = JButton("Display...").apply {
            toolTipText = "Choose labels, restriction sites, metadata, and map font size"
            addActionListener { displayPopup.show(this, 0, height) }
        }
        val controls = ResponsiveToolbar().apply {
            border = BorderFactory.createEmptyBorder(0, 0, 4, 0)
            add(displayButton)
            add(groupSeparator())
            add(controlLabel("Navigation"))
            add(zoomControlsPanel)
            add(JButton("Export...").apply { addActionListener { showExportDialog() } })
        }
        add(controls, BorderLayout.NORTH)
        showFeatureLabels.addActionListener {
            mapCanvas.clearLabelVisuals()
            if (doc.seq.isCircular) mapCanvas.invalidateStaticMapCache()
            layoutMapViewport()
            mapCanvas.repaint()
        }
        featureLabelMode.addActionListener { mapCanvas.clearLabelVisuals(); mapCanvas.invalidateStaticMapCache(); layoutMapViewport(); mapCanvas.repaint() }
        showRestrictionSites.addActionListener { mapCanvas.invalidateStaticMapCache(); layoutMapViewport(); mapCanvas.repaint() }
        showFeatureKey.addActionListener { mapCanvas.invalidateStaticMapCache(); layoutMapViewport(); mapCanvas.repaint() }
        showMetadata.addActionListener { mapCanvas.invalidateStaticMapCache(); layoutMapViewport(); mapCanvas.repaint() }
        mapFontSize.addChangeListener {
            applyMapFontSize()
        }
        applyMapFontSize()
        add(mapScrollPane, BorderLayout.CENTER)
    }

    override fun doLayout() {
        super.doLayout()
        layoutMapViewport()
    }

    /** Sets interactive map zoom and preserves the same logical map center. */
    fun setZoomPercent(value: Int) {
        viewportAnimationTarget = null
        animationTimer.stop()
        val old = renderScale
        val targetPercent = zoomValues.minWithOrNull(
            compareBy<Int> { abs(it - value.coerceIn(zoomValues.first(), zoomValues.last())) }
                .thenByDescending { it },
        ) ?: 100
        val target = targetPercent / 100.0
        val viewport = mapScrollPane.viewport
        val oldExtent = viewport.extentSize
        val oldPosition = viewport.viewPosition
        val oldOffsetX = canvasOffsetX(mapCanvas.width, old)
        val oldOffsetY = canvasOffsetY(mapCanvas.height, old)
        val logicalCenterX = (oldPosition.x + oldExtent.width / 2.0 - oldOffsetX) / old
        val logicalCenterY = (oldPosition.y + oldExtent.height / 2.0 - oldOffsetY) / old
        zoomFactor = target
        if (zoomFactor <= 1.0) fitVerticalScrollEnabled = false
        zoomLabel.text = "$targetPercent%"
        layoutMapViewport()
        mapCanvas.invalidateStaticMapCache()
        val newExtent = viewport.extentSize
        val newScale = renderScale
        val newOffsetX = canvasOffsetX(mapCanvas.width, newScale)
        val newOffsetY = canvasOffsetY(mapCanvas.height, newScale)
        val point = Point(
            (logicalCenterX * newScale + newOffsetX - newExtent.width / 2.0).roundToInt(),
            (logicalCenterY * newScale + newOffsetY - newExtent.height / 2.0).roundToInt(),
        )
        val maxX = (mapCanvas.width - newExtent.width).coerceAtLeast(0)
        val maxY = (mapCanvas.height - newExtent.height).coerceAtLeast(0)
        viewport.viewPosition = Point(point.x.coerceIn(0, maxX), point.y.coerceIn(0, maxY))
        mapCanvas.repaint()
    }

    private fun layoutMapViewport() {
        // At 100%, fit the map width and scroll crowded label columns vertically
        // instead of shrinking the map and its text to fit their full height.
        mapScrollPane.horizontalScrollBarPolicy = if (zoomFactor <= 1.0) JScrollPane.HORIZONTAL_SCROLLBAR_NEVER else JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
        if (!doc.seq.isCircular || zoomFactor > 1.0) fitVerticalScrollEnabled = false
        mapScrollPane.verticalScrollBarPolicy = if (zoomFactor > 1.0 || fitVerticalScrollEnabled) JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED else JScrollPane.VERTICAL_SCROLLBAR_NEVER
        mapScrollPane.revalidate()
        mapScrollPane.doLayout()
        mapScrollPane.viewport.doLayout()
        updateCanvasBounds()
        if (zoomFactor <= 1.0 && doc.seq.isCircular && !fitVerticalScrollEnabled && mapCanvas.preferredSize.height > mapScrollPane.viewport.extentSize.height) {
            fitVerticalScrollEnabled = true
            mapScrollPane.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            mapScrollPane.revalidate()
            mapScrollPane.doLayout()
            mapScrollPane.viewport.doLayout()
            updateCanvasBounds()
            val extent = mapScrollPane.viewport.extentSize
            val centerY = (mapCanvas.circularContentHeight() * fitScale).roundToInt() / 2
            mapScrollPane.viewport.viewPosition = Point(
                mapScrollPane.viewport.viewPosition.x,
                (centerY - extent.height / 2).coerceIn(0, (mapCanvas.height - extent.height).coerceAtLeast(0)),
            )
        }
        if (zoomFactor <= 1.0) {
            // The optional vertical bar changes the width available for fitting.
            mapScrollPane.doLayout()
            mapScrollPane.viewport.doLayout()
            updateCanvasBounds()
        }
    }

    private fun updateCanvasBounds() {
        val extent = mapScrollPane.viewport.extentSize
        if (zoomFactor <= 1.0) {
            if (doc.seq.isCircular) {
                // Keep the map frame stable when crowded labels enlarge the
                // scrollable canvas or cause its vertical scrollbar to appear.
                val frameViewport = circularFrameViewportSize()
                baseCanvasWidth = maxOf(380, frameViewport.width)
                // This is only the readable ring frame. The actual interactive
                // canvas is measured around the ring and its rendered labels.
                // A panel can receive its first layout pass before the scroll
                // pane has a real extent; use a bootstrap frame only for that
                // pass, then replace it with the measured viewport height.
                baseCircularCanvasHeight = frameViewport.height.takeIf { it > 1 } ?: 380
                baseCanvasHeight = mapCanvas.requiredCircularCanvasHeight()
            } else {
                baseCanvasWidth = maxOf(380, extent.width)
                baseCanvasHeight = maxOf(380, extent.height)
                baseCanvasHeight = maxOf(baseCanvasHeight, mapCanvas.requiredLinearCanvasHeight())
            }
            fitScale = if (extent.width > 0 && extent.height > 0) {
                if (useScrollableCircularFit) {
                    minOf(1.0, circularFrameViewportSize().width.toDouble() / baseCanvasWidth)
                } else if (doc.seq.isCircular) {
                    val frameViewport = circularFrameViewportSize()
                    minOf(
                        1.0,
                        frameViewport.width.toDouble() / baseCanvasWidth,
                        frameViewport.height.toDouble() / baseCircularCanvasHeight,
                    )
                } else {
                    minOf(1.0, extent.width.toDouble() / baseCanvasWidth, extent.height.toDouble() / baseCanvasHeight)
                }
            } else 1.0
        } else if (doc.seq.isCircular) {
            // Zoomed labels are laid out in logical coordinates, so keep enough
            // logical canvas height for the callout rows before scaling them.
            baseCanvasHeight = maxOf(baseCanvasHeight, mapCanvas.requiredCircularCanvasHeight())
        }
        val preferred = mapCanvas.preferredSize
        mapCanvas.setSize(maxOf(extent.width, preferred.width), maxOf(extent.height, preferred.height))
        mapScrollPane.viewport.revalidate()
    }

    /**
     * A circular map keeps a scrollbar-width gutter in its fit calculation at
     * all feature counts, so showing the vertical bar cannot resize the map.
     */
    private fun circularFrameViewportSize(): Dimension {
        val insets = mapScrollPane.insets
        val width = mapScrollPane.width - insets.left - insets.right - mapScrollPane.verticalScrollBar.preferredSize.width
        val height = mapScrollPane.height - insets.top - insets.bottom
        return Dimension(width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    private fun canvasOffsetX(physicalWidth: Int, scale: Double): Int =
        ((physicalWidth - (baseCanvasWidth * scale).roundToInt()).coerceAtLeast(0) / 2.0).roundToInt()

    private fun canvasOffsetY(physicalHeight: Int, scale: Double): Int =
        ((physicalHeight - (baseCanvasHeight * scale).roundToInt()).coerceAtLeast(0) / 2.0).roundToInt()

    private fun neighborZoom(direction: Int): Int {
        val current = zoomPercent
        return if (direction > 0) {
            zoomValues.firstOrNull { it > current } ?: zoomValues.last()
        } else {
            zoomValues.lastOrNull { it < current } ?: zoomValues.first()
        }
    }

    /** Exposed for headless GUI tests and callers that need the painted canvas. */
    fun canvasForTest(): JPanel = mapCanvas

    /** Screen point on the painted circular backbone for synthetic mouse input. */
    fun backbonePointForTest(position: Int): Pair<Int, Int> = mapCanvas.backbonePointForTest(position)

    /** Exposed for GUI regression tests: circular backbone diameter after fit and zoom scaling. */
    fun backboneDisplayDiameterForTest(): Double = mapCanvas.backboneDisplayDiameterForTest()

    /** Current viewport position in zoomed canvas pixels. */
    fun viewportPositionForTest(): Point = Point(mapScrollPane.viewport.viewPosition)

    /** Current viewport extent in pixels. */
    fun viewportExtentForTest(): Dimension = Dimension(mapScrollPane.viewport.extentSize)

    /** Logical map coordinates at the current viewport center. */
    fun logicalViewportCenterForTest(): java.awt.geom.Point2D.Double {
        val viewport = mapScrollPane.viewport
        return java.awt.geom.Point2D.Double(
            (viewport.viewPosition.x + viewport.extentSize.width / 2.0 - canvasOffsetX(mapCanvas.width, renderScale)) / renderScale,
            (viewport.viewPosition.y + viewport.extentSize.height / 2.0 - canvasOffsetY(mapCanvas.height, renderScale)) / renderScale,
        )
    }

    /** Current user-facing zoom text. */
    fun zoomLabelTextForTest(): String = zoomLabel.text

    /** Advances viewport motion once for deterministic GUI regression tests. */
    fun advanceViewportAnimationForTest() = mapCanvas.advanceViewportAnimation()

    /** Exposed for GUI regression tests: the zoom controls contain buttons and a read-only indicator. */
    fun zoomControlsForTest(): JPanel = zoomControlsPanel

    /** Exposed for GUI regression tests: static map cache rebuild count. */
    fun staticMapRenderCountForTest(): Int = mapCanvas.staticMapRenderCountForTest()

    /** Exposed for GUI regression tests: warms and returns the static map cache size in screen pixels. */
    fun ensureStaticMapImageSizeForTest(deviceScaleX: Double = 1.0, deviceScaleY: Double = 1.0): Dimension =
        mapCanvas.ensureStaticMapImageSizeForTest(deviceScaleX, deviceScaleY)

    private fun featureColor(feature: Feature, index: Int): Color = feature.color?.let {
        runCatching { Color.decode(it) }.getOrNull()
    } ?: Palette.featureColor(index)

    /** Binds this panel to another document while keeping map-only controls in sync. */
    fun bindDocument(newDoc: SeqDocument) {
        if (newDoc !== doc) {
            docListener?.let { doc.removeListener(it) }
            doc = newDoc
            docListener?.let { doc.addListener(it) }
        }
        if (docListener == null) {
            val listener = SeqDocument.Listener { _, reason ->
                if (reason == SeqDocument.Reason.SEQUENCE || reason == SeqDocument.Reason.ENZYMES) {
                    mapCanvas.clearLabelVisuals()
                    mapCanvas.invalidateStaticMapCache()
                }
                mapCanvas.repaint()
                if (reason == SeqDocument.Reason.SEQUENCE) {
                    refreshFeatureLabelChoices()
                }
            }
            docListener = listener
            doc.addListener(listener)
        }
        syncMapControls()
        refreshFeatureLabelChoices()
        mapCanvas.clearLabelVisuals()
        mapCanvas.invalidateStaticMapCache()
        mapCanvas.repaint()
    }

    /** Renders the current map to a PNG without requiring a visible window. */
    fun exportPng(file: File, width: Int = 1200, height: Int = 900) {
        require(width > 0 && height > 0) { "Map dimensions must be positive" }
        val previousZoom = zoomFactor
        val previousSize = Dimension(mapCanvas.size)
        val previousBaseWidth = baseCanvasWidth
        val previousBaseHeight = baseCanvasHeight
        val previousCircularLayout = mapCanvas.circularLayoutForTest()
        val previousViewportPosition = Point(mapScrollPane.viewport.viewPosition)
        try {
            // Export coordinates are independent from the interactive viewport.
            zoomFactor = 1.0
            baseCanvasWidth = width
            baseCanvasHeight = height
            mapCanvas.setSize(width, height)
            mapCanvas.doLayout()
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                renderingExport = true
                mapCanvas.paint(graphics)
            } finally {
                renderingExport = false
                graphics.dispose()
            }
            ImageIO.write(image, "png", file)
        } finally {
            zoomFactor = previousZoom
            baseCanvasWidth = previousBaseWidth
            baseCanvasHeight = previousBaseHeight
            mapCanvas.restoreCircularLayout(previousCircularLayout)
            mapCanvas.size = previousSize
            mapCanvas.revalidate()
            mapScrollPane.viewport.viewPosition = previousViewportPosition
            mapCanvas.repaint()
        }
    }

    /** Renders a PNG using a named researcher-facing preset. */
    @Suppress("unused")
    fun exportPng(file: File, options: MapExportOptions) {
        require(options.featureLaneSpacing > 0) { "Feature lane spacing must be positive" }
        val width = options.width ?: options.preset.width
        val height = options.height ?: options.preset.height
        require(width > 0 && height > 0) { "Map dimensions must be positive" }
        val previousLabels = showFeatureLabels.isSelected
        val previousSites = showRestrictionSites.isSelected
        val previousLaneSpacing = exportFeatureLaneSpacing
        val previousTitle = exportTitle
        val previousShowTitle = exportShowTitle
        val previousShowFeatureKey = exportShowFeatureKey
        val previousShowMetadata = exportShowMetadata
        val previousFeatureChoiceId = exportFeatureChoiceId
        val previousFontSize = exportFontSize
        val previousTransparent = exportTransparentCanvas
        try {
            showFeatureLabels.isSelected = options.showFeatureLabels
            showRestrictionSites.isSelected = options.showRestrictionSites
            exportFeatureLaneSpacing = options.featureLaneSpacing
            exportTitle = options.title
            exportShowTitle = options.showTitle
            exportShowFeatureKey = options.showFeatureKey
            exportShowMetadata = options.showMetadata
            exportFeatureChoiceId = options.featureLabelModeId
            exportFontSize = options.fontSize.coerceIn(9, 24)
            exportTransparentCanvas = options.transparentBackground
            exportPng(file, width, height)
        } finally {
            showFeatureLabels.isSelected = previousLabels
            showRestrictionSites.isSelected = previousSites
            exportFeatureLaneSpacing = previousLaneSpacing
            exportTitle = previousTitle
            exportShowTitle = previousShowTitle
            exportShowFeatureKey = previousShowFeatureKey
            exportShowMetadata = previousShowMetadata
            exportFeatureChoiceId = previousFeatureChoiceId
            exportFontSize = previousFontSize
            exportTransparentCanvas = previousTransparent
            layoutMapViewport()
        }
    }

    /** Exports a lightweight, editable SVG representation of the current map. */
    fun exportSvg(file: File, width: Int = 1200, height: Int = 900) {
        exportSvg(file, MapExportOptions(), width, height)
    }

    /** Exports an SVG with reproducible title and visibility settings. */
    fun exportSvg(file: File, options: MapExportOptions) {
        exportSvg(file, options, options.width ?: options.preset.width, options.height ?: options.preset.height)
    }

    private fun exportSvg(file: File, options: MapExportOptions, width: Int, height: Int) {
        require(options.featureLaneSpacing > 0) { "Feature lane spacing must be positive" }
        require(width > 0 && height > 0) { "Map dimensions must be positive" }
        if (doc.seq.isCircular) {
            exportCircularSvg(file, options, width, height)
            return
        }
        val seq = doc.seq
        val cx = width / 2
        val cy = height / 2
        val radius = min(width, height) / 3
        val availableChoices = featureLabelChoices()
        val choice = options.featureType?.let { FeatureLabelChoice("type:$it", it, FeatureLabelMode.ALL, it) }
            ?: availableChoices.firstOrNull { it.id == options.featureLabelModeId }
            ?: selectedFeatureLabelChoice()
        val features = seq.features.filter { FeatureLabelOptions.include(it, choice) }
        val laneOf = HashMap<Feature, Int>()
        packLanes(features, laneOf)
        val featureSvg = features.mapIndexed { index, feature ->
            val start = feature.start.toDouble() / seq.length * 360.0 - 90.0
            val end = feature.end.toDouble() / seq.length * 360.0 - 90.0
            val color = svgColor(feature, index)
            val lane = laneOf[feature] ?: 0
            val path = svgArc(cx, cy, radius + lane * options.featureLaneSpacing, start, end)
            """
              <path d="$path" fill="none" stroke="#ffffff" stroke-width="14" stroke-linecap="round"/>
              <path d="$path" fill="none" stroke="$color" stroke-width="10" stroke-linecap="round"/>
            """.trimIndent()
        }.joinToString("\n")
        val labelSvg = if (options.showFeatureLabels) svgFeatureLabels(features, laneOf, cx, cy, radius, width, height, options.featureLaneSpacing, options.fontSize) else ""
        val siteSvg = if (options.showRestrictionSites) doc.cutSites.joinToString("\n") { (enzyme, recognitionStart) ->
            val angle = Math.toRadians(recognitionStart.toDouble() / seq.length * 360.0 - 90.0)
            val x = cx + cos(angle) * (radius + 22)
            val y = cy + sin(angle) * (radius + 22)
            val label = escapeSvg(enzyme.name)
            val labelWidth = label.length * 6 + 8
            "<circle cx=\"$x\" cy=\"$y\" r=\"3\" fill=\"#8a4baf\"/><rect x=\"${x + 5}\" y=\"${y - options.fontSize}\" width=\"$labelWidth\" height=\"${options.fontSize + 4}\" rx=\"4\" fill=\"#ffffff\" stroke=\"#c6cfd9\"/><text x=\"${x + 9}\" y=\"$y\" font-size=\"${options.fontSize}\">$label</text>"
        } else ""
        val title = options.title?.takeIf { it.isNotBlank() } ?: seq.name
        val metadata = if (options.showMetadata) "<text x=\"$cx\" y=\"${cy + options.fontSize * 3}\" text-anchor=\"middle\" font-size=\"${options.fontSize}\" fill=\"#69727d\">${seq.length} bp ${seq.kind.name.lowercase()} · GC ${"%.1f".format(SeqOps.gcContent(seq))}% · ${seq.features.size} features · ${doc.cutSites.size} sites</text>" else ""
        val svgLegend = if (options.showFeatureKey) svgFeatureLegend(features, seq, width, height, options.fontSize) else ""
        val background = if (options.transparentBackground) "" else "<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>"
        val titleSvg = if (options.showTitle) "<text x=\"$cx\" y=\"${cy + 5}\" text-anchor=\"middle\" font-size=\"${options.fontSize * 15 / 11}\">${escapeSvg(title)}</text>" else ""
        file.writeText("""
            <svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height" viewBox="0 0 $width $height">
              $background
              <circle cx="$cx" cy="$cy" r="$radius" fill="none" stroke="#d8dee6" stroke-width="10"/>
              <circle cx="$cx" cy="$cy" r="$radius" fill="none" stroke="#f7f9fb" stroke-width="2"/>
              $titleSvg
              $metadata
              $featureSvg
              $labelSvg
              $siteSvg
              $svgLegend
            </svg>
        """.trimIndent())
    }

    private fun exportCircularSvg(file: File, options: MapExportOptions, width: Int, height: Int) {
        val size = options.fontSize.coerceIn(9, 24)
        val font = Font(Font.SANS_SERIF, Font.PLAIN, size)
        val titleFont = Font(Font.SANS_SERIF, Font.BOLD, (size * 15.0 / 11).roundToInt().coerceAtLeast(8))
        val plan = circularTextLayout(width, height, height, font, titleFont, font, options = options)
        val seq = doc.seq
        val choice = options.featureType?.let { FeatureLabelChoice("type:$it", it, FeatureLabelMode.ALL, it) }
            ?: featureLabelChoices().firstOrNull { it.id == options.featureLabelModeId }
            ?: selectedFeatureLabelChoice()
        val lanes = mapCanvas.featureLanes()
        val features = seq.features.filter { FeatureLabelOptions.include(it, choice) }
        val arcs = features.joinToString("\n") { feature ->
            val ring = plan.radius - 24 - (lanes[feature] ?: 0) * options.featureLaneSpacing
            val start = feature.start.toDouble() / seq.length.coerceAtLeast(1) * 360 - 90
            val end = feature.end.toDouble() / seq.length.coerceAtLeast(1) * 360 - 90
            val path = svgArc(plan.center.x, plan.center.y, ring, start, end)
            "<path d=\"$path\" fill=\"none\" stroke=\"#ffffff\" stroke-width=\"14\" stroke-linecap=\"round\"/><path d=\"$path\" fill=\"none\" stroke=\"${svgColor(feature, mapCanvas.featureIndex(feature))}\" stroke-width=\"11\" stroke-linecap=\"round\"/>"
        }
        val lines = plan.texts.mapNotNull { item ->
            item.anchor?.let { anchor ->
                val x = if (anchor.x > item.bounds.centerX) item.bounds.x + item.bounds.width else item.bounds.x
                "<path d=\"M ${anchor.x} ${anchor.y} L $x ${item.bounds.y + item.bounds.height / 2}\" fill=\"none\" stroke=\"#69727d\" stroke-width=\"1\"/>"
            }
        }.joinToString("\n")
        val siteMarks = plan.texts.filter { it.kind == CircularMapLayout.Kind.SITE }.joinToString("\n") { item ->
            "<circle cx=\"${item.anchor!!.x}\" cy=\"${item.anchor.y}\" r=\"3\" fill=\"#c0392b\"/>"
        }
        val masks = plan.texts.joinToString("\n") { item ->
            "<rect x=\"${item.bounds.x - 2}\" y=\"${item.bounds.y - 2}\" width=\"${item.bounds.width + 4}\" height=\"${item.bounds.height + 4}\" fill=\"black\"/>"
        }
        val labels = plan.texts.joinToString("\n") { item ->
            val box = if (item.kind == CircularMapLayout.Kind.FEATURE || item.kind == CircularMapLayout.Kind.SITE)
                "<rect x=\"${item.bounds.x}\" y=\"${item.bounds.y}\" width=\"${item.bounds.width}\" height=\"${item.bounds.height}\" rx=\"5\" fill=\"#ffffff\" stroke=\"#c6cfd9\"/>" else ""
            val swatch = if (item.kind == CircularMapLayout.Kind.KEY)
                "<rect x=\"${item.x - 14}\" y=\"${item.baseline - item.metrics.ascent + 3}\" width=\"8\" height=\"8\" fill=\"${svgColor(item.feature!!, mapCanvas.featureIndex(item.feature))}\"/>" else ""
            val color = when (item.kind) {
                CircularMapLayout.Kind.ORIGIN, CircularMapLayout.Kind.SITE -> "#c0392b"
                CircularMapLayout.Kind.METADATA, CircularMapLayout.Kind.COORDINATE -> "#69727d"
                else -> "#242628"
            }
            "<g><title>${escapeSvg(item.fullText)}</title>$box$swatch<text x=\"${item.x}\" y=\"${item.baseline}\" font-family=\"sans-serif\" font-size=\"${item.metrics.font.size}\" font-weight=\"${if (item.metrics.font.isBold) "bold" else "normal"}\" fill=\"$color\">${escapeSvg(item.text)}</text></g>"
        }
        val ticks = buildString {
            var tick = 0
            val step = CircularMapLayout.tickStep(seq.length)
            while (tick < seq.length) {
                val a = PI / 2 - tick.toDouble() / seq.length * PI * 2
                val x1 = plan.center.x + cos(a) * (plan.radius - 8)
                val y1 = plan.center.y - sin(a) * (plan.radius - 8)
                val x2 = plan.center.x + cos(a) * (plan.radius + 8)
                val y2 = plan.center.y - sin(a) * (plan.radius + 8)
                append("<path d=\"M $x1 $y1 L $x2 $y2\" stroke=\"#9a9aa0\" stroke-width=\"1\"/>")
                tick += step
            }
        }
        val background = if (options.transparentBackground) "" else "<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>"
        file.writeText("""
            <svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height" viewBox="0 0 $width $height">
              <defs><mask id="leaders" maskUnits="userSpaceOnUse" x="0" y="0" width="$width" height="$height"><rect width="$width" height="$height" fill="white"/>$masks</mask></defs>
              $background
              <circle cx="${plan.center.x}" cy="${plan.center.y}" r="${plan.radius}" fill="none" stroke="#d8dee6" stroke-width="10"/>
              $ticks
              $arcs
              $siteMarks
              <g mask="url(#leaders)">$lines</g>
              $labels
            </svg>
        """.trimIndent())
    }

    private fun svgArc(cx: Int, cy: Int, radius: Int, start: Double, end: Double): String {
        val s = Math.toRadians(start)
        val e = Math.toRadians(end)
        val x1 = cx + cos(s) * radius
        val y1 = cy + sin(s) * radius
        val x2 = cx + cos(e) * radius
        val y2 = cy + sin(e) * radius
        val large = if (abs(end - start) > 180) 1 else 0
        return "M $x1 $y1 A $radius $radius 0 $large 1 $x2 $y2"
    }

    /**
     * Places exported feature callouts in independent left/right columns. This
     * mirrors the map canvas's callout behavior while keeping SVG text editable
     * and prevents crowded constructs from producing overlapping labels.
     */
    private fun svgFeatureLabels(
        features: List<Feature>,
        laneOf: Map<Feature, Int>,
        cx: Int,
        cy: Int,
        radius: Int,
        width: Int,
        height: Int,
        laneSpacing: Int,
        fontSize: Int,
    ): String {
        data class Callout(val feature: Feature, val lane: Int, val angle: Double, val anchorX: Double, val anchorY: Double)
        val callouts = features.map { feature ->
            val lane = laneOf[feature] ?: 0
            val angle = Math.toRadians((feature.start + feature.end) / 2.0 / doc.seq.length * 360.0 - 90.0)
            val ring = radius + lane * laneSpacing
            Callout(feature, lane, angle, cx + cos(angle) * ring, cy + sin(angle) * ring)
        }
        return callouts.groupBy { cos(it.angle) < 0 }.flatMap { (left, side) ->
            val sorted = side.sortedBy { it.anchorY }
            val minY = 20.0
            val maxY = (height - 14).toDouble()
            val spacing = 15.0
            val requested = sorted.map { it.anchorY.coerceIn(minY, maxY) }.toMutableList()
            for (index in 1 until requested.size) requested[index] = maxOf(requested[index], requested[index - 1] + spacing)
            if ((requested.lastOrNull() ?: minY) > maxY) {
                sorted.indices.forEach { index -> requested[index] = minY + (maxY - minY) * (index + 1) / (sorted.size + 1) }
            }
            sorted.indices.map { index ->
                val callout = sorted[index]
                val text = escapeSvg(callout.feature.name)
                val x = if (left) 12 else width - 12
                val anchor = if (left) "end" else "start"
                "<path d=\"M ${callout.anchorX} ${callout.anchorY} L $x ${requested[index] - 4}\" fill=\"none\" stroke=\"#69727d\" stroke-width=\"1\"/><text x=\"$x\" y=\"${requested[index]}\" text-anchor=\"$anchor\" font-size=\"$fontSize\">$text</text>"
            }
        }.joinToString("\n")
    }

    private fun svgColor(feature: Feature, index: Int): String = feature.color ?: "#%06x".format(featureColor(feature, index).rgb and 0xffffff)

    private fun svgFeatureLegend(features: List<Feature>, seq: Seq, width: Int, height: Int, fontSize: Int): String {
        val x = 12
        val startY = height - 12 - features.size * (fontSize + 4)
        return features.mapIndexed { index, feature ->
            val y = startY + index * (fontSize + 4)
            "<rect x=\"$x\" y=\"${y - fontSize + 2}\" width=\"$fontSize\" height=\"$fontSize\" fill=\"${svgColor(feature, seq.features.indexOf(feature))}\"/><text x=\"${x + fontSize + 4}\" y=\"$y\" font-size=\"$fontSize\">${escapeSvg(FeatureLabelOptions.text(feature))}</text>"
        }.joinToString("\n")
    }

    private fun escapeSvg(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Refreshes the background after a look-and-feel change. */
    override fun updateUI() {
        super.updateUI()
        background = Palette.BACKGROUND
    }

    override fun refreshTheme() {
        background = Palette.BACKGROUND
        mapCanvas.refreshTheme()
        revalidate()
        repaint()
    }

    private fun controlLabel(text: String): JLabel = JLabel(text).apply {
        font = font.deriveFont(Font.BOLD)
    }

    private fun groupSeparator(): JSeparator = JSeparator(SwingConstants.VERTICAL).apply {
        preferredSize = Dimension(1, 22)
    }

    private fun syncMapControls() {
        rotationControl.isEnabled = doc.seq.isCircular
        rotationControl.value = rotations[doc] ?: 0
    }

    private fun refreshFeatureLabelChoices() {
        val previous = selectedFeatureLabelChoice().id
        val choices = featureLabelChoices()
        featureLabelMode.model = DefaultComboBoxModel(choices.toTypedArray())
        featureLabelMode.selectedItem = choices.firstOrNull { it.id == previous } ?: choices.firstOrNull()
    }

    private fun applyMapFontSize() {
        mapCanvas.clearLabelVisuals()
        mapCanvas.invalidateStaticMapCache()
        mapCanvas.revalidate()
        mapCanvas.repaint()
    }

    private fun selectedMapFontSize(): Int =
        (mapFontSize.value as? Number)?.toInt()?.coerceIn(9, 24) ?: 11

    private fun mapTitle(): String = exportTitle ?: doc.seq.name

    private fun mapFeatureKeyVisible(): Boolean = exportShowFeatureKey ?: showFeatureKey.isSelected

    private fun mapMetadataVisible(): Boolean = exportShowMetadata ?: showMetadata.isSelected

    private fun mapTitleVisible(): Boolean = exportShowTitle ?: true

    private fun circularTextLayout(
        width: Int, height: Int, frameHeight: Int, labelFont: Font, titleFont: Font, detailFont: Font,
        viewport: Rectangle = Rectangle(0, 0, width, height), gcPct: Double = SeqOps.gcContent(doc.seq),
        options: MapExportOptions? = null,
    ): CircularMapLayout.Plan {
        val seq = doc.seq
        val choice = options?.featureType?.let { FeatureLabelChoice("type:$it", it, FeatureLabelMode.ALL, it) }
            ?: options?.let { selection -> featureLabelChoices().firstOrNull { it.id == selection.featureLabelModeId } }
            ?: activeFeatureLabelChoice()
        val features = mapCanvas.circularFeatureInputs(choice)
        val sites = if (options?.showRestrictionSites ?: showRestrictionSites.isSelected)
            doc.cutSites.map { CircularMapLayout.SiteInput(it.topCut, "${it.enzyme.name} ${it.topCut + 1}") } else emptyList()
        return CircularMapLayout.create(width, height, frameHeight, seq.length,
            features, sites,
            if (options?.showTitle ?: mapTitleVisible()) options?.title?.takeIf { it.isNotBlank() } ?: mapTitle() else null,
            if (options?.showMetadata ?: mapMetadataVisible()) listOf("${seq.length} bp ${seq.kind.name.lowercase()} circular",
                "GC ${"%.1f".format(gcPct)}%", "${seq.features.size} features · ${doc.cutSites.size} sites") else emptyList(),
            options?.showFeatureLabels ?: showFeatureLabels.isSelected, options?.showFeatureKey ?: mapFeatureKeyVisible(),
            getFontMetrics(labelFont), getFontMetrics(titleFont), getFontMetrics(detailFont),
            options?.featureLaneSpacing ?: exportFeatureLaneSpacing ?: 15, viewport,
            crowded = features.size > 6 && (options != null || renderingExport || zoomPercent < 200),
            compactCaption = options == null && !renderingExport && zoomFactor > 1.0,
            allowCaptionOverlap = options == null && !renderingExport && zoomFactor > 1.0)
    }

    private fun featureLabelChoices(): List<FeatureLabelChoice> {
        if (featureChoicesSequence !== doc.seq) {
            cachedFeatureChoices = FeatureLabelOptions.choices(doc.seq.features)
            featureChoicesSequence = doc.seq
        }
        return cachedFeatureChoices
    }

    private fun selectedFeatureLabelChoice(): FeatureLabelChoice =
        featureLabelMode.selectedItem as? FeatureLabelChoice
            ?: featureLabelChoices().first()

    private fun activeFeatureLabelChoice(): FeatureLabelChoice {
        val choices = featureLabelChoices()
        val id = exportFeatureChoiceId ?: selectedFeatureLabelChoice().id
        return choices.firstOrNull { it.id == id } ?: choices.first()
    }

    private fun showExportDialog() {
        val title = JTextField(doc.seq.name, 22)
        val format = JComboBox(arrayOf("PNG", "SVG"))
        val includeTitle = JCheckBox("Title", true)
        val includeKey = JCheckBox("Feature key", showFeatureKey.isSelected)
        val includeMetadata = JCheckBox("Metadata", showMetadata.isSelected)
        val includeLabels = JCheckBox("Feature labels", showFeatureLabels.isSelected)
        val includeSites = JCheckBox("Restriction sites", showRestrictionSites.isSelected)
        val choice = JComboBox(featureLabelChoices().toTypedArray())
        choice.selectedItem = selectedFeatureLabelChoice()
        val font = JSpinner(javax.swing.SpinnerNumberModel(selectedMapFontSize(), 9, 32, 1))
        val preset = JComboBox(MapPreset.entries.toTypedArray())
        val width = JSpinner(javax.swing.SpinnerNumberModel(MapPreset.PAPER.width, 100, 10000, 50))
        val height = JSpinner(javax.swing.SpinnerNumberModel(MapPreset.PAPER.height, 100, 10000, 50))
        val transparent = JCheckBox("Transparent background")
        preset.addActionListener {
            val selected = preset.selectedItem as? MapPreset ?: return@addActionListener
            width.value = selected.width
            height.value = selected.height
        }
        val form = JPanel(GridLayout(0, 2, 6, 6)).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            add(JLabel("Format")); add(format)
            add(JLabel("Title")); add(title)
            add(includeTitle); add(JLabel(""))
            add(includeKey); add(includeMetadata)
            add(includeLabels); add(choice)
            add(includeSites); add(JLabel(""))
            add(JLabel("Map font")); add(font)
            add(JLabel("Preset")); add(preset)
            add(JLabel("Width")); add(width)
            add(JLabel("Height")); add(height)
            add(transparent); add(JLabel(""))
        }
        if (JOptionPane.showConfirmDialog(this, form, "Export plasmid map", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
        val selectedChoice = choice.selectedItem as? FeatureLabelChoice ?: selectedFeatureLabelChoice()
        val options = MapExportOptions(
            title = title.text.trim().ifBlank { null },
            showTitle = includeTitle.isSelected,
            showFeatureKey = includeKey.isSelected,
            showMetadata = includeMetadata.isSelected,
            showFeatureLabels = includeLabels.isSelected,
            showRestrictionSites = includeSites.isSelected,
            featureLabelModeId = selectedChoice.id,
            featureType = selectedChoice.featureType,
            fontSize = (font.value as Number).toInt(),
            transparentBackground = transparent.isSelected,
            width = (width.value as Number).toInt(),
            height = (height.value as Number).toInt(),
        )
        val extension = if (format.selectedItem == "SVG") "svg" else "png"
        val chooser = JFileChooser().apply { dialogTitle = "Export map as $extension" }
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                if (extension == "svg") exportSvg(chooser.selectedFile, options) else exportPng(chooser.selectedFile, options)
            } catch (error: IllegalArgumentException) {
                JOptionPane.showMessageDialog(this, error.message, "Map export", JOptionPane.WARNING_MESSAGE)
            }
        }
    }

    /** Exposed for GUI regression tests: center of the latest painted feature label target. */
    fun featureLabelHitCenterForTest(name: String): Pair<Int, Int>? =
        mapCanvas.featureLabelHitCenterForTest(name)

    fun circularLayoutForTest(): CircularMapLayout.Plan? = mapCanvas.circularLayoutForTest()

    /** Exposed for GUI regression tests: center of the latest painted feature arc target. */
    fun featureArcHitCenterForTest(name: String): Pair<Int, Int>? =
        mapCanvas.featureArcHitCenterForTest(name)

    /** Exposed for GUI regression tests: latest painted feature label boxes. */
    fun featureLabelBoundsForTest(): List<Rectangle> =
        mapCanvas.featureLabelBoundsForTest()

    /** Exposed for GUI regression tests: latest painted feature label box for [name]. */
    fun featureLabelBoundsForTest(name: String): Rectangle? =
        mapCanvas.featureLabelBoundsForTest(name)

    /** Exposed for GUI regression tests: latest painted feature-label opacity by feature name. */
    fun featureLabelAlphasForTest(): Map<String, Float> =
        mapCanvas.featureLabelAlphasForTest()

    /** Exposed for GUI regression tests: latest painted feature-label stripe colors by feature name. */
    fun featureLabelStripeColorsForTest(): Map<String, Color> =
        mapCanvas.featureLabelStripeColorsForTest()

    /** Exposed for GUI regression tests: moves the scroll viewport in canvas coordinates. */
    fun setViewportPositionForTest(x: Int, y: Int) {
        val extent = mapScrollPane.viewport.extentSize
        val maxX = (mapCanvas.width - extent.width).coerceAtLeast(0)
        val maxY = (mapCanvas.height - extent.height).coerceAtLeast(0)
        mapScrollPane.viewport.viewPosition = Point(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
        mapCanvas.viewportChanged()
    }

    private inner class MapCanvas : JPanel() {

        var onSelect: ((Int, Int) -> Unit)? = null

        private val titleFont: Font get() = Font(Font.SANS_SERIF, Font.BOLD, scaledFontSize(15))
        private val subtitleFont: Font get() = Font(Font.SANS_SERIF, Font.PLAIN, scaledFontSize(11))
        private val labelFont: Font get() = Font(Font.SANS_SERIF, Font.PLAIN, scaledFontSize(11))

        private fun scaledFontSize(base: Int): Int =
            (base * (exportFontSize ?: selectedMapFontSize()).toDouble() / 11.0).roundToInt().coerceAtLeast(8)

        private var centerX = 0
        private var centerY = 0
        private var backboneRadius = 0
        private var circularLayout: CircularMapLayout.Plan? = null
        private var circularSettings: CircularLayoutSettings? = null
        private var circularSettingsSequence: Seq? = null
        private var circularSettingsCutSites: List<CutSite>? = null
        private var measuredCircularLayout: CircularMapLayout.Plan? = null
        private var circularTextCacheKey: CircularTextCacheKey? = null
        private var circularTextCache: CircularMapLayout.Plan? = null
        private var leaderMaskPlan: CircularMapLayout.Plan? = null
        private var leaderMask: Area? = null
        fun circularLayoutForTest(): CircularMapLayout.Plan? = circularLayout
        fun restoreCircularLayout(plan: CircularMapLayout.Plan?) {
            circularLayout = plan
            if (plan != null) {
                centerX = plan.center.x
                centerY = plan.center.y
                backboneRadius = plan.radius
            }
        }
        fun circularContentHeight(): Int = baseCanvasHeight - CircularMapLayout.keyHeight(
            if (mapFeatureKeyVisible()) visibleFeatures().size else 0, baseCanvasWidth, getFontMetrics(labelFont))
        private var linearAxisY = 0
        private var linearLaneHeight = 16
        private val laneOf = HashMap<Feature, Int>()
        private val featureIndices = HashMap<Feature, Int>()
        private var laneCount = 0
        private var layeredSequence: Any? = null
        private var gcSequence: Any? = null
        private var cachedGcPercent = 0.0
        private var visibleFeaturesSequence: Any? = null
        private var visibleFeaturesChoice: FeatureLabelChoice? = null
        private var cachedVisibleFeatures: List<Feature> = emptyList()
        private var cachedCircularFeatureInputs: List<CircularMapLayout.FeatureInput>? = null
        private val labelHitRegions = ArrayList<LabelHitRegion>()
        private val arcHitRegions = ArrayList<ArcHitRegion>()
        private val featureLabelHitRegions = LinkedHashMap<String, Rectangle>()
        private val featureLabelVisualBounds = LinkedHashMap<String, Rectangle>()
        private val featureLabelAlphas = LinkedHashMap<String, Float>()
        private val featureLabelStripeColors = LinkedHashMap<String, Color>()
        private val labelVisuals = LinkedHashMap<FeatureLabelKey, LabelVisualState>()
        private var labelPaintGeneration = 0
        private var staticMapImage: BufferedImage? = null
        private var staticMapCacheKey: StaticMapCacheKey? = null
        private var staticMapSequence: Any? = null
        private var staticMapCutSites: Any? = null
        private val staticLabelHitRegions = ArrayList<LabelHitRegion>()
        private val staticArcHitRegions = ArrayList<ArcHitRegion>()
        private var staticMapRenderCount = 0
        private var renderingStaticLayer = false
        private var renderingDynamicOverlay = false

        private var pressPosition: Int? = null
        private var dragged = false
        private var applyingViewportAnimation = false
        private var lastAnimationNanos = System.nanoTime()

        private val logicalWidth: Int get() = baseCanvasWidth.coerceAtLeast(1)
        private val logicalHeight: Int get() = baseCanvasHeight.coerceAtLeast(1)

        init {
            isOpaque = true
            background = Palette.BACKGROUND
            ToolTipManager.sharedInstance().registerComponent(this)
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (e.isPopupTrigger) {
                        popup(e)
                        return
                    }
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        pressPosition = positionAt(e)
                        dragged = false
                    }
                }

                override fun mouseReleased(e: MouseEvent) {
                    if (e.isPopupTrigger) {
                        popup(e)
                        return
                    }
                    if (SwingUtilities.isRightMouseButton(e)) return
                    if (dragged) {
                        // The selection was already updated during the drag.
                        pressPosition = null
                        dragged = false
                    } else {
                        handleClick(e)
                        pressPosition = null
                    }
                }
            })
            addMouseMotionListener(object : MouseMotionAdapter() {
                override fun mouseDragged(e: MouseEvent) {
                    val current = positionAt(e) ?: return
                    val start = pressPosition ?: return
                    if (abs(current - start) < 2) return
                    dragged = true
                    val seq = doc.seq
                    if (seq.isCircular && start != current) {
                        val shortStart: Int
                        val shortEnd: Int
                        if (start < current) {
                            val shortArc = current - start
                            val longArc = seq.length - shortArc
                            if (shortArc <= longArc) { shortStart = start; shortEnd = current }
                            else { shortStart = current; shortEnd = start }
                        } else {
                            val shortArc = start - current
                            val longArc = seq.length - shortArc
                            if (shortArc <= longArc) { shortStart = current; shortEnd = start }
                            else { shortStart = start; shortEnd = current }
                        }
                        onSelect?.invoke(shortStart, shortEnd)
                    } else {
                        onSelect?.invoke(minOf(start, current), maxOf(start, current))
                    }
                }
            })
            addMouseWheelListener { e ->
                if (e.isControlDown || e.isMetaDown) {
                    zoomAtPoint(e.x, e.y, if (e.preciseWheelRotation < 0) 1 else -1)
                    e.consume()
                    return@addMouseWheelListener
                }
                if (zoomFactor <= 1.0) return@addMouseWheelListener
                val viewport = mapScrollPane.viewport
                val extent = viewport.extentSize
                val step = (if (e.isShiftDown) extent.width else extent.height).coerceAtLeast(32) / 3.0
                val distance = (e.preciseWheelRotation * step).roundToInt()
                val current = viewport.viewPosition
                val target = if (e.isShiftDown) {
                    Point(current.x + distance, current.y)
                } else {
                    Point(current.x, current.y + distance)
                }
                viewportAnimationTarget = null
                animationTimer.stop()
                val maxX = (mapCanvas.width - extent.width).coerceAtLeast(0)
                val maxY = (mapCanvas.height - extent.height).coerceAtLeast(0)
                viewport.viewPosition = Point(target.x.coerceIn(0, maxX), target.y.coerceIn(0, maxY))
                e.consume()
            }
        }

        private fun zoomAtPoint(screenX: Int, screenY: Int, direction: Int) {
            val viewport = mapScrollPane.viewport
            val before = viewport.viewPosition
            val oldScale = renderScale
            // Mouse events arrive in canvas coordinates. Convert the pointer to
            // viewport coordinates once, then keep that screen point anchored.
            val viewportX = screenX - before.x
            val viewportY = screenY - before.y
            val logicalX = (screenX - canvasOffsetX(width, oldScale)) / oldScale
            val logicalY = (screenY - canvasOffsetY(height, oldScale)) / oldScale
            setZoomPercent(neighborZoom(direction))
            val targetX = (logicalX * renderScale + canvasOffsetX(width, renderScale) - viewportX).roundToInt()
            val targetY = (logicalY * renderScale + canvasOffsetY(height, renderScale) - viewportY).roundToInt()
            val extent = viewport.extentSize
            viewport.viewPosition = Point(
                targetX.coerceIn(0, (mapCanvas.width - extent.width).coerceAtLeast(0)),
                targetY.coerceIn(0, (mapCanvas.height - extent.height).coerceAtLeast(0)),
            )
            mapCanvas.repaint()
        }

        override fun updateUI() {
            super.updateUI()
            background = Palette.BACKGROUND
        }

        override fun getToolTipText(event: MouseEvent): String? = circularLayout?.texts
            ?.firstOrNull { screenRect(it.bounds).contains(event.point) }?.fullText

        fun refreshTheme() {
            background = Palette.BACKGROUND
            clearLabelVisuals()
            circularSettings = null
            invalidateStaticMapCache()
            revalidate()
            repaint()
        }

        override fun getPreferredSize(): Dimension = Dimension(
            (baseCanvasWidth * renderScale).roundToInt().coerceAtLeast(1),
            (baseCanvasHeight * renderScale).roundToInt().coerceAtLeast(1),
        )

        fun viewportChanged() {
            if (!applyingViewportAnimation && viewportAnimationTarget != null) {
                viewportAnimationTarget = null
                animationTimer.stop()
            }
            repaintVisibleMap()
        }

        private fun animateViewportTo(requested: Point) {
            val viewport = mapScrollPane.viewport
            val extent = viewport.extentSize
            val maxX = (mapCanvas.width - extent.width).coerceAtLeast(0)
            val maxY = (mapCanvas.height - extent.height).coerceAtLeast(0)
            viewportAnimationTarget = Point(
                requested.x.coerceIn(0, maxX),
                requested.y.coerceIn(0, maxY),
            )
            lastAnimationNanos = System.nanoTime()
            animationTimer.start()
        }

        fun advanceAnimationFrame() {
            val now = System.nanoTime()
            val elapsedSeconds = ((now - lastAnimationNanos) / 1_000_000_000.0).coerceIn(0.001, 0.05)
            lastAnimationNanos = now
            val viewportMoving = advanceViewportAnimation(elapsedSeconds)
            val labelsMoving = !viewportMoving && advanceLabelAnimation(elapsedSeconds)
            if (viewportMoving || labelsMoving) repaintVisibleMap() else animationTimer.stop()
        }

        private fun repaintVisibleMap() {
            val view = mapScrollPane.viewport.viewRect
            if (view.width <= 0 || view.height <= 0) {
                repaint()
                return
            }
            val margin = 128
            repaint(
                (view.x - margin).coerceAtLeast(0),
                (view.y - margin).coerceAtLeast(0),
                (view.width + margin * 2).coerceAtMost(width),
                (view.height + margin * 2).coerceAtMost(height),
            )
        }

        fun advanceViewportAnimation() {
            lastAnimationNanos = System.nanoTime()
            advanceViewportAnimation(0.016)
        }

        private fun advanceViewportAnimation(elapsedSeconds: Double): Boolean {
            val target = viewportAnimationTarget ?: run {
                return false
            }
            val viewport = mapScrollPane.viewport
            val current = viewport.viewPosition
            val factor = (1.0 - exp(-elapsedSeconds / 0.12)).coerceIn(0.0, 1.0)
            val nextX = current.x + ((target.x - current.x) * factor).roundToInt()
            val nextY = current.y + ((target.y - current.y) * factor).roundToInt()
            val next = Point(nextX, nextY)
            applyingViewportAnimation = true
            viewport.viewPosition = next
            applyingViewportAnimation = false
            if (next == target) {
                viewportAnimationTarget = null
                return false
            }
            return true
        }

        fun clearLabelVisuals() {
            animationTimer.stop()
            labelVisuals.clear()
            featureLabelVisualBounds.clear()
            featureLabelAlphas.clear()
            featureLabelStripeColors.clear()
            circularLayout = null
        }

        fun invalidateStaticMapCache() {
            staticMapImage = null
            staticMapCacheKey = null
            staticMapSequence = null
            staticMapCutSites = null
            staticLabelHitRegions.clear()
            staticArcHitRegions.clear()
        }

        fun staticMapRenderCountForTest(): Int = staticMapRenderCount

        fun ensureStaticMapImageSizeForTest(deviceScaleX: Double = 1.0, deviceScaleY: Double = 1.0): Dimension {
            val image = staticMapImage(deviceScaleX, deviceScaleY) ?: return Dimension()
            return Dimension(image.width, image.height)
        }

        private fun popup(e: MouseEvent) {
            val hit = labelHitRegions
                .filter { it.bounds.contains(e.x, e.y) }
                .minWithOrNull(compareBy({ it.priority }, { it.bounds.width * it.bounds.height }))
            val featureHit = hit?.feature ?: featureArcAt(e.x, e.y)
            val feature = featureHit ?: positionAt(e)?.let { position ->
                doc.seq.features.firstOrNull { position in it.start until it.end }
            }
            val position = positionAt(e)
            val source = doc
            val sequence = source.seq
            fun current() = doc === source && doc.seq === sequence
            val menu = JPopupMenu().apply {
                if (feature != null) {
                    add(ContextMenus.item("Select Feature Bases", "Select this feature in the sequence and map.") {
                        if (!current()) return@item
                        onSelect?.invoke(feature.start, feature.end.coerceAtMost(doc.seq.length))
                        focusFeatureInViewport(feature)
                    })
                    add(ContextMenus.item("Copy Feature Bases", "Copy the sequence covered by this feature.") {
                        if (current()) ContextMenus.copyToClipboard(sequence.sub(feature.start, feature.end.coerceAtMost(sequence.length)))
                    })
                    add(ContextMenus.item("Copy Feature Name", "Copy this feature's displayed name.") {
                        if (current()) ContextMenus.copyToClipboard(featureLabel(feature))
                    })
                    addSeparator()
                } else if (position != null) {
                    add(ContextMenus.item("Select Base Here", "Select the base under the pointer.") {
                        if (current()) onSelect?.invoke(position, (position + 1).coerceAtMost(sequence.length))
                    })
                    addSeparator()
                }
                add(ContextMenus.item("Select All Bases", "Select the entire sequence.", doc.seq.length > 0) {
                    if (current()) onSelect?.invoke(0, sequence.length)
                })
                add(ContextMenus.item("Copy Selected Bases", "Copy the current base selection.", doc.hasSelection) {
                    if (current()) ContextMenus.copyToClipboard(doc.selectedBases)
                })
                add(ContextMenus.item("Copy Entire Sequence", "Copy the complete sequence.", doc.seq.length > 0) {
                    if (current()) ContextMenus.copyToClipboard(sequence.bases)
                })
                add(ContextMenus.item("Clear Base Selection", "Clear the current base selection.", doc.hasSelection) {
                    if (current()) doc.moveCaret(doc.caret)
                })
                addSequenceContextActions(doc, featureHit, onAction = onContextAction)
            }
            if (isShowing) menu.show(this, e.x, e.y) else componentPopupMenu = menu
        }

        fun advanceLabelAnimation() {
            if (!advanceLabelAnimation(0.016)) animationTimer.stop()
        }

        private fun advanceLabelAnimation(elapsedSeconds: Double): Boolean {
            if (labelVisuals.isEmpty()) {
                return false
            }
            var moving = false
            val factor = (1.0 - exp(-elapsedSeconds / 0.10)).toFloat().coerceIn(0f, 1f)
            for (visual in labelVisuals.values) {
                val nextX = visual.x + (visual.targetX - visual.x) * factor
                val nextBaseline = visual.baseline + (visual.targetBaseline - visual.baseline) * factor
                val nextAlpha = visual.alpha + (visual.targetAlpha - visual.alpha) * factor
                moving = moving ||
                    abs(nextX - visual.targetX) > 0.5 ||
                    abs(nextBaseline - visual.targetBaseline) > 0.5 ||
                    abs(nextAlpha - visual.targetAlpha) > 0.02f
                visual.x = if (abs(nextX - visual.targetX) <= 0.5) visual.targetX.toDouble() else nextX
                visual.baseline = if (abs(nextBaseline - visual.targetBaseline) <= 0.5) visual.targetBaseline.toDouble() else nextBaseline
                visual.alpha = if (abs(nextAlpha - visual.targetAlpha) <= 0.02f) visual.targetAlpha else nextAlpha
            }
            return moving
        }

        private fun shouldAnimateLabels(): Boolean =
            isShowing && !renderingExport && !GraphicsEnvironment.isHeadless()

        private fun labelViewport(): Rectangle {
            if (renderingExport || zoomFactor == 1.0) return Rectangle(0, 0, logicalWidth, logicalHeight)
            val view = mapScrollPane.viewport.viewRect
            if (view.width <= 0 || view.height <= 0) return Rectangle(0, 0, logicalWidth, logicalHeight)
            val offsetX = canvasOffsetX(width, renderScale)
            val offsetY = canvasOffsetY(height, renderScale)
            val left = floor((view.x - offsetX) / renderScale).toInt().coerceIn(0, logicalWidth - 1)
            val top = floor((view.y - offsetY) / renderScale).toInt().coerceIn(0, logicalHeight - 1)
            val right = ceil((view.x + view.width - offsetX) / renderScale).toInt().coerceIn(left + 1, logicalWidth)
            val bottom = ceil((view.y + view.height - offsetY) / renderScale).toInt().coerceIn(top + 1, logicalHeight)
            return Rectangle(left, top, right - left, bottom - top)
        }

        private fun edgeFadeAlpha(bounds: Rectangle, viewport: Rectangle): Float {
            if (renderingExport || zoomFactor == 1.0) return 1f
            if (!bounds.intersects(viewport)) {
                // Extremely dense zoomed maps keep their label hit regions
                // warm enough for the viewport transition; the Swing clip
                // still prevents off-screen boxes from being painted.
                return if (visibleFeatures().size > 100) 0.18f else 0f
            }
            val fadeBand = (64.0 / zoomFactor).roundToInt().coerceIn(12, 96)
            val distance = minOf(
                bounds.x + bounds.width - viewport.x,
                viewport.x + viewport.width - bounds.x,
                bounds.y + bounds.height - viewport.y,
                viewport.y + viewport.height - bounds.y,
            ).coerceAtLeast(0)
            return (0.22 + 0.78 * (distance.toDouble() / fadeBand).coerceIn(0.0, 1.0)).toFloat()
        }

        private fun pruneLabelVisuals() {
            labelVisuals.entries.removeIf { it.value.lastSeen != labelPaintGeneration && it.value.alpha <= 0.02f }
        }

        override fun paintComponent(g: Graphics) {
            if (!(renderingExport && exportTransparentCanvas)) super.paintComponent(g)
            val g2 = g as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)

            val seq = doc.seq
            if (seq.length == 0) {
                clearLabelVisuals()
                clearInteractiveHitRegions()
                g2.color = Palette.MUTED
                g2.font = subtitleFont
                g2.drawString("Nothing to map yet.", 16, 28)
                return
            }

            centerX = logicalWidth / 2
            centerY = logicalHeight / 2

            if (renderingExport) {
                applyMapTransform(g2)
                clearInteractiveHitRegions()
                labelPaintGeneration++
                if (seq.isCircular) paintCircular(g2) else paintLinear(g2)
            } else {
                val transform = g2.transform
                val deviceScaleX = hypot(transform.scaleX, transform.shearY).coerceAtLeast(0.1)
                val deviceScaleY = hypot(transform.scaleY, transform.shearX).coerceAtLeast(0.1)
                val staticMap = staticMapImage(deviceScaleX, deviceScaleY)
                if (staticMap == null) {
                    val clipped = g2.create() as Graphics2D
                    try {
                        paintStaticMap(clipped)
                    } finally {
                        clipped.dispose()
                    }
                } else {
                    restoreStaticHitRegions()
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                    g2.drawImage(staticMap, 0, 0, width, height, null)
                }
                featureLabelHitRegions.clear()
                featureLabelVisualBounds.clear()
                featureLabelAlphas.clear()
                featureLabelStripeColors.clear()
                labelPaintGeneration++
                val overlay = g2.create() as Graphics2D
                applyMapTransform(overlay)
                renderingDynamicOverlay = true
                try {
                    if (seq.isCircular) paintCircular(overlay) else paintLinear(overlay)
                } finally {
                    renderingDynamicOverlay = false
                    overlay.dispose()
                }
            }
            pruneLabelVisuals()
        }

        private fun applyMapTransform(g2: Graphics2D) {
            val offsetX = canvasOffsetX(width, renderScale)
            val offsetY = canvasOffsetY(height, renderScale)
            g2.translate(offsetX.toDouble(), offsetY.toDouble())
            g2.scale(renderScale, renderScale)
        }

        private fun clearInteractiveHitRegions() {
            labelHitRegions.clear()
            arcHitRegions.clear()
            featureLabelHitRegions.clear()
            featureLabelVisualBounds.clear()
            featureLabelAlphas.clear()
            featureLabelStripeColors.clear()
        }

        private fun restoreStaticHitRegions() {
            labelHitRegions.clear()
            labelHitRegions += staticLabelHitRegions
            arcHitRegions.clear()
            arcHitRegions += staticArcHitRegions
        }

        private fun staticMapImage(deviceScaleX: Double = 1.0, deviceScaleY: Double = 1.0): BufferedImage? {
            val key = currentStaticMapCacheKey(deviceScaleX, deviceScaleY)
            val cached = staticMapImage
            if (cached != null && staticMapCacheKey == key && staticMapSequence === doc.seq && staticMapCutSites === doc.cutSites) {
                return cached
            }

            val imageWidth = (width * deviceScaleX).roundToInt().coerceAtLeast(1)
            val imageHeight = (height * deviceScaleY).roundToInt().coerceAtLeast(1)
            if (imageWidth.toLong() * imageHeight > 64L * 1024 * 1024 / Int.SIZE_BYTES) {
                if (cached != null) invalidateStaticMapCache()
                return null
            }
            val image = BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                graphics.scale(deviceScaleX, deviceScaleY)
                paintStaticMap(graphics)
            } finally {
                graphics.dispose()
            }
            staticLabelHitRegions.clear()
            staticLabelHitRegions += labelHitRegions.map { it.copy(bounds = Rectangle(it.bounds)) }
            staticArcHitRegions.clear()
            staticArcHitRegions += arcHitRegions
            staticMapImage = image
            staticMapCacheKey = key
            staticMapSequence = doc.seq
            staticMapCutSites = doc.cutSites
            staticMapRenderCount++
            return image
        }

        private fun paintStaticMap(graphics: Graphics2D) {
            applyMapTransform(graphics)
            clearInteractiveHitRegions()
            centerX = logicalWidth / 2
            centerY = logicalHeight / 2
            renderingStaticLayer = true
            try {
                if (doc.seq.isCircular) paintCircular(graphics) else paintLinear(graphics)
            } finally {
                renderingStaticLayer = false
            }
        }

        private fun currentStaticMapCacheKey(deviceScaleX: Double = 1.0, deviceScaleY: Double = 1.0): StaticMapCacheKey {
            val choice = activeFeatureLabelChoice()
            return StaticMapCacheKey(
                logicalWidth,
                logicalHeight,
                width,
                height,
                deviceScaleX,
                deviceScaleY,
                zoomPercent,
                renderScale,
                choice.id,
                showRestrictionSites.isSelected,
                exportShowFeatureKey ?: showFeatureKey.isSelected,
                exportShowMetadata ?: showMetadata.isSelected,
                exportFontSize ?: selectedMapFontSize(),
                exportTitle ?: doc.seq.name,
                System.identityHashCode(doc.cutSites),
                doc.cutSites.size,
            )
        }

        // ------------------------------------------------------------- circular

        /** Greedy interval packing so overlapping features get their own ring. */
        private fun assignLayers() {
            if (layeredSequence === doc.seq) return
            laneCount = packLanes(doc.seq.features, laneOf)
            featureIndices.clear()
            doc.seq.features.forEachIndexed { index, feature -> featureIndices.putIfAbsent(feature, index) }
            layeredSequence = doc.seq
        }

        fun featureLanes(): Map<Feature, Int> {
            assignLayers()
            return laneOf
        }

        fun featureIndex(feature: Feature): Int {
            assignLayers()
            return featureIndices[feature] ?: -1
        }

        private fun visibleFeatures(choice: FeatureLabelChoice = activeFeatureLabelChoice()): List<Feature> {
            if (visibleFeaturesSequence !== doc.seq || visibleFeaturesChoice != choice) {
                cachedVisibleFeatures = doc.seq.features.filter { FeatureLabelOptions.include(it, choice) }
                cachedCircularFeatureInputs = null
                visibleFeaturesSequence = doc.seq
                visibleFeaturesChoice = choice
            }
            return cachedVisibleFeatures
        }

        fun circularFeatureInputs(choice: FeatureLabelChoice): List<CircularMapLayout.FeatureInput> {
            val lanes = featureLanes()
            val features = visibleFeatures(choice)
            return cachedCircularFeatureInputs ?: features.map {
                CircularMapLayout.FeatureInput(it, FeatureLabelOptions.text(it), lanes[it] ?: 0)
            }.also { cachedCircularFeatureInputs = it }
        }

        private fun refreshCircularSettings() {
            val settings = CircularLayoutSettings(
                baseCanvasWidth, baseCircularCanvasHeight, zoomPercent, activeFeatureLabelChoice(),
                showFeatureLabels.isSelected, showRestrictionSites.isSelected, mapFeatureKeyVisible(),
                mapMetadataVisible(), selectedMapFontSize(), mapTitle(), exportFeatureLaneSpacing ?: 15,
            )
            if (settings == circularSettings && circularSettingsSequence === doc.seq &&
                circularSettingsCutSites === doc.cutSites
            ) return
            circularSettings = settings
            circularSettingsSequence = doc.seq
            circularSettingsCutSites = doc.cutSites
            measuredCircularLayout = null
            circularTextCacheKey = null
            circularTextCache = null
            leaderMaskPlan = null
            leaderMask = null
        }

        private fun paintCircular(g2: Graphics2D) {
            val seq = doc.seq
            val gcPct = if (gcSequence === seq) {
                cachedGcPercent
            } else {
                SeqOps.gcContent(seq).also {
                    gcSequence = seq
                    cachedGcPercent = it
                }
            }
            assignLayers()

            val frameWidth = if (renderingExport) logicalWidth else baseCanvasWidth
            val frameHeight = if (renderingExport) logicalHeight else baseCircularCanvasHeight
            val viewport = labelViewport()
            fun layout() = circularTextLayout(
                frameWidth, logicalHeight, frameHeight, labelFont, titleFont, subtitleFont, viewport, gcPct,
            )
            fun interactiveLayout(): CircularMapLayout.Plan = try {
                layout()
            } catch (error: IllegalArgumentException) {
                // At extreme density a narrow zoomed viewport cannot provide
                // two collision-free rails for every label. Keep the complete
                // dense layout available as a stable fallback; ordinary maps
                // continue to surface the actionable sizing error.
                if (zoomFactor <= 1.0 || visibleFeatures().size <= 100 || renderingExport) throw error
                circularTextLayout(
                    frameWidth, logicalHeight, frameHeight, labelFont, titleFont, subtitleFont,
                    Rectangle(0, 0, frameWidth, logicalHeight), gcPct,
                )
            }
            val plan = if (renderingExport) layout() else {
                refreshCircularSettings()
                val textKey = CircularTextCacheKey(logicalHeight, viewport)
                if (circularTextCacheKey == textKey) {
                    checkNotNull(circularTextCache)
                } else {
                    // The height probe lays out text against the entire canvas.
                    val current = measuredCircularLayout?.takeIf {
                        logicalHeight == it.mapHeight + (it.keyBounds?.height ?: 0) &&
                            viewport == Rectangle(0, 0, frameWidth, logicalHeight)
                    } ?: interactiveLayout()
                    circularTextCache = current
                    circularTextCacheKey = textKey
                    current
                }
            }
            circularLayout = plan
            centerX = plan.center.x
            centerY = plan.center.y
            backboneRadius = plan.radius
            val r = backboneRadius

            if (!renderingDynamicOverlay) {
                // Backbone.
                g2.color = Palette.MAP_BACKBONE
                g2.stroke = BasicStroke(10f)
                g2.draw(
                    Ellipse2D.Double(
                        (centerX - r).toDouble(), (centerY - r).toDouble(),
                        (r * 2).toDouble(), (r * 2).toDouble()
                    )
                )
                g2.color = Palette.MAP_BACKBONE_HIGHLIGHT
                g2.stroke = BasicStroke(2f)
                g2.draw(
                    Ellipse2D.Double(
                        (centerX - r).toDouble(), (centerY - r).toDouble(),
                        (r * 2).toDouble(), (r * 2).toDouble()
                    )
                )

                // Origin marker follows the display rotation.
                val originAngle = angleOf(0)
                g2.color = Palette.CUT_MARK
                g2.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawLine(
                    pointX(originAngle, r - 2),
                    pointY(originAngle, r - 2),
                    pointX(originAngle, r - 16),
                    pointY(originAngle, r - 16)
                )
                g2.fill(
                    Ellipse2D.Double(
                        (pointX(originAngle, r) - 3).toDouble(),
                        (pointY(originAngle, r) - 3).toDouble(),
                        6.0,
                        6.0
                    )
                )

            }

            // Current selection, highlighted as an arc just inside the backbone.
            if (!renderingStaticLayer && doc.hasSelection) {
                val s = doc.selectionStart
                val e = doc.selectionEnd
                if (e > s) {
                    g2.color = Palette.translucent(Palette.ACCENT, 0x88)
                    g2.stroke = BasicStroke(8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.draw(
                        Arc2D.Double(
                            (centerX - r + 6).toDouble(), (centerY - r + 6).toDouble(),
                            ((r - 6) * 2).toDouble(), ((r - 6) * 2).toDouble(),
                            Math.toDegrees(angleOf(s)),
                            -(e - s) * 360.0 / seq.length,
                            Arc2D.OPEN,
                        )
                    )
                }
            }

            if (!renderingDynamicOverlay) {
                // Decade ticks around the backbone (base 1 is the origin marker instead of 0).
                val tickStep = tickStep(seq.length)
                g2.stroke = BasicStroke(1f)
                g2.font = subtitleFont
                var tick = tickStep
                while (tick < seq.length) {
                    val a = angleOf(tick)
                    g2.color = Palette.MAP_GUIDE
                    g2.drawLine(
                        pointX(a, r - 8), pointY(a, r - 8),
                        pointX(a, r + 8), pointY(a, r + 8),
                    )
                    g2.color = Palette.MUTED
                    tick += tickStep
                }
            }

            if (!renderingDynamicOverlay) {
                // Feature arcs, one packed ring per lane so overlaps stay readable.
                g2.font = labelFont
                val outline = BasicStroke(14f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val fill = BasicStroke(11f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                visibleFeatures().forEachIndexed { index, feature ->
                    val ring = r - 24 - (laneOf[feature] ?: 0) * (exportFeatureLaneSpacing ?: 15)
                    arcHitRegions += ArcHitRegion(feature, ring)
                    val drawingRadius = abs(ring) + 12
                    if (!g2.hitClip(centerX - drawingRadius, centerY - drawingRadius, drawingRadius * 2, drawingRadius * 2)) {
                        return@forEachIndexed
                    }
                    val arc = Arc2D.Double(
                        (centerX - ring).toDouble(), (centerY - ring).toDouble(),
                        (ring * 2).toDouble(), (ring * 2).toDouble(),
                        Math.toDegrees(angleOf(feature.start)), -(feature.length * 360.0 / seq.length), Arc2D.OPEN,
                    )
                    g2.color = Palette.FEATURE_OUTLINE
                    g2.stroke = outline
                    g2.draw(arc)
                    g2.color = featureColor(feature, index)
                    g2.stroke = fill
                    g2.draw(arc)
                    // Arrowhead showing the direction of transcription.
                    val headAt = if (feature.strand == Strand.FORWARD) feature.end else feature.start
                    drawArrowHead(g2, angleOf(headAt), ring, feature.strand)
                }

                if (showRestrictionSites.isSelected) for (site in doc.cutSites) {
                    val angle = angleOf(site.topCut)
                    g2.color = Palette.CUT_MARK
                    g2.stroke = BasicStroke(1.5f)
                    g2.drawLine(pointX(angle, r + 4), pointY(angle, r + 4), pointX(angle, r + 12), pointY(angle, r + 12))
                }
                drawCircularText(g2, plan, featuresOnly = false)
            } else {
                paintHighlightedCircularFeatures(g2, r, seq)
            }
            if (!renderingStaticLayer) drawCircularText(g2, plan, featuresOnly = true)
        }

        private fun paintHighlightedCircularFeatures(g2: Graphics2D, backbone: Int, seq: Seq) {
            val outline = BasicStroke(16f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val fill = BasicStroke(13f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            visibleFeatures().forEach { feature ->
                if (!isFeatureHighlighted(feature)) return@forEach
                val ring = backbone - 24 - (laneOf[feature] ?: 0) * (exportFeatureLaneSpacing ?: 15)
                val arc = Arc2D.Double(
                    (centerX - ring).toDouble(), (centerY - ring).toDouble(),
                    (ring * 2).toDouble(), (ring * 2).toDouble(),
                    Math.toDegrees(angleOf(feature.start)), -(feature.length * 360.0 / seq.length), Arc2D.OPEN,
                )
                g2.color = Palette.ACCENT
                g2.stroke = outline
                g2.draw(arc)
                g2.color = Palette.translucent(Palette.ACCENT, 0xD0)
                g2.stroke = fill
                g2.draw(arc)
                val headAt = if (feature.strand == Strand.FORWARD) feature.end else feature.start
                drawArrowHead(g2, angleOf(headAt), ring, feature.strand)
            }
        }

        private fun drawCircularText(g: Graphics2D, plan: CircularMapLayout.Plan, featuresOnly: Boolean) {
            val leaders = lazy(LazyThreadSafetyMode.NONE) {
                (g.create() as Graphics2D).apply {
                    clip(circularLeaderMask(plan))
                    color = Palette.MAP_GUIDE
                    stroke = BasicStroke(1f)
                }
            }
            try {
                drawCircularText(g, plan, featuresOnly) { leaders.value }
            } finally {
                if (leaders.isInitialized()) leaders.value.dispose()
            }
        }

        private inline fun drawCircularText(
            g: Graphics2D, plan: CircularMapLayout.Plan, featuresOnly: Boolean, leaderGraphics: () -> Graphics2D,
        ) {
            val viewport = labelViewport()
            for (item in plan.texts) {
                if ((item.kind == CircularMapLayout.Kind.FEATURE) != featuresOnly) continue
                g.font = item.metrics.font
                val feature = item.feature
                if (item.kind == CircularMapLayout.Kind.FEATURE && feature != null) {
                    val color = featureDisplayColor(feature, featureIndex(feature))
                    val highlighted = isFeatureHighlighted(feature)
                    val edgeX = if (item.anchor != null && item.anchor.x > item.bounds.centerX) item.bounds.x + item.bounds.width else item.bounds.x
                    val previous = labelVisuals[featureLabelKey(feature, item.text)]
                    val safeAnimation = previous == null || (previous.x.roundToInt() == item.x &&
                        previous.baseline.roundToInt() == item.baseline) || !plan.overlapsOtherText(
                        item, textBounds(item.metrics, item.text, previous.x.roundToInt(), previous.baseline.roundToInt()).union(item.bounds),
                    )
                    drawFeatureLabel(g, feature, item.text, item.x, item.baseline, item.bounds,
                        if (item.anchor != null || highlighted) color else null, edgeFadeAlpha(item.bounds, viewport),
                        item.anchor?.x, item.anchor?.y, if (item.anchor == null) null else edgeX,
                        if (item.anchor == null) null else item.bounds.y + item.bounds.height / 2,
                        animate = safeAnimation, color = color,
                        leaderGraphics = item.anchor?.let { leaderGraphics() })
                } else {
                    if (item.anchor != null) {
                        val edgeX = if (item.anchor.x > item.bounds.centerX) item.bounds.x + item.bounds.width else item.bounds.x
                        leaderGraphics().drawLine(item.anchor.x, item.anchor.y, edgeX, item.bounds.y + item.bounds.height / 2)
                    }
                    when (item.kind) {
                        CircularMapLayout.Kind.SITE -> {
                            drawLabelBox(g, item.text, item.x, item.baseline, item.bounds, Palette.CUT_MARK)
                            item.position?.let { addPositionHit(item.bounds, it) }
                        }
                        CircularMapLayout.Kind.KEY -> {
                            g.color = featureColor(feature!!, featureIndex(feature))
                            g.fillRect(item.x - 14, item.baseline - item.metrics.ascent + 3, 8, 8)
                            g.color = Palette.TEXT
                            g.drawString(item.text, item.x, item.baseline)
                            addFeatureHit(feature, Rectangle(item.bounds.x - 14, item.bounds.y, item.bounds.width + 14, item.bounds.height), priority = 1)
                        }
                        else -> {
                            g.color = when (item.kind) {
                                CircularMapLayout.Kind.ORIGIN -> Palette.CUT_MARK
                                CircularMapLayout.Kind.TITLE -> Palette.TEXT
                                else -> Palette.MUTED
                            }
                            g.drawString(item.text, item.x, item.baseline)
                        }
                    }
                }
            }
        }

        private fun circularLeaderMask(plan: CircularMapLayout.Plan): Area {
            if (leaderMaskPlan === plan) return checkNotNull(leaderMask)
            // Nonzero winding treats intersecting padded rectangles as a single exclusion.
            val exclusions = Path2D.Double()
            for (item in plan.texts) {
                exclusions.append(Rectangle(item.bounds).apply { grow(3, 3) }, false)
            }
            val mask = Area(Rectangle(0, 0, logicalWidth, logicalHeight))
            mask.subtract(Area(exclusions))
            leaderMaskPlan = plan
            leaderMask = mask
            return mask
        }

        /** Measures the vertical room needed by crowded circular callouts. */
        fun minimumCircularMapHeight(): Int {
            if (doc.seq.length == 0 || !doc.seq.isCircular) return 1
            val detail = getFontMetrics(subtitleFont)
            val referencePadding = maxOf(
                detail.stringWidth(CircularMapLayout.formatTick(doc.seq.length)) + 34,
                detail.height + 42
            )
            val minimumFrameHeight = 2 * (referencePadding + 16)
            val radius =
                minOf(baseCanvasWidth, maxOf(baseCircularCanvasHeight, minimumFrameHeight)) / 2 - referencePadding
            return maxOf(2 * 16 + 20, radius.coerceAtLeast(16) * 2 + 20)
        }

        fun requiredCircularCanvasHeight(): Int {
            if (doc.seq.length == 0 || !doc.seq.isCircular) return 380
            refreshCircularSettings()
            measuredCircularLayout?.let { return it.mapHeight + (it.keyBounds?.height ?: 0) }
            val fm = getFontMetrics(labelFont)
            val features = visibleFeatures()
            val footer = CircularMapLayout.keyHeight(if (mapFeatureKeyVisible()) features.size else 0, baseCanvasWidth, fm)
            val count = if (showFeatureLabels.isSelected) features.size else 0
            val sites = if (showRestrictionSites.isSelected) doc.cutSites.size else 0
            // Start with the geometry-derived minimum and let the measured
            // content determine the final map height. The readable frame is
            // deliberately not used as an interactive canvas floor.
            val sideRows = if (count == 0) 0 else maxOf(
                features.count { cos(angleOf((it.start + it.end) / 2)) < 0 },
                count - features.count { cos(angleOf((it.start + it.end) / 2)) < 0 },
            )
            val labelStackHeight = if (sideRows == 0) 0 else {
                val row = fm.height + 20
                fm.ascent + 11 + (sideRows - 1) * row + fm.descent + 16
            }
            var height = maxOf(minimumCircularMapHeight(), labelStackHeight + 24) + footer
            val gc = if (gcSequence === doc.seq) cachedGcPercent else SeqOps.gcContent(doc.seq).also { gcSequence = doc.seq; cachedGcPercent = it }
            var lastSuccessfulHeight: Int? = null
            var lastSuccessfulPlan: CircularMapLayout.Plan? = null
            repeat(16) {
                var plan: CircularMapLayout.Plan
                try {
                    plan = circularTextLayout(
                        baseCanvasWidth, height, baseCircularCanvasHeight, labelFont, titleFont, subtitleFont, gcPct = gc,
                    )
                } catch (error: IllegalArgumentException) {
                    if (error.message != CircularMapLayout.TOO_SMALL) throw error
                    if (lastSuccessfulHeight != null) {
                        measuredCircularLayout = lastSuccessfulPlan
                        return checkNotNull(lastSuccessfulHeight)
                    }
                    height += maxOf(24, (count + sites).coerceAtLeast(1) * (fm.height + 8))
                    return@repeat
                }
                val bounds = plan.mapContentBounds
                val topExtent = plan.center.y - bounds.y
                val bottomExtent = bounds.y + bounds.height - plan.center.y
                val measuredMapHeight = (topExtent + bottomExtent + 24).coerceAtLeast(minimumCircularMapHeight())
                val measuredHeight = measuredMapHeight + footer
                lastSuccessfulHeight = height
                lastSuccessfulPlan = plan
                if (measuredHeight == height) {
                    measuredCircularLayout = plan
                    return height
                }
                height = measuredHeight
            }
            if (lastSuccessfulHeight != null) {
                measuredCircularLayout = lastSuccessfulPlan
                return checkNotNull(lastSuccessfulHeight)
            }
            throw IllegalArgumentException(CircularMapLayout.TOO_SMALL)
        }

        /** Measures the extra vertical room needed by the linear callout rails. */
        fun requiredLinearCanvasHeight(): Int {
            if (doc.seq.length == 0 || doc.seq.isCircular || !showFeatureLabels.isSelected) return 380
            assignLayers()
            val left = 40
            val right = (baseCanvasWidth - 40).coerceAtLeast(left + 1)
            val fm = getFontMetrics(labelFont)
            val (inlineLabels, calloutLabels) = linearLabelInputs(fm, left, right)
            val layout = placeLinearLabels(fm, inlineLabels, calloutLabels, left, right, baseCanvasWidth / 2)
            val laneH = maxOf(16, fm.height + 11)
            val rowHeight = fm.height + 11
            val featureStack = 24 + (laneCount - 1).coerceAtLeast(0) * laneH
            val calloutHeight = if (layout.calloutRows == 0) 0 else {
                fm.height + 4 + (layout.calloutRows - 1) * rowHeight
            }
            val contentAxisY = linearCalloutBandTop() + calloutHeight + featureStack + 8
            val fitAxisY = mapScrollPane.viewport.extentSize.height / 2 + laneCount * laneH / 2
            return maxOf(380, maxOf(contentAxisY, fitAxisY) + 60)
        }



        private fun paintLinear(g2: Graphics2D) {
            val seq = doc.seq
            assignLayers()

            val left = 40
            val right = logicalWidth - 40
            val span = (right - left).coerceAtLeast(1)
            g2.font = labelFont
            val fm = g2.fontMetrics
            val laneH = maxOf(16, fm.height + 11 + zoomLabelPadding())
            linearLaneHeight = laneH
            val viewport = labelViewport()
            val visibleLabelLeft = maxOf(left, viewport.x + 8).coerceAtMost((right - 24).coerceAtLeast(left))
            val visibleLabelRight = minOf(right, viewport.x + viewport.width - 8)
            val labelLeft = if (visibleLabelRight - visibleLabelLeft >= 24) visibleLabelLeft else left
            val labelRight = if (visibleLabelRight - visibleLabelLeft >= 24) visibleLabelRight else right
            val (inlineLabels, calloutLabels) = linearLabelInputs(fm, left, right)
            val labelLayout = placeLinearLabels(fm, inlineLabels, calloutLabels, labelLeft, labelRight, logicalWidth / 2)
            val labelRowHeight = fm.height + 11 + zoomLabelPadding()
            val featureStack = 24 + (laneCount - 1).coerceAtLeast(0) * laneH
            val calloutHeight = if (labelLayout.calloutRows == 0) 0 else {
                fm.height + 4 + (labelLayout.calloutRows - 1) * labelRowHeight
            }
            val labelTopReserve = linearCalloutBandTop() + calloutHeight + featureStack + 8
            val desiredAxisY = maxOf(logicalHeight / 2 + laneCount * laneH / 2, labelTopReserve)
            val axisY = desiredAxisY.coerceAtMost((logicalHeight - 60).coerceAtLeast(70))
            linearAxisY = axisY

            if (!renderingDynamicOverlay) {
                g2.color = Palette.MAP_BACKBONE
                g2.stroke = BasicStroke(9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawLine(left, axisY, right, axisY)
                g2.color = Palette.MAP_BACKBONE_HIGHLIGHT
                g2.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawLine(left, axisY, right, axisY)
            }

            // Current selection, highlighted as a band just above the backbone.
            if (!renderingStaticLayer && doc.hasSelection) {
                val s = doc.selectionStart
                val e = doc.selectionEnd
                if (e > s) {
                    val x1 = left + (s.toDouble() / seq.length * span).roundToInt()
                    val x2 = left + (e.toDouble() / seq.length * span).roundToInt()
                    g2.color = Palette.translucent(Palette.ACCENT, 0x88)
                    g2.stroke = BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.drawLine(x1, axisY - 8, maxOf(x1 + 2, x2), axisY - 8)
                }
            }

            if (!renderingDynamicOverlay) {
                g2.stroke = BasicStroke(1f)
                g2.font = subtitleFont
                val tickStep = tickStep(seq.length)
                var tick = 0
                while (tick <= seq.length) {
                    val x = left + (tick.toDouble() / seq.length * span).roundToInt()
                    g2.color = Palette.MAP_GUIDE
                    g2.drawLine(x, axisY + 6, x, axisY + 12)
                    g2.color = Palette.MUTED
                    drawStringCentered(g2, formatTick(tick), x, axisY + 26)
                    tick += tickStep
                }
            }

            visibleFeatures().forEachIndexed { index, f ->
                val lane = laneOf[f] ?: 0
                val x1 = left + (f.start.toDouble() / seq.length * span).roundToInt()
                val x2 = left + (f.end.toDouble() / seq.length * span).roundToInt()
                val y = axisY - 24 - lane * laneH
                val w = maxOf(4, x2 - x1)
                val color = featureColor(f, index)
                if (!renderingDynamicOverlay) {
                    g2.color = Palette.FEATURE_OUTLINE
                    g2.fillRoundRect(x1 - 1, y - 1, w + 2, 14, 7, 7)
                    g2.color = Palette.translucent(color, 0xA8)
                    g2.fillRoundRect(x1, y, w, 12, 6, 6)
                    g2.color = color
                    g2.drawRoundRect(x1, y, w, 12, 6, 6)
                    drawLinearArrowHead(g2, x1, y, w, f.strand)
                }
            }

            if (renderingDynamicOverlay) {
                visibleFeatures().forEach { feature ->
                    if (!isFeatureHighlighted(feature)) return@forEach
                    val lane = laneOf[feature] ?: 0
                    val x1 = left + (feature.start.toDouble() / seq.length * span).roundToInt()
                    val x2 = left + (feature.end.toDouble() / seq.length * span).roundToInt()
                    val y = axisY - 24 - lane * laneH
                    val w = maxOf(4, x2 - x1)
                    g2.color = Palette.ACCENT
                    g2.fillRoundRect(x1 - 2, y - 2, w + 4, 16, 8, 8)
                    g2.color = Palette.translucent(Palette.ACCENT, 0xD0)
                    g2.fillRoundRect(x1, y, w, 12, 6, 6)
                    g2.color = Palette.ACCENT
                    g2.drawRoundRect(x1, y, w, 12, 6, 6)
                    drawLinearArrowHead(g2, x1, y, w, feature.strand)
                }
            }

            if (!renderingStaticLayer && showFeatureLabels.isSelected) {
                drawLinearInlineLabels(g2, labelLayout.inline, axisY, laneH, labelRowHeight, viewport)
                drawLinearFeatureLabels(g2, labelLayout.callouts, labelLayout.calloutRows, axisY, laneH, laneCount, labelRowHeight, viewport)
            }

            if (!renderingDynamicOverlay && showRestrictionSites.isSelected && doc.cutSites.isNotEmpty()) {
                g2.font = labelFont
                val fm = g2.fontMetrics
                val laneOccupied = mutableListOf(mutableListOf<IntRange>())
                for ((enzyme, _, topCut) in doc.cutSites) {
                    val x = left + (topCut.toDouble() / seq.length * span).roundToInt()
                    g2.color = Palette.CUT_MARK
                    g2.drawLine(x, axisY - 8, x, axisY + 8)
                    val label = enzyme.name
                    val labelWidth = fm.stringWidth(label)
                    val interval = (x - 2)..(x + labelWidth + 2)
                    var lane = 0
                    while (lane < laneOccupied.size && laneOccupied[lane].any { rangesOverlap(it, interval) }) lane++
                    if (lane >= laneOccupied.size) laneOccupied.add(mutableListOf())
                    laneOccupied[lane].add(interval)
                    val baseline = axisY + 44 + lane * (fm.height + 2)
                    val bounds = textBounds(fm, label, x + 2, baseline)
                    drawLabelBox(g2, label, x + 2, baseline, bounds, Palette.CUT_MARK)
                    addPositionHit(bounds, topCut)
                }
            }

            if (!renderingDynamicOverlay) {
                if (mapTitleVisible()) {
                    g2.color = Palette.TEXT
                    g2.font = titleFont
                    drawStringCentered(g2, mapTitle(), logicalWidth / 2, 26)
                }
                if (mapMetadataVisible()) {
                    g2.font = subtitleFont
                    g2.color = Palette.MUTED
                    drawStringCentered(g2, "${seq.length} bp ${seq.kind.name.lowercase()} linear", logicalWidth / 2, 44)
                    drawStringCentered(g2, "GC ${"%.1f".format(SeqOps.gcContent(seq))}% · ${seq.features.size} features · ${doc.cutSites.size} sites", logicalWidth / 2, 60)
                }
                if (mapFeatureKeyVisible()) paintFeatureLegend(g2, seq)
            }
        }

        // ---------------------------------------------------------------- helpers

        private fun paintFeatureLegend(g2: Graphics2D, seq: Seq) {
            val features = visibleFeatures()
            if (features.isEmpty()) return
            g2.font = labelFont
            val fm = g2.fontMetrics
            val legendX = 8
            var legendY = logicalHeight - 8
            for (f in features.reversed()) {
                val color = featureColor(f, seq.features.indexOf(f))
                val label = featureLabel(f)
                val boxSize = 8
                legendY -= fm.height + 2
                g2.color = Palette.FEATURE_OUTLINE
                g2.fillRoundRect(legendX - 1, legendY - boxSize + 1, boxSize + 2, boxSize + 2, 3, 3)
                g2.color = color
                g2.fillRoundRect(legendX, legendY - boxSize + 2, boxSize, boxSize, 3, 3)
                g2.color = Palette.TEXT
                g2.drawString(label, legendX + boxSize + 4, legendY)
                addFeatureHit(
                    f,
                    Rectangle(legendX - 2, legendY - fm.ascent - 2, boxSize + 6 + fm.stringWidth(label), fm.height + 4),
                    priority = 1,
                )
            }
        }

        private fun featureLabel(feature: Feature): String = FeatureLabelOptions.text(feature)

        private fun isFeatureHighlighted(feature: Feature): Boolean =
            doc.hasSelection && feature.start < doc.selectionEnd && feature.end > doc.selectionStart

        private fun featureDisplayColor(feature: Feature, index: Int): Color =
            if (isFeatureHighlighted(feature)) Palette.ACCENT else featureColor(feature, index)

        private fun linearLabelInputs(
            fm: FontMetrics,
            left: Int,
            right: Int,
        ): Pair<List<LinearLabel>, List<LinearLabel>> {
            val seq = doc.seq
            val span = (right - left).coerceAtLeast(1)
            val inlineLabels = ArrayList<LinearLabel>()
            val calloutLabels = ArrayList<LinearLabel>()
            visibleFeatures().forEachIndexed { index, feature ->
                val x1 = left + (feature.start.toDouble() / seq.length * span).roundToInt()
                val x2 = left + (feature.end.toDouble() / seq.length * span).roundToInt()
                val featureWidth = maxOf(4, x2 - x1)
                val text = featureLabel(feature)
                val lane = laneOf[feature] ?: 0
                val anchorX = x1 + featureWidth / 2
                if (featureWidth > fm.stringWidth(text) + 8) {
                    val centeredX = x1 + ((featureWidth - fm.stringWidth(text)) / 2).coerceAtLeast(0)
                    inlineLabels += LinearLabel(text, anchorX, lane, index, feature, inlineX = centeredX)
                } else {
                    calloutLabels += LinearLabel(text, anchorX, lane, index, feature)
                }
            }
            return inlineLabels to calloutLabels
        }

        private fun linearCalloutBandTop(): Int = when {
            mapMetadataVisible() -> 76
            mapTitleVisible() -> 40
            else -> 12
        }

        /** Places wide labels inline and narrow labels in two ordered rails. */
        private fun placeLinearLabels(
            fm: FontMetrics,
            inlineLabels: List<LinearLabel>,
            calloutLabels: List<LinearLabel>,
            left: Int,
            right: Int,
            sideMidpoint: Int,
        ): LinearLabelLayout {
            val inlineOccupiedByLane = HashMap<Int, MutableList<IntRange>>()
            val placedInline = ArrayList<PlacedLinearLabel>(inlineLabels.size)
            val placedCallouts = ArrayList<PlacedLinearLabel>(calloutLabels.size)
            val fallbackCallouts = ArrayList<LinearLabel>()
            val safeLeft = (left + 6).coerceAtMost(right)
            val safeRight = (right - 6).coerceAtLeast(safeLeft)
            val midpoint = (safeLeft + safeRight) / 2
            val columnGap = 18
            val leftColumnRight = (midpoint - columnGap / 2).coerceAtLeast(safeLeft)
            val rightColumnLeft = (midpoint + (columnGap + 1) / 2).coerceAtMost(safeRight)
            val leftColumnWidth = (leftColumnRight - safeLeft).coerceAtLeast(16)
            val rightColumnWidth = (safeRight - rightColumnLeft).coerceAtLeast(16)
            val padding = 6 + zoomLabelPadding()
            for (original in inlineLabels.sortedWith(compareBy({ it.lane }, { it.anchorX }))) {
                val text = original.text
                val label = original.copy(text = text)
                val textWidth = fm.stringWidth(text)
                val x = label.inlineX ?: label.anchorX
                val occupied = inlineOccupiedByLane.getOrPut(label.lane) { ArrayList() }
                val interval = (x - padding)..(x + textWidth + padding)
                if (occupied.none { rangesOverlap(it, interval) }) {
                    occupied += interval
                    placedInline += PlacedLinearLabel(label, x, 0)
                } else {
                    fallbackCallouts += label.copy(inlineX = null)
                }
            }
            val allCallouts = (calloutLabels + fallbackCallouts).sortedWith(
                compareBy({ it.anchorX }, { it.lane }, { it.colorIndex }),
            )
            val leftCallouts = allCallouts.filter { it.anchorX < sideMidpoint }
            val rightCallouts = allCallouts.filter { it.anchorX >= sideMidpoint }
            fun placeColumn(
                labels: List<LinearLabel>,
                side: LinearCalloutSide,
                columnWidth: Int,
            ) {
                labels.forEachIndexed { row, original ->
                    val text = fitText(fm, original.text, columnWidth)
                    val label = original.copy(text = text)
                    val textWidth = fm.stringWidth(text)
                    val x = if (side == LinearCalloutSide.LEFT) {
                        safeLeft
                    } else {
                        (safeRight - textWidth).coerceAtLeast(safeLeft)
                    }
                    placedCallouts += PlacedLinearLabel(label, x, row, side)
                }
            }
            placeColumn(leftCallouts, LinearCalloutSide.LEFT, leftColumnWidth)
            placeColumn(rightCallouts, LinearCalloutSide.RIGHT, rightColumnWidth)
            return LinearLabelLayout(
                placedInline,
                placedCallouts,
                maxOf(leftCallouts.size, rightCallouts.size),
            )
        }

        @Suppress("SameParameterValue")
        private fun drawLinearInlineLabels(
            g2: Graphics2D,
            labels: List<PlacedLinearLabel>,
            axisY: Int,
            laneHeight: Int,
            rowHeight: Int,
            viewport: Rectangle,
        ) {
            g2.font = labelFont
            val fm = g2.fontMetrics
            for (placed in labels) {
                val label = placed.label
                val x = placed.x
                val baseline = linearInlineLabelBaseline(axisY, laneHeight, rowHeight, placed)
                val bounds = textBounds(fm, label.text, x, baseline)
                drawFeatureLabel(
                    g2,
                    label.feature,
                    label.text,
                    x,
                    baseline,
                    bounds,
                    if (isFeatureHighlighted(label.feature)) Palette.ACCENT else null,
                    edgeFadeAlpha(bounds, viewport),
                    animate = false,
                )
            }
        }

        @Suppress("SameParameterValue")
        private fun drawLinearFeatureLabels(
            g2: Graphics2D,
            labels: List<PlacedLinearLabel>,
            calloutRows: Int,
            axisY: Int,
            laneHeight: Int,
            laneCount: Int,
            rowHeight: Int,
            viewport: Rectangle,
        ) {
            g2.font = labelFont
            val fm = g2.fontMetrics
            for (placed in labels) {
                val label = placed.label
                val x = placed.x
                val baseline = linearCalloutLabelBaseline(
                    axisY,
                    laneHeight,
                    laneCount,
                    rowHeight,
                    calloutRows,
                    viewport,
                    fm,
                    placed,
                )
                val bounds = textBounds(fm, label.text, x, baseline)
                val featureY = axisY - 18 - label.lane * laneHeight
                val side = labelSide(placed)
                val labelEdgeX = if (side == LinearCalloutSide.LEFT) bounds.x + bounds.width else bounds.x
                drawFeatureLabel(
                    g2,
                    label.feature,
                    label.text,
                    x,
                    baseline,
                    bounds,
                    featureDisplayColor(label.feature, label.colorIndex),
                    edgeFadeAlpha(bounds, viewport),
                    label.anchorX,
                    featureY,
                    labelEdgeX,
                    bounds.y + bounds.height + 8,
                    color = featureDisplayColor(label.feature, label.colorIndex),
                )
            }
        }

        private fun labelSide(label: PlacedLinearLabel): LinearCalloutSide =
            label.side ?: if (label.label.anchorX < logicalWidth / 2) {
                LinearCalloutSide.LEFT
            } else {
                LinearCalloutSide.RIGHT
            }

        private fun linearInlineLabelBaseline(
            axisY: Int,
            laneHeight: Int,
            rowHeight: Int,
            label: PlacedLinearLabel,
        ): Int = axisY - 26 - label.label.lane * laneHeight - label.row * rowHeight

        private fun linearCalloutLabelBaseline(
            axisY: Int,
            laneHeight: Int,
            laneCount: Int,
            rowHeight: Int,
            calloutRows: Int,
            viewport: Rectangle,
            fm: FontMetrics,
            label: PlacedLinearLabel,
        ): Int {
            if (zoomFactor > 1.0 && !renderingExport) {
                val viewportBaseline = (viewport.y + fm.ascent + 8).coerceAtLeast(fm.ascent + 8)
                return viewportBaseline + label.row * rowHeight
            }
            val featureTop = axisY - 24 - (laneCount - 1).coerceAtLeast(0) * laneHeight
            val lastBaseline = featureTop - 8 - fm.descent
            return lastBaseline - (calloutRows - 1 - label.row) * rowHeight
        }

        private fun rangesOverlap(first: IntRange, second: IntRange): Boolean =
            first.first <= second.last && second.first <= first.last

        /** Adds a small amount of displayed-space breathing room at high zoom. */
        private fun zoomLabelPadding(): Int =
            ((zoomFactor - 1.0) * 2.0).roundToInt().coerceIn(0, 12)

        private fun fitText(fm: FontMetrics, text: String, maxWidth: Int): String {
            if (fm.stringWidth(text) <= maxWidth) return text
            val ellipsis = "…"
            var end = text.length
            while (end > 0 && fm.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) end--
            return if (end == 0) ellipsis else text.substring(0, end) + ellipsis
        }

        private fun textBounds(
            fm: FontMetrics,
            text: String,
            x: Int,
            baseline: Int,
        ): Rectangle = Rectangle(x - 3, baseline - fm.ascent - 2, fm.stringWidth(text) + 6, fm.height + 4)

        private fun paddedBoundsInsideCanvas(bounds: Rectangle): Boolean =
            bounds.x >= 3 && bounds.y >= 3 && bounds.x + bounds.width + 3 <= logicalWidth && bounds.y + bounds.height + 3 <= logicalHeight

        private fun drawFeatureLabel(
            g2: Graphics2D,
            feature: Feature,
            text: String,
            targetX: Int,
            targetBaseline: Int,
            targetBounds: Rectangle,
            stripe: Color?,
            alpha: Float,
            leaderStartX: Int? = null,
            leaderStartY: Int? = null,
            leaderEndX: Int? = null,
            leaderEndY: Int? = null,
            animate: Boolean = true,
            color: Color? = null,
            leaderGraphics: Graphics2D? = null,
        ) {
            val fm = g2.getFontMetrics(labelFont)
            val key = featureLabelKey(feature, text)
            val targetAlpha = alpha.coerceIn(0f, 1f)
            val animateNow = animate && shouldAnimateLabels()
            val visual = labelVisuals.getOrPut(key) {
                LabelVisualState(
                    targetX.toDouble(),
                    targetBaseline.toDouble(),
                    if (animateNow) 0f else targetAlpha,
                    targetX,
                    targetBaseline,
                    targetAlpha,
                    labelPaintGeneration,
                )
            }
            visual.targetX = targetX
            visual.targetBaseline = targetBaseline
            visual.targetAlpha = targetAlpha
            visual.lastSeen = labelPaintGeneration
            if (!animateNow) {
                visual.x = targetX.toDouble()
                visual.baseline = targetBaseline.toDouble()
                visual.alpha = targetAlpha
            } else if (abs(visual.x - targetX) > 0.5 || abs(visual.baseline - targetBaseline) > 0.5 || abs(visual.alpha - targetAlpha) > 0.02f) {
                animationTimer.start()
            }

            val drawX = visual.x.roundToInt()
            val drawBaseline = visual.baseline.roundToInt()
            val drawBounds = textBounds(fm, text, drawX, drawBaseline)
            val drawAlpha = visual.alpha.coerceIn(0f, 1f)
            addFeatureVisualBounds(feature, drawBounds)
            addFeatureAlpha(feature, drawAlpha)
            if (color != null) addFeatureStripeColor(feature, color)
            if (drawAlpha <= 0.02f) return

            if (leaderStartX != null && leaderStartY != null && leaderEndX != null && leaderEndY != null) {
                val currentEndX = when {
                    leaderEndX <= targetBounds.x -> drawBounds.x
                    leaderEndX >= targetBounds.x + targetBounds.width -> drawBounds.x + drawBounds.width
                    else -> drawBounds.x + drawBounds.width / 2
                }
                val currentEndY = when {
                    leaderEndY <= targetBounds.y -> drawBounds.y
                    leaderEndY >= targetBounds.y + targetBounds.height -> drawBounds.y + drawBounds.height
                    else -> drawBounds.y + drawBounds.height / 2
                }
                val line = leaderGraphics ?: g2
                if (leaderGraphics == null) {
                    line.color = Palette.MAP_GUIDE
                    line.stroke = BasicStroke(1f)
                }
                withAlpha(line, drawAlpha) {
                    line.drawLine(leaderStartX, leaderStartY, currentEndX, currentEndY)
                }
            }
            drawLabelBox(g2, text, drawX, drawBaseline, drawBounds, stripe, drawAlpha)
            if (drawAlpha >= 0.18f) addFeatureHit(feature, drawBounds)
        }

        private fun featureLabelKey(feature: Feature, text: String): FeatureLabelKey =
            FeatureLabelKey(text, feature.type, feature.start, feature.end, feature.strand)

        private fun addFeatureAlpha(feature: Feature, alpha: Float) {
            featureLabelAlphas.putIfAbsent(featureLabel(feature), alpha)
            if (feature.name.isNotBlank()) featureLabelAlphas.putIfAbsent(feature.name, alpha)
        }

        private fun addFeatureStripeColor(feature: Feature, color: Color) {
            featureLabelStripeColors[featureLabel(feature)] = color
            if (feature.name.isNotBlank()) featureLabelStripeColors[feature.name] = color
        }

        private fun addFeatureVisualBounds(feature: Feature, bounds: Rectangle) {
            val screenBounds = screenRect(Rectangle(bounds.x - 3, bounds.y - 3, bounds.width + 6, bounds.height + 6))
            featureLabelVisualBounds.putIfAbsent(featureLabel(feature), screenBounds)
            if (feature.name.isNotBlank()) featureLabelVisualBounds.putIfAbsent(feature.name, screenBounds)
        }

        private fun drawLabelBox(
            g2: Graphics2D,
            text: String,
            x: Int,
            baseline: Int,
            bounds: Rectangle,
            stripe: Color? = null,
            alpha: Float = 1f,
        ) {
            val labelGraphics = g2.create() as Graphics2D
            try {
                // Labels are drawn after selection and feature strokes. Keep
                // their border independent from those preceding graphics.
                labelGraphics.stroke = BasicStroke(1f)
                withAlpha(labelGraphics, alpha) {
                    // Theme label colors retain alpha for overlays. Use an opaque
                    // fill here so inline labels do not change over colored arcs.
                    labelGraphics.color = opaque(Palette.MAP_LABEL_BACKGROUND)
                    labelGraphics.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, 5, 5)
                    if (stripe != null) {
                        labelGraphics.color = stripe
                        labelGraphics.fillRoundRect(bounds.x, bounds.y, 4, bounds.height, 5, 5)
                    }
                    labelGraphics.color = opaque(Palette.MAP_LABEL_BORDER)
                    labelGraphics.drawRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, 5, 5)
                    labelGraphics.color = Palette.TEXT
                    labelGraphics.font = labelFont
                    labelGraphics.drawString(text, x, baseline)
                }
            } finally {
                labelGraphics.dispose()
            }
        }

        private fun opaque(color: Color): Color = Color(color.red, color.green, color.blue)

        private inline fun withAlpha(g2: Graphics2D, alpha: Float, draw: () -> Unit) {
            val previous = g2.composite
            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
            try {
                draw()
            } finally {
                g2.composite = previous
            }
        }

        private fun formatTick(tick: Int): String =
            if (tick >= 1000 && tick % 1000 == 0) "${tick / 1000} kb" else tick.toString()

        private fun tickStep(length: Int): Int {
            val rough = length / 8.0
            val magnitude = 10.0.pow(floor(log10(rough.coerceAtLeast(1.0))))
            val step = (ceil(rough / magnitude) * magnitude).toInt()
            return step.coerceAtLeast(1)
        }

        /** Radians for a position, measured clockwise from twelve o'clock. */
        private fun angleOf(position: Int): Double =
            PI / 2 - rotationRadians - position.toDouble() / doc.seq.length * 2 * PI

        private fun circularPosition(dx: Double, dy: Double): Int {
            val turn = 2 * PI
            val angle = (PI / 2 - rotationRadians - atan2(dy, dx) + 2 * turn) % turn
            return (angle / turn * doc.seq.length).roundToInt().coerceIn(0, doc.seq.length - 1)
        }

        private fun pointX(angle: Double, radius: Int) = centerX + (cos(angle) * radius).roundToInt()
        private fun pointY(angle: Double, radius: Int) = centerY - (sin(angle) * radius).roundToInt()

        private fun drawArrowHead(g2: Graphics2D, angle: Double, ring: Int, strand: Strand) {
            val tipOffset = if (strand == Strand.FORWARD) -0.035 else 0.035
            val tip = angle + tipOffset
            val xs = intArrayOf(pointX(tip, ring), pointX(angle, ring - 9), pointX(angle, ring + 9))
            val ys = intArrayOf(pointY(tip, ring), pointY(angle, ring - 9), pointY(angle, ring + 9))
            g2.fillPolygon(xs, ys, 3)
        }

        private fun drawLinearArrowHead(g2: Graphics2D, x: Int, y: Int, width: Int, strand: Strand) {
            if (width < 8) return
            if (strand == Strand.FORWARD) {
                g2.fillPolygon(
                    intArrayOf(x + width, x + width, x + width + 5),
                    intArrayOf(y - 1, y + 13, y + 6),
                    3,
                )
            } else if (strand == Strand.REVERSE) {
                g2.fillPolygon(
                    intArrayOf(x, x, x - 5),
                    intArrayOf(y - 1, y + 13, y + 6),
                    3,
                )
            }
        }

        private fun drawCentered(g2: Graphics2D, text: String, angle: Double, radius: Int) {
            drawStringCentered(g2, text, pointX(angle, radius), pointY(angle, radius) + 4)
        }

        /** Labels outside the circle are pushed left or right so they never overlap it. */
        private fun drawRadialLabel(g2: Graphics2D, text: String, angle: Double, radius: Int): Rectangle {
            val x = pointX(angle, radius)
            val y = pointY(angle, radius) + 4
            val fm = g2.fontMetrics
            val onLeft = cos(angle) < 0
            val textX = if (onLeft) x - fm.stringWidth(text) else x
            val bounds = textBounds(fm, text, textX, y)
            drawLabelBox(g2, text, textX, y, bounds, Palette.CUT_MARK)
            return bounds
        }

        private fun addFeatureHit(feature: Feature, bounds: Rectangle, priority: Int = 0) {
            val padded = screenRect(Rectangle(bounds.x - 3, bounds.y - 3, bounds.width + 6, bounds.height + 6))
            labelHitRegions += LabelHitRegion(padded, feature.start, feature.end, feature, priority)
            featureLabelHitRegions.putIfAbsent(featureLabel(feature), padded)
            if (feature.name.isNotBlank()) featureLabelHitRegions.putIfAbsent(feature.name, padded)
        }

        private fun addPositionHit(bounds: Rectangle, position: Int) {
            val padded = screenRect(Rectangle(bounds.x - 3, bounds.y - 3, bounds.width + 6, bounds.height + 6))
            labelHitRegions += LabelHitRegion(padded, position, position + 1)
        }

        fun featureLabelHitCenterForTest(name: String): Pair<Int, Int>? {
            val bounds = featureLabelHitRegions[name] ?: return null
            return bounds.x + bounds.width / 2 to bounds.y + bounds.height / 2
        }

        fun featureArcHitCenterForTest(name: String): Pair<Int, Int>? {
            val hit = arcHitRegions.firstOrNull { featureLabel(it.feature) == name || it.feature.name == name } ?: return null
            val sampleCount = minOf(hit.feature.length.coerceAtLeast(1), 64)
            val candidates = (0 until sampleCount).map { index ->
                val offset = ((index + 0.5) * hit.feature.length / sampleCount)
                    .toInt()
                    .coerceAtMost(hit.feature.length - 1)
                val angle = angleOf((hit.feature.start + offset) % doc.seq.length)
                logicalToScreen(pointX(angle, hit.ring), pointY(angle, hit.ring))
            }.distinct()
            return candidates.firstOrNull { point ->
                labelHitRegions.none { it.feature != null && it.priority == 0 && it.bounds.contains(point.first, point.second) }
            } ?: candidates.first()
        }

        fun featureLabelBoundsForTest(): List<Rectangle> =
            featureLabelVisualBounds.values.map { Rectangle(it) }

        fun featureLabelBoundsForTest(name: String): Rectangle? =
            featureLabelVisualBounds[name]?.let { Rectangle(it) }

        fun featureLabelAlphasForTest(): Map<String, Float> =
            featureLabelAlphas.toMap()

        fun featureLabelStripeColorsForTest(): Map<String, Color> =
            featureLabelStripeColors.toMap()

        private fun drawStringCentered(g2: Graphics2D, text: String, x: Int, y: Int) {
            g2.drawString(text, x - g2.fontMetrics.stringWidth(text) / 2, y)
        }

        /**
         * Sequence position under the pointer, or null when the sequence is
         * empty or the point lies outside the map (the ring on circular maps).
         */
        private fun positionAt(e: MouseEvent): Int? {
            val seq = doc.seq
            if (seq.length == 0) return null
            val px = (e.x - canvasOffsetX(width, renderScale)) / renderScale
            val py = (e.y - canvasOffsetY(height, renderScale)) / renderScale
            if (seq.isCircular) {
                val dx = px - centerX
                val dy = centerY - py
                val dist = sqrt(dx * dx + dy * dy)
                val outer = backboneRadius + 18.0
                val inner = (backboneRadius - 24 - laneCount * 15 - 8).coerceAtLeast(0)
                if (dist > outer || dist < inner) return null
                return circularPosition(dx, dy)
            }
            val left = 40
            val span = (logicalWidth - 80).coerceAtLeast(1)
            return (((px - left) / span) * seq.length).roundToInt().coerceIn(0, seq.length - 1)
        }

        /** Maps a click to a feature or base position; clicks outside the map do nothing. */
        private fun handleClick(e: MouseEvent) {
            val seq = doc.seq
            if (seq.length == 0) return
            val labelHit = labelHitRegions
                .filter { it.bounds.contains(e.x, e.y) }
                .minWithOrNull(compareBy({ it.priority }, { it.bounds.width * it.bounds.height }))
            if (labelHit?.feature != null && labelHit.priority == 0) {
                onSelect?.invoke(labelHit.start, labelHit.end.coerceAtMost(seq.length))
                labelHit.feature.let(::focusFeatureInViewport)
                return
            }
            featureArcAt(e.x, e.y)?.let {
                onSelect?.invoke(it.start, it.end)
                return
            }
            labelHit?.let {
                onSelect?.invoke(it.start, it.end.coerceAtMost(seq.length))
                it.feature?.let(::focusFeatureInViewport)
                return
            }
            val position = positionAt(e) ?: return
            val feature = seq.features.firstOrNull { position in it.start until it.end }
            if (feature != null) {
                onSelect?.invoke(feature.start, feature.end)
            } else {
                onSelect?.invoke(position, position + 1)
            }
        }

        private fun focusFeatureInViewport(feature: Feature) {
            if (zoomFactor <= 1.0) return
            val target = if (doc.seq.isCircular) circularFeatureScreenPoint(feature) else linearFeatureScreenPoint(feature)
            scrollViewportTo(target.first, target.second)
        }

        private fun circularFeatureScreenPoint(feature: Feature): Pair<Int, Int> {
            val ring = arcHitRegions.firstOrNull { it.feature == feature }?.ring
                ?: (backboneRadius - 24 - (laneOf[feature] ?: 0) * (exportFeatureLaneSpacing ?: 15))
            val angle = angleOf((feature.start + feature.length / 2).coerceIn(0, doc.seq.length - 1))
            return logicalToScreen(pointX(angle, ring), pointY(angle, ring))
        }

        private fun linearFeatureScreenPoint(feature: Feature): Pair<Int, Int> {
            val left = 40
            val span = (logicalWidth - 80).coerceAtLeast(1)
            val midpoint = (feature.start + feature.length / 2).coerceIn(0, doc.seq.length - 1)
            val x = left + (midpoint.toDouble() / doc.seq.length * span).roundToInt()
            val y = linearAxisY - 18 - (laneOf[feature] ?: 0) * linearLaneHeight
            return logicalToScreen(x, y)
        }

        private fun scrollViewportTo(screenX: Int, screenY: Int) {
            val viewport = mapScrollPane.viewport
            val extent = viewport.extentSize
            if (extent.width <= 0 || extent.height <= 0) return
            val maxX = (mapCanvas.width - extent.width).coerceAtLeast(0)
            val maxY = (mapCanvas.height - extent.height).coerceAtLeast(0)
            animateViewportTo(Point(
                (screenX - extent.width / 2).coerceIn(0, maxX),
                (screenY - extent.height / 2).coerceIn(0, maxY),
            ))
        }

        private fun featureArcAt(x: Int, y: Int): Feature? {
            val seq = doc.seq
            if (!seq.isCircular || arcHitRegions.isEmpty()) return null
            val logicalX = (x - canvasOffsetX(width, renderScale)) / renderScale
            val logicalY = (y - canvasOffsetY(height, renderScale)) / renderScale
            val dx = logicalX - centerX
            val dy = centerY - logicalY
            val dist = sqrt(dx * dx + dy * dy)
            val position = circularPosition(dx, dy)
            return arcHitRegions
                .filter { abs(dist - it.ring) <= 10.0 && containsFeaturePosition(it.feature, position) }
                .minByOrNull { abs(dist - it.ring) }
                ?.feature
        }

        private fun containsFeaturePosition(feature: Feature, position: Int): Boolean =
            if (feature.start <= feature.end) {
                position in feature.start until feature.end
            } else {
                position >= feature.start || position < feature.end
            }

        private fun screenRect(bounds: Rectangle): Rectangle = Rectangle(
            (canvasOffsetX(width, renderScale) + bounds.x * renderScale).roundToInt(),
            (canvasOffsetY(height, renderScale) + bounds.y * renderScale).roundToInt(),
            (bounds.width * renderScale).roundToInt().coerceAtLeast(1),
            (bounds.height * renderScale).roundToInt().coerceAtLeast(1),
        )

        fun backbonePointForTest(position: Int): Pair<Int, Int> {
            require(doc.seq.isCircular && doc.seq.length > 0 && backboneRadius > 0)
            val angle = angleOf(position)
            return logicalToScreen(pointX(angle, backboneRadius), pointY(angle, backboneRadius))
        }

        fun backboneDisplayDiameterForTest(): Double = backboneRadius * 2.0 * renderScale

        private fun logicalToScreen(x: Int, y: Int): Pair<Int, Int> =
            (canvasOffsetX(width, renderScale) + x * renderScale).roundToInt() to
                (canvasOffsetY(height, renderScale) + y * renderScale).roundToInt()
    }
}
