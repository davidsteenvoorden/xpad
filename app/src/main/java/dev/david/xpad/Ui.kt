package dev.david.xpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.graphics.drawable.LayerDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView

/** The few shared pieces of the app's look. */
fun Context.px(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.round(colour: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
    setColor(colour)
    cornerRadius = px(radius).toFloat()
    if (stroke) setStroke(px(1), 0x24FFFFFF)
}

fun Context.text(value: String, size: Float, colour: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(colour)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
}

/** Scales down the instant it is touched, eases back on release. */
fun View.pressable(amount: Float = 0.96f) {
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { v.animate().cancel(); v.scaleX = amount; v.scaleY = amount }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(200)
        }
        false
    }
}

fun Context.button(label: String, fill: Int = 0x24FFFFFF, action: () -> Unit = {}) = Button(this).apply {
    text = label
    textSize = 15f
    isAllCaps = false
    setTextColor(Color.WHITE)
    stateListAnimator = null
    minWidth = 0
    minimumWidth = px(44)
    setPadding(px(14), 0, px(14), 0)
    background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), round(fill, 24), null)
    setOnClickListener { action() }
    pressable()
}

const val INK = -1
const val INK2 = 0xF0FFFFFF.toInt()
const val INK3 = 0xD1FFFFFF.toInt()
const val CAP = 0xFF18161C.toInt()       // the black plastic of the keys
const val BLUE = 0xFF0071E3.toInt()
const val GREY_TEXT = 0xFFAEAEB2.toInt()

/** Each controller has its own shell colour, so you know which one you are holding. */
fun shell(id: String) = Colours.picked[id] ?: defaultShell(id)

fun defaultShell(id: String) = when (id) {
    "xbox" -> 0xFF962B1C.toInt()         // tomato
    "trackpad" -> 0xFF2438A8.toInt()     // ultramarine
    "desktop" -> 0xFF0E5C57.toInt()      // bottle green
    else -> 0xFF5B2468.toInt()           // plum: your own
}

/** The colours you picked, by controller. */
object Colours {
    val picked = HashMap<String, Int>()

    /** All dark enough for white lettering, all light enough for the black keys. */
    val choices = listOf(
        "Tomato" to 0xFF962B1C, "Orange" to 0xFFA84A00, "Mustard" to 0xFF80600A, "Leaf" to 0xFF2F6B1E,
        "Bottle green" to 0xFF0E5C57, "Sky" to 0xFF0B5C8A, "Ultramarine" to 0xFF2438A8, "Purple" to 0xFF44309B,
        "Plum" to 0xFF5B2468, "Raspberry" to 0xFFA01F5C, "Slate" to 0xFF35566B, "Graphite" to 0xFF4A4A55,
    ).map { it.first to it.second.toInt() }

    private fun prefs(context: Context) = context.getSharedPreferences("colours", Context.MODE_PRIVATE)

    fun load(context: Context) {
        picked.clear()
        prefs(context).all.forEach { (id, colour) -> if (colour is Int) picked[id] = colour }
    }

    fun set(context: Context, id: String, colour: Int) {
        picked[id] = colour
        prefs(context).edit().putInt(id, colour).apply()
    }
}

fun shade(colour: Int, keep: Float): Int {
    fun part(shift: Int) = ((colour ushr shift and 0xFF) * keep).toInt() shl shift
    return (0xFF shl 24) or part(16) or part(8) or part(0)
}

/** Condensed and heavy, like lettering printed on a controller. */
val PRINT: Typeface = Typeface.create(Typeface.create("sans-serif-condensed", Typeface.NORMAL), 900, false)

/** A key with a visible side: it sinks when pressed, or stays down while [down] is set. */
fun View.moulded(cap: Int, lip: Int, radius: Int = 16, down: Boolean = false) {
    val travel = context.px(5)
    fun draw(sunk: Boolean) {
        val top = if (sunk) travel - context.px(1) else 0
        background = LayerDrawable(arrayOf(context.round(lip, radius), context.round(cap, radius))).apply {
            setLayerInset(0, 0, travel, 0, 0)
            setLayerInset(1, 0, top, 0, travel - top)
        }
        // the lettering rides on the cap
        setPadding(paddingLeft, top, paddingRight, travel - top)
    }
    draw(down)
    setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> draw(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draw(down)
        }
        false
    }
}
