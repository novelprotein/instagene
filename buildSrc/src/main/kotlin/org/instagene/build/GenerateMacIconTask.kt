package org.instagene.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** Builds a PNG-backed multi-resolution ICNS file without requiring macOS-only tooling. */
abstract class GenerateMacIconTask : DefaultTask() {
    @get:InputFile
    abstract val sourceIcon: RegularFileProperty

    @get:OutputFile
    abstract val outputIcon: RegularFileProperty

    @get:OutputFile
    abstract val outputWindowsIcon: RegularFileProperty

    @TaskAction
    fun generate() {
        val sourceFile = sourceIcon.get().asFile
        val sourceBytes = sourceFile.readBytes()
        val source = ImageIO.read(sourceBytes.inputStream())
            ?: error("Unable to read application icon: $sourceFile")
        require(source.width == 512 && source.height == 512) { "The canonical logo must be 512x512" }
        fun pngAt(size: Int): ByteArray {
            if (size == source.width) return sourceBytes
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                graphics.drawImage(source, 0, 0, size, size, null)
            } finally { graphics.dispose() }
            return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        }
        val sizes = listOf(16, 32, 48, 64, 128, 256)
        val images = sizes.map(::pngAt)
        val directory = ByteBuffer.allocate(6 + sizes.size * 16).order(ByteOrder.LITTLE_ENDIAN)
        directory.putShort(0).putShort(1).putShort(sizes.size.toShort())
        var offset = directory.capacity()
        sizes.forEachIndexed { index, size ->
            directory.put((size % 256).toByte()).put((size % 256).toByte()).put(0.toByte()).put(0.toByte())
            directory.putShort(1).putShort(32).putInt(images[index].size).putInt(offset)
            offset += images[index].size
        }
        val windowsTarget = outputWindowsIcon.get().asFile
        windowsTarget.parentFile.mkdirs()
        windowsTarget.outputStream().use { out ->
            out.write(directory.array())
            images.forEach(out::write)
        }
        val chunks = listOf(
            "icp4" to 16,
            "icp5" to 32,
            "icp6" to 64,
            "ic07" to 128,
            "ic08" to 256,
            "ic09" to 512,
            "ic10" to 1024,
        )
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            chunks.forEach { (type, size) ->
                val png = pngAt(size)
                out.writeBytes(type)
                out.writeInt(png.size + 8)
                out.write(png)
            }
        }
        val target = outputIcon.get().asFile
        target.parentFile.mkdirs()
        DataOutputStream(target.outputStream()).use { out ->
            out.writeBytes("icns")
            out.writeInt(body.size() + 8)
            out.write(body.toByteArray())
        }
    }
}
