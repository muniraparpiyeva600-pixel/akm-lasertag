package com.akm.lasertag

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.*
import org.java_websocket.WebSocket
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.handshake.ServerHandshake
import org.java_websocket.server.WebSocketServer
import org.json.*
import java.net.*
import java.util.Timer
import kotlin.concurrent.schedule
import kotlin.concurrent.thread

private fun msg(t: String) = JSONObject().put("t", t)

fun localIp(): String = NetworkInterface.getNetworkInterfaces().toList()
    .filter { it.isUp && !it.isLoopback }
    .sortedByDescending { it.name.startsWith("ap") || it.name.startsWith("wlan") || it.name.startsWith("swlan") }
    .flatMap { it.inetAddresses.toList() }
    .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: "?"

class Host(private val code: String, private val damage: Int, private val seconds: Int,
           private val headshots: Boolean, private val failed: () -> Unit, private val ready: () -> Unit) : WebSocketServer(InetSocketAddress(8080)) {
    private val players = LinkedHashMap<WebSocket, JSONObject>()
    private val profiles = LinkedHashMap<String, String>()
    private var nextId = 1
    private var started = false
    private var over = false
    private var startAt = 0L
    private val lastHit = HashMap<Int, Long>()
    private val shields = HashMap<Int, Long>()
    private val timer = Timer()
    init { isReuseAddr = true; connectionLostTimeout = 10 }

    override fun onStart() = ready()
    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {}
    override fun onError(conn: WebSocket?, ex: Exception) { if (conn == null) failed() }
    @Synchronized override fun onClose(conn: WebSocket, c: Int, reason: String?, remote: Boolean) {
        if (started) players[conn]?.put("hp", 0)?.put("gone", true) else players.remove(conn)
        check()
    }
    @Synchronized override fun onMessage(conn: WebSocket, message: String) {
        val m = runCatching { JSONObject(message) }.getOrNull() ?: return
        val me = players[conn]
        when (m.optString("t")) {
            "join" -> {
                if (m.optString("code") != code || started || players.size >= 8) { conn.send(msg("reject").toString()); return }
                val id = nextId++
                players[conn] = JSONObject().put("id", id).put("name", m.optString("name")).put("hp", 10)
                    .put("hits", 0).put("taken", 0).put("shots", 0).put("kills", 0).put("deaths", 0).put("hs", 0)
                conn.send(msg("ack").put("id", id).toString())
                profiles.values.forEach { conn.send(it) }
                check()
            }
            "profile" -> if (me != null) {
                profiles["${m.optInt("owner")}-${m.optString("type")}"] = message
                broadcast(message)
            }
            "start" -> if (conn.remoteSocketAddress.address.isLoopbackAddress && !started && players.size >= 2) {
                started = true
                startAt = System.currentTimeMillis() + 5000
                broadcast(msg("start").put("seconds", seconds).put("headshots", headshots).toString())
                timer.schedule(5000L + seconds * 1000L) { finish() }
            }
            "hit" -> {
                val target = players.values.find { it.getInt("id") == m.optInt("target") } ?: return
                val now = System.currentTimeMillis()
                val id = target.getInt("id")
                if (!started || over || now < startAt || me == null || me === target || me.getInt("hp") <= 0 ||
                    target.getInt("hp") <= 0 || now - (lastHit[id] ?: 0L) < 220) return
                if (now < (shields[id] ?: 0L)) return
                lastHit[id] = now
                val head = headshots && m.optBoolean("head")
                if (head) me.put("hs", me.getInt("hs") + 1)
                target.put("hp", maxOf(0, target.getInt("hp") - if (head) damage * 2 else damage)).put("taken", target.getInt("taken") + 1)
                me.put("hits", me.getInt("hits") + 1)
                broadcast(msg("damage").put("target", id).put("by", me.getString("name")).put("head", head).toString())
                if (target.getInt("hp") == 0) {
                    target.put("deaths", target.getInt("deaths") + 1)
                    me.put("kills", me.getInt("kills") + 1)
                    broadcast(msg("killed").put("target", id).put("feed", me.getString("name") + (if (head) " 🎯 " else " ☠ ") + target.getString("name")).toString())
                    timer.schedule(5000L) { respawn(target) }
                }
                check()
            }
            "report" -> { me?.put("shots", m.optInt("shots")); state() }
        }
    }
    @Synchronized private fun finish() { over = true; state() }
    private fun check() = state()
    @Synchronized private fun respawn(p: JSONObject) {
        if (over || p.optBoolean("gone")) return
        p.put("hp", 10)
        shields[p.getInt("id")] = System.currentTimeMillis() + 3000
        broadcast(msg("respawn").put("target", p.getInt("id")).toString())
        state()
    }
    private fun state() = broadcast(msg("state").put("over", over).put("players", JSONArray(players.values.toList())).toString())
    fun close() { timer.cancel(); thread { runCatching { stop(500) } } }
}

