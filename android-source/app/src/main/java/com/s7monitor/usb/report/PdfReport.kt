package com.s7monitor.usb.report

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream

/** Plain A4 report: a title, labelled facts and an optional table that flows over pages. */
class PdfReport(private val title: String, private val pageLabel: String) {
    private val document = PdfDocument()
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f }
    private val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
    private var page: PdfDocument.Page? = null
    private var number = 0
    private var y = 0f

    init {
        newPage()
    }

    private fun newPage() {
        finishPage()
        number++
        page = document.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, number).create())
        val canvas = page!!.canvas
        val heading = Paint(bold).apply { textSize = 15f }
        canvas.drawText(title, MARGIN, 44f, heading)
        canvas.drawLine(MARGIN, 52f, WIDTH - MARGIN, 52f, text)
        canvas.drawText("$pageLabel $number", WIDTH - MARGIN - 50, HEIGHT - 24f, text)
        y = 70f
    }

    private fun finishPage() {
        page?.let { document.finishPage(it) }
        page = null
    }

    private fun space(height: Float) {
        if (y + height > HEIGHT - 44) newPage()
    }

    fun section(name: String) {
        space(30f)
        y += 8
        page!!.canvas.drawText(name, MARGIN, y, Paint(bold).apply { textSize = 11f })
        y += 15
    }

    fun fact(label: String, value: String) {
        value.ifEmpty { "-" }.lines().flatMap { wrap(it, WIDTH - 2 * MARGIN - LABEL) }.forEachIndexed { index, line ->
            space(LINE)
            if (index == 0) page!!.canvas.drawText(label, MARGIN, y, bold)
            page!!.canvas.drawText(line, MARGIN + LABEL, y, text)
            y += LINE
        }
    }

    fun paragraph(value: String) = wrap(value, WIDTH - 2 * MARGIN).forEach {
        space(LINE)
        page!!.canvas.drawText(it, MARGIN, y, text)
        y += LINE
    }

    /** [widths] are relative. Long cells wrap instead of being cut. */
    fun table(header: List<String>, widths: List<Float>, rows: Sequence<List<String>>) {
        val scale = (WIDTH - 2 * MARGIN) / widths.sum()
        fun draw(cells: List<String>, paint: Paint) {
            val wrapped = cells.mapIndexed { i, cell -> wrap(cell, widths[i] * scale - 4, paint) }
            var x = MARGIN
            wrapped.forEachIndexed { i, lines ->
                lines.forEachIndexed { n, line -> page!!.canvas.drawText(line, x, y + n * LINE, paint) }
                x += widths[i] * scale
            }
            y += wrapped.maxOf { it.size } * LINE
        }
        space(3 * LINE)
        draw(header, bold)
        rows.forEach { row ->
            val height = row.mapIndexed { i, cell -> wrap(cell, widths[i] * scale - 4).size }.max() * LINE
            if (y + height > HEIGHT - 44) {
                newPage()
                draw(header, bold)
            }
            draw(row, text)
        }
    }

    private fun wrap(value: String, width: Float, paint: Paint = text): List<String> {
        val lines = mutableListOf<String>()
        var rest = value
        while (rest.isNotEmpty()) {
            val fit = paint.breakText(rest, true, width, null).coerceAtLeast(1)
            val cut = if (fit == rest.length) fit else rest.lastIndexOf(' ', fit).takeIf { it > 0 } ?: fit
            lines += rest.substring(0, cut)
            rest = rest.substring(cut).trimStart()
        }
        return lines.ifEmpty { listOf("") }
    }

    fun write(output: OutputStream) {
        finishPage()
        document.writeTo(output)
        document.close()
    }

    private companion object {
        const val WIDTH = 595
        const val HEIGHT = 842
        const val MARGIN = 36f
        const val LABEL = 130f
        const val LINE = 12f
    }
}
