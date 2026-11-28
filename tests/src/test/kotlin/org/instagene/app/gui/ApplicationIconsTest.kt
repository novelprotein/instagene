package org.instagene.app.gui

import java.awt.GraphicsEnvironment
import java.awt.Window
import java.awt.image.BufferedImage
import java.awt.image.MultiResolutionImage
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import kotlin.test.*

class ApplicationIconsTest {
    // The GUI is a separate Gradle module; access its internal helper through the JVM API.
    private val type = Class.forName("org.instagene.app.gui.ApplicationIcons")
    private val instance = type.getField("INSTANCE").get(null)

    @Suppress("UNCHECKED_CAST")
    private fun images(): List<BufferedImage> =
        type.getMethod("getImages").invoke(instance) as List<BufferedImage>

    @Test fun canonicalLogoIsAvailableAndHasAllWindowSizes() {
        val resource = assertNotNull(javaClass.getResourceAsStream("/org/instagene/app/gui/icons/logo.png"))
        val source = resource.use { ImageIO.read(it) }
        assertEquals(512, source.width)
        assertEquals(512, source.height)
        val images = images()
        assertEquals(listOf(16, 20, 24, 28, 30, 32, 36, 40, 48, 56, 60, 64, 72, 80, 96, 128, 256), images.map { it.width })
        assertTrue(images.all { it.width == it.height })
        val original = type.getMethod("getOriginal").invoke(instance) as BufferedImage
        assertEquals(source.width, original.width)
        assertEquals(source.height, original.height)
        assertContentEquals(
            source.getRGB(0, 0, source.width, source.height, null, 0, source.width),
            original.getRGB(0, 0, original.width, original.height, null, 0, original.width),
        )
    }

    @Test fun brandingIconUsesTheShared64PixelLogo() {
        val icon = type.getMethod("getBrandingIcon").invoke(instance) as ImageIcon
        assertEquals(64, icon.iconWidth)
        assertEquals(64, icon.iconHeight)
        val image = assertIs<MultiResolutionImage>(icon.image)
        assertSame(images().single { it.width == 64 }, image.resolutionVariants.first())
        assertSame(images().single { it.width == 128 }, image.getResolutionVariant(128.0, 128.0))
    }

    @Test fun applicationIconInitializationIsSafeWithoutADisplay() {
        assertTrue(GraphicsEnvironment.isHeadless(), "The normal GUI suite must run headless")
        val windowsBefore = Window.getWindows()
        type.getMethod("configureApplication").invoke(instance)
        type.getMethod("configureTaskbar").invoke(instance)
        assertContentEquals(windowsBefore, Window.getWindows(), "Headless initialization must not create a dialog owner")
    }
}
