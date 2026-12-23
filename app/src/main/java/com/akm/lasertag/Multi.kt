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
    var scan by remember { mutableStateOf<Player?>(null) }
    DisposableEffect(Unit) { onDispose { session?.close(); host?.close() } }
    BackHandler(onBack = back)
    val s = session
    val page = Modifier.fillMaxSize().background(Bg).displayCutoutPadding().padding(16.dp)

    if (s == null) Column(page.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        if (hosting) {
            Row { listOf(5, 10, 15).forEach { m -> TextButton({ minutes = m }) { Text("$m min" + if (m == minutes) " ✓" else "") } } }
            Row { listOf(1, 2).forEach { d -> TextButton({ damage = d }) { Text("-$d ♥" + if (d == damage) " ✓" else "") } } }
        } else {
            OutlinedTextField(ip, { ip = it.trim() }, label = { Text(stringResource(R.string.ip)) }, singleLine = true)
            OutlinedTextField(code, { code = it.take(4) }, label = { Text(stringResource(R.string.code)) }, singleLine = true)
        }
        Button({
            if (hosting) {
                val main = Handler(Looper.getMainLooper())
                val new = Session(context, repo, "ws://127.0.0.1:8080", code, name)
                host = Host(code, damage, minutes * 60, { main.post { new.error = R.string.port } }) { main.post { new.connect() } }.also { it.start() }
                session = new
            } else runCatching { Session(context, repo, "ws://$ip:8080", code, name).also { it.connect() } }
                .onSuccess { session = it }
        }, enabled = hosting || code.length == 4) { Text(stringResource(if (hosting) R.string.create else R.string.join)) }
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
            if (hosting) {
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
                    Text("${p.name}  $types", Modifier.weight(1f), color = Color.White)
                    if (p.id == s.myId) TextButton({ scan = p }) { Text(stringResource(R.string.scan_me), color = Gold) }
                }
            }
            val scanned = s.profiles.values.toList()
            for (i in scanned.indices) for (j in i + 1 until scanned.size)
                if (PlayerMatcher.similarity(scanned[i].second, scanned[j].second) >= PlayerMatcher.DUPLICATE)
                    Text(stringResource(R.string.similar, scanned[i].second.nickname, scanned[j].second.nickname), color = Gold)
            if (hosting) Button({ s.begin() }, enabled = s.players.size >= 2) { Text(stringResource(R.string.start)) }
        }
    }
}

@Composable
fun MatchOverlay(s: Session, back: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(s.hitBy) {
        if (s.hitBy != null) context.getSystemService(Vibrator::class.java)
            .vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
    }
    Box(Modifier.fillMaxSize()) {
        val hp = s.players.find { it.id == s.myId }?.hp ?: 0
        Text("♥".repeat(hp) + "♡".repeat(10 - hp), Modifier.align(Alignment.TopEnd).displayCutoutPadding().padding(top = 40.dp, end = 16.dp),
            color = Cyan, fontSize = 24.sp)
        s.hitBy?.let {
            Box(Modifier.fillMaxSize().background(Cyan.copy(alpha = 0.35f)))
            Text(stringResource(R.string.hit_by, it), Modifier.align(Alignment.Center), color = Color.White, fontSize = 28.sp)
        }
        if (s.countdown > 0) Text("${s.countdown}", Modifier.align(Alignment.Center), color = Red, fontSize = 140.sp)
        else if (!s.alive() && !s.over) Text(stringResource(R.string.out), Modifier.align(Alignment.Center), color = Red, fontSize = 32.sp)
        s.error?.let { Text(stringResource(it), Modifier.align(Alignment.Center), color = Red, fontSize = 24.sp) }
        if (s.over) Column(Modifier.fillMaxSize().background(Bg).displayCutoutPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
            s.players.sortedWith(compareByDescending<Player> { it.hp }.thenByDescending { it.hits }).forEachIndexed { i, p ->
                val acc = if (p.shots > 0) p.hits * 100 / p.shots else 0
                Text("${i + 1}. ${p.name}   ♥${p.hp}   🎯${p.hits}/${p.shots} ($acc%)   💥${p.taken}", color = Color.White, fontSize = 20.sp)
            }
            Button(back) { Text(stringResource(R.string.leave)) }
        }
    }
}
