package dev.david.xpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Kind { BUTTON, STICK, DPAD, TRIGGER, TRACKPAD, FACE }
enum class Side { LEFT, RIGHT, CENTRE }

/**
 * One thing on a controller, in "design units" on a 360-unit-tall landscape stage.
 * x is the distance of its centre from its side's edge (or from the middle), y from the top.
 */
data class Element(
    var kind: Kind, var side: Side,
    var x: Float, var y: Float, var w: Float, var h: Float,
    var action: String = "",
)

data class Layout(val id: String, var name: String, val builtIn: Boolean, val elements: MutableList<Element>) {
    fun copy(id: String, name: String) =
        Layout(id, name, false, elements.map { it.copy() }.toMutableList())
}

/** Everything a button can be set to send. */
class Action(val id: String, val label: String, val group: String, val code: Int)

object Actions {
    private val pad = listOf(
        "A" to 0, "B" to 1, "X" to 3, "Y" to 4, "LB" to 6, "RB" to 7, "LT" to -1, "RT" to -2,
        "View" to 10, "Menu" to 11, "Guide" to 12, "L3" to 13, "R3" to 14,
    ).map { Action("pad:${it.first.uppercase()}", it.first, "Controller", it.second) }

    private val mouse = listOf(
        Action("mouse:LEFT", "Left Click", "Mouse", 1),
        Action("mouse:RIGHT", "Right Click", "Mouse", 2),
        Action("mouse:MIDDLE", "Middle Click", "Mouse", 4),
        Action("mouse:BACK", "Mouse Back", "Mouse", 8),
        Action("mouse:FORWARD", "Mouse Fwd", "Mouse", 16),
        Action("wheel:UP", "Scroll Up", "Mouse", 1),
        Action("wheel:DOWN", "Scroll Down", "Mouse", -1),
    )

    // HID keyboard usage codes; 0xE0.. are the modifiers
    private val keys = (listOf(
        "Space" to 44, "Enter" to 40, "Esc" to 41, "Tab" to 43, "Shift" to 0xE1, "Ctrl" to 0xE0, "Alt" to 0xE2,
        "Backspace" to 42, "Delete" to 76, "Win" to 0xE3, "Caps" to 57,
        "Up" to 82, "Down" to 81, "Left" to 80, "Right" to 79,
        "Home" to 74, "End" to 77, "PgUp" to 75, "PgDn" to 78, "Insert" to 73, "PrtSc" to 70,
    ) + ('A'..'Z').map { it.toString() to 4 + (it - 'A') } + (1..9).map { "$it" to 29 + it } + ("0" to 39) +
        (1..12).map { "F$it" to 57 + it } +
        listOf("-" to 45, "=" to 46, "[" to 47, "]" to 48, "\\" to 49, ";" to 51, "'" to 52, "`" to 53,
            "," to 54, "." to 55, "/" to 56))
        .map { Action("key:${it.first.uppercase()}", it.first, "Keyboard", it.second) }

    val all = pad + mouse + keys
    private val byId = all.associateBy { it.id }
    operator fun get(id: String) = byId[id]
}

