package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Size
import com.example.data.model.MediaAssetEntity
import com.example.data.model.UserEntity
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaRepository
import com.example.util.media.MediaStorage
import kotlinx.coroutines.launch
import java.io.File

/**
 * مصغّرة ثابتة الحجم تُحمَّل بـ Coil من ملف محلي فقط (`filesDir/media_thumbs/<thumbHash>`).
 * آمنة لقوائم الـ 10 آلاف صنف (صفر شبكة، صفر استعلام لكل عنصر).
 */
@Composable
fun MediaLocalThumbBox(
    thumbHash: String?,
    storage: MediaStorage,
    contentDescriptionText: String,
    size: Dp = 44.dp,
    cornerRadius: Dp = 10.dp,
    fallback: @Composable () -> Unit
) {
    val context = LocalContext.current
    val thumbFile = remember(thumbHash, storage) {
        storage.thumbFileOrNull(thumbHash)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center
    ) {
        if (thumbFile != null) {
            val req = remember(context, thumbFile.absolutePath) {
                ImageRequest.Builder(context)
                    .data(thumbFile)
                    .size(Size(128, 128))
                    .precision(Precision.INEXACT)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = contentDescriptionText,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (!thumbHash.isNullOrBlank()) {
            // Row exists on this device, thumbnail not downloaded yet
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { contentDescription = "الصورة غير متاحة بعد" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = "الصورة غير متاحة بعد",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size * 0.45f)
                )
            }
        } else {
            fallback()
        }
    }
}

/**
 * قسم إدارة صور المنتج داخل نافذة إضافة/تعديل الصنف (بحد أقصى 3 صور).
 * يستخدم Photo Picker (بلا صلاحيات) والكاميرا عبر FileProvider (بلا طلب إذن CAMERA جديد).
 */
