package org.instagene.app.gui.tool.map

import org.instagene.core.sequence.Feature
import java.awt.FontMetrics
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.*

/** Measured logical-space text shared by the canvas and editable exports. */
object CircularMapLayout {
    enum class Kind { ORIGIN, COORDINATE, SITE, TITLE, METADATA, FEATURE, KEY }
    data class FeatureInput(val feature: Feature, val name: String, val lane: Int)
    data class SiteInput(val position: Int, val name: String)
    data class Text(
        val kind: Kind, val text: String, val fullText: String, val x: Int, val baseline: Int,
        val bounds: Rectangle, val metrics: FontMetrics, val feature: Feature? = null,
        val position: Int? = null, val anchor: Point? = null,
    )
    data class Plan(
        val center: Point,
        val radius: Int,
        val mapHeight: Int,
        val keyBounds: Rectangle?,
        val texts: List<Text>,
        /** All measured map content, including the optional feature key. */
        val contentBounds: Rectangle,
        /** Measured content above the feature key, used for fit sizing. */
        val mapContentBounds: Rectangle,
    ) {
        private val textBounds by lazy {
            BoundsIndex(32).apply { texts.forEach { add(it.bounds, it) } }
        }

        internal fun overlapsOtherText(item: Text, bounds: Rectangle): Boolean = textBounds.intersects(bounds, item)
    }

    private class BoundsIndex(private val bandHeight: Int) {
        private data class Entry(val bounds: Rectangle, val text: Text?)

        private val bands = HashMap<Int, MutableList<Entry>>()

        private fun bandsFor(bounds: Rectangle): IntRange =
            Math.floorDiv(bounds.y, bandHeight)..Math.floorDiv(bounds.y + bounds.height - 1, bandHeight)

        fun add(bounds: Rectangle, text: Text? = null) {
            val entry = Entry(bounds, text)
            for (band in bandsFor(bounds)) bands.getOrPut(band) { ArrayList() }.add(entry)
        }

        fun intersects(bounds: Rectangle, except: Text? = null): Boolean {
            for (band in bandsFor(bounds)) {
                val entries = bands[band] ?: continue
                if (entries.any { (except == null || it.text !== except) && it.bounds.intersects(bounds) }) return true
            }
            return false
        }
    }

    private const val MARGIN = 12
    private const val GAP = 8
    const val TOO_SMALL = "Map text does not fit. Choose a larger export size or show fewer labels."

    fun fitText(metrics: FontMetrics, text: String, width: Int): String {
        if (metrics.stringWidth(text) <= width) return text
        require(metrics.stringWidth("...") <= width) { TOO_SMALL }
        var end = text.length
        while (end > 0 && metrics.stringWidth(text.substring(0, end) + "...") > width) {
            end = text.offsetByCodePoints(end, -1)
        }
        return text.substring(0, end) + "..."
    }

    private fun columns(width: Int) = ((width - MARGIN * 2) / 160).coerceIn(1, 3)
    fun keyHeight(count: Int, width: Int, metrics: FontMetrics): Int =
        if (count == 0) 0 else ((count + columns(width) - 1) / columns(width)) * (metrics.height + GAP) + MARGIN * 2

