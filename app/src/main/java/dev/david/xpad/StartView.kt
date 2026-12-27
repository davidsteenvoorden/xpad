package dev.david.xpad

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/** The first screen: name on the left; Play, the preset picker and the rest on the right. */
@SuppressLint("ViewConstructor")
class StartView(
    context: Context,
    private val layouts: List<Layout>,
    private var selected: Layout,
    private val actions: Callbacks,
) : LinearLayout(context) {
    interface Callbacks {
        fun play(layout: Layout)
        fun select(layout: Layout)
        fun library()
        fun create()
        fun colour(layout: Layout)
        fun connection()
        fun settings()
    }

    private val status = context.text("", 16f, INK)
    private val connectionDetail = context.text("", 12f, INK3)
    private val footnote = context.text("", 12f, INK3)
    private val customs = layouts.filter { !it.builtIn }
    private val segments = layouts.filter { it.builtIn }.map { it.id } + if (customs.isEmpty()) emptyList() else listOf(MINE)
    private val labels = mutableListOf<TextView>()
    private var ground = shell(selected.id)

    init {
        setBackgroundColor(shell(selected.id))
        gravity = Gravity.CENTER_VERTICAL

        val left = LinearLayout(context).apply { orientation = VERTICAL }
        left.addView(context.text("XPAD", 124f, INK).apply {
            typeface = PRINT
            includeFontPadding = false
            letterSpacing = -0.035f
        })
        status.setPadding(0, context.px(6), context.px(12), context.px(6))
        status.setOnClickListener { actions.connection() }
        left.addView(status)
        addView(left, LayoutParams(0, -2, 1f).apply { marginStart = context.px(48) })

        val right = LinearLayout(context).apply { orientation = VERTICAL; setPadding(0, context.px(16), 0, context.px(16)) }

        val play = context.text("PLAY", 30f, INK).apply {
            typeface = PRINT
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { actions.play(selected) }
        }
        play.moulded(CAP, 0x99000000.toInt(), 18)
        right.addView(play, LayoutParams(-1, context.px(64)))

        val heading = LinearLayout(context).apply { gravity = Gravity.BOTTOM }
        heading.addView(context.text("Controller", 13f, INK2, bold = true), LayoutParams(0, -2, 1f))
        heading.addView(context.text("Change colour \u203a", 13f, INK, bold = true).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setPadding(context.px(16), context.px(12), context.px(4), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { actions.colour(selected) }
        })
        right.addView(heading, LayoutParams(-1, -2).apply { topMargin = context.px(4); bottomMargin = context.px(6); marginStart = context.px(4) })
        right.addView(picker(), LayoutParams(-1, context.px(52)))
        footnote.maxLines = 1
        right.addView(footnote, LayoutParams(-2, -2).apply { topMargin = context.px(6); marginStart = context.px(4) })

        val group = LinearLayout(context).apply {
            orientation = VERTICAL
            background = context.round(0x38000000, 18)
        }
        group.addView(row("Controllers", context.text("Preview, edit and build your own.", 12f, INK3)) { actions.library() })
        group.addView(line())
        group.addView(row("New Controller", context.text("Start from an empty screen.", 12f, INK3)) { actions.create() })
        group.addView(line())
        group.addView(row("Connection", connectionDetail) { actions.connection() })
        group.addView(line())
        group.addView(row("Settings", context.text("Flick distance, updates.", 12f, INK3)) { actions.settings() })
        right.addView(group, LayoutParams(-1, -2).apply { topMargin = context.px(12) })

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(right) }
        addView(scroll, LayoutParams(context.px(360), -2).apply { marginEnd = context.px(48) })
        choose(selected, animate = false)
    }

    /** A bank of keys where the chosen one stays pressed in. */
    private fun picker(): View {
        val row = LinearLayout(context)
        for ((i, id) in segments.withIndex()) {
            val label = context.text("", 17f, INK).apply {
                typeface = PRINT
                gravity = Gravity.CENTER
                maxLines = 1
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    // "Mine" picks your newest controller; the library has the rest
                    val layout = if (id == MINE) customs.last() else layouts.first { it.id == id }
                    choose(layout, animate = true)
                    actions.select(layout)
                }
            }
            labels.add(label)
            row.addView(label, LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = context.px(6) })
        }
        return row
    }

    private fun index() = segments.indexOf(if (selected.builtIn) selected.id else MINE).coerceAtLeast(0)

    private fun choose(layout: Layout, animate: Boolean) {
        selected = layout
        val colour = shell(layout.id)
        segments.forEachIndexed { i, id ->
            val on = i == index()
            labels[i].text = when (id) {
                "xbox" -> "XBOX"
                "trackpad" -> "TRACKPAD"
                "desktop" -> "MOUSE"
                else -> "MINE"
            }
            labels[i].setTextColor(if (on) shade(colour, 0.7f) else INK)
            labels[i].isSelected = on
            labels[i].moulded(if (on) INK else CAP, 0x99000000.toInt(), 12, down = on)
        }
        footnote.text = when (layout.id) {
            "xbox" -> "The full pad. Use this one for Bopl."
            "trackpad" -> "Your right thumb aims on a flat pad."
            "desktop" -> "For the desktop: mouse, clicks, Esc, Space."
            else -> layout.name
        }
        // the whole shell takes the colour of what you picked
        ValueAnimator.ofObject(ArgbEvaluator(), ground, colour).apply {
            duration = if (animate) 240 else 0
            addUpdateListener { setBackgroundColor(it.animatedValue as Int) }
            start()
        }
        ground = colour
    }

    private fun row(title: String, detail: TextView, action: () -> Unit): View {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.px(18), context.px(7), context.px(18), context.px(7))
            minimumHeight = context.px(56)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
            pressable(0.98f)
        }
        val words = LinearLayout(context).apply { orientation = VERTICAL }
        words.addView(context.text(title, 17f, INK))
        words.addView(detail)
        row.addView(words, LayoutParams(0, -2, 1f))
        row.addView(context.text("\u203a", 24f, INK3))
        return row
    }

    private fun line() = View(context).apply {
        setBackgroundColor(0x33FFFFFF)
        layoutParams = LayoutParams(-1, 1).apply { marginStart = context.px(18) }
    }

    fun setStatus(label: String, connected: Boolean) {
        // filled = connected, ring = not
        status.text = (if (connected) "\u25cf  " else "\u25cb  ") + label
        status.setTextColor(INK)
        connectionDetail.text = if (connected) label else "Pair or reconnect your PC."
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val cut = insets.displayCutout
        val side = max(cut?.safeInsetLeft ?: 0, cut?.safeInsetRight ?: 0)
        setPadding(side, cut?.safeInsetTop ?: 0, side, cut?.safeInsetBottom ?: 0)
        return insets
    }

    private companion object {
        const val MINE = "mine"
    }
}
