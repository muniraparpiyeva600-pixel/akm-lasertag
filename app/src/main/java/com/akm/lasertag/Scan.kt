package com.akm.lasertag

import android.graphics.*
import android.hardware.display.DisplayManager
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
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
             val aspect: Float, val colors: List<String>, val head: RectF) { var tier = "POSE" }

var diag by mutableStateOf("")
var frameRatio = 16f / 9f

private fun pixels(b: Bitmap, r: RectF): List<Int> = (0 until 576).map {
    b.getPixel((r.left + r.width() * (it % 24) / 24).toInt().coerceIn(0, b.width - 1),
        (r.top + r.height() * (it / 24) / 24).toInt().coerceIn(0, b.height - 1))
}

private fun histogram(px: List<Int>): FloatArray {
    val h = FloatArray(28); val hsv = FloatArray(3)
    for (p in px) {
        android.graphics.Color.colorToHSV(p, hsv)
        val (hue, s, v) = Triple(hsv[0], hsv[1], hsv[2])
        val bin = if (s < 0.2f || v < 0.18f) { if (v < 0.22f) 0 else if (v < 0.45f) 1 else if (v < 0.75f) 2 else 3 }
            else 4 + ((hue + 15f) % 360f / 30f).toInt().coerceAtMost(11) * 2 + if (s > 0.52f) 1 else 0
        h[bin] += 1f / px.size
    }
    return h
}

private fun dominant(px: List<Int>) = px.groupBy { it and 0xC0C0C0 }.values.sortedByDescending { it.size }.take(2)
    .map { g -> "#%06X".format(g[g.size / 2] and 0xFFFFFF) }

private fun person(pose: Pose, b: Bitmap): Person? {
    fun at(type: Int, min: Float) = pose.getPoseLandmark(type)?.takeIf { it.inFrameLikelihood >= min }
    val ls = at(PoseLandmark.LEFT_SHOULDER, 0.6f) ?: return null
    val rs = at(PoseLandmark.RIGHT_SHOULDER, 0.6f) ?: return null
    val lh = at(PoseLandmark.LEFT_HIP, 0.5f) ?: return null
    val rh = at(PoseLandmark.RIGHT_HIP, 0.5f) ?: return null
    val sy = (ls.position.y + rs.position.y) / 2
    val hy = (lh.position.y + rh.position.y) / 2
    val th = hy - sy
    if (th < 12) return null
    val cx = (ls.position.x + rs.position.x + lh.position.x + rh.position.x) / 4
    val span = kotlin.math.abs(ls.position.x - rs.position.x)
    val half = maxOf(span * 0.325f, th * 0.12f)
    val torso = pixels(b, RectF(cx - half, sy + th * 0.1f, cx + half, hy - th * 0.06f))
    var bottom = hy
    val legs = listOf(lh to PoseLandmark.LEFT_KNEE, rh to PoseLandmark.RIGHT_KNEE).flatMap { (hip, type) ->
        val knee = at(type, 0.5f)
        if (knee == null || knee.position.y > b.height || knee.position.y - hy < 12) emptyList() else {
            bottom = maxOf(bottom, knee.position.y)
            val x = (hip.position.x + knee.position.x) / 2
            val w = th * 0.1f
            pixels(b, RectF(x - w, hy + (knee.position.y - hy) * 0.08f, x + w, knee.position.y))
        }
    }
    val side = maxOf(span / 2, th * 0.3f) + b.width * 0.06f
    val box = RectF((cx - side) / b.width, (sy - th * 0.1f) / b.height, (cx + side) / b.width, (bottom + th * 0.1f) / b.height)
    val conf = listOf(ls, rs, lh, rh).map { it.inFrameLikelihood }.average().toFloat()
    val sw = maxOf(span, th * 0.45f)
    val sx = (ls.position.x + rs.position.x) / 2
    val head = RectF((sx - sw * 0.39f) / b.width, (sy - sw * 0.76f) / b.height, (sx + sw * 0.39f) / b.width, (sy + sw * 0.06f) / b.height)
    return Person(box, conf, histogram(torso), if (legs.isEmpty()) FloatArray(0) else histogram(legs),
        box.height() / box.width(), dominant(torso) + if (legs.isEmpty()) emptyList() else dominant(legs), head)
}

