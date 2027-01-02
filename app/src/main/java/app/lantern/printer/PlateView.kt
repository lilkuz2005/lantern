package app.lantern.printer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

/** The build plate with either the model or the sliced layers on it. One finger or the left button turns, two fingers or the right button move, pinching or the wheel zooms. */
@SuppressLint("ViewConstructor")
class PlateView(ctx: Context) : GLSurfaceView(ctx), GLSurfaceView.Renderer {
    private var draws: List<Draw> = emptyList(); private val buffers = HashMap<Mesh, Int>(); private var preview: Preview? = null
    private var newPreview = false
    private val one = FloatArray(16)
    /** When set, a tap on the plate reports the line of sight (from, direction) instead of only turning the view. */
    var onPick: ((FloatArray, FloatArray) -> Unit)? = null
    /** A right click or long press, in pixels from the corner. [onPick] has already been told about the spot. */
    var onMenu: ((Float, Float) -> Unit)? = null
    /** Set while models can be dragged. Gets a [Stand.key] and where its middle would go, and says where it may go and, in third place, 1 when it's in the way of something. */
    var onDrag: ((Int, Float, Float) -> FloatArray)? = null; var onDrop: ((Int, Float, Float) -> Unit)? = null
    private class Drag(val key: Int, val grabX: Float, val grabY: Float, val height: Float, val at: FloatArray, var to: FloatArray? = null)
    @Volatile private var drag: Drag? = null
    private var ghost = false
    private var layer = Int.MAX_VALUE; private var tall = 60f; private var seen = 0f
    private var back = floatArrayOf(.1f, .1f, .1f); private var line = floatArrayOf(.3f, .35f, .4f); private var accent = floatArrayOf(1f, .7f, .3f); private var parts = FloatArray(96); private var bands: List<Pair<Float, Int>> = emptyList(); private var tower: FloatArray? = null
    @Volatile private var yaw = -35f; @Volatile private var pitch = 28f; @Volatile private var dist = 420f; @Volatile private var panX = 0f; @Volatile private var panY = 0f
    private var solid = 0; private var lines = 0; private var flat = 0; private var prevBuf = 0; private var insideBuf = 0; private var aspect = 1f
    private val proj = FloatArray(16); private val view = FloatArray(16); private val pv = FloatArray(16); private val mvp = FloatArray(16)

