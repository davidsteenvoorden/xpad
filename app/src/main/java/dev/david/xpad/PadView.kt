package dev.david.xpad

import kotlin.math.exp
import android.view.Choreographer
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.provider.Settings
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.*

/** Where the controller's input goes. */
interface Output {
    fun gamepad(report: ByteArray)
    fun keys(report: ByteArray)
    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int)
}

/**
 * Draws a [Layout] by hand and either plays it, edits it (drag to move, corner handle to
 * resize) or shows it as a thumbnail.
 */
@SuppressLint("ViewConstructor")
class PadView(context: Context, private val layout: Layout, private val mode: Mode) : View(context) {
    enum class Mode { PLAY, EDIT, PREVIEW }

    var output: Output? = null
    var onStatusTap: () -> Unit = {}
    var onHomeTap: () -> Unit = {}
    var onSelect: () -> Unit = {}
    var statusText = "Not Connected"; set(v) { field = v; invalidate() }
    var connected = false; set(v) { field = v; invalidate() }
    var dirty = false; private set
    var selected: Element? = null; private set

    private class Ctl(val el: Element) {
        val rect = RectF()
        var pointers = 0
        var releasedAt = 0L
        val down get() = pointers > 0
        // stick: base offset and knob offset, pixels
        var bx = 0f; var by = 0f; var kx = 0f; var ky = 0f
        var fromBx = 0f; var fromBy = 0f; var fromKx = 0f; var fromKy = 0f
        var value = 0f                        // trigger pull
        var startX = 0f; var startY = 0f
        var lastX = 0f; var lastY = 0f; var travelled = 0f; var downAt = 0L
        var outX = 0f; var outY = 0f          // stick / trackpad-as-stick position
        var dirX = 0; var dirY = 0            // d-pad
    }

    /** A round A/B/X/Y target: a button of its own or a quarter of the cluster. */
    private class Face(val owner: Ctl, val action: String, val cluster: Boolean) {
        val rect = RectF()
        var pointers = 0
        var releasedAt = 0L
    }

    private var ctls = listOf<Ctl>()
    private var faces = listOf<Face>()

    private val shellColour = shell(layout.id)
    private val ground = shade(shellColour, 0.78f)
    private val lip = shade(shellColour, 0.34f)
    private val well = shade(shellColour, 0.48f)
    private var u = 1f
    private var x0 = 0f; private var x1 = 0f; private var y0 = 0f
    private var insets: WindowInsets? = null

    private val fingers = SparseArray<Ctl>()
    private val faceUnder = SparseArray<Face?>()     // fingers that started on a face button
    private var click = false
    private var wheel = 0                             // scroll notches not yet sent
    private var scrolling = false
    private val scroller = object : Runnable {
        override fun run() {
            val turn = ctls.filter { it.down && it.el.kind == Kind.BUTTON }
                .sumOf { c -> Actions[c.el.action]?.takeIf { c.el.action.startsWith("wheel:") }?.code ?: 0 }
            scrolling = turn != 0
            if (!scrolling) return
            wheel += turn
            emit()
            postDelayed(this, 90)
        }
    }
    private var moveX = 0f; private var moveY = 0f   // mouse movement not yet sent

    // Flick: a mouse pad keeps rolling like a trackball, as on the Steam Controller.
    private class Sample(val at: Long, val x: Float, val y: Float)
    private val samples = ArrayDeque<Sample>()        // the flicking finger's last moments
    private var glideX = 0f; private var glideY = 0f   // design units per ms
    private var gliding: Ctl? = null
    private var friction = 0f                          // from Settings
    private var glideAt = 0L
    private var rolled = 0f                            // since the last haptic tick
    private val glide = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (gliding == null) return
            val at = now / 1_000_000
            val dt = (at - glideAt).coerceIn(0L, 50L).toFloat()
            glideAt = at
            val keep = exp(-dt / friction)
            // the exact distance covered while slowing down over this frame
            val reach = friction * (1 - keep)
            moveX += glideX * reach * MOUSE_SPEED
            moveY += glideY * reach * MOUSE_SPEED
            rolled += hypot(glideX, glideY) * reach
            glideX *= keep
            glideY *= keep
            if (rolled >= TICK_EVERY) {
                rolled %= TICK_EVERY
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            emit()
            if (hypot(glideX, glideY) < STOP_SPEED) stopGlide()
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Starts rolling if the finger was still moving fast when it lifted. */
    private fun flick(c: Ctl) {
        val now = SystemClock.uptimeMillis()
        friction = Flick.frictionMs(context)
        if (friction == 0f) return
        val last = samples.lastOrNull() ?: return
        if (now - last.at > REST_MS) return            // it stopped first, then lifted
        val first = samples.firstOrNull { last.at - it.at <= SAMPLE_MS } ?: return
        val time = (last.at - first.at).toFloat()
        if (time < 8) return
        var x = (last.x - first.x) / u / time
        var y = (last.y - first.y) / u / time
        val speed = hypot(x, y)
        if (speed < FLICK_SPEED) return
        if (speed > TOP_SPEED) { x *= TOP_SPEED / speed; y *= TOP_SPEED / speed }
        glideX = x
        glideY = y
        gliding = c
        rolled = 0f
        glideAt = now
        Choreographer.getInstance().postFrameCallback(glide)
    }

    private fun stopGlide() {
        gliding = null
        Choreographer.getInstance().removeFrameCallback(glide)
    }

    private val status = RectF()
    private val home = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val dashes = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    private val path = Path()
    private val calm = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    init {
        isHapticFeedbackEnabled = mode != Mode.PREVIEW
        contentDescription = "${layout.name} controller"
        rebuild()
    }

    private fun rebuild() {
        ctls = layout.elements.map { Ctl(it) }
        faces = ctls.flatMap { c ->
            when {
                c.el.kind == Kind.FACE -> listOf("pad:Y", "pad:X", "pad:B", "pad:A").map { Face(c, it, true) }
                c.el.kind == Kind.BUTTON && c.el.action in FACE_COLOURS -> listOf(Face(c, c.el.action, false))
                else -> emptyList()
            }
        }
        arrange()
    }

    // ---------------------------------------------------------------- layout

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        this.insets = insets
        arrange()
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        insets = rootWindowInsets
        arrange()
    }

