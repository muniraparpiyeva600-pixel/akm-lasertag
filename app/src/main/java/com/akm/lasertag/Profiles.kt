package com.akm.lasertag

import android.content.Context
import org.json.*
import java.io.File
import kotlin.math.*

data class PlayerVisualProfile(
    val id: String, val nickname: String, val scanType: String, val scannedBy: String, val timestamp: Long,
    val torsoHistogram: FloatArray, val legsHistogram: FloatArray, val aspectRatio: Float,
    val dominantColorsHex: List<String>, val samples: List<FloatArray>
)

class ProfileRepository(context: Context) {
    private val dir = File(context.filesDir, "profiles").apply { mkdirs() }
    private fun arr(a: FloatArray) = JSONArray().also { j -> a.forEach { j.put(it.toDouble()) } }
    private fun floats(j: JSONArray) = FloatArray(j.length()) { j.getDouble(it).toFloat() }
    fun toJson(p: PlayerVisualProfile): String = JSONObject()
        .put("id", p.id).put("nickname", p.nickname).put("scanType", p.scanType).put("scannedBy", p.scannedBy)
        .put("timestamp", p.timestamp).put("torso", arr(p.torsoHistogram)).put("legs", arr(p.legsHistogram))
        .put("aspect", p.aspectRatio.toDouble()).put("colors", JSONArray(p.dominantColorsHex))
        .put("samples", JSONArray().also { a -> p.samples.forEach { a.put(arr(it)) } }).toString()
    fun fromJson(s: String): PlayerVisualProfile = JSONObject(s).let { j ->
        val c = j.getJSONArray("colors")
        PlayerVisualProfile(j.getString("id"), j.getString("nickname"), j.getString("scanType"), j.getString("scannedBy"),
            j.getLong("timestamp"), floats(j.getJSONArray("torso")), floats(j.getJSONArray("legs")),
            j.getDouble("aspect").toFloat(), List(c.length()) { c.getString(it) }, j.getJSONArray("samples").let { a -> List(a.length()) { floats(a.getJSONArray(it)) } })
    }
    private fun read(f: File) = if (f.exists()) runCatching { fromJson(f.readText()) }.getOrNull() else null
    fun getSelfProfile() = read(File(dir, "self_outfit.json"))
    fun saveSelfProfile(p: PlayerVisualProfile) = File(dir, "self_outfit.json").writeText(toJson(p))
    fun clearSelfProfile() { File(dir, "self_outfit.json").delete() }
    fun all() = listOfNotNull(getSelfProfile())
}

object PlayerMatcher {
    const val HIT_THRESHOLD = 0.64f
    const val MIN_UPPER = 0.52f
    const val AMBIGUOUS_GAP = 0.03f
    const val DUPLICATE = 0.82f
    private fun bc(a: FloatArray, b: FloatArray) = a.indices.sumOf { sqrt((a[it] * b[it]).toDouble()) }.toFloat()
    private fun mix(upper: Float, a: FloatArray, b: FloatArray) =
        if (a.isNotEmpty() && b.isNotEmpty()) 0.65f * upper + 0.35f * bc(a, b) else upper
    private fun upper(p: PlayerVisualProfile, u: FloatArray) = (p.samples + p.torsoHistogram).maxOf { bc(it, u) }
    fun score(p: PlayerVisualProfile, x: Person): Float {
        val u = upper(p, x.torso)
        return if (u < MIN_UPPER) 0f else mix(u, p.legsHistogram, x.legs)
    }
    fun similarity(a: PlayerVisualProfile, b: PlayerVisualProfile) =
        mix(upper(a, b.torsoHistogram), a.legsHistogram, b.legsHistogram)
    fun best(all: List<PlayerVisualProfile>, x: Person): Pair<PlayerVisualProfile, Float>? {
        val ranked = all.map { it to score(it, x) }.sortedByDescending { it.second }
        val top = ranked.firstOrNull()?.takeIf { it.second >= HIT_THRESHOLD } ?: return null
        return if (ranked.size > 1 && top.second - ranked[1].second < AMBIGUOUS_GAP) null else top
    }
}
