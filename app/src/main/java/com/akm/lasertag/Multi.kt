package com.akm.lasertag

import android.os.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import org.json.JSONObject

@Composable
fun Multiplayer(hosting: Boolean, repo: ProfileRepository, nick: String, leftFire: Boolean, back: () -> Unit) {
    val context = LocalContext.current
    val name = remember { nick.ifBlank { "Player" + (10..99).random() } }
    var session by remember { mutableStateOf<Session?>(null) }
    var host by remember { mutableStateOf<Host?>(null) }
    var code by remember { mutableStateOf(if (hosting) (1000..9999).random().toString() else "") }
    var ip by remember { mutableStateOf("192.168.43.1") }
    var minutes by remember { mutableIntStateOf(15) }
    var damage by remember { mutableIntStateOf(1) }
    var headshots by remember { mutableStateOf(true) }
    val prefs = remember { context.getSharedPreferences("akm", 0) }
    var online by remember { mutableStateOf(prefs.getBoolean("online", false)) }
    var url by remember { mutableStateOf(prefs.getString("url", "") ?: "") }
    var max by remember { mutableIntStateOf(10) }
    var scan by remember { mutableStateOf<Player?>(null) }
    DisposableEffect(Unit) { onDispose { session?.close(); host?.close() } }
    BackHandler(onBack = back)
    val s = session
    val page = Modifier.fillMaxSize().arena().displayCutoutPadding().padding(16.dp)

    if (s == null) Column(page.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton({ online = !online; if (!hosting) code = ""; prefs.edit().putBoolean("online", online).apply() }) {
            Text(if (online) "INTERNET ✓  |  Wi-Fi" else "Internet  |  WI-FI ✓")
        }
        if (online) OutlinedTextField(url, { url = it.trim(); prefs.edit().putString("url", url).apply() },
            label = { Text(stringResource(R.string.server)) }, singleLine = true)
        if (hosting) {
            if (online) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ if (max > 2) max-- }) { Text("−") }
                Text("MAX $max", color = Color.White)
                TextButton({ if (max < 50) max++ }) { Text("+") }
            }
            Row { listOf(5, 10, 15).forEach { m -> TextButton({ minutes = m }) { Text("$m min" + if (m == minutes) " ✓" else "") } } }
            Row { listOf(1, 2).forEach { d -> TextButton({ damage = d }) { Text("-$d ♥" + if (d == damage) " ✓" else "") } } }
            TextButton({ headshots = !headshots }) { Text("HEADSHOT 2x: " + if (headshots) "ON" else "OFF") }
        } else {
            if (!online) OutlinedTextField(ip, { ip = it.trim() }, label = { Text(stringResource(R.string.ip)) }, singleLine = true)
            OutlinedTextField(code, { code = it.take(if (online) 6 else 4) }, label = { Text(stringResource(R.string.code)) }, singleLine = true)
        }
        Button({
            if (online) {
                val address = "wss://" + url.substringAfter("://").trimEnd('/')
                val create = if (!hosting) null else JSONObject().put("t", "create").put("max", max)
                    .put("minutes", minutes).put("damage", damage).put("headshots", headshots)
                runCatching { Session(context, repo, address, code, name, create).also { it.connect() } }
                    .onSuccess { session = it }
            } else if (hosting) {
                val main = Handler(Looper.getMainLooper())
                val new = Session(context, repo, "ws://127.0.0.1:8080", code, name)
                host = Host(code, damage, minutes * 60, headshots, { main.post { new.error = R.string.port } }) { main.post { new.connect() } }.also { it.start() }
                session = new
            } else runCatching { Session(context, repo, "ws://$ip:8080", code, name).also { it.connect() } }
                .onSuccess { session = it }
        }, enabled = (!online || url.isNotBlank()) && (hosting || code.length == if (online) 6 else 4)) { Text(stringResource(if (hosting) R.string.create else R.string.join)) }
        TextButton(back) { Text("←") }
    }
    else if (s.started) Box(Modifier.fillMaxSize()) {
        Game(name, leftFire, emptyList(), s, back)
        MatchOverlay(s, back)
    }
    else if (scan != null) {
        val target = scan!!
        val self = target.id == s.myId
        Scanner(target.name, { p ->
            if (p != null) { if (self) repo.saveSelfProfile(p); s.sendProfile(target.id, p) }
            scan = null
        }, if (self) "SELF" else "ENEMY", name, null)
    } else Row(page, Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f)) {
            if (online) Text(s.roomCode.ifEmpty { "…" }, color = Gold, fontSize = 56.sp)
            else if (hosting) {
                Text(code, color = Gold, fontSize = 56.sp)
                Text("IP: " + remember { localIp() }, color = Cyan, fontSize = 22.sp)
                Text("$minutes min • -$damage ♥", color = Color.White)
            }
            s.error?.let { Text(stringResource(it), color = Red) }
            Button(back) { Text(stringResource(R.string.leave)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            s.players.forEach { p ->
                val types = s.profiles.values.filter { it.first == p.id }.joinToString(" ") { it.second.scanType + " ✓" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Outfit(s.profiles.values.find { it.first == p.id }?.second?.dominantColorsHex ?: emptyList(), Modifier.size(32.dp, 52.dp))
                    Text("${p.name}  $types", Modifier.weight(1f), color = Color.White)
                    if (p.id == s.myId) TextButton({ scan = p }) { Text(stringResource(R.string.scan_me), color = Gold) }
                }
            }
            val scanned = s.profiles.values.toList()
            for (i in scanned.indices) for (j in i + 1 until scanned.size)
                if (PlayerMatcher.similarity(scanned[i].second, scanned[j].second) >= PlayerMatcher.DUPLICATE)
                    Text(stringResource(R.string.similar, scanned[i].second.nickname, scanned[j].second.nickname), color = Gold)
            if (hosting && !online || online && s.hostId == s.myId) Button({ s.begin() }, enabled = s.players.size >= 2) { Text(stringResource(R.string.start)) }
        }
    }
}

