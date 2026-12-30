package com.davoyans.rawflow

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal object EventNaming {
    private val ignored = setOf("raw", "raws", "originals", "photos", "photo", "images", "export", "exports", "test", "import")
    private val events = listOf("wedding", "birthday", "graduation", "christmas", "halloween", "easter", "concert", "festival", "parade", "carnival", "fireworks", "picnic", "barbecue", "camping", "hiking", "skiing", "party", "celebration", "beach")
    private val broad = setOf("person", "people", "group", "adult", "outdoor", "indoor", "animal", "mammal", "canine", "feline", "plant", "land", "sky", "water", "food", "vehicle", "furniture", "clothing", "wood", "document", "screenshot")
    fun slug(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+" )).filter { it.isNotEmpty() }.joinToString("-").take(40).trim('-')
    fun day(time: Long, zone: TimeZone = TimeZone.getDefault()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(time))
    fun folder(day: String, event: String) = slug(event).let { if (it.isEmpty()) day else "$day-$it" }
    fun needsSubfolder(selectedName: String?, desired: String, enabled: Boolean) = enabled && selectedName != desired
    fun file(time: Long, event: String, tag: String?, position: Int = 1, zone: TimeZone = TimeZone.getDefault()): String {
        val name = folder(day(time, zone), event)
        val clock = SimpleDateFormat("HH-mm-ss", Locale.US).apply { timeZone = zone }.format(Date(time))
        val word = slug(tag.orEmpty()); val contains = "-${slug(event)}-".contains("-$word-")
        return name + "_" + clock + (if (word.isNotEmpty() && !contains) "_$word" else "") + (if (position > 1) "_$position" else "") + ".jpg"
    }
    fun uniqueFile(time: Long, event: String, tag: String?, extension: String, existing: Set<String>, zone: TimeZone = TimeZone.getDefault(), start: Int = 1): String {
        var number = start.coerceAtLeast(1)
        while (true) {
            val candidate = file(time, event, tag, number++, zone).removeSuffix(".jpg") + extension
            if (candidate.lowercase(Locale.ROOT) !in existing) return candidate
        }
    }
    fun guess(day: String, paths: List<String>, tags: List<List<String>>): String? {
        if (tags.isEmpty()) return null
        fun common(values: List<String>, total: Int, share: Double): String? = values.groupingBy { it }.eachCount().entries
            .filter { it.value >= total * share }.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key
        val named = paths.mapNotNull { path -> path.split('/').dropLast(1).asReversed().firstNotNullOfOrNull { part ->
            if (!part.startsWith(day)) null else part.drop(day.length).takeIf { it.isNotEmpty() && !it.first().isDigit() }
                ?.let(::slug)?.takeIf { it.isNotEmpty() && it !in ignored }
        } }
        common(named, paths.size, .3)?.let { return it }
        val all = tags.map { it.map(::slug).toSet() }
        events.firstOrNull { event -> all.count { event in it } >= tags.size * .25 && all.any { event in it } }?.let { return it }
        if (day.endsWith("-12-31") || day.endsWith("-01-01")) return "new-year"
        return common(tags.flatMap { row -> row.map(::slug).filter { it.isNotEmpty() && it !in broad }.take(2).toSet() }, tags.size, .5)
    }
}
