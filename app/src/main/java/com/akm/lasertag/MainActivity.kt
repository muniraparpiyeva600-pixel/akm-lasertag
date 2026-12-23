package com.akm.lasertag

import android.Manifest
import android.media.SoundPool
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlin.math.*
import kotlin.random.Random

val Bg = Color(0xFF2C3033)
val Cyan = Color(0xFF00E5FF)
val Red = Color(0xFFFF3B30)
val Gold = Color(0xFFF5C438)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var playing by remember { mutableStateOf(false) }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { playing = it }
            if (playing) {
                BackHandler { playing = false }
                Game { playing = false }
            } else Column(
                Modifier.fillMaxSize().background(Bg).padding(32.dp),
                Arrangement.Center, Alignment.CenterHorizontally
            ) {
                Text("AKM LaserTag", color = Gold, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(24.dp))
                Button({ ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.play)) }
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.camera), color = Color.White)
            }
        }
    }
}

@Composable
fun Camera() {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val view = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var active = true
        future.addListener({
            if (active) {
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(view.surfaceProvider)
                future.get().unbindAll()
                future.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose { active = false; if (future.isDone) future.get().unbindAll() }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

@Composable
fun Game(exit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pool = remember { SoundPool.Builder().setMaxStreams(8).build() }
    val shot = remember { pool.load(context, R.raw.akm_shot, 1) }
    val empty = remember { pool.load(context, R.raw.akm_empty, 1) }
    val reloadSound = remember { pool.load(context, R.raw.akm_reload, 1) }
    DisposableEffect(Unit) { onDispose { pool.release() } }
    val vibrator = remember { context.getSystemService(Vibrator::class.java) }

    var ammo by remember { mutableIntStateOf(30) }
    var shots by remember { mutableIntStateOf(0) }
    var hits by remember { mutableIntStateOf(0) }
    var reloading by remember { mutableStateOf(false) }
    var time by remember { mutableIntStateOf(900) }
    var last by remember { mutableLongStateOf(0L) }
    var hitFlash by remember { mutableStateOf(false) }
    val kick = remember { Animatable(0f) }
    val ring = remember { Animatable(0f) }
    val tilt by animateFloatAsState(if (reloading) 1f else 0f, label = "tilt")
    val t by rememberInfiniteTransition(label = "target").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "t"
    )
    LaunchedEffect(Unit) { while (time > 0) { delay(1000); time-- } }

    fun shoot() {
        val now = SystemClock.elapsedRealtime()
        if (reloading || time == 0 || now - last < 95) return
        last = now
        if (ammo == 0) { pool.play(empty, 1f, 1f, 1, 0, 1f); return }
        ammo--; shots++
        pool.play(shot, 1f, 1f, 1, 0, 0.96f + Random.nextFloat() * 0.08f)
        vibrator.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        val hit = abs(0.35f * sin(t)) < 0.08f
        if (hit) hits++
        hitFlash = hit
        scope.launch { kick.snapTo(1f); kick.animateTo(0f, tween(95)) }
    }
    fun reload() {
        if (reloading || ammo == 30) return
        reloading = true
        scope.launch {
            pool.play(reloadSound, 1f, 1f, 1, 0, 1f)
            ring.snapTo(0f)
            ring.animateTo(1f, tween(2200, easing = LinearEasing))
            ammo = 30
            reloading = false
        }
    }
    val trigger = Modifier.pointerInput(Unit) {
        detectTapGestures(onPress = {
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { while (true) { shoot(); delay(100) } }
            tryAwaitRelease()
            job.cancel()
        })
    }

    Box(Modifier.fillMaxSize()) {
        Camera()
        Canvas(Modifier.fillMaxSize().then(trigger)) {
            val u = size.width / 100
            val c = center
            val target = Offset(size.width * (0.5f + 0.35f * sin(t)), c.y)
            drawCircle(Red, 8 * u, target, style = Stroke(u))
            drawCircle(Red, 2 * u, target)
            if (hitFlash && kick.value > 0f) for (r in 1..3) drawCircle(Cyan, r * 4 * u, c, style = Stroke(u / 2))
            val gap = (2 + 3 * kick.value) * u
            for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f)))
                drawLine(Color.White, c + d * gap, c + d * (gap + 3 * u), u / 2)
            if (reloading) drawArc(Cyan, -90f, 360 * ring.value, false, c - Offset(9 * u, 9 * u), Size(18 * u, 18 * u), style = Stroke(u))
            if (kick.value > 0.1f) drawLine(Gold, c + Offset(7 * u, 13 * u), c, u / 2)

            translate(8 * u * tilt, 25 * u * tilt + 4 * u * kick.value) {
                rotate(-30f - 25f * tilt, c) {
                    fun part(x: Float, y: Float, w: Float, h: Float, color: Color) =
                        drawRoundRect(color, c + Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(u))
                    val steel = Color(0xFF25282A)
                    val wood = Color(0xFF8B4A22)
                    part(-2f, 16f, 4f, 6f, steel)      // muzzle brake
                    part(-1f, 21f, 2f, 18f, steel)     // barrel
                    part(-1f, 23f, 4f, 2f, steel)      // front sight
                    part(1f, 34f, 3f, 20f, steel)      // gas tube
                    part(-4f, 38f, 8f, 18f, wood)      // handguard
                    for (i in 0..3) part(-4f, 41f + i * 4, 8f, 1f, Color(0xFF5C2E12))
                    part(-5f, 55f, 10f, 30f, steel)    // receiver
                    part(2f, 57f, 2f, 3f, Color.Gray)  // rear sight
                    if (!reloading || ring.value > 0.6f) drawPath(Path().apply {
                        moveTo(c.x - 5 * u, c.y + 59 * u)
                        quadraticTo(c.x - 17 * u, c.y + 58 * u, c.x - 23 * u, c.y + 47 * u)
                        lineTo(c.x - 27 * u, c.y + 53 * u)
                        quadraticTo(c.x - 19 * u, c.y + 70 * u, c.x - 5 * u, c.y + 69 * u)
                        close()
                    }, Color(0xFF3A3D40))
                    part(-13f, 76f, 10f, 6f, wood)     // pistol grip
                    part(-6f, 84f, 12f, 40f, wood)     // stock
                    val skin = Color(0xFFD9A074)
                    drawCircle(skin, 7 * u, c + Offset(-3 * u, 46 * u))
                    drawCircle(skin, 7 * u, c + Offset(-10 * u, 80 * u))
                    if (kick.value > 0.4f) drawPath(Path().apply {
                        val pts = listOf(0f to 2f, 3f to 11f, 9f to 9f, 3f to 17f, -3f to 17f, -9f to 9f, -3f to 11f)
                        pts.forEachIndexed { i, (x, y) ->
                            if (i == 0) moveTo(c.x + x * u, c.y + y * u) else lineTo(c.x + x * u, c.y + y * u)
                        }
                        close()
                    }, Gold)
                }
            }
            if (kick.value > 0f) {
                val p = 1 - kick.value
                drawCircle(Gold, u, c + Offset((20 + 25 * p) * u, (45 - 40 * p * (1 - p)) * u))
            }
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp), Arrangement.SpaceBetween) {
            Text("%02d:%02d".format(time / 60, time % 60), color = Color.White, fontSize = 24.sp)
            Text("${stringResource(R.string.hits)}: $hits/$shots (${if (shots > 0) hits * 100 / shots else 0}%)", color = Cyan)
            Button(exit) { Text("X") }
        }
        Column(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.End) {
            val color = if (ammo == 0) Red else if (ammo < 10) Gold else Color.White
            Text("$ammo / 30", color = color, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Text("|".repeat(ammo), color = color)
            Box(Modifier.background(Red).then(trigger).padding(32.dp, 20.dp)) { Text(stringResource(R.string.fire), color = Color.White) }
        }
        Button(::reload, Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(16.dp)) {
            Text(stringResource(R.string.reload))
        }
    }
}
