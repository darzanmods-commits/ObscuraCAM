package com.obscurecam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Night = Color(0xFF070A0D)
private val Ice = Color(0xFFF4F8FB)
private val Cyan = Color(0xFF71E4FF)
private val Muted = Color(0xFF9AA8B3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(7, 10, 13)
        window.navigationBarColor = android.graphics.Color.rgb(7, 10, 13)
        setContent { ObscureCAMApp() }
    }
}

private enum class ShootingMode(val label: String) { PHOTO("PHOTO"), VIDEO("VIDEO"), PORTRAIT("BOKEH"), SLOW_MO("SLOW-MO") }
private data class FilterLook(val name: String, val engineValue: Int, val tint: Color)

@Composable
private fun ObscureCAMApp() {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var hasCamera by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var hasAudio by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    var cameraDenied by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("READY TO SEE") }
    var recording by remember { mutableStateOf(false) }
    var flash by remember { mutableIntStateOf(Camera2Engine.FLASH_AUTO) }
    var selectedMode by remember { mutableStateOf(ShootingMode.PHOTO) }
    var selectedFilter by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableStateOf(1f) }
    var exposure by remember { mutableStateOf(0f) }
    var grid by remember { mutableStateOf(true) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var photoCount by remember { mutableIntStateOf(0) }
    var latestPhoto by remember { mutableStateOf<Uri?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        hasCamera = results[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        hasAudio = results[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) cameraDenied = true
    }
    val engine = remember(hasCamera) {
        if (!hasCamera) null else Camera2Engine(
            context,
            onStatus = { status = it },
            onPhotoSaved = { latestPhoto = it; photoCount++ },
            onRecordingChanged = { recording = it },
            onError = { status = it.uppercase() }
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(engine, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    engine?.resume()
                }
                Lifecycle.Event.ON_STOP -> engine?.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); engine?.close() }
    }
    val looks = remember { listOf(
        FilterLook("ORIGINAL", Camera2Engine.EFFECT_ORIGINAL, Color(0xFF536B75)),
        FilterLook("MONO", Camera2Engine.EFFECT_MONO, Color(0xFFBBC1C7)),
        FilterLook("WARM", Camera2Engine.EFFECT_WARM, Color(0xFFD8A273)),
        FilterLook("AQUA", Camera2Engine.EFFECT_AQUA, Color(0xFF55C8D1))
    ) }

    MaterialTheme {
        BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF10181E), Night, Color(0xFF090D11))))) {
            val compact = maxHeight < 740.dp
            Column(
                Modifier.fillMaxSize().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 7.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TopBar(photoCount, status, onGallery = { latestPhoto?.let { openImage(context, it) } }, onSettings = { showSettings = true }, compact = compact)
                CameraViewfinder(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 8.dp),
                    engine = engine, hasCamera = hasCamera, grid = grid,
                    onPermission = {
                        val requested = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT <= 28) requested.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        permissionLauncher.launch(requested.toTypedArray())
                    },
                    onFocus = { x, y, w, h -> engine?.focusAt(x, y, w, h) },
                    onSwitch = { engine?.switchCamera(); haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    onFlash = { flash = (flash + 1) % 3; engine?.setFlash(flash); haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    flash = flash, compact = compact
                )
                if (hasCamera) {
                    GlassSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), radius = 28.dp, alpha = .78f) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            FilterStrip(looks, selectedFilter) { index -> selectedFilter = index; engine?.setEffect(looks[index].engineValue) }
                            Spacer(Modifier.height(if (compact) 8.dp else 11.dp))
                            ZoomRow(zoom) { zoom = it; engine?.setZoom(it) }
                            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                            ModeSelector(selectedMode) { mode ->
                                selectedMode = mode
                                engine?.setPortrait(mode == ShootingMode.PORTRAIT)
                                if (mode == ShootingMode.VIDEO || mode == ShootingMode.SLOW_MO) timerSeconds = 0
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
                            ShutterRow(recording, selectedMode, timerSeconds, latestPhoto,
                                onTimer = { timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 } },
                                onShutter = {
                                    if (selectedMode == ShootingMode.VIDEO || selectedMode == ShootingMode.SLOW_MO) {
                                        if (recording) engine?.stopVideo()
                                        else if (!hasAudio) permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                        else engine?.startVideo(selectedMode == ShootingMode.SLOW_MO)
                                    } else if (countdown == 0) scope.launch {
                                        countdown = timerSeconds
                                        while (countdown > 0) { delay(1000); countdown-- }
                                        engine?.takePhoto()
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                                onGallery = { latestPhoto?.let { openImage(context, it) } }, onMore = { showInfo = true }, compact = compact
                            )
                            if (selectedMode == ShootingMode.PHOTO || selectedMode == ShootingMode.PORTRAIT) {
                                ExposureControl(exposure, { exposure = it; engine?.setExposure((it * 3).toInt()) }, compact)
                            } else {
                                Text(if (selectedMode == ShootingMode.SLOW_MO) "HIGH FRAME RATE · DEVICE DEPENDENT" else "VIDEO · SAVED TO YOUR GALLERY", color = Muted, fontSize = 8.sp, letterSpacing = 1.1.sp, modifier = Modifier.padding(top = 7.dp, bottom = 2.dp))
                            }
                        }
                    }
                    Text("CAPTURED LOCALLY  ·  NEVER UPLOADED", color = Color.White.copy(alpha = .34f), fontSize = 8.sp, letterSpacing = 1.4.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                } else {
                    PermissionCard(cameraDenied, onGrant = {
                        val requested = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT <= 28) requested.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        permissionLauncher.launch(requested.toTypedArray())
                    }, onSettings = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) })
                }
            }
            if (countdown > 0) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(countdown.toString(), color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Light)
            }
        }
    }

    if (showSettings) SettingsDialog(grid, { grid = it }, timerSeconds, { timerSeconds = it }) { showSettings = false }
    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false }, containerColor = Color(0xFF172129),
        title = { Text("ObscureCAM", color = Ice, fontWeight = FontWeight.SemiBold) },
        text = { Text("Camera2 native · Photo and video · Portrait scene support · Live camera effects · Exposure and zoom controls. Files stay on this device.", color = Muted) },
        confirmButton = { TextButton(onClick = { showInfo = false }) { Text("GOT IT", color = Cyan) } }
    )
}

