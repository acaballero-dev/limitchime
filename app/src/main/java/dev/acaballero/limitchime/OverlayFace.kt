package dev.acaballero.limitchime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.min

/** The exact same painter powers the preview and the system window. Text never stretches with aspect. */
internal class OverlayFace(context: Context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val body = context.resources.getFont(R.font.barlow_regular)
    private val barlow = context.resources.getFont(R.font.barlow_semibold)
    private val narrow = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val signColor = Color.rgb(250,245,232)
    private val signRed = Color.rgb(171,48,36)
    private val signText = Color.rgb(34,35,30)
    private var foreground = OverlayStyle.WHITE_PHOSPHOR
    private var ghost = Color.rgb(39,47,48)
    private var muted = Color.rgb(188,199,193)
    private var edge = Color.rgb(83,94,97)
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

    fun draw(canvas: Canvas, width: Float, height: Float, density: Float, input: OverlayStyle,
             reading: DriveState, editing: Boolean = false) {
        if (width <= 0f || height <= 0f) return
        val actualDensity = density.coerceAtLeast(.1f)
        val w = width / actualDensity; val h = height / actualDensity
        val compact = w < 115f || h < 54f
        val original = input.safe()
        val s = if (compact) original.copy(showUnit=false,showLimitLabel=false,insetDp=minOf(3,original.insetDp)) else original
        val l = s.layout.fit(w,h)
        val inset = s.insetDp.toFloat().coerceAtMost((min(w,h) - 12f).coerceAtLeast(0f)*.16f)
        val frame = RectF(inset, inset, w-inset, h-inset)
        foreground = s.foreground
        if (s.background == OverlayStyle.GRAPHITE && s.foreground == OverlayStyle.WHITE_PHOSPHOR) {
            ghost = Color.rgb(39,47,48); muted = Color.rgb(188,199,193); edge = Color.rgb(83,94,97)
        } else {
            ghost = blend(s.background, foreground, .11f)
            muted = blend(s.background, foreground, .89f).takeIf { OverlayStyle.contrast(s.background,it) >= 4.5 } ?: foreground
            edge = blend(s.background, foreground, .33f)
        }
        canvas.save()
        canvas.translate(0f,0f)
        canvas.scale(actualDensity,actualDensity)
        val radius = if (l == OverlayLayout.STRIP) 2f else 4f
        fill(s.background); canvas.drawRoundRect(0f,0f,w,h,radius,radius,paint)
        if (s.showBorder || editing) {
            stroke(edge, if (editing) 2f else 1f)
            canvas.drawRoundRect(1f,1f,w-1f,h-1f,radius,radius,paint)
        }
        if (!s.showLimit) {
            area(canvas,frame,107f,77f) { speed(canvas,s,reading) }
        } else if (!s.showSpeed) {
            area(canvas,frame,91f,77f) { limit(canvas,s,reading) }
        } else when(l) {
            OverlayLayout.TOWER -> {
                val split = frame.top + frame.height()*.51f
                val speedBox = RectF(frame.left,frame.top,frame.right,split)
                val limitBox = RectF(frame.left,split,frame.right,frame.bottom)
                area(canvas,speedBox,107f,77f) { speed(canvas,s,reading) }
                area(canvas,limitBox,91f,77f) { limit(canvas,s,reading) }
                if (s.showDivider) {
                    stroke(edge,1f); canvas.drawLine(frame.left+10f,split,frame.right-10f,split,paint)
                }
            }
            else -> {
                val proportion = when(l) {
                    OverlayLayout.STRIP -> .62f
                    OverlayLayout.SIGN_FIRST -> .44f
                    else -> 107f/198f
                }
                val split = frame.left + frame.width()*proportion
                val left = RectF(frame.left,frame.top,split,frame.bottom)
                val right = RectF(split,frame.top,frame.right,frame.bottom)
                val speedBox = if (l == OverlayLayout.SIGN_FIRST) right else left
                val limitBox = if (l == OverlayLayout.SIGN_FIRST) left else right
                if (l == OverlayLayout.STRIP) {
                    // Inline speed and unit are tuned for a low window. Limit remains an independent sign.
                    area(canvas,speedBox,125f,64f) { speed(canvas,s,reading,strip = true) }
                } else area(canvas,speedBox,107f,77f) { speed(canvas,s,reading) }
                area(canvas,limitBox,91f,77f) { limit(canvas,s,reading) }
                if (s.showDivider) {
                    stroke(edge,1f)
                    val margin = min(frame.height()*.14f,11f)
                    canvas.drawLine(split,frame.top+margin,split,frame.bottom-margin,paint)
                }
                if (l == OverlayLayout.STRIP) {
                    stroke(edge,1f)
                    canvas.drawLine(frame.left+7f,frame.bottom-5f,split-5f,frame.bottom-5f,paint)
                }
            }
        }
        if (editing) {
            fill(s.background); canvas.drawRoundRect(w-27f,0f,w,25f,3f,3f,paint)
            stroke(foreground,1.8f); canvas.drawLine(w-21f,11f,w-16f,16f,paint); canvas.drawLine(w-16f,16f,w-7f,7f,paint)
            canvas.drawLine(w-15f,h-4f,w-4f,h-15f,paint); canvas.drawLine(w-9f,h-4f,w-4f,h-9f,paint)
        }
        canvas.restore()
    }

    private fun area(c: Canvas, r: RectF, baseW: Float, baseH: Float, content: () -> Unit) {
        val scale = min(r.width()/baseW,r.height()/baseH)
        if (scale <= 0f) return
        c.save()
        c.clipRect(r)
        c.translate(r.centerX()-scale*baseW/2f, r.centerY()-scale*baseH/2f)
        c.scale(scale,scale)
        content()
        c.restore()
    }

    private fun speed(c: Canvas, style: OverlayStyle, reading: DriveState, strip: Boolean = false) {
        val text = reading.speedKmh?.takeIf { it in 0..999 }?.toString()
        val fixed = reading.fixedCapKmh
        val unit = when {
            fixed != null && style.showUnit -> "km/h  ·  TOPE $fixed"
            fixed != null -> "TOPE $fixed"
            style.showUnit -> "km/h"
            else -> null
        }
        val centered = if (strip && unit == "km/h") 44f else if (strip) 62.5f else 53.5f
        val centerY = if (strip) 28f else if (unit == null) 38.5f else 31f
        val numberFont = when (style.font) {
            OverlayNumberFont.BARLOW -> barlow
            else -> narrow
        }
        if (text == null) label(c,"—",centered,centerY+2f,32f,foreground,numberFont)
        else if (style.font != OverlayNumberFont.SEGMENTS) {
            label(c,text,centered,centerY,if (text.length > 2) 45f else 55f,foreground,numberFont)
        } else {
            val scale = if (text.length > 2) 1.53f else 1.85f
            val x0 = centered-(19f*(text.length-1)+15f)*scale/2f
            val y0 = centerY-14f*scale
            text.forEachIndexed { at,ch ->
                val x = x0+at*19f*scale
                val mask = masks[ch.digitToInt()]
                segments.forEachIndexed { i, poly ->
                    path.rewind()
                    path.moveTo(x+scale*poly[0],y0+scale*poly[1])
                    for (j in 2 until poly.size step 2) path.lineTo(x+scale*poly[j],y0+scale*poly[j+1])
                    path.close()
                    fill(if ('0'+i in mask) foreground else ghost)
                    c.drawPath(path,paint)
                }
            }
        }
        if (unit != null) {
            if (strip && unit == "km/h") label(c,unit,105f,42f,14f,muted,body)
            else label(c,unit,centered,if (strip) 59f else 65f,12f,muted,body)
        }
    }

    private fun limit(c: Canvas, s: OverlayStyle, reading: DriveState) {
        val limit = reading.limitKmh
        val center = 46f
        if (limit == null) {
            val cap = reading.personalCapKmh ?: reading.fixedCapKmh?.takeUnless { s.showSpeed }
            if (cap != null) {
                label(c,"SIN DATO",center,26f,13f,muted,body)
                label(c,"TOPE $cap",center,49f,17f,foreground,barlow)
            } else {
                label(c,"—",center,30f,29f,foreground,narrow)
                label(c,"SIN DATO",center,56f,12f,muted,body)
            }
            return
        }
        val y = if (s.showLimitLabel) 44f else 38f
        if (s.showLimitLabel) label(c,"LÍMITE",center,11f,12f,muted,barlow)
        val attribution = if (reading.limitFromTomTom) "TomTom" else if (s.showLimitLabel && s.showSource) "Mapa offline" else null
        val radius = if (s.showLimitLabel) if (attribution == null) 24f else 21f else 25f
        fill(signColor); c.drawCircle(center,y,radius,paint)
        stroke(signRed,4f); c.drawCircle(center,y,radius-2f,paint)
        label(c,limit.toString(),center,y+1f,
            (if (limit >= 100) 22f else 26f)*(radius/25f),signText,narrow)
        if (attribution != null) label(c,attribution,center,70f,10f,muted,body)
    }
    private fun fill(color: Int) { paint.color = color; paint.style = Paint.Style.FILL }
    private fun stroke(color: Int,width: Float) {
        paint.color = color; paint.style = Paint.Style.STROKE; paint.strokeWidth = width; paint.strokeCap = Paint.Cap.ROUND
    }
    private fun label(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, font: Typeface) {
        fill(color); paint.typeface = font; paint.textAlign = Paint.Align.CENTER; paint.textSize = size
        canvas.drawText(text,x,y-(paint.ascent()+paint.descent())/2f,paint)
    }
    private fun blend(a: Int,b: Int,k: Float): Int = Color.rgb(
        (Color.red(a)*(1-k)+Color.red(b)*k).toInt(),
        (Color.green(a)*(1-k)+Color.green(b)*k).toInt(),
        (Color.blue(a)*(1-k)+Color.blue(b)*k).toInt(),
    )
}
