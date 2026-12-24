package dev.david.xpad

import android.content.Context
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** A scrolling grid of choices, in named groups: used to add elements and assign actions. */
class PickSheet(context: Context) : Sheet(context, "") {
    class Choice(val label: String, val pick: () -> Unit)

    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { addView(list) }

    init {
        card.addView(scroll, LinearLayout.LayoutParams(-1, context.px(280)))
    }

    fun open(title: String, groups: List<Pair<String, List<Choice>>>) {
        heading.text = title
        list.removeAllViews()
        for ((name, choices) in groups) {
            if (name.isNotEmpty()) list.addView(context.text(name, 13f, GREY_TEXT, bold = true).apply {
                setPadding(context.px(4), context.px(10), 0, context.px(4))
            })
            val grid = GridLayout(context).apply { columnCount = 5 }
            for (choice in choices) {
                val b = context.button(choice.label) { close(); choice.pick() }
                grid.addView(b, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0
                    height = context.px(48)
                    setMargins(context.px(4), context.px(4), context.px(4), context.px(4))
                })
            }
            list.addView(grid, LinearLayout.LayoutParams(-1, -2))
        }
        scroll.scrollTo(0, 0)
        open()
    }
}
