package dev.david.xpad

import android.content.Context
import android.widget.GridLayout

/** Pick the shell colour of one controller. */
class ColourSheet(context: Context) : Sheet(context, "Colour") {
    private val grid = GridLayout(context).apply { columnCount = 6 }

    init {
        card.addView(grid)
    }

    fun open(layout: Layout, onPicked: () -> Unit) {
        heading.text = "Colour of ${layout.name}"
        grid.removeAllViews()
        for ((name, colour) in Colours.choices) {
            val current = shell(layout.id) == colour
            val swatch = context.text(if (current) "\u2713" else "", 24f, INK, bold = true).apply {
                gravity = android.view.Gravity.CENTER
                background = context.round(colour, 16, stroke = true)
                contentDescription = if (current) "$name, selected" else name
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    Colours.set(context, layout.id, colour)
                    close()
                    onPicked()
                }
                pressable(0.92f)
            }
            grid.addView(swatch, GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f),
            ).apply { width = 0; height = context.px(60); setMargins(context.px(5), context.px(5), context.px(5), context.px(5)) })
        }
        open()
    }
}