@Composable
fun MatchOverlay(s: Session, back: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(s.hitBy) {
        if (s.hitBy != null) context.getSystemService(Vibrator::class.java)
            .vibrate(if (s.headHit) VibrationEffect.createWaveform(longArrayOf(0, 150, 80, 150), -1)
            else VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
    }
    Box(Modifier.fillMaxSize()) {
        val me = s.players.find { it.id == s.myId }
        HpBar(me?.hp ?: 0, Modifier.align(Alignment.TopEnd).displayCutoutPadding().padding(top = 40.dp, end = 16.dp))
        val top = s.players.maxByOrNull { it.kills }
        Text("K ${me?.kills ?: 0} - D ${me?.deaths ?: 0}  |  TOP ${top?.name ?: ""} (${top?.kills ?: 0})" + if (s.shielded) "  🛡" else "",
            Modifier.align(Alignment.TopCenter).padding(top = 16.dp), color = Color.White)
        s.feed?.let { Text(it, Modifier.align(Alignment.TopCenter).padding(top = 72.dp), color = Gold, fontSize = 20.sp) }
        s.hitBy?.let {
            Box(Modifier.fillMaxSize().background(Cyan.copy(alpha = 0.35f)))
            Text(stringResource(if (s.headHit) R.string.head_by else R.string.hit_by, it), Modifier.align(Alignment.Center), color = Color.White, fontSize = 28.sp)
        }
        if (s.countdown > 0) Text("${s.countdown}", Modifier.align(Alignment.Center), color = Red, fontSize = 140.sp)
        else if (!s.alive() && !s.over) Text(stringResource(R.string.respawn, s.respawnIn), Modifier.align(Alignment.Center), color = Red, fontSize = 32.sp)
        s.error?.let { Text(stringResource(it), Modifier.align(Alignment.Center), color = Red, fontSize = 24.sp) }
        if (s.over) Column(Modifier.fillMaxSize().arena().displayCutoutPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
            fun accuracy(p: Player) = if (p.shots > 0) p.hits * 100 / p.shots else 0
            val ranked = s.players.sortedWith(compareByDescending<Player> { it.kills }.thenBy { it.deaths }.thenByDescending { accuracy(it) })
            if (ranked.size > 1 && ranked[0].kills == ranked[1].kills && ranked[0].deaths == ranked[1].deaths &&
                accuracy(ranked[0]) == accuracy(ranked[1])) Text(stringResource(R.string.draw), color = Gold, fontSize = 32.sp)
            ranked.forEachIndexed { i, p ->
                Text("#${i + 1}  ${p.name}   K ${p.kills}   D ${p.deaths}   HS ${p.hs}   ${accuracy(p)}% (${p.hits}/${p.shots})",
                    color = if (i == 0) Gold else Color.White, fontSize = 22.sp)
            }
            Button(back) { Text(stringResource(R.string.leave)) }
        }
    }
}
