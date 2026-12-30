package com.davoyans.rawflow

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Feedback reduces future corrections only; it never changes Gemma or the source photo. */
fun brightnessGroup(mean: Double): String = when {
    mean < 85.0 -> "dark"
    mean > 170.0 -> "bright"
    else -> "mid"
}

fun learnedStrength(base: Int, before: Int, after: Int): Int {
    val priorBefore = before.coerceAtLeast(0).toDouble()
    val priorAfter = after.coerceAtLeast(0).toDouble()
    val factor = 1.0 - 0.5 * priorBefore / (priorBefore + priorAfter + 2.0)
    return (base.coerceIn(0, 100) * factor).roundToInt()
}

class LocalLearning(context: Context) {
    private val prefs = context.getSharedPreferences("rawflow_learning", Context.MODE_PRIVATE)
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()
    private fun bucket(style: String, mean: Double) = "${Style.from(style).name}_${brightnessGroup(mean)}"
    private fun voteKey(photo: Photo) = "vote_${photo.sha256}_${photo.revision}"
    @Synchronized fun vote(photo: Photo, preferAfter: Boolean) {
        val voteKey = voteKey(photo)
        val previous = prefs.getString(voteKey, null)
        val choice = if (preferAfter) "after" else "before"
        if (previous == choice) return
        val editor = prefs.edit()
        val stats = photo.analysis.split(",")
        val mean = stats.firstOrNull()?.toDoubleOrNull()?.takeIf { it in 0.0..255.0 }
        // Every result can be liked or disliked, but only automatic corrections teach something.
        if (mean == null || stats.getOrNull(7) != "1") {
            editor.putString(voteKey, choice).apply(); _revision.value++; return
        }
        val key = bucket(photo.style, mean)
        if (previous != null) {
            val oldKey = "${key}_$previous"
            editor.putInt(oldKey, (prefs.getInt(oldKey, 0) - 1).coerceAtLeast(0))
        }
        val newKey = "${key}_$choice"
        editor.putInt(newKey, (prefs.getInt(newKey, 0) + 1).coerceAtMost(10000))
        editor.putString(voteKey, choice).apply()
        _revision.value++
    }
    @Synchronized fun choice(photo: Photo): String? = prefs.getString(voteKey(photo), null)
    @Synchronized fun strength(style: String, mean: Double, base: Int): Int {
        val key = bucket(style, mean)
        return learnedStrength(base, prefs.getInt("${key}_before", 0), prefs.getInt("${key}_after", 0))
    }
    private fun specificKey(photo: Photo, reason: String) = "specific_${photo.sha256}_${photo.revision}_$reason"
    @Synchronized fun specificSelected(photo: Photo, reason: String) = prefs.getBoolean(specificKey(photo, reason), false)
    @Synchronized fun toggleSpecific(photo: Photo, reason: String) {
        require(reason in listOf("bright", "colors", "look"))
        val mean = photo.analysis.substringBefore(",").toDoubleOrNull()?.takeIf { it in 0.0..255.0 } ?: return
        if (photo.edits.isNotEmpty() || photo.analysis.split(",").getOrNull(7) != "1") return
        val selected = specificSelected(photo, reason)
        val key = "specific_count_${bucket(photo.style, mean)}_$reason"
        prefs.edit().putBoolean(specificKey(photo, reason), !selected)
            .putInt(key, (prefs.getInt(key, 0) + if (selected) -1 else 1).coerceAtLeast(0)).apply()
        _revision.value++
    }
    @Synchronized fun applySpecific(style: String, mean: Double, edits: Edits): Edits {
        val prefix = "specific_count_${bucket(style, mean)}_"
        return applySpecificFeedback(edits, prefs.getInt(prefix + "bright", 0), prefs.getInt(prefix + "colors", 0), prefs.getInt(prefix + "look", 0))
    }
    @Synchronized fun reset() { prefs.edit().clear().apply(); _revision.value++ }
}

/** Specific feedback moderates future automatic edits, never manual settings. */
fun applySpecificFeedback(edits: Edits, tooBright: Int, wrongColors: Int, wrongLook: Int): Edits {
    fun factor(count: Int) = (1f - count.coerceIn(0, 5) * .1f).coerceAtLeast(.5f)
    var result = edits.scaled((factor(wrongLook) * 100).roundToInt())
    for (tool in listOf(Tool.Exposure, Tool.Shadows, Tool.Whites, Tool.FaceLight, Tool.AnimalLight, Tool.BackLight)) {
        if (result[tool] > 0) result = result.with(tool, (result[tool] * factor(tooBright)).roundToInt())
    }
    for (tool in listOf(Tool.Warmth, Tool.Tint, Tool.Vibrance, Tool.Saturation, Tool.AnimalColor, Tool.BackVibrance, Tool.BackSaturation)) {
        result = result.with(tool, (result[tool] * factor(wrongColors)).roundToInt())
    }
    return result
}
