package com.davoyans.rawflow

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the face of an animal (two eyes and a nose) inside a picture area that is already known to show an animal.
 * ML Kit's face detector only knows people, so this looks for what animal faces share: two alike round spots that
 * stand out from the fur, a dark or coloured nose centred below them, and a left half that mirrors the right one.
 * The head and nose come out reliably, the eyes only roughly, so use them for soft effects and never to reshape anything.
 * Shared with Smart Cam; keep the two copies the same. No Android classes in this file.
 */
object AnimalFace {
    /** Points in pixels of the searched picture; [eye] = radius of an eye, [confidence] 0–1. */
    class Face(val leftX: Float, val leftY: Float, val rightX: Float, val rightY: Float, val noseX: Float, val noseY: Float, val eye: Float, val confidence: Float) {
        /** Left, top, right, bottom of the whole head, roughly, ears not included. */
        fun box(): FloatArray { val d = hypot(rightX - leftX, rightY - leftY); val cx = (leftX + rightX + noseX) / 3; val cy = (leftY + rightY + noseY) / 3; return floatArrayOf(cx - d * 1.15f, cy - d * 1.15f, cx + d * 1.15f, cy + d * 1.15f) }
    }
    private class Spot(val x: Float, val y: Float, val r: Float, val s: Float)

    const val MIN_CONFIDENCE = 0.5f
    /** The search works on a picture of about this size (long side). */
    const val SIDE = 240

    /** [g] = brightness 0–255 of the animal's area, [w]×[h], long side about [SIDE]. [blocked] = people's faces (l,t,r,b) to skip. */
    fun find(g: FloatArray, w: Int, h: Int, blocked: List<FloatArray> = emptyList()): Face? {
        if (w < 40 || h < 40) return null
        val spots = spots(g, w, h).filter { p -> blocked.none { p.x in it[0]..it[2] && p.y in it[1]..it[3] } }
        // A pupil is among the darkest things on an animal, whatever the colour of the iris or fur.
        val hist = IntArray(256); for (v in g) hist[v.toInt().coerceIn(0, 255)]++
        var seen = 0; var dark = 0; while (dark < 255 && seen < g.size * 12 / 100) seen += hist[dark++]
        val pupils = spots.filter { p -> var low = 255f; for (yy in -2..2) for (xx in -2..2) low = min(low, sample(g, w, h, p.x + xx * p.r * .3f, p.y + yy * p.r * .3f)); low <= dark + 6 }
        var best: Face? = null
        for (i in pupils.indices) for (j in pupils.indices) {
            val a = pupils[i]; val b = pupils[j]; if (a.x >= b.x) continue
            val dx = b.x - a.x; val dy = b.y - a.y; val d = hypot(dx, dy); val r = (a.r + b.r) / 2
            if (d < 14 || d < r * 2.6f || d > r * 18f || abs(dy) > dx * .7f || max(a.r, b.r) > min(a.r, b.r) * 1.9f) continue
            val c = judge(g, w, h, a, b, d, r) ?: continue
            if (c.confidence > (best?.confidence ?: 0f)) best = c
        }
        return best?.takeIf { it.confidence >= MIN_CONFIDENCE }
    }

