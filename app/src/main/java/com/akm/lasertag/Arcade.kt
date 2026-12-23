package com.akm.lasertag

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.SoundPool
import android.os.*
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*
import kotlin.random.Random

// Camera look direction (yaw, pitch) in degrees. Independent of screen rotation.
@Composable
fun rememberAim(): State<Offset?> {
    val context = LocalContext.current
    val aim = remember { mutableStateOf<Offset?>(null) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            val m = FloatArray(9)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(m, e.values)
                aim.value = Offset(Math.toDegrees(atan2(-m[2], -m[5]).toDouble()).toFloat(),
                    Math.toDegrees(asin((-m[8]).coerceIn(-1f, 1f)).toDouble()).toFloat())
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { manager.unregisterListener(listener) }
    }
    return aim
}

class Mark(val yaw: Float, val pitch: Float, val kind: Int) {
    var hp by mutableIntStateOf(intArrayOf(2, 4, 7)[kind])
    var charge by mutableFloatStateOf(-Random.nextFloat())
}

@Composable
fun Arcade(bots: Boolean, leftFire: Boolean, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val records = remember { GameRecords(context) }
    val pool = remember { SoundPool.Builder().setMaxStreams(8).build() }
    val shot = remember { pool.load(context, R.raw.akm_shot, 1) }
    val empty = remember { pool.load(context, R.raw.akm_empty, 1) }
    val reloadSound = remember { pool.load(context, R.raw.akm_reload, 1) }
    DisposableEffect(Unit) { onDispose { pool.release() } }
    val aim = rememberAim()
    var base by remember { mutableStateOf<Offset?>(null) }
    val marks = remember { mutableStateListOf<Mark>() }
    var option by remember { mutableIntStateOf(1) }
    var running by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var score by remember { mutableIntStateOf(0) }
    var oldBest by remember { mutableIntStateOf(0) }
    var shots by remember { mutableIntStateOf(0) }
    var hits by remember { mutableIntStateOf(0) }
    var streak by remember { mutableIntStateOf(0) }
    var ammo by remember { mutableIntStateOf(30) }
    var hp by remember { mutableIntStateOf(10) }
    var wave by remember { mutableIntStateOf(0) }
    var left by remember { mutableFloatStateOf(60f) }
    var reloading by remember { mutableStateOf(false) }
    var reloadJob by remember { mutableStateOf<Job?>(null) }
    var area by remember { mutableStateOf(Size(1f, 1f)) }
    var last by remember { mutableLongStateOf(0L) }
    var pop by remember { mutableStateOf("") }
    var end by remember { mutableStateOf(Offset.Zero) }
    val kick = remember { Animatable(0f) }
    val key = (if (bots) "bots" else "practice") + option
    val label = if (bots) listOf("EASY", "NORMAL", "HARD")[option] else "${30 * (option + 1)}s"
    BackHandler(onBack = back)

    fun ppd() = area.width / 65f
    fun place(m: Mark): Offset {
        val a = aim.value; val b = base
        var dx = m.yaw; var dy = m.pitch
        if (bots && a != null && b != null) {
            val turn = Math.toRadians((a.x - b.x).toDouble())
            dx -= Math.toDegrees(atan2(sin(turn), cos(turn))).toFloat()
            dy -= a.y - b.y
        }
        return Offset(area.width / 2 + dx * ppd(), area.height / 2 - dy * ppd())
    }
    fun radius(m: Mark) = ppd() * if (bots) floatArrayOf(3.5f, 4.5f, 5.5f)[m.kind] else 5.5f
    fun target(slot: Int) = Mark((slot - 1) * 18f + Random.nextInt(-3, 4), Random.nextInt(-7, 8).toFloat(), 0)
    fun start() {
        marks.clear(); score = 0; shots = 0; hits = 0; streak = 0; ammo = 30; hp = 10; wave = 0
        reloadJob?.cancel(); reloading = false; pop = ""; base = aim.value
        left = 30f * (option + 1); oldBest = records.best(key)
        if (!bots) repeat(3) { marks.add(target(it)) }
        done = false; running = true
    }
    fun finish() { running = false; done = true; records.submit(key, score) }
    fun reload() {
        if (!running || reloading || ammo == 30) return
        reloading = true
        reloadJob = scope.launch {
            pool.play(reloadSound, 1f, 1f, 1, 0, 1f)
            delay(2200); ammo = 30; reloading = false
        }
    }
    fun shoot(at: Offset) {
        val now = SystemClock.elapsedRealtime()
        if (!running || reloading || now - last < 95) return
        last = now
        if (ammo == 0) { pool.play(empty, 1f, 1f, 1, 0, 1f); return }
        ammo--; shots++; end = at
        pool.play(shot, 1f, 1f, 1, 0, 0.96f + Random.nextFloat() * 0.08f)
        context.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        scope.launch { kick.snapTo(1f); kick.animateTo(0f, tween(95)) }
        for (i in marks.indices) {
            val m = marks[i]; val c = place(m); val r = radius(m)
            val head = bots && (at - (c - Offset(0f, r * 1.25f))).getDistance() < r * 0.55f
            val d = (at - c).getDistance() / r
            if (!head && d > 1f) continue
            hits++; streak++
            if (head) pool.play(empty, 1f, 1f, 2, 0, 2f)
            if (bots) {
                m.hp -= if (head) 2 else 1
                m.charge = 0f
                pop = if (head) "HEADSHOT" else ""
                if (m.hp <= 0) {
                    val points = intArrayOf(100, 150, 300)[m.kind] * if (head) 2 else 1
                    score += points; pop = "$pop +$points"; marks.removeAt(i)
                }
            } else {
                var points = if (d <= 0.22f) 100 else if (d <= 0.48f) 50 else if (d <= 0.74f) 25 else 10
                if (d <= 0.22f) pool.play(empty, 1f, 1f, 2, 0, 1.8f)
                points = if (streak >= 10) points * 2 else if (streak >= 5) points * 3 / 2 else points
                score += points; pop = "+$points"; marks[i] = target(i)
            }
            return
        }
        streak = 0; pop = ""
    }

    LaunchedEffect(running) {
        var previous = withFrameMillis { it }
        while (running) {
            val now = withFrameMillis { it }
            val dt = min(now - previous, 100L) / 1000f
            previous = now
            if (bots) {
                if (base == null) base = aim.value
                if (marks.isEmpty()) {
                    wave++; ammo = 30; hp = min(10, hp + 2)
                    repeat(min(2 + wave, 6)) { i ->
                        val kind = if (wave > 3 && i == 0) 2 else if (wave > 1 && i % 2 == 0) 1 else 0
                        marks.add(Mark(-25f + i * 10f, Random.nextInt(-8, 9).toFloat(), kind))
                    }
                }
                for (m in marks) {
                    m.charge += dt / (floatArrayOf(5f, 4f, 3f)[option] + m.kind)
                    if (m.charge >= 1f) { m.charge = -Random.nextFloat(); hp-- }
                }
                if (hp <= 0) finish()
            } else {
                left -= dt
                if (left <= 0f) finish()
            }
        }
    }
    fun trigger() = Modifier.pointerInput(Unit) {
        detectTapGestures(onPress = {
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                while (true) { shoot(Offset(area.width / 2, area.height / 2)); delay(100) }
            }
            tryAwaitRelease()
            job.cancel()
        })
    }

    Box(Modifier.fillMaxSize()) {
        Camera()
        Canvas(Modifier.fillMaxSize().onSizeChanged { area = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(Unit) { detectTapGestures(onPress = { shoot(it) }) }) {
            val u = this.size.height / 100
            for (m in marks) {
                val c = place(m); val r = radius(m)
                if (bots) {
                    val body = if (m.charge > 0.65f) Color(0xFFFF3355) else listOf(Cyan, Color(0xFFB0424A), Gold)[m.kind]
                    drawRoundRect(Color(0xFF223548), c - Offset(r * 0.75f, r * 0.7f), Size(r * 1.5f, r * 1.5f), CornerRadius(r * 0.3f))
                    drawCircle(body, r * 0.3f, c)
                    drawCircle(Color(0xFF121A24), r * 0.5f, c - Offset(0f, r * 1.25f))
                    drawRect(body, c - Offset(r * 0.35f, r * 1.35f), Size(r * 0.7f, r * 0.18f))
                    if (m.charge > 0.65f) drawCircle(body, r * (3.5f - 2.5f * m.charge), c, style = Stroke(u / 2))
                } else {
                    listOf(1f to Color.White, 0.74f to Cyan, 0.48f to Color.Black, 0.22f to Gold)
                        .forEach { (f, color) -> drawCircle(color, r * f, c) }
                }
                val off = if (c.x < 0) u * 4 else if (c.x > this.size.width) this.size.width - u * 4 else null
                if (off != null) drawCircle(Red, u * 2, Offset(off, center.y))
            }
            drawCircle(Color.White, u * 2, center, style = Stroke(u / 3))
            if (kick.value > 0.1f) drawLine(Gold, center + Offset(7 * u, 13 * u), end, u / 2)
            drawWeapon(u, kick.value, if (reloading) 1f else 0f, !reloading)
        }
        Box(Modifier.fillMaxSize().displayCutoutPadding().padding(16.dp)) {
            Row(Modifier.align(Alignment.TopStart), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Button(back) { Text("X") }
                Text(if (bots) "${stringResource(R.string.wave)} $wave" else "${ceil(left.coerceAtLeast(0f)).toInt()}s", color = Color.White, fontSize = 22.sp)
                if (bots) Button({ base = aim.value }) { Text("◎") }
            }
            Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${stringResource(R.string.score)}: $score", color = Color.White, fontSize = 24.sp)
                Text("🏆 ${stringResource(R.string.record)}: ${max(score, records.best(key))}", color = Gold)
                Text(pop, color = Cyan, fontSize = 20.sp)
            }
            if (bots) HpBar(hp, Modifier.align(Alignment.TopEnd))
            else Text("${if (shots > 0) hits * 100 / shots else 0}%  🔥$streak", Modifier.align(Alignment.TopEnd), color = Color.White)
            Column(Modifier.align(Alignment.BottomEnd), horizontalAlignment = Alignment.End) {
                Text("$ammo / 30", color = if (ammo < 10) Red else Color.White, fontSize = 26.sp)
                Row {
                    Button(::reload) { Text(stringResource(R.string.reload)) }
                    Box(Modifier.size(84.dp).background(Red.copy(alpha = 0.6f)).then(trigger()), Alignment.Center) {
                        Text(stringResource(R.string.fire), color = Color.White)
                    }
                }
            }
            if (leftFire) Box(Modifier.align(Alignment.CenterStart).size(84.dp).background(Red.copy(alpha = 0.5f)).then(trigger()),
                Alignment.Center) { Text(stringResource(R.string.fire), color = Color.White) }
        }
        if (!running) Column(Modifier.fillMaxSize().background(Color(0xDD090D14)), Arrangement.Center, Alignment.CenterHorizontally) {
            Text(stringResource(if (bots) R.string.bots else R.string.practice), color = Cyan, fontSize = 30.sp)
            if (done) {
                Text("${stringResource(R.string.score)}: $score", color = Color.White, fontSize = 36.sp)
                if (score > oldBest) Text(stringResource(R.string.newrec), color = Gold, fontSize = 24.sp)
            }
            Text("🏆 ${stringResource(R.string.record)}: ${records.best(key)}", color = Gold)
            Button({ option = (option + 1) % 3; done = false }) { Text(label) }
            Button({ start() }) { Text(stringResource(if (done) R.string.again else R.string.start)) }
            TextButton(back) { Text(stringResource(R.string.leave)) }
        }
    }
}
