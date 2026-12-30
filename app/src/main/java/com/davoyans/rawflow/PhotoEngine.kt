package com.davoyans.rawflow

import java.util.stream.IntStream
import kotlin.math.*

/** Outlines from the face detector: x0,y0,x1,y1... as fractions of the picture. */
class FaceShape(val oval: FloatArray, val eyes: List<FloatArray>, val mouth: FloatArray, val lips: List<FloatArray>, val brows: List<FloatArray> = emptyList())

/**
 * An animal: body and head as left, top, right, bottom, each eye as x, y, radius; all fractions of the picture, the radius
 * of its width. The head is null when no face was recognised clearly.
 */
class AnimalShape(val kind: AnimalKind, val body: FloatArray, val head: FloatArray?, val eyes: List<FloatArray>)

/** Longest side of the maps. Masks and smooth layers do not need more, whatever the export size. */
const val MAP_EDGE = 800

private fun lin(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
private fun enc(c: Float): Float = if (c <= 0.0031308f) c * 12.92f else (1.055 * c.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
private val TO_LINEAR = FloatArray(1025) { lin(it / 1024f) }
private const val GAMMA_STEPS = 8192
// Indexed by the square root, so that shadows keep their precision.
private val TO_GAMMA = FloatArray(GAMMA_STEPS + 2) { val s = it / GAMMA_STEPS.toFloat(); enc(s * s) }
private fun toLinear(c: Float): Float { val p = c.coerceIn(0f, 1f) * 1023.999f; val i = p.toInt(); return TO_LINEAR[i] + (TO_LINEAR[i + 1] - TO_LINEAR[i]) * (p - i) }
private fun toGamma(c: Float): Float { val p = sqrt(c.coerceIn(0f, 1f)) * GAMMA_STEPS; val i = p.toInt(); return TO_GAMMA[i] + (TO_GAMMA[i + 1] - TO_GAMMA[i]) * (p - i) }
private fun step(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
private fun rows(count: Int, action: (Int) -> Unit) { IntStream.range(0, count).parallel().forEach { action(it) } }

internal fun boxBlur(source: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    if (radius < 1) return source.copyOf()
    val across = FloatArray(source.size)
    rows(h) { y ->
        val o = y * w
        var sum = 0.0
        for (i in -radius..radius) sum += source[o + i.coerceIn(0, w - 1)]
        for (x in 0 until w) {
            across[o + x] = (sum / (2 * radius + 1)).toFloat()
            sum += source[o + min(w - 1, x + radius + 1)] - source[o + max(0, x - radius)]
        }
    }
    val out = FloatArray(source.size)
    val bands = 16
    rows(bands) { band ->
        val from = w * band / bands; val to = w * (band + 1) / bands
        val sum = DoubleArray(to - from)
        for (i in -radius..radius) { val o = i.coerceIn(0, h - 1) * w; for (x in from until to) sum[x - from] += across[o + x] }
        for (y in 0 until h) {
            val o = y * w; val add = min(h - 1, y + radius + 1) * w; val drop = max(0, y - radius) * w
            for (x in from until to) { out[o + x] = (sum[x - from] / (2 * radius + 1)).toFloat(); sum[x - from] += across[add + x] - across[drop + x] }
        }
    }
    return out
}
private fun softBlur(a: FloatArray, w: Int, h: Int, r: Int) = if (r < 1) a else boxBlur(boxBlur(a, w, h, r), w, h, r)

/** Edge-preserving smoothing: follows the edges of [guide], flattens everything weaker than sqrt(eps). */
internal fun guidedFilter(guide: FloatArray, input: FloatArray, w: Int, h: Int, radius: Int, eps: Float): FloatArray {
    val meanG = boxBlur(guide, w, h, radius)
    val meanI = if (guide === input) meanG else boxBlur(input, w, h, radius)
    val gg = boxBlur(FloatArray(guide.size) { guide[it] * guide[it] }, w, h, radius)
    val gi = if (guide === input) gg else boxBlur(FloatArray(guide.size) { guide[it] * input[it] }, w, h, radius)
    val a = FloatArray(guide.size) { (gi[it] - meanG[it] * meanI[it]) / (gg[it] - meanG[it] * meanG[it] + eps) }
    val b = FloatArray(guide.size) { meanI[it] - a[it] * meanG[it] }
    val ma = boxBlur(a, w, h, radius); val mb = boxBlur(b, w, h, radius)
    return FloatArray(guide.size) { ma[it] * guide[it] + mb[it] }
}

/** Fills outlines given as picture fractions. */
internal fun fillPolygon(points: FloatArray, w: Int, h: Int, into: FloatArray) {
    val n = points.size / 2
    if (n < 3) return
    val cross = FloatArray(n)
    for (y in 0 until h) {
        val fy = (y + 0.5f) / h
        var count = 0
        for (i in 0 until n) {
            val j = (i + 1) % n
            val y0 = points[2 * i + 1]; val y1 = points[2 * j + 1]
            if ((y0 <= fy) != (y1 <= fy)) cross[count++] = points[2 * i] + (fy - y0) / (y1 - y0) * (points[2 * j] - points[2 * i])
        }
        java.util.Arrays.sort(cross, 0, count)
        var k = 0
        while (k + 1 < count) {
            val from = ceil(cross[k] * w - 0.5f).toInt().coerceAtLeast(0); val to = floor(cross[k + 1] * w - 0.5f).toInt().coerceAtMost(w - 1)
            for (x in from..to) into[y * w + x] = 1f
            k += 2
        }
    }
}

private fun grown(points: FloatArray, sx: Float, sy: Float): FloatArray {
    val n = points.size / 2
    var cx = 0f; var cy = 0f
    for (i in 0 until n) { cx += points[2 * i] / n; cy += points[2 * i + 1] / n }
    return FloatArray(points.size) { if (it % 2 == 0) cx + (points[it] - cx) * sx else cy + (points[it] - cy) * sy }
}

/**
 * A copy for the face detector only: every area is brought to a middle brightness and its own contrast is raised, so that a
 * dark, hazy face in front of a bright window looks like a normally lit one.
 */
internal fun evenLight(pixels: IntArray, w: Int, h: Int): IntArray {
    val luma = FloatArray(pixels.size) { val p = pixels[it]; (0.2126f * (p ushr 16 and 255) + 0.7152f * (p ushr 8 and 255) + 0.0722f * (p and 255)) / 255f }
    val radius = max(4, max(w, h) / 40)
    val base = guidedFilter(luma, luma, w, h, radius, 0.02f)
    val spread = softBlur(FloatArray(luma.size) { abs(luma[it] - base[it]) }, w, h, radius)
    return IntArray(pixels.size) { i ->
        val p = pixels[i]
        val gain = (0.05f / (spread[i] + 0.012f)).coerceIn(1f, 2.2f)
        val target = (0.52f + (base[i] - 0.52f) * 0.35f + (luma[i] - base[i]) * gain * (if (base[i] < 0.45f) 1.5f else 1f)).coerceIn(0.02f, 0.98f)
        val k = target / max(0.02f, luma[i])
        fun c(shift: Int): Int { val v = (p ushr shift and 255) / 255f; return ((target + (v - luma[i]) * min(k, 2.5f)) * 255).roundToInt().coerceIn(0, 255) }
        (0xff shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }
}

/**
 * The head of a standing person from the outline alone, as left, top, right, bottom fractions, or null when the shape has
 * no clear head above shoulders. For faces that are too dark or hazy for the face detector.
 */
internal fun headFromOutline(person: FloatArray, w: Int, h: Int): FloatArray? {
    val from = IntArray(h); val run = IntArray(h)
    for (y in 0 until h) { var start = -1
        for (x in 0..w) { val on = x < w && person[y * w + x] > 0.5f
            if (on && start < 0) start = x else if (!on && start >= 0) { if (x - start > run[y]) { run[y] = x - start; from[y] = start }; start = -1 } } }
    val top = (0 until h - 3).firstOrNull { y -> (0..2).all { run[y + it] >= max(2, w / 60) } } ?: return null
    val widths = (top until h).map { run[it] }.filter { it > 0 }.sorted()
    val body = widths[widths.size * 85 / 100]
    val shoulders = (top until h).firstOrNull { run[it] >= body * 0.72f } ?: return null
    val rows = top until shoulders
    if (rows.count() < h / 40) return null
    val upper = rows.take(max(3, rows.count() * 7 / 10))
    val head = upper.map { run[it] }.sorted().let { it[it.size * 8 / 10] }
    if (head > body * 0.62f || head < w / 40) return null
    val tall = min(rows.count() * 0.88f, head * 1.45f)
    if (tall < head * 0.8f) return null
    val middle = upper.drop(upper.size / 4).map { from[it] + run[it] / 2f }.sorted().let { it[it.size / 2] }
    // Without the hair on top and beside the face.
    return floatArrayOf((middle - head * .42f) / w, (top + tall * .14f) / h, (middle + head * .42f) / w, (top + tall) / h)
}

/** A typical face inside a marked box, for when even a close look finds none. */
internal fun typicalFace(mark: FloatArray, guessed: Boolean = false): FaceShape {
    val w = mark[2] - mark[0]; val h = mark[3] - mark[1]
    fun ellipse(x: Float, y: Float, rx: Float, ry: Float) = FloatArray(48) {
        val angle = (it / 2) * 2 * Math.PI / 24
        if (it % 2 == 0) mark[0] + w * (x + rx * cos(angle).toFloat()) else mark[1] + h * (y + ry * sin(angle).toFloat())
    }
    val eyes = listOf(ellipse(.3f, .42f, .1f, .035f), ellipse(.7f, .42f, .1f, .035f))
    val brows = listOf(ellipse(.3f, .33f, .14f, .025f), ellipse(.7f, .33f, .14f, .025f))
    // When even the place of the face is a guess, the eyes are only spared from smoothing, not brightened.
    return FaceShape(ellipse(.5f, .5f, .47f, .5f), if (guessed) emptyList() else eyes, ellipse(.5f, .76f, .19f, .07f), emptyList(), if (guessed) brows + eyes else brows)
}

/**
 * Everything the sliders need to know about one photo: where the faces, skin, eyes, lips and background are,
 * plus the smooth layers for skin, clarity and background blur. Independent of the slider positions.
 */
class PhotoLayers(private val pixels: IntArray, val w: Int, val h: Int, faces: List<FaceShape>, personMask: FloatArray?,
                  animals: List<AnimalShape> = emptyList(), extraEyes: List<FloatArray> = emptyList(), genericAreas: List<DetectedArea> = emptyList(), teethAreas: List<DetectedArea> = emptyList()) {
    val faceShapes = faces
    val detectedAreas: List<DetectedArea> = faces.flatMap { shape ->
        listOfNotNull(polygonArea(DetectedAreaKind.Face, shape.oval)) + shape.eyes.mapNotNull { polygonArea(DetectedAreaKind.Eyes, it) }
    } + animals.mapNotNull { animal ->
        val b = animal.body
        runCatching { DetectedArea(DetectedAreaKind.Animal, b[0], b[1], b[2], b[3]) }.getOrNull()
    } + genericAreas + teethAreas
    val teeth: FloatArray? = if (teethAreas.isEmpty()) null else FloatArray(w * h).also { mask ->
        teethAreas.forEach { area -> fillPolygon(floatArrayOf(area.left, area.top, area.right, area.top, area.right, area.bottom, area.left, area.bottom), w, h, mask) }
    }.let { softBlur(it, w, h, max(1, max(w, h) / 800)) }
    val animal: FloatArray?; val animalEyes: FloatArray?
    val face: FloatArray?; val skin: FloatArray?; val eyes: FloatArray?; val lips: FloatArray?
    val background: FloatArray?
    val subject: FloatArray?
    internal val head: FloatArray?
    /** Stray light lying over the head, in linear red, green, blue. */
    internal val veil: FloatArray
    /** Around the eyes, and how blue the brows and sockets are there, relative to brightness. */
    internal val sockets: FloatArray?
    internal val socketBlue: Float
    val base: FloatArray
    internal val skinSmooth: Array<FloatArray>?
    // Only noise reduction and background blur need these, so they are made when first used.
    internal val smooth by lazy {
        val luma = FloatArray(w * h) { 0.2126f * channel(it, 16) + 0.7152f * channel(it, 8) + 0.0722f * channel(it, 0) }
        colours().map { guidedFilter(luma, it, w, h, max(1, max(w, h) / 340), 0.0016f) }.toTypedArray()
    }
    internal val blurNear by lazy { spread(max(1, max(w, h) / 170)) }
    internal val blurFar by lazy { spread(max(2, max(w, h) / 55)) }
    internal val skinCb: Float; internal val skinCr: Float
    internal var skinColor: FloatArray? = null
    val scene: SceneInfo

    init {
        val size = w * h
        require(pixels.size == size && size > 0 && (personMask == null || personMask.size == size))
        val r = FloatArray(size) { (pixels[it] ushr 16 and 255) / 255f }
        val g = FloatArray(size) { (pixels[it] ushr 8 and 255) / 255f }
        val b = FloatArray(size) { (pixels[it] and 255) / 255f }
        val luma = FloatArray(size) { 0.2126f * r[it] + 0.7152f * g[it] + 0.0722f * b[it] }
        val edge = max(w, h)
        base = guidedFilter(luma, luma, w, h, max(2, edge / 40), 0.02f)

        var facePixels = 0; var sampled = 0; var faceSum = 0.0
        var cbMean = 0f; var crMean = 0f
        if (faces.isNotEmpty()) {
            val inside = FloatArray(size); val holes = FloatArray(size); val eye = FloatArray(size); val lip = FloatArray(size); val glow = FloatArray(size)
            var faceWidth = 0f
            for (f in faces) {
                fillPolygon(f.oval, w, h, inside)
                fillPolygon(grown(f.oval, 1.25f, 1.2f), w, h, glow)
                f.eyes.forEach { fillPolygon(grown(it, 1.05f, 1.15f), w, h, eye); fillPolygon(grown(it, 1.35f, 1.9f), w, h, holes) }
                f.brows.forEach { fillPolygon(grown(it, 1.1f, 1.4f), w, h, holes) }
                f.lips.forEach { fillPolygon(it, w, h, lip) }; fillPolygon(grown(f.mouth, 1.08f, 1.15f), w, h, holes)
                val xs = f.oval.filterIndexed { i, _ -> i % 2 == 0 }
                if (xs.isNotEmpty()) faceWidth = max(faceWidth, (xs.max() - xs.min()) * w)
            }
            extraEyes.forEach { fillPolygon(it, w, h, eye); fillPolygon(grown(it, 1.35f, 1.9f), w, h, holes) }
            // Median skin colour of the visible faces, measured relative to brightness so light and dark skin both work.
            val every = max(1, size / 60_000)
            val samples = (0 until size step every).filter { inside[it] > 0f && holes[it] == 0f && luma[it] in 0.04f..0.97f }
            fun median(values: List<Float>) = if (values.isEmpty()) 0f else values.sorted()[values.size / 2]
            fun cb(i: Int) = (b[i] - luma[i]) / (luma[i] + 0.08f)
            fun cr(i: Int) = (r[i] - luma[i]) / (luma[i] + 0.08f)
            cbMean = median(samples.map(::cb)); crMean = median(samples.map(::cr))
            if (samples.isNotEmpty()) skinColor = floatArrayOf(median(samples.map { r[it] }), median(samples.map { g[it] }), median(samples.map { b[it] }))
            samples.forEach { faceSum += luma[it] }; sampled = samples.size
            for (i in 0 until size) if (inside[i] > 0f) facePixels++
            val raw = FloatArray(size) { i ->
                val db = cb(i) - cbMean; val dr = cr(i) - crMean
                val d = db * db + dr * dr
                inside[i] * exp(-d / 0.09f) * (1f - holes[i]) * step(0.03f, 0.1f, luma[i])
            }
            val feather = max(1, (faceWidth / 45).toInt())
            skin = softBlur(raw, w, h, feather).also { mask -> for (i in mask.indices) mask[i] *= inside[i] }
            eyes = softBlur(eye, w, h, max(1, (faceWidth / 90).toInt()))
            lips = softBlur(lip, w, h, max(1, (faceWidth / 80).toInt()))
            val soft = softBlur(glow, w, h, max(2, (faceWidth / 9).toInt())).also { mask -> for (i in mask.indices) mask[i] *= inside[i] }
            face = if (personMask == null) soft else FloatArray(size) { soft[it] * (0.15f + 0.85f * personMask[it]) }
            // Light from a window behind adds the same haze everywhere on the head. The darkest hair, brows and pupils show it alone.
            val around = FloatArray(size)
            faces.forEach { f -> fillPolygon(grown(f.oval, 1.45f, 1.5f), w, h, around) }
            val softHead = softBlur(around, w, h, max(2, (faceWidth / 8).toInt())).also { mask -> for (i in mask.indices) mask[i] *= inside[i] }
            head = if (personMask == null) softHead else FloatArray(size) { softHead[it] * personMask[it] }
            val dark = (0 until size).filter { around[it] > 0f && (personMask == null || personMask[it] > 0.8f) }
            veil = FloatArray(3) { c ->
                val source = when (c) { 0 -> r; 1 -> g; else -> b }
                if (dark.size < 50) 0f else { val sorted = FloatArray(dark.size) { source[dark[it]] }; sorted.sort(); lin(sorted[sorted.size * 4 / 100]) * 0.92f }
            }
            // Real blue eyes have brown or dark brows. Where brows and sockets are blue as well, it is stray light.
            val near = FloatArray(size); val pupils = FloatArray(size)
            for (f in faces) {
                (f.eyes + f.brows).forEach { fillPolygon(grown(it, 1.5f, 2.6f), w, h, near) }
                f.eyes.forEach { fillPolygon(grown(it, 1.1f, 1.3f), w, h, pupils) }
            }
            sockets = softBlur(near, w, h, max(1, (faceWidth / 22).toInt()))
            val shade = (0 until size).filter { near[it] > 0f && pupils[it] == 0f && inside[it] > 0f }.sortedBy { luma[it] }.let { it.take(it.size * 4 / 10) }
            val blue = median(shade.map(::cb))
            socketBlue = if (shade.size < 12 || blue <= 0.02f) 0f else blue
            val radius = max(2, (faceWidth / 22).roundToInt())
            // Relative to the skin's brightness, so a dark face keeps its jawline and nose.
            val level = if (sampled > 0) (faceSum / sampled).toFloat().coerceIn(0.12f, 0.8f) else 0.5f
            val eps = 0.012f * level * level
            skinSmooth = arrayOf(r, g, b).map { guidedFilter(luma, it, w, h, radius, eps) }.toTypedArray()
        } else {
            face = null; skin = null; lips = null; skinSmooth = null; head = null; veil = FloatArray(3); sockets = null; socketBlue = 0f
            eyes = if (extraEyes.isEmpty()) null else FloatArray(size).also { mask -> extraEyes.forEach { fillPolygon(it, w, h, mask) } }.let { softBlur(it, w, h, max(1, edge / 400)) }
        }
        skinCb = cbMean; skinCr = crMean

        var person = personMask
        if (person == null && faces.isNotEmpty()) {
            // No outline of the body: protect the face, hair and shoulders with a generous soft shape.
            person = FloatArray(size)
            faces.forEach { f -> fillPolygon(grown(f.oval, 1.6f, 1.6f), w, h, person) }
            person = softBlur(person, w, h, max(2, edge / 60))
        }
        subject = person
        var animalLuma = 0
        if (animals.isNotEmpty()) {
            val soft = FloatArray(size); val eye = FloatArray(size)
            for (a in animals) {
                val (left, top, right, bottom) = a.body
                val open = 0.02f
                for (y in 0 until h) for (x in 0 until w) {
                    val fx = (x + 0.5f) / w; val fy = (y + 0.5f) / h
                    if (fx < left || fx > right || fy < top || fy > bottom) continue
                    // Fades out towards the edges of the box, except where the animal is cut off by the picture.
                    var u = (fx - (left + right) / 2) / (right - left) * 2; var v = (fy - (top + bottom) / 2) / (bottom - top) * 2
                    if (u < 0 && left < open || u > 0 && right > 1 - open) u = 0f
                    if (v < 0 && top < open || v > 0 && bottom > 1 - open) v = 0f
                    val m = min(1f, (1 - max(abs(u), abs(v))) / 0.18f) * min(1f, max(0f, 1.32f - sqrt(u * u + v * v)) / 0.25f)
                    soft[y * w + x] = max(soft[y * w + x], m)
                }
                for (e in a.eyes) for (y in max(0, ((e[1] * h) - e[2] * w).toInt())..min(h - 1, ((e[1] * h) + e[2] * w).toInt()))
                    for (x in max(0, ((e[0] - e[2]) * w).toInt())..min(w - 1, ((e[0] + e[2]) * w).toInt())) {
                        val dx = x + 0.5f - e[0] * w; val dy = y + 0.5f - e[1] * h
                        eye[y * w + x] = max(eye[y * w + x], 1 - (dx * dx + dy * dy) / (e[2] * w * e[2] * w))
                    }
            }
            // Follows the outline where there is one, and never covers people.
            val fitted = guidedFilter(luma, soft, w, h, max(2, edge / 50), 0.004f)
            val p = person
            animal = FloatArray(size) { (min(soft[it] * 1.5f, fitted[it].coerceIn(0f, 1f))) * (1f - (p?.get(it) ?: 0f)) }
            animalEyes = FloatArray(size) { eye[it] * (1f - (p?.get(it) ?: 0f)) }
            var sum = 0.0; var total = 0.0
            for (i in 0 until size) { sum += luma[i] * animal[i]; total += animal[i] }
            animalLuma = if (total > 0) (sum / total * 255).roundToInt() else 0
            val both = FloatArray(size) { max(animal[it], p?.get(it) ?: 0f) }
            person = both
        } else { animal = null; animalEyes = null }
        val protected = if (faces.isNotEmpty()) FloatArray(size).also { mask ->
            faces.forEach { fillPolygon(it.oval, w, h, mask) }
            animal?.let { a -> for (i in mask.indices) mask[i] = max(mask[i], a[i]) }
        } else animal
        background = protected?.let { p ->
            val refined = guidedFilter(luma, p, w, h, max(2, edge / 90), 0.001f)
            FloatArray(size) { 1f - step(0.15f, 0.85f, refined[it]) }
        }
        val weight = background ?: FloatArray(size) { 1f }
        val histogram = IntArray(256)
        var back = 0.0; var nature = 0
        for (i in 0 until size) {
            histogram[(luma[i] * 255).roundToInt().coerceIn(0, 255)]++
            back += weight[i]
            val hi = max(r[i], max(g[i], b[i])); val lo = min(r[i], min(g[i], b[i]))
            val coloured = hi > 0.12f && (hi - lo) / hi > 0.14f
            // Foliage, grass, sky and water.
            if (coloured && weight[i] > 0.5f && (g[i] >= hi - 0.03f && g[i] > b[i] || b[i] == hi && g[i] >= r[i])) nature++
        }
        val stats = analyzeHistogram(histogram)
        val ratios = measureSkin(pixels, w, h, faces)
        scene = SceneInfo(faces.size, if (sampled > 0) (faceSum / sampled * 255).roundToInt() else 0, stats.mean.roundToInt(), stats.low, stats.high,
            (back * 100 / size).roundToInt(), (nature * 100L / size).toInt(), (stats.clippedHighlights * 100).roundToInt(), (facePixels * 100L / size).toInt(),
            (stats.clippedShadows * 100).roundToInt(),
            animals.size, animals.count { it.head != null }, animals.firstOrNull()?.kind?.ordinal ?: 0, animalLuma,
            (enc(0.2126f * veil[0] + 0.7152f * veil[1] + 0.0722f * veil[2]) * 255).roundToInt(),
            ((ratios?.first ?: 0f) * 10000).roundToInt(), ((ratios?.second ?: 0f) * 10000).roundToInt())
    }

    private fun channel(i: Int, shift: Int) = (pixels[i] ushr shift and 255) / 255f
    private fun colours() = listOf(16, 8, 0).map { shift -> FloatArray(w * h) { channel(it, shift) } }
    /** Weighted by the background, so the person's colours never bleed into the blur. */
    private fun spread(radius: Int): Array<FloatArray> {
        val weight = background ?: return colours().map { softBlur(it, w, h, radius) }.toTypedArray()
        val total = softBlur(weight, w, h, radius)
        return colours().map { c ->
            val sum = softBlur(FloatArray(w * h) { c[it] * weight[it] }, w, h, radius)
            FloatArray(w * h) { if (total[it] > 0.003f) (sum[it] / total[it]).coerceIn(0f, 1f) else c[it] }
        }.toTypedArray()
    }
}

/** Expand or contract a soft subject mask without shifting its center. */
internal fun adjustedSubjectMask(mask: FloatArray, w: Int, h: Int, amount: Int): FloatArray {
    if (amount == 0) return mask
    val radius = max(1, max(w, h) * kotlin.math.abs(amount) / 2000)
    val blurred = boxBlur(mask, w, h, radius)
    return if (amount > 0) FloatArray(mask.size) { max(mask[it], (blurred[it] * 2f).coerceIn(0f, 1f)) }
    else FloatArray(mask.size) { min(mask[it], ((blurred[it] - .5f) * 2f).coerceIn(0f, 1f)) }
}

/**
 * Applies slider positions. The preview and the full-size export use this same code, so what is dragged is what is saved.
 * [read] fills rows of original pixels; [write] receives finished rows, always after those rows were read.
 */
internal class PhotoRenderer(private val layers: PhotoLayers, edits: Edits, private val width: Int, private val height: Int,
                    private val blemishPatches: List<BlemishDetector.Patch> = emptyList()) {
    private val e = Tool.entries.associateWith(edits::amount)
    private fun v(tool: Tool) = e.getValue(tool)
    private val exposure = v(Tool.Exposure) * 2f; private val contrast = v(Tool.Contrast)
    private val highlights = v(Tool.Highlights); private val shadows = v(Tool.Shadows)
    private val whites = v(Tool.Whites); private val blacks = v(Tool.Blacks)
    private val warmth = v(Tool.Warmth); private val tint = v(Tool.Tint)
    private val vibrance = v(Tool.Vibrance); private val saturation = v(Tool.Saturation)
    private val sharpness = v(Tool.Sharpness); private val clarity = v(Tool.Clarity); private val noise = v(Tool.Noise); private val vignette = v(Tool.Vignette)
    private val haze = v(Tool.FaceHaze); private val faceLight = v(Tool.FaceLight); private val skinSmooth = v(Tool.SkinSmooth); private val skinTone = v(Tool.SkinTone)
    private val eyePower = v(Tool.Eyes); private val teethPower = v(Tool.Teeth); private val lipPower = v(Tool.Lips)
    private val fur = v(Tool.AnimalFur); private val animalLight = v(Tool.AnimalLight); private val animalColor = v(Tool.AnimalColor)
    private val animalEyes = v(Tool.AnimalEyes)
    private val usesAnimal = layers.animal != null && (fur != 0f || animalLight != 0f || animalColor != 0f)
    private val backVibrance = v(Tool.BackVibrance); private val backSaturation = v(Tool.BackSaturation); private val backLight = v(Tool.BackLight)
    private val backClarity = v(Tool.BackClarity); private val backSharpness = v(Tool.BackSharpness); private val backBlur = v(Tool.BackBlur)
    private val areas = edits.areas
    private val subjectMasks = areas.map { area ->
        layers.subject?.takeIf { area.kind == LocalAreaKind.Subject }?.let { adjustedSubjectMask(it, layers.w, layers.h, area.subjectSize) }
    }
    private val gradient = edits.gradient
    private val usesGain = areas.any { it.density != 0 && (it.exposure != 0 || it.highlights != 0 || it.shadows != 0 || it.warmth != 0 || it.tint != 0 || it.dehaze != 0) } || gradient?.exposure != null && gradient.exposure != 0 || exposure != 0f || highlights != 0f || shadows != 0f || whites != 0f || blacks != 0f || warmth != 0f || tint != 0f || vignette != 0f ||
        faceLight != 0f || eyePower != 0f || backLight != 0f || animalLight != 0f || animalEyes != 0f || haze != 0f
    private val whiteBalance = edits.whiteBalance
    private val blemish = v(Tool.Blemish)
    private fun balanced(c: Float, gain: Float) = if (whiteBalance.isNeutral) c else toGamma(toLinear(c) * gain)
    private val skinTargets = layers.skinColor?.let { color ->
        val r = balanced(color[0], whiteBalance.red); val g = balanced(color[1], whiteBalance.green); val b = balanced(color[2], whiteBalance.blue)
        val l = .2126f * r + .7152f * g + .0722f * b
        ((r - l) / (l + .08f)) to ((b - l) / (l + .08f))
    } ?: (layers.skinCr to layers.skinCb)
    private val identity = edits.isZero
    // Skin evened or cleared around blue-tinted eyes would make them look blue, so they are corrected together.
    private val untint = if (layers.socketBlue > 0f) min(1f, skinTone * 2.5f + haze * 1.5f + faceLight.coerceAtLeast(0f)) * min(1f, layers.socketBlue / 0.08f) else 0f

    // Position of every output column inside the maps.
    private val mapX = IntArray(width); private val mapFx = FloatArray(width)
    private val sharpRadius: Int
    private val kernel: FloatArray

    init {
        for (x in 0 until width) {
            val p = ((x + 0.5f) * layers.w / width - 0.5f).coerceIn(0f, layers.w - 1.001f).coerceAtLeast(0f)
            mapX[x] = p.toInt(); mapFx[x] = p - p.toInt()
        }
        val sigma = (max(width, height) / 3200f).coerceIn(0.75f, 2f)
        sharpRadius = ceil(sigma * 2.2f).toInt()
        val raw = FloatArray(2 * sharpRadius + 1) { exp(-(it - sharpRadius) * (it - sharpRadius) / (2 * sigma * sigma)) }
        val total = raw.sum()
        kernel = FloatArray(raw.size) { raw[it] / total }
    }

    fun render(read: (y: Int, rows: Int, into: IntArray, offset: Int) -> Unit, write: (y: Int, rows: Int, from: IntArray) -> Unit,
               strip: Int = 128, checkpoint: (Int) -> Unit = {}) {
        val pad = sharpRadius
        val source = IntArray(width * (strip + 2 * pad))
        val out = IntArray(width * strip)
        // source holds rows [top - pad, top + strip + pad); the overlap is carried over because output may replace the input.
        read(0, min(height, strip + pad), source, pad * width)
        var top = 0
        while (top < height) {
            checkpoint(top)
            val count = min(strip, height - top)
            val start = top
            rows(count) { i -> row(start + i, source, start - pad, out, i * width) }
            write(top, count, out)
            top += count
            if (top < height) {
                System.arraycopy(source, strip * width, source, 0, 2 * pad * width)
                val from = top + pad
                val more = min(strip, height - from)
                if (more > 0) read(from, more, source, 2 * pad * width)
            }
        }
    }

    private fun row(y: Int, source: IntArray, sourceTop: Int, out: IntArray, offset: Int) {
        val o = (y - sourceTop) * width
        if (identity) { for (x in 0 until width) out[offset + x] = source[o + x] or (0xff shl 24); return }
        val lw = layers.w
        val my = ((y + 0.5f) * layers.h / height - 0.5f).coerceIn(0f, max(0f, layers.h - 1.001f))
        val m0 = my.toInt() * lw; val m1 = min(layers.h - 1, my.toInt() + 1) * lw; val fy = my - my.toInt()
        val wide = if (lw > 1) 1 else 0
        fun at(map: FloatArray, x: Int): Float {
            val i = mapX[x]; val fx = mapFx[x]
            val a = map[m0 + i] + (map[m0 + i + wide] - map[m0 + i]) * fx
            val b = map[m1 + i] + (map[m1 + i + wide] - map[m1 + i]) * fx
            return a + (b - a) * fy
        }
        // Brightness of this row blurred over a couple of pixels: the difference is the fine detail to sharpen.
        val needsDetail = sharpness > 0f || backSharpness > 0f || eyePower > 0f || fur > 0f || animalEyes > 0f || areas.any { it.texture != 0 && it.density != 0 }
        val softRow = if (needsDetail) FloatArray(width) else null
        if (softRow != null) {
            val column = FloatArray(width)
            for (k in kernel.indices) {
                val line = ((y + k - sharpRadius).coerceIn(0, height - 1) - sourceTop) * width
                for (x in 0 until width) column[x] += kernel[k] * luma8(source[line + x])
            }
            for (x in 0 until width) { var s = 0f; for (k in kernel.indices) s += kernel[k] * column[(x + k - sharpRadius).coerceIn(0, width - 1)]; softRow[x] = s }
        }
        val cy = (y + 0.5f) / height * 2 - 1
        val py = (y + .5f) / height
        val rowPatches = if (blemish > 0f) blemishPatches.filter { py >= it.top && py <= it.bottom } else emptyList()
        for (x in 0 until width) {
            val p = source[o + x]
            var r = (p ushr 16 and 255) / 255f; var g = (p ushr 8 and 255) / 255f; var b = (p and 255) / 255f
            val px = (x + .5f) / width
            var drSpot = 0f; var dgSpot = 0f; var dbSpot = 0f
            for (patch in rowPatches) if (px >= patch.left && px <= patch.right) {
                drSpot += patch.change(px, py, 0) * blemish; dgSpot += patch.change(px, py, 1) * blemish; dbSpot += patch.change(px, py, 2) * blemish
            }
            r = (r + drSpot).coerceIn(0f, 1f); g = (g + dgSpot).coerceIn(0f, 1f); b = (b + dbSpot).coerceIn(0f, 1f)
            if (!whiteBalance.isNeutral) {
                r = toGamma(toLinear(r) * whiteBalance.red)
                g = toGamma(toLinear(g) * whiteBalance.green)
                b = toGamma(toLinear(b) * whiteBalance.blue)
            }
            val l0 = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val grad = gradient?.let { g ->
                val dx = (g.x2 - g.x1) * width; val dy = (g.y2 - g.y1) * height
                val t = (((x + 0.5f - g.x1 * width) * dx + (y + 0.5f - g.y1 * height) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
                1f - t * t * (3f - 2f * t)
            } ?: 0f
            var areaExposure = 0f; var areaContrast = 0f; var areaSaturation = 0f; var areaClarity = 0f
            var toothMask = if (teethPower > 0f) layers.teeth?.let { at(it, x) } ?: 0f else 0f
            var areaHighlights = 0f; var areaShadows = 0f; var areaWarmth = 0f; var areaTint = 0f; var areaTexture = 0f; var areaDehaze = 0f
            for (index in areas.indices) {
                val area = areas[index]
                val weight = if (area.kind == LocalAreaKind.Subject) (subjectMasks[index]?.let { at(it, x) } ?: 0f) * area.density / 100f
                    else area.weight((x + 0.5f) / width, (y + 0.5f) / height)
                if (area.kind == LocalAreaKind.Teeth) toothMask = max(toothMask, weight)
                areaExposure += area.exposure * weight; areaContrast += area.contrast * weight
                areaSaturation += area.saturation * weight; areaClarity += area.clarity * weight
                areaHighlights += area.highlights * weight; areaShadows += area.shadows * weight
                areaWarmth += area.warmth * weight; areaTint += area.tint * weight
                areaTexture += area.texture * weight; areaDehaze += area.dehaze * weight
            }
            val face = if (faceLight != 0f && layers.face != null) at(layers.face, x) else 0f
            val skin = layers.skin?.let { at(it, x) } ?: 0f
            val eye = if (eyePower > 0f && layers.eyes != null) at(layers.eyes, x) else 0f
            val lip = if (lipPower > 0f && layers.lips != null) at(layers.lips, x) else 0f
            val back = layers.background?.let { at(it, x) } ?: 1f
            val animal = if (usesAnimal && layers.animal != null) at(layers.animal, x) else 0f
            val animalEye = if (animalEyes > 0f && layers.animalEyes != null) at(layers.animalEyes, x) else 0f

            if (teethPower > 0f && toothMask > 0f) {
                val light = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val range = max(r, max(g, b)) - min(r, min(g, b))
                val k = teethPower * toothMask * step(.28f, .5f, light) * (1f - step(.18f, .38f, range))
                val target = (light + (1f - light) * .15f * k).coerceIn(0f, 1f)
                r += (target - r) * k * .6f; g += (target - g) * k * .6f; b += (target - b) * k * .6f
            }

            // 1. Texture: noise, skin, background blur.
            if (noise > 0f) {
                val limit = noise * 0.09f
                fun calm(c: Float, s: Float): Float { val d = c - s; return s + d * step(0f, limit, abs(d)) }
                r = calm(r, balanced((at(layers.smooth[0], x) + drSpot).coerceIn(0f, 1f), whiteBalance.red)); g = calm(g, balanced((at(layers.smooth[1], x) + dgSpot).coerceIn(0f, 1f), whiteBalance.green)); b = calm(b, balanced((at(layers.smooth[2], x) + dbSpot).coerceIn(0f, 1f), whiteBalance.blue))
            }
            if (skinSmooth > 0f && skin > 0.004f && layers.skinSmooth != null) {
                // Keep part of the pores so skin looks soft, not plastic.
                val k = skin * skinSmooth * 0.86f
                r += (balanced((at(layers.skinSmooth[0], x) + drSpot).coerceIn(0f, 1f), whiteBalance.red) - r) * k; g += (balanced((at(layers.skinSmooth[1], x) + dgSpot).coerceIn(0f, 1f), whiteBalance.green) - g) * k; b += (balanced((at(layers.skinSmooth[2], x) + dbSpot).coerceIn(0f, 1f), whiteBalance.blue) - b) * k
            }
            if (backBlur > 0f && back > 0.004f) {
                val near = min(1f, backBlur * 2.5f) * back; val far = max(0f, backBlur - 0.35f) / 0.65f
                fun soft(i: Int): Float { val gain = when (i) { 0 -> whiteBalance.red; 1 -> whiteBalance.green; else -> whiteBalance.blue }; val n = balanced(at(layers.blurNear[i], x), gain); return n + (balanced(at(layers.blurFar[i], x), gain) - n) * far }
                r += (soft(0) - r) * near; g += (soft(1) - g) * near; b += (soft(2) - b) * near
            }

            val ownColour = if (eye > 0f) max(r, max(g, b)) - min(r, min(g, b)) else 0f

            // 2. Light, in linear space.
            if (usesGain) {
                val base = at(layers.base, x)
                val baseExposure = exposure + areaExposure * 0.02f + (gradient?.exposure ?: 0) * 0.02f * grad
                val sourceLuma = luma8(p)
                val wbFactor = if (sourceLuma > .001f) toLinear(l0) / toLinear(sourceLuma).coerceAtLeast(.00001f) else 1f
                val toneBase = (toLinear(base) * wbFactor * 2f.pow(baseExposure)).coerceIn(0f, 1f)
                val shadowStops = ToneCurves.shadows(toneBase, (shadows + areaShadows * .01f).coerceIn(-1f, 1f))
                val highlightStops = ToneCurves.highlights(toneBase, (highlights + areaHighlights * .01f).coerceIn(-1f, 1f))
                var ev = baseExposure + shadowStops + highlightStops
                ev += faceLight * 1.9f * face + backLight * 1.4f * back + eyePower * 0.55f * eye
                // Lifts the fur, not true black, so a black animal does not turn grey.
                ev += animalLight * 1.3f * animal * (if (animalLight > 0f) step(0f, 0.06f, base) * (1f - step(0.45f, 0.95f, base)) else 1f) + animalEyes * 0.6f * animalEye
                if (vignette != 0f) { val cx = (x + 0.5f) / width * 2 - 1; ev += vignette * 1.6f * step(0.35f, 1.7f, cx * cx + cy * cy) }
                val localWarmth = (warmth + areaWarmth * .01f).coerceIn(-1f, 1f)
                val localTint = (tint + areaTint * .01f).coerceIn(-1f, 1f)
                r = toLinear(r) * (1f + 0.28f * localWarmth) * (1f + 0.08f * localTint)
                g = toLinear(g) * (1f - 0.16f * localTint)
                b = toLinear(b) * (1f - 0.28f * localWarmth) * (1f + 0.08f * localTint)
                if (areaDehaze != 0f) {
                    val amount = (areaDehaze * .0006f).coerceIn(-.12f, .12f)
                    r = (r - amount).coerceAtLeast(0f) / (1f - amount)
                    g = (g - amount).coerceAtLeast(0f) / (1f - amount)
                    b = (b - amount).coerceAtLeast(0f) / (1f - amount)
                }
                if (haze > 0f && layers.head != null) {
                    // Taken away per colour, so blue haze leaves no blue shadows or eyes behind.
                    val k = haze * at(layers.head, x)
                    if (k > 0.003f) { r = clear(r, layers.veil[0] * k); g = clear(g, layers.veil[1] * k); b = clear(b, layers.veil[2] * k) }
                }
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                if (shadowStops > 0f) {
                    val strength = 2f.pow(-.1f * shadowStops)
                    r = l + (r - l) * strength; g = l + (g - l) * strength; b = l + (b - l) * strength
                }
                if (abs(ev) > 0.0005f && l > 0f) {
                    val gain = exp(ev * 0.6931472f)
                    // Brightening rolls off towards white instead of clipping.
                    val target = if (gain > 1f && l < 1f) 1f - exp(gain * ln(1f - l)) else min(1f, l * gain)
                    val k = target / l
                    r *= k; g *= k; b *= k
                    val top = max(r, max(g, b))
                    if (top > 1f && top > target) { val s = (1f - target) / (top - target); r = target + (r - target) * s; g = target + (g - target) * s; b = target + (b - target) * s }
                }
                val endpointLuma = .2126f * r + .7152f * g + .0722f * b
                val endpointStops = ToneCurves.whites(endpointLuma, whites) + ToneCurves.blacks(endpointLuma, blacks)
                if (endpointLuma > 0f && abs(endpointStops) > .0005f) {
                    val gain = 2f.pow(endpointStops)
                    val target = if (gain > 1f && endpointLuma < 1f) 1f - exp(gain * ln(1f - endpointLuma)) else min(1f, endpointLuma * gain)
                    val scale = target / endpointLuma
                    r *= scale; g *= scale; b *= scale
                }
                r = toGamma(r); g = toGamma(g); b = toGamma(b)
            }

            // 3. Contrast and local detail on brightness.
            val before = 0.2126f * r + 0.7152f * g + 0.0722f * b
            var l = before
            val localContrast = contrast + areaContrast * 0.01f + (gradient?.contrast ?: 0) * 0.01f * grad
            if (localContrast != 0f) l += localContrast * 1.7f * (l - 0.5f) * l * (1f - l) * (1f - 0.35f * skin)
            val local = (clarity + areaClarity * 0.01f + (gradient?.clarity ?: 0) * 0.01f * grad) * (1f - 0.75f * skin) + backClarity * back + fur * 0.7f * animal + animalEyes * 0.3f * animalEye
            if (local != 0f) l += local * 0.75f * (l0 - at(layers.base, x)) * 4f * (l * (1f - l)).coerceIn(0f, 0.25f)
            if (softRow != null) {
                val sharp = areaTexture * .01f + sharpness * (1f - 0.9f * skin) + backSharpness * back * (1f - backBlur) + eyePower * 0.8f * eye + fur * 1.1f * animal + animalEyes * 0.5f * animalEye
                val d = l0 - softRow[x]
                // Ignore differences the size of sensor noise and stop short of halos.
                l += (sharp * 2.2f * d * step(0.002f, 0.014f, abs(d))).coerceIn(-0.14f, 0.14f)
            }
            l = l.coerceIn(0f, 1f)

            // 4. Colour.
            val hi = max(r, max(g, b)); val lo = min(r, min(g, b))
            val current = if (hi > 0.001f) (hi - lo) / hi else 0f
            val room = (1f - current) * (1f - current * 0.5f)
            var sat = 1f + saturation + areaSaturation * 0.01f + backSaturation * back + (gradient?.saturation ?: 0) * 0.01f * grad
            val vib = vibrance * (1f - 0.7f * skin) + backVibrance * back + animalColor * 0.6f * animal * (1f - animalEye)
            if (vib != 0f) {
                // Greens, blues and sunset tones get the full push; near-greys stay grey so nothing turns muddy.
                val coloured = step(0.02f, 0.12f, current)
                sat *= 1f + vib * (if (vib > 0f) 1.15f * room * coloured else 0.8f)
            }
            if (lip > 0f) sat += lipPower * 0.7f * lip
            sat = if (saturation <= -1f) 0f else max(0f, sat)
            val follow = if (before > 0.004f) sqrt(l / before).coerceIn(0.6f, 1.5f) else 1f
            var dr = (r - before) * sat * follow; var dg = (g - before) * sat * follow; var db = (b - before) * sat * follow
            if (skinTone > 0f && skin > 0.004f && saturation > -1f) {
                // Pull blotches and colour casts towards this person's own average skin colour.
                val k = skin * skinTone * 0.75f
                val ideal = (l + 0.08f) * (1f + saturation)
                val tr = skinTargets.first * ideal; val tb = skinTargets.second * ideal
                dr += (tr - dr) * k; db += (tb - db) * k
                dg += (-(0.2126f * tr + 0.0722f * tb) / 0.7152f - dg) * k
            }
            val socket = if (untint > 0f && layers.sockets != null) at(layers.sockets, x) * untint else 0f
            if (socket > 0.004f) {
                // Blue lids and brows take on this person's own skin tone, the eye itself a weaker one.
                val k = socket * step(-0.04f, 0.06f, db / (l + 0.08f)) * 0.85f
                val own = (0.95f - 0.4f * (layers.eyes?.let { at(it, x) } ?: 0f)) * (l + 0.08f)
                val tr = skinTargets.first * own; val tb = min(0f, skinTargets.second) * own
                dr += (tr - dr) * k; db += (tb - db) * k; dg = -(0.2126f * dr + 0.0722f * db) / 0.7152f
            }
            if (eye > 0f) {
                // Eyes get light and clarity only: the light must not make their colour stronger.
                val now = max(dr, max(dg, db)) - min(dr, min(dg, db))
                if (now > ownColour && now > 0f) { val s = 1f + (ownColour / now - 1f) * min(1f, eye * eyePower * 3f); dr *= s; dg *= s; db *= s }
            }
            val top = max(dr, max(dg, db)); val bottom = min(dr, min(dg, db))
            var fit = 1f
            if (l + top > 1f && top > 0f) fit = min(fit, (1f - l) / top)
            if (l + bottom < 0f && bottom < 0f) fit = min(fit, -l / bottom)
            // Fixed pattern, so the same photo always exports the same pixels.
            val grayInput = (p ushr 16 and 255) == (p ushr 8 and 255) && (p ushr 8 and 255) == (p and 255)
            val dither = if (l > 0f && l < 1f && !grayInput) (((x * 73 + y * 151) and 255) / 255f - 0.5f) / 255f else 0f
            fun byte(c: Float) = ((l + c * fit + dither) * 255f + 0.5f).toInt().coerceIn(0, 255)
            out[offset + x] = (0xff shl 24) or (byte(dr) shl 16) or (byte(dg) shl 8) or byte(db)
        }
    }

    /** Removes [veil] with a soft end, so the darkest parts keep some shape instead of turning into black holes. */
    private fun clear(c: Float, veil: Float): Float { val d = c - veil; val soft = veil * 0.35f + 1e-5f; return if (d > soft) d else soft * exp((d - soft) / soft) * min(1f, c / soft) }
    private fun luma8(p: Int) = (0.2126f * (p ushr 16 and 255) + 0.7152f * (p ushr 8 and 255) + 0.0722f * (p and 255)) / 255f
}

/** Whole-picture rendering for the live preview. */
internal fun renderPreview(pixels: IntArray, width: Int, height: Int, layers: PhotoLayers, edits: Edits, blemishPatches: List<BlemishDetector.Patch> = emptyList()): IntArray {
    val out = IntArray(pixels.size)
    PhotoRenderer(layers, edits, width, height, blemishPatches).render(
        read = { y, rows, into, offset -> System.arraycopy(pixels, y * width, into, offset, rows * width) },
        write = { y, rows, from -> System.arraycopy(from, 0, out, y * width, rows * width) })
    return out
}
