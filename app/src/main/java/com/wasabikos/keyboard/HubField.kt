package com.wasabikos.keyboard

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.sqrt

/** T3 codeDrift: fixed dot grid, four moving elliptical masks and one continuous spectrum. */
internal class HubField(private val density: Float) {
    companion object {
        val BACKGROUND = 0xff141414.toInt()
        const val RADIUS_DP = 26f
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.48f
    }
    private val easing = android.view.animation.PathInterpolator(.42f, 0f, .58f, 1f)
    private var w = 0f
    private var h = 0f
    private val counts = IntArray(18)
    private var dots = emptyArray<FloatArray>()

    private fun resize(width: Float, height: Float) {
        w = width
        h = height
        val span = (w * .891f + h * .454f) / 2
        ink.shader = LinearGradient(w/2-span*.891f, h/2-span*.454f, w/2+span*.891f, h/2+span*.454f,
            intArrayOf(0xff67ebdc.toInt(),0xffcaea79.toInt(),0xffffad6b.toInt(),0xfff37daa.toInt(),
                0xffa48afe.toInt(),0xff66cfff.toInt(),0xff6bedbb.toInt()),
            floatArrayOf(.02f,.14f,.24f,.39f,.60f,.78f,1f), Shader.TileMode.CLAMP)
        dots = Array(counts.size) { FloatArray(512) }
    }

    private fun ring(x: Float, y: Float, inner: Float, peak: Float, outer: Float): Float {
        val r = sqrt(x*x + y*y)
        return when {
            r <= inner || r >= outer -> 0f
            r < peak -> (r-inner)/(peak-inner)
            else -> (outer-r)/(outer-peak)
        }
    }

    // Distance to the same rounded outline used by the keyboard panel, in dp.
    private fun edgeFade(x: Float, y: Float): Float {
        val dx = RADIUS_DP - minOf(x, w - x)
        val dy = RADIUS_DP - minOf(y, h - y)
        val distance = RADIUS_DP - if (dx > 0 && dy > 0) sqrt(dx*dx + dy*dy) else maxOf(dx, dy)
        // Reserve the dot radius before blending to avoid clipping even a single dot.
        val f = ((distance - ink.strokeWidth / 2f) / 22f).coerceIn(0f, 1f)
        return f * f * (3f - 2f * f)
    }

    fun draw(canvas: Canvas, width: Int, height: Int, ms: Long) {
        canvas.drawColor(BACKGROUND)
        if (width <= 0 || height <= 0) return
        if (w != width/density || h != height/density) resize(width/density, height/density)
        val t = easing.getInterpolation(1f - kotlin.math.abs(ms % 36000L / 18000f - 1f))
        counts.fill(0)
        var y = 2.5f
        while (y < h) {
            var x = 2.5f
            while (x < w) {
                val a = ring((x-w*.21f+30-75*t)/320,(y+18)/172,.22f,.51f,.85f)
                val b = ring((x-w*.84f-38+78*t)/400,(y-h*1.06f)/220,.17f,.51f,.85f)
                val c = ring((x+w*.06f)/215,(y-h*.84f-23+43*t)/360,.25f,.52f,.87f)
                val d = ring((x-w*1.04f)/170,(y-h*.30f+24-56*t)/290,.21f,.53f,.86f)
                val k = ((1-(1-a)*(1-b)*(1-c)*(1-d))*edgeFade(x,y)*17+.5f).toInt()
                if (k > 0) {
                    val i = counts[k]
                    if (i == dots[k].size) dots[k] = dots[k].copyOf(i*2)
                    dots[k][i] = x
                    dots[k][i+1] = y
                    counts[k] += 2
                }
                x += 5
            }
            y += 5
        }
        canvas.save()
        canvas.scale(density,density)
        for (k in 1..17) if (counts[k] > 0) {
            ink.alpha = (k*2.55f+.5f).toInt()
            canvas.drawPoints(dots[k],0,counts[k],ink)
        }
        canvas.restore()
    }
}