    private fun sample(g: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, w - 1.001f); val cy = y.coerceIn(0f, h - 1.001f); val ix = cx.toInt(); val iy = cy.toInt(); val fx = cx - ix; val fy = cy - iy; val i = iy * w + ix
        return (g[i] * (1 - fx) + g[i + 1] * fx) * (1 - fy) + (g[i + w] * (1 - fx) + g[i + w + 1] * fx) * fy
    }

    /** Round spots, dark on light or light on dark, at several sizes. */
    private fun spots(g: FloatArray, w: Int, h: Int): List<Spot> {
        val all = mutableListOf<Spot>()
        val sum = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) { var row = 0.0; for (x in 0 until w) { row += g[y * w + x]; sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row } }
        val dirs = 16; val cs = FloatArray(dirs) { cos(2 * PI * it / dirs).toFloat() }; val sn = FloatArray(dirs) { sin(2 * PI * it / dirs).toFloat() }
        val ring = FloatArray(dirs)
        for (r in floatArrayOf(3f, 4f, 5.5f, 7.5f, 10f, 14f, 19f)) {
            val step = if (r < 5) 1 else 2; val m = (r * 1.7f).toInt() + 1
            var y = m
            while (y < h - m) {
                var x = m
                while (x < w - m) {
                    val k = (r * .6f).roundToInt()
                    val inner = ((sum[(y + k + 1) * (w + 1) + x + k + 1] - sum[(y - k) * (w + 1) + x + k + 1] - sum[(y + k + 1) * (w + 1) + x - k] + sum[(y - k) * (w + 1) + x - k]) / ((2 * k + 1) * (2 * k + 1))).toFloat()
                    var mean = 0f
                    for (d in 0 until dirs) { ring[d] = g[(y + sn[d] * r * 1.6f).roundToInt() * w + (x + cs[d] * r * 1.6f).roundToInt()]; mean += ring[d] }
                    mean /= dirs; val diff = mean - inner
                    if (abs(diff) > 12) {
                        // All around must differ the same way: that drops lines, stripes and fur edges.
                        var agree = 0; for (v in ring) if ((v - inner) * diff > 0 && abs(v - inner) > abs(diff) * .3f) agree++
                        if (agree >= 13) all.add(Spot(x.toFloat(), y.toFloat(), r, abs(diff) / (30f + .35f * max(mean, inner)) * agree / dirs * if (diff > 0) 1f else 0f))
                    }
                    x += step
                }
                y += step
            }
        }
        val kept = mutableListOf<Spot>()
        for (s in all.sortedByDescending { it.s }) { if (kept.none { hypot(it.x - s.x, it.y - s.y) < max(it.r, s.r) * .8f }) kept.add(s); if (kept.size >= 70) break }
        return kept
    }

    private fun judge(g: FloatArray, w: Int, h: Int, a: Spot, b: Spot, d: Float, r: Float): Face? {
        val ux = (b.x - a.x) / d; val uy = (b.y - a.y) / d; val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2
        // Face coordinates: u across (eyes at ±0.5), v down from the eye line, in eye distances.
        fun at(u: Float, v: Float) = sample(g, w, h, mx + (u * ux - v * uy) * d, my + (u * uy + v * ux) * d)
        fun inside(u: Float, v: Float): Boolean { val x = mx + (u * ux - v * uy) * d; val y = my + (u * uy + v * ux) * d; return x >= 0 && y >= 0 && x < w && y < h }
        if (!inside(-.8f, 0f) || !inside(.8f, 0f) || !inside(0f, 1f)) return null
        // Mirror symmetry of the band from above the eyes to the mouth.
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0; var n = 0
        var v = -.45f
        while (v <= 1.05f) { var u = .08f; while (u <= .9f) { val p = at(-u, v).toDouble(); val q = at(u, v).toDouble(); sx += p; sy += q; sxx += p * p; syy += q * q; sxy += p * q; n++; u += .08f }; v += .08f }
        val vx = sxx - sx * sx / n; val vy = syy - sy * sy / n; if (vx < 1 || vy < 1) return null
        val mirror = ((sxy - sx * sy / n) / sqrt(vx * vy)).toFloat()
        // Nose: the patch on the middle line that differs most from the fur on both sides of it.
        var nose = 0f; var nv = 0f; var nu = 0f
        v = .4f
        while (v <= 1.25f) {
            for (u in floatArrayOf(-.08f, 0f, .08f)) {
                val centre = (at(u, v) + at(u - .07f, v) + at(u + .07f, v) + at(u, v + .06f)) / 4
                val left = (at(u - .32f, v) + at(u - .32f, v - .08f)) / 2; val right = (at(u + .32f, v) + at(u + .32f, v - .08f)) / 2
                val k = min(left, right) - centre; val s = k / (25f + .3f * max(left, right))
                if (s > nose) { nose = s; nv = v; nu = u }
            }
            v += .05f
        }
        // Between the eyes there is fur, unlike between two dark spots of a pattern.
        val ea = sample(g, w, h, a.x, a.y); val eb = sample(g, w, h, b.x, b.y)
        val alike = 1f - (abs(ea - eb) / 90f).coerceIn(0f, 1f)
        val eyes = min(1f, sqrt(a.s * b.s)); val level = 1f - abs(atan2(uy, ux)) / .75f
        // The two eyes span a good part of a head; close pairs are usually nostrils, whisker spots or fur marks.
        val span = ((d / min(w, h) - .06f) / .24f).coerceIn(0f, 1f)
        val confidence = .3f * mirror.coerceIn(0f, 1f) + .2f * min(1f, nose) + .2f * eyes + .05f * alike + .05f * level + .2f * span
        if (mirror < .35f || nose < .18f || eyes < .2f) return null
        return Face(a.x, a.y, b.x, b.y, mx + (nu * ux - nv * uy) * d, my + (nu * uy + nv * ux) * d, r, confidence)
    }
}
