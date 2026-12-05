package dev.acaballero.limitchime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

internal class OverlayController(private val context: Context, private val done: () -> Unit) {
    private val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        display?.let {
            context.createDisplayContext(it).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } ?: context
    } else context
    private val windows = windowContext.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private var attached = false
    private var editing = false
    private var reading = DriveState()
    private var originX = 0f
    private var originY = 0f
    private var initialX = 0
    private var initialY = 0
    private var initialWidth = 0
    private var inHandle = false
    private var inDone = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val graphite = Color.rgb(22, 26, 27)
    private val digits = Color.rgb(237, 241, 233)
    private val dim = Color.rgb(39, 47, 48)
    private val muted = Color.rgb(188, 199, 193)
    private val edge = Color.rgb(83, 94, 97)
    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val textTypeface = context.resources.getFont(R.font.barlow_regular)
    private val segments = arrayOf(
        floatArrayOf(1f,0f,13f,0f,14f,1f,12f,3f,2f,3f,0f,1f),
        floatArrayOf(14f,2f,15f,3f,15f,11f,13f,13f,12f,11f,12f,5f),
        floatArrayOf(13f,15f,15f,17f,15f,25f,14f,26f,12f,23f,12f,17f),
        floatArrayOf(2f,25f,12f,25f,14f,27f,13f,28f,1f,28f,0f,27f),
        floatArrayOf(0f,15f,2f,17f,2f,23f,0f,26f,-1f,25f,-1f,17f),
        floatArrayOf(0f,2f,2f,5f,2f,11f,0f,13f,-1f,11f,-1f,3f),
        floatArrayOf(2f,12f,12f,12f,14f,14f,12f,16f,2f,16f,0f,14f),
    )
    private val masks = arrayOf("012345","12","01643","01236","5612","05623","056234","012","0123456","012356")
    private val params = WindowManager.LayoutParams(
        dp(prefs.getInt("overlay_width_dp", 198).coerceIn(150, 280)), dp(77),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = prefs.getInt("overlay_x_px", -1)
        y = prefs.getInt("overlay_y_px", -1)
    }
    private val face = object : View(windowContext) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.save()
            canvas.scale(width / 198f, height / 77f)
            fill(graphite); canvas.drawRoundRect(0f, 0f, 198f, 77f, 4f, 4f, paint)
            stroke(edge, if (editing) 2f else 1f); canvas.drawRoundRect(1f, 1f, 197f, 76f, 4f, 4f, paint)
            stroke(edge, 1f); canvas.drawLine(107f, 11f, 107f, 65f, paint)
            val speed = reading.speedKmh?.toString()
            if (speed == null) label(canvas, "—", 54f, 33f, 32f, digits, bold) else {
                val scale = if (speed.length > 2) 1.53f else 1.85f
                val x0 = (107f - (19f * (speed.length - 1) + 15f) * scale) / 2f
                val y0 = 5f + (52f - 28f * scale) / 2f
                speed.forEachIndexed { at, ch ->
                    for (i in segments.indices) {
                        val poly = segments[i]
                        val path = Path()
                        val x = x0 + at * 19f * scale
                        path.moveTo(x + scale * poly[0], y0 + scale * poly[1])
                        for (j in 2 until poly.size step 2) path.lineTo(x + scale * poly[j], y0 + scale * poly[j+1])
                        path.close()
                        fill(if (i.toString() in masks[ch.digitToInt()]) digits else dim)
                        canvas.drawPath(path, paint)
                    }
                }
            }
            val fixed = reading.fixedCapKmh
            label(canvas, if (fixed == null) "km/h" else "km/h  ·  TOPE $fixed", 54f, 65f, 12f, muted, textTypeface)
            val limit = reading.limitKmh
            if (limit == null) {
                val cap = reading.personalCapKmh
                if (cap != null) {
                    label(canvas, "SIN DATO", 153f, 27f, 11f, muted, textTypeface)
                    label(canvas, "TOPE $cap", 153f, 48f, 15f, digits, textTypeface)
                } else {
                    label(canvas, "—", 153f, 31f, 29f, digits, bold)
                    label(canvas, "SIN DATO", 153f, 56f, 11f, muted, textTypeface)
                }
            } else {
                fill(Color.rgb(250,245,232)); canvas.drawCircle(153f,38f,25f,paint)
                stroke(Color.rgb(171,48,36),4f); canvas.drawCircle(153f,38f,23f,paint)
                label(canvas, limit.toString(), 153f, 39f, if (limit >= 100) 22f else 26f, Color.rgb(34,35,30), bold)
                if (reading.limitFromTomTom) label(canvas, "TomTom", 153f, 69f, 10f, muted, textTypeface)
            }
            if (editing) {
                fill(edge); canvas.drawRoundRect(173f, 0f, 198f, 24f, 3f, 3f, paint)
                stroke(digits, 1.8f); canvas.drawLine(179f, 11f, 184f, 16f, paint); canvas.drawLine(184f, 16f, 192f, 7f, paint)
                canvas.drawLine(185f, 73f, 194f, 64f, paint); canvas.drawLine(190f, 73f, 194f, 69f, paint)
            }
            canvas.restore()
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!editing) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    originX = event.rawX; originY = event.rawY
                    initialX = params.x; initialY = params.y; initialWidth = params.width
                    inHandle = event.x > width - dp(28) && event.y > height - dp(25)
                    inDone = event.x > width - dp(31) && event.y < dp(27)
                }
                MotionEvent.ACTION_MOVE -> if (!inDone) {
                    val dx = (event.rawX - originX).roundToInt()
                    val dy = (event.rawY - originY).roundToInt()
                    if (inHandle) {
                        val dyAsWidth = (dy * 198f / 77f).roundToInt()
                        params.width = initialWidth + if (abs(dx) >= abs(dyAsWidth)) dx else dyAsWidth
                    } else { params.x = initialX + dx; params.y = initialY + dy }
                    reposition()
                }
                MotionEvent.ACTION_UP -> {
                    savePosition()
                    if (inDone && abs(event.rawX - originX) < dp(12) && abs(event.rawY - originY) < dp(12)) { performClick(); done() }
                }
                MotionEvent.ACTION_CANCEL -> savePosition()
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }
    fun show(edit: Boolean): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        editing = edit
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            (if (editing) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        // Only one overlay is shown. Query this device's limit instead of hard-coding it.
        params.alpha = if (!editing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val threshold = runCatching {
                windowContext.getSystemService(InputManager::class.java).getMaximumObscuringOpacityForTouch()
            }.getOrDefault(.8f)
            (threshold - .01f).coerceIn(0f, .99f)
        } else 1f
        return runCatching {
            constrain()
            if (!attached) { windows.addView(face, params); attached = true }
            else windows.updateViewLayout(face, params)
            if (!editing) savePosition()
            face.invalidate()
        }.isSuccess
    }
    fun render(new: DriveState) {
        reading = new
        val speed = new.speedKmh?.toString() ?: "sin confirmar"
        val limit = new.limitKmh?.toString() ?: "sin confirmar"
        face.contentDescription = "Velocidad: " + speed + ". Límite: " + limit + "." +
            if (new.limitFromTomTom) " Fuente: TomTom." else ""
        face.invalidate()
    }
    fun reposition() {
        if (!attached) return
        constrain(); runCatching { windows.updateViewLayout(face, params) }
    }
    fun close() {
        if (attached) { savePosition(); runCatching { windows.removeViewImmediate(face) }; attached = false }
    }
    private fun savePosition() {
        prefs.edit().putInt("overlay_width_dp", (params.width / density).roundToInt())
            .putInt("overlay_x_px", params.x).putInt("overlay_y_px", params.y).apply()
    }
    private fun constrain() {
        val available = screenSize()
        val maxWidth = minOf(dp(280), available.x.coerceAtLeast(1))
        params.width = params.width.coerceIn(minOf(dp(150), maxWidth), maxWidth)
        params.height = (params.width * 77f / 198f).roundToInt().coerceAtLeast(1)
        val maxX = (available.x - params.width).coerceAtLeast(0)
        val maxY = (available.y - params.height).coerceAtLeast(0)
        params.x = (if (params.x < 0 && !attached) maxX - dp(14) else params.x).coerceIn(0, maxX)
        params.y = (if (params.y < 0 && !attached) maxY - dp(150) else params.y).coerceIn(0, maxY)
    }
    @Suppress("DEPRECATION")
    private fun screenSize(): Point = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        Point(metrics.bounds.width() - bars.left - bars.right, metrics.bounds.height() - bars.top - bars.bottom)
    } else Point().also { windows.defaultDisplay.getSize(it) }
    private fun fill(color: Int) { paint.color = color; paint.style = Paint.Style.FILL }
    private fun stroke(color: Int, width: Float) { paint.color = color; paint.style = Paint.Style.STROKE; paint.strokeWidth = width; paint.strokeCap = Paint.Cap.ROUND }
    private fun label(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, type: Typeface) {
        fill(color); paint.typeface = type; paint.textAlign = Paint.Align.CENTER; paint.textSize = size
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}