    private val stageWidth get() = (x1 - x0) / u

    private fun arrange() {
        if (width == 0 || height == 0) return
        if (mode == Mode.PREVIEW) {
            u = min(width / 844f, height / 380f)
            x0 = 0f; x1 = width.toFloat(); y0 = (height - 360 * u) / 2
        } else {
            val cut = insets?.displayCutout
            val side = max(cut?.safeInsetLeft ?: 0, cut?.safeInsetRight ?: 0).toFloat()
            val top = (cut?.safeInsetTop ?: 0).toFloat()
            val bottom = (cut?.safeInsetBottom ?: 0).toFloat()
            u = min((width - 2 * side) / 780f, (height - top - bottom) / 360f)
            x0 = side; x1 = width - side
            y0 = top + (height - top - bottom - 360 * u) / 2
        }
        for (c in ctls) place(c)

        if (mode == Mode.PLAY) {
            // Keep the system's back swipe from stealing thumbs at the screen edges.
            val strip = (48 * resources.displayMetrics.density).toInt()
            val tall = (200 * resources.displayMetrics.density).toInt()
            systemGestureExclusionRects =
                listOf(Rect(0, height - tall, strip, height), Rect(width - strip, height - tall, width, height))
        }
        invalidate()
    }

    private fun centreX(e: Element) = when (e.side) {
        Side.LEFT -> x0 + e.x * u
        Side.RIGHT -> x1 - e.x * u
        Side.CENTRE -> (x0 + x1) / 2 + e.x * u
    }

    private fun place(c: Ctl) {
        val cx = centreX(c.el); val cy = y0 + c.el.y * u
        val hw = c.el.w * u / 2; val hh = c.el.h * u / 2
        c.rect.set(cx - hw, cy - hh, cx + hw, cy + hh)
        for (f in faces) if (f.owner === c) {
            if (!f.cluster) { f.rect.set(c.rect); continue }
            val k = c.rect.width() / 176
            val (l, t) = when (f.action) {
                "pad:Y" -> 56f to 0f; "pad:X" -> 0f to 56f; "pad:B" -> 112f to 56f; else -> 56f to 112f
            }
            f.rect.set(c.rect.left + l * k, c.rect.top + t * k, c.rect.left + (l + 64) * k, c.rect.top + (t + 64) * k)
        }
    }

    // ---------------------------------------------------------------- editing

    fun add(kind: Kind, action: String) {
        val (w, h) = when (kind) {
            Kind.BUTTON -> 64f to 64f
            Kind.STICK, Kind.DPAD -> 128f to 128f
            Kind.TRIGGER -> 108f to 56f
            Kind.TRACKPAD -> 190f to 150f
            Kind.FACE -> 176f to 176f
        }
        val e = Element(kind, Side.CENTRE, 0f, 220f, w, h, action)
        layout.elements.add(e)
        changed(e)
    }

    fun remove() {
        layout.elements.remove(selected ?: return)
        changed(null)
    }

    fun assign(action: String) {
        val e = selected ?: return
        e.action = action
        changed(e)
    }

    fun duplicate() {
        val from = selected ?: return
        val e = from.copy(x = if (from.side == Side.CENTRE) from.x + 40 else from.x + 28, y = min(from.y + 28, 330f))
        layout.elements.add(e)
        changed(e)
    }

