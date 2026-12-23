package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.MainViewModel
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.QuantityInputDialog
import com.example.ui.components.dialogMaxWidth
import com.example.util.UnitPolicy
import com.example.util.round2
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

enum class CountFilterMode(val labelAr: String) {
    ALL("الكل"),
    UNCOUNTED("غير مجرود"),
    COUNTED("مجرود"),
    VARIANCE("به فروق")
}

private data class CountedLineState(
    val inputText: String,
    val parsedQty: Double?,
    val systemQtyAtCount: Double,
    val countedAt: Long,
    val updatedAt: Long
)

@Composable
fun ActualStockCountSheet(
    viewModel: MainViewModel,
    products: List<ProductEntity>,
    categories: List<CategoryEntity>,
    currency: String,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isApproving by viewModel.isApprovingInventoryCount.collectAsStateWithLifecycle()

    var draftId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var draftCreatedAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var title by remember { mutableStateOf("اعتماد جرد المخزن الدوري") }
    var notes by remember { mutableStateOf("") }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(CountFilterMode.ALL) }

    // Empty initially: EVERY product starts as "غير مجرود"
    val countsMap = remember { mutableStateMapOf<String, CountedLineState>() }

    var pendingResumeDraft by remember { mutableStateOf<Pair<InventoryCountDraftEntity, List<InventoryCountDraftItemEntity>>?>(null) }
    var initialCheckDone by remember { mutableStateOf(false) }
    var loadedFromDraft by remember { mutableStateOf(false) }
    var showExitPrompt by remember { mutableStateOf(false) }

    // Scanner state inside session
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var scannerAutoIncrement by remember { mutableStateOf(true) }
    var scannerBannerMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var productForManualScanQty by remember { mutableStateOf<ProductEntity?>(null) }

    // Review & approval state
    var showReviewDialog by remember { mutableStateOf(false) }
    var postCountChanges by remember { mutableStateOf<Map<String, PostCountStockChangeSummary>>(emptyMap()) }
    var isLoadingPostChanges by remember { mutableStateOf(false) }
    var includeUncountedAsZero by remember { mutableStateOf(false) }
    var showZeroUncountedConfirmDialog by remember { mutableStateOf(false) }
    var approvalErrorMsg by remember { mutableStateOf<String?>(null) }
    var pendingCountAttemptId by remember { mutableStateOf(UUID.randomUUID().toString()) }

    val productsById = remember(products) { products.associateBy { it.id } }

    // Check if there is an existing local draft on launch
    LaunchedEffect(Unit) {
        val (existingDraft, existingItems) = viewModel.getActiveInventoryDraftSnapshot()
        if (existingDraft != null && existingItems.isNotEmpty()) {
            pendingResumeDraft = existingDraft to existingItems
        } else {
            initialCheckDone = true
        }
    }

    fun buildDraftEntities(now: Long = System.currentTimeMillis()): Pair<InventoryCountDraftEntity, List<InventoryCountDraftItemEntity>> {
        val draft = InventoryCountDraftEntity(
            id = draftId,
            title = title,
            notes = notes,
            categoryId = selectedCategoryId,
            searchQuery = searchQuery,
            filterMode = filterMode.name,
            createdAt = draftCreatedAt,
            updatedAt = now,
            userId = currentUser?.id.orEmpty()
        )
        val items = countsMap.entries.mapNotNull { (prodId, state) ->
            val qty = state.parsedQty ?: return@mapNotNull null
            InventoryCountDraftItemEntity(
                id = "${draftId}_$prodId",
                draftId = draftId,
                productId = prodId,
                actualQty = qty,
                systemQtyAtCount = state.systemQtyAtCount,
                countedAt = state.countedAt,
                updatedAt = state.updatedAt
            )
        }
        return draft to items
    }

    // Auto-save draft changes with debounce once initial prompt is resolved
    val countedItemsSnapshot by remember {
        derivedStateOf {
            countsMap.entries.mapNotNull { (id, st) ->
                st.parsedQty?.let { qty -> Triple(id, qty, st.updatedAt) }
            }
        }
    }
    LaunchedEffect(
        initialCheckDone,
        countedItemsSnapshot,
        title,
        notes,
        selectedCategoryId,
        searchQuery,
        filterMode
    ) {
        if (!initialCheckDone) return@LaunchedEffect
        if (countsMap.values.any { it.parsedQty != null } || loadedFromDraft) {
            val (draft, items) = buildDraftEntities()
            if (items.isNotEmpty() || loadedFromDraft) {
                viewModel.scheduleSaveInventoryDraft(draft, items)
            }
        }
    }

    val validCountedLines by remember {
        derivedStateOf {
            countsMap.entries.mapNotNull { (prodId, st) ->
                val qty = st.parsedQty ?: return@mapNotNull null
                InventoryCountLineInput(
                    productId = prodId,
                    actualQty = qty,
                    systemQtyAtCount = st.systemQtyAtCount,
                    countedAt = st.countedAt
                )
            }
        }
    }

    val countedCount = validCountedLines.size
    val totalCount = products.size
    val varianceCount by remember {
        derivedStateOf {
            validCountedLines.count { line ->
                abs(UnitPolicy.roundQty(line.actualQty - line.systemQtyAtCount)) > UnitPolicy.QTY_EPSILON
            }
        }
    }

    val hasUnsavedWork = validCountedLines.isNotEmpty() || loadedFromDraft

    fun handleCloseRequested() {
        if (isApproving) return
        if (hasUnsavedWork) {
            showExitPrompt = true
        } else {
            onDismiss()
        }
    }

    BackHandler(enabled = !showReviewDialog && !showBarcodeScanner && productForManualScanQty == null && pendingResumeDraft == null) {
        handleCloseRequested()
    }

    fun updateProductCountInput(product: ProductEntity, rawInput: String) {
        val sanitized = UnitPolicy.sanitizeDecimalFieldInput(rawInput, product.allowDecimalQty)
        if (sanitized.isEmpty()) {
            countsMap.remove(product.id)
            pendingCountAttemptId = UUID.randomUUID().toString()
            return
        }
        val now = System.currentTimeMillis()
        val existing = countsMap[product.id]
        val parsed = UnitPolicy.parseQtyOrNull(sanitized, product.allowDecimalQty)
        countsMap[product.id] = CountedLineState(
            inputText = sanitized,
            parsedQty = parsed,
            systemQtyAtCount = existing?.systemQtyAtCount ?: UnitPolicy.roundQty(product.currentStock),
            countedAt = existing?.countedAt ?: now,
            updatedAt = now
        )
        pendingCountAttemptId = UUID.randomUUID().toString()
    }

    fun setProductCountNumeric(product: ProductEntity, newQty: Double) {
        val rounded = UnitPolicy.roundQty(newQty.coerceAtLeast(0.0))
        val formatted = UnitPolicy.formatQty(rounded)
        val now = System.currentTimeMillis()
        val existing = countsMap[product.id]
        countsMap[product.id] = CountedLineState(
            inputText = formatted,
            parsedQty = rounded,
            systemQtyAtCount = existing?.systemQtyAtCount ?: UnitPolicy.roundQty(product.currentStock),
            countedAt = existing?.countedAt ?: now,
            updatedAt = now
        )
        pendingCountAttemptId = UUID.randomUUID().toString()
    }

    val filteredProducts = remember(products, selectedCategoryId, searchQuery, filterMode, countsMap.toMap()) {
        val q = searchQuery.trim()
        products.filter { prod ->
            val matchCat = selectedCategoryId == null || prod.categoryId == selectedCategoryId
            val matchSearch = q.isEmpty() ||
                prod.name.contains(q, ignoreCase = true) ||
                prod.barcode.contains(q, ignoreCase = true) ||
                prod.sku.contains(q, ignoreCase = true)
            val line = countsMap[prod.id]
            val parsed = line?.parsedQty
            val matchFilter = when (filterMode) {
                CountFilterMode.ALL -> true
                CountFilterMode.UNCOUNTED -> parsed == null
                CountFilterMode.COUNTED -> parsed != null
                CountFilterMode.VARIANCE -> parsed != null &&
                    abs(UnitPolicy.roundQty(parsed - line.systemQtyAtCount)) > UnitPolicy.QTY_EPSILON
            }
            matchCat && matchSearch && matchFilter
        }
    }

    val filtersCleared = selectedCategoryId == null && searchQuery.isBlank() && filterMode == CountFilterMode.ALL

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("actual_stock_count_sheet"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "الجرد الفعلي للمخزون",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "تم جرد $countedCount من $totalCount صنف" +
                            if (varianceCount > 0) " • فروقات: $varianceCount" else "",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("inventory_count_progress_text")
                    )
                    Text(
                        text = "الجرد الفعلي يشمل المخزون القابل للبيع فقط (التالف منفصل).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { handleCloseRequested() },
                    enabled = !isApproving,
                    modifier = Modifier.testTag("inventory_count_close_btn")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق الجرد")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Progress Bar
            LinearProgressIndicator(
                progress = { if (totalCount > 0) countedCount.toFloat() / totalCount.toFloat() else 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Search + Barcode Scanner Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("بحث بالاسم، الباركود، SKU...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "مسح البحث")
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inventory_count_search_input"),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                FilledTonalIconButton(
                    onClick = {
                        scannerBannerMsg = null
                        showBarcodeScanner = true
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(50.dp)
                        .testTag("inventory_count_scan_btn")
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود للجرد")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Status Filter Chips
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CountFilterMode.entries) { mode ->
                    val chipCount = when (mode) {
                        CountFilterMode.ALL -> totalCount
                        CountFilterMode.UNCOUNTED -> (totalCount - countedCount).coerceAtLeast(0)
                        CountFilterMode.COUNTED -> countedCount
                        CountFilterMode.VARIANCE -> varianceCount
                    }
                    FilterChip(
                        selected = filterMode == mode,
                        onClick = { filterMode = mode },
                        label = { Text("${mode.labelAr} ($chipCount)") },
                        modifier = Modifier.testTag("count_filter_${mode.name.lowercase()}")
                    )
                }
            }

            // Category Filter Chips (if any categories exist)
            if (categories.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = selectedCategoryId == null,
                            onClick = { selectedCategoryId = null },
                            label = { Text("كل التصنيفات") }
                        )
                    }
                    items(categories, key = { it.id }) { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = {
                                selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id
                            },
                            label = { Text(cat.name) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (filteredProducts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "لا توجد أصناف مطابقة للفلتر الحالي",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredProducts, key = { it.id }, contentType = { "count_row" }) { prod ->
                        val lineState = countsMap[prod.id]
                        val parsedActual = lineState?.parsedQty
                        val sysQty = lineState?.systemQtyAtCount ?: UnitPolicy.roundQty(prod.currentStock)
                        val variance = if (parsedActual != null) UnitPolicy.roundQty(parsedActual - sysQty) else null

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("count_product_card_${prod.id}"),
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    parsedActual == null -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    variance != null && abs(variance) > UnitPolicy.QTY_EPSILON -> Color(0xFFFFF8E1)
                                    else -> Color(0xFFE8F5E9).copy(alpha = 0.7f)
                                }
                            )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = prod.name,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.bodyLarge
                                            )
                                            if (prod.allowDecimalQty) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = MaterialTheme.colorScheme.primaryContainer
                                                ) {
                                                    Text(
                                                        text = "كسور",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = "المسجل${if (lineState != null) " عند الجرد" else ""}: ${UnitPolicy.formatQty(sysQty)} ${prod.unit}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    // Variance / Status Pill
                                    if (parsedActual == null) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Text(
                                                text = "غير مجرود",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    } else {
                                        val varVal = variance ?: 0.0
                                        val varColor = when {
                                            varVal > UnitPolicy.QTY_EPSILON -> Color(0xFF2E7D32)
                                            varVal < -UnitPolicy.QTY_EPSILON -> Color(0xFFD32F2F)
                                            else -> MaterialTheme.colorScheme.primary
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = varColor.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = if (abs(varVal) <= UnitPolicy.QTY_EPSILON) "متطابق ✓"
                                                else "فرق: ${UnitPolicy.formatSignedQty(varVal)} ${prod.unit}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = varColor,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    // Step -1 button (minimum 48.dp touch target)
                                    FilledTonalIconButton(
                                        onClick = {
                                            val cur = parsedActual ?: 0.0
                                            setProductCountNumeric(prod, (cur - 1.0).coerceAtLeast(0.0))
                                        },
                                        modifier = Modifier.testTag("count_minus_${prod.id}")
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "إنقاص 1")
                                    }

                                    OutlinedTextField(
                                        value = lineState?.inputText.orEmpty(),
                                        onValueChange = { updateProductCountInput(prod, it) },
                                        placeholder = { Text("غير مجرود (${prod.unit})") },
                                        suffix = { Text(prod.unit, fontSize = 11.sp) },
                                        trailingIcon = {
                                            if (lineState != null) {
                                                IconButton(
                                                    onClick = {
                                                        countsMap.remove(prod.id)
                                                        pendingCountAttemptId = UUID.randomUUID().toString()
                                                    },
                                                    modifier = Modifier.testTag("count_clear_${prod.id}")
                                                ) {
                                                    Icon(Icons.Default.Backspace, contentDescription = "إعادة كغير مجرود", modifier = Modifier.size(18.dp))
                                                }
                                            }
                                        },
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = if (prod.allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                                        ),
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("count_input_${prod.id}"),
                                        shape = RoundedCornerShape(10.dp)
                                    )

                                    // Step +1 button (minimum 48.dp touch target)
                                    FilledTonalIconButton(
                                        onClick = {
                                            val cur = parsedActual ?: 0.0
                                            setProductCountNumeric(prod, cur + 1.0)
                                        },
                                        modifier = Modifier.testTag("count_plus_${prod.id}")
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "زيادة 1")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Footer Actions: Save Draft + Review & Approve
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val (draft, items) = buildDraftEntities()
                            viewModel.saveInventoryDraftNow(draft, items)
                            viewModel.showMessage("تم حفظ مسودة الجرد (${items.size} صنف)")
                            onDismiss()
                        }
                    },
                    enabled = !isApproving && validCountedLines.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_inventory_draft_btn")
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("حفظ المسودة")
                }

                Button(
                    onClick = {
                        if (validCountedLines.isEmpty()) {
                            viewModel.showMessage("يرجى جرد صنف واحد على الأقل قبل الاعتماد")
                            return@Button
                        }
                        approvalErrorMsg = null
                        includeUncountedAsZero = false
                        isLoadingPostChanges = true
                        showReviewDialog = true
                        scope.launch {
                            postCountChanges = runCatching {
                                viewModel.getPostCountStockChanges(validCountedLines)
                            }.getOrDefault(emptyMap())
                            isLoadingPostChanges = false
                        }
                    },
                    enabled = !isApproving && validCountedLines.isNotEmpty(),
                    modifier = Modifier
                        .weight(1.5f)
                        .testTag("review_inventory_count_btn")
                ) {
                    Icon(Icons.Default.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مراجعة واعتماد ($countedCount)")
                }
            }
        }
    }

    // Resume Existing Draft Dialog
    pendingResumeDraft?.let { (existingDraft, existingItems) ->
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Icon(Icons.Default.RestorePage, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("توجد مسودة جرد سابقة", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "توجد مسودة جرد غير معتمدة تحتوي على ${existingItems.size} صنفاً مجروداً. هل تريد متابعتها أم حذفها والبدء من جديد؟"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        draftId = existingDraft.id
                        draftCreatedAt = existingDraft.createdAt
                        title = existingDraft.title.ifBlank { "اعتماد جرد المخزن الدوري" }
                        notes = existingDraft.notes
                        selectedCategoryId = existingDraft.categoryId
                        searchQuery = existingDraft.searchQuery
                        filterMode = runCatching { CountFilterMode.valueOf(existingDraft.filterMode) }
                            .getOrDefault(CountFilterMode.ALL)
                        countsMap.clear()
                        for (item in existingItems) {
                            countsMap[item.productId] = CountedLineState(
                                inputText = UnitPolicy.formatQty(item.actualQty),
                                parsedQty = UnitPolicy.roundQty(item.actualQty),
                                systemQtyAtCount = UnitPolicy.roundQty(item.systemQtyAtCount),
                                countedAt = item.countedAt,
                                updatedAt = item.updatedAt
                            )
                        }
                        loadedFromDraft = true
                        pendingResumeDraft = null
                        initialCheckDone = true
                    },
                    modifier = Modifier.testTag("resume_draft_btn")
                ) {
                    Text("متابعة المسودة")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        viewModel.discardInventoryDraft(existingDraft.id)
                        loadedFromDraft = false
                        pendingResumeDraft = null
                        initialCheckDone = true
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("discard_existing_draft_btn")
                ) {
                    Text("حذفها والبدء من جديد")
                }
            }
        )
    }

    // Back / Close Confirmation Dialog
    if (showExitPrompt) {
        AlertDialog(
            onDismissRequest = { showExitPrompt = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFED6C02)) },
            title = { Text("حفظ أم تجاهل مسودة الجرد؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("لديك $countedCount صنف مجرود لم يتم اعتماده بعد. يمكنك حفظ المسودة للعودة لاحقاً أو تجاهلها.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val (draft, items) = buildDraftEntities()
                            viewModel.saveInventoryDraftNow(draft, items)
                            showExitPrompt = false
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("exit_save_draft_btn")
                ) {
                    Text("حفظ المسودة والخروج")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            viewModel.discardInventoryDraft(draftId)
                            showExitPrompt = false
                            onDismiss()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("exit_discard_draft_btn")
                    ) {
                        Text("تجاهل وحذف")
                    }
                    TextButton(onClick = { showExitPrompt = false }) {
                        Text("متابعة")
                    }
                }
            }
        )
    }

    // In-Session Barcode Scanner with +1 Auto vs Manual Mode Toggle + Clear Unknown Error
    if (showBarcodeScanner) {
        Dialog(
            onDismissRequest = { showBarcodeScanner = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                BarcodeScannerDialog(
                    products = products,
                    onProductFound = null,
                    onBarcodeScanned = { scannedCode ->
                        val cleaned = scannedCode.trim()
                        val match = products.find {
                            it.barcode.equals(cleaned, ignoreCase = true) ||
                                it.sku.equals(cleaned, ignoreCase = true)
                        }
                        if (match == null) {
                            scannerBannerMsg = false to "لا يوجد صنف مخزني مسجل بهذا الباركود ($cleaned)"
                        } else if (scannerAutoIncrement) {
                            val currentQty = countsMap[match.id]?.parsedQty ?: 0.0
                            val nextQty = UnitPolicy.roundQty(currentQty + 1.0)
                            setProductCountNumeric(match, nextQty)
                            scannerBannerMsg = true to "✓ ${match.name}: تم الجرد إلى ${UnitPolicy.formatQty(nextQty)} ${match.unit}"
                        } else {
                            scannerBannerMsg = true to "✓ تم العثور على: ${match.name}"
                            productForManualScanQty = match
                            showBarcodeScanner = false
                        }
                    },
                    onDismiss = { showBarcodeScanner = false }
                )

                // Floating Mode Toggle + Feedback Banner on top of Scanner
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        tonalElevation = 4.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("وضع المسح:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            FilterChip(
                                selected = scannerAutoIncrement,
                                onClick = { scannerAutoIncrement = true },
                                label = { Text("+1 تلقائياً", fontSize = 11.sp) },
                                modifier = Modifier.testTag("scanner_mode_auto_inc")
                            )
                            FilterChip(
                                selected = !scannerAutoIncrement,
                                onClick = { scannerAutoIncrement = false },
                                label = { Text("إدخال يدوي", fontSize = 11.sp) },
                                modifier = Modifier.testTag("scanner_mode_manual")
                            )
                        }
                    }

                    scannerBannerMsg?.let { (isOk, msg) ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isOk) Color(0xFF1B5E20) else Color(0xFFB71C1C),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("scanner_feedback_banner")
                        ) {
                            Text(
                                text = msg,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // Manual quantity dialog after barcode scan when scannerAutoIncrement == false
    productForManualScanQty?.let { scannedProd ->
        val existingQty = countsMap[scannedProd.id]?.parsedQty ?: UnitPolicy.roundQty(scannedProd.currentStock)
        QuantityInputDialog(
            currentQuantity = existingQty,
            title = "جرد: ${scannedProd.name}",
            unit = scannedProd.unit,
            allowDecimals = scannedProd.allowDecimalQty,
            minQuantity = 0.0,
            maxStock = null,
            allowExceedStock = true,
            onDismiss = { productForManualScanQty = null },
            onConfirm = { newQty ->
                setProductCountNumeric(scannedProd, newQty)
                productForManualScanQty = null
            }
        )
    }

    // Pre-Approval Review Dialog
    if (showReviewDialog) {
        val uncountedProducts = remember(products, countsMap.toMap()) {
            products.filter { countsMap[it.id]?.parsedQty == null }
        }
        val effectiveLines = remember(validCountedLines, includeUncountedAsZero, uncountedProducts) {
            if (!includeUncountedAsZero) {
                validCountedLines
            } else {
                val now = System.currentTimeMillis()
                validCountedLines + uncountedProducts.map { prod ->
                    InventoryCountLineInput(
                        productId = prod.id,
                        actualQty = 0.0,
                        systemQtyAtCount = UnitPolicy.roundQty(prod.currentStock),
                        countedAt = now
                    )
                }
            }
        }
        val totalVarianceQty = remember(effectiveLines) {
            UnitPolicy.roundQty(effectiveLines.sumOf { UnitPolicy.roundQty(it.actualQty - it.systemQtyAtCount) })
        }
        val totalVarianceCost = remember(effectiveLines, productsById) {
            var acc = 0.0
            for (line in effectiveLines) {
                val prod = productsById[line.productId] ?: continue
                val delta = UnitPolicy.roundQty(line.actualQty - line.systemQtyAtCount)
                acc = round2(acc + round2(delta * prod.buyPrice))
            }
            acc
        }

        Dialog(
            onDismissRequest = { if (!isApproving) showReviewDialog = false },
            properties = DialogProperties(dismissOnBackPress = !isApproving, dismissOnClickOutside = !isApproving)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .dialogMaxWidth()
                    .fillMaxHeight(0.88f)
                    .testTag("inventory_review_dialog")
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("مراجعة قبل الاعتماد النهائي", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        IconButton(onClick = { if (!isApproving) showReviewDialog = false }, enabled = !isApproving) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق المراجعة")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("عنوان جلسة الجرد") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Summary Card
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الأصناف المشمولة بالاعتماد:", style = MaterialTheme.typography.bodySmall)
                                Text("${effectiveLines.size} صنف", fontWeight = FontWeight.Bold)
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الأصناف غير المجرودة:", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    if (includeUncountedAsZero) "${uncountedProducts.size} (ستُصفّر)" else "${uncountedProducts.size} (لن تُمس)",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("إجمالي فروقات الكميات:", style = MaterialTheme.typography.bodySmall)
                                Text(UnitPolicy.formatSignedQty(totalVarianceQty), fontWeight = FontWeight.Bold)
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("قيمة الفروقات بالتكلفة:", style = MaterialTheme.typography.bodySmall)
                                Text(String.format(java.util.Locale.US, "%.2f %s", totalVarianceCost, currency), fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (isLoadingPostChanges) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (postCountChanges.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFFFF3E0),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("post_count_changes_warning")
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "⚠️ تنبيه: حدثت حركات مخزون بعد وقت الجرد لـ ${postCountChanges.size} صنف (سيتم حفظها وتطبيق الجرد كفرق نسبي):",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFE65100)
                                )
                                postCountChanges.values.take(5).forEach { info ->
                                    val pName = productsById[info.productId]?.name ?: info.productId
                                    Text(
                                        text = "• $pName: تغيّر بـ ${UnitPolicy.formatSignedQty(info.netChangeAfterCount)} (الحالي: ${UnitPolicy.formatQty(info.currentSystemStock)})",
                                        fontSize = 11.sp,
                                        color = Color(0xFFBF360C)
                                    )
                                }
                            }
                        }
                    }

                    if (uncountedProducts.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "اعتبر غير المجرود صفرًا (${uncountedProducts.size} صنف)",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = if (filtersCleared) "يتطلب تأكيداً إضافياً لتصفير الأصناف غير المجرودة."
                                            else "امسح الفلاتر والبحث أولاً لتفعيل هذا الخيار.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = includeUncountedAsZero,
                                        enabled = filtersCleared && !isApproving,
                                        onCheckedChange = { checked ->
                                            if (checked) {
                                                showZeroUncountedConfirmDialog = true
                                            } else {
                                                includeUncountedAsZero = false
                                                pendingCountAttemptId = UUID.randomUUID().toString()
                                            }
                                        },
                                        modifier = Modifier.testTag("include_uncounted_zero_switch")
                                    )
                                }
                            }
                        }
                    }

                    approvalErrorMsg?.let { err ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(effectiveLines, key = { it.productId }) { line ->
                            val prod = productsById[line.productId]
                            val delta = UnitPolicy.roundQty(line.actualQty - line.systemQtyAtCount)
                            val postChange = postCountChanges[line.productId]
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(prod?.name ?: line.productId, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text(
                                            text = "نظام: ${UnitPolicy.formatQty(line.systemQtyAtCount)} ← فعلي: ${UnitPolicy.formatQty(line.actualQty)} ${prod?.unit.orEmpty()}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (postChange != null) {
                                            Text(
                                                text = "حركات بعد الجرد: ${UnitPolicy.formatSignedQty(postChange.netChangeAfterCount)}",
                                                fontSize = 10.sp,
                                                color = Color(0xFFE65100),
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (abs(delta) <= UnitPolicy.QTY_EPSILON) "0" else UnitPolicy.formatSignedQty(delta),
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            delta > UnitPolicy.QTY_EPSILON -> Color(0xFF2E7D32)
                                            delta < -UnitPolicy.QTY_EPSILON -> Color(0xFFD32F2F)
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showReviewDialog = false },
                            enabled = !isApproving,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("رجوع للتعديل")
                        }
                        Button(
                            onClick = {
                                approvalErrorMsg = null
                                viewModel.approveInventoryCountLines(
                                    lines = effectiveLines,
                                    title = title.trim().ifBlank { "اعتماد جرد المخزن الدوري" },
                                    notes = notes.trim(),
                                    countId = pendingCountAttemptId,
                                    draftIdToDelete = draftId,
                                    categoryId = selectedCategoryId,
                                    onError = { err -> approvalErrorMsg = err },
                                    onSuccess = {
                                        showReviewDialog = false
                                        onDismiss()
                                    }
                                )
                            },
                            enabled = !isApproving && effectiveLines.isNotEmpty(),
                            modifier = Modifier
                                .weight(1.6f)
                                .testTag("confirm_approve_inventory_count_btn")
                        ) {
                            if (isApproving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(if (isApproving) "جاري الاعتماد..." else "اعتماد الجرد النهائي")
                        }
                    }
                }
            }
        }
    }

    // Second Explicit Confirmation for "اعتبر غير المجرود صفرًا"
    if (showZeroUncountedConfirmDialog) {
        val uncountedCount = products.count { countsMap[it.id]?.parsedQty == null }
        AlertDialog(
            onDismissRequest = { showZeroUncountedConfirmDialog = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFD32F2F)) },
            title = { Text("تأكيد تصفير غير المجرود", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "تنبيه هام: يوجد $uncountedCount صنف لم يتم جرده. عند تفعيل هذا الخيار ستُسجَّل كميتها الفعلية = 0 وسيتم خصم أرصدتها كعجز عند الاعتماد. هل أنت متأكد؟"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        includeUncountedAsZero = true
                        pendingCountAttemptId = UUID.randomUUID().toString()
                        showZeroUncountedConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_zero_uncounted_btn")
                ) {
                    Text("نعم، صفّر غير المجرود")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showZeroUncountedConfirmDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
}
