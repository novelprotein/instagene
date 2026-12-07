package org.instagene.app.gui.component

import java.awt.Graphics2D
import java.awt.print.Printable
import java.awt.print.PrinterJob
import javax.swing.JComponent
import javax.swing.JOptionPane

/** Prints a rendered view with Java2D drawing commands, including to an OS PDF printer. */
internal fun printVectorView(view: JComponent, title: String) {
    runCatching {
        val width = view.width
        val height = view.height
        require(width > 0 && height > 0) { "Open the view before printing." }
        val job = PrinterJob.getPrinterJob()
        job.jobName = title
        job.setPrintable { graphics, format, page ->
            val scale = minOf(1.0, format.imageableWidth / width)
            val pageHeight = (format.imageableHeight / scale).toInt().coerceAtLeast(1)
            val top = page.toLong() * pageHeight
            if (top >= height) Printable.NO_SUCH_PAGE
            else {
                val canvas = graphics.create() as Graphics2D
                try {
                    canvas.translate(format.imageableX, format.imageableY)
                    canvas.scale(scale, scale)
                    canvas.clipRect(0, 0, width, minOf(pageHeight, height - top.toInt()))
                    canvas.translate(0, -top.toInt())
                    view.printAll(canvas)
                } finally {
                    canvas.dispose()
                }
                Printable.PAGE_EXISTS
            }
        }
        if (job.printDialog()) job.print()
    }.onFailure { JOptionPane.showMessageDialog(view, it.message, "Print view", JOptionPane.ERROR_MESSAGE) }
}
