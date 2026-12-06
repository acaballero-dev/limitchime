package dev.acaballero.limitchime

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Point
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

internal object OverlayWindowPolicy {
    fun flags(editing: Boolean) = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        (if (editing) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

    fun opacity(requested: Int, maximumForTouch: Float?, editing: Boolean): Float {
        if (editing) return 1f
        val desired = requested.coerceIn(20,100) / 100f
        val max = maximumForTouch?.takeIf { it.isFinite() } ?: return desired
        return minOf(desired, (max-.01f).coerceIn(0f,.99f))
    }
}

internal class OverlayController(private val context: Context, private val done: () -> Unit) {
    private val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        display?.let {
            context.createDisplayContext(it).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } ?: context
    } else context
    private val windows = windowContext.getSystemService(WindowManager::class.java)
    private val prefs = OverlayPrefs(context)
    private val density get() = windowContext.resources.displayMetrics.density
    private fun dp(value: Int) = (value*density).roundToInt()
    private var style = prefs.load()
    private var attached = false
    private var editing = false
    private var reading = DriveState()
    private var originX = 0f
    private var originY = 0f
    private var starting = OverlayGeometry(0,0,dp(198),dp(77))
    private enum class Gesture { MOVE, RESIZE, ACCEPT }
    private var gesture: Gesture? = null
    private val painter = OverlayFace(windowContext)
    private val params = WindowManager.LayoutParams(
        dp(style.widthDp),dp(style.heightDp),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        OverlayWindowPolicy.flags(false),PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    private val face = object : View(windowContext) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            painter.draw(canvas,width.toFloat(),height.toFloat(),density,style,reading,editing)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!editing) return false
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    originX=event.rawX; originY=event.rawY
                    starting = OverlayGeometry(params.x,params.y,params.width,params.height)
                    val xPadding = minOf(dp(30),width/3)
                    val yPadding = minOf(dp(28),height/3)
                    gesture = when {
                        event.x > width-xPadding && event.y > height-yPadding -> Gesture.RESIZE
                        event.x > width-xPadding && event.y < yPadding -> Gesture.ACCEPT
                        else -> Gesture.MOVE
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx=(event.rawX-originX).roundToInt()
                    val dy=(event.rawY-originY).roundToInt()
                    val size=screenSize()
                    val next=when(gesture) {
                        Gesture.RESIZE -> starting.copy(width=starting.width+dx,height=starting.height+dy)
                        Gesture.MOVE -> starting.copy(x=starting.x+dx,y=starting.y+dy)
                        else -> null
                    }
                    if (next != null) {
                        apply(next.inBounds(size.x,size.y,density))
                        runCatching { windows.updateViewLayout(this,params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val finished = gesture
                    gesture = null
                    when(finished) {
                        Gesture.MOVE -> persistGesture(resized = false)
                        Gesture.RESIZE -> persistGesture(resized = true)
                        Gesture.ACCEPT -> if (abs(event.rawX-originX)<dp(12) && abs(event.rawY-originY)<dp(12)) {
                            performClick(); done()
                        }
                        null -> Unit
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    gesture = null
                    apply(starting)
                    runCatching { windows.updateViewLayout(this,params) }
                }
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }

    fun show(edit: Boolean): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        editing = edit
        gesture = null
        return runCatching {
            refreshParams()
            if (!attached) { windows.addView(face,params); attached = true }
            else windows.updateViewLayout(face,params)
            face.invalidate()
        }.isSuccess
    }

    fun refreshPreferences(): Boolean {
        if (!attached || !Settings.canDrawOverlays(context)) return false
        return runCatching {
            refreshParams()
            windows.updateViewLayout(face,params)
            face.invalidate()
        }.isSuccess
    }

    private fun refreshParams() {
        style = prefs.load()
        val bounds = screenSize()
        val fit = OverlayGeometry(0,0,dp(style.widthDp),dp(style.heightDp)).inBounds(bounds.x,bounds.y,density)
        val rangeX=(bounds.x-fit.width).coerceAtLeast(0)
        val rangeY=(bounds.y-fit.height).coerceAtLeast(0)
        apply(fit.copy(x=prefs.x(rangeX,rangeX-dp(14)),y=prefs.y(rangeY,rangeY-dp(150))))
        params.flags = OverlayWindowPolicy.flags(editing)
        val maxOpacity = if (!editing && Build.VERSION.SDK_INT>=Build.VERSION_CODES.S) runCatching {
            windowContext.getSystemService(InputManager::class.java).getMaximumObscuringOpacityForTouch()
        }.getOrDefault(.8f) else null
        params.alpha = OverlayWindowPolicy.opacity(style.opacity,maxOpacity,editing)
    }

    fun render(new: DriveState): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        reading = new
        val speed = new.speedKmh?.let { "$it km/h" } ?: "sin confirmar"
        val limit = new.limitKmh?.toString() ?: "sin confirmar"
        face.contentDescription = buildString {
            if (style.showSpeed) append("Velocidad: ${speed}. ")
            if (style.showLimit) append("Límite: ${limit}.")
            if (style.showLimit && new.limitFromTomTom) append(" Fuente: TomTom.")
            if (editing) append(" Edición del flotante.")
        }
        face.invalidate()
        return true
    }

    fun reposition() { refreshPreferences() }
    fun close() {
        if (attached) {
            runCatching { windows.removeViewImmediate(face) }
            attached = false
        }
    }
    private fun persistGesture(resized: Boolean) {
        val screen=screenSize()
        if (resized) style=style.copy(widthDp=(params.width/density).roundToInt(),heightDp=(params.height/density).roundToInt()).safe()
        prefs.savePlacement(style,params.x,params.y,(screen.x-params.width).coerceAtLeast(0),(screen.y-params.height).coerceAtLeast(0))
    }
    private fun apply(geometry: OverlayGeometry) {
        params.x=geometry.x;params.y=geometry.y;params.width=geometry.width;params.height=geometry.height
    }
    @Suppress("DEPRECATION")
    private fun screenSize(): Point = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val metrics=windows.currentWindowMetrics
        val bars=metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        Point((metrics.bounds.width()-bars.left-bars.right).coerceAtLeast(1),(metrics.bounds.height()-bars.top-bars.bottom).coerceAtLeast(1))
    } else Point().also { windows.defaultDisplay.getSize(it) }
}
