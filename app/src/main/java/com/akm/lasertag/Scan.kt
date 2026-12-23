package com.akm.lasertag

import android.graphics.*
import android.hardware.display.DisplayManager
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.*
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import androidx.compose.ui.graphics.Color as C

class Person(val box: RectF, val conf: Float, val torso: FloatArray, val legs: FloatArray,
             val aspect: Float, val colors: List<String>, val thumb: Bitmap)

private fun histogram(b: Bitmap, r: RectF, n: Int, values: Int): FloatArray {
    val h = FloatArray(n); val hsv = FloatArray(3); var total = 0
    val hues = (n - 4) / values
    for (i in 0 until 24) for (j in 0 until 24) {
        val x = (r.left + r.width() * i / 24).toInt().coerceIn(0, b.width - 1)
        val y = (r.top + r.height() * j / 24).toInt().coerceIn(0, b.height - 1)
        android.graphics.Color.colorToHSV(b.getPixel(x, y), hsv)
        val bin = if (hsv[1] < 0.2f || hsv[2] < 0.15f) (hsv[2] * 3.99f).toInt()
            else 4 + (hsv[0] / 360.1f * hues).toInt() * values + (hsv[2] * values * 0.999f).toInt()
        h[bin]++; total++
    }
    return FloatArray(n) { h[it] / total }
}

private fun dominant(b: Bitmap, r: RectF): List<String> {
    val pixels = (0 until 400).map {
        b.getPixel((r.left + r.width() * (it % 20) / 20).toInt().coerceIn(0, b.width - 1),
            (r.top + r.height() * (it / 20) / 20).toInt().coerceIn(0, b.height - 1))
    }
    return pixels.groupBy { it and 0xC0C0C0 }.values.sortedByDescending { it.size }.take(3)
        .map { "#%06X".format((it[0] and 0xFFFFFF)) }
}

private fun person(pose: Pose, b: Bitmap): Person? {
    val marks = listOf(PoseLandmark.LEFT_SHOULDER, PoseLandmark.RIGHT_SHOULDER, PoseLandmark.LEFT_HIP,
        PoseLandmark.RIGHT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.RIGHT_KNEE).map { pose.getPoseLandmark(it) ?: return null }
    val conf = marks.map { it.inFrameLikelihood }.average().toFloat()
    if (conf < 0.6f) return null
    fun area(from: Int): RectF {
        val p = marks.subList(from, from + 4).map { it.position }
        val r = RectF(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })
        if (r.width() < r.height() * 0.3f) r.inset(-r.height() * 0.15f, 0f)
        return r
    }
    val torso = area(0); val legs = area(2)
    val box = RectF(torso).apply { union(legs); inset(-width() * 0.2f, -height() * 0.2f); intersect(0f, 0f, b.width.toFloat(), b.height.toFloat()) }
    if (box.width() < 8 || box.height() < 8) return null
    val crop = Bitmap.createBitmap(b, box.left.toInt(), box.top.toInt(), box.width().toInt(), box.height().toInt())
    return Person(RectF(box.left / b.width, box.top / b.height, box.right / b.width, box.bottom / b.height), conf,
        histogram(b, torso, 64, 3), histogram(b, legs, 48, 2), box.height() / box.width(),
        dominant(b, torso), Bitmap.createScaledBitmap(crop, 64, 96, true))
}