data class Player(val id: Int, val name: String, val hp: Int, val hits: Int, val taken: Int, val shots: Int, val kills: Int, val deaths: Int, val hs: Int)

class Session(private val context: Context, private val repo: ProfileRepository, url: String,
              private val code: String, private val name: String,
              private val create: JSONObject? = null) {
    private val main = Handler(Looper.getMainLooper())
    var myId by mutableIntStateOf(0)
    var players by mutableStateOf(listOf<Player>())
    var started by mutableStateOf(false)
    var over by mutableStateOf(false)
    var countdown by mutableIntStateOf(0)
    var seconds by mutableIntStateOf(0)
    var error by mutableStateOf<Int?>(null)
    var hitBy by mutableStateOf<String?>(null)
    var headHit by mutableStateOf(false)
    var headshots = true
    var roomCode by mutableStateOf("")
    var hostId by mutableIntStateOf(0)
    var feed by mutableStateOf<String?>(null)
    var respawnIn by mutableIntStateOf(0)
    var lives by mutableIntStateOf(0)
    var shielded by mutableStateOf(false)
    val profiles = mutableStateMapOf<String, Pair<Int, PlayerVisualProfile>>()

    private val tick = object : Runnable {
        override fun run() {
            if (countdown > 0) countdown-- else if (seconds > 0) seconds--
            if (!over) main.postDelayed(this, 1000)
        }
    }
    private val client = object : WebSocketClient(URI(url)) {
        override fun onOpen(h: ServerHandshake) { send((create?.put("name", name) ?: msg("join").put("code", code).put("name", name)).toString()) }
        override fun onMessage(message: String) { main.post { receive(JSONObject(message)) } }
        override fun onClose(c: Int, reason: String?, remote: Boolean) { main.post { if (error == null) error = R.string.lost } }
        override fun onError(ex: Exception) {}
    }
    fun connect() { client.connectionLostTimeout = 10; client.connect() }
    private fun send(m: JSONObject) { if (client.isOpen) client.send(m.toString()) }

    private fun receive(m: JSONObject) {
        when (m.getString("t")) {
            "ack" -> { myId = m.getInt("id"); roomCode = m.optString("code", code); repo.getSelfProfile()?.let { sendProfile(myId, it.copy(nickname = name)) } }
            "reject" -> error = R.string.bad
            "profile" -> {
                val p = repo.fromJson(m.getString("p"))
                val owner = m.getInt("owner")
                profiles["$owner-${p.scanType}"] = owner to p
                if (p.scanType == "ENEMY") Toast.makeText(context,
                    context.getString(R.string.scanned_by, p.nickname, p.scannedBy), Toast.LENGTH_SHORT).show()
            }
            "state" -> {
                val a = m.getJSONArray("players")
                players = List(a.length()) { a.getJSONObject(it).run {
                    Player(getInt("id"), getString("name"), getInt("hp"), getInt("hits"), getInt("taken"), getInt("shots"), getInt("kills"), getInt("deaths"), getInt("hs"))
                } }
                over = m.getBoolean("over")
                hostId = m.optInt("host", 0)
            }
            "start" -> { seconds = m.getInt("seconds"); headshots = m.getBoolean("headshots"); countdown = 5; started = true; main.postDelayed(tick, 1000) }
            "killed" -> {
                val f = m.getString("feed")
                feed = f
                main.postDelayed({ if (feed == f) feed = null }, 2500)
                if (m.getInt("target") == myId) {
                    respawnIn = 5
                    for (i in 1..4) main.postDelayed({ respawnIn = 5 - i }, i * 1000L)
                }
            }
            "respawn" -> if (m.getInt("target") == myId) {
                respawnIn = 0; lives++; shielded = true
                main.postDelayed({ shielded = false }, 3000)
            }
            "damage" -> if (m.getInt("target") == myId) {
                val by = m.getString("by")
                headHit = m.getBoolean("head")
                hitBy = by
                main.postDelayed({ hitBy = null }, 500)
            }
        }
    }
    fun sendProfile(owner: Int, p: PlayerVisualProfile) =
        send(msg("profile").put("owner", owner).put("type", p.scanType).put("p", repo.toJson(p)))
    fun alive() = players.find { it.id == myId }?.let { it.hp > 0 } ?: false
    fun canFire() = started && !over && countdown == 0 && alive()
    fun targets() = profiles.values.filter { (owner, _) -> owner != myId && players.any { it.id == owner && it.hp > 0 } }.map { it.second }
    fun hit(p: PlayerVisualProfile, head: Boolean) {
        val owner = profiles.values.find { it.second.id == p.id && it.first != myId }?.first ?: return
        send(msg("hit").put("target", owner).put("head", head))
    }
    fun begin() = send(msg("start"))
    fun report(shots: Int) = send(msg("report").put("shots", shots))
    fun close() { main.removeCallbacksAndMessages(null); error = R.string.lost; client.close() }
}
