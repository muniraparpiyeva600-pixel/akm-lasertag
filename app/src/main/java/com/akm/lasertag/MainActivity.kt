package com.akm.lasertag

import android.Manifest
import android.media.SoundPool
import android.os.*
import android.view.WindowManager
import androidx.core.view.*
import androidx.compose.foundation.shape.CircleShape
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
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val prefs = getSharedPreferences("akm", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Cyan)) {
                var playing by remember { mutableStateOf(false) }
                var nick by remember { mutableStateOf(prefs.getString("nick", "") ?: "") }
                var leftFire by remember { mutableStateOf(prefs.getBoolean("leftFire", true)) }
                val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { playing = it }
                var scans by remember { mutableStateOf(false) }
                val repo = remember { ProfileRepository(this) }
                val askScan = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scans = it }
                var online by remember { mutableStateOf<Boolean?>(null) }
                var wantHost by remember { mutableStateOf(false) }
                val askOnline = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) online = wantHost }
                val mode = online
                if (mode != null) Multiplayer(mode, repo, nick, leftFire) { online = null }
                else if (scans) Profiles(repo, nick) { scans = false }
                else if (playing) {
                    BackHandler { playing = false }
                    Game(nick, leftFire, remember { repo.all() }) { playing = false }
                } else Row(
                    Modifier.fillMaxSize().background(Bg).displayCutoutPadding().padding(24.dp),
                    Arrangement.spacedBy(24.dp), Alignment.CenterVertically
                ) {
                    Text("AKM\nLaserTag", Modifier.weight(1f), color = Gold, fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        OutlinedTextField(nick, { nick = it.take(16); prefs.edit().putString("nick", nick).apply() },
                            label = { Text(stringResource(R.string.nick)) }, singleLine = true)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(leftFire, { leftFire = it; prefs.edit().putBoolean("leftFire", it).apply() })
                            Text("  " + stringResource(R.string.left_fire), color = Color.White)
                        }
                        Button({ ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.play)) }
                        Row {
                            Button({ wantHost = true; askOnline.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.create)) }
                            Spacer(Modifier.width(8.dp))
                            Button({ wantHost = false; askOnline.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.join)) }
                        }
                        Button({ askScan.launch(Manifest.permission.CAMERA) }) {
                            Text(stringResource(R.string.scans) + if (repo.getSelfProfile() != null) " ✓" else "")
                        }
                        Text(stringResource(R.string.camera), color = Color.Gray)
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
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
fun Game(nick: String, leftFire: Boolean, profiles: List<PlayerVisualProfile>, session: Session? = null, exit: () -> Unit) {
    var scanMode by remember { mutableStateOf(session != null) }
    var person by remember { mutableStateOf<Person?>(null) }
    var tag by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val burst = remember { Animatable(1f) }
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

    LaunchedEffect(session?.over) { if (session?.over == true) session.report(shots) }

    fun shoot() {
        val now = SystemClock.elapsedRealtime()
        if (reloading || (session == null && time == 0) || now - last < 95) return
        if (session != null && !session.canFire()) return
        last = now
        if (ammo == 0) { pool.play(empty, 1f, 1f, 1, 0, 1f); return }
        ammo--; shots++
        pool.play(shot, 1f, 1f, 1, 0, 0.96f + Random.nextFloat() * 0.08f)
        vibrator.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        val match = person?.takeIf { scanMode && it.box.contains(0.5f, 0.5f) }?.let { PlayerMatcher.best(session?.targets() ?: profiles, it) }
        match?.let { session?.hit(it.first) }
        val hit = if (scanMode) match != null else abs(0.35f * sin(t)) < 0.08f
        if (hit) scope.launch {
            tag = match?.let { it.first.nickname to (it.second * 100).toInt() }
            burst.snapTo(0f); burst.animateTo(1f, tween(500)); tag = null
        }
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
        VisionCamera(false) { person = it }
        Canvas(Modifier.fillMaxSize().then(trigger)) {
            val u = size.height / 100
            val c = center
            val target = Offset(size.width * (0.5f + 0.35f * sin(t)), c.y)
            if (!scanMode) { drawCircle(Red, 8 * u, target, style = Stroke(u)); drawCircle(Red, 2 * u, target) }
            val b = burst.value
            if (b < 1f) {
                for (r in 1..3) drawCircle(Cyan.copy(alpha = 1 - b), (r * 3 + b * 15) * u, c, style = Stroke(u / 2))
                for (i in 0 until 12) drawCircle(Cyan.copy(alpha = 1 - b), u, c + Offset(cos(i * 0.52f), sin(i * 0.52f)) * (b * 30 * u))
            }
            val gap = (2 + 3 * kick.value) * u
            for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f)))
                drawLine(Color.White, c + d * gap, c + d * (gap + 3 * u), u / 2)
            if (reloading) drawArc(Cyan, -90f, 360 * ring.value, false, c - Offset(9 * u, 9 * u), Size(18 * u, 18 * u), style = Stroke(u))
            if (kick.value > 0.1f) drawLine(Gold, c + Offset(7 * u, 13 * u), c, u / 2)

            translate(8 * u * tilt, 25 * u * tilt + 4 * u * kick.value) {
                rotate(-55f + 20f * tilt, c) {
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
        Box(Modifier.fillMaxSize().displayCutoutPadding().padding(16.dp)) {
            Row(Modifier.align(Alignment.TopStart), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Button(exit) { Text("X") }
                Text("%02d:%02d  %s".format((session?.seconds ?: time) / 60, (session?.seconds ?: time) % 60, nick), color = Color.White, fontSize = 20.sp)
            }
            Text("${stringResource(R.string.hits)}: $hits/$shots (${if (shots > 0) hits * 100 / shots else 0}%)",
                Modifier.align(Alignment.TopEnd), color = Cyan)
            Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                if (session == null && profiles.isNotEmpty()) Button({ scanMode = !scanMode }) {
                    Text(stringResource(if (scanMode) R.string.match else R.string.targets))
                }
                tag?.let { Text(stringResource(R.string.tagged, it.first, it.second), color = Gold, fontSize = 20.sp) }
            }
            person?.takeIf { scanMode && it.box.contains(0.5f, 0.5f) }?.let { x ->
                val pool = session?.targets() ?: profiles
                val lock = PlayerMatcher.best(pool, x)
                val label = if (lock != null) "◇ ${lock.first.nickname} ${(lock.second * 100).toInt()}%"
                    else if (session == null) pool.firstOrNull()?.let { "${(PlayerMatcher.score(it, x) * 100).toInt()}%" } else null
                label?.let { Text(it, Modifier.align(Alignment.Center).padding(top = 90.dp), color = Cyan) }
            }
            val color = if (ammo == 0) Red else if (ammo < 10) Gold else Color.White
            Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$ammo / 30", color = color, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("|".repeat(ammo), color = color)
            }
            val fireLook = Modifier.size(96.dp).background(Red.copy(alpha = 0.55f), CircleShape).then(trigger)
            if (leftFire) Box(fireLook.align(Alignment.CenterStart), Alignment.Center) {
                Text(stringResource(R.string.fire), color = Color.White)
            }
            Row(Modifier.align(Alignment.BottomEnd), Arrangement.spacedBy(16.dp), Alignment.Bottom) {
                Button(::reload) { Text(stringResource(R.string.reload)) }
                Box(fireLook, Alignment.Center) { Text(stringResource(R.string.fire), color = Color.White) }
            }
        }
    }
}
