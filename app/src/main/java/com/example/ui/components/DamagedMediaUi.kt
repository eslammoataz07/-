package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.data.model.MediaAssetEntity
import com.example.data.model.UserEntity
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaRepository
import com.example.util.media.MediaStorage
import kotlinx.coroutines.launch
import java.io.File

/**
 * شريط صور مصغّرة + رفع/حذف/معاينة بملء الشاشة مع تكبير لحدث تالف واحد (حتى 3 صور).
 * يخفي بالكامل إذا كانت mediaEnabled = false أو لا يملك المستخدم INVENTORY_ADJUST.
 */
@Composable
fun DamagedEntryMediaSection(
    damageEntryId: String,
    mediaEnabled: Boolean,
    canAdjustStock: Boolean,
    currentUser: UserEntity?,
    mediaRepository: MediaRepository,
    mediaStorage: MediaStorage,
    onMessage: (String) -> Unit
) {
    if (!mediaEnabled || !canAdjustStock) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val assets by remember(damageEntryId, mediaRepository) {
        mediaRepository.observeDamageImages(damageEntryId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var isBusy by remember { mutableStateOf(false) }
    var viewingIndex by remember { mutableStateOf<Int?>(null) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    val remainingSlots = (MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES - assets.size).coerceAtLeast(0)

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            try {
                var added = 0
                for (uri in uris.take(remainingSlots.coerceAtLeast(1))) {
                    mediaRepository.addDamageImageFromUri(
                        context = context,
                        damageEntryId = damageEntryId,
                        uri = uri,
                        currentUser = currentUser
                    )
                    added++
                }
                if (added > 0) onMessage("تمت إضافة $added صورة للتالف")
            } catch (e: Exception) {
                onMessage(e.message ?: "تعذر إضافة صورة التالف")
            } finally {
                isBusy = false
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { ok ->
        val uri = pendingCameraUri
        val file = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (ok && uri != null) {
            scope.launch {
                isBusy = true
                try {
                    mediaRepository.addDamageImageFromUri(
                        context = context,
                        damageEntryId = damageEntryId,
                        uri = uri,
                        currentUser = currentUser
                    )
                    onMessage("تمت إضافة صورة التالف")
                } catch (e: Exception) {
                    onMessage(e.message ?: "تعذر حفظ الصورة الملتقطة")
                } finally {
                    file?.delete()
                    isBusy = false
                }
            }
        } else {
            file?.delete()
        }
    }

    fun launchCamera() {
        runCatching {
            val dir = File(context.cacheDir, "damage_cam").apply { mkdirs() }
            val temp = File(dir, "dmg_${damageEntryId}_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", temp)
            pendingCameraFile = temp
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }.onFailure {
            onMessage("تعذر فتح الكاميرا على هذا الجهاز")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag("damage_media_section_$damageEntryId"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (assets.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(assets, key = { _, a -> a.id }) { idx, asset ->
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clickable { viewingIndex = idx }
                            .testTag("damage_media_thumb_${asset.id}")
                    ) {
                        MediaLocalThumbBox(
                            thumbHash = asset.thumbHash,
                            storage = mediaStorage,
                            contentDescriptionText = "صورة تالف ${idx + 1}",
                            size = 52.dp,
                            cornerRadius = 8.dp
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (remainingSlots > 0) {
                OutlinedButton(
                    onClick = {
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .testTag("damage_media_add_gallery_$damageEntryId")
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("صورة (${assets.size}/${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES})", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { launchCamera() },
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .testTag("damage_media_add_camera_$damageEntryId")
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("كاميرا", fontSize = 11.sp)
                }
            } else {
                Text(
                    text = "تم الوصول للحد الأقصى (${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
    }

    viewingIndex?.let { startIdx ->
        if (assets.isNotEmpty()) {
            DamagedImagesViewerDialog(
                assets = assets,
                initialIndex = startIdx.coerceIn(0, assets.lastIndex),
                storage = mediaStorage,
                onDelete = { asset ->
                    scope.launch {
                        try {
                            mediaRepository.deleteDamageImage(asset.id, currentUser)
                            onMessage("تم حذف صورة التالف")
                            if (assets.size <= 1) viewingIndex = null
                        } catch (e: Exception) {
                            onMessage(e.message ?: "تعذر حذف الصورة")
                        }
                    }
                },
                onDismiss = { viewingIndex = null }
            )
        }
    }
}

@Composable
private fun DamagedImagesViewerDialog(
    assets: List<MediaAssetEntity>,
    initialIndex: Int,
    storage: MediaStorage,
    onDelete: (MediaAssetEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { assets.size })
    val currentAsset = assets.getOrNull(pagerState.currentPage)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("damage_media_viewer_dialog")
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val asset = assets[page]
                val file = remember(asset.contentHash, asset.thumbHash, storage) {
                    storage.fullFileOrNull(asset.contentHash) ?: storage.thumbFileOrNull(asset.thumbHash)
                }
                var scale by remember(asset.id) { mutableFloatStateOf(1f) }
                var offset by remember(asset.id) { mutableStateOf(Offset.Zero) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(asset.id) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                offset = if (nextScale > 1f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (file != null) {
                        val req = remember(context, file.absolutePath) {
                            ImageRequest.Builder(context)
                                .data(file)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.DISABLED)
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = req,
                            contentDescription = "صورة تالف ${page + 1}",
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
                    } else {
                        Text("الصورة غير متوفرة محلياً بعد", color = Color.White)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        .testTag("damage_media_viewer_close")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                }
                Text(
                    text = "${pagerState.currentPage + 1} / ${assets.size}",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                if (currentAsset != null) {
                    IconButton(
                        onClick = { onDelete(currentAsset) },
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                            .testTag("damage_media_viewer_delete")
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "حذف الصورة", tint = Color(0xFFFF8A80))
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
            }
        }
    }
}
