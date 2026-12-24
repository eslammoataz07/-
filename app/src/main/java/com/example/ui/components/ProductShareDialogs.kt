package com.example.ui.components

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AuditLogEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.ui.MainViewModel
import com.example.util.ShareHelper
import com.example.util.WhatsAppLauncher
import com.example.util.media.CardPriceTier
import com.example.util.media.CatalogOptions
import com.example.util.media.ProductCardGenerator
import com.example.util.media.ProductCardOptions
import com.example.util.media.ProductCatalogPdfGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * حوار معاينة ومشاركة بطاقة المنتج كصورة (1080×1350) أو مشاركة الصور الأصلية مباشرة.
 * - لا يُظهر سعر الشراء إطلاقاً.
 * - يقيّد سعري الجملة/الخاص بصلاحية `PRODUCTS_EDIT`.
 */
@Composable
fun ShareProductCardDialog(
    product: ProductEntity,
    viewModel: MainViewModel,
    currentUser: UserEntity?,
    customerPhone: String? = null,
    initialPriceTier: CardPriceTier = CardPriceTier.RETAIL,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val reservedMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()
    val effectiveSettings = settings ?: StoreSettingsEntity()
    val reservedStock = reservedMap[product.id] ?: 0.0
    val canSeeRestrictedPrices = ProductCardGenerator.canUseRestrictedPriceTier(currentUser)
    val canViewProducts = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW) == true
    val safeInitialTier = if (canSeeRestrictedPrices) initialPriceTier else CardPriceTier.RETAIL

    var options by remember(safeInitialTier) { mutableStateOf(ProductCardOptions(priceTier = safeInitialTier)) }
    var imageFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isSharing by remember { mutableStateOf(false) }

    LaunchedEffect(product.id) {
        imageFiles = withContext(Dispatchers.IO) {
            val assets = viewModel.db.mediaDao().getAssetsForOwner("PRODUCT", product.id)
            assets.take(3).mapNotNull { a ->
                viewModel.mediaStorage.fullFileOrNull(a.contentHash)
                    ?: viewModel.mediaStorage.thumbFileOrNull(a.thumbHash)
            }
        }
    }

    LaunchedEffect(options, imageFiles, reservedStock, effectiveSettings) {
        val next = withContext(Dispatchers.IO) {
            ProductCardGenerator.renderCardToBitmap(
                product = product,
                imageFiles = imageFiles,
                reservedStock = reservedStock,
                settings = effectiveSettings,
                options = options,
                currentUser = currentUser
            )
        }
        val old = previewBitmap
        previewBitmap = next
        old?.recycle()
    }

    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.recycle()
            previewBitmap = null
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .testTag("share_product_card_dialog")
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("مشاركة بطاقة المنتج", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1080f / 1350f)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = previewBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "معاينة بطاقة المنتج",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            CircularProgressIndicator()
                        }
                    }

                    if (canSeeRestrictedPrices) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(CardPriceTier.entries) { tier ->
                                FilterChip(
                                    selected = options.priceTier == tier,
                                    onClick = { options = options.copy(priceTier = tier) },
                                    label = { Text(tier.labelAr) }
                                )
                            }
                        }
                    }

                    ToggleRow("عرض الصور", options.showImages) { options = options.copy(showImages = it) }
                    ToggleRow("عرض السعر", options.showPrice) { options = options.copy(showPrice = it) }
                    ToggleRow("عرض الوصف", options.showDescription) { options = options.copy(showDescription = it) }
                    ToggleRow("عرض الوحدة", options.showUnit) { options = options.copy(showUnit = it) }
                    ToggleRow("عرض الماركة", options.showBrand) { options = options.copy(showBrand = it) }
                    ToggleRow("عرض التوفر (المتاح الفعلي)", options.showAvailability) { options = options.copy(showAvailability = it) }
                    ToggleRow("بيانات المتجر", options.showStoreInfo) { options = options.copy(showStoreInfo = it) }
                }

                Spacer(Modifier.height(8.dp))

                if (!canViewProducts) {
                    Text("ليست لديك صلاحية عرض الأصناف للمشاركة.", color = MaterialTheme.colorScheme.error)
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (isSharing) return@Button
                                isSharing = true
                                scope.launch {
                                    try {
                                        val file = ProductCardGenerator.generateCardJpegFile(
                                            context, product, imageFiles, reservedStock, effectiveSettings, options, currentUser
                                        )
                                        val caption = ProductCardGenerator.buildShareCaption(
                                            product, reservedStock, effectiveSettings, options, currentUser
                                        )
                                        WhatsAppLauncher.shareFile(
                                            context = context,
                                            file = file,
                                            mimeType = "image/jpeg",
                                            title = caption,
                                            recipientPhone = customerPhone,
                                            defaultCountryCode = effectiveSettings.defaultCountryCode
                                        )
                                        logShareAudit(viewModel, currentUser, "مشاركة بطاقة منتج", "منتج=${product.id}")
                                    } finally {
                                        isSharing = false
                                    }
                                }
                            },
                            enabled = !isSharing,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("card_share_whatsapp_btn")
                        ) {
                            Text("واتساب")
                        }
                        OutlinedButton(
                            onClick = {
                                if (isSharing) return@OutlinedButton
                                isSharing = true
                                scope.launch {
                                    try {
                                        val file = ProductCardGenerator.generateCardJpegFile(
                                            context, product, imageFiles, reservedStock, effectiveSettings, options, currentUser
                                        )
                                        ShareHelper.shareImageFile(context, file, product.name)
                                        logShareAudit(viewModel, currentUser, "مشاركة بطاقة منتج", "منتج=${product.id}")
                                    } finally {
                                        isSharing = false
                                    }
                                }
                            },
                            enabled = !isSharing,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("card_share_system_btn")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("مشاركة")
                        }
                    }

                    if (imageFiles.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                val uris = ArrayList(imageFiles.map { f ->
                                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                })
                                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                    type = "image/*"
                                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "مشاركة الصور الأصلية"))
                                scope.launch {
                                    logShareAudit(viewModel, currentUser, "مشاركة صور منتج", "منتج=${product.id}، عدد=${uris.size}")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text("مشاركة الصور الأصلية (${imageFiles.size})")
                        }
                    }
                }
            }
        }
    }
}

