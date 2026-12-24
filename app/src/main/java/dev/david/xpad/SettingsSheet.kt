package dev.david.xpad

import android.content.Context
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.SeekBar

/** How far a flicked mouse pad keeps rolling. */
object Flick {
    const val STEPS = 10
    private const val DEFAULT = 4
    private const val MS_PER_STEP = 55f

    private fun prefs(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun step(context: Context) = prefs(context).getInt("flick", DEFAULT)
    fun set(context: Context, step: Int) = prefs(context).edit().putInt("flick", step).apply()

    /** Time for a flick to lose about two thirds of its speed; 0 turns flick off. */
    fun frictionMs(context: Context) = step(context) * MS_PER_STEP
}

class SettingsSheet(context: Context) : Sheet(context, "Settings") {
    private val value = context.text("", 17f, bold = true)

    init {
        val head = LinearLayout(context)
        head.addView(context.text("Flick distance", 17f), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(value)
        card.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(14) })

        val slider = SeekBar(context).apply {
            max = Flick.STEPS
            progress = Flick.step(context)
            progressTintList = ColorStateList.valueOf(BLUE)
            thumbTintList = ColorStateList.valueOf(INK)
            contentDescription = "Flick distance"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, step: Int, fromUser: Boolean) {
                    label(step)
                    if (fromUser) Flick.set(context, step)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        label(slider.progress)
        card.addView(slider, LinearLayout.LayoutParams(-1, context.px(56)))
        card.addView(context.text("How far the pointer rolls after you let go of a mouse pad. All the way left turns it off.", 13f, GREY_TEXT))
    }

    private fun label(step: Int) {
        value.text = if (step == 0) "Off" else "$step of ${Flick.STEPS}"
    }
}
