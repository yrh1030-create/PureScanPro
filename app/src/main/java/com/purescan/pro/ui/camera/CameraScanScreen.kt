package com.purescan.pro.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaActionSound
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.scanner.AutoCaptureDetector
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.toast
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.Quad
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全自动扫描：纸张对准后自动拍，拍完后台切边拉平，翻页自动拍下一张，全部拍完点一次“完成”。
 * 单张模式（证件 / 发票 / 单张工具）显示取景框，手动按快门，拍完自动裁好返回。
 */
@Composable
fun CameraScanScreen(nav: NavController, vm: CameraViewModel = viewModel()) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) ctx.toast("需要相机权限才能扫描")
    }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(Manifest.permission.CAMERA) }

    val captured by vm.captured.collectAsStateWithLifecycle()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val retake by vm.retakeTarget.collectAsStateWithLifecycle()
    val freshId by vm.fresh.collectAsStateWithLifecycle()
    var review by remember { mutableStateOf<Long?>(null) }
    val autoShoot by vm.autoShoot.collectAsStateWithLifecycle()

    var torch by remember { mutableStateOf(false) }
    var liveQuad by remember { mutableStateOf<Quad?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var hold by remember { mutableStateOf(AutoCaptureDetector.State.SEARCHING) }
    val haptic = LocalHapticFeedback.current
    val shutter = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    DisposableEffect(Unit) { onDispose { shutter.release() } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val paused = remember { AtomicBoolean(false) }

    val frameQuad: Quad? = remember(vm.frameAspect) {
        if (vm.frameAspect > 0f) {
            val fw = 0.86f
            val fh = (fw * 0.75f / vm.frameAspect).coerceAtMost(0.9f)
            Quad.rect((1 - fw) / 2f, (1 - fh) / 2f, (1 + fw) / 2f, (1 + fh) / 2f)
        } else null
    }

    val previewView = remember {
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val ratio43 = remember {
        ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            // 取景时一直在自动对焦，按下就拍；“画质优先”模式会再对焦、测光一轮，要多等一秒左右
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(95)
            // 1200 万像素足够（成品最长边 2800），再大只会更慢
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(android.util.Size(4096, 3072), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                    )
                    .build()
            )
            .build()
    }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(android.util.Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
    }

    // 正在曝光或处理时不分析画面，避免重复触发
    LaunchedEffect(capturing, working, review) { paused.set(capturing || working || review != null) }
    // 成品处理好后多留几秒让人看清，然后收成左下角的小图
    val freshPage = pages.firstOrNull { it.id == freshId }
    LaunchedEffect(freshId, freshPage?.isProcessing) {
        if (freshPage != null && !freshPage.isProcessing && !freshPage.pendingInit) {
            delay(6000)
            vm.fresh.compareAndSet(freshId, null)
        }
    }
    // 看过大图全删光了，自动回到取景
    LaunchedEffect(pages.isEmpty()) { if (pages.isEmpty()) review = null }
    val markCurrent = remember { AtomicBoolean(false) }
    val forget = remember { AtomicBoolean(false) }
    LaunchedEffect(torch, camera) { camera?.cameraControl?.enableTorch(torch) }
    LaunchedEffect(flash) { if (flash) { delay(120); flash = false } }

    fun finishBatch() {
        if (working) return
        working = true
        scope.launch {
            // 刚按下快门的那一页可能还没存完，等它存好再结束，避免丢页
            withTimeoutOrNull(10_000) { snapshotFlow { capturing }.first { !it } }
            val id = vm.finish()
            if (id > 0 && vm.argDocId <= 0) {
                nav.navigate(Routes.done(id)) { popUpTo(Routes.CAMERA) { inclusive = true } }
            } else {
                nav.popBackStack()
            }
        }
    }

    BackHandler(enabled = !vm.single && review == null && (captured > 0 || capturing)) { finishBatch() }

    fun finishSingle(file: File) {
        working = true
        scope.launch {
            try {
                val path = vm.cropSingle(file, frameQuad)
                nav.previousBackStackEntry?.savedStateHandle?.set(Routes.CAMERA_RESULT, path)
                nav.popBackStack()
            } catch (e: Exception) {
                working = false
                ctx.toast("处理失败：${e.message}")
            }
        }
    }

    fun capture(auto: Boolean) {
        if (capturing || working || camera == null) return
        capturing = true
        paused.set(true)
        flash = true
        shutter.play(MediaActionSound.SHUTTER_CLICK)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val hint = liveQuad
        if (!auto) markCurrent.set(true)
        val file = vm.newRawFile()
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    capturing = false
                    when {
                        vm.single -> finishSingle(file)
                        else -> {
                            vm.addCapture(file, hint)
                            if (vm.retakeOnly) finishBatch()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    forget.set(true)
                    ctx.toast("拍照失败，请再试一次")
                }
            }
        )
    }

    val fire by rememberUpdatedState { capture(true) }
    val shootEnabled by rememberUpdatedState(autoShoot && !vm.single)

    DisposableEffect(granted, lifecycleOwner) {
        if (!granted) return@DisposableEffect onDispose { }
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(ctx)
        val detector = AutoCaptureDetector()
        var last = 0L
        analysis.setAnalyzer(executor) { proxy ->
            try {
                val now = SystemClock.uptimeMillis()
                if (!paused.get() && now - last > 180) {
                    last = now
                    val bmp = proxy.toBitmap()
                    val rotated = BitmapUtils.rotateAndRecycle(bmp, proxy.imageInfo.rotationDegrees)
                    val q = DocumentEdgeDetector.detect(rotated)
                    liveQuad = q
                    if (forget.getAndSet(false)) detector.forgetLastShot()
                    if (markCurrent.getAndSet(false)) {
                        if (q != null) detector.markCaptured(rotated, q)
                    } else if (shootEnabled) {
                        val st = detector.feed(rotated, q)
                        hold = st
                        if (st == AutoCaptureDetector.State.FIRE) main.execute { fire() }
                    }
                    rotated.recycle()
                }
            } catch (_: Throwable) {
            } finally {
                proxy.close()
            }
        }
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().setResolutionSelector(ratio43).build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                provider.unbindAll()
                camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis)
            } catch (e: Exception) {
                ctx.toast("相机启动失败：${e.message}")
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            analysis.clearAnalyzer()
            executor.shutdown()
            try {
                future.get().unbindAll()
            } catch (_: Exception) {
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (granted) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            // 实时四角 / 取景框叠加层
            Canvas(Modifier.fillMaxSize()) {
                val imgAspect = if (size.height >= size.width) 3f / 4f else 4f / 3f
                val dw: Float
                val dh: Float
                if (size.width / size.height > imgAspect) {
                    dh = size.height; dw = dh * imgAspect
                } else {
                    dw = size.width; dh = dw / imgAspect
                }
                val left = (size.width - dw) / 2f
                val top = (size.height - dh) / 2f
                fun map(x: Float, y: Float) = Offset(left + x * dw, top + y * dh)
                frameQuad?.let { f ->
                    val r = Rect(map(f.tl.x, f.tl.y), map(f.br.x, f.br.y))
                    val mask = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addRoundRect(androidx.compose.ui.geometry.RoundRect(r, androidx.compose.ui.geometry.CornerRadius(24f)))
                    }
                    drawPath(mask, Color.Black.copy(alpha = 0.45f))
                    drawRoundRect(Color.White, topLeft = r.topLeft, size = r.size, cornerRadius = androidx.compose.ui.geometry.CornerRadius(24f), style = Stroke(3.dp.toPx()))
                }
                liveQuad?.let { q ->
                    val pts = q.points.map { map(it.x, it.y) }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1..3) lineTo(pts[i].x, pts[i].y)
                        close()
                    }
                    drawPath(path, Color(0x3300E676))
                    drawPath(path, Color(0xFF00E676), style = Stroke(3.dp.toPx()))
                }
            }
        } else {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相机权限", color = Color.White)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text("允许使用相机") }
            }
        }
        if (flash) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.6f)))

        // 顶部栏
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (!vm.single && (captured > 0 || capturing)) finishBatch() else nav.popBackStack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { torch = !torch }) {
                Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, "补光灯", tint = Color.White)
            }
        }
        if (frameQuad != null) {
            Text(
                "把证件放进框里，再按快门",
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 72.dp)
            )
        }

        // 底部栏
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(Modifier.size(78.dp, 88.dp), contentAlignment = Alignment.BottomStart) {
                val last = pages.lastOrNull()
                if (!vm.single && last != null && freshPage == null) {
                    PageImage(
                        last.imagePath, last.rotationDegrees,
                        Modifier
                            .size(60.dp, 80.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White)
                            .clickable { review = last.id },
                        sizePx = 240
                    )
                    Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape, modifier = Modifier.align(Alignment.TopEnd)) {
                        Text("${pages.size}", color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                }
            }
            // 快门
            Box(
                Modifier
                    .size(76.dp)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(8.dp)
                    .clip(CircleShape)
                    .background(if (capturing) Color.Gray else Color.White)
                    .clickable(enabled = granted && !capturing && !working) { capture(false) }
            )
            Box(Modifier.size(width = 78.dp, height = 52.dp), contentAlignment = Alignment.Center) {
                if (!vm.single && !vm.retakeOnly) {
                    Button(onClick = { finishBatch() }, enabled = captured > 0 && !working, contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxSize()) { Text("拍完了", style = MaterialTheme.typography.titleSmall) }
                }
            }
        }
        val retakeNo = retake?.let { id -> pages.indexOfFirst { it.id == id } + 1 }?.takeIf { it > 0 }
        val tip = when {
            working -> "正在处理…"
            capturing -> "正在拍，请保持不动"
            retakeNo != null -> "正在重拍第 $retakeNo 页，对准后按快门"
            vm.single -> null
            autoShoot && hold == AutoCaptureDetector.State.SAME_PAGE -> "拍好了，请翻到下一页"
            autoShoot && hold == AutoCaptureDetector.State.HOLD -> "对准了，别动"
            autoShoot -> "把纸放进画面，会自动拍"
            pages.isEmpty() -> "对准后按快门；摊开的书会自动分成两页"
            else -> null
        }
        if (tip != null && granted) {
            Surface(
                color = Color.Black.copy(alpha = 0.6f), shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(tip, color = Color.White, style = MaterialTheme.typography.titleSmall)
                    if (retakeNo != null && !vm.retakeOnly && !capturing) {
                        Text(
                            "取消", color = Color(0xFF7FE3BE), style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier
                                .clickable { vm.retakeTarget.value = null }
                                .padding(start = 14.dp)
                        )
                    }
                }
            }
        }

        // 刚拍的成品
        if (!vm.single && freshPage != null && review == null) {
            FreshCard(
                page = freshPage,
                number = pages.indexOf(freshPage) + 1,
                split = pages.any { it.splitOf == freshPage.id },
                onOpen = { review = freshPage.id },
                onRetake = { vm.retakeTarget.value = freshPage.id; vm.fresh.value = null },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, bottom = 124.dp)
            )
        }
        review?.let { id ->
            if (pages.isNotEmpty()) PageReview(
                pages, id,
                onRetake = { vm.retakeTarget.value = it; vm.fresh.value = null; review = null },
                onDelete = { vm.deletePage(it) },
                onSplit = { vm.splitPage(it) },
                onJoin = { vm.joinPages(it) },
                onClose = { review = null }
            )
        }
    }
}
