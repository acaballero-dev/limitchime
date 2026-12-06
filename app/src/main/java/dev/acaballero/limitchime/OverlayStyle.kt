package dev.acaballero.limitchime

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class OverlayLayout(val title: String) {
    CLASSIC("Clásico"), TOWER("Vertical"), STRIP("Franja"), SIGN_FIRST("Señal primero");
    fun fit(width: Float, height: Float): OverlayLayout = when {
        this == TOWER && height < 97f -> CLASSIC
        this == STRIP && width < 151f -> CLASSIC
        else -> this
    }
}
internal enum class OverlayNumberFont(val title: String) {
    SEGMENTS("Segmentos"), BARLOW("Barlow"), CONDENSED("Estrecho");
}

internal data class OverlayGeometry(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun inBounds(screenW: Int, screenH: Int, density: Float): OverlayGeometry {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val maxW = minOf((OverlayStyle.MAX_WIDTH * density).roundToInt().coerceAtLeast(1), safeW)
        val maxH = minOf((OverlayStyle.MAX_HEIGHT * density).roundToInt().coerceAtLeast(1), safeH)
        val w = width.coerceIn(minOf((OverlayStyle.MIN_WIDTH * density).roundToInt(), maxW).coerceAtLeast(1), maxW)
        val h = height.coerceIn(minOf((OverlayStyle.MIN_HEIGHT * density).roundToInt(), maxH).coerceAtLeast(1), maxH)
        return OverlayGeometry(x.coerceIn(0, safeW - w), y.coerceIn(0, safeH - h), w, h)
    }
}

internal data class OverlayStyle(
    val layout: OverlayLayout = OverlayLayout.CLASSIC,
    val font: OverlayNumberFont = OverlayNumberFont.SEGMENTS,
    val widthDp: Int = 198,
    val heightDp: Int = 77,
    val background: Int = GRAPHITE,
    val foreground: Int = WHITE_PHOSPHOR,
    val opacity: Int = 100,
    val insetDp: Int = 0,
    val showSpeed: Boolean = true,
    val showLimit: Boolean = true,
    val showUnit: Boolean = true,
    val showLimitLabel: Boolean = false,
    val showBorder: Boolean = true,
    val showDivider: Boolean = true,
    val showSource: Boolean = true,
) {
    fun safe(): OverlayStyle {
        val bg = background or Color.BLACK
        val fg = foreground or Color.BLACK
        val chosenFg = if (contrast(bg, fg) >= 4.5) fg else legibleOn(bg)
        return copy(
            widthDp = widthDp.coerceIn(MIN_WIDTH, MAX_WIDTH),
            heightDp = heightDp.coerceIn(MIN_HEIGHT, MAX_HEIGHT),
            background = bg,
            foreground = chosenFg,
            opacity = opacity.coerceIn(20, 100),
            insetDp = insetDp.coerceIn(0, 14),
            showSpeed = showSpeed || !showLimit,
        )
    }

    fun withColors(bg: Int, fg: Int): OverlayStyle = copy(background = bg, foreground = fg).safe()

    companion object {
        const val MIN_WIDTH = 82
        const val MAX_WIDTH = 4096
        const val MIN_HEIGHT = 42
        const val MAX_HEIGHT = 4096
        const val GRAPHITE = 0xFF161A1B.toInt()
        const val WHITE_PHOSPHOR = 0xFFEDF1E9.toInt()

        fun legibleOn(background: Int): Int =
            if (contrast(background, Color.WHITE) >= contrast(background, Color.BLACK)) Color.WHITE else Color.BLACK

        fun contrast(a: Int, b: Int): Double {
            fun l(c: Int): Double {
                fun channel(x: Int): Double {
                    val y = x / 255.0
                    return if (y <= .04045) y / 12.92 else ((y + .055) / 1.055).pow(2.4)
                }
                return .2126 * channel(Color.red(c)) + .7152 * channel(Color.green(c)) + .0722 * channel(Color.blue(c))
            }
            val x=l(a);val y=l(b)
            return (max(x,y)+.05)/(min(x,y)+.05)
        }
    }
}

