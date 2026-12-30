package com.davoyans.rawflow

import kotlin.math.*

/** Measurements in a 400-pixel-wide face crop; coordinates use the image's top-left origin. */
internal object BlemishDetector {
    data class Eye(val x: Double, val y: Double, val width: Double)
    data class Spot(val x: Int, val y: Int, val radius: Double, val strength: Double)

    private fun median(a: List<Float>): Float {
        val s = a.sorted(); return (s[(s.size - 1) / 2] + s[s.size / 2]) / 2f
    }
    private fun spread(a: List<Float>): Float {
        val m = a.average(); return sqrt(a.sumOf { (it - m).pow(2) } / a.size).toFloat()
    }
    internal fun blur(src: FloatArray, w: Int, h: Int, sigma: Double): FloatArray {
        val radius = ceil(3 * sigma).toInt()
        val k = DoubleArray(radius * 2 + 1) { exp(-((it - radius) * (it - radius)) / (2 * sigma * sigma)) }
        val total = k.sum(); for (i in k.indices) k[i] /= total
        val tmp = FloatArray(src.size); val out = FloatArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0.0; for (j in k.indices) v += k[j] * src[y * w + (x + j - radius).coerceIn(0, w - 1)]
            tmp[y * w + x] = v.toFloat()
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0.0; for (j in k.indices) v += k[j] * tmp[(y + j - radius).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = v.toFloat()
        }
        return out
    }

    /** A small, feathered color-difference tile, mapped to an uncropped source image. */
    data class Patch(val left: Float, val top: Float, val right: Float, val bottom: Float,
                     val width: Int, val height: Int, val delta: Array<FloatArray>) {
        fun change(x: Float, y: Float, channel: Int): Float {
            if (x < left || x > right || y < top || y > bottom) return 0f
            val px = ((x - left) / (right - left) * (width - 1)).coerceIn(0f, (width - 1).toFloat())
            val py = ((y - top) / (bottom - top) * (height - 1)).coerceIn(0f, (height - 1).toFloat())
            val x0 = px.toInt(); val y0 = py.toInt(); val x1 = min(x0 + 1, width - 1); val y1 = min(y0 + 1, height - 1)
            val fx = px - x0; val fy = py - y0; val a = delta[channel]
            val top = a[y0 * width + x0] * (1 - fx) + a[y0 * width + x1] * fx
            val bottom = a[y1 * width + x0] * (1 - fx) + a[y1 * width + x1] * fx
            return top * (1 - fy) + bottom * fy
        }
    }

    fun patch(pixels: IntArray, w: Int, h: Int, spot: Spot, bounds: FloatArray): Patch? {
        val radius = spot.radius; val reach = radius * 2.4; val margin = ceil(3.6 * radius).toInt() + 2
        val left = max(0, spot.x - margin); val top = max(0, spot.y - margin)
        val right = min(w, spot.x + margin + 1); val bottom = min(h, spot.y + margin + 1)
        val tw = right - left; val th = bottom - top
        if (tw < 2 || th < 2) return null
        val tile = Array(3) { c ->
            val src = FloatArray(tw * th) { i -> (pixels[(top + i / tw) * w + left + i % tw] ushr (16 - c * 8) and 255) / 255f }
            blur(src, tw, th, radius * .6)
        }
        fun light(i: Int): Double {
            fun linear(v: Float) = if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
            return log2(.2126 * linear(tile[0][i]) + .7152 * linear(tile[1][i]) + .0722 * linear(tile[2][i]) + .004)
        }
        val center = (spot.y - top) * tw + spot.x - left; val own = light(center)
        val ring = (0 until 8).mapNotNull { step ->
            val angle = step * PI / 4
            val x = (spot.x + 2.6 * radius * cos(angle)).roundToInt().coerceIn(left, right - 1) - left
            val y = (spot.y + 2.6 * radius * sin(angle)).roundToInt().coerceIn(top, bottom - 1) - top
            val i = y * tw + x; val difference = light(i) - own
            if (difference > -.7 && difference < 1.1) x to y else null
        }
        if (ring.isEmpty()) return null
        val delta = Array(3) { FloatArray(tw * th) }
        for (y in 0 until th) for (x in 0 until tw) {
            val edge = ((reach - hypot((x + left - spot.x).toDouble(), (y + top - spot.y).toDouble())) / (1.1 * radius)).coerceIn(0.0, 1.0)
            if (edge == 0.0) continue
            val amount = edge * edge * (3 - 2 * edge); var weight = 0.0; val color = DoubleArray(3)
            for ((rx, ry) in ring) {
                val k = 1.0 / ((x - rx).toDouble().pow(2) + (y - ry).toDouble().pow(2) + 2)
                weight += k; for (c in 0..2) color[c] += k * tile[c][ry * tw + rx]
            }
            for (c in 0..2) delta[c][y * tw + x] = (amount * (color[c] / weight - tile[c][y * tw + x])).toFloat()
        }
        val bw = bounds[2] - bounds[0]; val bh = bounds[3] - bounds[1]
        return Patch(bounds[0] + left.toFloat() / w * bw, bounds[1] + top.toFloat() / h * bh,
            bounds[0] + (right - 1f) / w * bw, bounds[1] + (bottom - 1f) / h * bh, tw, th, delta)
    }

