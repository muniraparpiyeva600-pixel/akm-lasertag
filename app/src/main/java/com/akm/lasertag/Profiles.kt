package com.akm.lasertag

import android.content.Context
import org.json.*
import java.io.File
import kotlin.math.*

data class PlayerVisualProfile(
    val id: String, val nickname: String, val scanType: String, val scannedBy: String, val timestamp: Long,
    val torsoHistogram: FloatArray, val legsHistogram: FloatArray, val aspectRatio: Float,
    val dominantColorsHex: List<String>, val avatarBase64: String
)

class ProfileRepository(context: Context) {
    private val dir = File(context.filesDir, "profiles").apply { mkdirs() }
    private fun arr(a: FloatArray) = JSONArray().also { j -> a.forEach { j.put(it.toDouble()) } }
    private fun floats(j: JSONArray) = FloatArray(j.length()) { j.getDouble(it).toFloat() }
    fun toJson(p: PlayerVisualProfile): String = JSONObject()
        .put("id", p.id).put("nickname", p.nickname).put("scanType", p.scanType).put("scannedBy", p.scannedBy)
        .put("timestamp", p.timestamp).put("torso", arr(p.torsoHistogram)).put("legs", arr(p.legsHistogram))
        .put("aspect", p.aspectRatio.toDouble()).put("colors", JSONArray(p.dominantColorsHex))
        .put("avatar", p.avatarBase64).toString()
    fun fromJson(s: String): PlayerVisualProfile = JSONObject(s).let { j ->
        val c = j.getJSONArray("colors")
        PlayerVisualProfile(j.getString("id"), j.getString("nickname"), j.getString("scanType"), j.getString("scannedBy"),
            j.getLong("timestamp"), floats(j.getJSONArray("torso")), floats(j.getJSONArray("legs")),
            j.getDouble("aspect").toFloat(), List(c.length()) { c.getString(it) }, j.getString("avatar"))
    }
    private fun read(f: File) = if (f.exists()) runCatching { fromJson(f.readText()) }.getOrNull() else null
    fun getSelfProfile() = read(File(dir, "self.json"))
    fun saveSelfProfile(p: PlayerVisualProfile) = File(dir, "self.json").writeText(toJson(p))
    fun clearSelfProfile() { File(dir, "self.json").delete() }
    fun getEnemyProfiles() = dir.listFiles().orEmpty().filter { it.name.startsWith("enemy_") }.mapNotNull { read(it) }
    fun saveEnemyProfile(p: PlayerVisualProfile) = File(dir, "enemy_${p.id}.json").writeText(toJson(p))
    fun deleteEnemyProfile(id: String) { File(dir, "enemy_$id.json").delete() }
    fun all() = listOfNotNull(getSelfProfile()) + getEnemyProfiles()
}

object PlayerMatcher {
    const val THRESHOLD = 0.70f
    private fun bc(a: FloatArray, b: FloatArray) = a.indices.sumOf { sqrt((a[it] * b[it]).toDouble()) }.toFloat()
    fun score(p: PlayerVisualProfile, x: Person) =
        0.6f * bc(p.torsoHistogram, x.torso) + 0.35f * bc(p.legsHistogram, x.legs) +
        0.05f * (min(p.aspectRatio, x.aspect) / max(p.aspectRatio, x.aspect))
    fun best(all: List<PlayerVisualProfile>, x: Person) =
        all.map { it to score(it, x) }.maxByOrNull { it.second }?.takeIf { it.second >= THRESHOLD }
}