private fun openImage(context: android.content.Context, uri: Uri) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
}

@Composable
private fun TopBar(count: Int, status: String, onGallery: () -> Unit, onSettings: () -> Unit, compact: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.obscurecam_logo), "ObscureCAM aperture logo", Modifier.size(if (compact) 34.dp else 40.dp).clip(CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row { Text("OBSCURE", color = Ice, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp); Text("CAM", color = Cyan, fontSize = 15.sp, fontWeight = FontWeight.Light, letterSpacing = 1.3.sp) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).background(if (status.contains("READY") || status.contains("SAVED")) Cyan else Muted, CircleShape))
                Spacer(Modifier.width(5.dp)); Text(status.take(25), color = Muted, fontSize = 8.sp, letterSpacing = 1.1.sp, maxLines = 1)
            }
        }
        GlassIconButton("▧", if (count > 0) count.toString() else "", onGallery)
        Spacer(Modifier.width(8.dp)); GlassIconButton("⚙", "", onSettings)
    }
}

@Composable
private fun CameraViewfinder(
    modifier: Modifier, engine: Camera2Engine?, hasCamera: Boolean, grid: Boolean,
    onPermission: () -> Unit, onFocus: (Float, Float, Int, Int) -> Unit,
    onSwitch: () -> Unit, onFlash: () -> Unit, flash: Int, compact: Boolean
) {
    var focusX by remember { mutableStateOf<Float?>(null) }
    var focusY by remember { mutableStateOf<Float?>(null) }
    val focusScale by animateFloatAsState(if (focusX != null) 1f else .6f, tween(220), label = "focus-ring")
    BoxWithConstraints(modifier.clip(RoundedCornerShape(32.dp)).background(Color(0xFF0B1116)).border(BorderStroke(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .32f), Color(0xFF80DFF5).copy(alpha = .22f), Color.White.copy(alpha = .06f)))), RoundedCornerShape(32.dp))) {
        if (hasCamera && engine != null) {
            AndroidView(factory = { TextureView(it).also(engine::attach) }, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(32.dp)), update = engine::attach)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .24f), Color.Transparent, Color.Transparent, Color.Black.copy(alpha = .30f)))))
            if (grid) CompositionGrid(Modifier.fillMaxSize().padding(22.dp))
            Box(Modifier.fillMaxSize().pointerInput(engine) {
                detectTapGestures(onTap = { point ->
                    focusX = point.x / size.width; focusY = point.y / size.height
                    onFocus(point.x, point.y, size.width, size.height)
                })
            })
            if (focusX != null && focusY != null) {
                Box(Modifier.align(Alignment.TopStart).padding(start = (focusX!! * (maxWidth - 40.dp).value).dp, top = (focusY!! * (maxHeight - 40.dp).value).dp).size(40.dp).scale(focusScale).border(1.dp, Cyan, RoundedCornerShape(10.dp)))
                LaunchedEffect(focusX, focusY) { delay(1100); focusX = null; focusY = null }
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                GlassSmallPill("◉  LIVE CAMERA", Cyan)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    GlassSmallPill(when (flash) { 0 -> "FLASH OFF"; 1 -> "FLASH AUTO"; else -> "FLASH ON" }, onClick = onFlash)
                    GlassSmallPill("↻", onClick = onSwitch)
                }
            }
            Row(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(Cyan, CircleShape)); Spacer(Modifier.width(6.dp))
                Text("TAP TO FOCUS  ·  PINCH TO ZOOM", color = Color.White.copy(alpha = .72f), fontSize = 8.sp, letterSpacing = 1.1.sp)
            }
            Text("4K", color = Color.White.copy(alpha = .78f), fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF233642), Color(0xFF0A1116), Color(0xFF080B0E)))), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(painterResource(R.drawable.obscurecam_logo), null, Modifier.size(if (compact) 84.dp else 108.dp).clip(CircleShape).alpha(.92f))
                    Spacer(Modifier.height(18.dp)); Text("MAKE ROOM FOR THE MOMENT", color = Ice, fontSize = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.4.sp)
                    Spacer(Modifier.height(7.dp)); Text("Camera access stays on this device.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = onPermission, colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = .13f), contentColor = Ice), shape = CircleShape, border = BorderStroke(1.dp, Color.White.copy(alpha = .25f))) {
                        Text("ENABLE CAMERA  →", fontSize = 10.sp, letterSpacing = 1.sp, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
                    }
                }
            }
        }
        ViewfinderCorners(Modifier.fillMaxSize().padding(10.dp))
    }
}

