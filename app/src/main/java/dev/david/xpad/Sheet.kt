package dev.david.xpad

import android.content.Context
import android.graphics.Color
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/** A card over a dimmed screen that springs in from the top and returns the same way. */
open class Sheet(context: Context, title: String) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val calm = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    protected val card = LinearLayout(context)
    protected val heading: TextView = context.text(title, 22f, bold = true)

    val isOpen get() = goal == 1f

    init {
        setBackgroundColor(0x99000000.toInt())
        setOnClickListener { close() }
        visibility = View.GONE

        card.orientation = LinearLayout.VERTICAL
        card.isClickable = true
        card.background = context.round(0xF22C2C2E.toInt(), 28, stroke = true)
        card.setPadding(context.px(24), context.px(12), context.px(24), context.px(22))

        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(context.button("\u2715") { close() }.apply { contentDescription = "Close"; setPadding(0, 0, 0, 0) },
            LinearLayout.LayoutParams(context.px(48), context.px(48)))
        card.addView(head)
        addView(card, LayoutParams(context.px(620), -2, Gravity.CENTER))
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        card.layoutParams.width = min(context.px(620), MeasureSpec.getSize(widthSpec) - context.px(32))
        super.onMeasure(widthSpec, heightSpec)
    }

    // --- critically damped spring from wherever it is now ---
    private var value = 0f
    private var velocity = 0f
    private var goal = 0f
    private var last = 0L
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val dt = if (last == 0L) 0.008f else min(0.05f, (now - last) / 1e9f)
            last = now
            val w = (2 * Math.PI / 0.3).toFloat()
            val d = value - goal
            val c = velocity + w * d
            val k = exp(-w * dt)
            value = goal + (d + c * dt) * k
            velocity = (velocity - w * c * dt) * k
            val done = abs(value - goal) < 0.002f && abs(velocity) < 0.02f
            if (done) value = goal
            paintAt(value)
            if (done) { if (goal == 0f) visibility = View.GONE } else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun paintAt(t: Float) {
        alpha = t
        val s = if (calm) 1f else 0.6f + 0.4f * t
        card.scaleX = s
        card.scaleY = s
        card.translationY = if (calm) 0f else -(height / 2f - 40 * dp) * (1 - t) * 0.6f
    }

    private fun animateTo(target: Float) {
        goal = target
        last = 0L
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    fun open() {
        if (visibility != View.VISIBLE) paintAt(0f)
        visibility = View.VISIBLE
        animateTo(1f)
    }

    fun close() = animateTo(0f)

}