    init { setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 0, 24, 0); setRenderer(this); renderMode = RENDERMODE_WHEN_DIRTY }

    fun colors(background: Int, grid: Int, accentColor: Int, look: Look) {
        fun f(c: Int) = floatArrayOf(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
        queueEvent { back = f(background); line = f(grid); accent = f(accentColor); parts = FloatArray(96).also { p -> for (t in 0..3) for (k in Part.entries) f(look[k, t]).copyInto(p, (t * 8 + k.ordinal) * 3) } }; requestRender()
    }
    /** One model to draw: [m] turns and sizes it, [b] is its box after that, [at] is where its copies stand, [inks] numbers the color of each part. */
    class Draw(val mesh: Mesh, m: FloatArray, val b: FloatArray, val at: List<FloatArray>, val bright: Boolean, val inks: List<Int>, val id: Int = 0, /** Copies that overlap something. */ val bad: Set<Int> = emptySet()) {
        val size = FloatArray(3) { b[it + 3] - b[it] }
        val place = FloatArray(16).also { p ->
            Matrix.setIdentityM(p, 0); for (r in 0..2) for (c in 0..2) p[c * 4 + r] = m[r * 3 + c]
            p[12] = 128 - (b[0] + b[3]) / 2; p[13] = 128 - (b[1] + b[4]) / 2; p[14] = -b[2]
        }
    }
    /** [changes] are heights where everything above turns another color; [room] is the middle and size kept free for the color-change tower. */
    fun showModels(list: List<Draw>, changes: List<Pair<Float, Int>>, room: FloatArray?) = queueEvent {
        draws = list; drag?.let { d -> if (d.to != null && !lifting) drag = null }; bands = changes; tower = room; preview = null; tall = list.maxOf { it.b[5] - it.b[2] }
        // Zoom to suit what's on the plate at first and after a real change in size; small changes leave the view alone.
        fun reach(k: Int) = list.maxOf { d -> d.at.maxOf { it[k] } + (d.b[k + 3] - d.b[k]) / 2 } - list.minOf { d -> d.at.minOf { it[k] } - (d.b[k + 3] - d.b[k]) / 2 }
        val span = maxOf(reach(0), reach(1), tall)
        if (seen == 0f || span / seen !in 0.7f..1.4f) { seen = span; dist = (span * 3f).coerceIn(60f, 800f) }
    }.also { requestRender() }
    @Volatile private var lifting = false
    /** [rest] also shows what's still to come, faintly. */
    fun showPreview(value: Preview, upTo: Int, rest: Boolean = false) = queueEvent { ghost = rest; if (preview !== value) { preview = value; newPreview = true; if (seen == 0f) { seen = value.span; dist = (seen * 3f).coerceIn(90f, 800f) } }; layer = upTo; tall = value.heights.last() }.also { requestRender() }

    private fun program(v: String, f: String): Int {
        fun sh(t: Int, s: String) = glCreateShader(t).also { glShaderSource(it, s); glCompileShader(it) }
        return glCreateProgram().also { glAttachShader(it, sh(GL_VERTEX_SHADER, v)); glAttachShader(it, sh(GL_FRAGMENT_SHADER, f)); glBindAttribLocation(it, 0, "p"); glBindAttribLocation(it, 1, "n"); glLinkProgram(it) }
    }
    override fun onSurfaceCreated(gl: GL10?, c: EGLConfig?) {
        solid = program("uniform mat4 m,w;attribute vec3 p;attribute vec4 n;varying float k;varying highp float h;void main(){gl_Position=m*vec4(p,1.);h=(w*vec4(p,1.)).z;vec3 q=normalize(mat3(w)*n.xyz);float l=.36+.5*max(0.,dot(q,normalize(vec3(-.4,-.6,.75))))+.2*max(0.,dot(q,normalize(vec3(.8,.3,.2))));k=l;}",
            "precision mediump float;uniform vec3 c,b[8];uniform highp float z[8];varying float k;varying highp float h;void main(){vec3 q=c;for(int i=0;i<8;i++)if(h>=z[i])q=b[i];gl_FragColor=vec4(q*k+.05,1.);}")
        lines = program("uniform mat4 m;uniform vec3 c[32];attribute vec3 p;attribute vec4 n;varying vec3 k;void main(){gl_Position=m*vec4(p*.01,1.);k=c[int(n.x+.5)]*(n.y/255.);}",
            "precision mediump float;uniform float a;varying vec3 k;void main(){gl_FragColor=vec4(k,a);}")
        flat = program("uniform mat4 m;attribute vec3 p;void main(){gl_Position=m*vec4(p,1.);}", "precision mediump float;uniform vec4 c;void main(){gl_FragColor=c;}")
        buffers.clear(); prevBuf = 0; insideBuf = 0; newPreview = preview != null
        glEnable(GL_DEPTH_TEST)
    }
    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { glViewport(0, 0, w, h); aspect = w.toFloat() / h.coerceAtLeast(1) }

    private fun upload(old: Int, d: ByteBuffer): Int { val id = IntArray(1); if (old != 0) glDeleteBuffers(1, intArrayOf(old), 0); glGenBuffers(1, id, 0); glBindBuffer(GL_ARRAY_BUFFER, id[0]); d.rewind(); glBufferData(GL_ARRAY_BUFFER, d.remaining(), d, GL_STATIC_DRAW); return id[0] }
    private val plate = floats(*buildList { for (i in 0..8) { val v = i * 32f; add(v); add(0f); add(0f); add(v); add(256f); add(0f); add(0f); add(v); add(0f); add(256f); add(v); add(0f) } }.toFloatArray())
    private val front = floats(0f, 0f, 0f, 256f, 0f, 0f)
    private fun floats(vararg f: Float) = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); rewind() }

    override fun onDrawFrame(gl: GL10?) {
        glClearColor(back[0], back[1], back[2], 1f); glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val near = max(1f, dist / 50)
        // Fit by the narrow side, so the plate isn't cut off in portrait.
        Matrix.perspectiveM(proj, 0, if (aspect < 1) Math.toDegrees(2 * atan(tan(Math.toRadians(18.0)) / aspect)).toFloat().coerceAtMost(80f) else 36f, aspect, near, dist + 900)
        Matrix.setIdentityM(view, 0); Matrix.translateM(view, 0, panX, panY, -dist); Matrix.rotateM(view, 0, pitch - 90, 1f, 0f, 0f); Matrix.rotateM(view, 0, yaw, 0f, 0f, 1f); Matrix.translateM(view, 0, -128f, -128f, -min(tall, 200f) / 2.6f)
        Matrix.multiplyMM(pv, 0, proj, 0, view, 0)
        glBindBuffer(GL_ARRAY_BUFFER, 0); glUseProgram(flat); glEnableVertexAttribArray(0); glDisableVertexAttribArray(1)
        glUniformMatrix4fv(glGetUniformLocation(flat, "m"), 1, false, pv, 0)
        glUniform4f(glGetUniformLocation(flat, "c"), line[0], line[1], line[2], 1f); glLineWidth(2f)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, plate); glDrawArrays(GL_LINES, 0, 36)
        glUniform4f(glGetUniformLocation(flat, "c"), accent[0], accent[1], accent[2], 1f); glLineWidth(6f)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, front); glDrawArrays(GL_LINES, 0, 2)
        tower?.takeIf { preview == null }?.let { o ->
            val t = drag?.takeIf { it.key == Stand.TOWER }?.to?.let { floatArrayOf(it[0], it[1], o[2], o[3]) } ?: o
            val x = 128 + t[0] - t[2] / 2; val y = 128 + t[1] - t[3] / 2; val u = x + t[2]; val w = y + t[3]
            glLineWidth(4f); glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, floats(x, y, .2f, u, y, .2f, u, w, .2f, x, w, .2f, x, y, .2f, u, w, .2f, u, y, .2f, x, w, .2f)); glDrawArrays(GL_LINE_STRIP, 0, 5); glDrawArrays(GL_LINES, 4, 4)
        }
        glEnableVertexAttribArray(1)
        val pr = preview
        if (pr != null) {
            if (newPreview) { prevBuf = upload(prevBuf, pr.outside.data); insideBuf = upload(insideBuf, pr.inside.data); newPreview = false }
            glUseProgram(lines); glBindBuffer(GL_ARRAY_BUFFER, prevBuf)
            glUniformMatrix4fv(glGetUniformLocation(lines, "m"), 1, false, pv, 0); glUniform3fv(glGetUniformLocation(lines, "c"), 32, parts, 0); glUniform1f(glGetUniformLocation(lines, "a"), 1f)
            fun corners() { glVertexAttribPointer(0, 3, GL_SHORT, false, 8, 0); glVertexAttribPointer(1, 2, GL_UNSIGNED_BYTE, false, 8, 6) }
            corners()
            // Line width follows zoom so neighbouring lines meet and the shape looks solid.
            glLineWidth((height / dist * 0.55f).coerceIn(1.5f, 14f))
            val top = layer.coerceIn(0, pr.layers - 1); glDrawArrays(GL_LINES, 0, pr.outside.ends[top])
            // Inner walls and infill only show on the open top, so only that layer's are drawn.
            val from = if (top == 0) 0 else pr.inside.ends[top - 1]
            glBindBuffer(GL_ARRAY_BUFFER, insideBuf); corners(); glDrawArrays(GL_LINES, from, pr.inside.ends[top] - from)
            if (top > 0) glDrawArrays(GL_LINES, 0, pr.inside.ends[0]) // and the first layer's, seen from below
            if (ghost && top < pr.layers - 1) {
                // At most about 60 of the layers to come, so they stay see-through however many there are.
                glBindBuffer(GL_ARRAY_BUFFER, prevBuf); corners(); glEnable(GL_BLEND); glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA); glDepthMask(false); glLineWidth((resources.displayMetrics.density * .9f).coerceAtLeast(1.5f)); glUniform1f(glGetUniformLocation(lines, "a"), .3f)
                val left = pr.layers - 1 - top; val step = (left / 60).coerceAtLeast(1); var l = top + step
                while (l < pr.layers) { glDrawArrays(GL_LINES, pr.outside.ends[l - 1], pr.outside.ends[l] - pr.outside.ends[l - 1]); l += step }
                glDepthMask(true); glDisable(GL_BLEND)
            }
        } else {
            buffers.keys.filter { k -> draws.none { it.mesh === k } }.forEach { glDeleteBuffers(1, intArrayOf(buffers.remove(it)!!), 0) }
            glUseProgram(solid)
            for (d in draws) {
                val buf = buffers.getOrPut(d.mesh) { upload(0, d.mesh.data) }
                glBindBuffer(GL_ARRAY_BUFFER, buf)
                glUniformMatrix4fv(glGetUniformLocation(solid, "w"), 1, false, d.place, 0)
                // The models that aren't picked are dimmed, but only a little when colors matter.
                val dim = if (d.bright) 0f else if (draws.flatMap { it.inks }.distinct().size > 1) .22f else .5f
                glUniform1fv(glGetUniformLocation(solid, "z"), 8, FloatArray(8) { bands.getOrNull(it)?.first ?: 1e6f }, 0)
                glUniform3fv(glGetUniformLocation(solid, "b"), 8, FloatArray(24).also { a -> bands.take(8).forEachIndexed { i, x -> shade(x.second, dim).copyInto(a, i * 3) } }, 0)
                glVertexAttribPointer(0, 3, GL_FLOAT, false, 16, 0); glVertexAttribPointer(1, 4, GL_BYTE, true, 16, 12)
                d.at.forEachIndexed { copy, put -> val move = drag?.takeIf { it.key == Stand.key(d.id, copy) }?.to; val at = move ?: put; val red = if (if (move != null) move[2] > 0 else copy in d.bad) .6f else 0f
                    fun shade(ink: Int) = this.shade(ink, dim).also { c -> floatArrayOf(.9f, .2f, .15f).forEachIndexed { k, v -> c[k] = c[k] * (1 - red) + v * red } }
                    Matrix.translateM(one, 0, pv, 0, at[0], at[1], 0f); Matrix.multiplyMM(mvp, 0, one, 0, d.place, 0); glUniformMatrix4fv(glGetUniformLocation(solid, "m"), 1, false, mvp, 0); d.mesh.ranges.forEachIndexed { n, r -> glUniform3fv(glGetUniformLocation(solid, "c"), 1, shade(d.inks.getOrElse(n) { 0 }), 0); glDrawArrays(GL_TRIANGLES, r[0] * 3, r[1] * 3) } }
            }
        }
    }

    private fun shade(ink: Int, dim: Float) = FloatArray(3) { parts[ink * 24 + it] * (1 - dim) + back[it] * dim }

    private fun pick(x: Float, y: Float, then: (() -> Unit)? = null) = queueEvent {
        val inv = FloatArray(16); if (!Matrix.invertM(inv, 0, pv, 0)) return@queueEvent
        fun at(depth: Float): FloatArray { val o = FloatArray(4); Matrix.multiplyMV(o, 0, inv, 0, floatArrayOf(2 * x / width - 1, 1 - 2 * y / height, depth, 1f), 0); return FloatArray(3) { o[it] / o[3] } }
        val a = at(-1f); val b = at(1f); val d = FloatArray(3) { b[it] - a[it] }; val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        post { onPick?.invoke(a, FloatArray(3) { d[it] / l }); then?.invoke() }
    }
    /** The line of sight through a point of the screen, as the last frame was drawn. */
    private fun sight(x: Float, y: Float): Pair<FloatArray, FloatArray>? {
        val inv = FloatArray(16); if (!Matrix.invertM(inv, 0, pv.clone(), 0)) return null
        fun at(depth: Float): FloatArray { val o = FloatArray(4); Matrix.multiplyMV(o, 0, inv, 0, floatArrayOf(2 * x / width - 1, 1 - 2 * y / height, depth, 1f), 0); return FloatArray(3) { o[it] / o[3] } }
        val a = at(-1f); val b = at(1f); return a to FloatArray(3) { b[it] - a[it] }
    }
    /** What's under the finger: the closest box in the line of sight, or the tower's spot. Its middle follows the finger at the height it was grabbed. */
    private fun grab(x: Float, y: Float): Drag? {
        val (from, dir) = sight(x, y) ?: return null; var best: Drag? = null; var near = Float.MAX_VALUE
        fun look(key: Int, at: FloatArray, w: Float, d: Float, h: Float) {
            val far = enters(from, dir, floatArrayOf(128 + at[0] - w / 2, 128 + at[1] - d / 2, 0f), floatArrayOf(128 + at[0] + w / 2, 128 + at[1] + d / 2, h)) ?: return
            if (far < near) { near = far; best = Drag(key, from[0] + dir[0] * far, from[1] + dir[1] * far, from[2] + dir[2] * far, at) }
        }
        for (d in draws) d.at.forEachIndexed { n, at -> look(Stand.key(d.id, n), at, d.size[0], d.size[1], d.size[2]) }
        tower?.let { look(Stand.TOWER, it, it[2], it[3], .2f) }
        return best
    }
    private fun carry(d: Drag, x: Float, y: Float) {
        val (from, dir) = sight(x, y) ?: return; if (abs(dir[2]) < 1e-4f) return
        val t = (d.height - from[2]) / dir[2]; if (t <= 0 || t > 1.2f) return // looking along the plate or above its edge
        d.to = onDrag?.invoke(d.key, d.at[0] + from[0] + dir[0] * t - d.grabX, d.at[1] + from[1] + dir[1] * t - d.grabY); requestRender()
    }
    fun look(toYaw: Float, toPitch: Float) { yaw = toYaw; pitch = toPitch; panX = 0f; panY = 0f; requestRender() }
    fun reset() { look(-35f, 28f); queueEvent { if (seen > 0) { dist = (seen * 3f).coerceIn(60f, 800f); requestRender() } } }
    /** Zooms while whatever is at x, y (pixels from the middle) stays where it is. */
    fun zoom(by: Float, x: Float = 0f, y: Float = 0f) {
        val old = dist; val new = (old * by).coerceIn(40f, 900f); val k = (new - old) * .65f / (height.coerceAtLeast(1) * min(aspect, 1f))
        dist = new; panX = (panX + x * k).coerceIn(-250f, 250f); panY = (panY - y * k).coerceIn(-250f, 250f); requestRender()
    }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || !e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(e)
        zoom(.88f.pow(e.getAxisValue(MotionEvent.AXIS_VSCROLL).coerceIn(-4f, 4f)), e.x - width / 2f, e.y - height / 2f); return true
    }
    private val held = Runnable { if (tap && fingers == 1 && onMenu != null) { tap = false; menuAt(downX, downY); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) } }
    private fun menuAt(x: Float, y: Float) = pick(x, y) { onMenu?.invoke(x, y) }
    private fun letGo() { lifting = false; drag = null; requestRender() }
    private var moving = false; private var right = false
    private var downX = 0f; private var downY = 0f; private var tap = false
    private var lx = 0f; private var ly = 0f; private var span = 0f; private var fingers = 0
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; tap = true
                val mouse = e.isFromSource(InputDevice.SOURCE_MOUSE); right = mouse && e.buttonState and MotionEvent.BUTTON_SECONDARY != 0
                moving = right || (mouse && (e.buttonState and MotionEvent.BUTTON_TERTIARY != 0 || e.metaState and KeyEvent.META_SHIFT_ON != 0))
                if (onDrag != null && !moving) { drag = grab(e.x, e.y); lifting = drag != null }
                if (!mouse) postDelayed(held, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> { tap = false; moving = false; letGo() }
            MotionEvent.ACTION_CANCEL -> { tap = false; letGo() }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > 20) tap = false
            MotionEvent.ACTION_UP -> if (tap && right) { if (onMenu != null) menuAt(e.x, e.y) } else if (tap && onPick != null) pick(e.x, e.y)
        }
        if (!tap || e.actionMasked == MotionEvent.ACTION_UP) removeCallbacks(held)
        val lift = drag?.takeIf { lifting }
        if (lift != null) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && !tap) carry(lift, e.x, e.y)
            // It stays drawn where it was dropped until the new plan for the plate arrives.
            if (e.actionMasked == MotionEvent.ACTION_UP) { lifting = false; val to = lift.to; if (to != null) onDrop?.invoke(lift.key, to[0], to[1]) else drag = null }
            lx = e.x; ly = e.y; fingers = 1; return true
        }
        val n = e.pointerCount - if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) 1 else 0
        val x = if (e.pointerCount > 1) (e.getX(0) + e.getX(1)) / 2 else e.x; val y = if (e.pointerCount > 1) (e.getY(0) + e.getY(1)) / 2 else e.y
        val s = if (e.pointerCount > 1) hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) else 0f
        if (e.actionMasked == MotionEvent.ACTION_MOVE && n == fingers) {
            if (n == 1 && !moving) { yaw += (x - lx) * .35f; pitch = (pitch + (y - ly) * .3f).coerceIn(-90f, 90f) }
            else { if (span > 10 && s > 10) dist = (dist * span / s).coerceIn(40f, 900f); val k = dist / height * .75f; panX = (panX + (x - lx) * k).coerceIn(-250f, 250f); panY = (panY - (y - ly) * k).coerceIn(-250f, 250f) }
            requestRender()
        }
        lx = x; ly = y; span = s; fingers = if (e.actionMasked == MotionEvent.ACTION_MOVE || e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) n else 0
        return true
    }
}