    fun create(
        width: Int, height: Int, frameHeight: Int, length: Int,
        features: List<FeatureInput>, sites: List<SiteInput>, title: String?, metadata: List<String>,
        labels: Boolean, key: Boolean, font: FontMetrics, titleFont: FontMetrics, detailFont: FontMetrics,
        laneSpacing: Int = 15, viewport: Rectangle = Rectangle(0, 0, width, height), crowded: Boolean = features.size > 6,
        compactCaption: Boolean = false,
        allowCaptionOverlap: Boolean = false,
    ): Plan {
        val footer = keyHeight(if (key) features.size else 0, width, font)
        val mapHeight = height - footer
        val center = Point(width / 2, mapHeight / 2)
        // Keep enough room for coordinate and origin labels. Interactive
        // headroom is controlled by the measured frame height and callouts.
        val referencePadding = maxOf(detailFont.stringWidth(formatTick(length)) + 34, detailFont.height + 42)
        // The frame controls the readable ring size; the logical map height is
        // allowed to contract around the measured ring and labels.
        val minimumFrameHeight = 2 * (referencePadding + 16)
        val radius = minOf(width, maxOf(frameHeight, minimumFrameHeight)) / 2 - referencePadding
        require(radius >= 16) { TOO_SMALL }
        val canvas = Rectangle(4, 4, width - 8, mapHeight - 8)
        val placed = ArrayList<Text>()
        val occupied = BoundsIndex(font.height + GAP * 2 + 4)
        fun point(position: Int, ring: Int): Point {
            val angle = PI / 2 - position.toDouble() / length.coerceAtLeast(1) * PI * 2
            return Point(center.x + (cos(angle) * ring).roundToInt(), center.y - (sin(angle) * ring).roundToInt())
        }
        fun text(kind: Kind, value: String, full: String, x: Int, y: Int, fm: FontMetrics = font,
                 feature: Feature? = null, position: Int? = null, anchor: Point? = null): Text =
            Text(kind, value, full, x, y, Rectangle(x - 3, y - fm.ascent - 2, fm.stringWidth(value) + 6, fm.height + 4), fm, feature, position, anchor)
        fun free(bounds: Rectangle): Boolean = canvas.contains(bounds) && !occupied.intersects(bounds)
        fun add(item: Text) {
            placed += item
            occupied.add(Rectangle(item.bounds).apply { grow(GAP, GAP) })
        }
        fun outside(bounds: Rectangle): Boolean {
            val nearestX = center.x.coerceIn(bounds.x, bounds.x + bounds.width)
            val nearestY = center.y.coerceIn(bounds.y, bounds.y + bounds.height)
            return hypot((nearestX - center.x).toDouble(), (nearestY - center.y).toDouble()) >= radius + 9
        }
        fun radial(kind: Kind, value: String, position: Int, fm: FontMetrics): Text {
            val angle = PI / 2 - position.toDouble() / length.coerceAtLeast(1) * PI * 2
            val anchor = point(position, radius + if (kind == Kind.ORIGIN) 30 else 20)
            val x = when { cos(angle) > 0.25 -> anchor.x + 4; cos(angle) < -0.25 -> anchor.x - fm.stringWidth(value) - 4; else -> anchor.x - fm.stringWidth(value) / 2 }
            val y = when { sin(angle) > 0.25 -> anchor.y - fm.descent - 4; sin(angle) < -0.25 -> anchor.y + fm.ascent + 4; else -> anchor.y + (fm.ascent - fm.descent) / 2 }
            return text(kind, value, value, x, y, fm, position = position)
        }

        // The caption is a reserved block, not merely text painted under callouts.
        val captionWidth = minOf(width - 32, maxOf(radius + radius / 2, 140),
            if (compactCaption) 80 else width)
        val captionLines = ArrayList<Pair<String, FontMetrics>>()
        title?.let { captionLines += fitText(titleFont, it, captionWidth) to titleFont }
        metadata.forEach { line ->
            var current = ""
            for (word in line.split(' ')) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (current.isNotEmpty() && detailFont.stringWidth(candidate) > captionWidth) {
                    captionLines += current to detailFont
                    current = word
                } else current = candidate
            }
            if (current.isNotEmpty()) captionLines += fitText(detailFont, current, captionWidth) to detailFont
        }
        var captionY = center.y - captionLines.sumOf { it.second.height + 6 } / 2
        captionLines.forEachIndexed { index, (value, fm) ->
            val kind = if (title != null && index == 0) Kind.TITLE else Kind.METADATA
            val item = text(kind, value, if (kind == Kind.TITLE) title!! else value,
                center.x - fm.stringWidth(value) / 2, captionY + fm.ascent, fm)
            require(canvas.contains(item.bounds)) { TOO_SMALL }
            // Caption lines belong to one block; their padded exclusion zones can touch.
            add(item)
            captionY += fm.height + 6
        }

