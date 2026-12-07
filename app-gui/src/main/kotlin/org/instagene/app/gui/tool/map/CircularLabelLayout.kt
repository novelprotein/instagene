package org.instagene.app.gui.tool.map

data class CircularLabelMetrics(val height: Int, val ascent: Int, val descent: Int)

/** Logical-space callout geometry, independent of painting and Swing state. */
object CircularLabelLayout {
    /**
     * Return compact preferred baselines for labels whose leaders originate at
     * the supplied circular anchors. The result keeps the labels in anchor
     * order and only spreads them when the text rows would collide.
     */
    fun anchoredBaselines(
        anchors: List<Int>,
        metrics: CircularLabelMetrics,
        canvasHeight: Int,
        zoomPadding: Int,
    ): List<Int> {
        if (anchors.isEmpty()) return emptyList()
        val topLimit = metrics.ascent + 11
        val bottomLimit = (canvasHeight - metrics.descent - 11).coerceAtLeast(topLimit)
        val preferredSpacing = metrics.height + 15 + zoomPadding
        val minimumSpacing = metrics.height + 14
        val spacing = if (anchors.size == 1) preferredSpacing else {
            minOf(
                preferredSpacing,
                ((bottomLimit - topLimit).toDouble() / (anchors.size - 1)).toInt().coerceAtLeast(1)
            )
                .coerceAtLeast(minimumSpacing)
        }
        val preferred = anchors.map { it + (metrics.ascent - metrics.descent) / 2 }
        val baselines = ArrayList<Int>(anchors.size)
        preferred.forEachIndexed { index, value ->
            val previous = baselines.getOrNull(index - 1)
            baselines += value.coerceAtLeast(previous?.plus(spacing) ?: topLimit)
        }
        val shift = (baselines.last() - bottomLimit).coerceAtLeast(0)
        if (shift > 0) {
            for (index in baselines.indices) baselines[index] -= shift
        }
        if (baselines.first() < topLimit) {
            val compactSpacing = minimumSpacing
            baselines[0] = topLimit
            for (index in 1 until baselines.size) {
                baselines[index] = baselines[index - 1] + compactSpacing
            }
        }
        return baselines.map { it.coerceIn(topLimit, bottomLimit) }
    }

    fun baselines(
        count: Int,
        metrics: CircularLabelMetrics,
        viewportTop: Int,
        viewportHeight: Int,
        canvasHeight: Int,
        zoomPadding: Int,
    ): List<Int> {
        if (count == 0) return emptyList()
        val preferredSpacing = metrics.height + 15 + zoomPadding
        val minimumSpacing = metrics.height + 14
        val canFitInViewport = count <= 1 || viewportHeight >= minimumSpacing * (count - 1) + metrics.height + 16
        val topLimit = metrics.ascent + 11
        val bottomLimit = (canvasHeight - metrics.descent - 11).coerceAtLeast(topLimit)
        val minBaseline = if (canFitInViewport) {
            (viewportTop + topLimit).coerceIn(topLimit, bottomLimit)
        } else topLimit
        val maxBaseline = if (canFitInViewport) {
            (viewportTop + viewportHeight - metrics.descent - 13).coerceIn(minBaseline, bottomLimit)
        } else bottomLimit
        val availableSpacing = if (count == 1) preferredSpacing else
            ((maxBaseline - minBaseline).toDouble() / (count - 1)).toInt().coerceAtLeast(1)
        // Prefer breathing room, compact to the minimum legible gap when needed.
        // A crowded column that cannot fit in the viewport uses the whole canvas.
        val spacing = if (count == 1) preferredSpacing else
            minOf(preferredSpacing, availableSpacing).coerceAtLeast(minimumSpacing)
        val totalSpacing = spacing * (count - 1)
        val firstBaseline = if (totalSpacing <= maxBaseline - minBaseline) {
            (minBaseline + maxBaseline - totalSpacing) / 2
        } else minBaseline
        return (0 until count).map { firstBaseline + it * spacing }
    }

    fun requiredCanvasHeight(count: Int, metrics: CircularLabelMetrics, zoomPadding: Int): Int {
        if (count <= 1) return 380
        val lastBaseline = metrics.ascent + 11 + (count - 1) * (metrics.height + 15 + zoomPadding)
        return maxOf(380, lastBaseline + metrics.descent + 16)
    }
}