/**
 * Screen colors for up to 4 filaments. Very dark or very light filament is shifted so it stands out from the background, filaments that look alike are
 * pulled apart, and supports and brims never share a model's color. Colors the user picked ([model], [support], [brim]) are used as they are.
 */
class Look(filaments: List<Int>, darkBack: Boolean, model: Int? = null, support: Int? = null, brim: Int? = null) {
    private val colors: List<IntArray>
    init {
        fun light(c: Int) = (.3f * Color.red(c) + .59f * Color.green(c) + .11f * Color.blue(c)) / 255
        fun mix(a: Int, b: Int, t: Float) = Color.rgb((Color.red(a) * (1 - t) + Color.red(b) * t).toInt(), (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(), (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt())
        fun far(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
        val many = filaments.size > 1; val low = if (many) .26f else .42f; val high = if (many) .82f else .68f
        fun visible(c: Int): Int { val l = light(c); return if (darkBack && l < low) mix(c, Color.WHITE, (low - l) / (1 - l)) else if (!darkBack && l > high) mix(c, Color.BLACK, (l - high) / l) else c }
        val walls = ArrayList<Int>()
        for (f in if (model != null && !many) listOf(model) else filaments) {
            var c = if (model != null && !many) f else visible(f)
            for (step in 1..3) if (walls.any { far(it, c) < 110 }) c = mix(c, if (darkBack) Color.WHITE else Color.BLACK, .2f)
            walls += c
        }
        fun pick(vararg c: Int, avoid: Int?) = c.maxBy { x -> minOf(walls.minOf { far(x, it) }, 220) - c.indexOf(x) * 10 + if (avoid == null) 0 else minOf(far(x, avoid), 150) }
        val sup = support ?: pick(0xFF2FB56A.toInt(), 0xFFB56AE8.toInt(), 0xFFE8743B.toInt(), avoid = brim)
        val edge = brim ?: pick(0xFF4A9BE8.toInt(), 0xFFE86AA8.toInt(), 0xFF35B8B0.toInt(), avoid = sup)
        val fill = pick(0xFFE0705A.toInt(), 0xFFD8A53A.toInt(), 0xFF6F7FE0.toInt(), avoid = sup)
        colors = walls.map { w ->
            val away = if (light(w) > .5f) Color.BLACK else Color.WHITE
            intArrayOf(w, sup, edge, if (light(w) > .6f) mix(w, Color.BLACK, if (many) .14f else .28f) else mix(w, Color.WHITE, if (many) .16f else .38f), mix(w, away, .16f), if (many) mix(w, away, .3f) else fill, mix(w, away, .1f))
        }
    }
    operator fun get(p: Part, filament: Int = 0) = colors[filament.coerceIn(colors.indices)][p.ordinal]
}