        if (length > 0) {
            val origin = radial(Kind.ORIGIN, "1", 0, detailFont)
            // At very small interactive sizes the optional origin label can
            // be clipped by the centered caption. Keep the map usable and let
            // the measured ring/callouts determine the canvas instead of
            // rejecting the entire layout; normal and export-sized maps still
            // retain the origin label.
            if (free(origin.bounds) && outside(origin.bounds)) add(origin)
        }
        val columnWidth = minOf(width / 2 - MARGIN * 2, viewport.width / 2 - MARGIN * 2)
            .coerceAtLeast(font.stringWidth("...") + 6)
        val step = font.height + GAP * 2 + 4
        val denseZoomRails = compactCaption && features.size > 100
        fun placeCallout(kind: Kind, full: String, left: Boolean, preferredY: Int, anchor: Point,
                         feature: Feature? = null, position: Int? = null, exterior: Boolean = false): Text {
            val rail = if (exterior) Rectangle(0, 0, width, mapHeight) else viewport
            val availableWidth = if (exterior) width / 2 - MARGIN * 2 else columnWidth
            val minimum = font.stringWidth("...")
            val widths = listOf(availableWidth - 6, (availableWidth - 6 + minimum) / 2, minimum).distinct()
            val firstRow = MARGIN + font.ascent
            val lastRow = mapHeight - MARGIN - font.descent
            val measured = widths.map { budget ->
                val value = fitText(font, full, budget)
                val textWidth = font.stringWidth(value)
                val desiredX = if (left) rail.x + MARGIN else rail.x + rail.width - MARGIN - textWidth
                val x = desiredX.coerceIn(MARGIN, (width - MARGIN - textWidth).coerceAtLeast(MARGIN))
                text(kind, value, full, x, 0, feature = feature, position = position, anchor = anchor)
            }
            val bounds = Rectangle()
            fun atRow(item: Text, y: Int): Text? {
                bounds.setBounds(item.bounds.x, item.bounds.y + y, item.bounds.width, item.bounds.height)
                val available = if (allowCaptionOverlap || denseZoomRails) {
                    // In a zoomed slice the centered caption is not part of
                    // the callout rail. Allow a rail row through it while
                    // retaining collision checks against every other label.
                    canvas.contains(bounds) && placed.none { existing ->
                        existing.kind != Kind.TITLE && existing.kind != Kind.METADATA &&
                                Rectangle(existing.bounds).apply { grow(GAP, GAP) }.intersects(bounds)
                    }
                } else free(bounds)
                return if (available && (!exterior || outside(bounds))) {
                    item.copy(baseline = y, bounds = Rectangle(bounds))
                } else null
            }
            // At fit/export, move to a free row before shortening further. In a
            // zoomed viewport, keep nearby labels visible by shortening first.
            if (!exterior && compactCaption) {
                for (y in nearestRows(firstRow, lastRow, step, preferredY)) {
                    for (item in measured) atRow(item, y)?.let { return it }
                }
            } else {
                for (item in measured) {
                    for (y in nearestRows(firstRow, lastRow, step, preferredY)) atRow(item, y)?.let { return it }
                }
            }
            throw IllegalArgumentException(TOO_SMALL)
        }

        // Biological site labels have priority over optional coordinate labels.
        sites.sortedBy { point(it.position, radius).y }.forEach { site ->
            val anchor = point(site.position, radius + 8)
            val direct = radial(Kind.SITE, fitText(font, site.name, width / 2 - MARGIN * 2 - 6), site.position, font)
                .copy(fullText = site.name, anchor = anchor)
            val item = if (free(direct.bounds) && outside(direct.bounds)) direct else
                placeCallout(Kind.SITE, site.name, anchor.x < center.x, anchor.y, anchor, position = site.position, exterior = true)
            add(item)
        }
        var tick = tickStep(length)
        while (tick < length) {
            val item = radial(Kind.COORDINATE, formatTick(tick), tick, detailFont)
            if (free(item.bounds) && outside(item.bounds)) add(item)
            tick += tickStep(length)
        }