@Composable
private fun CompositionGrid(modifier: Modifier) {
    Canvas(modifier.alpha(.45f)) {
        for (i in 1..2) {
            val x = size.width * i / 3f; val y = size.height * i / 3f
            drawLine(Color.White.copy(alpha = .38f), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = .38f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx())
        }
    }
}

@Composable
private fun ViewfinderCorners(modifier: Modifier) {
    Canvas(modifier) {
        val color = Color.White.copy(alpha = .55f); val len = 20.dp.toPx(); val stroke = 1.4.dp.toPx()
        val corners = listOf(Triple(0f, 0f, 1f), Triple(size.width, 0f, -1f), Triple(0f, size.height, 1f), Triple(size.width, size.height, -1f))
        corners.forEachIndexed { i, (x, y, dir) ->
            val vert = if (i < 2) 1f else -1f
            drawLine(color, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x + dir * len, y), stroke, cap = StrokeCap.Round)
            drawLine(color, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x, y + vert * len), stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun FilterStrip(looks: List<FilterLook>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        looks.forEachIndexed { index, look ->
            val active = selected == index
            Column(Modifier.weight(1f).clickable { onSelect(index) }, horizontalAlignment = Alignment.CenterHorizontally) {
                val scale by animateFloatAsState(if (active) 1.08f else 1f, tween(220), label = "look-$index")
                Box(Modifier.size(30.dp).scale(scale).clip(CircleShape).background(Brush.linearGradient(listOf(look.tint, look.tint.copy(alpha = .30f)))).border(if (active) 1.5.dp else .7.dp, if (active) Color.White else Color.White.copy(alpha = .28f), CircleShape), contentAlignment = Alignment.Center) {
                    Text(listOf("✦", "◒", "☼", "◌")[index], color = Color.White, fontSize = 15.sp)
                }
                Spacer(Modifier.height(4.dp)); Text(look.name, color = if (active) Ice else Muted, fontSize = 8.sp, letterSpacing = .5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun ZoomRow(zoom: Float, onSelect: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        listOf(1f, 1.5f, 2f, 3f).forEach { value ->
            val active = zoom == value
            Box(Modifier.padding(horizontal = 5.dp).clip(CircleShape).background(if (active) Color.White.copy(alpha = .16f) else Color.Transparent).border(if (active) .7.dp else 0.dp, Color.White.copy(alpha = .32f), CircleShape).clickable { onSelect(value) }.padding(horizontal = 13.dp, vertical = 6.dp)) {
                Text("${value}×", color = if (active) Cyan else Muted, fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun ModeSelector(selected: ShootingMode, onSelect: (ShootingMode) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(Color.Black.copy(alpha = .25f)).padding(3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        ShootingMode.values().forEach { mode ->
            val bg by animateColorAsState(if (selected == mode) Color.White.copy(alpha = .16f) else Color.Transparent, tween(220), label = "mode-${mode.name}")
            Box(Modifier.weight(1f).clip(CircleShape).background(bg).clickable { onSelect(mode) }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(mode.label, color = if (selected == mode) Ice else Muted, fontSize = 9.sp, letterSpacing = .45.sp, fontWeight = if (selected == mode) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun ShutterRow(recording: Boolean, mode: ShootingMode, timer: Int, lastPhoto: Uri?, onTimer: () -> Unit, onShutter: () -> Unit, onGallery: () -> Unit, onMore: () -> Unit, compact: Boolean) {
    val pulse by rememberInfiniteTransition(label = "capture-pulse").animateFloat(1f, 1.08f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { GlassIconButton(if (timer == 0) "◷" else "${timer}s", "", onTimer, 42.dp) }
        Box(Modifier.size(if (compact) 72.dp else 82.dp), contentAlignment = Alignment.Center) {
            if (recording) Canvas(Modifier.fillMaxSize().scale(pulse)) { drawCircle(Color(0xFFFF5364).copy(alpha = .20f), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())) }
            Canvas(Modifier.fillMaxSize()) { drawCircle(Color.White.copy(alpha = .78f), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())) }
            Box(Modifier.size(if (recording) 29.dp else 60.dp).clip(if (recording) RoundedCornerShape(8.dp) else CircleShape).background(if (recording) Color(0xFFFF4058) else Color.White).clickable(onClick = onShutter))
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (lastPhoto != null) LatestPhotoThumb(lastPhoto, onGallery) else GlassIconButton("▣", "", onMore, 42.dp)
        }
    }
    Text(when { recording -> "TAP TO STOP"; mode == ShootingMode.VIDEO || mode == ShootingMode.SLOW_MO -> "TAP TO RECORD"; else -> "TAP TO CAPTURE" }, color = if (recording) Color(0xFFFF7B89) else Muted, fontSize = 8.sp, letterSpacing = 1.35.sp, modifier = Modifier.padding(top = 3.dp))
}

@Composable
private fun LatestPhotoThumb(uri: Uri, onClick: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val sample = if (bounds.outWidth > 0) (bounds.outWidth / 160).coerceAtLeast(1) else 4
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    }
    Box(Modifier.size(42.dp).clip(CircleShape).border(1.dp, Color.White.copy(alpha = .48f), CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Open last photo", modifier = Modifier.fillMaxSize()) } ?: Text("◉", color = Ice, fontSize = 16.sp)
    }
}

@Composable
private fun ExposureControl(value: Float, onChange: (Float) -> Unit, compact: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = if (compact) 4.dp else 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("−", color = Muted, fontSize = 16.sp, modifier = Modifier.clickable { onChange((value - .5f).coerceIn(-2f, 2f)) }.padding(horizontal = 8.dp))
        Text("EV", color = Muted, fontSize = 8.sp, letterSpacing = 1.sp)
        Slider(value, onChange, valueRange = -2f..2f, steps = 7, modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 6.dp), colors = SliderDefaults.colors(thumbColor = Ice, activeTrackColor = Cyan, inactiveTrackColor = Color.White.copy(alpha = .16f)))
        Text(if (value > 0) "+${"%.1f".format(value)}" else "%.1f".format(value), color = Ice, fontSize = 9.sp, modifier = Modifier.width(34.dp))
        Text("+", color = Muted, fontSize = 16.sp, modifier = Modifier.clickable { onChange((value + .5f).coerceIn(-2f, 2f)) }.padding(horizontal = 8.dp))
    }
}

@Composable
private fun GlassSurface(modifier: Modifier = Modifier, radius: Dp = 22.dp, alpha: Float = .65f, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(radius)
    Surface(modifier = modifier, shape = shape, color = Color.Transparent, border = BorderStroke(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .28f), Color.White.copy(alpha = .07f), Color(0xFF92D9EA).copy(alpha = .18f))))) {
        Box(Modifier.background(Brush.linearGradient(listOf(Color.White.copy(alpha = alpha * .15f), Color(0xFF9EDDF0).copy(alpha = .045f), Color.Black.copy(alpha = .10f))))) { content() }
    }
}

@Composable
private fun GlassIconButton(symbol: String, label: String, onClick: () -> Unit, size: Dp = 40.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Brush.linearGradient(listOf(Color.White.copy(alpha = .14f), Color.White.copy(alpha = .035f)))).border(1.dp, Color.White.copy(alpha = .16f), CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(symbol, color = Ice, fontSize = if (symbol.length > 1) 10.sp else 16.sp, lineHeight = 17.sp)
            if (label.isNotEmpty()) Text(label, color = Cyan, fontSize = 7.sp, lineHeight = 8.sp)
        }
    }
}

@Composable
private fun GlassSmallPill(text: String, color: Color = Ice, onClick: (() -> Unit)? = null) {
    val modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .28f)).border(1.dp, Color.White.copy(alpha = .20f), CircleShape).then(if (onClick != null) Modifier.clickable { onClick() } else Modifier).padding(horizontal = 11.dp, vertical = 8.dp)
    Text(text, modifier = modifier, color = color, fontSize = 8.sp, letterSpacing = .8.sp)
}

@Composable
private fun PermissionCard(denied: Boolean, onGrant: () -> Unit, onSettings: () -> Unit) {
    GlassSurface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), radius = 24.dp, alpha = .9f) {
        Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("CAMERA PERMISSION", color = Ice, fontSize = 12.sp, letterSpacing = 1.3.sp, fontWeight = FontWeight.SemiBold)
            Text("Izinkan akses kamera untuk mulai memotret. Semua file tetap di perangkat.", color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = if (denied) onSettings else onGrant, colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = .14f)), shape = CircleShape) { Text(if (denied) "OPEN SETTINGS" else "ALLOW CAMERA", color = Ice, fontSize = 10.sp) }
        }
    }
}

