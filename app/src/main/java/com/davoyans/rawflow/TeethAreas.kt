package com.davoyans.rawflow

/** Conservative candidates inside a detected mouth; bright, near-neutral pixels must exceed the person's skin. */
internal fun detectTeethAreas(pixels: IntArray, w: Int, h: Int, faces: List<FaceShape>): List<DetectedArea> = faces.mapNotNull { face ->
    if (face.mouth.size < 6 || face.oval.size < 6) return@mapNotNull null
    val mouth = FloatArray(w * h); val skin = FloatArray(w * h)
    fillPolygon(face.mouth, w, h, mouth); fillPolygon(face.oval, w, h, skin)
    fun brightness(p: Int): Float = ((p ushr 16 and 255) * .2126f + (p ushr 8 and 255) * .7152f + (p and 255) * .0722f) / 255f
    val sampleStep = maxOf(1, w * h / 50_000)
    val skinSamples = (0 until w * h step sampleStep).filter { skin[it] > 0f && mouth[it] == 0f }.map { brightness(pixels[it]) }.sorted()
    if (skinSamples.size < 20) return@mapNotNull null
    val skinLuma = skinSamples[skinSamples.size / 2]
    var left = w; var right = -1; var top = h; var bottom = -1; var count = 0; var mouthCount = 0
    for (i in pixels.indices) if (mouth[i] > 0f) {
        mouthCount++
        val p = pixels[i]; val r = (p ushr 16 and 255) / 255f; val g = (p ushr 8 and 255) / 255f; val b = (p and 255) / 255f
        val light = brightness(p); val range = maxOf(r, g, b) - minOf(r, g, b)
        if (light >= maxOf(.48f, skinLuma * 1.2f) && range < .2f) {
            val x = i % w; val y = i / w
            left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y); count++
        }
    }
    if (count < 12 || count < mouthCount * .07f || right <= left || bottom <= top) null
    else DetectedArea(DetectedAreaKind.Teeth, left / w.toFloat(), top / h.toFloat(), (right + 1) / w.toFloat(), (bottom + 1) / h.toFloat())
}
