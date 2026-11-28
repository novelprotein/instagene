package org.instagene.app.gui

import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.Taskbar
import java.awt.Window
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.JOptionPane

/** Runtime and native packages share the reviewed logo.png artwork. */
internal object ApplicationIcons {
    private val windowSizes = listOf(16, 20, 24, 28, 30, 32, 36, 40, 48, 56, 60, 64, 72, 80, 96, 128, 256)
    private val brandingSizes = listOf(64, 80, 96, 112, 128, 160, 192, 256)

    val original: BufferedImage by lazy {
        val resource = requireNotNull(javaClass.getResourceAsStream("/org/instagene/app/gui/icons/logo.png")) {
            "The application logo is missing from the GUI resources"
        }
        resource.use { requireNotNull(ImageIO.read(it)) { "The application logo is not a valid PNG" } }
    }

    private val scaledImages by lazy {
        (windowSizes + brandingSizes).distinct().associateWith(::downsample)
    }

    private fun downsample(size: Int): BufferedImage {
        var source = original
        // Halving averages neighboring pixels before the final resize.
        while (source.width > size) {
            val half = source.width / 2
            val width = maxOf(size, half)
            val image = BufferedImage(width, width, BufferedImage.TYPE_INT_ARGB_PRE)
            val graphics = image.createGraphics()
            try {
                val interpolation = if (width * 2 == source.width) RenderingHints.VALUE_INTERPOLATION_BILINEAR
                    else RenderingHints.VALUE_INTERPOLATION_BICUBIC
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation)
                graphics.drawImage(source, 0, 0, width, width, null)
            } finally {
                graphics.dispose()
            }
            source = image
        }
        return source
    }

    val images: List<BufferedImage> by lazy {
        windowSizes.map(scaledImages::getValue)
    }

    fun install(window: Window) { window.iconImages = images }

    val brandingIcon: ImageIcon by lazy {
        val variants = brandingSizes.map(scaledImages::getValue).toTypedArray()
        ImageIcon(BaseMultiResolutionImage(*variants), "InstaGene")
    }

    fun configureApplication() {
        if (GraphicsEnvironment.isHeadless()) return
        // JOptionPane uses this shared owner when a caller has no explicit parent.
        install(JOptionPane.getRootFrame())
        configureTaskbar()
    }

    fun configureTaskbar() {
        if (GraphicsEnvironment.isHeadless() || !Taskbar.isTaskbarSupported()) return
        try {
            val taskbar = Taskbar.getTaskbar()
            if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) taskbar.iconImage = original
        } catch (_: UnsupportedOperationException) {
            // Window icons still work on desktops without taskbar icon support.
        } catch (_: SecurityException) {
            // A desktop policy may disallow changing the taskbar icon.
        }
    }
}