@Composable
fun ProductImagesEditorSection(
    productId: String,
    mediaRepository: MediaRepository,
    currentUser: UserEntity?,
    canEditProducts: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val assets by remember(productId) {
        mediaRepository.observeProductImages(productId)
    }.collectAsState(initial = emptyList())
    val visibleAssets = remember(assets) { assets.take(MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) }

    var isProcessing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    val canAddMore = canEditProducts && visibleAssets.size < MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES && !isProcessing

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isProcessing = true
            errorMessage = null
            try {
                mediaRepository.addProductImageFromUri(
                    context = context,
                    productId = productId,
                    uri = uri,
                    displayName = "product_${System.currentTimeMillis()}.jpg",
                    currentUser = currentUser
                )
            } catch (e: Exception) {
                errorMessage = e.message ?: "تعذر معالجة الصورة المختارة"
            } finally {
                isProcessing = false
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (!success || file == null || !file.exists()) {
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            isProcessing = true
            errorMessage = null
            try {
                mediaRepository.addProductImageFromFile(
                    productId = productId,
                    file = file,
                    displayName = "camera_${System.currentTimeMillis()}.jpg",
                    currentUser = currentUser
                )
            } catch (e: Exception) {
                errorMessage = e.message ?: "تعذر حفظ صورة الكاميرا"
            } finally {
                file.delete()
                isProcessing = false
            }
        }
    }

    Card(
        modifier = modifier.fillMaxWidth().testTag("product_images_editor_section"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        "صور المنتج (${visibleAssets.size}/${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                if (isProcessing) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("جاري المعالجة...", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (errorMessage != null) {
                Text(
                    text = errorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (visibleAssets.isEmpty()) {
                Text(
                    text = "لا توجد صور مضافة لهذا المنتج بعد (يمكن إضافة حتى 3 صور).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(visibleAssets, key = { _, item -> item.id }) { index, asset ->
                        val thumbFile = remember(asset.thumbHash) {
                            mediaRepository.storage.thumbFileOrNull(asset.thumbHash)
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(104.dp)
                                .border(
                                    width = if (asset.isPrimary) 2.dp else 1.dp,
                                    color = if (asset.isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .padding(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                if (thumbFile != null) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(context)
                                            .data(thumbFile)
                                            .size(Size(180, 180))
                                            .diskCachePolicy(CachePolicy.DISABLED)
                                            .build(),
                                        contentDescription = "صورة المنتج رقم ${index + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        "غير متاحة بعد",
                                        style = MaterialTheme.typography.labelSmall,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                if (asset.isPrimary) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(bottomStart = 6.dp),
                                        modifier = Modifier.align(Alignment.TopEnd)
                                    ) {
                                        Text(
                                            "رئيسية",
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            fontSize = 9.sp,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }

                            if (canEditProducts) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                val ids = visibleAssets.map { it.id }.toMutableList()
                                                val tmp = ids[index - 1]
                                                ids[index - 1] = ids[index]
                                                ids[index] = tmp
                                                scope.launch {
                                                    runCatching {
                                                        mediaRepository.reorderOwnerAssets(
                                                            asset.ownerType, productId, ids, currentUser
                                                        )
                                                    }.onFailure { errorMessage = it.message }
                                                }
                                            }
                                        },
                                        enabled = index > 0 && !isProcessing,
                                        modifier = Modifier.minimumInteractiveComponentSize().size(32.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "تحريك لأول الترتيب", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                runCatching {
                                                    mediaRepository.setPrimaryProductImage(productId, asset.id, currentUser)
                                                }.onFailure { errorMessage = it.message }
                                            }
                                        },
                                        enabled = !asset.isPrimary && !isProcessing,
                                        modifier = Modifier.minimumInteractiveComponentSize().size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (asset.isPrimary) Icons.Default.Star else Icons.Default.StarBorder,
                                            contentDescription = "تعيين كصورة رئيسية",
                                            tint = if (asset.isPrimary) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                runCatching {
                                                    mediaRepository.deleteProductImage(asset.id, currentUser)
                                                }.onFailure { errorMessage = it.message }
                                            }
                                        },
                                        enabled = !isProcessing,
                                        modifier = Modifier.minimumInteractiveComponentSize().size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "حذف الصورة",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (canEditProducts) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            galleryLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = canAddMore,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("add_product_image_gallery_button")
                    ) {
                        Icon(Icons.Default.Photo, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("من المعرض", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val temp = mediaRepository.storage.createTempCameraFile(context)
                                pendingCameraFile = temp
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    temp
                                )
                                cameraLauncher.launch(uri)
                            }.onFailure {
                                errorMessage = "تعذر فتح الكاميرا: ${it.message ?: ""}"
                            }
                        },
                        enabled = canAddMore,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("add_product_image_camera_button")
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("التقاط صورة", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * شريط عرض مصغّر للصور داخل تفاصيل المنتج، عند النقر يفتح العارض الكامل (Pager + تكبير وسحب).
 */
@Composable
fun ProductImagesDetailsStrip(
    productId: String,
    productName: String,
    mediaRepository: MediaRepository,
    onRequestFullDownload: ((MediaAssetEntity) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val assets by remember(productId) {
        mediaRepository.observeProductImages(productId)
    }.collectAsState(initial = emptyList())
    val visibleAssets = remember(assets) { assets.take(MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) }
    var viewerStartIndex by remember { mutableStateOf<Int?>(null) }

    if (visibleAssets.isEmpty()) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            modifier = modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.ImageNotSupported, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("لا توجد صور مضافة لهذا الصنف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(visibleAssets, key = { _, a -> a.id }) { index, asset ->
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(
                            width = if (asset.isPrimary) 2.dp else 1.dp,
                            color = if (asset.isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { viewerStartIndex = index }
                        .semantics { contentDescription = "فتح صورة $productName رقم ${index + 1}" }
                        .testTag("product_detail_image_$index")
                ) {
                    MediaLocalThumbBox(
                        thumbHash = asset.thumbHash,
                        storage = mediaRepository.storage,
                        contentDescriptionText = "صورة $productName رقم ${index + 1}",
                        size = 96.dp,
                        cornerRadius = 12.dp
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("غير متاحة", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (asset.isPrimary) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(bottomStart = 6.dp),
                            modifier = Modifier.align(Alignment.TopEnd)
                        ) {
                            Text("رئيسية", color = MaterialTheme.colorScheme.onPrimary, fontSize = 9.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                        }
                    }
                }
            }
        }
    }

    if (viewerStartIndex != null) {
        MediaImagesViewerDialog(
            title = productName,
            assets = visibleAssets,
            initialPage = viewerStartIndex!!.coerceIn(0, visibleAssets.lastIndex),
            storage = mediaRepository.storage,
            onRequestFullDownload = onRequestFullDownload,
            onDismiss = { viewerStartIndex = null }
        )
    }
}

/**
 * عارض صور بملء الشاشة (HorizontalPager + تكبير وسحب ونقر مزدوج للتكبير).
 */
@Composable
fun MediaImagesViewerDialog(
    title: String,
    assets: List<MediaAssetEntity>,
    initialPage: Int = 0,
    storage: MediaStorage,
    onRequestFullDownload: ((MediaAssetEntity) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    if (assets.isEmpty()) return
    val pagerState = rememberPagerState(initialPage = initialPage.coerceIn(0, assets.lastIndex), pageCount = { assets.size })
    val context = LocalContext.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val asset = assets[page]
                val fullFile = remember(asset.contentHash) { storage.fullFileOrNull(asset.contentHash) }
                val thumbFile = remember(asset.thumbHash) { storage.thumbFileOrNull(asset.thumbHash) }
                val displayFile = fullFile ?: thumbFile
                var scale by remember(page) { mutableFloatStateOf(1f) }
                var offset by remember(page) { mutableStateOf(Offset.Zero) }

                LaunchedEffect(asset.contentHash, fullFile == null) {
                    if (fullFile == null) {
                        onRequestFullDownload?.invoke(asset)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(page) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.2f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .pointerInput(page) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                offset = if (nextScale > 1f) {
                                    offset + pan
                                } else {
                                    Offset.Zero
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (displayFile != null) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(displayFile)
                                .diskCachePolicy(CachePolicy.DISABLED)
                                .build(),
                            contentDescription = "$title - صورة ${page + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y
                                )
                        )
                        if (fullFile == null) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text("معاينة مصغّرة — الصورة الكاملة غير متاحة بعد", color = Color.White, fontSize = 12.sp)
                                }
                            }
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.CloudOff, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(48.dp))
                            Text("الصورة غير متاحة بعد على هذا الجهاز", color = Color.White)
                        }
                    }
                }
            }

            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$title (${pagerState.currentPage + 1}/${assets.size})",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 8.dp)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق العارض", tint = Color.White)
                }
            }

            // Bottom indicator dots
            if (assets.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(assets.size) { i ->
                        Box(
                            modifier = Modifier
                                .size(if (i == pagerState.currentPage) 10.dp else 7.dp)
                                .background(
                                    if (i == pagerState.currentPage) Color.White else Color.White.copy(alpha = 0.4f),
                                    CircleShape
                                )
                        )
                    }
                }
            }
        }
    }
}
