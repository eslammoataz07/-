package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.data.model.ProductEntity
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pure, testable data holder for barcode scan debounce and lookup state.
 */
data class BarcodeScanState(
    val lastScannedCode: String = "",
    val lastScanTimestamp: Long = 0L
)

/**
 * Result of pure barcode processing (`processBarcode`).
 */
data class BarcodeProcessResult(
    val accepted: Boolean,
    val cleanedCode: String = "",
    val updatedState: BarcodeScanState,
    val matchedProduct: ProductEntity? = null,
    val feedbackMessage: Pair<Boolean, String>? = null
)

/**
 * Pure, unit-testable function implementing the exact barcode lookup and debounce rules:
 * - Trims whitespace and ignores blank strings.
 * - 1200ms debounce for the same barcode (case-insensitive).
 * - 600ms debounce for a different barcode.
 * - Case-insensitive matching against `product.barcode` or `product.sku`.
 */
fun processBarcode(
    code: String,
    nowMs: Long,
    currentState: BarcodeScanState,
    products: List<ProductEntity>,
    onProductFound: ((ProductEntity) -> Unit)? = null,
    onBarcodeScanned: (String) -> Unit = {}
): BarcodeProcessResult {
    val cleaned = code.trim()
    if (cleaned.isBlank()) {
        return BarcodeProcessResult(
            accepted = false,
            cleanedCode = "",
            updatedState = currentState
        )
    }

    val hasPriorScan = currentState.lastScanTimestamp > 0L || currentState.lastScannedCode.isNotEmpty()
    if (hasPriorScan) {
        // 1200ms debounce for same barcode, 600ms for different barcode
        if (cleaned.equals(currentState.lastScannedCode, ignoreCase = true) &&
            (nowMs - currentState.lastScanTimestamp) < 1200L
        ) {
            return BarcodeProcessResult(
                accepted = false,
                cleanedCode = cleaned,
                updatedState = currentState
            )
        }
        if ((nowMs - currentState.lastScanTimestamp) < 600L) {
            return BarcodeProcessResult(
                accepted = false,
                cleanedCode = cleaned,
                updatedState = currentState
            )
        }
    }

    val nextState = BarcodeScanState(
        lastScannedCode = cleaned,
        lastScanTimestamp = nowMs
    )

    // Find product matching either barcode or SKU (case-insensitive)
    val matchingProduct = products.find {
        it.barcode.equals(cleaned, ignoreCase = true) || it.sku.equals(cleaned, ignoreCase = true)
    }

    val feedback = if (matchingProduct != null) {
        if (onProductFound != null) {
            onProductFound(matchingProduct)
        } else {
            onBarcodeScanned(cleaned)
        }
        Pair(true, "✓ تم مسح: ${matchingProduct.name}")
    } else {
        onBarcodeScanned(cleaned)
        Pair(false, "❌ لا يوجد منتج بهذا الباركود ($cleaned)")
    }

    return BarcodeProcessResult(
        accepted = true,
        cleanedCode = cleaned,
        updatedState = nextState,
        matchedProduct = matchingProduct,
        feedbackMessage = feedback
    )
}

/**
 * High-performance, robust Barcode Scanner Dialog using CameraX and Google ML Kit.
 */
