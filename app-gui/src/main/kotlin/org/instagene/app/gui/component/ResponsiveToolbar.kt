package org.instagene.app.gui.component

import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.JPanel

/** A compact control strip that wraps instead of forcing horizontal scrolling. */
class ResponsiveToolbar(
    align: Int = FlowLayout.LEADING,
    hgap: Int = 6,
    vgap: Int = 4,
) : JPanel(WrapLayout(align, hgap, vgap)) {
    init {
        isOpaque = false
    }
}

/** Flow layout variant whose preferred height follows the available width. */
private class WrapLayout(
    align: Int,
    hgap: Int,
    vgap: Int,
) : FlowLayout(align, hgap, vgap) {
    private data class Row(val components: List<Component>, val width: Int, val height: Int)

    override fun preferredLayoutSize(target: Container): Dimension = layoutSize(target, true)

    override fun minimumLayoutSize(target: Container): Dimension = layoutSize(target, false)

    override fun layoutContainer(target: Container) {
        synchronized(target.treeLock) {
            val insets = target.insets
            val contentWidth = (target.width - insets.left - insets.right - hgap * 2).coerceAtLeast(1)
            val rows = rows(target, contentWidth, preferred = true)
            var y = insets.top + vgap
            rows.forEach { row ->
                val startX = when (alignment) {
                    CENTER -> insets.left + hgap + (contentWidth - row.width) / 2
                    TRAILING -> insets.left + hgap + contentWidth - row.width
                    else -> insets.left + hgap
                }
                var x = startX
                row.components.forEach { component ->
                    val preferred = component.preferredSize
                    val width = preferred.width.coerceAtMost(contentWidth)
                    val height = preferred.height
                    val componentY = y + (row.height - height) / 2
                    component.setBounds(x, componentY, width, height)
                    x += width + hgap
                }
                y += row.height + vgap
            }
        }
    }

    private fun layoutSize(target: Container, preferred: Boolean): Dimension {
        synchronized(target.treeLock) {
            val insets = target.insets
            val horizontalInsets = insets.left + insets.right + hgap * 2
            val naturalWidth = target.components
                .filter(Component::isVisible)
                .sumOf { (if (preferred) it.preferredSize else it.minimumSize).width + hgap }
                .coerceAtLeast(1)
            val availableWidth = target.width.takeIf { it > 0 } ?: target.parent?.width ?: 0
            val widthLimit = if (availableWidth > 0) {
                (availableWidth - horizontalInsets).coerceAtLeast(1)
            } else {
                naturalWidth
            }
            val rows = rows(target, widthLimit, preferred)
            val width = rows.maxOfOrNull { it.width } ?: 0
            val height = rows.sumOf { it.height } + (rows.size.coerceAtLeast(1) - 1) * vgap
            return Dimension(width + horizontalInsets, height + insets.top + insets.bottom + vgap * 2)
        }
    }

    private fun rows(target: Container, widthLimit: Int, preferred: Boolean): List<Row> {
        val rows = ArrayList<Row>()
        var components = ArrayList<Component>()
        var rowWidth = 0
        var rowHeight = 0
        for (component in target.components) {
            if (!component.isVisible) continue
            val size = if (preferred) component.preferredSize else component.minimumSize
            val width = size.width.coerceAtMost(widthLimit)
            if (components.isNotEmpty() && rowWidth + hgap + width > widthLimit) {
                rows += Row(components, rowWidth, rowHeight)
                components = ArrayList()
                rowWidth = 0
                rowHeight = 0
            }
            components += component
            rowWidth += if (rowWidth == 0) width else hgap + width
            rowHeight = maxOf(rowHeight, size.height)
        }
        if (components.isNotEmpty()) rows += Row(components, rowWidth, rowHeight)
        return rows
    }
}