@Composable
fun VisionCamera(front: Boolean, zoom: Float = 1f, onFrame: (Person?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onFrame)
    val view = remember { PreviewView(context) }
    var camera by remember { mutableStateOf<androidx.camera.core.Camera?>(null) }
    LaunchedEffect(camera, zoom) {
        camera?.let { it.cameraControl.setZoomRatio(zoom.coerceAtMost(it.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f)) }
    }
    DisposableEffect(front, owner) {
        val executor = Executors.newSingleThreadExecutor()
        val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE).build())
        val preview = Preview.Builder().build()
        val single = PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build())
        val analysis = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(android.util.Size(1280, 720),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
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
                    val start = System.currentTimeMillis()
                    var found = person(Tasks.await(detector.process(InputImage.fromBitmap(upright, 0))), upright)
                    if (found?.aimed() != true)
                        found = zoomed(upright, single, 0.5f) ?: zoomed(upright, single, 0.3f) ?: found
                    frameRatio = upright.width.toFloat() / upright.height
                    val info = "${upright.width}x${upright.height}  ${System.currentTimeMillis() - start} ms  ${found?.tier ?: "NONE"}"
                    view.post { diag = info }
                    found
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
                    camera = future.get().bindToLifecycle(owner,
                        if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            active = false
            displays.unregisterDisplayListener(listener)
            analysis.clearAnalyzer()
            if (future.isDone) future.get().unbindAll()
            executor.execute { detector.close(); single.close() }
            executor.shutdown()
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

fun Person.aimed() = box.contains(0.5f, 0.5f) || head.contains(0.5f, 0.5f)

private fun zoomed(full: Bitmap, detector: PoseDetector, part: Float): Person? {
    val h = (full.height * part).toInt(); val w = (h * 0.75f).toInt()
    val x = (full.width - w) / 2; val y = (full.height - h) / 2
    val big = Bitmap.createScaledBitmap(Bitmap.createBitmap(full, x, y, w, h), 480, 640, true)
    val found = person(Tasks.await(detector.process(InputImage.fromBitmap(big, 0))), big) ?: return null
    for (r in listOf(found.box, found.head)) r.set((x + r.left * w) / full.width, (y + r.top * h) / full.height,
        (x + r.right * w) / full.width, (y + r.bottom * h) / full.height)
    found.tier = "ZOOM"
    return found
}

private fun average(list: List<FloatArray>) = if (list.isEmpty()) FloatArray(0) else FloatArray(list[0].size) { i -> list.map { it[i] }.average().toFloat() }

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
        if (frames.size < 4) { frames.clear(); Toast.makeText(context, more, Toast.LENGTH_SHORT).show() }
    }
    BackHandler { done(null) }
    Box(Modifier.fillMaxSize()) {
        VisionCamera(front) { p ->
            conf = p?.conf ?: 0f
            val now = System.currentTimeMillis()
            if (recording && p != null && frames.size < 8 && now - last >= 500) { frames.add(p); last = now }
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
            Text("$name\n${frames.size} / 8", color = C.White, fontSize = 20.sp)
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
                                withTimeoutOrNull(6000) { while (frames.size < 8) delay(100) }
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
        if (!recording && frames.size >= 4) Column(Modifier.fillMaxSize().background(C(0xEE2C3033)),
            Arrangement.Center, Alignment.CenterHorizontally) {
            val best = frames.maxBy { it.conf + if (it.legs.isEmpty()) 0f else 1f }
            Swatches(best.colors)
            Row {
                Button({ frames.clear() }) { Text(stringResource(R.string.rescan)) }
                Spacer(Modifier.width(16.dp))
                Button({
                    done(PlayerVisualProfile(id ?: UUID.randomUUID().toString(), name, type, by, System.currentTimeMillis(),
                        average(frames.map { it.torso }), average(frames.map { it.legs }.filter { it.isNotEmpty() }),
                        frames.map { it.aspect }.average().toFloat(), best.colors,
                        listOf(0, frames.size / 2, frames.size - 1).map { frames[it].torso }))
                }) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
fun Swatches(colors: List<String>) = Row(Modifier.padding(8.dp)) {
    colors.forEach { Box(Modifier.padding(3.dp).size(28.dp).background(C(android.graphics.Color.parseColor(it)), CircleShape)) }
}

@Composable
fun Profiles(repo: ProfileRepository, nick: String, back: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    val me = nick.ifBlank { "Player" }
    if (scanning) {
        Scanner(me, { p -> if (p != null) { repo.saveSelfProfile(p); version++ }; scanning = false }, "SELF", me, null)
        return
    }
    BackHandler(onBack = back)
    val self = remember(version) { repo.getSelfProfile() }
    Column(Modifier.fillMaxSize().background(C(0xFF090D14)), Arrangement.Center, Alignment.CenterHorizontally) {
        if (self == null) Text(stringResource(R.string.not_scanned), color = C.Gray) else Swatches(self.dominantColorsHex)
        Button({ scanning = true }) { Text(stringResource(R.string.scan_me)) }
        TextButton(back) { Text("←") }
    }
}
