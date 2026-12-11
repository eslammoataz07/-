package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.DeviceIdentity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.ui.MainViewModel
import com.example.util.ShareHelper
import com.example.util.barcode.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * شاشة طباعة وتوليد باركود المنتجات:
 * - اختيار المنتجات (بحث، تصنيف، مورد، تحديد الكل، «بدون باركود»، نسخ لكل منتج، حسب المخزون، تعديل جماعي).
 * - توليد باركود داخلي EAN-13 فريد بين الأجهزة للمنتجات بدون باركود (يتطلب PRODUCTS_EDIT).
 * - إعدادات قوالب ورق ملصقات A4/A5/Letter/مخصص ورولات حرارية 50×30 وغيرها + قوالب مسمّاة محلية + معاينة حية.
 * - توليد PDF متدفق بذاكرة ثابتة مع تقسيم تلقائي ودعم المعاينة والطباعة (PrintManager) والمشاركة والحفظ (SAF) وتصدير PNG.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BarcodePrintScreen(
    viewModel: MainViewModel,
    initialSelectedProductIds: List<String> = emptyList(),
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canPrint = currentUser == null || currentUser?.hasPermission(Permissions.PRODUCTS_VIEW) == true
    val canEditProducts = currentUser == null || currentUser?.hasPermission(Permissions.PRODUCTS_EDIT) == true

    val products by viewModel.products.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()

    val currency = settings?.currencySymbol ?: "ج.م"
    val storeName = settings?.storeName ?: "متجري"

    val templateStore = remember(context) { BarcodeTemplateStore(context) }
    var savedTemplates by remember { mutableStateOf(templateStore.listTemplates()) }

    // تبويبات الشاشة: 0 = المنتجات، 1 = التصميم والمعاينة، 2 = التوليد والطباعة
    var activeTab by remember { mutableIntStateOf(0) }

    // حالة اختيار المنتجات وعدد النسخ
    var searchQuery by remember { mutableStateOf("") }
    var filterCategoryId by remember { mutableStateOf<String?>(null) }
    var filterSupplierId by remember { mutableStateOf<String?>(null) }
    var onlyMissingBarcode by remember { mutableStateOf(false) }

    // productId -> copies (مفتاح موجود في الخريطة = المنتج محدد للطباعة)
    val selectedCopies = remember {
        mutableStateMapOf<String, Int>().apply {
            initialSelectedProductIds.forEach { put(it, 1) }
        }
    }

    var config by remember { mutableStateOf(BarcodePrintConfig()) }
    var previewFullPage by remember { mutableStateOf(false) }
    var showSaveTemplateDialog by remember { mutableStateOf(false) }
    var templateNameInput by remember { mutableStateOf("") }
    var showBulkCopiesDialog by remember { mutableStateOf(false) }
    var bulkCopiesInput by remember { mutableStateOf("1") }
    var showFullPreviewDialog by remember { mutableStateOf(false) }

    // حالة التوليد المتدفق للـ PDF
    var isGenerating by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableStateOf<BarcodeRenderProgress?>(null) }
    var generationResult by remember { mutableStateOf<BarcodePdfGenerationResult?>(null) }
    var generationJob by remember { mutableStateOf<Job?>(null) }
    val cancelSignal = remember { AtomicBoolean(false) }

    // حفظ PDF عبر SAF (بدون صلاحيات تخزين)
    var pendingFileToSave by remember { mutableStateOf<File?>(null) }
    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val src = pendingFileToSave
        if (uri != null && src != null && src.exists()) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    withContext(Dispatchers.Main) {
                        viewModel.showMessage("تم حفظ ملف PDF بنجاح")
                    }
                }.onFailure {
                    withContext(Dispatchers.Main) {
                        viewModel.showMessage("تعذر حفظ الملف: ${it.message}")
                    }
                }
            }
        }
    }

    val filteredProducts = remember(products, searchQuery, filterCategoryId, filterSupplierId, onlyMissingBarcode) {
        val q = searchQuery.trim().lowercase()
        products.filter { p ->
            val matchQ = q.isEmpty() ||
                p.name.lowercase().contains(q) ||
                p.barcode.lowercase().contains(q) ||
                p.sku.lowercase().contains(q)
            val matchCat = filterCategoryId == null || p.categoryId == filterCategoryId
            val matchSup = filterSupplierId == null || p.supplierId == filterSupplierId
            val matchMissing = !onlyMissingBarcode || p.barcode.isBlank()
            matchQ && matchCat && matchSup && matchMissing
        }
    }

    val productById = remember(products) { products.associateBy { it.id } }
    val todayDate = remember { BarcodePdfRenderer.todayDateText() }

    val selectedLabelItems: List<BarcodeLabelItem> = remember(selectedCopies.toMap(), productById, storeName, currency, todayDate) {
        selectedCopies.entries.mapNotNull { (pid, copies) ->
            val p = productById[pid] ?: return@mapNotNull null
            if (copies <= 0) return@mapNotNull null
            BarcodeLabelItem(
                productId = p.id,
                productName = p.name,
                barcodeValue = p.barcode.trim(),
                sku = p.sku,
                sellPrice = p.sellPrice,
                wholesalePrice = p.wholesalePrice,
                currency = currency,
                storeName = storeName,
                dateText = todayDate,
                copies = copies
            )
        }
    }

    val printableItems = remember(selectedLabelItems) { selectedLabelItems.filter { it.barcodeValue.isNotBlank() } }
    val selectedWithoutBarcodeCount = remember(selectedLabelItems) { selectedLabelItems.count { it.barcodeValue.isBlank() } }
    val totalLabelsCount = remember(printableItems) { printableItems.sumOf { it.copies } }
    val layoutSummary = remember(config) { BarcodeLayoutMath.computePageLayout(config) }
    val estimatedPages = remember(totalLabelsCount, layoutSummary) {
        BarcodeLayoutMath.computeTotalPages(totalLabelsCount, layoutSummary.labelsPerPage)
    }

    // عينة للمعاينة الحية
    val samplePreviewItem = remember(printableItems, storeName, currency, todayDate) {
        printableItems.firstOrNull() ?: BarcodeLabelItem(
            productId = "sample",
            productName = "شاي العروسة 250 جم — عبوة أصلية فاخرة",
            barcodeValue = "2000000000018",
            sku = "TEA-001",
            sellPrice = 55.0,
            wholesalePrice = 48.0,
            currency = currency,
            storeName = storeName,
            dateText = todayDate,
            copies = 1
        )
    }

    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(activeTab, previewFullPage, config, samplePreviewItem, printableItems, showFullPreviewDialog) {
        if (activeTab == 1 || showFullPreviewDialog) {
            val bmp = withContext(Dispatchers.Default) {
                if (previewFullPage || showFullPreviewDialog) {
                    val itemsForPage = if (printableItems.isNotEmpty()) printableItems else listOf(samplePreviewItem.copy(copies = layoutSummary.labelsPerPage))
                    BarcodePdfRenderer.renderFullPagePreviewBitmap(context, itemsForPage, config, maxWidthPx = 620)
                } else {
                    BarcodePdfRenderer.renderSingleLabelPreviewBitmap(context, samplePreviewItem, config, targetWidthPx = 520)
                }
            }
            val old = previewBitmap
            previewBitmap = bmp
            old?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
            previewBitmap = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("طباعة وتوليد الباركود", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            text = "محدد: ${selectedCopies.size} منتج • $totalLabelsCount ملصق ($estimatedPages صفحة)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("barcode_print_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        }
    ) { padding ->
        if (!canPrint) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("لا تملك صلاحية استعراض وطباعة باركود المنتجات.")
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("barcode_print_screen")
        ) {
            TabRow(selectedTabIndex = activeTab) {
                Tab(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    text = { Text("1. المنتجات (${selectedCopies.size})") }
                )
                Tab(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    text = { Text("2. التصميم") }
                )
                Tab(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    text = { Text("3. الطباعة") }
                )
            }

            when (activeTab) {
                0 -> {
                    // تبويب 1: اختيار المنتجات وعدد النسخ وتوليد الباركود الداخلي
                    Column(
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("بحث بالاسم أو الباركود أو SKU...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("barcode_search_input")
                        )

                        // صف الفلاتر السريعة
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(
                                    selected = onlyMissingBarcode,
                                    onClick = { onlyMissingBarcode = !onlyMissingBarcode },
                                    label = {
                                        val missCount = products.count { it.barcode.isBlank() }
                                        Text("بدون باركود ($missCount)")
                                    },
                                    modifier = Modifier.testTag("barcode_filter_missing")
                                )
                            }
                            items(categories, key = { "cat_${it.id}" }) { cat ->
                                FilterChip(
                                    selected = filterCategoryId == cat.id,
                                    onClick = { filterCategoryId = if (filterCategoryId == cat.id) null else cat.id },
                                    label = { Text(cat.name) }
                                )
                            }
                            items(suppliers, key = { "sup_${it.id}" }) { sup ->
                                FilterChip(
                                    selected = filterSupplierId == sup.id,
                                    onClick = { filterSupplierId = if (filterSupplierId == sup.id) null else sup.id },
                                    label = { Text("مورد: ${sup.name}") }
                                )
                            }
                        }

                        // أزرار الإجراءات الجماعية
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                AssistChip(
                                    onClick = {
                                        filteredProducts.forEach { p ->
                                            if (!selectedCopies.containsKey(p.id)) {
                                                selectedCopies[p.id] = 1
                                            }
                                        }
                                    },
                                    label = { Text("تحديد الكل (${filteredProducts.size})") },
                                    leadingIcon = { Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                AssistChip(
                                    onClick = { selectedCopies.clear() },
                                    label = { Text("إلغاء التحديد") },
                                    leadingIcon = { Icon(Icons.Default.ClearAll, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                AssistChip(
                                    onClick = {
                                        selectedCopies.keys.toList().forEach { pid ->
                                            val stock = productById[pid]?.currentStock?.roundToInt()?.coerceAtLeast(1) ?: 1
                                            selectedCopies[pid] = stock
                                        }
                                    },
                                    label = { Text("حسب الكمية بالمخزون") },
                                    leadingIcon = { Icon(Icons.Default.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                AssistChip(
                                    onClick = { showBulkCopiesDialog = true },
                                    label = { Text("تعديل جماعي للنسخ") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }

                        // زر توليد باركود داخلي EAN-13 للمنتجات بدون باركود
                        val missingProductsCount = remember(products) { products.count { it.barcode.isBlank() } }
                        if (canEditProducts && missingProductsCount > 0) {
                            FilledTonalButton(
                                onClick = {
                                    scope.launch {
                                        val without = viewModel.getProductsWithoutBarcode()
                                        if (without.isEmpty()) {
                                            viewModel.showMessage("كل المنتجات لديها باركود بالفعل")
                                            return@launch
                                        }
                                        val existing = viewModel.getAllNonEmptyBarcodes()
                                        val generator = InternalBarcodeGenerator(context) { DeviceIdentity(context).deviceIndex }
                                        val assignments = generator.generateBatch(without.map { it.id }, existing)
                                        viewModel.assignGeneratedBarcodes(assignments)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().testTag("barcode_generate_internal_ean13_button")
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("توليد باركود داخلي EAN-13 للمنتجات بدون باركود ($missingProductsCount)")
                            }
                        }

                        // قائمة المنتجات مع عداد النسخ
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(filteredProducts, key = { it.id }) { prod ->
                                val isSelected = selectedCopies.containsKey(prod.id)
                                val copies = selectedCopies[prod.id] ?: 0
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isSelected) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                        }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                if (checked) selectedCopies[prod.id] = 1 else selectedCopies.remove(prod.id)
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(prod.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = if (prod.barcode.isBlank()) "بدون باركود" else prod.barcode,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (prod.barcode.isBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "• ${prod.sellPrice} $currency",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        if (isSelected) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = {
                                                        if (copies > 1) selectedCopies[prod.id] = copies - 1
                                                        else selectedCopies.remove(prod.id)
                                                    },
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Icon(Icons.Default.Remove, contentDescription = "إنقاص النسخ", modifier = Modifier.size(18.dp))
                                                }
                                                Text(
                                                    text = copies.toString(),
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp)
                                                )
                                                IconButton(
                                                    onClick = { selectedCopies[prod.id] = copies + 1 },
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Icon(Icons.Default.Add, contentDescription = "زيادة النسخ", modifier = Modifier.size(18.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Button(
                            onClick = { activeTab = 1 },
                            enabled = selectedCopies.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("التالي: تصميم الملصق والمعاينة ($totalLabelsCount ملصق)")
                        }
                    }
                }

                1 -> {
                    // تبويب 2: التصميم، القوالب المسمّاة، الإعدادات، والمعاينة الحية
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // بطاقة المعاينة الحية
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth().testTag("barcode_live_preview_card")
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("المعاينة الحية", fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(
                                            selected = !previewFullPage,
                                            onClick = { previewFullPage = false },
                                            label = { Text("ملصق واحد") }
                                        )
                                        FilterChip(
                                            selected = previewFullPage,
                                            onClick = { previewFullPage = true },
                                            label = { Text("صفحة كاملة") }
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (previewFullPage) 260.dp else 170.dp)
                                        .background(Color.White, RoundedCornerShape(10.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                                        .padding(8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    previewBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = "معاينة ملصق الباركود",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } ?: CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                }
                                Text(
                                    text = "مقاس الملصق المحسوب: ${"%.1f".format(layoutSummary.labelWidthMm)} × ${"%.1f".format(layoutSummary.labelHeightMm)} مم | ${layoutSummary.labelsPerPage} ملصق/صفحة",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // القوالب المحفوظة محلياً
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("القوالب المحفوظة", fontWeight = FontWeight.Bold)
                            TextButton(onClick = {
                                templateNameInput = ""
                                showSaveTemplateDialog = true
                            }) {
                                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("حفظ الإعداد الحالي كقالب")
                            }
                        }
                        if (savedTemplates.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(savedTemplates, key = { it.id }) { tpl ->
                                    InputChip(
                                        selected = false,
                                        onClick = { config = tpl.config },
                                        label = { Text(tpl.name) },
                                        trailingIcon = {
                                            IconButton(
                                                onClick = {
                                                    templateStore.deleteTemplate(tpl.id)
                                                    savedTemplates = templateStore.listTemplates()
                                                },
                                                modifier = Modifier.size(18.dp)
                                            ) {
                                                Icon(Icons.Default.Close, contentDescription = "حذف القالب", modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        // وضع الطباعة: ورق ملصقات vs رول حراري
                        Text("نوع الورق / الطابعة", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BarcodePrintMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = config.mode == mode,
                                    onClick = {
                                        config = if (mode == BarcodePrintMode.THERMAL_ROLL) {
                                            BarcodePrintConfig.forThermalPreset(BarcodePrintConfig.THERMAL_ROLL_PRESETS.first(), config)
                                        } else {
                                            BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS.first(), config)
                                        }
                                    },
                                    label = { Text(mode.labelAr, maxLines = 1) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        // القوالب الجاهزة حسب الوضع
                        if (config.mode == BarcodePrintMode.SHEET_GRID) {
                            Text("تخطيطات A4 الجاهزة", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(BarcodePrintConfig.SHEET_PRESETS) { preset ->
                                    FilterChip(
                                        selected = config.columns == preset.columns && config.rows == preset.rows && config.pagePreset == preset.pagePreset,
                                        onClick = { config = BarcodePrintConfig.forSheetPreset(preset, config) },
                                        label = { Text(preset.labelAr) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PageSizePreset.entries.forEach { sz ->
                                    FilterChip(
                                        selected = config.pagePreset == sz,
                                        onClick = { config = config.copy(pagePreset = sz, pageWidthMm = sz.widthMm, pageHeightMm = sz.heightMm) },
                                        label = { Text(sz.name) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallNumberField("الأعمدة", config.columns.toString(), Modifier.weight(1f)) { v ->
                                    v.toIntOrNull()?.let { config = config.copy(columns = it.coerceIn(1, 20)) }
                                }
                                SmallNumberField("الصفوف", config.rows.toString(), Modifier.weight(1f)) { v ->
                                    v.toIntOrNull()?.let { config = config.copy(rows = it.coerceIn(1, 40)) }
                                }
                                SmallNumberField("فراغ أفقي مم", config.horizontalGapMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(horizontalGapMm = it.coerceIn(0f, 30f)) }
                                }
                                SmallNumberField("فراغ رأسي مم", config.verticalGapMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(verticalGapMm = it.coerceIn(0f, 30f)) }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallNumberField("هامش علوي مم", config.marginTopMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(marginTopMm = it.coerceIn(0f, 50f)) }
                                }
                                SmallNumberField("هامش سفلي مم", config.marginBottomMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(marginBottomMm = it.coerceIn(0f, 50f)) }
                                }
                                SmallNumberField("هامش أيسر مم", config.marginLeftMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(marginLeftMm = it.coerceIn(0f, 50f)) }
                                }
                                SmallNumberField("هامش أيمن مم", config.marginRightMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(marginRightMm = it.coerceIn(0f, 50f)) }
                                }
                            }
                        } else {
                            Text("مقاسات الرول الحراري الجاهزة", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(BarcodePrintConfig.THERMAL_ROLL_PRESETS) { preset ->
                                    FilterChip(
                                        selected = config.pageWidthMm == preset.widthMm && config.pageHeightMm == preset.heightMm,
                                        onClick = { config = BarcodePrintConfig.forThermalPreset(preset, config) },
                                        label = { Text(preset.labelAr) }
                                    )
                                }
                            }
                        }

                        // مقاس مخصص + إزاحة المعايرة X/Y + DPI
                        if (config.pagePreset == PageSizePreset.CUSTOM || config.mode == BarcodePrintMode.THERMAL_ROLL) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallNumberField("العرض (مم)", config.pageWidthMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(pageWidthMm = it.coerceIn(15f, 400f)) }
                                }
                                SmallNumberField("الارتفاع (مم)", config.pageHeightMm.toString(), Modifier.weight(1f)) { v ->
                                    v.toFloatOrNull()?.let { config = config.copy(pageHeightMm = it.coerceIn(10f, 400f)) }
                                }
                                SmallNumberField("الدقة DPI", config.dpi.toString(), Modifier.weight(1f)) { v ->
                                    v.toIntOrNull()?.let { config = config.copy(dpi = it.coerceIn(150, 600)) }
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallNumberField("معايرة X (مم)", config.offsetXMm.toString(), Modifier.weight(1f)) { v ->
                                v.toFloatOrNull()?.let { config = config.copy(offsetXMm = it.coerceIn(-25f, 25f)) }
                            }
                            SmallNumberField("معايرة Y (مم)", config.offsetYMm.toString(), Modifier.weight(1f)) { v ->
                                v.toFloatOrNull()?.let { config = config.copy(offsetYMm = it.coerceIn(-25f, 25f)) }
                            }
                            SmallNumberField("حجم الخط", config.fontSizePt.toString(), Modifier.weight(1f)) { v ->
                                v.toFloatOrNull()?.let { config = config.copy(fontSizePt = it.coerceIn(5f, 18f)) }
                            }
                        }

                        // صيغة الباركود
                        Text("صيغة الباركود", fontWeight = FontWeight.Bold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(BarcodeSymbology.entries) { sym ->
                                FilterChip(
                                    selected = config.symbology == sym,
                                    onClick = { config = config.copy(symbology = sym) },
                                    label = { Text(sym.labelAr) }
                                )
                            }
                        }

                        // محتوى الملصق والسعر
                        Text("محتوى الملصق", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LabelPriceMode.entries.forEach { pm ->
                                FilterChip(
                                    selected = config.priceMode == pm,
                                    onClick = { config = config.copy(priceMode = pm) },
                                    label = { Text(pm.labelAr) }
                                )
                            }
                        }

                        ToggleRow("إظهار اسم المنتج", config.showProductName) { config = config.copy(showProductName = it) }
                        ToggleRow("إظهار أرقام الباركود أسفل الخطوط", config.showBarcodeDigits) { config = config.copy(showBarcodeDigits = it) }
                        ToggleRow("إظهار اسم المتجر", config.showStoreName) { config = config.copy(showStoreName = it) }
                        ToggleRow("إظهار كود الصنف (SKU)", config.showSku) { config = config.copy(showSku = it) }
                        ToggleRow("إظهار التاريخ", config.showDate) { config = config.copy(showDate = it) }
                        ToggleRow("إطار حول الملصق", config.showBorder) { config = config.copy(showBorder = it) }
                        ToggleRow("اتجاه أفقي (Landscape)", config.landscape) { config = config.copy(landscape = it) }
                        ToggleRow("أبيض وأسود نقي (للطباعة الحرارية)", config.pureBlackAndWhite) { config = config.copy(pureBlackAndWhite = it) }

                        Button(
                            onClick = { activeTab = 2 },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("التالي: التوليد والطباعة")
                        }
                    }
                }

                2 -> {
                    // تبويب 3: التوليد المتدفق للـ PDF والطباعة والمشاركة والحفظ وتصدير PNG
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("ملخص مهمة الطباعة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text("عدد المنتجات الجاهزة: ${printableItems.size}")
                                Text("إجمالي الملصقات: $totalLabelsCount ملصق")
                                Text("عدد الصفحات المقدّر: $estimatedPages صفحة (${layoutSummary.labelsPerPage} ملصق/صفحة)")
                                Text("وضع الطباعة: ${config.mode.labelAr} • صيغة: ${config.symbology.labelAr}")
                                if (selectedWithoutBarcodeCount > 0) {
                                    Text(
                                        text = "تنبيه: يوجد $selectedWithoutBarcodeCount منتج محدد بدون باركود ولن يُطبع قبل توليد أو إدخال باركود له.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        if (!isGenerating) {
                            Button(
                                onClick = {
                                    cancelSignal.set(false)
                                    isGenerating = true
                                    generationResult = null
                                    generationJob = scope.launch {
                                        val outDir = File(context.cacheDir, "barcode_pdfs").apply { mkdirs() }
                                        val res = BarcodePdfRenderer.generateBarcodePdfsStreaming(
                                            context = context,
                                            items = printableItems,
                                            config = config,
                                            outputDir = outDir,
                                            isCancelled = { cancelSignal.get() },
                                            onProgress = { p -> renderProgress = p }
                                        )
                                        generationResult = res
                                        isGenerating = false
                                    }
                                },
                                enabled = printableItems.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth().testTag("barcode_generate_pdf_button")
                            ) {
                                Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("توليد ملف PDF للطباعة ($totalLabelsCount ملصق)")
                            }
                        } else {
                            val p = renderProgress
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("جاري توليد ملفات PDF صفحة بصفحة...", fontWeight = FontWeight.Bold)
                                if (p != null && p.totalLabels > 0) {
                                    LinearProgressIndicator(
                                        progress = { (p.renderedLabels.toFloat() / p.totalLabels.toFloat()).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text("تم رسم ${p.renderedLabels} / ${p.totalLabels} ملصق (صفحة ${p.renderedPages} / ${p.totalPages})")
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                OutlinedButton(
                                    onClick = { cancelSignal.set(true) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("إلغاء التوليد")
                                }
                            }
                        }

                        generationResult?.let { res ->
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth().testTag("barcode_pdf_result_card")
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = if (res.cancelled) "تم إيقاف التوليد" else "تم تجهيز ${res.pdfFiles.size} ملف PDF (${res.totalPagesRendered} صفحة)",
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (res.warnings.isNotEmpty()) {
                                        Text(
                                            text = res.warnings.take(4).joinToString("\n"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    res.pdfFiles.forEachIndexed { idx, file ->
                                        val labelSuffix = if (res.pdfFiles.size > 1) " (جزء ${idx + 1})" else ""
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = { showFullPreviewDialog = true },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("معاينة")
                                            }
                                            Button(
                                                onClick = {
                                                    val ok = BarcodePdfRenderer.printPdfFile(context, file, "باركود متجري$labelSuffix")
                                                    if (!ok) viewModel.showMessage("تعذر فتح خدمة الطباعة على هذا الجهاز")
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("طباعة$labelSuffix")
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = { ShareHelper.sharePdfFile(context, file, "ملصقات باركود متجري$labelSuffix") },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("مشاركة")
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    pendingFileToSave = file
                                                    savePdfLauncher.launch(file.name)
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("حفظ PDF")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // تصدير ملصق واحد كصورة PNG
                        if (printableItems.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val pngFile = File(
                                            File(context.cacheDir, "barcode_pdfs").apply { mkdirs() },
                                            "label_${System.currentTimeMillis()}.png"
                                        )
                                        BarcodePdfRenderer.exportSingleLabelPng(context, printableItems.first(), config, pngFile)
                                        ShareHelper.shareImageFile(context, pngFile, "صورة ملصق باركود")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("تصدير ملصق واحد كصورة PNG")
                            }
                        }
                    }
                }
            }
        }
    }

    // حوار حفظ قالب جديد
    if (showSaveTemplateDialog) {
        AlertDialog(
            onDismissRequest = { showSaveTemplateDialog = false },
            title = { Text("حفظ قالب باركود", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = templateNameInput,
                    onValueChange = { templateNameInput = it },
                    label = { Text("اسم القالب (مثلاً: رول المحل 50×30)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (templateNameInput.isNotBlank()) {
                        templateStore.saveTemplate(templateNameInput, config)
                        savedTemplates = templateStore.listTemplates()
                        showSaveTemplateDialog = false
                        viewModel.showMessage("تم حفظ القالب بنجاح")
                    }
                }) { Text("حفظ") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showSaveTemplateDialog = false }) { Text("إلغاء") }
            }
        )
    }

    // حوار تعديل جماعي لعدد النسخ
    if (showBulkCopiesDialog) {
        AlertDialog(
            onDismissRequest = { showBulkCopiesDialog = false },
            title = { Text("تعيين عدد نسخ موحّد", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = bulkCopiesInput,
                    onValueChange = { bulkCopiesInput = it.filter { c -> c.isDigit() } },
                    label = { Text("عدد النسخ لكل منتج محدد") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val n = bulkCopiesInput.toIntOrNull()?.coerceIn(1, 10000) ?: 1
                    selectedCopies.keys.toList().forEach { selectedCopies[it] = n }
                    showBulkCopiesDialog = false
                }) { Text("تطبيق") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showBulkCopiesDialog = false }) { Text("إلغاء") }
            }
        )
    }

    // حوار معاينة الصفحة الكاملة
    if (showFullPreviewDialog) {
        Dialog(onDismissRequest = { showFullPreviewDialog = false }) {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("معاينة الصفحة الأولى", fontWeight = FontWeight.Bold)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .background(Color.White, RoundedCornerShape(8.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        previewBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "معاينة صفحة كاملة",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().padding(6.dp)
                            )
                        } ?: CircularProgressIndicator()
                    }
                    Button(onClick = { showFullPreviewDialog = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("إغلاق")
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallNumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit
) {
    var localText by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = localText,
        onValueChange = { txt ->
            localText = txt
            onValueChange(txt)
        },
        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