    fun grow(factor: Float) {
        val e = selected ?: return
        resize(e, e.w * factor, e.h * factor)
        changed(e)
    }

    private fun resize(e: Element, w: Float, h: Float) {
        if (e.kind == Kind.TRACKPAD) {
            e.w = w.coerceIn(80f, 420f); e.h = h.coerceIn(60f, 340f)
        } else {
            val k = (w / e.w).coerceIn(36f / min(e.w, e.h), 260f / max(e.w, e.h))
            e.w *= k; e.h *= k
        }
    }

    private fun changed(select: Element?) {
        dirty = true
        selected = select
        rebuild()
        onSelect()
    }

    /** Is the selection up where the editor's toolbar sits? */
    fun selectionNearTop() = selected?.let { it.y - it.h / 2 < 70 && abs(centreX(it) - (x0 + x1) / 2) < 260 * u } ?: false

    private var dragging = false
    private var resizing = false
    private var grabX = 0f; private var grabY = 0f

    private fun edit(e: MotionEvent) {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val sel = ctls.firstOrNull { it.el === selected }
                resizing = sel != null && hypot(x - sel.rect.right, y - sel.rect.bottom) <= 26 * u
                val hit = if (resizing) sel else ctls.lastOrNull { inside(it.rect, x, y, 6 * u) }
                selected = hit?.el
                dragging = hit != null
                if (hit != null) {
                    grabX = x - hit.rect.centerX(); grabY = y - hit.rect.centerY()
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                onSelect()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val c = ctls.firstOrNull { it.el === selected } ?: return
                if (!dragging) return
                val el = c.el
                if (resizing) {
                    val w = abs(x - c.rect.centerX()) * 2 / u
                    val h = abs(y - c.rect.centerY()) * 2 / u
                    if (el.kind == Kind.TRACKPAD) resize(el, snap(w), snap(h))
                    else resize(el, snap(el.w * max(w / el.w, h / el.h)), 0f)
                } else {
                    val cx = ((x - grabX - x0) / u).coerceIn(el.w / 2, stageWidth - el.w / 2)
                    val cy = ((y - grabY - y0) / u).coerceIn(min(el.h / 2, 180f), max(360 - el.h / 2, 180f))
                    el.side = when {
                        cx < stageWidth * 0.36f -> Side.LEFT
                        cx > stageWidth * 0.64f -> Side.RIGHT
                        else -> Side.CENTRE
                    }
                    el.x = snap(
                        when (el.side) {
                            Side.LEFT -> cx
                            Side.RIGHT -> stageWidth - cx
                            Side.CENTRE -> cx - stageWidth / 2
                        },
                    )
                    el.y = snap(cy)
                }
                dirty = true
                place(c)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; onSelect() }
        }
    }

    private fun snap(v: Float) = (v / 4).roundToInt() * 4f

    // ---------------------------------------------------------------- playing

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.PREVIEW) return false
        if (mode == Mode.EDIT) { edit(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // deliver moves as the panel samples them, not once per frame
                if (e.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e)
                val i = e.actionIndex
                press(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                drag(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> releaseAll()
            else -> return true
        }
        emit()
        return true
    }

    private fun press(id: Int, x: Float, y: Float) {
        if (status.contains(x, y)) { onStatusTap(); return }
        if (home.contains(x, y)) { onHomeTap(); return }

        faceAt(x, y)?.let { faceUnder.put(id, null); roll(id, it); return }

        val slop = 6 * u
        val c = ctls.lastOrNull {
            val free = !it.down
            when (it.el.kind) {
                Kind.FACE -> false
                Kind.BUTTON -> it.el.action !in FACE_COLOURS &&
                    if (it.el.w == it.el.h) hypot(x - it.rect.centerX(), y - it.rect.centerY()) <= it.rect.width() / 2 + slop
                    else inside(it.rect, x, y, slop)
                Kind.STICK -> free && hypot(x - it.rect.centerX(), y - it.rect.centerY()) <= it.rect.width() / 2 + 10 * u
                Kind.TRACKPAD -> free && inside(it.rect, x, y, 0f)
                Kind.DPAD, Kind.TRIGGER -> free && inside(it.rect, x, y, slop)
            }
        } ?: return

        fingers.put(id, c)
        hold(c)
        c.startX = x; c.startY = y; c.lastX = x; c.lastY = y
        c.travelled = 0f; c.downAt = SystemClock.uptimeMillis()
        if (c.el.kind == Kind.TRACKPAD && c.el.action == "mouse") {
            // a finger on the rolling pad stops it, and that touch is not a click
            if (gliding != null) c.travelled = TAP_TRAVEL
            stopGlide()
            samples.clear()
            samples.addLast(Sample(c.downAt, x, y))
        }
        when (c.el.kind) {
            Kind.TRIGGER -> c.value = 1f
            Kind.STICK -> {
                // unless the centre is fixed, the base comes to the thumb, so touching never jolts the aim
                var dx = x - c.rect.centerX(); var dy = y - c.rect.centerY()
                val d = hypot(dx, dy); val most = if (FixedSticks.on(context)) 0f else c.rect.width() * 0.16f
                if (d > most) { dx *= most / d; dy *= most / d }
                c.bx = dx; c.by = dy
                aim(c, x, y)
            }
            Kind.DPAD -> point(c, x, y)
            Kind.BUTTON -> if (c.el.action.startsWith("wheel:") && !scrolling) post(scroller)
            else -> {}
        }
    }

    private fun drag(id: Int, x: Float, y: Float) {
        if (faceUnder.indexOfKey(id) >= 0) return roll(id, faceAt(x, y))
        val c = fingers.get(id) ?: return
        when (c.el.kind) {
            Kind.TRIGGER -> c.value = (1f - (y - c.startY - 8 * u) / (90 * u)).coerceIn(0f, 1f)
            Kind.STICK -> aim(c, x, y)
            Kind.DPAD -> point(c, x, y)
            Kind.TRACKPAD -> {
                val dx = x - c.lastX; val dy = y - c.lastY
                c.lastX = x; c.lastY = y
                c.travelled += hypot(dx, dy) / u
                if (c.el.action == "mouse") {
                    moveX += dx / u * MOUSE_SPEED
                    moveY += dy / u * MOUSE_SPEED
                    val now = SystemClock.uptimeMillis()
                    samples.addLast(Sample(now, x, y))
                    while (samples.size > 1 && now - samples.first().at > SAMPLE_MS) samples.removeFirst()
                } else deflect(c, x - c.startX, y - c.startY, min(c.rect.width(), c.rect.height()) * 0.32f)
            }
            else -> return
        }
        invalidate()
    }

    private fun release(id: Int) {
        if (faceUnder.indexOfKey(id) >= 0) { roll(id, null); faceUnder.remove(id); return }
        val c = fingers.get(id) ?: return
        fingers.remove(id)
        c.pointers--
        if (c.down) return
        c.releasedAt = SystemClock.uptimeMillis()
        if (c.el.kind == Kind.TRACKPAD && c.el.action == "mouse" && c.travelled < TAP_TRAVEL && c.releasedAt - c.downAt < 220) {
            click = true                        // tap to click
            postDelayed({ click = false; emit() }, 30)
        } else if (c.el.kind == Kind.TRACKPAD && c.el.action == "mouse") flick(c)
        // the PC sees neutral at once; only the picture springs back
        c.fromBx = c.bx; c.fromBy = c.by; c.fromKx = c.kx; c.fromKy = c.ky
        c.value = 0f; c.outX = 0f; c.outY = 0f; c.dirX = 0; c.dirY = 0
        invalidate()
    }

    fun releaseAll() {
        if (mode != Mode.PLAY) return
        while (fingers.size() > 0) release(fingers.keyAt(0))
        while (faceUnder.size() > 0) release(faceUnder.keyAt(0))
        stopGlide()                                    // nothing keeps moving once you leave
        click = false
        emit()
    }

    /** Rebuild all three reports from what is being held, so two elements can share an action. */
    private fun emit() {
        val out = output ?: return
        val pad = Gamepad()
        var mouse = if (click) 1 else 0
        var mods = 0
        val keys = mutableListOf<Int>()

        fun apply(id: String) {
            val a = Actions[id] ?: return
            if (id.startsWith("wheel:")) return          // handled by the scroller
            when (a.group) {
                "Controller" -> when (a.code) {
                    -1 -> pad.lt = 1f
                    -2 -> pad.rt = 1f
                    else -> pad.buttons = pad.buttons or (1 shl a.code)
                }
                "Mouse" -> mouse = mouse or a.code
                else -> if (a.code >= 0xE0) mods = mods or (1 shl (a.code - 0xE0)) else keys.add(a.code)
            }
        }
        fun stick(side: String, x: Float, y: Float) {
            if (side == "L" && hypot(x, y) > hypot(pad.lx, pad.ly)) { pad.lx = x; pad.ly = y }
            if (side == "R" && hypot(x, y) > hypot(pad.rx, pad.ry)) { pad.rx = x; pad.ry = y }
        }

        for (f in faces) if (f.pointers > 0) apply(f.action)
        for (c in ctls) if (c.down) when (c.el.kind) {
            Kind.BUTTON -> apply(c.el.action)
            Kind.TRIGGER -> if (c.el.action == "pad:LT") pad.lt = max(pad.lt, c.value) else pad.rt = max(pad.rt, c.value)
            Kind.STICK, Kind.TRACKPAD ->
                if (c.el.action == "wasd") {
                    directions("wasd", if (abs(c.outX) > 0.35f) sign(c.outX).toInt() else 0,
                        if (abs(c.outY) > 0.35f) sign(c.outY).toInt() else 0, keys)
                } else stick(c.el.action, c.outX, c.outY)
            Kind.DPAD ->
                if (c.el.action.isEmpty()) pad.hat = hat(c.dirX, c.dirY)
                else directions(c.el.action, c.dirX, c.dirY, keys)
            Kind.FACE -> {}
        }

        out.gamepad(pad.report())
        val report = ByteArray(7)
        report[0] = mods.toByte()
        keys.distinct().take(6).forEachIndexed { i, k -> report[i + 1] = k.toByte() }
        out.keys(report)
        val dx = moveX.toInt(); val dy = moveY.toInt()
        moveX -= dx; moveY -= dy
        out.mouse(mouse, dx, dy, wheel)
        wheel = 0
    }

    /** A stick or D-pad set to press W A S D or the arrow keys. */
    private fun directions(set: String, x: Int, y: Int, into: MutableList<Int>) {
        val (up, left, down, right) = if (set == "wasd") listOf(26, 4, 22, 7) else listOf(82, 80, 81, 79)
        if (y < 0) into.add(up)
        if (y > 0) into.add(down)
        if (x < 0) into.add(left)
        if (x > 0) into.add(right)
    }

    /** HID hat: 0 = up, then clockwise in eighths. */
    private fun hat(x: Int, y: Int) =
        if (x == 0 && y == 0) Gamepad.HAT_NONE else (atan2(x.toDouble(), -y.toDouble()) / (PI / 4)).roundToInt().mod(8)

    private fun hold(c: Ctl) {
        c.pointers++
        if (c.pointers == 1) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        invalidate()
    }

    private fun inside(r: RectF, x: Float, y: Float, slop: Float) =
        x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop

    private fun faceAt(x: Float, y: Float): Face? = faces
        .minByOrNull { hypot(x - it.rect.centerX(), y - it.rect.centerY()) }
        ?.takeIf { hypot(x - it.rect.centerX(), y - it.rect.centerY()) <= it.rect.width() / 2 + 8 * u }

    /** Move one finger's hold from whatever face button it had to [now], so a thumb can roll. */
    private fun roll(id: Int, now: Face?) {
        val before = faceUnder.get(id)
        if (before === now) return
        if (before != null && --before.pointers == 0) before.releasedAt = SystemClock.uptimeMillis()
        if (now != null && now.pointers++ == 0) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        faceUnder.put(id, now)
        invalidate()
    }

    private fun aim(c: Ctl, x: Float, y: Float) {
        val base = c.rect.width() / 2
        val reach = base - base * 62 / 128 * 0.6f
        var dx = x - c.rect.centerX() - c.bx; var dy = y - c.rect.centerY() - c.by
        val d = hypot(dx, dy)
        if (d > reach) { dx *= reach / d; dy *= reach / d }
        c.kx = dx; c.ky = dy
        deflect(c, dx, dy, reach)
    }

    /** Radial dead zone, rescaled so movement starts from zero. */
    private fun deflect(c: Ctl, dx: Float, dy: Float, reach: Float) {
        val m = hypot(dx, dy)
        val n = min(1f, m / reach)
        val out = if (n < DEAD_ZONE) 0f else (n - DEAD_ZONE) / (1 - DEAD_ZONE)
        c.outX = if (m > 0) dx / m * out else 0f
        c.outY = if (m > 0) dy / m * out else 0f
    }

    private fun point(c: Ctl, x: Float, y: Float) {
        val dx = x - c.rect.centerX(); val dy = y - c.rect.centerY()
        var h = 0; var v = 0
        if (hypot(dx, dy) >= c.rect.width() * 0.11f) {
            val octant = (atan2(dy, dx) / (PI / 4)).roundToInt().mod(8)   // 0 = right, clockwise
            h = when (octant) { 0, 1, 7 -> 1; 3, 4, 5 -> -1; else -> 0 }
            v = when (octant) { 1, 2, 3 -> 1; 5, 6, 7 -> -1; else -> 0 }
        }
        if (h != c.dirX || v != c.dirY) {
            c.dirX = h; c.dirY = v
            if (h != 0 || v != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
    }

    // ---------------------------------------------------------------- drawing

    /** 1 while held, then eases to 0 after release. */
    private fun glow(down: Boolean, releasedAt: Long): Float {
        if (down) return 1f
        val t = 1f - (SystemClock.uptimeMillis() - releasedAt) / RELEASE_MS
        if (t <= 0f) return 0f
        postInvalidateOnAnimation()
        return t * t * t
    }

    override fun onDraw(canvas: Canvas) {
        if (mode != Mode.PREVIEW) canvas.drawColor(ground)
        for (c in ctls) {
            val g = glow(c.down, c.releasedAt)
            when (c.el.kind) {
                Kind.BUTTON -> if (c.el.action !in FACE_COLOURS) drawButton(canvas, c, g)
                Kind.TRIGGER -> drawTrigger(canvas, c, g)
                Kind.STICK -> drawStick(canvas, c, g)
                Kind.DPAD -> drawDpad(canvas, c, g)
                Kind.TRACKPAD -> drawTrackpad(canvas, c, g)
                Kind.FACE -> {}
            }
        }
        for (f in faces) drawFace(canvas, f)
        if (mode == Mode.PLAY) drawTopBar(canvas)
        if (mode == Mode.EDIT) {
            if (ctls.isEmpty()) label(canvas, "Tap Add to place your first control", (x0 + x1) / 2, y0 + 180 * u, 20f, INK2, PRINT)
            drawSelection(canvas)
        }
    }

    /** A moulded key: its side stays put while the cap, and what is printed on it, travels down. */
    private inline fun key(canvas: Canvas, r: RectF, radius: Float, g: Float, fill: Int, print: () -> Unit) {
        val depth = 6 * u
        paint.style = Paint.Style.FILL
        paint.color = lip
        canvas.drawRoundRect(r.left, r.top + depth, r.right, r.bottom + depth, radius, radius, paint)
        canvas.save()
        canvas.translate(0f, (depth - u) * g)
        paint.color = fill
        canvas.drawRoundRect(r, radius, radius, paint)
        print()
        canvas.restore()
    }

    /** A dish pressed into the shell, with the shadow its top edge casts. */
    private fun dish(canvas: Canvas, r: RectF, radius: Float) {
        paint.style = Paint.Style.FILL
        paint.color = lip
        canvas.drawRoundRect(r, radius, radius, paint)
        paint.color = well
        canvas.save()
        path.reset()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.clipPath(path)
        canvas.drawRoundRect(r.left, r.top + 7 * u, r.right, r.bottom + 7 * u, radius, radius, paint)
        canvas.restore()
    }

    private fun drawFace(canvas: Canvas, f: Face) {
        val g = glow(f.pointers > 0, f.releasedAt)
        val colour = FACE_COLOURS.getValue(f.action)
        key(canvas, f.rect, f.rect.width() / 2, g, blend(CAP, colour, g)) {
            label(canvas, Actions[f.action]!!.label, f.rect.centerX(), f.rect.centerY(),
                f.rect.height() / u * 0.46f, blend(colour, CAP, g), PRINT)
        }
    }

    private fun drawButton(canvas: Canvas, c: Ctl, g: Float) {
        val round = c.el.w == c.el.h
        val radius = if (round) c.rect.width() / 2 else min(18 * u, c.rect.height() / 2)
        key(canvas, c.rect, radius, g, blend(CAP, PRESSED, g)) {
            if (c.el.action in ICONS) icon(canvas, c)
            else fitted(canvas, (Actions[c.el.action]?.label ?: "?").uppercase(), c.rect, min(24f, c.el.h * 0.36f))
        }
        if (c.el.action in ICONS) {
            label(canvas, Actions[c.el.action]!!.label.uppercase(), c.rect.centerX(), c.rect.bottom + 17 * u, 12f, INK2, PRINT)
        }
    }

    private fun fitted(canvas: Canvas, s: String, r: RectF, size: Float) {
        text.typeface = PRINT
        text.textSize = size * u
        val w = text.measureText(s)
        val room = r.width() * 0.86f
        label(canvas, s, r.centerX(), r.centerY(), if (w > room) size * room / w else size, WHITE, PRINT)
    }

    private fun drawTrigger(canvas: Canvas, c: Ctl, g: Float) {
        val radius = min(18 * u, c.rect.height() / 2)
        key(canvas, c.rect, radius, g, blend(CAP, PRESSED, g)) {
            if (c.value > 0) {
                path.reset()
                path.addRoundRect(c.rect, radius, radius, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(path)
                paint.color = shellColour
                canvas.drawRect(c.rect.left, c.rect.top, c.rect.left + c.rect.width() * c.value, c.rect.bottom, paint)
                canvas.restore()
            }
            val percent = if (c.value > 0) "  ${(c.value * 100).roundToInt()}%" else ""
            fitted(canvas, (Actions[c.el.action]?.label ?: "") + percent, c.rect, min(24f, c.el.h * 0.4f))
        }
    }

    private fun drawStick(canvas: Canvas, c: Ctl, g: Float) {
        var bx = c.bx; var by = c.by; var kx = c.kx; var ky = c.ky
        if (!c.down) {
            // critically damped spring, response 0.22 s
            val w = 2 * PI.toFloat() / 0.22f
            val t = (SystemClock.uptimeMillis() - c.releasedAt) / 1000f
            val left = if (calm || c.releasedAt == 0L) 0f else (1 + w * t) * exp(-w * t)
            if (left > 0.002f) postInvalidateOnAnimation()
            bx = c.fromBx * left; by = c.fromBy * left; kx = c.fromKx * left; ky = c.fromKy * left
        }
        val base = c.rect.width() / 2
        val knob = base * 62 / 128
        val round = RectF(c.rect).apply { offset(bx, by) }
        dish(canvas, round, base)
        val x = round.centerX() + kx; val y = round.centerY() + ky
        val cap = RectF(x - knob, y - knob, x + knob, y + knob)
        key(canvas, cap, knob, g, blend(CAP, PRESSED, g)) {
            // the raised ring a thumb rests inside
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * u
            paint.color = 0x2EFFFFFF
            canvas.drawCircle(x, y, knob * 0.7f, paint)
            label(canvas, if (c.el.action == "wasd") "WASD" else c.el.action, x, y, c.el.w * 0.13f, INK2, PRINT)
        }
    }

    private fun drawTrackpad(canvas: Canvas, c: Ctl, g: Float) {
        dish(canvas, c.rect, 30 * u)
        paint.style = Paint.Style.FILL
        paint.color = 0x24FFFFFF
        val gap = 18 * u
        var y = c.rect.top + gap
        var row = 0
        while (y < c.rect.bottom - gap / 2) {
            var x = c.rect.left + gap + if (row % 2 == 0) 0f else gap / 2
            while (x < c.rect.right - gap / 2) {
                val near = c.down && hypot(x - c.lastX, y - c.lastY) < 40 * u
                canvas.drawCircle(x, y, if (near) 4.5f * u else 1.6f * u, paint)
                x += gap
            }
            y += gap * 0.87f
            row++
        }
        val name = when (c.el.action) { "mouse" -> "MOUSE"; "wasd" -> "WASD"; "L" -> "LEFT STICK"; else -> "RIGHT STICK" }
        label(canvas, name, c.rect.centerX(), c.rect.bottom - 14 * u, 14f, INK2, PRINT)
    }

    private fun drawDpad(canvas: Canvas, c: Ctl, g: Float) {
        canvas.save()
        canvas.translate(c.rect.centerX(), c.rect.centerY())
        val s = c.rect.width() / 120            // the mockup's 120 x 120 grid
        canvas.scale(s, s)
        path.reset()
        val points = floatArrayOf(40f, 3f, 80f, 3f, 80f, 40f, 117f, 40f, 117f, 80f, 80f, 80f,
            80f, 117f, 40f, 117f, 40f, 80f, 3f, 80f, 3f, 40f, 40f, 40f)
        for (i in points.indices step 2) {
            if (i == 0) path.moveTo(points[i] - 60, points[i + 1] - 60) else path.lineTo(points[i] - 60, points[i + 1] - 60)
        }
        path.close()
        paint.pathEffect = CornerPathEffect(6f)
        paint.style = Paint.Style.FILL
        paint.color = lip
        canvas.translate(0f, 6 * u / s)
        canvas.drawPath(path, paint)
        // the whole cross rocks down a little under the thumb
        canvas.translate(0f, -6 * u / s + 2 * u / s * g)
        paint.color = CAP
        canvas.drawPath(path, paint)
        paint.pathEffect = null

        paint.style = Paint.Style.FILL
        val lit = blend(CAP, PRESSED, g)
        fun arm(on: Boolean, l: Float, t: Float, r: Float, b: Float) {
            if (!on) return
            paint.color = lit
            canvas.drawRoundRect(l, t, r, b, 6f, 6f, paint)
        }
        arm(c.dirY < 0, -19f, -56f, 19f, -19f)
        arm(c.dirY > 0, -19f, 19f, 19f, 56f)
        arm(c.dirX < 0, -56f, -19f, -19f, 19f)
        arm(c.dirX > 0, 19f, -19f, 56f, 19f)
        paint.color = 0xFFD1D1D6.toInt()
        path.reset()
        path.moveTo(0f, -47f); path.lineTo(9f, -34f); path.lineTo(-9f, -34f); path.close()
        repeat(4) { canvas.drawPath(path, paint); canvas.rotate(90f) }
        canvas.restore()
        if (c.el.action.isNotEmpty()) {
            label(canvas, if (c.el.action == "wasd") "WASD" else "Arrows", c.rect.centerX(), c.rect.centerY(),
                c.el.w * 0.095f, WHITE, PRINT)
        }
    }

    /** View, Guide and Menu glyphs, on a 24 x 24 grid. */
    private fun icon(canvas: Canvas, c: Ctl) {
        val guide = c.el.action == "pad:GUIDE"
        val size = c.rect.width() * if (guide) 0.58f else 0.48f
        canvas.save()
        canvas.translate(c.rect.centerX() - size / 2, c.rect.centerY() - size / 2)
        canvas.scale(size / 24, size / 24)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = WHITE
        path.reset()
        when (c.el.action) {
            "pad:VIEW" -> {
                path.addRoundRect(3f, 4f, 16f, 15f, 2f, 2f, Path.Direction.CW)
                path.moveTo(9f, 19f); path.lineTo(19f, 19f); path.quadTo(21f, 19f, 21f, 17f); path.lineTo(21f, 10f)
            }
            "pad:GUIDE" -> {
                path.moveTo(4f, 11.5f); path.lineTo(12f, 5f); path.lineTo(20f, 11.5f)
                path.moveTo(6.5f, 10f); path.lineTo(6.5f, 19f); path.lineTo(17.5f, 19f); path.lineTo(17.5f, 10f)
            }
            else -> for (y in listOf(7f, 12f, 17f)) { path.moveTo(5f, y); path.lineTo(19f, y) }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun drawTopBar(canvas: Canvas) {
        text.typeface = medium
        text.textSize = 15 * u
        val tw = text.measureText(statusText)
        val w = tw + 66 * u
        val cx = (x0 + x1) / 2
        status.set(cx - w / 2, y0 + 12 * u, cx + w / 2, y0 + 56 * u)
        paint.style = Paint.Style.FILL
        paint.color = lip
        canvas.drawRoundRect(status, status.height() / 2, status.height() / 2, paint)
        // filled dot = connected, ring = not: shape as well as colour
        paint.style = if (connected) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        paint.strokeWidth = 2 * u
        paint.color = if (connected) GREEN else ORANGE
        canvas.drawCircle(status.left + 20 * u, status.centerY(), 3.5f * u, paint)
        label(canvas, statusText, status.left + 32 * u + tw / 2, status.centerY(), 15f, WHITE, medium)
        label(canvas, "›", status.right - 18 * u, status.centerY(), 17f, LABEL2, medium)

        home.set(status.left - 52 * u, status.top, status.left - 8 * u, status.bottom)
        paint.style = Paint.Style.FILL
        paint.color = lip
        canvas.drawCircle(home.centerX(), home.centerY(), home.width() / 2, paint)
        paint.color = WHITE
        val d = 7 * u
        for (dx in listOf(-1, 1)) for (dy in listOf(-1, 1)) {
            val x = home.centerX() + dx * d * 0.75f; val y = home.centerY() + dy * d * 0.75f
            canvas.drawRoundRect(x - d / 2, y - d / 2, x + d / 2, y + d / 2, 2 * u, 2 * u, paint)
        }
    }

    private fun drawSelection(canvas: Canvas) {
        val c = ctls.firstOrNull { it.el === selected } ?: return
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * u
        paint.color = WHITE
        paint.pathEffect = dashes
        canvas.drawRoundRect(c.rect, 8 * u, 8 * u, paint)
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
        canvas.drawCircle(c.rect.right, c.rect.bottom, 13 * u, paint)
        paint.style = Paint.Style.STROKE
        paint.color = CAP
        val d = 5 * u
        canvas.drawLine(c.rect.right - d, c.rect.bottom - d, c.rect.right + d, c.rect.bottom + d, paint)
    }

    private fun label(canvas: Canvas, s: String, x: Float, y: Float, size: Float, colour: Int, face: Typeface) {
        text.typeface = face
        text.textSize = size * u
        text.color = colour
        canvas.drawText(s, x, y - (text.ascent() + text.descent()) / 2, text)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun mix(shift: Int): Int {
            val from = a ushr shift and 0xFF
            val to = b ushr shift and 0xFF
            return (from + (to - from) * t).toInt() shl shift
        }
        return mix(24) or mix(16) or mix(8) or mix(0)
    }

    private companion object {
        const val DEAD_ZONE = 0.10f
        const val TAP_TRAVEL = 8f           // design units; further than this is not a tap
        const val FLICK_SPEED = 0.25f       // design units per ms needed to start rolling
        const val TOP_SPEED = 6f
        const val STOP_SPEED = 0.02f
        const val SAMPLE_MS = 60L
        const val REST_MS = 40L
        const val TICK_EVERY = 45f          // design units per haptic tick
        const val MOUSE_SPEED = 3f
        const val RELEASE_MS = 220f
        const val WHITE = -1
        const val PRESSED = 0xFF55515E.toInt()
        const val LABEL2 = 0xFFAEAEB2.toInt()
        const val GREEN = 0xFF30D158.toInt()
        const val ORANGE = 0xFFFF9F0A.toInt()
        val ICONS = setOf("pad:VIEW", "pad:GUIDE", "pad:MENU")
        val FACE_COLOURS = mapOf(
            "pad:A" to 0xFF30D158.toInt(), "pad:B" to 0xFFFF453A.toInt(),
            "pad:X" to 0xFF409CFF.toInt(), "pad:Y" to 0xFFFFD60A.toInt(),
        )
    }
}
