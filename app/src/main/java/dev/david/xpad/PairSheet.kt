package dev.david.xpad

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout

/** The ways to reach the PC. */
enum class Mode(val label: String) { BLUETOOTH("Bluetooth"), WIFI("Wi-Fi"), CABLE("Cable") }

/** The connection card. */
class PairSheet(context: Context) : Sheet(context, "Connect to PC") {
    private val stateText = context.text("", 17f, bold = true)
    private val hint = context.text("", 15f, 0xFFD1D1D6.toInt())
    private val primary = context.button("") { onPrimary() }.apply { textSize = 17f }

    var onPrimary: () -> Unit = {}
    var onMode: (Mode) -> Unit = {}

    private val modes = Mode.entries.map { mode ->
        context.button(mode.label) { onMode(mode) }.apply { textSize = 15f }
    }
    private val lines = mutableListOf<android.widget.TextView>()

    fun setMode(mode: Mode) {
        modes.forEachIndexed { i, b ->
            val on = i == mode.ordinal
            b.background = context.round(if (on) BLUE else 0x24FFFFFF, 20)
            b.isSelected = on
        }
        val text = when (mode) {
            Mode.BLUETOOTH -> listOf(
                "Tap Make Phone Visible on this phone.",
                "On your PC, open Bluetooth settings and search.",
                "Pick your phone and accept the code on both.",
            )
            Mode.WIFI -> listOf(
                "Put the phone on the same Wi-Fi as the PC.",
                "On the PC, open XPad Wi-Fi.",
                "Type y there to let this phone in.",
            )
            Mode.CABLE -> listOf(
                "Plug the phone into your PC.",
                "Turn on USB debugging in Developer options.",
                "On the PC, run pc/xpad-cable.py.",
            )
        }
        text.forEachIndexed { i, s -> lines[i].text = "${i + 1}.  $s" }
    }

    init {
        val tabs = LinearLayout(context)
        modes.forEachIndexed { i, b ->
            tabs.addView(b, LinearLayout.LayoutParams(0, context.px(40), 1f).apply { if (i > 0) marginStart = context.px(8) })
        }
        card.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(8) })
        val columns = LinearLayout(context)
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        left.addView(stateText)
        left.addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(6); bottomMargin = context.px(14) })
        left.addView(primary, LinearLayout.LayoutParams(-1, context.px(50)))
        columns.addView(left, LinearLayout.LayoutParams(0, -2, 1f))

        val steps = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.round(0x47000000, 16)
            setPadding(context.px(14), context.px(6), context.px(14), context.px(6))
        }
        repeat(3) {
            val line = context.text("", 15f).apply { setPadding(0, context.px(8), 0, context.px(8)) }
            lines.add(line)
            steps.addView(line)
        }
        columns.addView(steps, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = context.px(20) })
        card.addView(columns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(10) })
        setMode(Mode.BLUETOOTH)
    }

    fun show(title: String, detail: String, action: String?, quiet: Boolean = false) {
        stateText.text = title
        hint.text = detail
        primary.visibility = if (action == null) View.INVISIBLE else View.VISIBLE
        primary.text = action.orEmpty()
        primary.background = context.round(if (quiet) 0x24FFFFFF else BLUE, 25)
    }
}
