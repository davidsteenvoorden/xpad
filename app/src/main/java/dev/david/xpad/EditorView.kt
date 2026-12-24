package dev.david.xpad

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The controller being built, with a small floating toolbar. */
@SuppressLint("ViewConstructor")
class EditorView(
    context: Context,
    val layout: Layout,
    private val picker: PickSheet,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) : FrameLayout(context) {
    val pad = PadView(context, layout, PadView.Mode.EDIT)
    private val bar = LinearLayout(context)
    private val smaller: Button
    private val bigger: Button
    private val assign: Button
    private val delete: Button
    private val copy: Button

    init {
        addView(pad)
        bar.isBaselineAligned = false
        bar.background = context.round(0xF22C2C2E.toInt(), 28, stroke = true)
        bar.setPadding(context.px(4), context.px(4), context.px(4), context.px(4))
        fun tool(label: String, description: String = label, fill: Int = 0, action: () -> Unit): Button {
            val b = context.button(label, fill, action)
            b.contentDescription = description
            b.setPadding(context.px(8), 0, context.px(8), 0)
            bar.addView(b, LinearLayout.LayoutParams(-2, context.px(44)))
            return b
        }
        tool("Cancel") { onCancel() }
        tool("＋ Add", "Add element") { showAdd() }
        smaller = tool("−", "Smaller") { pad.grow(1 / 1.1f) }.apply { textSize = 22f }
        bigger = tool("+", "Bigger") { pad.grow(1.1f) }.apply { textSize = 22f }
        assign = tool("Assign") { showAssign() }
        copy = tool("Copy") { pad.duplicate() }
        delete = tool("Delete") { pad.remove() }.apply { setTextColor(0xFFFF6961.toInt()) }
        tool("Done", fill = BLUE) { onDone() }

        addView(bar, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = context.px(6) })
        pad.onSelect = ::update
        update()
    }

    private fun update() {
        val e = pad.selected
        val assignable = e != null && e.kind != Kind.FACE
        for ((b, on) in listOf(smaller to (e != null), bigger to (e != null), delete to (e != null), copy to (e != null), assign to assignable)) {
            b.isEnabled = on
            b.alpha = if (on) 1f else 0.35f
        }
        // get out of the way of whatever is being moved along the top edge
        val gravity = (if (pad.selectionNearTop()) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
        val params = bar.layoutParams as LayoutParams
        if (params.gravity != gravity) {
            params.gravity = gravity
            params.bottomMargin = context.px(6)
            bar.layoutParams = params
        }
    }

    private fun showAdd() {
        fun add(label: String, kind: Kind, action: String = "") = PickSheet.Choice(label) { pad.add(kind, action) }
        val controls = listOf(
            add("Left Stick", Kind.STICK, "L"), add("Right Stick", Kind.STICK, "R"), add("WASD Stick", Kind.STICK, "wasd"),
            add("D-pad", Kind.DPAD), add("WASD Pad", Kind.DPAD, "wasd"), add("Arrow Pad", Kind.DPAD, "arrows"),
            add("ABXY", Kind.FACE), add("Trackpad", Kind.TRACKPAD, "mouse"),
            add("LT Trigger", Kind.TRIGGER, "pad:LT"), add("RT Trigger", Kind.TRIGGER, "pad:RT"),
        )
        // every single button can be added in one tap
        val buttons = Actions.all.groupBy { it.group }.map { (name, list) ->
            "$name buttons" to list.map { add(it.label, Kind.BUTTON, it.id) }
        }
        picker.open("Add", listOf("Sticks and pads" to controls) + buttons)
    }

    private fun showAssign() {
        val e = pad.selected ?: return
        fun to(label: String, action: String) = PickSheet.Choice(label) { pad.assign(action) }
        val sticks = listOf(to("Left Stick", "L"), to("Right Stick", "R"), to("WASD", "wasd"))
        val groups = when (e.kind) {
            Kind.STICK -> listOf("" to sticks)
            Kind.TRACKPAD -> listOf("" to listOf(to("Mouse", "mouse")) + sticks)
            Kind.DPAD -> listOf("" to listOf(to("D-pad", ""), to("WASD", "wasd"), to("Arrow Keys", "arrows")))
            Kind.TRIGGER -> listOf("" to listOf(to("LT", "pad:LT"), to("RT", "pad:RT")))
            else -> Actions.all.groupBy { it.group }.map { (name, list) -> name to list.map { to(it.label, it.id) } }
        }
        picker.open("Assign", groups)
    }

    fun hideBar() { bar.visibility = View.GONE }
}