/** The built-in presets, and the player's own controllers saved on the phone. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("layouts", Context.MODE_PRIVATE)

    fun all(): List<Layout> = presets() + custom()

    private fun custom(): List<Layout> {
        val saved = JSONArray(prefs.getString("custom", "[]"))
        return (0 until saved.length()).map { i ->
            val o = saved.getJSONObject(i)
            val list = o.getJSONArray("elements")
            Layout(o.getString("id"), o.getString("name"), false, (0 until list.length()).map { j ->
                val e = list.getJSONObject(j)
                Element(
                    Kind.valueOf(e.getString("kind")), Side.valueOf(e.getString("side")),
                    e.getDouble("x").toFloat(), e.getDouble("y").toFloat(),
                    e.getDouble("w").toFloat(), e.getDouble("h").toFloat(), e.getString("action"),
                )
            }.toMutableList())
        }
    }

    private fun write(layouts: List<Layout>) {
        val out = JSONArray()
        for (l in layouts) out.put(JSONObject().put("id", l.id).put("name", l.name).put("elements", JSONArray().apply {
            for (e in l.elements) put(
                JSONObject().put("kind", e.kind.name).put("side", e.side.name).put("x", e.x.toDouble())
                    .put("y", e.y.toDouble()).put("w", e.w.toDouble()).put("h", e.h.toDouble()).put("action", e.action),
            )
        }))
        prefs.edit().putString("custom", out.toString()).apply()
    }

    fun save(layout: Layout) {
        val list = custom().toMutableList()
        val at = list.indexOfFirst { it.id == layout.id }
        if (at < 0) list.add(layout) else list[at] = layout
        write(list)
    }

    fun delete(id: String) = write(custom().filter { it.id != id })

    fun newId() = "c" + System.currentTimeMillis()

    private fun presets(): List<Layout> {
        fun left(kind: Kind, x: Float, y: Float, w: Float, h: Float = w, action: String = "") =
            Element(kind, Side.LEFT, x, y, w, h, action)
        fun right(kind: Kind, x: Float, y: Float, w: Float, h: Float = w, action: String = "") =
            Element(kind, Side.RIGHT, x, y, w, h, action)
        fun mid(kind: Kind, x: Float, y: Float, w: Float, h: Float = w, action: String = "") =
            Element(kind, Side.CENTRE, x, y, w, h, action)

        fun shoulders() = listOf(
            left(Kind.TRIGGER, 68f, 38f, 108f, 56f, "pad:LT"), left(Kind.BUTTON, 184f, 38f, 100f, 56f, "pad:LB"),
            right(Kind.BUTTON, 184f, 38f, 100f, 56f, "pad:RB"), right(Kind.TRIGGER, 68f, 38f, 108f, 56f, "pad:RT"),
        )
        fun system() = listOf(
            mid(Kind.BUTTON, -59f, 168f, 46f, action = "pad:VIEW"), mid(Kind.BUTTON, 0f, 168f, 56f, action = "pad:GUIDE"),
            mid(Kind.BUTTON, 59f, 168f, 46f, action = "pad:MENU"),
        )
        fun clicks() = listOf(
            left(Kind.BUTTON, 236f, 122f, 52f, action = "pad:L3"), right(Kind.BUTTON, 236f, 122f, 52f, action = "pad:R3"),
        )

        val xbox = shoulders() + system() + clicks() + listOf(
            left(Kind.STICK, 108f, 168f, 128f, action = "L"), right(Kind.STICK, 234f, 282f, 128f, action = "R"),
            left(Kind.DPAD, 234f, 282f, 128f), right(Kind.FACE, 108f, 168f, 176f),
        )
        val trackpad = shoulders() + system() + clicks() + listOf(
            left(Kind.STICK, 108f, 168f, 128f, action = "L"), left(Kind.DPAD, 234f, 282f, 128f),
            right(Kind.FACE, 108f, 150f, 160f), right(Kind.TRACKPAD, 266f, 280f, 180f, 140f, "R"),
        )
        val desktop = listOf(
            left(Kind.BUTTON, 50f, 110f, 64f, action = "key:ESC"), left(Kind.BUTTON, 132f, 110f, 64f, action = "key:TAB"),
            left(Kind.BUTTON, 214f, 110f, 64f, action = "key:ENTER"),
            left(Kind.BUTTON, 80f, 204f, 128f, 72f, "mouse:LEFT"), left(Kind.BUTTON, 218f, 204f, 128f, 72f, "mouse:RIGHT"),
            left(Kind.BUTTON, 149f, 300f, 266f, 64f, "key:SPACE"),
            right(Kind.TRACKPAD, 184f, 200f, 336f, 270f, "mouse"),
        )
        return listOf(
            Layout("xbox", "Xbox", true, xbox.toMutableList()),
            Layout("trackpad", "Trackpad Aim", true, trackpad.toMutableList()),
            Layout("desktop", "Mouse & Keys", true, desktop.toMutableList()),
        )
    }
}
