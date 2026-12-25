package com.s7monitor.usb.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.s7monitor.core.history.PlcEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Digital signals over time, one lane per address, drawn from recorded changes only.
 * Interruptions are shaded, and the state is not drawn through them because it was not observed.
 */
class SignalChart(context: Context) : View(context) {
    class Lane(val address: String, val changes: List<PlcEvent>)

    private var lanes = emptyList<Lane>()
    private var gaps = emptyList<LongRange>()
    private var from = 0L
    private var to = 1L
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun show(lanes: List<Lane>, gaps: List<LongRange>, from: Long, to: Long) {
        this.lanes = lanes
        this.gaps = gaps
        this.from = from
        this.to = maxOf(to, from + 1)
        contentDescription = lanes.joinToString { "${it.address}: ${it.changes.size}" }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val height = ((lanes.size * LANE + AXIS) * density).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), height)
    }

    private fun x(time: Long): Float {
        val left = LABEL * density
        return left + (width - left) * ((time - from).toFloat() / (to - from)).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        val left = LABEL * density
        paint.style = Paint.Style.FILL
        paint.color = 0x33F0A848
        gaps.forEach { canvas.drawRect(x(it.first), 0f, x(it.last), lanes.size * LANE * density, paint) }
        paint.textSize = 12 * density
        lanes.forEachIndexed { index, lane ->
            val top = index * LANE * density
            val high = top + 8 * density
            val low = top + (LANE - 8) * density
            paint.color = Palette.TEXT
            canvas.drawText(lane.address, 0f, low, paint)
            paint.color = Palette.LINE
            canvas.drawRect(left, top + LANE * density - 1, width.toFloat(), top + LANE * density, paint)
            paint.strokeWidth = 2 * density
            lane.changes.forEachIndexed { i, change ->
                val start = maxOf(change.timestamp, from)
                val end = lane.changes.getOrNull(i + 1)?.timestamp ?: to
                if (end < from || change.timestamp > to) return@forEachIndexed
                val on = change.newValue == "1"
                paint.color = if (on) Palette.GREEN else Palette.MUTED
                val y = if (on) high else low
                observed(start, end).forEach { canvas.drawLine(x(it.first), y, x(it.last), y, paint) }
                if (change.timestamp >= from) canvas.drawLine(x(start), high, x(start), low, paint)
            }
        }
        paint.color = Palette.MUTED
        paint.textSize = 11 * density
        val format = SimpleDateFormat(if (to - from > 86_400_000) "MM-dd HH:mm" else "HH:mm:ss", Locale.US)
        val y = (lanes.size * LANE + AXIS - 6) * density
        canvas.drawText(format.format(Date(from)), left, y, paint)
        val end = format.format(Date(to))
        canvas.drawText(end, width - paint.measureText(end), y, paint)
    }

    /** The parts of start..end outside every interruption. */
    private fun observed(start: Long, end: Long): List<LongRange> {
        var parts = listOf(start..end)
        gaps.forEach { gap ->
            parts = parts.flatMap { part ->
                if (gap.last <= part.first || gap.first >= part.last) listOf(part)
                else listOf(part.first..gap.first, gap.last..part.last).filter { it.last > it.first }
            }
        }
        return parts
    }

    private companion object {
        const val LANE = 36
        const val LABEL = 56
        const val AXIS = 24
    }
}

/** One byte of inputs, outputs or markers as eight lamps, bit 7 on the left as in Micro/WIN. */
class BitRow(ui: Ui, name: String) : android.widget.LinearLayout(ui.context) {
    private val lamps: List<android.widget.TextView>
    private val hex = ui.text("--", 13f, Palette.MUTED, mono = true)

    init {
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(3), 0, ui.dp(3))
        addView(ui.text(name, 13f, mono = true), LayoutParams(ui.dp(46), LayoutParams.WRAP_CONTENT))
        lamps = (7 downTo 0).map { bit ->
            ui.text("$bit", 12f, Palette.MUTED).apply {
                gravity = android.view.Gravity.CENTER
                setBackgroundColor(Palette.LINE)
            }.also { addView(it, LayoutParams(0, ui.dp(28), 1f).apply { marginEnd = ui.dp(3) }) }
        }
        addView(hex.apply { gravity = android.view.Gravity.END }, LayoutParams(ui.dp(28), LayoutParams.WRAP_CONTENT))
    }

    /** [value] null means not read. [live] false greys the last known value. */
    fun show(value: Int?, live: Boolean) {
        hex.text = value?.let { "%02X".format(it) } ?: "--"
        lamps.forEachIndexed { index, lamp ->
            val on = value != null && (value shr (7 - index)) and 1 == 1
            lamp.setBackgroundColor(if (on && live) Palette.GREEN else if (on) Palette.MUTED else Palette.LINE)
            lamp.setTextColor(if (on) 0xFF08150F.toInt() else Palette.MUTED)
        }
    }
}
