package dev.david.xpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import kotlin.math.max

/** Every controller as a card. One tap plays it. */
@SuppressLint("ViewConstructor")
class LibraryView(
    context: Context,
    layouts: List<Layout>,
    private val last: String?,
    private val actions: Callbacks,
) : LinearLayout(context) {
    interface Callbacks {
        fun back()
        fun play(layout: Layout)
        fun create()
        fun edit(layout: Layout)
        fun duplicate(layout: Layout)
        fun rename(layout: Layout)
        fun colour(layout: Layout)
        fun delete(layout: Layout)
        fun connection()
    }

    private val status = context.button("") { actions.connection() }

    init {
        orientation = VERTICAL
        setBackgroundColor(CAP)

        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(context.button("\u2039 Home", 0) { actions.back() }.apply { textSize = 17f }, LayoutParams(-2, context.px(48)))
        head.addView(context.text("Controllers", 24f, INK, bold = true).apply { setPadding(context.px(8), 0, 0, 0) },
            LayoutParams(0, -2, 1f))
        head.addView(status, LayoutParams(-2, context.px(48)))
        addView(head, LayoutParams(-1, -2).apply { setMargins(context.px(28), context.px(18), context.px(28), 0) })

        val row = LinearLayout(context).apply { setPadding(context.px(20), 0, context.px(20), 0) }
        for (l in layouts) row.addView(card(l), cardSize())
        row.addView(newCard(), cardSize())
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(row)
        }
        val middle = FrameLayout(context)
        middle.addView(scroll, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        addView(middle, LayoutParams(-1, 0, 1f))
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val cut = insets.displayCutout
        val side = max(cut?.safeInsetLeft ?: 0, cut?.safeInsetRight ?: 0)
        setPadding(side, cut?.safeInsetTop ?: 0, side, cut?.safeInsetBottom ?: 0)
        return insets
    }

    fun setStatus(label: String, connected: Boolean) {
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(context.px(10), context.px(10))
            // filled = connected, ring = not
            if (connected) setColor(0xFF30D158.toInt()) else { setColor(Color.TRANSPARENT); setStroke(context.px(2), 0xFFFF9F0A.toInt()) }
        }
        status.text = "$label  ›"
        status.compoundDrawablePadding = context.px(8)
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
    }

    private fun cardSize() = LayoutParams(context.px(206), context.px(200)).apply {
        marginStart = context.px(8)
        marginEnd = context.px(8)
    }

    private fun card(layout: Layout): View {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = context.round(shell(layout.id), 22)
            setPadding(context.px(10), context.px(10), context.px(6), context.px(4))
            isClickable = true
            isFocusable = true
            contentDescription = "Play ${layout.name}"
            setOnClickListener { actions.play(layout) }
            pressable()
        }
        val preview = PadView(context, layout, PadView.Mode.PREVIEW).apply {
            background = context.round(shade(shell(layout.id), 0.78f), 14)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(preview, LayoutParams(-1, 0, 1f).apply { marginEnd = context.px(4) })

        val foot = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(context).apply { orientation = VERTICAL; setPadding(context.px(6), 0, 0, 0) }
        names.addView(context.text(layout.name.uppercase(), 19f, INK).apply { maxLines = 1; typeface = PRINT })
        val kind = if (layout.builtIn) "Preset" else "Custom"
        names.addView(context.text(if (layout.id == last) "$kind · Last used" else kind, 12f, INK3))
        foot.addView(names, LayoutParams(0, -2, 1f))
        val more = context.button("⋯", 0x00000000).apply {
            textSize = 20f
            contentDescription = "Options for ${layout.name}"
        }
        more.setOnClickListener { menu(layout, more) }
        foot.addView(more, LayoutParams(context.px(48), context.px(48)))
        card.addView(foot, LayoutParams(-1, context.px(56)))
        return card
    }

    private fun menu(layout: Layout, anchor: View) = PopupMenu(context, anchor).run {
        val items = if (layout.builtIn) {
            listOf("Colour" to { actions.colour(layout) }, "Customize a Copy" to { actions.edit(layout) },
                "Duplicate" to { actions.duplicate(layout) })
        } else {
            listOf(
                "Colour" to { actions.colour(layout) }, "Edit" to { actions.edit(layout) }, "Rename" to { actions.rename(layout) },
                "Duplicate" to { actions.duplicate(layout) }, "Delete" to { actions.delete(layout) },
            )
        }
        items.forEachIndexed { i, item -> menu.add(0, i, i, item.first) }
        setOnMenuItemClickListener { items[it.itemId].second(); true }
        show()
    }

    private fun newCard() = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = context.round(0xFF26232C.toInt(), 22, stroke = true)
        isClickable = true
        isFocusable = true
        setOnClickListener { actions.create() }
        pressable()
        addView(context.text("+", 40f, 0xFF409CFF.toInt()).apply { gravity = Gravity.CENTER })
        addView(context.text("New Controller", 17f, bold = true).apply { gravity = Gravity.CENTER })
    }
}
