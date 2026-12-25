package com.s7monitor.usb.ui

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Palette {
    const val BACKGROUND = 0xFF111820.toInt()
    const val BAR = 0xFF0F1B2D.toInt()
    const val CARD = 0xFF1B2530.toInt()
    const val LINE = 0xFF313D4A.toInt()
    const val TEXT = 0xFFE8EDF2.toInt()
    const val MUTED = 0xFFA3B0BD.toInt()
    const val ACTION = 0xFF2B6390.toInt()
    const val GREEN = 0xFF4CC38A.toInt()
    const val RED = 0xFFFF7B72.toInt()
    const val ORANGE = 0xFFF0A848.toInt()
    const val OFF = 0xFF3A4653.toInt()
}

fun formatTime(timestamp: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timestamp))

/** Small set of view builders shared by the screens. */
class Ui(val context: Context, private val french: Boolean) {
    fun tr(fr: String, en: String) = if (french) fr else en
    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(value: CharSequence = "", size: Float = 14f, color: Int = Palette.TEXT, bold: Boolean = false, mono: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    fun muted(value: CharSequence) = text(value, 13f, Palette.MUTED)

    /** Adds a titled card to this column and returns the column inside it. */
    fun LinearLayout.card(title: String? = null): LinearLayout {
        val card = column().apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Palette.CARD)
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), Palette.LINE)
            }
        }
        if (title != null) card.addView(text(title, 15f, bold = true).apply { setPadding(0, 0, 0, dp(6)) })
        addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        return card
    }

    /** Adds a label with a value that can be updated later. */
    fun LinearLayout.field(label: String, value: String = "-"): TextView {
        val view = text(value).apply { gravity = Gravity.END }
        addView(row().apply {
            setPadding(0, dp(4), 0, dp(4))
            addView(muted(label))
            addView(view.apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        return view
    }

    fun button(label: String, action: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minHeight = dp(48)
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        setTextColor(ColorStateList(states, intArrayOf(Palette.MUTED, Palette.TEXT)))
        backgroundTintList = ColorStateList(states, intArrayOf(Palette.LINE, Palette.ACTION))
        setOnClickListener { action() }
    }

    /** Buttons sharing the width equally, two per line so long French labels fit. */
    fun LinearLayout.buttons(vararg items: Button) {
        items.toList().chunked(2).forEach { pair ->
            addView(row().apply {
                pair.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            })
        }
    }

    fun input(hint: String, value: String = "", number: Boolean = false, lines: Int = 1) = EditText(context).apply {
        this.hint = hint
        setText(value)
        textSize = 15f
        setTextColor(Palette.TEXT)
        setHintTextColor(Palette.MUTED)
        minHeight = dp(48)
        inputType = when {
            number -> InputType.TYPE_CLASS_NUMBER
            lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
    }

    fun LinearLayout.labelled(label: String, view: View) {
        addView(muted(label).apply { setPadding(0, dp(6), 0, 0) })
        addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun spinner(options: List<String>, selected: Int, changed: (Int) -> Unit = {}) = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options)
        minimumHeight = dp(48)
        setSelection(selected.coerceAtLeast(0), false)
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            // Android reports the initial selection as a change; only real changes matter.
            private var last = selectedItemPosition
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != last) {
                    last = position
                    changed(position)
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    fun message(title: String, body: String) {
        AlertDialog.Builder(context).setTitle(title).setMessage(body).setPositiveButton("OK", null).show()
    }

    /** [accept] stays disabled until the box is ticked, when [checkbox] is given. */
    fun confirm(title: String, body: String, accept: String, checkbox: String? = null, action: () -> Unit) {
        val box = checkbox?.let {
            CheckBox(context).apply {
                text = it
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
        }
        val dialog = AlertDialog.Builder(context).setTitle(title).setMessage(body)
            .setPositiveButton(accept) { _, _ -> action() }
            .setNegativeButton(tr("Annuler", "Cancel"), null)
            .apply { box?.let { setView(column().apply { setPadding(dp(16), 0, dp(16), 0); addView(it) }) } }
            .show()
        if (box != null) {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.isEnabled = false
            box.setOnCheckedChangeListener { _, checked -> button.isEnabled = checked }
        }
    }
}
