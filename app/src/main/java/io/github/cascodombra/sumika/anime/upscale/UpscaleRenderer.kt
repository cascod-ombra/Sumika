package io.github.cascodombra.sumika.anime.upscale

import android.content.res.AssetManager
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The GPU stage between the video decoder and the screen. The decoder writes on [input]; each frame is redrawn on the
 * window given to [attach], at the time the player chose for it. [askedSoFar]: how many frames the player
 * wanted on screen since its decoder started. Everything runs on a thread of its own, which exists
 * only while this object does. The network only works on the squares of the frame that changed: in drawn animation
 * much of the picture stands still. [onFailed] and [onTooSlow] are called on the main thread,
 * with the level that was in use.
 */
internal class UpscaleRenderer(
    private val assets: AssetManager,
    private val askedSoFar: () -> Int,
    private val onFailed: (UpscaleLevel) -> Unit,
    private val onTooSlow: (UpscaleLevel) -> Unit,
) {
    private class Program(val id: Int) {
        val frame = GLES30.glGetUniformLocation(id, "frame")
        val size = GLES30.glGetUniformLocation(id, "size")
        val everything = GLES30.glGetUniformLocation(id, "everything")
    }
    private class Target(val texture: Int, val buffer: Int, val width: Int, val height: Int)

    /** Everything the network needs for one video size. */
    private class Pictures(
        /** The frame, then what each step of the network but the last leaves for the next ones. */
        val steps: List<Target>,
        /** What the last step found, kept from frame to frame. */
        val detail: Target,
        /** The pixels [detail] was made from, square by square. */
        val source: Target,
        val changed: Target,
        /** [changed], and the squares around them. */
        val marks: Target,
    ) {
        val all = steps + listOf(detail, source, changed, marks)
        val width = source.width
        val height = source.height
        /** False until every square has been drawn once. */
        var full = false
    }

    private val thread = HandlerThread("upscaler", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val gl = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    // Main thread.
    private var released = false
    var input: Surface? = null
        private set

    // Everything below belongs to the GL thread.
    private var failed = false
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowWidth = 0
    private var windowHeight = 0
    private var frames: SurfaceTexture? = null
    private var frameTexture = 0
    private val matrix = FloatArray(16)
    private var hasFrame = false
    /** The frame has not been through the network yet. */
    private var newFrame = false
    private var videoWidth = 0
    private var videoHeight = 0
    private var wanted = UpscaleLevel.OFF
    private var loaded = UpscaleLevel.OFF
    private var building = UpscaleLevel.OFF
    private var turns = 0
    private var copy: Program? = null
    private var enter: Program? = null
    private var compare: Program? = null
    private var spread: Program? = null
    private var keep: Program? = null
    private var finish: Program? = null
    private var passes: List<NetworkPass> = emptyList()
    private var programs: List<Program> = emptyList()
    private var pictures: Pictures? = null
    private val meter = LoadMeter()
    private var askedBefore = 0

    private val waiting = AtomicInteger()
    private val drawWaiting = Runnable {
        val n = waiting.getAndSet(0)
        if (n > 0) guarded { newFrames(n) }
    }

    /** Prepares the stage and returns the surface for the decoder, or null if this phone cannot do it. */
    fun open(): Surface? {
        blocking {
            guarded {
                openEgl()
                frameTexture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
                GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frameTexture)
                smooth(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_LINEAR)
                copy = program(UpscaleShaders.vertex(flip = false), UpscaleShaders.FRAME)
                val texture = SurfaceTexture(frameTexture)
                texture.setOnFrameAvailableListener({ if (waiting.getAndIncrement() == 0) gl.post(drawWaiting) }, gl)
                frames = texture
                input = Surface(texture)
            }
        }
        return input
    }

    /** Draws on [surface] from now on. The decoder must have left it already. */
    fun attach(surface: Surface, width: Int, height: Int) = post {
        closeWindow()
        val made = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(made != null && made != EGL14.EGL_NO_SURFACE) { "No window surface: ${EGL14.eglGetError()}" }
        window = made
        windowWidth = width
        windowHeight = height
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "Window refused: ${EGL14.eglGetError()}" }
        meter.reset()
        redraw()
    }

    fun resize(width: Int, height: Int) = post {
        if (width == windowWidth && height == windowHeight) return@post
        windowWidth = width
        windowHeight = height
        // Twice: the first picture may still have the old size, and while paused no other follows.
        redraw()
        redraw()
    }

    /** Lets go of the window before returning: its owner may destroy it or hand it to the decoder. False: not yet. */
    fun detach(): Boolean = blocking { runCatching { closeWindow() } }

    fun video(width: Int, height: Int) = post { videoWidth = width; videoHeight = height }

    fun level(level: UpscaleLevel) = post {
        if (level == wanted) return@post
        wanted = level
        meter.reset()
        unload()
        if (level == UpscaleLevel.OFF) redraw() else build(level)
    }

    /** After a seek or a pause: the frames that were waiting are not a sign of slowness. */
    fun calm() = post { meter.reset() }

    /** Frees everything, then calls [done] on the main thread. The decoder must have left [input] already. */
    fun release(done: () -> Unit = {}) {
        if (released) return
        released = true
        gl.post {
            runCatching {
                frames?.setOnFrameAvailableListener(null)
                input?.release()
                frames?.release()
                closeEgl()
            }
            main.post(done)
            thread.quitSafely()
        }
    }

    private fun post(block: () -> Unit) {
        if (!released) gl.post { if (!failed) guarded(block) }
    }

    private fun blocking(block: () -> Unit): Boolean {
        if (released) return true
        val done = CountDownLatch(1)
        gl.post { try { block() } finally { done.countDown() } }
        return done.await(2, TimeUnit.SECONDS)
    }

    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            failed = true
            Log.w("Upscaler", "Turned off", e)
            val level = maxOf(building, loaded)
            main.post { if (!released) onFailed(level) }
        }
    }

    private fun newFrames(n: Int) {
        val texture = frames ?: return
        // Behind: only the newest one is worth drawing.
        repeat(n) { texture.updateTexImage() }
        texture.getTransformMatrix(matrix)
        hasFrame = true
        newFrame = true
        if (window == EGL14.EGL_NO_SURFACE) return
        val due = texture.timestamp
        val total = askedSoFar()
        val asked = total - askedBefore
        askedBefore = total
        // The count starts again with each decoder.
        if (asked < 0) meter.reset()
        val late = System.nanoTime() - due > LATE_NS
        draw()
        EGLExt.eglPresentationTimeANDROID(display, window, due)
        show()
        if (loaded != UpscaleLevel.OFF && meter.frame(asked.coerceAtLeast(0), late)) {
            val level = loaded
            main.post { if (!released) onTooSlow(level) }
        }
    }

    /** Same frame again: the window or the level changed while the video may be paused. */
    private fun redraw() {
        if (!hasFrame || window == EGL14.EGL_NO_SURFACE) return
        draw()
        show()
    }

    private fun show() {
        if (EGL14.eglSwapBuffers(display, window)) return
        val error = EGL14.eglGetError()
        // The window went away on its own: its owner will say so. Anything else is a failure.
        check(error == EGL14.EGL_BAD_SURFACE || error == EGL14.EGL_BAD_NATIVE_WINDOW) { "Frame not shown: $error" }
    }

    private fun draw() {
        if (loaded == UpscaleLevel.OFF || videoWidth <= 0 || videoHeight <= 0) {
            onScreen()
            drawFrame(copy!!)
            return
        }
        val p = pictures(videoWidth, videoHeight)
        // The network works on the frame at its own size…
        if (newFrame || !p.full) findDetail(p)
        // …and what it found is added while enlarging.
        onScreen()
        GLES30.glUseProgram(finish!!.id)
        bind(0, p.steps[0].texture)
        bind(1, p.detail.texture)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** Brings [Pictures.detail] up to date with the frame, where the frame is no longer what it was. */
    private fun findDetail(p: Pictures) {
        val frame = p.steps[0]
        on(frame)
        drawFrame(enter!!)

        on(p.changed)
        GLES30.glUseProgram(compare!!.id)
        GLES30.glUniform1f(compare!!.everything, if (p.full) 0f else 1f)
        bind(0, frame.texture)
        bind(1, p.source.texture)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        on(p.marks)
        GLES30.glUseProgram(spread!!.id)
        bind(0, p.changed.texture)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        bind(MARKS, p.marks.texture)

        passes.forEachIndexed { i, pass ->
            if (i < passes.lastIndex) on(p.steps[slot(i + 1)]) else on(p.detail, keep = p.full)
            pass.inputs.forEachIndexed { unit, from -> bind(unit, p.steps[slot(from)].texture) }
            drawTiles(programs[i], p)
        }
        on(p.source, keep = p.full)
        bind(0, frame.texture)
        drawTiles(keep!!, p)
        p.full = true
        newFrame = false
    }

    private fun drawTiles(program: Program, p: Pictures) {
        GLES30.glUseProgram(program.id)
        GLES30.glUniform2f(program.size, p.width.toFloat(), p.height.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6 * p.marks.width * p.marks.height)
    }

    private fun drawFrame(program: Program) {
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frameTexture)
        GLES30.glUniformMatrix4fv(program.frame, 1, false, matrix, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun onScreen() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, windowWidth, windowHeight)
    }

    /** [keep]: what is not drawn over must still be there after. If not, the old pixels need not be read back. */
    private fun on(target: Target, keep: Boolean = false) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.buffer)
        GLES30.glViewport(0, 0, target.width, target.height)
        if (!keep) GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0), 0)
    }

    private fun bind(unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    }

    /** Where picture [n] is kept, the last one aside. When each step only reads the one before, two places in turn are enough. */
    private fun slot(n: Int): Int = if (n == 0 || !chain()) n else 1 + (n - 1) % 2

    private fun chain() = passes.withIndex().all { (i, p) -> p.inputs == listOf(i) }

    /**
     * Prepares one program at a time, so frames go on (as they are) meanwhile and [detach] never waits for all of
     * them. A newer choice changes [building] and ends this one.
     */
    private fun build(level: UpscaleLevel) {
        building = level
        passes = parseNetwork(assets.open(level.asset!!).bufferedReader().use { it.readText() })
        val plain = UpscaleShaders.vertex(flip = false)
        val flipped = UpscaleShaders.vertex(flip = true)
        val steps = ArrayDeque<() -> Unit>()
        if (enter == null) steps += { enter = program(flipped, UpscaleShaders.FRAME) }
        if (finish == null) steps += { finish = program(flipped, UpscaleShaders.FINAL) }
        if (compare == null) steps += { compare = program(plain, UpscaleShaders.CHANGED) }
        if (spread == null) steps += { spread = program(plain, UpscaleShaders.SPREAD) }
        val changed = UpscaleShaders.tiles("r")
        val around = UpscaleShaders.tiles("g")
        if (keep == null) steps += { keep = program(changed, UpscaleShaders.KEEP) }
        passes.forEachIndexed { i, pass ->
            steps += { programs += program(if (i < passes.lastIndex) around else changed, UpscaleShaders.network(pass)) }
        }
        val turn = ++turns
        fun next() {
            if (turn != turns || failed) return
            val step = steps.removeFirstOrNull()
            if (step != null) {
                step()
                gl.post { guarded(::next) }
            } else {
                building = UpscaleLevel.OFF
                loaded = level
                meter.reset()
                redraw()
            }
        }
        gl.post { guarded(::next) }
    }

    private fun unload() {
        programs.forEach { GLES30.glDeleteProgram(it.id) }
        programs = emptyList()
        passes = emptyList()
        freePictures()
        loaded = UpscaleLevel.OFF
        building = UpscaleLevel.OFF
        turns++
    }

    private fun pictures(width: Int, height: Int): Pictures {
        pictures?.let { if (it.width == width && it.height == height) return it }
        freePictures()
        val between = if (chain()) 2 else passes.size - 1
        val across = (width + UpscaleShaders.TILE - 1) / UpscaleShaders.TILE
        val down = (height + UpscaleShaders.TILE - 1) / UpscaleShaders.TILE
        return Pictures(
            steps = listOf(target(GLES30.GL_RGBA8, width, height, GLES30.GL_LINEAR)) + List(between) { target(GLES30.GL_RGBA16F, width, height) },
            detail = target(GLES30.GL_RGBA16F, width, height),
            source = target(GLES30.GL_RGBA8, width, height),
            changed = target(GLES30.GL_RGBA8, across, down),
            marks = target(GLES30.GL_RGBA8, across, down),
        ).also { pictures = it }
    }

    private fun target(format: Int, width: Int, height: Int, filter: Int = GLES30.GL_NEAREST): Target {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        val texture = id[0]
        bind(0, texture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        smooth(GLES30.GL_TEXTURE_2D, filter)
        GLES30.glGenFramebuffers(1, id, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Picture format not supported: $status" }
        return Target(texture, id[0], width, height)
    }

    private fun freePictures() {
        val old = pictures?.all ?: return
        GLES30.glDeleteFramebuffers(old.size, old.map { it.buffer }.toIntArray(), 0)
        GLES30.glDeleteTextures(old.size, old.map { it.texture }.toIntArray(), 0)
        pictures = null
    }

    private fun smooth(kind: Int, filter: Int) {
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun program(vertex: String, fragment: String): Program {
        val v = shader(GLES30.GL_VERTEX_SHADER, vertex)
        val f = shader(GLES30.GL_FRAGMENT_SHADER, fragment)
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v)
        GLES30.glAttachShader(id, f)
        GLES30.glLinkProgram(id)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] == GLES30.GL_TRUE) { "Program refused: ${GLES30.glGetProgramInfoLog(id)}" }
        GLES30.glUseProgram(id)
        repeat(8) { unit ->
            val at = GLES30.glGetUniformLocation(id, "t$unit")
            if (at >= 0) GLES30.glUniform1i(at, unit)
        }
        return Program(id)
    }

    private fun shader(kind: Int, text: String): Int {
        val id = GLES30.glCreateShader(kind)
        GLES30.glShaderSource(id, text)
        GLES30.glCompileShader(id)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] == GLES30.GL_TRUE) { "Shader refused: ${GLES30.glGetShaderInfoLog(id)}" }
        return id
    }

    private fun openEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "No EGL" }
        val found = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val wants = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, wants, 0, found, 0, 1, count, 0) && count[0] > 0) { "No OpenGL ES 3" }
        config = found[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "No OpenGL ES 3 context" }
        // Keeps the context usable while there is no window.
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, idle, idle, context)) { "Context refused" }
    }

    private fun closeWindow() {
        if (window == EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(display, idle, idle, context)
        EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
    }

    private fun closeEgl() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        closeWindow()
        // Programs and pictures go with the context. The display is shared with the rest of the app: never terminated.
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (idle != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, idle)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private companion object {
        /** Drawing starts before the frame is due; this long after it, it was seen late. */
        const val LATE_NS = 25_000_000L

        /** Where the squares to draw are read from: after the most pictures a step of the network reads. */
        const val MARKS = 7
    }
}
