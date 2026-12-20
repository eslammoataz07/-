package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaKind
import com.example.data.model.MediaOwnerType
import com.example.data.model.UserEntity
import com.example.ui.MainViewModel
import com.example.util.ShareHelper
import com.example.util.media.MediaPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * شارة مشبك ورق صغيرة تعرض عدد المستندات المرفقة بفاتورة الشراء.
 */
@Composable
fun PurchaseDocCountBadge(
    count: Int,
    modifier: Modifier = Modifier
) {
    if (count <= 0) return
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.testTag("purchase_doc_count_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(
                imageVector = Icons.Default.AttachFile,
                contentDescription = "عدد المستندات المرفقة",
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

/**
 * قسم مستندات فاتورة المورد (صور متعددة + PDF متعدد الصفحات):
 * - يفتح ملفات PDF داخلياً عبر `PdfRenderer` بدون تشغيل تطبيقات خارجية افتراضياً.
 * - مشاركة المستند محمية بتحذير «مستند مالي حساس».
 * - لا يطلب أذونات تخزين عريضة (Photo Picker + SAF OpenDocument + FileProvider TakePicture فقط).
 */
@Composable
fun PurchaseDocsSection(
    purchaseId: String,
    viewModel: MainViewModel,
    currentUser: UserEntity?,
    mediaEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val maxDocs = remember { viewModel.mediaPrefs.maxPurchaseDocs }
    val docsFlow = remember(purchaseId) { viewModel.mediaRepository.observePurchaseDocs(purchaseId) }
    val docs by docsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var isBusy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var cameraTempFile by remember { mutableStateOf<File?>(null) }
    var askNextCameraPage by remember { mutableStateOf(false) }
    var viewingImageIndex by remember { mutableStateOf<Int?>(null) }
    var viewingPdfAsset by remember { mutableStateOf<MediaAssetEntity?>(null) }
    var pendingDeleteAsset by remember { mutableStateOf<MediaAssetEntity?>(null) }

    val imageAssets = remember(docs) { docs.filter { it.kind == MediaKind.IMAGE.name } }

    lateinit var launchCamera: () -> Unit

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = cameraTempFile
        cameraTempFile = null
        if (!success || file == null || !file.exists()) {
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            isBusy = true
            errorMsg = null
            try {
                viewModel.mediaRepository.addPurchaseImageFromFile(
                    purchaseId = purchaseId,
                    file = file,
                    displayName = "invoice_${System.currentTimeMillis()}.jpg",
                    currentUser = currentUser
                )
                if (docs.size + 1 < maxDocs) {
                    askNextCameraPage = true
                }
            } catch (e: Exception) {
                errorMsg = e.message ?: "تعذر حفظ صفحة المستند"
            } finally {
                file.delete()
                isBusy = false
            }
        }
    }

    launchCamera = {
        runCatching {
            val dir = File(context.cacheDir, "camera_media").apply { mkdirs() }
            val tmp = File(dir, "purchase_${System.currentTimeMillis()}.jpg")
            cameraTempFile = tmp
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", tmp)
            cameraLauncher.launch(uri)
        }.onFailure { e ->
            errorMsg = e.message ?: "تعذر فتح الكاميرا"
        }
    }

    val multiPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = max(2, maxDocs))
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            errorMsg = null
            var added = 0
            try {
                for (uri in uris) {
                    if (docs.size + added >= maxDocs) break
                    viewModel.mediaRepository.addPurchaseImageFromUri(
                        context = context,
                        purchaseId = purchaseId,
                        uri = uri,
                        displayName = "invoice_photo_${System.currentTimeMillis()}.jpg",
                        currentUser = currentUser
                    )
                    added++
                }
            } catch (e: Exception) {
                errorMsg = e.message ?: "تعذر إضافة بعض الصور"
            } finally {
                isBusy = false
            }
        }
    }

    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            errorMsg = null
            try {
                viewModel.mediaRepository.addPurchasePdfFromUri(
                    context = context,
                    purchaseId = purchaseId,
                    uri = uri,
                    displayName = "supplier_invoice.pdf",
                    currentUser = currentUser
                )
            } catch (e: Exception) {
                errorMsg = e.message ?: "تعذر إرفاق ملف PDF"
            } finally {
                isBusy = false
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag("purchase_docs_section")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AttachFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "مستندات فاتورة المورد (${docs.size}/$maxDocs)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }

            if (!mediaEnabled) {
                Text(
                    text = "ميزة الوسائط غير مفعّلة. فعّلها من الإعدادات ← الوسائط لإضافة مستندات جديدة.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (docs.size < maxDocs) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { launchCamera() },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("purchase_docs_camera_btn")
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تصوير", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = {
                            multiPhotoLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("purchase_docs_gallery_btn")
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("صور", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { pdfLauncher.launch(arrayOf("application/pdf")) },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("purchase_docs_pdf_btn")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("PDF", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (!errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (docs.isEmpty()) {
                Text(
                    text = "لا توجد مستندات مرفقة بعد.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(docs, key = { _, it -> it.id }) { index, asset ->
                        val isPdf = asset.kind == MediaKind.PDF.name
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier
                                .width(92.dp)
                                .clickable {
                                    if (isPdf) {
                                        viewingPdfAsset = asset
                                    } else {
                                        val imgIdx = imageAssets.indexOfFirst { it.id == asset.id }
                                        if (imgIdx >= 0) viewingImageIndex = imgIdx
                                    }
                                }
                                .testTag("purchase_doc_item_${asset.id}")
                        ) {
                            Column(
                                modifier = Modifier.padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val thumbFile = viewModel.mediaStorage.thumbFileOrNull(asset.thumbHash)
                                    if (thumbFile != null) {
                                        MediaLocalThumbBox(
                                            thumbHash = asset.thumbHash,
                                            storage = viewModel.mediaStorage,
                                            contentDescriptionText = asset.displayName,
                                            size = 72.dp,
                                            fallback = {
                                                Icon(
                                                    imageVector = if (isPdf) Icons.Default.PictureAsPdf else Icons.Default.PhotoLibrary,
                                                    contentDescription = asset.displayName,
                                                    tint = if (isPdf) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (isPdf) Icons.Default.PictureAsPdf else Icons.Default.PhotoLibrary,
                                            contentDescription = asset.displayName,
                                            tint = if (isPdf) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (isPdf) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.error,
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(3.dp)
                                        ) {
                                            Text(
                                                text = "${asset.pageCount}ص",
                                                color = Color.White,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = if (isPdf) "PDF (${asset.pageCount})" else "صفحة ${index + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                scope.launch {
                                                    val ids = docs.map { it.id }.toMutableList()
                                                    val moved = ids.removeAt(index)
                                                    ids.add(index - 1, moved)
                                                    runCatching {
                                                        viewModel.mediaRepository.reorderOwnerAssets(
                                                            MediaOwnerType.PURCHASE.name,
                                                            purchaseId,
                                                            ids,
                                                            currentUser
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        enabled = index > 0 && !isBusy,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "تحريك يميناً", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteAsset = asset },
                                        enabled = !isBusy,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "حذف المستند",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (askNextCameraPage) {
        AlertDialog(
            onDismissRequest = { askNextCameraPage = false },
            title = { Text("تم حفظ الصفحة", fontWeight = FontWeight.Bold) },
            text = { Text("هل تريد تصوير صفحة أخرى من نفس فاتورة المورد؟") },
            confirmButton = {
                Button(onClick = {
                    askNextCameraPage = false
                    launchCamera()
                }) {
                    Text("إضافة صفحة أخرى")
                }
            },
            dismissButton = {
                TextButton(onClick = { askNextCameraPage = false }) {
                    Text("إنهاء")
                }
            }
        )
    }

    pendingDeleteAsset?.let { asset ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAsset = null },
            title = { Text("حذف المستند؟", fontWeight = FontWeight.Bold) },
            text = { Text("سيتم حذف «${asset.displayName.ifBlank { "المستند" }}» من فاتورة الشراء.") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteAsset = null
                        scope.launch {
                            isBusy = true
                            runCatching {
                                viewModel.mediaRepository.deletePurchaseDoc(asset.id, currentUser)
                            }.onFailure { e -> errorMsg = e.message }
                            isBusy = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("حذف") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAsset = null }) { Text("إلغاء") }
            }
        )
    }

    viewingImageIndex?.let { startIndex ->
        if (imageAssets.isNotEmpty()) {
            MediaImagesViewerDialog(
                title = "صور مستندات فاتورة الشراء",
                assets = imageAssets,
                initialPage = startIndex,
                storage = viewModel.mediaStorage,
                onDismiss = { viewingImageIndex = null }
            )
        }
    }

    viewingPdfAsset?.let { pdfAsset ->
        InAppPdfViewerDialog(
            asset = pdfAsset,
            storage = viewModel.mediaStorage,
            onDismiss = { viewingPdfAsset = null }
        )
    }
}

/**
 * عارض PDF داخلي يعتمد على `PdfRenderer` بدون تشغيل أي تطبيق خارجي افتراضياً.
 * يوفّر مشاركة اختيارية خلف تحذير صريح «مستند مالي حساس».
 */
@Composable
fun InAppPdfViewerDialog(
    asset: MediaAssetEntity,
    storage: com.example.util.media.MediaStorage,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val pdfFile = remember(asset.contentHash) { storage.fullFileOrNull(asset.contentHash) }
    var pageIndex by remember { mutableIntStateOf(0) }
    var totalPages by remember { mutableIntStateOf(asset.pageCount.coerceAtLeast(1)) }
    var pageBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var renderError by remember { mutableStateOf<String?>(null) }
    var showSensitiveShareWarning by remember { mutableStateOf(false) }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(pdfFile, pageIndex) {
        if (pdfFile == null || !pdfFile.exists()) {
            renderError = "ملف PDF غير مخزّن على هذا الجهاز بعد."
            pageBitmap = null
            return@LaunchedEffect
        }
        renderError = null
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val count = renderer.pageCount.coerceAtLeast(1)
                        val idx = pageIndex.coerceIn(0, count - 1)
                        renderer.openPage(idx).use { page ->
                            val targetW = 1200
                            val ratio = targetW.toFloat() / page.width.coerceAtLeast(1).toFloat()
                            val targetH = (page.height * ratio).toInt().coerceIn(200, 2400)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(AndroidColor.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            count to bmp
                        }
                    }
                }
            }
        }
        rendered.onSuccess { (count, bmp) ->
            totalPages = count
            pageBitmap?.recycle()
            pageBitmap = bmp
            scale = 1f
            offset = Offset.Zero
        }.onFailure { e ->
            renderError = e.message ?: "تعذر عرض ملف PDF"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pageBitmap?.recycle()
            pageBitmap = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize().testTag("in_app_pdf_viewer")
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق عارض PDF")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = asset.displayName.ifBlank { "مستند فاتورة مورد" },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "صفحة ${pageIndex + 1} من $totalPages",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (pdfFile != null) {
                        IconButton(
                            onClick = { showSensitiveShareWarning = true },
                            modifier = Modifier.testTag("pdf_viewer_share_btn")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "مشاركة المستند")
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                scale = if (scale > 1.2f) 1f else 2.2f
                                if (scale == 1f) offset = Offset.Zero
                            })
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                offset = if (nextScale > 1f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = pageBitmap
                    when {
                        renderError != null -> Text(renderError!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                        bmp != null -> Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "صفحة ${pageIndex + 1} من ملف PDF",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                }
                        )
                        else -> CircularProgressIndicator()
                    }
                }

                if (totalPages > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { if (pageIndex > 0) pageIndex-- },
                            enabled = pageIndex > 0,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("السابقة")
                        }
                        Text("${pageIndex + 1} / $totalPages", fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            onClick = { if (pageIndex < totalPages - 1) pageIndex++ },
                            enabled = pageIndex < totalPages - 1,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("التالية")
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                        }
                    }
                }
            }
        }
    }

    if (showSensitiveShareWarning && pdfFile != null) {
        AlertDialog(
            onDismissRequest = { showSensitiveShareWarning = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("مستند مالي حساس", fontWeight = FontWeight.Bold) },
            text = { Text("تحتوي فاتورة المورد على أسعار شراء وبيانات مالية حساسة. هل أنت متأكد من رغبتك في مشاركتها خارج التطبيق؟") },
            confirmButton = {
                Button(
                    onClick = {
                        showSensitiveShareWarning = false
                        val shareName = asset.displayName.ifBlank { "supplier_invoice.pdf" }.let {
                            if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf"
                        }
                        val tmpShare = File(context.cacheDir, shareName)
                        runCatching {
                            pdfFile.copyTo(tmpShare, overwrite = true)
                            ShareHelper.sharePdfFile(context, tmpShare, "مستند فاتورة مورد")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("مشاركة رغم التحذير") }
            },
            dismissButton = {
                TextButton(onClick = { showSensitiveShareWarning = false }) { Text("إلغاء") }
            }
        )
    }
}