/**
 * حوار إنشاء ومشاركة كتالوج PDF بحجم A4:
 * - اختيار متعدد مع بحث، تصفية بالفئة، خيار «لها صور فقط»، تحديد الكل.
 * - أعمدة 1/2/3، شريط تقدم + زر إلغاء، وتقسيم تلقائي للملفات الكبيرة.
 */
@Composable
fun CatalogBuilderDialog(
    viewModel: MainViewModel,
    currentUser: UserEntity?,
    customerPhone: String? = null,
    initialPriceTier: CardPriceTier = CardPriceTier.RETAIL,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val products by viewModel.activeProducts.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val thumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val reservedMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val effectiveSettings = settings ?: StoreSettingsEntity()
    val canSeeRestrictedPrices = ProductCardGenerator.canUseRestrictedPriceTier(currentUser)
    val safeInitialTier = if (canSeeRestrictedPrices) initialPriceTier else CardPriceTier.RETAIL

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var onlyWithImages by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var columns by remember { mutableIntStateOf(2) }
    var priceTier by remember(safeInitialTier) { mutableStateOf(safeInitialTier) }
    var showPrices by remember { mutableStateOf(true) }
    var isGenerating by remember { mutableStateOf(false) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }

    val filteredProducts = remember(products, searchQuery, selectedCategoryId, onlyWithImages, thumbMap) {
        val q = searchQuery.trim().lowercase()
        products.filter { p ->
            (selectedCategoryId == null || p.categoryId == selectedCategoryId) &&
                (!onlyWithImages || thumbMap.containsKey(p.id)) &&
                (q.isEmpty() || p.name.lowercase().contains(q) || p.brand.lowercase().contains(q) || p.barcode.lowercase().contains(q))
        }
    }

    Dialog(onDismissRequest = { if (!isGenerating) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .testTag("catalog_builder_dialog")
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كتالوج PDF للمشاركة", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = {
                        if (isGenerating) cancelFlag.set(true) else onDismiss()
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("بحث عن منتج...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = onlyWithImages,
                            onClick = { onlyWithImages = !onlyWithImages },
                            label = { Text("لها صور فقط") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedCategoryId == null,
                            onClick = { selectedCategoryId = null },
                            label = { Text("كل الفئات") }
                        )
                    }
                    items(categories, key = { it.id }) { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("المختار: ${selectedIds.size} صنف", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { selectedIds = filteredProducts.map { it.id }.toSet() }) {
                            Text("تحديد الكل")
                        }
                        TextButton(onClick = { selectedIds = emptySet() }) {
                            Text("إلغاء الكل")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("الأعمدة:", style = MaterialTheme.typography.labelSmall)
                    listOf(1, 2, 3).forEach { c ->
                        FilterChip(
                            selected = columns == c,
                            onClick = { columns = c },
                            label = { Text("$c") }
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    FilterChip(
                        selected = showPrices,
                        onClick = { showPrices = !showPrices },
                        label = { Text("الأسعار") }
                    )
                }

                if (canSeeRestrictedPrices && showPrices) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(CardPriceTier.entries) { tier ->
                            FilterChip(
                                selected = priceTier == tier,
                                onClick = { priceTier = tier },
                                label = { Text(tier.labelAr) }
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filteredProducts, key = { it.id }) { p ->
                        val checked = p.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - p.id else selectedIds + p.id
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedIds = if (isChecked) selectedIds + p.id else selectedIds - p.id
                                }
                            )
                            Text(
                                text = p.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (thumbMap.containsKey(p.id)) {
                                MediaLocalThumbBox(
                                    thumbHash = thumbMap[p.id],
                                    storage = viewModel.mediaStorage,
                                    contentDescriptionText = p.name,
                                    size = 32.dp,
                                    fallback = { }
                                )
                            }
                        }
                    }
                }

                if (isGenerating) {
                    LinearProgressIndicator(
                        progress = { if (progressTotal > 0) progressDone.toFloat() / progressTotal.toFloat() else 0f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("جاري التوليد: $progressDone / $progressTotal", style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { cancelFlag.set(true) }) { Text("إلغاء") }
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }

                Button(
                    onClick = {
                        if (isGenerating) return@Button
                        val chosen = products.filter { it.id in selectedIds }
                        if (chosen.isEmpty()) {
                            errorMsg = "اختر صنفاً واحداً على الأقل"
                            return@Button
                        }
                        cancelFlag.set(false)
                        isGenerating = true
                        errorMsg = null
                        progressDone = 0
                        progressTotal = chosen.size
                        scope.launch {
                            try {
                                val fullImageMap = viewModel.mediaRepository.getProductPrimaryContentHashMap()
                                val files = ProductCatalogPdfGenerator.generateCatalogPdfs(
                                    context = context,
                                    products = chosen,
                                    thumbMap = thumbMap,
                                    reservedStockMap = reservedMap,
                                    storage = viewModel.mediaStorage,
                                    settings = effectiveSettings,
                                    options = CatalogOptions(
                                        title = "كتالوج ${effectiveSettings.storeName.ifBlank { "متجري" }}",
                                        columns = columns,
                                        showPrices = showPrices,
                                        priceTier = priceTier
                                    ),
                                    currentUser = currentUser,
                                    onProgress = { d, t ->
                                        progressDone = d
                                        progressTotal = t
                                    },
                                    isCancelled = { cancelFlag.get() },
                                    fullImageMap = fullImageMap
                                )
                                if (files.size == 1) {
                                    WhatsAppLauncher.shareFile(
                                        context = context,
                                        file = files.first(),
                                        mimeType = "application/pdf",
                                        title = "كتالوج المنتجات (${chosen.size} صنف)",
                                        recipientPhone = customerPhone,
                                        defaultCountryCode = effectiveSettings.defaultCountryCode
                                    )
                                } else if (files.size > 1) {
                                    val uris = ArrayList(files.map { f ->
                                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                    })
                                    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "application/pdf"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "مشاركة أجزاء الكتالوج (${files.size} ملفات)"))
                                }
                                logShareAudit(viewModel, currentUser, "إنشاء كتالوج PDF", "أصناف=${chosen.size}، ملفات=${files.size}")
                                onDismiss()
                            } catch (e: Exception) {
                                errorMsg = e.message ?: "تعذر إنشاء الكتالوج"
                            } finally {
                                isGenerating = false
                            }
                        }
                    },
                    enabled = !isGenerating && selectedIds.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("catalog_generate_share_btn")
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("توليد ومشاركة الكتالوج (${selectedIds.size})")
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private suspend fun logShareAudit(viewModel: MainViewModel, user: UserEntity?, action: String, details: String) {
    if (user == null) return
    runCatching {
        viewModel.db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = action,
                details = details,
                timestamp = System.currentTimeMillis()
            )
        )
    }
}