    fun find(pixels: IntArray, w: Int, h: Int, left: Eye, right: Eye): List<Spot> {
        require(pixels.size == w * h)
        val dx = right.x - left.x; val dy = right.y - left.y; val distance = hypot(dx, dy)
        if (distance <= 20) return emptyList()
        val mx = (left.x + right.x) / 2; val my = (left.y + right.y) / 2; val ux = dx / distance; val uy = dy / distance
        fun place(x: Int, y: Int): Pair<Double, Double> { val px = x - mx; val py = y - my; return (px * ux + py * uy) / distance to (py * ux - px * uy) / distance }
        fun ellipse(u: Double, v: Double, cu: Double, cv: Double, ru: Double, rv: Double) = ((u - cu) / ru).pow(2) + ((v - cv) / rv).pow(2) < 1
        val leftWidth = min(.4, .62 * left.width / distance); val rightWidth = min(.4, .62 * right.width / distance)
        val linear = FloatArray(256) { i -> val c = i / 255.0; ((if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)) + .004).toFloat() }
        val red = FloatArray(pixels.size); val light = FloatArray(pixels.size); val redOnly = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]; val r = linear[p ushr 16 and 255]; val g = linear[p ushr 8 and 255]; val b = linear[p and 255]
            red[i] = log2(r / g); light[i] = log2(.2126f * r + .7152f * g + .0722f * b); redOnly[i] = log2(r)
        }
        val evenRed = blur(red, w, h, 3.0); val evenLight = blur(light, w, h, 3.0)
        val cell = 4; val cols = w / cell; val rows = h / cell
        if (cols == 0 || rows == 0) return emptyList()
        val samples = mutableListOf<Int>()
        for (row in 0 until rows) for (col in 0 until cols) {
            val (u, v) = place(col * cell + 2, row * cell + 2)
            if (abs(u) < .75 && v > .3 && v < .75) samples.add(row * cols + col)
        }
        if (samples.size <= 20) return emptyList()
        fun pixel(i: Int) = (i / cols * cell + 2) * w + i % cols * cell + 2
        val usualRed = median(samples.map { evenRed[pixel(it)] }); val usualLight = median(samples.map { evenLight[pixel(it)] })
        fun skin(i: Int): Boolean { val p = pixel(i); return abs(evenRed[p] - usualRed) < .5f && abs(evenLight[p] - usualLight) < 1.4f }
        val face = BooleanArray(cols * rows); val open = java.util.ArrayDeque<Int>()
        for (i in samples) if (skin(i)) { face[i] = true; open.add(i) }
        while (open.isNotEmpty()) {
            val i = open.removeLast(); val c = i % cols; val r = i / cols
            for ((x, y) in listOf(c - 1 to r, c + 1 to r, c to r - 1, c to r + 1)) {
                if (x !in 0 until cols || y !in 0 until rows) continue
                val n = y * cols + x
                if (!face[n] && skin(n)) { face[n] = true; open.add(n) }
            }
        }
        fun onFace(x: Int, y: Int): Boolean {
            val c = x / cell; val r = y / cell
            for (yy in max(0, r - 1)..min(rows - 1, r + 1)) for (xx in max(0, c - 1)..min(cols - 1, c + 1)) if (face[yy * cols + xx]) return true
            return false
        }
        val found = mutableListOf<Spot>()
        for (radius in listOf(2.0, 3.0, 4.5, 6.5, 9.0)) {
            val r = blur(red, w, h, radius * .7); val l = blur(light, w, h, radius * .7); val o = blur(redOnly, w, h, radius * .7)
            val d = 2.6 * radius; val border = d.toInt() + 1
            if (w <= border * 2 || h <= border * 2) continue
            val ring = IntArray(8) { step -> (d * sin(step * PI / 4)).roundToInt() * w + (d * cos(step * PI / 4)).roundToInt() }
            val response = FloatArray(w * h); val candidates = mutableListOf<Int>()
            fun ringSkin(i: Int, off: Int): Boolean { val difference = l[i + off] - l[i]; return difference > -.7f && difference < 1.1f && abs(r[i + off] - usualRed) < .75f }
            for (y in border until h - border) for (x in border until w - border) {
                val i = y * w + x; var highest = Float.NEGATIVE_INFINITY; var n = 0
                for (off in ring) if (ringSkin(i, off)) { n++; highest = max(highest, r[i + off]); if (highest >= r[i]) break }
                if (n == 0 || highest >= r[i]) continue
                response[i] = r[i] - highest
                if (n >= 6 && response[i] > if (radius < 9) .1f else .15f) candidates.add(i)
            }
            for (i in candidates) {
                val x = i % w; val y = i / w; val (u, v) = place(x, y)
                if (!onFace(x, y) || !ellipse(u, v, 0.0, .4, 2.3, 2.2) || ellipse(u, v, -.5, -.02, leftWidth, .17) || ellipse(u, v, .5, -.02, rightWidth, .17) || (radius >= 6 && ellipse(u, v, 0.0, 1.1, .75, .3))) continue
                val offsets = ring.filter { ringSkin(i, it) }; if (offsets.size < 6) continue
                val around = offsets.map { r[i + it] }; val lightAround = offsets.map { l[i + it] }
                val base = median(around); val change = l[i] - median(lightAround); val redChange = o[i] - median(offsets.map { o[i + it] })
                if (change >= .12f || change <= -.9f || redChange <= -.25f || spread(lightAround) >= .3f || spread(around) >= .18f || base <= usualRed - .5f || base >= usualRed + .2f || l[i] <= usualLight - 1.6f) continue
                val reach = radius.toInt(); var peak = true
                loop@ for (yy in -reach..reach) for (xx in -reach..reach) if (response[i + yy * w + xx] > response[i]) { peak = false; break@loop }
                if (peak) found.add(Spot(x, y, radius, response[i].toDouble()))
            }
        }
        val kept = mutableListOf<Spot>()
        for (s in found.sortedByDescending { it.strength }) if (kept.none { hypot((it.x - s.x).toDouble(), (it.y - s.y).toDouble()) <= 2 * max(it.radius, s.radius) }) kept.add(s)
        return kept
    }
}