        if (labels) {
            val callouts = ArrayList<Pair<FeatureInput, Point>>()
            features.forEach { input ->
                val midpoint = (input.feature.start + input.feature.end) / 2
                val ring = radius - 24 - input.lane * laneSpacing
                val anchor = point(midpoint, ring)
                if (!crowded) {
                    val arcLength = ring * input.feature.length.toDouble() / length.coerceAtLeast(1) * PI * 2
                    val textWidth = font.stringWidth(input.name)
                    if (arcLength > textWidth + 10) {
                        val inlinePoint = point(midpoint, ring - 20)
                        val item = text(Kind.FEATURE, input.name, input.name, inlinePoint.x - textWidth / 2,
                            inlinePoint.y + font.ascent / 2, feature = input.feature)
                        if (free(item.bounds)) {
                            add(item)
                            return@forEach
                        }
                    }
                }
                callouts += input to anchor
            }
            callouts.groupBy { it.second.x < center.x }.forEach { (left, side) ->
                val sorted = side.sortedBy { it.second.y }
                val metrics = CircularLabelMetrics(font.height, font.ascent, font.descent)
                val preferred = if (denseZoomRails) {
                    CircularLabelLayout.baselines(sorted.size, metrics, 0, mapHeight, mapHeight, 0)
                } else if (viewport.width < width || viewport.y > 0) {
                    // A zoomed viewport may be shorter than the rail. Use the
                    // existing viewport-aware packing so labels reflow inside
                    // the visible slice without running off the canvas when
                    // the slice is near its bottom edge.
                    CircularLabelLayout.baselines(
                        sorted.size, metrics, viewport.y,
                        minOf(viewport.height, mapHeight), mapHeight, 0
                    )
                } else CircularLabelLayout.anchoredBaselines(
                    sorted.map { it.second.y }, metrics, mapHeight, 0,
                )
                sorted.forEachIndexed { index, (input, anchor) ->
                    add(placeCallout(Kind.FEATURE, input.name, left, preferred[index], anchor, feature = input.feature))
                }
            }
        }

        val keyBounds = if (footer > 0) Rectangle(0, mapHeight, width, footer) else null
        if (keyBounds != null) {
            val columns = columns(width)
            val cellWidth = (width - MARGIN * 2) / columns
            features.forEachIndexed { index, input ->
                val x = MARGIN + index % columns * cellWidth + 16
                val y = mapHeight + MARGIN + font.ascent + index / columns * (font.height + GAP)
                val item = text(Kind.KEY, fitText(font, input.name, cellWidth - 28), input.name, x, y, feature = input.feature)
                require(keyBounds.contains(item.bounds)) { TOO_SMALL }
                placed += item
            }
        }
        val ringBounds = Rectangle(center.x - radius - 6, center.y - radius - 6, radius * 2 + 12, radius * 2 + 12)
        require(canvas.contains(ringBounds)) { TOO_SMALL }
        val mapBounds = Rectangle(ringBounds)
        placed.filter { it.kind != Kind.KEY }.forEach { mapBounds.add(it.bounds) }
        val allBounds = Rectangle(mapBounds)
        keyBounds?.let { allBounds.add(it) }
        return Plan(center, radius, mapHeight, keyBounds, placed, allBounds, mapBounds)
    }

    /** Walk outward from the preferred baseline, taking the earlier row on ties. */
    private fun nearestRows(first: Int, last: Int, step: Int, preferred: Int): Sequence<Int> = sequence {
        if (last < first) return@sequence
        val lastIndex = (last - first) / step
        var above = Math.floorDiv(preferred - first, step).coerceIn(-1, lastIndex)
        var below = above + 1
        while (above >= 0 || below <= lastIndex) {
            val upperRow = first + above * step
            val lowerRow = first + below * step
            if (below > lastIndex || (above >= 0 && preferred - upperRow <= lowerRow - preferred)) {
                yield(upperRow)
                above--
            } else {
                yield(lowerRow)
                below++
            }
        }
    }

    fun formatTick(tick: Int): String = if (tick >= 1000 && tick % 1000 == 0) "${tick / 1000} kb" else tick.toString()
    fun tickStep(length: Int): Int {
        val rough = length / 8.0
        val magnitude = 10.0.pow(floor(log10(rough.coerceAtLeast(1.0))))
        return (ceil(rough / magnitude) * magnitude).toInt().coerceAtLeast(1)
    }
}