@Composable
fun BarcodeScannerDialog(
    products: List<ProductEntity>,
    onProductFound: ((ProductEntity) -> Unit)? = null,
    onBarcodeScanned: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scanFeedback = com.example.util.scan.rememberScanFeedback()

    // Keep updated references so analyzer closures never read stale state
    val currentProducts by rememberUpdatedState(products)
    val currentOnProductFound by rememberUpdatedState(onProductFound)
    val currentOnBarcodeScanned by rememberUpdatedState(onBarcodeScanned)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    var permissionDeniedPermanently by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasCameraPermission = isGranted
        if (!isGranted) {
            permissionDeniedPermanently = true
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var manualCodeInput by remember { mutableStateOf("") }
    var scanFeedbackMessage by remember { mutableStateOf<Pair<Boolean, String>?>(null) } // isSuccess to message
    var torchEnabled by remember { mutableStateOf(false) }
    var cameraRestartTrigger by remember { mutableIntStateOf(0) }

    // Debounce tracker to prevent multiple rapid reads of the exact same barcode
    var lastScannedCode by remember { mutableStateOf("") }
    var lastScanTimestamp by remember { mutableLongStateOf(0L) }

    fun handleBarcode(code: String) {
        val result = processBarcode(
            code = code,
            nowMs = System.currentTimeMillis(),
            currentState = BarcodeScanState(
                lastScannedCode = lastScannedCode,
                lastScanTimestamp = lastScanTimestamp
            ),
            products = currentProducts,
            onProductFound = currentOnProductFound,
            onBarcodeScanned = currentOnBarcodeScanned
        )
        if (!result.accepted) return

        lastScannedCode = result.updatedState.lastScannedCode
        lastScanTimestamp = result.updatedState.lastScanTimestamp
        scanFeedbackMessage = result.feedbackMessage

        // Audio and haptic feedback controlled by PosPrefs
        val isSuccess = result.matchedProduct != null || currentOnProductFound == null
        if (isSuccess) {
            scanFeedback.onScanSuccess(haptic)
        } else {
            scanFeedback.onScanError(haptic)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.88f)
                .testTag("barcode_scanner_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.QrCodeScanner,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "قارئ الباركود الذكي",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "وجّه الكاميرا نحو الباركود (EAN, UPC, Code 128, QR)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_scanner_button")) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Camera or Permission Denied View
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    if (hasCameraPermission) {
                        key(cameraRestartTrigger) {
                            RealCameraPreview(
                                torchEnabled = torchEnabled,
                                onBarcodeDetected = { code ->
                                    handleBarcode(code)
                                },
                                onError = {
                                    // Opportunity to restart camera if needed
                                }
                            )
                        }

                        // Scanner Overlay Target Frame
                        ScannerOverlay()

                        // Flashlight Toggle Button
                        IconButton(
                            onClick = { torchEnabled = !torchEnabled },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        ) {
                            Icon(
                                if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                contentDescription = "فلاش",
                                tint = if (torchEnabled) Color.Yellow else Color.White
                            )
                        }
                    } else {
                        // Permission Request / Denied State
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Default.CameraAlt,
                                contentDescription = null,
                                tint = Color.LightGray,
                                modifier = Modifier.size(54.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "إذن استخدام الكاميرا مطلوب",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "يحتاج التطبيق إلى الوصول للكاميرا لمسح باركود الأصناف والمنتجات آلياً.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.LightGray,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.testTag("request_camera_permission_button")
                                ) {
                                    Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("منح الإذن")
                                }

                                if (permissionDeniedPermanently) {
                                    OutlinedButton(
                                        onClick = {
                                            try {
                                                val intent = Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", context.packageName, null)
                                                )
                                                context.startActivity(intent)
                                            } catch (e: Exception) {
                                                Log.e("BarcodeScannerDialog", "Failed to launch application settings: ${e.message}", e)
                                                android.widget.Toast.makeText(context, "تعذر فتح شاشة إعدادات التطبيق", android.widget.Toast.LENGTH_SHORT).show()
                                                scanFeedbackMessage = Pair(false, "تعذر فتح شاشة إعدادات التطبيق")
                                            }
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                                    ) {
                                        Text("إعدادات التطبيق")
                                    }
                                }
                            }
                        }
                    }

                    // Temporary Feedback Toast
                    androidx.compose.animation.AnimatedVisibility(
                        visible = scanFeedbackMessage != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 52.dp)
                    ) {
                        scanFeedbackMessage?.let { (isSuccess, text) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSuccess) Color(0xFF2E7D32).copy(alpha = 0.94f) else Color(0xFFC62828).copy(alpha = 0.94f),
                                modifier = Modifier.padding(horizontal = 16.dp)
                            ) {
                                Text(
                                    text = text,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Manual Input Fallback Section
                Text(
                    text = "أو أدخل رقم الباركود / الكود يدوياً:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualCodeInput,
                        onValueChange = { manualCodeInput = it },
                        placeholder = { Text("مثال: 6223001234567") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_barcode_input"),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (manualCodeInput.isNotBlank()) {
                                    handleBarcode(manualCodeInput)
                                    manualCodeInput = ""
                                }
                            }
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (manualCodeInput.isNotBlank()) {
                                handleBarcode(manualCodeInput)
                                manualCodeInput = ""
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(56.dp)
                            .testTag("confirm_manual_barcode_button")
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("بحث")
                    }
                }
            }
        }
    }
}