internal enum class OverlayPreset(val title: String, val model: OverlayStyle) {
    GRAPHITE("Grafito", OverlayStyle()),
    AMBER("Ámbar", OverlayStyle(background = 0xFF22160C.toInt(), foreground = 0xFFFFCB80.toInt())),
    PAPER("Papel", OverlayStyle(layout = OverlayLayout.STRIP, font = OverlayNumberFont.BARLOW,
        widthDp = 242, heightDp = 61, background = 0xFFF9EFD9.toInt(), foreground = 0xFF2D2924.toInt(), showDivider = false)),
    VERTICAL("Torre nocturna", OverlayStyle(layout = OverlayLayout.TOWER, font = OverlayNumberFont.CONDENSED,
        widthDp = 132, heightDp = 166, background = 0xFF141E2C.toInt(), foreground = 0xFFC9EDFA.toInt(), showLimitLabel = true)),
    SIGN("Señal", OverlayStyle(layout = OverlayLayout.SIGN_FIRST, font = OverlayNumberFont.BARLOW,
        widthDp = 192, heightDp = 78, background = 0xFF142925.toInt(), foreground = 0xFFD8F3DE.toInt())),
}

internal class OverlayPrefs(private val shared: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE))

    fun load(): OverlayStyle {
        val legacyWidth = shared.getInt(LEGACY_W, 198).coerceIn(150, 280)
        val old = OverlayStyle(widthDp = legacyWidth, heightDp = (legacyWidth * 77f / 198f).roundToInt())
        val raw = shared.getString(APPEARANCE, null) ?: return old.safe()
        val data = runCatching { JSONObject(raw) }.getOrNull() ?: return old.safe()
        return OverlayStyle(
            layout = OverlayLayout.entries.find { it.name == data.optString("layout") } ?: old.layout,
            font = OverlayNumberFont.entries.find { it.name == data.optString("font") } ?: old.font,
            widthDp = data.optInt("w", old.widthDp), heightDp = data.optInt("h", old.heightDp),
            background = data.optInt("bg", old.background), foreground = data.optInt("fg", old.foreground),
            opacity = data.optInt("alpha", old.opacity), insetDp = data.optInt("padding", old.insetDp),
            showSpeed = data.optBoolean("speed", old.showSpeed), showLimit = data.optBoolean("limit", old.showLimit),
            showUnit = data.optBoolean("units", old.showUnit), showLimitLabel = data.optBoolean("label", old.showLimitLabel),
            showBorder = data.optBoolean("border", old.showBorder), showDivider = data.optBoolean("split", old.showDivider),
            showSource = data.optBoolean("source", old.showSource),
        ).safe()
    }

    fun save(style: OverlayStyle) = shared.edit().putString(APPEARANCE, encode(style.safe())).apply()

    fun reset() = shared.edit().remove(LEGACY_W).remove(LEGACY_X).remove(LEGACY_Y)
        .remove(X_ANCHOR).remove(Y_ANCHOR).putString(APPEARANCE, encode(OverlayStyle())).apply()

    fun x(savedRange: Int, default: Int): Int = coordinate(X_ANCHOR, LEGACY_X, savedRange, default)
    fun y(savedRange: Int, default: Int): Int = coordinate(Y_ANCHOR, LEGACY_Y, savedRange, default)
    private fun coordinate(anchor: String, legacy: String, range: Int, default: Int): Int {
        val ratio = shared.getFloat(anchor, Float.NaN)
        if (ratio.isFinite()) return (range * ratio.coerceIn(0f,1f)).roundToInt()
        return shared.getInt(legacy, -1).takeIf { it >= 0 }?.coerceIn(0, range) ?: default.coerceIn(0, range)
    }

    fun savePlacement(style: OverlayStyle, x: Int, y: Int, xRange: Int, yRange: Int) {
        val edit = shared.edit().remove(LEGACY_X).remove(LEGACY_Y)
        if (xRange > 0) edit.putFloat(X_ANCHOR, (x.toFloat()/xRange).coerceIn(0f,1f))
        if (yRange > 0) edit.putFloat(Y_ANCHOR, (y.toFloat()/yRange).coerceIn(0f,1f))
        // With no movement range, keep the old normalized anchor for the next resize/rotation.
        edit.putString(APPEARANCE, encode(style.safe())).apply()
    }

    private fun encode(s: OverlayStyle): String = JSONObject()
        .put("layout", s.layout.name).put("font", s.font.name).put("w", s.widthDp).put("h", s.heightDp)
        .put("bg", s.background).put("fg", s.foreground).put("alpha", s.opacity).put("padding", s.insetDp)
        .put("speed", s.showSpeed).put("limit", s.showLimit).put("units", s.showUnit).put("label", s.showLimitLabel)
        .put("border", s.showBorder).put("split", s.showDivider).put("source", s.showSource).toString()

    companion object {
        const val APPEARANCE = "overlay_appearance_v1"
        private const val LEGACY_W = "overlay_width_dp"
        private const val LEGACY_X = "overlay_x_px"
        private const val LEGACY_Y = "overlay_y_px"
        private const val X_ANCHOR = "overlay_anchor_x"
        private const val Y_ANCHOR = "overlay_anchor_y"
    }
}