@Composable
fun VisionCamera(front: Boolean, onFrame: (Person?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onFrame)
    val view = remember { PreviewView(context) }
    DisposableEffect(front, owner) {
        val executor = Executors.newSingleThreadExecutor()
        val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE).build())
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) {
                val r = view.display?.rotation ?: return
                preview.targetRotation = r; analysis.targetRotation = r
            }
        }
        displays.registerDisplayListener(listener, null)
        analysis.setAnalyzer(executor) { proxy ->
            proxy.use {
                val result = runCatching {
                    val raw = it.toBitmap()
                    val m = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
                    val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                    person(Tasks.await(detector.process(InputImage.fromBitmap(upright, 0))), upright)
                }.getOrNull()
                view.post { latest(result) }
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        var active = true
        future.addListener({
            if (active) {
                preview.setSurfaceProvider(view.surfaceProvider)
                listener.onDisplayChanged(0)
                future.get().unbindAll()
                runCatching {
                    future.get().bindToLifecycle(owner,
                        if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            active = false
            displays.unregisterDisplayListener(listener)
            analysis.clearAnalyzer()
            if (future.isDone) future.get().unbindAll()
            executor.execute { detector.close() }
            executor.shutdown()
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

private fun average(list: List<FloatArray>) = FloatArray(list[0].size) { i -> list.map { it[i] }.average().toFloat() }

@Composable
fun Scanner(name: String, done: (PlayerVisualProfile?) -> Unit, type: String, by: String, id: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val frames = remember { mutableStateListOf<Person>() }
    var recording by remember { mutableStateOf(false) }
    var timer by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(0) }
    var front by remember { mutableStateOf(false) }
    var conf by remember { mutableFloatStateOf(0f) }
    var last by remember { mutableLongStateOf(0L) }
    val more = stringResource(R.string.more)
    val laser by rememberInfiniteTransition(label = "l").animateFloat(0f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "y")
    fun finish() {
        recording = false
        if (frames.size < 9) { frames.clear(); Toast.makeText(context, more, Toast.LENGTH_SHORT).show() }
    }
    BackHandler { done(null) }
    Box(Modifier.fillMaxSize()) {
        VisionCamera(front) { p ->
            conf = p?.conf ?: 0f
            val now = System.currentTimeMillis()
            if (recording && p != null && frames.size < 9 && now - last >= 400) { frames.add(p); last = now }
        }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width * 0.25f; val h = size.height * 0.88f
            val x = (size.width - w) / 2; val y = (size.height - h) / 2
            drawRect(C(0xFF00E5FF), androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Size(w, h),
                style = androidx.compose.ui.graphics.drawscope.Stroke(4f))
            if (recording) drawLine(C.Red, androidx.compose.ui.geometry.Offset(x, y + h * laser),
                androidx.compose.ui.geometry.Offset(x + w, y + h * laser), 8f)
        }
        Column(Modifier.align(Alignment.TopStart).displayCutoutPadding().padding(16.dp).width(180.dp)) {
            Button({ done(null) }) { Text("←") }
            Text("$name\n${frames.size} / 9", color = C.White, fontSize = 20.sp)
            Text(stringResource(R.string.hold), color = C.White)
        }
        if (recording) Text(stringResource(R.string.scanning, conf), Modifier.align(Alignment.BottomCenter).padding(8.dp), color = C.Cyan)
        if (count > 0) Text("$count", Modifier.align(Alignment.Center), color = C.Yellow, fontSize = 96.sp)
        Column(Modifier.align(Alignment.CenterEnd).displayCutoutPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Button({ front = !front }) { Text("⟲") }
            Button({ timer = !timer }) { Text(stringResource(R.string.timer) + if (timer) " ✓" else "") }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.size(88.dp).border(5.dp, C.White, CircleShape).padding(10.dp)
                .background(if (recording) C.Gray else C.Red, CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        if (timer) {
                            if (count == 0 && !recording) scope.launch {
                                frames.clear()
                                for (i in 3 downTo 1) { count = i; delay(1000) }
                                count = 0; recording = true
                                withTimeoutOrNull(6000) { while (frames.size < 9) delay(100) }
                                finish()
                            }
                        } else {
                            frames.clear(); recording = true
                            tryAwaitRelease()
                            finish()
                        }
                    })
                })
        }
        if (frames.size == 9) Row(Modifier.fillMaxSize().background(C(0xEE2C3033)).padding(16.dp),
            Arrangement.Center, Alignment.CenterVertically) {
            Column { frames.chunked(3).forEach { row -> Row {
                row.forEach { Image(it.thumb.asImageBitmap(), null, Modifier.size(70.dp, 105.dp).padding(2.dp)) }
            } } }
            Spacer(Modifier.width(32.dp))
            Column {
                Button({ frames.clear() }) { Text(stringResource(R.string.rescan)) }
                Button({
                    val best = frames.maxBy { it.conf }
                    val jpg = ByteArrayOutputStream().also { best.thumb.compress(Bitmap.CompressFormat.JPEG, 65, it) }
                    done(PlayerVisualProfile(id ?: UUID.randomUUID().toString(), name, type, by, System.currentTimeMillis(),
                        average(frames.map { it.torso }), average(frames.map { it.legs }),
                        frames.map { it.aspect }.average().toFloat(), best.colors,
                        Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP)))
                    Toast.makeText(context, "✓ $name", Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
fun ProfileCard(p: PlayerVisualProfile) {
    val image = remember(p) { Base64.decode(p.avatarBase64, Base64.NO_WRAP).let { BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(image, null, Modifier.size(48.dp, 72.dp))
        Text("  ${p.nickname}  ", color = C.White)
        p.dominantColorsHex.forEach { Box(Modifier.padding(2.dp).size(16.dp).background(C(android.graphics.Color.parseColor(it)), CircleShape)) }
    }
}

@Composable
fun Profiles(repo: ProfileRepository, nick: String, back: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    var scan by remember { mutableStateOf<Triple<String, String, String?>?>(null) }
    var enemy by remember { mutableStateOf("") }
    val me = nick.ifBlank { "Player" }
    scan?.let { (name, type, id) ->
        Scanner(name, { p ->
            if (p != null) { if (type == "SELF") repo.saveSelfProfile(p) else repo.saveEnemyProfile(p); version++ }
            scan = null
        }, type, me, id)
        return
    }
    BackHandler(onBack = back)
    val self = remember(version) { repo.getSelfProfile() }
    val enemies = remember(version) { repo.getEnemyProfiles() }
    Row(Modifier.fillMaxSize().background(C(0xFF2C3033)).displayCutoutPadding().padding(16.dp), Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Button(back) { Text("←") }
            if (self == null) Text(stringResource(R.string.not_scanned), color = C.Gray) else ProfileCard(self)
            Button({ scan = Triple(me, "SELF", null) }) { Text(stringResource(R.string.scan_me)) }
            if (self != null) TextButton({ repo.clearSelfProfile(); version++ }) { Text(stringResource(R.string.delete)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            OutlinedTextField(enemy, { enemy = it.take(16) }, label = { Text(stringResource(R.string.nick)) }, singleLine = true)
            Button({ scan = Triple(enemy, "ENEMY", null); enemy = "" }, enabled = enemy.isNotBlank()) { Text(stringResource(R.string.add)) }
            enemies.forEach { p ->
                ProfileCard(p)
                Row {
                    TextButton({ scan = Triple(p.nickname, "ENEMY", p.id) }) { Text(stringResource(R.string.rescan)) }
                    TextButton({ repo.deleteEnemyProfile(p.id); version++ }) { Text(stringResource(R.string.delete)) }
                }
            }
        }
    }
}