@Composable
private fun SettingsDialog(grid: Boolean, onGrid: (Boolean) -> Unit, timer: Int, onTimer: (Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, containerColor = Color(0xFF131C23),
        title = { Text("Camera controls", color = Ice, fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Row(Modifier.fillMaxWidth().clickable { onGrid(!grid) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Composition grid", color = Ice, fontSize = 13.sp); Text("Rule of thirds guide", color = Muted, fontSize = 10.sp) }
                    GlassSwitch(grid) { onGrid(!grid) }
                }
                Spacer(Modifier.height(14.dp)); Text("PHOTO TIMER", color = Muted, fontSize = 9.sp, letterSpacing = 1.2.sp)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 3, 10).forEach { seconds ->
                        Text(if (seconds == 0) "OFF" else "${seconds}s", color = if (timer == seconds) Cyan else Ice,
                            modifier = Modifier.clip(CircleShape).background(if (timer == seconds) Color.White.copy(alpha = .12f) else Color.Transparent).clickable { onTimer(seconds) }.padding(horizontal = 15.dp, vertical = 9.dp), fontSize = 10.sp)
                    }
                }
                Spacer(Modifier.height(14.dp)); Text("PHOTO AND VIDEO ARE SAVED LOCALLY. CAMERA EFFECTS AND SLOW MOTION VARY BY DEVICE.", color = Muted, fontSize = 9.sp, lineHeight = 14.sp)
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("DONE", color = Cyan, letterSpacing = 1.sp) } }
    )
}

@Composable
private fun GlassSwitch(checked: Boolean, onClick: () -> Unit) {
    Box(Modifier.width(40.dp).height(23.dp).clip(CircleShape).background(if (checked) Color(0xFF4CCEF0) else Color.White.copy(alpha = .17f)).clickable(onClick = onClick).padding(3.dp), contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(17.dp).background(Color.White, CircleShape))
    }
}
