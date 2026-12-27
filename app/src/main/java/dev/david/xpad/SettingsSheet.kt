package dev.david.xpad

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch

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

/** Whether a stick stays where it is drawn or comes to meet the thumb. */
object FixedSticks {
    private fun prefs(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun on(context: Context) = prefs(context).getBoolean("fixedSticks", false)
    fun set(context: Context, on: Boolean) = prefs(context).edit().putBoolean("fixedSticks", on).apply()
}

class SettingsSheet(context: Context) : Sheet(context, "Settings") {
    private val value = context.text("", 17f, bold = true)
    private val version = context.text("", 17f)
    private val check = context.button("") { onUpdate() }

    var onUpdate: () -> Unit = {}

    /** A null [action] means something is under way. */
    fun update(status: String, action: String?) {
        version.text = status
        check.visibility = if (action == null) View.INVISIBLE else View.VISIBLE
        check.text = action.orEmpty()
    }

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

        val fixed = Switch(context).apply {
            text = "Fixed stick centre"
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = FixedSticks.on(context)
            thumbTintList = ColorStateList.valueOf(INK)
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(BLUE, GREY_TEXT))
            setOnCheckedChangeListener { _, on -> FixedSticks.set(context, on) }
        }
        card.addView(fixed, LinearLayout.LayoutParams(-1, context.px(52)).apply { topMargin = context.px(8) })
        card.addView(context.text("The centre stays where the stick is drawn, so touching off-centre pushes it that way at once. Off, the stick comes to your thumb.", 13f, GREY_TEXT))

        val updates = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        updates.addView(version, LinearLayout.LayoutParams(0, -2, 1f))
        updates.addView(check, LinearLayout.LayoutParams(-2, context.px(44)))
        card.addView(updates, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(10) })
    }

    private fun label(step: Int) {
        value.text = if (step == 0) "Off" else "$step of ${Flick.STEPS}"
    }
}