/**
 * CameraX Live Preview with ML Kit Barcode Analyzer.
 * - Uses 1920x1080 ResolutionSelector with FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER and 16:9 Preview.
 * - Enables continuous auto-focus + tap-to-focus via FocusMeteringAction and 1x / 2x / 3x zoom controls.
 * - Enables all barcode formats (FORMAT_ALL_FORMATS).
 * - Updates targetRotation dynamically on device rotation / orientation changes.
 * - Uses rememberUpdatedState to avoid stale lambdas in analyzer.
 * - Displays live diagnostic frame count, 3s no-frame warning, and last ML Kit error.
 */
@Composable
fun RealCameraPreview(
    torchEnabled: Boolean,
    onBarcodeDetected: (String) -> Unit,
    onError: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    val currentOnBarcodeDetected by rememberUpdatedState(onBarcodeDetected)
    val currentOnError by rememberUpdatedState(onError)

    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var barcodeScannerRef by remember { mutableStateOf<BarcodeScanner?>(null) }
    var previewUseCaseRef by remember { mutableStateOf<Preview?>(null) }
    var imageAnalysisUseCaseRef by remember { mutableStateOf<ImageAnalysis?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    // Zoom state from cameraInfo.zoomState
    var currentZoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(3f) }

    // Diagnostic telemetry state
    var analyzedFramesCount by remember { mutableIntStateOf(0) }
    var noFramesTimeoutReached by remember { mutableStateOf(false) }
    var lastAnalysisError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(analyzedFramesCount) {
        if (analyzedFramesCount == 0) {
            kotlinx.coroutines.delay(3000L)
            if (analyzedFramesCount == 0) {
                noFramesTimeoutReached = true
            }
        } else {
            noFramesTimeoutReached = false
        }
    }

    LaunchedEffect(torchEnabled, cameraControl) {
        cameraControl?.enableTorch(torchEnabled)
    }

    // Update targetRotation when orientation changes in configuration
    LaunchedEffect(configuration.orientation) {
        val rot = previewViewRef?.display?.rotation ?: Surface.ROTATION_0
        previewUseCaseRef?.targetRotation = rot
        imageAnalysisUseCaseRef?.targetRotation = rot
    }

    // Also listen for 180-degree or arbitrary display rotations via DisplayManager
    DisposableEffect(context) {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                val view = previewViewRef ?: return
                val viewDisplay = view.display ?: return
                if (viewDisplay.displayId == displayId) {
                    val rot = viewDisplay.rotation
                    previewUseCaseRef?.targetRotation = rot
                    imageAnalysisUseCaseRef?.targetRotation = rot
                }
            }
        }
        displayManager?.registerDisplayListener(displayListener, null)
        onDispose {
            displayManager?.unregisterDisplayListener(displayListener)
        }
    }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            try {
                cameraControl?.enableTorch(false)
                cameraProviderRef?.unbindAll()
                barcodeScannerRef?.close()
            } catch (e: Exception) {
                Log.w("BarcodeScannerDialog", "Error releasing camera resources: ${e.message}", e)
            }
            cameraExecutor.shutdown()
        }
    }

    if (cameraError != null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF9800), modifier = Modifier.size(40.dp))
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = cameraError ?: "تعذر فتح الكاميرا على هذا الجهاز",
                color = Color.White,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "يمكنك استخدام حقل الإدخال اليدوي بالأسفل للبحث عن الباركود مباشرة.",
                color = Color.LightGray,
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
        }
    } else {
        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        // TextureView compatible mode is essential for smooth rendering inside Compose Dialogs
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE

                        // Tap-to-focus using FocusMeteringAction via previewView.meteringPointFactory
                        setOnTouchListener { v, event ->
                            if (event.action == MotionEvent.ACTION_UP) {
                                v.performClick()
                                val ctrl = cameraControl
                                if (ctrl != null && width > 0 && height > 0) {
                                    try {
                                        val point = meteringPointFactory.createPoint(event.x, event.y)
                                        val action = FocusMeteringAction.Builder(
                                            point,
                                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                        )
                                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                            .build()
                                        ctrl.startFocusAndMetering(action)
                                    } catch (e: Exception) {
                                        Log.w("BarcodeScannerDialog", "Tap focus metering failed: ${e.message}", e)
                                    }
                                }
                            }
                            true
                        }
                    }
                    previewViewRef = previewView

                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        try {
                            val cameraProvider = cameraProviderFuture.get()
                            cameraProviderRef = cameraProvider

                            val initialRotation = previewView.display?.rotation ?: Surface.ROTATION_0

                            // Preview with 16:9 aspect ratio matching analysis
                            val previewResolutionSelector = ResolutionSelector.Builder()
                                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                                .build()

                            val preview = Preview.Builder()
                                .setResolutionSelector(previewResolutionSelector)
                                .setTargetRotation(initialRotation)
                                .build()
                                .also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                            previewUseCaseRef = preview

                            // Barcode options supporting ALL formats (including ITF-14, Codabar, Code 93, DataMatrix, EAN-13, etc.)
                            val options = BarcodeScannerOptions.Builder()
                                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                                .build()
                            val barcodeScanner = BarcodeScanning.getClient(options)
                            barcodeScannerRef = barcodeScanner

                            // ImageAnalysis requesting 1920x1080 (16:9) with FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            val analysisResolutionSelector = ResolutionSelector.Builder()
                                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        Size(1920, 1080),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                    )
                                )
                                .build()

                            val imageAnalysis = ImageAnalysis.Builder()
                                .setResolutionSelector(analysisResolutionSelector)
                                .setTargetRotation(initialRotation)
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            imageAnalysisUseCaseRef = imageAnalysis

                            imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                processImageProxy(
                                    imageProxy = imageProxy,
                                    barcodeScanner = barcodeScanner,
                                    onFrameReceived = {
                                        mainExecutor.execute {
                                            analyzedFramesCount++
                                        }
                                    },
                                    onSuccess = { scannedString ->
                                        mainExecutor.execute {
                                            currentOnBarcodeDetected(scannedString)
                                        }
                                    },
                                    onFailure = { errMsg ->
                                        mainExecutor.execute {
                                            lastAnalysisError = errMsg
                                        }
                                    }
                                )
                            }

                            // Select available camera (back camera preferred, front camera fallback)
                            val cameraSelector = when {
                                cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                                cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                                else -> CameraSelector.DEFAULT_BACK_CAMERA
                            }

                            cameraProvider.unbindAll()
                            val camera = cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                cameraSelector,
                                preview,
                                imageAnalysis
                            )
                            cameraControl = camera.cameraControl

                            // Observe cameraInfo.zoomState to respect min/max zoom ratios
                            camera.cameraInfo.zoomState.observe(lifecycleOwner) { zoomState ->
                                if (zoomState != null) {
                                    currentZoomRatio = zoomState.zoomRatio
                                    minZoomRatio = zoomState.minZoomRatio
                                    maxZoomRatio = zoomState.maxZoomRatio
                                }
                            }

                            // Trigger initial center focus metering with auto-cancel so continuous AF stays active
                            previewView.post {
                                try {
                                    if (previewView.width > 0 && previewView.height > 0) {
                                        val centerPoint = previewView.meteringPointFactory.createPoint(
                                            previewView.width / 2f,
                                            previewView.height / 2f
                                        )
                                        val action = FocusMeteringAction.Builder(
                                            centerPoint,
                                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                        )
                                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                            .build()
                                        camera.cameraControl.startFocusAndMetering(action)
                                    }
                                } catch (e: Exception) {
                                    Log.w("BarcodeScannerDialog", "Initial continuous focus trigger failed: ${e.message}", e)
                                }
                            }
                        } catch (e: Exception) {
                            Log.w("BarcodeScannerDialog", "Failed to start camera: ${e.message}", e)
                            val msg = "تعذر تشغيل الكاميرا: ${e.localizedMessage ?: "خطأ غير معروف"}"
                            cameraError = msg
                            currentOnError?.invoke(msg)
                        }
                    }, mainExecutor)

                    previewView
                },
                modifier = Modifier.fillMaxSize()
            )

            // Diagnostic status line (top-start)
            val diagnosticText = buildString {
                if (analyzedFramesCount > 0) {
                    append("الكاميرا شغالة، جاري البحث... (إطارات: $analyzedFramesCount)")
                } else if (noFramesTimeoutReached) {
                    append("الكاميرا لا تُرسل صوراً للتحليل")
                } else {
                    append("جاري تهيئة الكاميرا...")
                }
                if (!lastAnalysisError.isNullOrBlank()) {
                    append(" | خطأ: $lastAnalysisError")
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .testTag("scanner_diagnostic_status")
            ) {
                Text(
                    text = diagnosticText,
                    color = if (noFramesTimeoutReached && analyzedFramesCount == 0) Color(0xFFFFB74D) else Color.White,
                    fontSize = 11.sp
                )
            }

            // Zoom ratio buttons (1x / 2x / 3x) respecting cameraInfo.zoomState
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(1f to "1×", 2f to "2×", 3f to "3×").forEach { (targetZoom, label) ->
                    val isSupported = targetZoom <= maxZoomRatio + 0.01f && targetZoom >= minZoomRatio - 0.01f
                    val isSelected = kotlin.math.abs(currentZoomRatio - targetZoom) < 0.25f
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isSelected -> MaterialTheme.colorScheme.primary
                                    isSupported -> Color.White.copy(alpha = 0.2f)
                                    else -> Color.White.copy(alpha = 0.08f)
                                }
                            )
                            .clickable(enabled = isSupported) {
                                val clamped = targetZoom.coerceIn(minZoomRatio, maxZoomRatio)
                                cameraControl?.setZoomRatio(clamped)
                            }
                            .testTag("zoom_button_${targetZoom.toInt()}x"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (isSupported) Color.White else Color.Gray,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
private fun processImageProxy(
    imageProxy: ImageProxy,
    barcodeScanner: BarcodeScanner,
    onFrameReceived: () -> Unit,
    onSuccess: (String) -> Unit,
    onFailure: (String) -> Unit
) {
    val mediaImage = imageProxy.image
    if (mediaImage != null) {
        onFrameReceived()
        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        barcodeScanner.process(image)
            .addOnSuccessListener { barcodes ->
                for (barcode in barcodes) {
                    val raw = barcode.rawValue
                    if (!raw.isNullOrBlank()) {
                        onSuccess(raw)
                        break
                    }
                }
            }
            .addOnFailureListener { e ->
                Log.w("BarcodeScannerDialog", "ML Kit frame barcode analysis failed: ${e.message}", e)
                onFailure(e.localizedMessage ?: e.message ?: "فشل تحليل الإطار")
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    } else {
        imageProxy.close()
    }
}

/**
 * Visual Targeting Frame / Reticle for barcode scanning alignment.
 */
@Composable
private fun ScannerOverlay() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 260.dp, height = 180.dp)
                .border(2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
        ) {
            // Visual scan line in middle
            HorizontalDivider(
                color = Color.Red.copy(alpha = 0.75f),
                thickness = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center)
            )
        }
    }
}
