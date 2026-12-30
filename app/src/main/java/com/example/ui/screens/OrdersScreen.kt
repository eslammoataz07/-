package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomJobMaterialInput
import com.example.data.model.ItemType
import com.example.data.model.OrderDepositCancelAction
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.OrderItemMaterialEntity
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SaleItemMaterialEntity
import com.example.data.model.ShipmentEntity
import com.example.data.model.StoreSettingsEntity
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatusBadge
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import com.example.util.OrderDiscountCalculator
import com.example.util.OrderDiscountMode
import com.example.util.ShareHelper
import com.example.util.formatCurrencyAmount
import com.example.util.invoice.EGYPT_GOVERNORATES
import com.example.util.invoice.PaperSpec
import com.example.util.invoice.PrintCoordinator
import com.example.util.invoice.WaybillDocument
import com.example.util.invoice.WaybillPrintableDocument
import com.example.util.invoice.WaybillRenderer
import com.example.util.invoice.defaultCodAmount
import com.example.util.invoice.formatWhatsAppShippingMessage
import com.example.util.invoice.parseShippingCompaniesJson
import com.example.util.invoice.resolveTrackingUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current

    val totalOrdersCount by viewModel.totalOrdersCount.collectAsStateWithLifecycle()
    val products by viewModel.products.collectAsStateWithLifecycle()
    val activeMaterials by viewModel.activeMaterials.collectAsStateWithLifecycle()
    val customers by viewModel.customers.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isOrderSaving by viewModel.isOrderSaving.collectAsStateWithLifecycle()
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val showProductThumbs = (settings?.mediaEnabled == true) && showThumbsInPos
    val canApplyDiscount = currentUser?.hasPermission(Permissions.POS_DISCOUNT) == true
    val canChangePriceTier = currentUser?.hasPermission(Permissions.POS_PRICE_TIER) == true
    val canManageCustomers = currentUser?.hasPermission(Permissions.CUSTOMERS_MANAGE) == true
    val canManageOrders = currentUser?.hasPermission(Permissions.ORDERS_MANAGE) == true
    val canOverrideReservedStock = currentUser?.hasPermission(Permissions.INVENTORY_ADJUST) == true
    val currency = settings?.currencySymbol ?: "ج.م"
    val scope = rememberCoroutineScope()

    var selectedStatusFilter by remember { mutableStateOf<String?>("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var selectedDatePreset by remember { mutableStateOf("ALL") }
    var customStartTimeMs by remember { mutableStateOf<Long?>(null) }
    var customEndTimeMs by remember { mutableStateOf<Long?>(null) }
    var showDateRangeDialog by remember { mutableStateOf(false) }
    var showDateMenu by remember { mutableStateOf(false) }
    var selectedGovernorate by remember { mutableStateOf("") }
    var showGovernorateMenu by remember { mutableStateOf(false) }
    var selectedShippingCompany by remember { mutableStateOf("") }
    var showCompanyMenu by remember { mutableStateOf(false) }
    var ordersLimit by remember { mutableIntStateOf(50) }
    var showCreateOrderDialog by remember { mutableStateOf(false) }
    var editingOrderPayload by remember {
        mutableStateOf<Triple<OrderEntity, List<OrderItemEntity>, Map<String, List<CustomJobMaterialInput>>>?>(null)
    }
    var pendingReservedOverride by remember {
        mutableStateOf<Pair<String, () -> Unit>?>(null)
    }
    var viewingOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var shipmentDialogOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var promptWaybillForOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var deliverDialogOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var cancelDialogOrder by remember { mutableStateOf<OrderEntity?>(null) }

    val distinctGovernorates by viewModel.getDistinctShipmentGovernorates().collectAsStateWithLifecycle(initialValue = emptyList())
    val distinctCompanies by viewModel.getDistinctShippingCompanies().collectAsStateWithLifecycle(initialValue = emptyList())
    val configuredCompanies = remember(settings?.shippingCompaniesJson) {
        parseShippingCompaniesJson(settings?.shippingCompaniesJson.orEmpty()).map { it.name.trim() }.filter { it.isNotBlank() }
    }
    val governorateOptions = remember(distinctGovernorates) {
        (distinctGovernorates + EGYPT_GOVERNORATES).map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }
    val shippingCompanyOptions = remember(distinctCompanies, configuredCompanies) {
        (distinctCompanies + configuredCompanies).map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }

    val (filterStartTimeMs, filterEndTimeMs) = remember(selectedDatePreset, customStartTimeMs, customEndTimeMs) {
        resolveOrderDateFilterRange(selectedDatePreset, customStartTimeMs, customEndTimeMs)
    }

    val effectiveStatus = selectedStatusFilter ?: "ALL"
    val trimmedQuery = searchQuery.trim()
    LaunchedEffect(effectiveStatus, trimmedQuery, filterStartTimeMs, filterEndTimeMs, selectedGovernorate, selectedShippingCompany) {
        ordersLimit = 50
    }

    val pagedOrdersFlow = remember(
        effectiveStatus, trimmedQuery, ordersLimit, filterStartTimeMs, filterEndTimeMs, selectedGovernorate, selectedShippingCompany
    ) {
        viewModel.getOrdersPaged(
            statusFilter = effectiveStatus,
            query = trimmedQuery,
            limit = ordersLimit,
            startTimeMs = filterStartTimeMs,
            endTimeMs = filterEndTimeMs,
            governorate = selectedGovernorate,
            shippingCompany = selectedShippingCompany
        )
    }
    val matchingOrdersCountFlow = remember(
        effectiveStatus, trimmedQuery, filterStartTimeMs, filterEndTimeMs, selectedGovernorate, selectedShippingCompany
    ) {
        viewModel.getOrdersMatchingCount(
            statusFilter = effectiveStatus,
            query = trimmedQuery,
            startTimeMs = filterStartTimeMs,
            endTimeMs = filterEndTimeMs,
            governorate = selectedGovernorate,
            shippingCompany = selectedShippingCompany
        )
    }
    val statusCountsFlow = remember(
        trimmedQuery, filterStartTimeMs, filterEndTimeMs, selectedGovernorate, selectedShippingCompany
    ) {
        viewModel.getOrderStatusCounts(
            query = trimmedQuery,
            startTimeMs = filterStartTimeMs,
            endTimeMs = filterEndTimeMs,
            governorate = selectedGovernorate,
            shippingCompany = selectedShippingCompany
        )
    }
    val filteredOrders by pagedOrdersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val matchingOrdersCount by matchingOrdersCountFlow.collectAsStateWithLifecycle(initialValue = 0)
    val statusCounts by statusCountsFlow.collectAsStateWithLifecycle(initialValue = com.example.data.local.dao.OrderStatusCounts())

    val visibleOrderIds = remember(filteredOrders) { filteredOrders.map { it.id } }
    val visibleShipmentsFlow = remember(visibleOrderIds) {
        viewModel.getShipmentsForOrderIds(visibleOrderIds)
    }
    val visibleShipments by visibleShipmentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val shipmentsByOrderId = remember(visibleShipments) {
        visibleShipments.associateBy { it.orderId }
    }
    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)
    val hasActiveExtraFilters = selectedDatePreset != "ALL" || selectedGovernorate.isNotBlank() || selectedShippingCompany.isNotBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إدارة الطلبات (أونلاين)", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        floatingActionButton = {
            FabSafeAnimatedVisibility(visible = fabVisible) {
                FloatingActionButton(
                    onClick = { showCreateOrderDialog = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("add_order_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "طلب جديد")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("orders_screen")
        ) {
            // Search Input
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("بحث برقم الطلب، اسم العميل، الهاتف...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth().testTag("order_search_input"),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Status Filter Tabs
            val statusFilters = listOf(
                "ALL" to "الكل (${if (hasActiveExtraFilters || trimmedQuery.isNotBlank()) statusCounts.totalCount else totalOrdersCount})",
                OrderStatus.NEW.name to "🆕 جديد (${statusCounts.newCount})",
                OrderStatus.PREPARING.name to "⚙️ قيد التجهيز (${statusCounts.preparingCount})",
                OrderStatus.SHIPPED.name to "🚚 تم الشحن (${statusCounts.shippedCount})",
                OrderStatus.DELIVERED.name to "✅ تم التسليم (${statusCounts.deliveredCount})",
                OrderStatus.CANCELLED.name to "❌ ملغي (${statusCounts.cancelledCount})",
                OrderStatus.RETURNED.name to "↩️ مرتجع (${statusCounts.returnedCount})"
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(statusFilters, key = { it.first }) { (statusKey, label) ->
                    FilterChip(
                        selected = selectedStatusFilter == statusKey,
                        onClick = { selectedStatusFilter = statusKey },
                        label = { Text(label) },
                        modifier = Modifier.testTag("order_status_filter_$statusKey")
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Secondary Room Filters: Date, Governorate, Shipping Company
            val dateChipLabel = when (selectedDatePreset) {
                "TODAY" -> "اليوم"
                "LAST_7_DAYS" -> "آخر 7 أيام"
                "THIS_MONTH" -> "هذا الشهر"
                "LAST_30_DAYS" -> "آخر 30 يوم"
                "CUSTOM" -> {
                    val sdf = SimpleDateFormat("MM/dd", Locale.US)
                    val s = customStartTimeMs?.let { sdf.format(Date(it)) } ?: "…"
                    val e = customEndTimeMs?.let { sdf.format(Date(it)) } ?: "…"
                    "$s - $e"
                }
                else -> "التاريخ"
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                item(key = "filter_date") {
                    Box {
                        FilterChip(
                            selected = selectedDatePreset != "ALL",
                            onClick = { showDateMenu = true },
                            leadingIcon = { Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(dateChipLabel, fontSize = 12.sp) },
                            modifier = Modifier.testTag("order_filter_date_chip")
                        )
                        DropdownMenu(expanded = showDateMenu, onDismissRequest = { showDateMenu = false }) {
                            listOf(
                                "ALL" to "كل التواريخ",
                                "TODAY" to "اليوم",
                                "LAST_7_DAYS" to "آخر 7 أيام",
                                "THIS_MONTH" to "هذا الشهر",
                                "LAST_30_DAYS" to "آخر 30 يوم"
                            ).forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        selectedDatePreset = key
                                        customStartTimeMs = null
                                        customEndTimeMs = null
                                        showDateMenu = false
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("نطاق مخصص...") },
                                onClick = {
                                    showDateMenu = false
                                    showDateRangeDialog = true
                                }
                            )
                        }
                    }
                }

                item(key = "filter_gov") {
                    Box {
                        FilterChip(
                            selected = selectedGovernorate.isNotBlank(),
                            onClick = { showGovernorateMenu = true },
                            leadingIcon = { Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(selectedGovernorate.ifBlank { "المحافظة" }, fontSize = 12.sp) },
                            modifier = Modifier.testTag("order_filter_governorate_chip")
                        )
                        DropdownMenu(
                            expanded = showGovernorateMenu,
                            onDismissRequest = { showGovernorateMenu = false },
                            modifier = Modifier.heightIn(max = 320.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text("كل المحافظات") },
                                onClick = {
                                    selectedGovernorate = ""
                                    showGovernorateMenu = false
                                }
                            )
                            HorizontalDivider()
                            governorateOptions.forEach { gov ->
                                DropdownMenuItem(
                                    text = { Text(gov) },
                                    onClick = {
                                        selectedGovernorate = gov
                                        showGovernorateMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                item(key = "filter_company") {
                    Box {
                        FilterChip(
                            selected = selectedShippingCompany.isNotBlank(),
                            onClick = { showCompanyMenu = true },
                            leadingIcon = { Icon(Icons.Default.LocalShipping, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(selectedShippingCompany.ifBlank { "شركة الشحن" }, fontSize = 12.sp) },
                            modifier = Modifier.testTag("order_filter_company_chip")
                        )
                        DropdownMenu(
                            expanded = showCompanyMenu,
                            onDismissRequest = { showCompanyMenu = false },
                            modifier = Modifier.heightIn(max = 320.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text("كل الشركات") },
                                onClick = {
                                    selectedShippingCompany = ""
                                    showCompanyMenu = false
                                }
                            )
                            if (shippingCompanyOptions.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("لا توجد شركات مسجلة", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    onClick = { showCompanyMenu = false },
                                    enabled = false
                                )
                            } else {
                                HorizontalDivider()
                                shippingCompanyOptions.forEach { company ->
                                    DropdownMenuItem(
                                        text = { Text(company) },
                                        onClick = {
                                            selectedShippingCompany = company
                                            showCompanyMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (hasActiveExtraFilters) {
                    item(key = "filter_clear") {
                        AssistChip(
                            onClick = {
                                selectedDatePreset = "ALL"
                                customStartTimeMs = null
                                customEndTimeMs = null
                                selectedGovernorate = ""
                                selectedShippingCompany = ""
                            },
                            label = { Text("مسح الفلاتر", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("order_filter_clear_chip")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Compact Return Rate Banner
            val returnRateFormatted = String.format(Locale.US, "%.1f", statusCounts.returnRatePercent)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (statusCounts.returnedCount > 0) Color(0xFFFBE9E7) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth().testTag("orders_return_rate_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "نسبة المرتجعات: $returnRateFormatted%",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (statusCounts.returnedCount > 0) Color(0xFFBF360C) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("orders_return_rate_text")
                    )
                    Text(
                        text = "مرتجع: ${statusCounts.returnedCount} • مسلّم: ${statusCounts.deliveredCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (filteredOrders.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.LocalShipping,
                    title = "لا توجد طلبات",
                    message = "سجل طلبات عملائك من واتساب وفيسبوك لمتابعة تجهيزها وشحنها وتسليمها",
                    actionText = "تسجيل طلب جديد",
                    onActionClick = { showCreateOrderDialog = true }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = fabSafeBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f).testTag("orders_lazy_column")
                ) {
                    items(filteredOrders, key = { it.id }, contentType = { "order" }) { order ->
                        val matchedCustomer = customers.find {
                            (order.customerId != null && it.id == order.customerId) ||
                                (order.customerPhone.isNotBlank() && it.phone.trim() == order.customerPhone.trim())
                        }
                        val hasShipment = shipmentsByOrderId.containsKey(order.id)
                        OrderRowCard(
                            order = order,
                            currency = currency,
                            isUnreliable = matchedCustomer?.isUnreliable == true,
                            hasShipment = hasShipment,
                            canManageOrders = canManageOrders,
                            onClick = { viewingOrder = order },
                            onEditOrder = {
                                scope.launch {
                                    val items = viewModel.getOrderItems(order.id)
                                    val matsMap = viewModel.getOrderItemMaterials(order.id)
                                        .groupBy { it.orderItemId }
                                        .mapValues { (_, list) ->
                                            list.map { m ->
                                                CustomJobMaterialInput(
                                                    materialId = m.materialId,
                                                    materialName = m.materialName,
                                                    quantity = m.quantity,
                                                    unitCost = m.unitCost,
                                                    unit = m.unit
                                                )
                                            }
                                        }
                                    editingOrderPayload = Triple(order, items, matsMap)
                                }
                            },
                            onStatusChange = { newStatus ->
                                if (order.status == OrderStatus.PREPARING.name &&
                                    newStatus == OrderStatus.SHIPPED &&
                                    !hasShipment
                                ) {
                                    promptWaybillForOrder = order
                                } else if (newStatus == OrderStatus.DELIVERED) {
                                    deliverDialogOrder = order
                                } else {
                                    try {
                                        viewModel.updateOrderStatus(order.id, newStatus)
                                    } catch (e: IllegalStateException) {
                                        viewModel.showMessage(e.message ?: "لا يمكن تحديث حالة الطلب")
                                    } catch (e: Exception) {
                                        viewModel.showMessage("حدث خطأ في تحديث الطلب: ${e.message}")
                                    }
                                }
                            },
                            onWhatsApp = {
                                val discountNote = if (order.discount > 0.005) {
                                    " (بعد خصم ${formatCurrencyAmount(order.discount)} $currency)"
                                } else ""
                                val msg = "مرحباً بك ${order.customerName}! بخصوص طلبك رقم #${com.example.util.InvoiceNumbering.format(order.orderNumber)} من ${settings?.storeName ?: "متجري"}$discountNote، إجمالي المطلوب: ${formatCurrencyAmount(order.finalAmount)} $currency."
                                com.example.util.WhatsAppLauncher.openChat(
                                    context = context,
                                    rawPhone = order.customerPhone,
                                    message = msg,
                                    defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
                                    allowEmptyPhone = false,
                                    onError = { viewModel.showMessage(it) }
                                )
                            },
                            onWaybill = {
                                shipmentDialogOrder = order
                            }
                        )
                    }
                    if (matchingOrdersCount > filteredOrders.size) {
                        item(key = "load_more_orders") {
                            OutlinedButton(
                                onClick = { ordersLimit += 50 },
                                modifier = Modifier.fillMaxWidth().testTag("load_more_orders_button")
                            ) {
                                Text("عرض المزيد (${filteredOrders.size} / $matchingOrdersCount)")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateOrderDialog) {
        CreateOrderDialog(
            products = products.filter { it.isActive },
            materials = activeMaterials,
            customers = customers,
            accounts = accounts,
            currency = currency,
            isSaving = isOrderSaving,
            canApplyDiscount = canApplyDiscount,
            canChangePriceTier = canChangePriceTier,
            canManageCustomers = canManageCustomers,
            productThumbMap = if (showProductThumbs) productThumbMap else emptyMap(),
            mediaStorage = if (showProductThumbs) viewModel.mediaStorage else null,
            onDismiss = { if (!isOrderSaving) showCreateOrderDialog = false },
            onAddNewCustomer = { newCust ->
                viewModel.saveCustomer(newCust) {}
            },
            onProceedUnreliable = { cust ->
                viewModel.logUnreliableCustomerProceed(
                    customerId = cust.id,
                    customerName = cust.name,
                    contextAction = "ORDER_CREATE"
                )
            },
            onConfirm = { newOrder, items ->
                viewModel.createOrder(
                    order = newOrder,
                    items = items,
                    onError = { err ->
                        if (canOverrideReservedStock && err.contains("المحجوز")) {
                            pendingReservedOverride = err to {
                                viewModel.createOrder(newOrder, items, allowOverbookReserved = true) {
                                    showCreateOrderDialog = false
                                }
                            }
                        }
                    }
                ) {
                    showCreateOrderDialog = false
                }
            },
            onConfirmWithMaterials = { newOrder, items, itemMaterials ->
                viewModel.createOrder(
                    order = newOrder,
                    items = items,
                    itemMaterials = itemMaterials,
                    onError = { err ->
                        if (canOverrideReservedStock && err.contains("المحجوز")) {
                            pendingReservedOverride = err to {
                                viewModel.createOrder(newOrder, items, itemMaterials, allowOverbookReserved = true) {
                                    showCreateOrderDialog = false
                                }
                            }
                        }
                    }
                ) {
                    showCreateOrderDialog = false
                }
            },
            defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        )
    }

    editingOrderPayload?.let { (orderToEdit, existingItems, existingMats) ->
        CreateOrderDialog(
            products = products.filter { it.isActive },
            materials = activeMaterials,
            customers = customers,
            accounts = accounts,
            currency = currency,
            isSaving = isOrderSaving,
            canApplyDiscount = canApplyDiscount,
            canChangePriceTier = canChangePriceTier,
            canManageCustomers = canManageCustomers,
            productThumbMap = if (showProductThumbs) productThumbMap else emptyMap(),
            mediaStorage = if (showProductThumbs) viewModel.mediaStorage else null,
            editingOrder = orderToEdit,
            initialItems = existingItems,
            initialMaterials = existingMats,
            onDismiss = { if (!isOrderSaving) editingOrderPayload = null },
            onAddNewCustomer = { newCust ->
                viewModel.saveCustomer(newCust) {}
            },
            onProceedUnreliable = { cust ->
                viewModel.logUnreliableCustomerProceed(
                    customerId = cust.id,
                    customerName = cust.name,
                    contextAction = "ORDER_EDIT"
                )
            },
            onConfirm = { updatedOrder, items ->
                viewModel.updateOrder(
                    orderId = orderToEdit.id,
                    updatedOrder = updatedOrder,
                    items = items,
                    onError = { err ->
                        if (canOverrideReservedStock && err.contains("المحجوز")) {
                            pendingReservedOverride = err to {
                                viewModel.updateOrder(orderToEdit.id, updatedOrder, items, allowOverbookReserved = true) {
                                    editingOrderPayload = null
                                }
                            }
                        }
                    }
                ) {
                    editingOrderPayload = null
                }
            },
            onConfirmWithMaterials = { updatedOrder, items, itemMaterials ->
                viewModel.updateOrder(
                    orderId = orderToEdit.id,
                    updatedOrder = updatedOrder,
                    items = items,
                    itemMaterials = itemMaterials,
                    onError = { err ->
                        if (canOverrideReservedStock && err.contains("المحجوز")) {
                            pendingReservedOverride = err to {
                                viewModel.updateOrder(orderToEdit.id, updatedOrder, items, itemMaterials, allowOverbookReserved = true) {
                                    editingOrderPayload = null
                                }
                            }
                        }
                    }
                ) {
                    editingOrderPayload = null
                }
            },
            defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        )
    }

    pendingReservedOverride?.let { (reasonText, confirmAction) ->
        AlertDialog(
            onDismissRequest = { pendingReservedOverride = null },
            title = { Text("تجاوز المخزون المحجوز", fontWeight = FontWeight.Bold) },
            text = {
                Text("$reasonText\n\nهل تريد تجاوز الحجز والمتابعة؟ سيتم تسجيل هذا التجاوز في سجل التدقيق.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingReservedOverride = null
                        confirmAction()
                    },
                    modifier = Modifier.testTag("confirm_override_reserved_stock_btn")
                ) {
                    Text("متابعة وتجاوز الحجز")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingReservedOverride = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    viewingOrder?.let { order ->
        OrderDetailsDialog(
            order = order,
            currency = currency,
            viewModel = viewModel,
            onDismiss = { viewingOrder = null },
            onUpdateStatus = { newStatus ->
                if (newStatus == OrderStatus.DELIVERED) {
                    viewingOrder = null
                    deliverDialogOrder = order
                } else {
                    try {
                        viewModel.updateOrderStatus(order.id, newStatus)
                        viewingOrder = null
                    } catch (e: IllegalStateException) {
                        viewModel.showMessage(e.message ?: "لا يمكن تحديث حالة الطلب")
                    } catch (e: Exception) {
                        viewModel.showMessage("حدث خطأ في تحديث الطلب: ${e.message}")
                    }
                }
            },
            onOpenWaybill = {
                viewingOrder = null
                shipmentDialogOrder = order
            },
            onRequestDeliver = {
                viewingOrder = null
                deliverDialogOrder = order
            },
            onRequestCancel = {
                viewingOrder = null
                cancelDialogOrder = order
            }
        )
    }

    promptWaybillForOrder?.let { targetOrder ->
        AlertDialog(
            onDismissRequest = { promptWaybillForOrder = null },
            icon = { Icon(Icons.Default.LocalShipping, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("عمل بوليصة شحن الآن؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("سيتم تحويل حالة الطلب #${com.example.util.InvoiceNumbering.format(targetOrder.orderNumber)} إلى «تم الشحن». هل تريد إعداد وطباعة بوليصة الشحن الآن؟")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val ord = targetOrder
                        promptWaybillForOrder = null
                        viewModel.updateOrderStatus(ord.id, OrderStatus.SHIPPED)
                        shipmentDialogOrder = ord.copy(status = OrderStatus.SHIPPED.name)
                    },
                    modifier = Modifier.testTag("waybill_prompt_yes_button")
                ) {
                    Text("نعم")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        val ord = targetOrder
                        promptWaybillForOrder = null
                        viewModel.updateOrderStatus(ord.id, OrderStatus.SHIPPED)
                    },
                    modifier = Modifier.testTag("waybill_prompt_later_button")
                ) {
                    Text("لاحقاً")
                }
            }
        )
    }

    shipmentDialogOrder?.let { targetOrder ->
        val latestOrder = filteredOrders.firstOrNull { it.id == targetOrder.id } ?: targetOrder
        ShipmentDialog(
            order = latestOrder,
            viewModel = viewModel,
            onDismiss = { shipmentDialogOrder = null }
        )
    }

    deliverDialogOrder?.let { targetOrder ->
        val latestOrder = filteredOrders.firstOrNull { it.id == targetOrder.id } ?: targetOrder
        OrderDeliverDialog(
            order = latestOrder,
            accounts = accounts,
            currency = currency,
            onDismiss = { deliverDialogOrder = null },
            onConfirm = { deliveryAccountId, actualShippingCost, shippingExpenseAccountId ->
                viewModel.updateOrderStatus(
                    orderId = latestOrder.id,
                    newStatus = OrderStatus.DELIVERED,
                    deliveryAccountId = deliveryAccountId,
                    actualShippingCost = actualShippingCost,
                    shippingExpenseAccountId = shippingExpenseAccountId,
                    onComplete = { deliverDialogOrder = null }
                )
            }
        )
    }

    cancelDialogOrder?.let { targetOrder ->
        val latestOrder = filteredOrders.firstOrNull { it.id == targetOrder.id } ?: targetOrder
        if (latestOrder.status == OrderStatus.SHIPPED.name && latestOrder.saleId == null) {
            ShippedOrderCancelOrReturnDialog(
                order = latestOrder,
                accounts = accounts,
                currency = currency,
                onDismiss = { cancelDialogOrder = null },
                onConfirm = { targetStatus, depositAction, refundAccountId, returnShippingCost, returnShippingAccountId ->
                    viewModel.updateOrderStatus(
                        orderId = latestOrder.id,
                        newStatus = targetStatus,
                        actualShippingCost = returnShippingCost,
                        shippingExpenseAccountId = returnShippingAccountId,
                        cancelDepositAction = depositAction,
                        cancelRefundAccountId = refundAccountId,
                        onComplete = { cancelDialogOrder = null }
                    )
                }
            )
        } else {
            CancelOrderWithDepositDialog(
                order = latestOrder,
                accounts = accounts,
                currency = currency,
                onDismiss = { cancelDialogOrder = null },
                onConfirm = { action, refundAccountId ->
                    viewModel.updateOrderStatus(
                        orderId = latestOrder.id,
                        newStatus = OrderStatus.CANCELLED,
                        cancelDepositAction = action,
                        cancelRefundAccountId = refundAccountId,
                        onComplete = { cancelDialogOrder = null }
                    )
                }
            )
        }
    }

    if (showDateRangeDialog) {
        val dateRangePickerState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = customStartTimeMs,
            initialSelectedEndDateMillis = customEndTimeMs
        )
        DatePickerDialog(
            onDismissRequest = { showDateRangeDialog = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val sUtc = dateRangePickerState.selectedStartDateMillis
                        val eUtc = dateRangePickerState.selectedEndDateMillis
                        if (sUtc != null) {
                            customStartTimeMs = utcDateMillisToLocalStartOfDay(sUtc)
                            customEndTimeMs = utcDateMillisToLocalEndOfDay(eUtc ?: sUtc)
                            selectedDatePreset = "CUSTOM"
                        }
                        showDateRangeDialog = false
                    }
                ) {
                    Text("تطبيق")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDateRangeDialog = false }) {
                    Text("إلغاء")
                }
            }
        ) {
            DateRangePicker(state = dateRangePickerState, modifier = Modifier.weight(1f))
        }
    }
}

private fun resolveOrderDateFilterRange(
    preset: String,
    customStartMs: Long?,
    customEndMs: Long?
): Pair<Long?, Long?> {
    if (preset == "ALL") return null to null
    if (preset == "CUSTOM") return customStartMs to customEndMs
    val cal = java.util.Calendar.getInstance()
    cal.set(java.util.Calendar.HOUR_OF_DAY, 23)
    cal.set(java.util.Calendar.MINUTE, 59)
    cal.set(java.util.Calendar.SECOND, 59)
    cal.set(java.util.Calendar.MILLISECOND, 999)
    val endMs = cal.timeInMillis

    val startCal = java.util.Calendar.getInstance()
    startCal.set(java.util.Calendar.HOUR_OF_DAY, 0)
    startCal.set(java.util.Calendar.MINUTE, 0)
    startCal.set(java.util.Calendar.SECOND, 0)
    startCal.set(java.util.Calendar.MILLISECOND, 0)
    when (preset) {
        "TODAY" -> Unit
        "LAST_7_DAYS" -> startCal.add(java.util.Calendar.DAY_OF_YEAR, -6)
        "LAST_30_DAYS" -> startCal.add(java.util.Calendar.DAY_OF_YEAR, -29)
        "THIS_MONTH" -> startCal.set(java.util.Calendar.DAY_OF_MONTH, 1)
    }
    return startCal.timeInMillis to endMs
}

private fun utcDateMillisToLocalStartOfDay(utcMillis: Long): Long {
    val utcCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
    utcCal.timeInMillis = utcMillis
    val localCal = java.util.Calendar.getInstance()
    localCal.set(
        utcCal.get(java.util.Calendar.YEAR),
        utcCal.get(java.util.Calendar.MONTH),
        utcCal.get(java.util.Calendar.DAY_OF_MONTH),
        0, 0, 0
    )
    localCal.set(java.util.Calendar.MILLISECOND, 0)
    return localCal.timeInMillis
}

private fun utcDateMillisToLocalEndOfDay(utcMillis: Long): Long {
    val utcCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
    utcCal.timeInMillis = utcMillis
    val localCal = java.util.Calendar.getInstance()
    localCal.set(
        utcCal.get(java.util.Calendar.YEAR),
        utcCal.get(java.util.Calendar.MONTH),
        utcCal.get(java.util.Calendar.DAY_OF_MONTH),
        23, 59, 59
    )
    localCal.set(java.util.Calendar.MILLISECOND, 999)
    return localCal.timeInMillis
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OrderRowCard(
    order: OrderEntity,
    currency: String,
    isUnreliable: Boolean = false,
    hasShipment: Boolean = false,
    canManageOrders: Boolean = false,
    onClick: () -> Unit,
    onStatusChange: (OrderStatus) -> Unit,
    onWhatsApp: () -> Unit,
    onWaybill: () -> Unit = {},
    onEditOrder: (() -> Unit)? = null
) {
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
    var showLongPressMenu by remember { mutableStateOf(false) }
    val canEditOrder = order.status == OrderStatus.NEW.name &&
        order.saleId == null &&
        !hasShipment &&
        canManageOrders &&
        onEditOrder != null

    Box(modifier = Modifier.fillMaxWidth()) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { onClick() },
                    onLongClick = { showLongPressMenu = true }
                )
                .testTag("order_card_${order.id}")
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("طلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = order.source,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                StatusBadge(
                    text = orderStatusArabicLabel(order.status),
                    color = when (order.status) {
                        OrderStatus.NEW.name -> Color(0xFF0288D1)
                        OrderStatus.PREPARING.name -> Color(0xFFFFA000)
                        OrderStatus.SHIPPED.name -> Color(0xFF7B1FA2)
                        OrderStatus.DELIVERED.name -> Color(0xFF2E7D32)
                        OrderStatus.CANCELLED.name -> Color.Red
                        OrderStatus.RETURNED.name -> Color(0xFFD84315)
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${order.customerName} • ${order.customerPhone}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                if (isUnreliable) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFFFFEBEE),
                        modifier = Modifier.testTag("order_unreliable_badge_${order.id}")
                    ) {
                        Text(
                            text = "⚠️ غير ملتزم",
                            color = Color(0xFFC62828),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (order.address.isNotBlank()) {
                Text(
                    text = "العنوان: ${order.address}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = String.format(Locale.US, "%.2f %s", order.finalAmount, currency),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text("شامل الشحن: ${formatCurrencyAmount(order.shippingCost)} $currency", style = MaterialTheme.typography.labelSmall)
                    if (order.discount > 0.005) {
                        Text(
                            text = "خصم الطلب: ${formatCurrencyAmount(order.discount)} $currency",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("order_card_discount_${order.id}")
                        )
                    }
                    if (order.depositAmount > 0.005) {
                        val depLabel = orderDepositStatusLabel(order) ?: "مسجل"
                        Text(
                            text = "عربون: ${formatCurrencyAmount(order.depositAmount)} $currency ($depLabel)",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF2E7D32),
                            modifier = Modifier.testTag("order_card_deposit_${order.id}")
                        )
                    }
                    if (order.actualShippingCost != null && order.actualShippingCost > 0.005) {
                        Text(
                            text = "شحن فعلي: ${formatCurrencyAmount(order.actualShippingCost)} $currency",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("order_card_actual_shipping_${order.id}")
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (order.status != OrderStatus.CANCELLED.name && order.status != OrderStatus.RETURNED.name) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            IconButton(
                                onClick = onWaybill,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("order_row_waybill_${order.id}")
                            ) {
                                Icon(
                                    Icons.Default.LocalShipping,
                                    contentDescription = "بوليصة شحن",
                                    tint = if (hasShipment) Color(0xFF2E7D32) else MaterialTheme.colorScheme.primary
                                )
                            }
                            if (hasShipment) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 4.dp, end = 4.dp)
                                        .size(8.dp)
                                        .background(Color(0xFF2E7D32), CircleShape)
                                        .testTag("order_row_waybill_dot_${order.id}")
                                )
                            }
                        }
                    }

                    IconButton(onClick = onWhatsApp, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Send, contentDescription = "واتساب", tint = Color(0xFF25D366))
                    }

                    // Quick Next Status Button
                    when (order.status) {
                        OrderStatus.NEW.name -> {
                            Button(
                                onClick = { onStatusChange(OrderStatus.PREPARING) },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("تجهيز", fontSize = 12.sp)
                            }
                        }
                        OrderStatus.PREPARING.name -> {
                            Button(
                                onClick = { onStatusChange(OrderStatus.SHIPPED) },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("شحن", fontSize = 12.sp)
                            }
                        }
                        OrderStatus.SHIPPED.name -> {
                            Button(
                                onClick = { onStatusChange(OrderStatus.DELIVERED) },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("تسليم وبـيع", fontSize = 12.sp)
                            }
                        }
                        else -> {
                            OutlinedButton(
                                onClick = onClick,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("تفاصيل", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            }
        }

        DropdownMenu(
            expanded = showLongPressMenu,
            onDismissRequest = { showLongPressMenu = false },
            modifier = Modifier.testTag("order_long_press_menu_${order.id}")
        ) {
            DropdownMenuItem(
                text = { Text("تفاصيل الطلب") },
                leadingIcon = { Icon(Icons.Default.Visibility, contentDescription = null) },
                onClick = {
                    showLongPressMenu = false
                    onClick()
                },
                modifier = Modifier.testTag("order_menu_details_${order.id}")
            )
            if (canEditOrder) {
                DropdownMenuItem(
                    text = { Text("تعديل الطلب", fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        showLongPressMenu = false
                        onEditOrder?.invoke()
                    },
                    modifier = Modifier.testTag("order_menu_edit_${order.id}")
                )
            }
            DropdownMenuItem(
                text = { Text("واتساب العميل") },
                leadingIcon = { Icon(Icons.Default.Send, contentDescription = null, tint = Color(0xFF25D366)) },
                onClick = {
                    showLongPressMenu = false
                    onWhatsApp()
                },
                modifier = Modifier.testTag("order_menu_whatsapp_${order.id}")
            )
        }
    }
}

@Composable
fun CreateOrderDialog(
    products: List<ProductEntity>,
    customers: List<CustomerEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onAddNewCustomer: (CustomerEntity) -> Unit,
    onProceedUnreliable: (CustomerEntity) -> Unit = {},
    onConfirm: (OrderEntity, List<OrderItemEntity>) -> Unit,
    materials: List<ProductEntity> = emptyList(),
    onConfirmWithMaterials: ((OrderEntity, List<OrderItemEntity>, Map<String, List<CustomJobMaterialInput>>) -> Unit)? = null,
    isSaving: Boolean = false,
    canApplyDiscount: Boolean = true,
    canChangePriceTier: Boolean = true,
    canManageCustomers: Boolean = true,
    defaultCountryCode: String = com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
    editingOrder: OrderEntity? = null,
    initialItems: List<OrderItemEntity> = emptyList(),
    initialMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
    productThumbMap: Map<String, String> = emptyMap(),
    mediaStorage: com.example.util.media.MediaStorage? = null,
    accounts: List<AccountEntity> = emptyList()
) {
    val isEditMode = editingOrder != null
    fun formatEditableAmount(amount: Double): String {
        if (amount <= 0.005) return ""
        val asLong = amount.toLong()
        return if (abs(amount - asLong.toDouble()) < 0.005) {
            asLong.toString()
        } else {
            String.format(Locale.US, "%.2f", amount)
        }
    }

    var selectedCustomer by remember(editingOrder?.id) {
        mutableStateOf(
            editingOrder?.customerId?.let { cid -> customers.find { it.id == cid } }
        )
    }
    var showCustomerPicker by remember { mutableStateOf(false) }

    var customerName by remember(editingOrder?.id) { mutableStateOf(editingOrder?.customerName ?: "") }
    var customerPhone by remember(editingOrder?.id) { mutableStateOf(editingOrder?.customerPhone ?: "") }
    var address by remember(editingOrder?.id) { mutableStateOf(editingOrder?.address ?: "") }
    var selectedSource by remember(editingOrder?.id) {
        mutableStateOf(editingOrder?.source?.ifBlank { "WhatsApp" } ?: "WhatsApp")
    }
    var selectedPaymentMethod by remember(editingOrder?.id) {
        mutableStateOf(editingOrder?.paymentMethod?.ifBlank { "عند الاستلام" } ?: "عند الاستلام")
    }
    var shippingCostInput by remember(editingOrder?.id) {
        mutableStateOf(editingOrder?.let { formatEditableAmount(it.shippingCost).ifBlank { "0" } } ?: "0")
    }
    var depositAmountInput by remember(editingOrder?.id) {
        mutableStateOf("")
    }
    var selectedDepositAccountId by remember(editingOrder?.id, accounts) {
        mutableStateOf(
            accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
        )
    }
    var orderDiscountInput by remember(editingOrder?.id) {
        mutableStateOf(editingOrder?.let { formatEditableAmount(it.discount) } ?: "")
    }
    var orderDiscountMode by remember(editingOrder?.id) { mutableStateOf(OrderDiscountMode.AMOUNT) }
    var discountClippedNotice by remember { mutableStateOf<String?>(null) }
    var notes by remember(editingOrder?.id) { mutableStateOf(editingOrder?.notes ?: "") }
    var merchantDiscountDismissed by remember(editingOrder?.id, selectedCustomer?.id) { mutableStateOf(false) }
    var merchantDiscountAppliedPct by remember(editingOrder?.id, selectedCustomer?.id) { mutableStateOf<Double?>(null) }

    val orderItems = remember(editingOrder?.id) {
        mutableStateListOf<OrderItemEntity>().apply { addAll(initialItems) }
    }
    val customJobMaterialsMap = remember(editingOrder?.id) {
        mutableStateMapOf<String, List<CustomJobMaterialInput>>().apply { putAll(initialMaterials) }
    }
    val itemDiscountMeta = remember(editingOrder?.id) { mutableStateMapOf<String, Pair<OrderDiscountMode, Double?>>() }
    val itemPriceTierHints = remember(editingOrder?.id) { mutableStateMapOf<String, String>() }
    var editingDiscountItem by remember { mutableStateOf<OrderItemEntity?>(null) }
    var showProductPicker by remember { mutableStateOf(false) }
    var showAddCustomJobDialog by remember { mutableStateOf(false) }
    var warningUnreliableCustomer by remember { mutableStateOf<CustomerEntity?>(null) }

    fun applyCustomerPricingToOrderItems(customer: CustomerEntity?) {
        val targetTier = com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer)
        itemPriceTierHints.clear()
        for (idx in orderItems.indices) {
            val item = orderItems[idx]
            if (item.itemType == ItemType.CUSTOM_JOB.name) continue
            val prod = products.find { it.id == item.productId } ?: continue
            val resolved = com.example.data.model.CustomerPricing.resolvePrice(prod, targetTier)
            if (resolved.fellBackToRetail && !resolved.hint.isNullOrBlank()) {
                itemPriceTierHints[item.id] = resolved.hint
            }
            orderItems[idx] = item.copy(
                unitPrice = resolved.unitPrice,
                subtotal = com.example.util.calcLineSubtotal(resolved.unitPrice, item.quantity, item.discount),
                priceTier = resolved.appliedTier.name
            )
        }
        // NEVER auto-apply merchant discount; reset any previously applied merchant discount when switching customers.
        if (merchantDiscountAppliedPct != null) {
            merchantDiscountAppliedPct = null
            orderDiscountInput = ""
        }
        merchantDiscountDismissed = false
    }

    val effectiveRawOrderDiscount = if (canApplyDiscount) orderDiscountInput else ""
    val orderSummary = OrderDiscountCalculator.calculateOrderTotals(
        items = orderItems.toList(),
        rawOrderDiscountInput = effectiveRawOrderDiscount,
        orderDiscountMode = orderDiscountMode,
        rawShippingInput = shippingCostInput
    )
    val itemsTotal = orderSummary.itemsNetTotal
    val shipping = orderSummary.shippingCost
    val effectiveOrderDiscount = orderSummary.orderDiscountAmount
    val grandTotal = orderSummary.finalAmount
    val parsedDepositValue: Double? = when {
        isEditMode -> 0.0
        depositAmountInput.isBlank() -> 0.0
        else -> com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(depositAmountInput)
    }
    val existingRecordedDeposit = if (isEditMode && editingOrder != null && editingOrder.depositAmount > 0.005) {
        com.example.util.round2(editingOrder.depositAmount)
    } else 0.0
    val depositError: String? = when {
        isEditMode && existingRecordedDeposit > 0.0 && grandTotal < existingRecordedDeposit - 0.005 ->
            "لا يمكن خفض إجمالي الطلب أقل من العربون المسجل (${formatCurrencyAmount(existingRecordedDeposit)} $currency)"
        !isEditMode && depositAmountInput.isNotBlank() && parsedDepositValue == null ->
            "صيغة العربون غير صالحة (بدون فواصل آلاف مثل 1,000)"
        !isEditMode && parsedDepositValue != null && parsedDepositValue < 0.0 ->
            "قيمة العربون لا يمكن أن تكون سالبة"
        !isEditMode && parsedDepositValue != null && parsedDepositValue > grandTotal + 0.005 ->
            "العربون أكبر من إجمالي الطلب"
        !isEditMode && parsedDepositValue != null && parsedDepositValue > 0.0 && selectedDepositAccountId.isNullOrBlank() ->
            "يرجى اختيار الحساب الذي استُلم فيه العربون"
        else -> null
    }
    val isDepositValid = depositError == null
    val effectiveDepositAmount = if (!isEditMode && parsedDepositValue != null && parsedDepositValue > 0.0) {
        com.example.util.round2(parsedDepositValue)
    } else 0.0

    // Stable idempotent orderId per attempt (or fixed existing order.id in edit mode)
    val attemptFingerprint = remember(
        selectedCustomer?.id,
        customerName,
        customerPhone,
        address,
        selectedSource,
        selectedPaymentMethod,
        shippingCostInput,
        depositAmountInput,
        selectedDepositAccountId,
        effectiveRawOrderDiscount,
        orderDiscountMode,
        notes,
        orderItems.toList()
    ) {
        listOf(
            selectedCustomer?.id.orEmpty(),
            customerName,
            customerPhone,
            address,
            selectedSource,
            selectedPaymentMethod,
            shippingCostInput,
            depositAmountInput,
            selectedDepositAccountId.orEmpty(),
            effectiveRawOrderDiscount,
            orderDiscountMode.name,
            notes,
            orderItems.joinToString("|") { "${it.id}:${it.quantity}:${it.discount}:${it.subtotal}" }
        ).joinToString("#")
    }
    var lastFingerprint by remember { mutableStateOf(attemptFingerprint) }
    var orderAttemptId by remember(editingOrder?.id) {
        mutableStateOf(editingOrder?.id ?: UUID.randomUUID().toString())
    }
    if (!isEditMode && attemptFingerprint != lastFingerprint) {
        lastFingerprint = attemptFingerprint
        orderAttemptId = UUID.randomUUID().toString()
    }

    val sources = listOf("WhatsApp", "Facebook", "Instagram", "Phone", "أخرى")
    val paymentMethods = listOf("عند الاستلام", "مدفوع مسبقاً", "آجل")

    Dialog(onDismissRequest = { if (!isSaving) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.94f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isEditMode) {
                            "تعديل الطلب #${com.example.util.InvoiceNumbering.format(editingOrder!!.orderNumber)}"
                        } else {
                            "تسجيل طلب أونلاين جديد"
                        },
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.testTag("order_dialog_title")
                    )
                    IconButton(onClick = { if (!isSaving) onDismiss() }, enabled = !isSaving) {
                        Icon(Icons.Default.Close, contentDescription = "إلغاء")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f).testTag("create_order_form_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 1. Customer Selection Card
                    item {
                        val currentCust = selectedCustomer
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (currentCust != null) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showCustomerPicker = true }
                                .testTag("order_customer_select_card")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        Icons.Default.Person,
                                        contentDescription = null,
                                        tint = if (currentCust != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = currentCust?.name ?: "تحديد العميل (مسجل أو نقدي)",
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            if (com.example.data.model.CustomerPricing.isMerchant(currentCust)) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFFE3F2FD),
                                                    modifier = Modifier.testTag("order_selected_merchant_badge")
                                                ) {
                                                    Text(
                                                        text = "تاجر • ${com.example.data.model.CustomerPricing.effectiveTierForCustomer(currentCust).labelAr}",
                                                        color = Color(0xFF1565C0),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            if (currentCust?.isUnreliable == true) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFFFFEBEE),
                                                    modifier = Modifier.testTag("order_selected_unreliable_badge")
                                                ) {
                                                    Text(
                                                        text = "⚠️ غير ملتزم",
                                                        color = Color(0xFFC62828),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = currentCust?.let {
                                                "هاتف: ${it.phone} • الرصيد: %.2f %s".format(it.balance, currency)
                                            } ?: "اضغط لاختيار عميل مسجل أو كتابة البيانات يدويًا بالأسفل",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (currentCust != null) {
                                    TextButton(onClick = {
                                        selectedCustomer = null
                                        applyCustomerPricingToOrderItems(null)
                                    }) {
                                        Text("إلغاء", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                                    }
                                } else {
                                    Button(
                                        onClick = { showCustomerPicker = true },
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.testTag("pick_customer_button")
                                    ) {
                                        Text("اختيار عميل", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 2. Customer Name & Phone Input (Pre-filled if customer picked, editable if cash)
                    item {
                        OutlinedTextField(
                            value = customerName,
                            onValueChange = {
                                customerName = it
                                selectedCustomer?.let { cust ->
                                    if (it != cust.name) {
                                        selectedCustomer = null // detach if name edited manually
                                    }
                                }
                            },
                            label = { Text("اسم العميل *") },
                            leadingIcon = { Icon(Icons.Default.PersonOutline, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth().testTag("order_customer_name"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = customerPhone,
                            onValueChange = { customerPhone = it },
                            label = { Text("رقم الهاتف / واتساب *") },
                            leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth().testTag("order_customer_phone"),
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        com.example.ui.components.PhoneNumberHintAndPreview(
                            rawPhone = customerPhone,
                            defaultCountryCode = defaultCountryCode,
                            previewTestTag = "order_phone_preview"
                        )
                        if (selectedCustomer == null) {
                            val formatted = remember(customerPhone, defaultCountryCode) {
                                com.example.util.PhoneNumberFormatter.formatForWhatsApp(customerPhone, defaultCountryCode)
                            }
                            val matchedExisting = remember(formatted, customers, defaultCountryCode) {
                                if (formatted == null) null
                                else customers.filter { c ->
                                    val norm = com.example.util.PhoneNumberFormatter.formatForWhatsApp(c.phone, defaultCountryCode)
                                        ?: com.example.util.DuplicateGuard.normalizePhoneWithCountryCode(c.phone, defaultCountryCode).takeIf { it.isNotEmpty() }
                                    norm == formatted
                                }.sortedWith(
                                    compareByDescending<CustomerEntity> { it.isActive }
                                        .thenByDescending { it.updatedAt }
                                        .thenByDescending { it.createdAt }
                                ).firstOrNull()
                            }
                            val (statusText, statusColor) = when {
                                formatted == null && customerPhone.isBlank() ->
                                    "لن يُسجَّل عميل تلقائيًا بدون رقم هاتف صالح" to MaterialTheme.colorScheme.onSurfaceVariant
                                formatted == null ->
                                    "لم يُسجَّل العميل تلقائيًا لأن رقم الهاتف غير صالح" to MaterialTheme.colorScheme.error
                                matchedExisting != null ->
                                    "سيُربط بالعميل: ${matchedExisting.name}" to Color(0xFF2E7D32)
                                else ->
                                    "سيُسجَّل العميل تلقائيًا في قائمة العملاء عند الحفظ" to MaterialTheme.colorScheme.primary
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = when {
                                        formatted == null -> Icons.Default.Info
                                        matchedExisting != null -> Icons.Default.Link
                                        else -> Icons.Default.PersonAdd
                                    },
                                    contentDescription = null,
                                    tint = statusColor,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = statusColor,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.testTag("order_customer_auto_register_hint")
                                )
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text("عنوان التوصيل") },
                            leadingIcon = { Icon(Icons.Default.LocationOn, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth().testTag("order_address_input"),
                            singleLine = true
                        )
                    }

                    item {
                        Text("مصدر الطلب:", style = MaterialTheme.typography.labelSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(sources, key = { it }) { src ->
                                FilterChip(
                                    selected = selectedSource == src,
                                    onClick = { selectedSource = src },
                                    label = { Text(src) }
                                )
                            }
                        }
                    }

                    item {
                        Text("طريقة الدفع:", style = MaterialTheme.typography.labelSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(paymentMethods, key = { it }) { method ->
                                FilterChip(
                                    selected = selectedPaymentMethod == method,
                                    onClick = { selectedPaymentMethod = method },
                                    label = { Text(method) },
                                    modifier = Modifier.testTag("order_payment_method_$method")
                                )
                            }
                        }
                    }

                    // 3. Action Buttons: Add Inventory Product & Add Custom Job
                    item {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { showProductPicker = true },
                                modifier = Modifier.weight(1f).testTag("add_product_to_order_btn"),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.AddShoppingCart, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("منتجات المخزون (${orderItems.count { it.itemType != ItemType.CUSTOM_JOB.name }})", fontSize = 11.sp)
                            }

                            FilledTonalButton(
                                onClick = { showAddCustomJobDialog = true },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                ),
                                modifier = Modifier.weight(1f).testTag("add_custom_job_btn"),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("+ شغل مخصص (${orderItems.count { it.itemType == ItemType.CUSTOM_JOB.name }})", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // 4. Order Items List
                    if (orderItems.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(modifier = Modifier.padding(16.dp), contentAlignment = Alignment.Center) {
                                    Text("لم يتم إضافة أصناف بعد، أضف منتجات أو بنود شغل مخصص", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    items(orderItems, key = { it.id }, contentType = { "order_item" }) { item ->
                        val isCustom = item.itemType == ItemType.CUSTOM_JOB.name
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCustom) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(item.productName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isCustom) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                            ) {
                                                Text(
                                                    text = when (item.itemType) {
                                                        ItemType.CUSTOM_JOB.name -> "🛠️ شغل مخصص"
                                                        ItemType.SERVICE.name -> "✨ خدمة"
                                                        ItemType.MATERIAL.name -> "🧱 خامة"
                                                        else -> "📦 منتج"
                                                    },
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(2.dp))

                                        val discMeta = itemDiscountMeta[item.id]
                                        val appliedTier = com.example.data.model.PriceTier.fromString(item.priceTier)
                                        var showOrderTierMenu by remember(item.id) { mutableStateOf(false) }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = buildString {
                                                    append("%.2f %s".format(item.unitPrice, currency))
                                                    if (item.discount > 0.0) {
                                                        append(" • خصم: %.2f %s".format(item.discount, currency))
                                                        if (discMeta?.first == OrderDiscountMode.PERCENT && discMeta.second != null) {
                                                            append(" (${formatCurrencyAmount(discMeta.second!!)}%)")
                                                        }
                                                    }
                                                    append(" • الإجمالي: %.2f %s".format(item.subtotal, currency))
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            if (!isCustom) {
                                                Box {
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = when (appliedTier) {
                                                            com.example.data.model.PriceTier.WHOLESALE -> Color(0xFFE3F2FD)
                                                            com.example.data.model.PriceTier.SPECIAL -> Color(0xFFF3E5F5)
                                                            com.example.data.model.PriceTier.RETAIL -> MaterialTheme.colorScheme.surface
                                                        },
                                                        modifier = Modifier
                                                            .clickable(enabled = canChangePriceTier) { showOrderTierMenu = true }
                                                            .testTag("order_item_tier_badge_${item.id}")
                                                    ) {
                                                        Text(
                                                            text = appliedTier.labelAr,
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = when (appliedTier) {
                                                                com.example.data.model.PriceTier.WHOLESALE -> Color(0xFF1565C0)
                                                                com.example.data.model.PriceTier.SPECIAL -> Color(0xFF6A1B9A)
                                                                com.example.data.model.PriceTier.RETAIL -> MaterialTheme.colorScheme.onSurfaceVariant
                                                            },
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                    DropdownMenu(
                                                        expanded = showOrderTierMenu,
                                                        onDismissRequest = { showOrderTierMenu = false }
                                                    ) {
                                                        com.example.data.model.PriceTier.entries.forEach { tier ->
                                                            DropdownMenuItem(
                                                                text = { Text(tier.labelAr) },
                                                                onClick = {
                                                                    showOrderTierMenu = false
                                                                    val prod = products.find { it.id == item.productId } ?: return@DropdownMenuItem
                                                                    val resolved = com.example.data.model.CustomerPricing.resolvePrice(prod, tier)
                                                                    val idx = orderItems.indexOfFirst { it.id == item.id }
                                                                    if (idx >= 0) {
                                                                        orderItems[idx] = item.copy(
                                                                            unitPrice = resolved.unitPrice,
                                                                            subtotal = com.example.util.calcLineSubtotal(resolved.unitPrice, item.quantity, item.discount),
                                                                            priceTier = resolved.appliedTier.name
                                                                        )
                                                                        if (resolved.fellBackToRetail && !resolved.hint.isNullOrBlank()) {
                                                                            itemPriceTierHints[item.id] = resolved.hint
                                                                        } else {
                                                                            itemPriceTierHints.remove(item.id)
                                                                        }
                                                                    }
                                                                }
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        val tierHint = itemPriceTierHints[item.id]
                                        if (!tierHint.isNullOrBlank()) {
                                            Text(
                                                text = tierHint,
                                                fontSize = 10.sp,
                                                color = Color(0xFFB45309),
                                                modifier = Modifier.testTag("order_item_tier_hint_${item.id}")
                                            )
                                        }

                                        if (canApplyDiscount) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            OutlinedButton(
                                                onClick = { editingDiscountItem = item },
                                                shape = RoundedCornerShape(8.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier
                                                    .heightIn(min = 32.dp)
                                                    .testTag("order_item_discount_btn_${item.id}")
                                            ) {
                                                Icon(
                                                    Icons.Default.LocalOffer,
                                                    contentDescription = "خصم على البند",
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (item.discount > 0.0) "تعديل الخصم" else "خصم البند",
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }

                                        if (isCustom) {
                                            Text(
                                                text = if (item.buyCost != null && item.buyCost > 0.0)
                                                    "تكلفة التنفيذ: %.2f %s".format(item.buyCost, currency)
                                                else
                                                    "تكلفة التنفيذ: غير محددة (أرباح غير مكتملة)",
                                                fontSize = 11.sp,
                                                color = if (item.buyCost != null && item.buyCost > 0.0) Color(0xFF2E7D32) else Color(0xFFE65100)
                                            )
                                            val itemMats = customJobMaterialsMap[item.id].orEmpty()
                                            if (itemMats.isNotEmpty()) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("order_item_selected_materials_${item.id}")
                                                ) {
                                                    Text(
                                                        text = "الخامات المختارة:",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.secondary
                                                    )
                                                    itemMats.forEach { mat ->
                                                        val qtyStr = com.example.util.UnitPolicy.formatQty(mat.quantity)
                                                        Text(
                                                            text = "• ${mat.materialName}: $qtyStr ${mat.unit}",
                                                            fontSize = 10.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        if (item.notes.isNotBlank()) {
                                            Text(
                                                text = "ملاحظات: ${item.notes}",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    val matchedProd = (products + materials).find { it.id == item.productId }
                                    UnifiedQuantityStepper(
                                        quantity = item.quantity,
                                        onQuantityChange = { newQ ->
                                            val index = orderItems.indexOf(item)
                                            if (index >= 0) {
                                                val meta = itemDiscountMeta[item.id]
                                                val otherItemsNet = com.example.util.sumMoney(
                                                    orderItems.filterIndexed { i, _ -> i != index }.map { it.subtotal }
                                                )
                                                val currentFixedDisc = if (canApplyDiscount && orderDiscountMode == OrderDiscountMode.AMOUNT) {
                                                    com.example.util.round2(
                                                        (OrderDiscountCalculator.parseNumberOrNull(orderDiscountInput) ?: 0.0)
                                                            .coerceAtLeast(0.0)
                                                    )
                                                } else {
                                                    0.0
                                                }
                                                val recalc = OrderDiscountCalculator.recalculateItemOnQuantityChange(
                                                    item = item,
                                                    newQuantity = newQ,
                                                    itemDiscountMode = meta?.first ?: OrderDiscountMode.AMOUNT,
                                                    itemDiscountPercent = meta?.second,
                                                    otherItemsNetTotal = otherItemsNet,
                                                    currentFixedOrderDiscount = currentFixedDisc,
                                                    orderDiscountMode = orderDiscountMode
                                                )
                                                orderItems[index] = recalc.updatedItem
                                                val clippedOrder = recalc.clippedOrderDiscount
                                                if (clippedOrder != null) {
                                                    orderDiscountInput = formatEditableAmount(clippedOrder)
                                                    discountClippedNotice = "تم تقليص خصم الطلب تلقائياً إلى ${formatCurrencyAmount(clippedOrder)} $currency ليتطابق مع مجموع البنود الجديد"
                                                } else if (recalc.itemDiscountClipped) {
                                                    discountClippedNotice = "تم تقليص خصم الصنف (${item.productName}) تلقائياً ليتناسب مع الكمية الجديدة"
                                                }
                                            }
                                        },
                                        unit = matchedProd?.unit ?: "قطعة",
                                        title = "كمية: ${item.productName}",
                                        allowDecimals = isCustom || (matchedProd?.allowDecimalQty == true),
                                        canDeleteWhenMin = true,
                                        onDelete = {
                                            orderItems.remove(item)
                                            customJobMaterialsMap.remove(item.id)
                                            itemDiscountMeta.remove(item.id)
                                            if (canApplyDiscount && orderDiscountMode == OrderDiscountMode.AMOUNT) {
                                                val remainingNet = com.example.util.sumMoney(orderItems.map { it.subtotal })
                                                val currentFixed = com.example.util.round2(
                                                    (OrderDiscountCalculator.parseNumberOrNull(orderDiscountInput) ?: 0.0)
                                                        .coerceAtLeast(0.0)
                                                )
                                                if (currentFixed > remainingNet + 0.005) {
                                                    orderDiscountInput = formatEditableAmount(remainingNet)
                                                    discountClippedNotice = "تم تقليص خصم الطلب تلقائياً إلى ${formatCurrencyAmount(remainingNet)} $currency ليتطابق مع مجموع البنود المتبقية"
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    val custSugPct = selectedCustomer?.defaultDiscountPercent?.coerceIn(0.0, 100.0) ?: 0.0
                    if (custSugPct > 0.0 && !merchantDiscountDismissed) {
                        item {
                            val sugAmount = com.example.util.calcPercentAmount(itemsTotal, custSugPct)
                            val isApplied = merchantDiscountAppliedPct != null
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFF3E5F5),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("order_merchant_discount_banner")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isApplied) {
                                                "خصم تاجر مقترح مطبّق ${formatCurrencyAmount(custSugPct)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                                            } else {
                                                "خصم التاجر المقترح ${formatCurrencyAmount(custSugPct)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFF6A1B9A)
                                        )
                                        if (!canApplyDiscount) {
                                            Text(
                                                text = "يتطلب صلاحية تطبيق الخصومات",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isApplied) {
                                            TextButton(
                                                onClick = {
                                                    merchantDiscountAppliedPct = null
                                                    orderDiscountInput = ""
                                                },
                                                modifier = Modifier.testTag("order_merchant_discount_clear")
                                            ) {
                                                Text("إلغاء", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                            }
                                        } else {
                                            TextButton(
                                                onClick = {
                                                    orderDiscountMode = OrderDiscountMode.PERCENT
                                                    orderDiscountInput = formatCurrencyAmount(custSugPct)
                                                    merchantDiscountAppliedPct = custSugPct
                                                    discountClippedNotice = null
                                                },
                                                enabled = canApplyDiscount,
                                                modifier = Modifier.testTag("order_merchant_discount_apply")
                                            ) {
                                                Text("تطبيق", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                            TextButton(
                                                onClick = { merchantDiscountDismissed = true },
                                                modifier = Modifier.testTag("order_merchant_discount_dismiss")
                                            ) {
                                                Text("تجاهل", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (canApplyDiscount) {
                        item {
                            OrderLevelDiscountInputSection(
                                discountInput = orderDiscountInput,
                                discountMode = orderDiscountMode,
                                currency = currency,
                                computedDiscountAmount = effectiveOrderDiscount,
                                hasError = !orderSummary.isValid && orderDiscountInput.isNotBlank(),
                                onDiscountInputChange = {
                                    orderDiscountInput = it
                                    merchantDiscountAppliedPct = null
                                    discountClippedNotice = null
                                },
                                onDiscountModeChange = {
                                    orderDiscountMode = it
                                    merchantDiscountAppliedPct = null
                                    discountClippedNotice = null
                                }
                            )
                        }
                    }

                    if (discountClippedNotice != null) {
                        item {
                            OrderDiscountClippedBanner(
                                message = discountClippedNotice!!,
                                onDismiss = { discountClippedNotice = null }
                            )
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = shippingCostInput,
                            onValueChange = { shippingCostInput = it },
                            label = { Text("تكلفة الشحن والتوصيل ($currency)") },
                            isError = !orderSummary.isValid && (OrderDiscountCalculator.parseNumberOrNull(shippingCostInput)?.let { it < 0.0 } == true || (shippingCostInput.isNotBlank() && OrderDiscountCalculator.parseNumberOrNull(shippingCostInput) == null)),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth().testTag("order_shipping_cost"),
                            singleLine = true
                        )
                    }

                    item {
                        if (isEditMode && existingRecordedDeposit > 0.0) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFE8F5E9),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("order_edit_deposit_readonly")
                            ) {
                                Text(
                                    text = "عربون مسجل بالخزينة: ${formatCurrencyAmount(existingRecordedDeposit)} $currency (${orderDepositStatusLabel(editingOrder!!) ?: "مستلم"})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF1B5E20),
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        } else if (!isEditMode) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = depositAmountInput,
                                    onValueChange = { depositAmountInput = it },
                                    label = { Text("عربون / دفعة مقدمة ($currency) — اختياري") },
                                    supportingText = {
                                        Text(
                                            text = depositError ?: "يُسجَّل في الخزينة فوراً ويُخصم تلقائياً عند التسليم.",
                                            color = if (depositError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    isError = depositError != null,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth().testTag("order_deposit_input"),
                                    singleLine = true
                                )
                                if (effectiveDepositAmount > 0.0) {
                                    if (accounts.isNotEmpty()) {
                                        Text(
                                            text = "حساب استلام العربون:",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            items(accounts, key = { "dep_${it.id}" }) { acc ->
                                                FilterChip(
                                                    selected = selectedDepositAccountId == acc.id,
                                                    onClick = { selectedDepositAccountId = acc.id },
                                                    label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                                    modifier = Modifier.testTag("order_deposit_account_${acc.id}")
                                                )
                                            }
                                        }
                                    } else {
                                        Text(
                                            text = "لا توجد حسابات خزينة مسجلة لاستلام العربون.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    val remAtDelivery = com.example.util.round2((grandTotal - effectiveDepositAmount).coerceAtLeast(0.0))
                                    Text(
                                        text = "المتبقي عند الاستلام: ${formatCurrencyAmount(remAtDelivery)} $currency",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF2E7D32),
                                        modifier = Modifier.testTag("order_remaining_after_deposit")
                                    )
                                }
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("ملاحظات الطلب") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }

                if (!orderSummary.isValid && orderSummary.errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("order_validation_error")
                    ) {
                        Text(
                            text = orderSummary.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                OrderFinancialSummarySection(
                    summary = orderSummary,
                    currency = currency
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isSaving,
                        modifier = Modifier.weight(1f)
                    ) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isSaving || !orderSummary.isValid || !isDepositValid) return@Button
                            if (customerName.isNotBlank()) {
                                val matchedUnreliable = if (selectedCustomer?.isUnreliable == true) {
                                    selectedCustomer
                                } else if (customerPhone.trim().isNotBlank()) {
                                    val normInput = com.example.util.DuplicateGuard.normalizePhoneWithCountryCode(customerPhone)
                                    customers.find {
                                        it.isUnreliable && (
                                            it.phone.trim() == customerPhone.trim() ||
                                            (normInput.isNotEmpty() && com.example.util.DuplicateGuard.normalizePhoneWithCountryCode(it.phone) == normInput)
                                        )
                                    }
                                } else {
                                    null
                                }
                                val requiresWarning = (selectedPaymentMethod == "آجل" || selectedPaymentMethod == "عند الاستلام") && matchedUnreliable != null
                                if (requiresWarning) {
                                    warningUnreliableCustomer = matchedUnreliable
                                    return@Button
                                }
                                val pStatus = when {
                                    editingOrder != null && editingOrder.depositAmount > 0.005 ->
                                        if (editingOrder.depositAmount >= grandTotal - 0.005) "PAID" else "PARTIAL"
                                    effectiveDepositAmount > 0.0 ->
                                        if (effectiveDepositAmount >= grandTotal - 0.005) "PAID" else "PARTIAL"
                                    selectedPaymentMethod == "مدفوع مسبقاً" -> "PAID"
                                    else -> "UNPAID"
                                }
                                val trimmedNotes = notes.trim()
                                val finalNotes = if (merchantDiscountAppliedPct != null && effectiveOrderDiscount > 0.0) {
                                    val tag = "خصم تاجر مقترح ${formatCurrencyAmount(merchantDiscountAppliedPct!!)}%"
                                    if (trimmedNotes.contains("خصم تاجر مقترح")) trimmedNotes
                                    else if (trimmedNotes.isBlank()) tag else "$trimmedNotes | $tag"
                                } else trimmedNotes
                                val order = if (editingOrder != null) {
                                    editingOrder.copy(
                                        customerId = selectedCustomer?.id,
                                        customerName = customerName.trim(),
                                        customerPhone = customerPhone.trim(),
                                        address = address.trim(),
                                        source = selectedSource,
                                        itemsTotal = itemsTotal,
                                        shippingCost = shipping,
                                        discount = effectiveOrderDiscount,
                                        finalAmount = grandTotal,
                                        paymentMethod = selectedPaymentMethod,
                                        paymentStatus = pStatus,
                                        notes = finalNotes
                                    )
                                } else {
                                    OrderEntity(
                                        id = orderAttemptId,
                                        customerId = selectedCustomer?.id,
                                        customerName = customerName.trim(),
                                        customerPhone = customerPhone.trim(),
                                        address = address.trim(),
                                        source = selectedSource,
                                        status = OrderStatus.NEW.name,
                                        itemsTotal = itemsTotal,
                                        shippingCost = shipping,
                                        discount = effectiveOrderDiscount,
                                        finalAmount = grandTotal,
                                        paymentMethod = selectedPaymentMethod,
                                        paymentStatus = pStatus,
                                        notes = finalNotes,
                                        depositAmount = effectiveDepositAmount,
                                        depositAccountId = if (effectiveDepositAmount > 0.0) selectedDepositAccountId else null
                                    )
                                }
                                if (onConfirmWithMaterials != null) {
                                    onConfirmWithMaterials(order, orderItems.toList(), customJobMaterialsMap.toMap())
                                } else {
                                    onConfirm(order, orderItems.toList())
                                }
                            }
                        },
                        enabled = !isSaving && customerName.isNotBlank() && orderItems.isNotEmpty() && orderSummary.isValid && isDepositValid,
                        modifier = Modifier.weight(1.5f).testTag("save_order_button")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("جاري الحفظ...")
                        } else {
                            Text(if (isEditMode) "حفظ التعديلات" else "حفظ الطلب")
                        }
                    }
                }
            }
        }
    }

    editingDiscountItem?.let { targetItem ->
        val existingMeta = itemDiscountMeta[targetItem.id]
        OrderItemDiscountDialog(
            item = targetItem,
            initialMode = existingMeta?.first ?: OrderDiscountMode.AMOUNT,
            initialPercent = existingMeta?.second,
            currency = currency,
            onApply = { discAmount, mode, pct ->
                val idx = orderItems.indexOfFirst { it.id == targetItem.id }
                if (idx >= 0) {
                    val newSub = com.example.util.calcLineSubtotal(targetItem.unitPrice, targetItem.quantity, discAmount)
                    orderItems[idx] = targetItem.copy(discount = discAmount, subtotal = newSub)
                    if (discAmount > 0.0) {
                        itemDiscountMeta[targetItem.id] = mode to pct
                    } else {
                        itemDiscountMeta.remove(targetItem.id)
                    }
                    if (canApplyDiscount && orderDiscountMode == OrderDiscountMode.AMOUNT) {
                        val updatedNet = com.example.util.sumMoney(orderItems.map { it.subtotal })
                        val currentFixed = com.example.util.round2(
                            (OrderDiscountCalculator.parseNumberOrNull(orderDiscountInput) ?: 0.0)
                                .coerceAtLeast(0.0)
                        )
                        if (currentFixed > updatedNet + 0.005) {
                            orderDiscountInput = formatEditableAmount(updatedNet)
                            discountClippedNotice = "تم تقليص خصم الطلب تلقائياً إلى ${formatCurrencyAmount(updatedNet)} $currency ليتطابق مع صافي البنود الجديد"
                        }
                    }
                }
                editingDiscountItem = null
            },
            onDismiss = { editingDiscountItem = null }
        )
    }

    warningUnreliableCustomer?.let { unreliableCust ->
        UnreliableCustomerWarningDialog(
            customer = unreliableCust,
            currency = currency,
            actionDescription = if (isEditMode) "تعديل طلب أونلاين (${selectedPaymentMethod})" else "إنشاء طلب أونلاين (${selectedPaymentMethod})",
            isProcessing = isSaving,
            onProceed = {
                if (isSaving || !orderSummary.isValid || !isDepositValid) return@UnreliableCustomerWarningDialog
                warningUnreliableCustomer = null
                onProceedUnreliable(unreliableCust)
                val pStatus = when {
                    editingOrder != null && editingOrder.depositAmount > 0.005 ->
                        if (editingOrder.depositAmount >= grandTotal - 0.005) "PAID" else "PARTIAL"
                    effectiveDepositAmount > 0.0 ->
                        if (effectiveDepositAmount >= grandTotal - 0.005) "PAID" else "PARTIAL"
                    selectedPaymentMethod == "مدفوع مسبقاً" -> "PAID"
                    else -> "UNPAID"
                }
                val trimmedNotesU = notes.trim()
                val finalNotesU = if (merchantDiscountAppliedPct != null && effectiveOrderDiscount > 0.0) {
                    val tag = "خصم تاجر مقترح ${formatCurrencyAmount(merchantDiscountAppliedPct!!)}%"
                    if (trimmedNotesU.contains("خصم تاجر مقترح")) trimmedNotesU
                    else if (trimmedNotesU.isBlank()) tag else "$trimmedNotesU | $tag"
                } else trimmedNotesU
                val order = if (editingOrder != null) {
                    editingOrder.copy(
                        customerId = selectedCustomer?.id,
                        customerName = customerName.trim(),
                        customerPhone = customerPhone.trim(),
                        address = address.trim(),
                        source = selectedSource,
                        itemsTotal = itemsTotal,
                        shippingCost = shipping,
                        discount = effectiveOrderDiscount,
                        finalAmount = grandTotal,
                        paymentMethod = selectedPaymentMethod,
                        paymentStatus = pStatus,
                        notes = finalNotesU
                    )
                } else {
                    OrderEntity(
                        id = orderAttemptId,
                        customerId = selectedCustomer?.id,
                        customerName = customerName.trim(),
                        customerPhone = customerPhone.trim(),
                        address = address.trim(),
                        source = selectedSource,
                        status = OrderStatus.NEW.name,
                        itemsTotal = itemsTotal,
                        shippingCost = shipping,
                        discount = effectiveOrderDiscount,
                        finalAmount = grandTotal,
                        paymentMethod = selectedPaymentMethod,
                        paymentStatus = pStatus,
                        notes = finalNotesU,
                        depositAmount = effectiveDepositAmount,
                        depositAccountId = if (effectiveDepositAmount > 0.0) selectedDepositAccountId else null
                    )
                }
                if (onConfirmWithMaterials != null) {
                    onConfirmWithMaterials(order, orderItems.toList(), customJobMaterialsMap.toMap())
                } else {
                    onConfirm(order, orderItems.toList())
                }
            },
            onCancel = { if (!isSaving) warningUnreliableCustomer = null }
        )
    }

    // Customer Picker Dialog with "+ إضافة عميل جديد" button
    if (showCustomerPicker) {
        CustomerPickerDialog(
            customers = customers,
            canManageCustomers = canManageCustomers,
            onSelect = { cust ->
                selectedCustomer = cust
                if (cust != null) {
                    customerName = cust.name
                    customerPhone = cust.phone
                    if (cust.address.isNotBlank()) {
                        address = cust.address
                    }
                }
                applyCustomerPricingToOrderItems(cust)
                showCustomerPicker = false
            },
            onAddNewCustomer = { newCust ->
                onAddNewCustomer(newCust)
                selectedCustomer = newCust
                customerName = newCust.name
                customerPhone = newCust.phone
                if (newCust.address.isNotBlank()) {
                    address = newCust.address
                }
                applyCustomerPricingToOrderItems(newCust)
                showCustomerPicker = false
            },
            onDismiss = { showCustomerPicker = false }
        )
    }

    // Product Picker Dialog
    if (showProductPicker) {
        ProductPickerForPurchaseDialog(
            products = products,
            productThumbMap = productThumbMap,
            mediaStorage = mediaStorage,
            onSelect = { prod ->
                val targetTier = com.example.data.model.CustomerPricing.effectiveTierForCustomer(selectedCustomer)
                val resolved = com.example.data.model.CustomerPricing.resolvePrice(prod, targetTier)
                val newItem = OrderItemEntity(
                    orderId = "",
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = resolved.unitPrice,
                    buyCost = prod.buyPrice,
                    quantity = 1.0,
                    discount = 0.0,
                    subtotal = com.example.util.calcLineSubtotal(resolved.unitPrice, 1.0, 0.0),
                    itemType = prod.itemType.ifBlank { ItemType.PRODUCT.name },
                    priceTier = resolved.appliedTier.name
                )
                orderItems.add(newItem)
                if (resolved.fellBackToRetail && !resolved.hint.isNullOrBlank()) {
                    itemPriceTierHints[newItem.id] = resolved.hint
                }
                showProductPicker = false
            },
            onDismiss = { showProductPicker = false }
        )
    }

    // Add Custom Job Dialog
    if (showAddCustomJobDialog) {
        val activeMaterialsFromProducts = remember(materials, products) {
            if (materials.isNotEmpty()) materials
            else products.filter { it.itemType == ItemType.MATERIAL.name && it.isActive }
        }
        AddCustomJobDialog(
            currency = currency,
            materials = activeMaterialsFromProducts,
            canApplyDiscount = canApplyDiscount,
            onDismiss = { showAddCustomJobDialog = false },
            onConfirm = { customItem ->
                orderItems.add(customItem)
                showAddCustomJobDialog = false
            },
            onConfirmWithMaterials = { customItem, selectedMats ->
                orderItems.add(customItem)
                if (selectedMats.isNotEmpty()) {
                    customJobMaterialsMap[customItem.id] = selectedMats
                }
                showAddCustomJobDialog = false
            },
            onDiscountMetaSelected = { itemId, mode, pct ->
                itemDiscountMeta[itemId] = mode to pct
            }
        )
    }
}

fun calculateCustomJobCostFromMaterials(materials: List<CustomJobMaterialInput>): Double {
    return com.example.util.sumMoney(materials.map { com.example.util.calcLineGross(it.unitCost, it.quantity) })
}

@Composable
fun AddCustomJobDialog(
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (OrderItemEntity) -> Unit,
    materials: List<ProductEntity> = emptyList(),
    onConfirmWithMaterials: ((OrderItemEntity, List<CustomJobMaterialInput>) -> Unit)? = null,
    canApplyDiscount: Boolean = true,
    onDiscountMetaSelected: ((itemId: String, mode: OrderDiscountMode, percent: Double?) -> Unit)? = null
) {
    var jobName by remember { mutableStateOf("") }
    var quantityInput by remember { mutableStateOf("1") }
    var unitPriceInput by remember { mutableStateOf("") }
    var discountInput by remember { mutableStateOf("0") }
    var discountMode by remember { mutableStateOf(OrderDiscountMode.AMOUNT) }
    var costPriceInput by remember { mutableStateOf("") }
    var isCostManuallyEdited by remember { mutableStateOf(false) }
    var notesInput by remember { mutableStateOf("") }
    var usedMaterials by remember { mutableStateOf<List<CustomJobMaterialInput>>(emptyList()) }
    var showAddMaterialDialog by remember { mutableStateOf(false) }

    val qty = OrderDiscountCalculator.parseNumberOrNull(quantityInput) ?: 0.0
    val unitPrice = OrderDiscountCalculator.parseNumberOrNull(unitPriceInput) ?: 0.0
    val costPrice = OrderDiscountCalculator.parseNumberOrNull(costPriceInput)
    val itemDiscountEval = OrderDiscountCalculator.evaluateItemDiscount(
        unitPrice = unitPrice,
        quantity = qty,
        rawDiscountInput = if (canApplyDiscount) discountInput else "",
        mode = discountMode
    )
    val discount = itemDiscountEval.discountAmount
    val calculatedSubtotal = itemDiscountEval.subtotal
    val totalMaterialsCost = remember(usedMaterials) { calculateCustomJobCostFromMaterials(usedMaterials) }

    fun syncAutoCostIfNotManual(mats: List<CustomJobMaterialInput>) {
        if (!isCostManuallyEdited) {
            if (mats.isEmpty()) {
                costPriceInput = ""
            } else {
                val sumCost = calculateCustomJobCostFromMaterials(mats)
                costPriceInput = if (sumCost % 1.0 == 0.0) sumCost.toLong().toString() else String.format(Locale.US, "%.2f", sumCost)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.88f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Build, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("إضافة شغل مخصص", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إلغاء")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f).testTag("custom_job_form_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = jobName,
                            onValueChange = { jobName = it },
                            label = { Text("اسم الشغل أو وصفه *") },
                            placeholder = { Text("مثال: طباعة تصميم خاص، تغليف هدية، مقاس مخصص...") },
                            modifier = Modifier.fillMaxWidth().testTag("custom_job_name_input"),
                            singleLine = true
                        )
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = quantityInput,
                                onValueChange = { quantityInput = it },
                                label = { Text("الكمية *") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).testTag("custom_job_qty_input"),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = unitPriceInput,
                                onValueChange = { unitPriceInput = it },
                                label = { Text("سعر بيع الوحدة ($currency) *") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1.3f).testTag("custom_job_price_input"),
                                singleLine = true
                            )
                        }
                    }

                    // Materials Selection Card
                    item {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("الخامات المستخدمة (اختياري)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        Text("تُخصم عند تسليم الطلب وتُحسب كتكلفة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Button(
                                        onClick = { showAddMaterialDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("order_custom_job_add_material_btn")
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("إضافة خامة", fontSize = 11.sp)
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                if (usedMaterials.isEmpty()) {
                                    Text(
                                        text = "لم يتم تحديد خامات (يمكنك اختيار خامات أو إدخال تكلفة التنفيذ يدوياً بالأسفل).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    usedMaterials.forEachIndexed { index, mat ->
                                        val allowDec = materials.find { it.id == mat.materialId }?.allowDecimalQty ?: com.example.util.UnitPolicy.allowsDecimal(mat.unit)
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surface,
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp).fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("🧱 ${mat.materialName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                    Text(
                                                        "تكلفة: %.2f %s / %s".format(mat.unitCost, currency, mat.unit),
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    UnifiedQuantityStepper(
                                                        quantity = mat.quantity,
                                                        onQuantityChange = { newQ ->
                                                            val updated = usedMaterials.mapIndexed { i, m ->
                                                                if (i == index) m.copy(quantity = newQ) else m
                                                            }
                                                            usedMaterials = updated
                                                            syncAutoCostIfNotManual(updated)
                                                        },
                                                        unit = mat.unit,
                                                        title = "خامة: ${mat.materialName}",
                                                        allowDecimals = allowDec,
                                                        minQuantity = if (allowDec) 0.001 else 1.0,
                                                        canDeleteWhenMin = true,
                                                        onDelete = {
                                                            val updated = usedMaterials.filterIndexed { i, _ -> i != index }
                                                            usedMaterials = updated
                                                            syncAutoCostIfNotManual(updated)
                                                        }
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    IconButton(
                                                        onClick = {
                                                            val updated = usedMaterials.filterIndexed { i, _ -> i != index }
                                                            usedMaterials = updated
                                                            syncAutoCostIfNotManual(updated)
                                                        },
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(Icons.Default.Delete, contentDescription = "حذف", tint = Color.Red, modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("إجمالي تكلفة الخامات:", style = MaterialTheme.typography.labelMedium)
                                        Text(String.format(Locale.US, "%.2f %s", totalMaterialsCost, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }

                    if (canApplyDiscount) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    DiscountModeSegmentedToggle(
                                        mode = discountMode,
                                        currency = currency,
                                        onModeChange = { discountMode = it },
                                        amountTag = "custom_job_discount_mode_amount",
                                        percentTag = "custom_job_discount_mode_percent"
                                    )
                                    OutlinedTextField(
                                        value = discountInput,
                                        onValueChange = { discountInput = it },
                                        label = {
                                            Text(if (discountMode == OrderDiscountMode.PERCENT) "خصم البند (%)" else "الخصم على البند ($currency)")
                                        },
                                        isError = !itemDiscountEval.isValid,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f).testTag("custom_job_discount_input"),
                                        singleLine = true
                                    )
                                }
                                if (!itemDiscountEval.isValid && itemDiscountEval.errorMessage != null) {
                                    Text(
                                        text = itemDiscountEval.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("custom_job_discount_error")
                                    )
                                }
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = costPriceInput,
                            onValueChange = {
                                isCostManuallyEdited = true
                                costPriceInput = it
                            },
                            label = { Text("تكلفة التنفيذ الفعلية") },
                            placeholder = { Text("اختياري (للربح)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth().testTag("custom_job_cost_input"),
                            singleLine = true
                        )
                    }

                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = if (costPrice != null && costPrice > 0.0)
                                        "✅ تكلفة التنفيذ محددة: %.2f %s لكل وحدة (سيتم استخدامها لحساب صافي الربح بدقة)".format(costPrice, currency)
                                    else
                                        "ℹ️ لم يتم إدخال تكلفة تنفيذ: ستُعامل كـ (تكلفة غير محددة) ولن تفترض أنها صفر عند حساب الأرباح",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (costPrice != null && costPrice > 0.0) Color(0xFF2E7D32) else Color(0xFFE65100)
                                )
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = notesInput,
                            onValueChange = { notesInput = it },
                            label = { Text("ملاحظات / تفاصيل الشغل المخصص") },
                            modifier = Modifier.fillMaxWidth().testTag("custom_job_notes_input"),
                            singleLine = true
                        )
                    }

                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("إجمالي البند:", fontWeight = FontWeight.Bold)
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", calculatedSubtotal, currency),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (jobName.isBlank() || unitPrice <= 0.0 || qty <= 0.0 || !itemDiscountEval.isValid) return@Button
                            val resolvedUnitBuyCost = when {
                                isCostManuallyEdited -> if (costPrice != null && costPrice > 0.0) costPrice else null
                                usedMaterials.isNotEmpty() -> if (qty > 0.0) com.example.util.round2(totalMaterialsCost / qty) else totalMaterialsCost
                                costPrice != null && costPrice > 0.0 -> costPrice
                                else -> null
                            }
                            val item = OrderItemEntity(
                                orderId = "",
                                productId = "CUSTOM_${UUID.randomUUID().toString().take(8)}",
                                productName = jobName.trim(),
                                unitPrice = unitPrice,
                                buyCost = resolvedUnitBuyCost,
                                quantity = qty,
                                discount = discount,
                                subtotal = calculatedSubtotal,
                                itemType = ItemType.CUSTOM_JOB.name,
                                notes = notesInput.trim()
                            )
                            if (discount > 0.0) {
                                onDiscountMetaSelected?.invoke(item.id, discountMode, itemDiscountEval.discountPercent)
                            }
                            if (onConfirmWithMaterials != null) {
                                onConfirmWithMaterials(item, usedMaterials)
                            } else {
                                onConfirm(item)
                            }
                        },
                        enabled = jobName.isNotBlank() && unitPrice > 0.0 && qty > 0.0 && itemDiscountEval.isValid,
                        modifier = Modifier.weight(1.5f).testTag("confirm_custom_job_btn")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("إضافة البند للطلب", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showAddMaterialDialog) {
        AddMaterialToJobDialog(
            materials = materials,
            onDismiss = { showAddMaterialDialog = false },
            onAdd = { chosenMat, chosenQty ->
                val updated = usedMaterials + CustomJobMaterialInput(
                    materialId = chosenMat.id,
                    materialName = chosenMat.name,
                    quantity = chosenQty,
                    unitCost = chosenMat.buyPrice,
                    unit = chosenMat.unit
                )
                usedMaterials = updated
                syncAutoCostIfNotManual(updated)
                showAddMaterialDialog = false
            }
        )
    }
}

@Composable
fun OrderDetailsDialog(
    order: OrderEntity,
    currency: String,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onUpdateStatus: (OrderStatus) -> Unit,
    onOpenWaybill: (() -> Unit)? = null,
    onRequestDeliver: (() -> Unit)? = null,
    onRequestCancel: (() -> Unit)? = null
) {
    var items by remember { mutableStateOf<List<OrderItemEntity>>(emptyList()) }
    var deductedMaterials by remember { mutableStateOf<List<SaleItemMaterialEntity>>(emptyList()) }
    var orderItemMaterials by remember { mutableStateOf<List<OrderItemMaterialEntity>>(emptyList()) }
    var showCancelOrderDialog by remember { mutableStateOf(false) }
    var showInternalWaybillDialog by remember { mutableStateOf(false) }
    var showWaybillPromptOnShip by remember { mutableStateOf(false) }
    val orderShipmentFlow = remember(order.id) { viewModel.getShipmentForOrderFlow(order.id) }
    val orderShipment by orderShipmentFlow.collectAsStateWithLifecycle(initialValue = null)
    val hasShipment = orderShipment != null

    LaunchedEffect(order.id, order.status, order.saleId) {
        items = viewModel.getOrderItems(order.id)
        orderItemMaterials = viewModel.getOrderItemMaterials(order.id)
        deductedMaterials = if (order.status == OrderStatus.DELIVERED.name && !order.saleId.isNullOrBlank()) {
            viewModel.getConsumedMaterialsForSale(order.saleId)
        } else {
            emptyList()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.88f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("تفاصيل الطلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)}", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("العميل: ${order.customerName} (${order.customerPhone})", fontWeight = FontWeight.SemiBold)
                    if (order.customerId != null) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text("عميل مسجل", fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                        }
                    }
                }
                Text("العنوان: ${order.address.ifBlank { "غير محدد" }}", style = MaterialTheme.typography.bodySmall)
                Text("المصدر: ${order.source} • الحالة: ${orderStatusArabicLabel(order.status)} • الدفع: ${order.paymentMethod} (${orderPaymentStatusLabel(order.paymentStatus)})", style = MaterialTheme.typography.bodySmall)

                Spacer(modifier = Modifier.height(10.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                Text("الأصناف المطلوبة (${items.size}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items, key = { it.id }, contentType = { "order_item" }) { item ->
                        val isCustom = item.itemType == ItemType.CUSTOM_JOB.name
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCustom) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp).fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Text("${item.productName} × ${item.quantity}", fontWeight = FontWeight.Bold)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = if (isCustom) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                text = when (item.itemType) {
                                                    ItemType.CUSTOM_JOB.name -> "🛠️ شغل مخصص"
                                                    ItemType.SERVICE.name -> "✨ خدمة"
                                                    ItemType.MATERIAL.name -> "🧱 خامة"
                                                    else -> "📦 منتج"
                                                },
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text("%.2f %s".format(item.subtotal, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                }

                                if (item.discount > 0.0) {
                                    Text("خصم: %.2f %s".format(item.discount, currency), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                }

                                if (isCustom) {
                                    Text(
                                        text = if (item.buyCost != null && item.buyCost > 0.0)
                                            "تكلفة التنفيذ: %.2f %s".format(item.buyCost, currency)
                                        else
                                            "تكلفة التنفيذ: غير محددة (أرباح غير مكتملة البيانات)",
                                        fontSize = 11.sp,
                                        color = if (item.buyCost != null && item.buyCost > 0.0) Color(0xFF2E7D32) else Color(0xFFE65100)
                                    )
                                    val matsForThisItem = orderItemMaterials.filter { it.orderItemId == item.id }
                                    if (matsForThisItem.isNotEmpty()) {
                                        matsForThisItem.forEach { m ->
                                            val qtyStr = com.example.util.UnitPolicy.formatQty(m.quantity)
                                            Text(
                                                text = "• ${m.materialName}: $qtyStr ${m.unit}",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                if (item.notes.isNotBlank()) {
                                    Text("ملاحظات: ${item.notes}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                if (order.status == OrderStatus.DELIVERED.name && deductedMaterials.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("order_details_deducted_materials_section")
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "الخامات المخصومة",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            deductedMaterials.forEach { mat ->
                                val qtyStr = com.example.util.UnitPolicy.formatQty(mat.quantityConsumed)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = mat.materialName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "$qtyStr ${mat.unit}".trim(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val detailsItemsGross = if (items.isNotEmpty()) {
                    com.example.util.sumMoney(items.map { com.example.util.calcLineGross(it.unitPrice, it.quantity) })
                } else {
                    order.itemsTotal
                }
                val detailsItemsDiscount = com.example.util.sumMoney(items.map { com.example.util.round2(it.discount.coerceAtLeast(0.0)) })
                val detailsOrderDiscount = com.example.util.round2(order.discount.coerceAtLeast(0.0))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("مجموع الأصناف:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("%.2f %s".format(detailsItemsGross, currency), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                    if (detailsItemsDiscount > 0.0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("خصم الأصناف:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(
                                "-%.2f %s".format(detailsItemsDiscount, currency),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("order_details_items_discount")
                            )
                        }
                    }
                    if (detailsOrderDiscount > 0.0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("خصم الطلب:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(
                                "-%.2f %s".format(detailsOrderDiscount, currency),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("order_details_order_discount")
                            )
                        }
                    }
                    if (order.shippingCost > 0.0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("الشحن:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("+%.2f %s".format(order.shippingCost, currency), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("الإجمالي الكلي:", fontWeight = FontWeight.Bold)
                        Text(
                            "%.2f %s".format(order.finalAmount, currency),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("order_details_final_amount")
                        )
                    }
                    if (order.depositAmount > 0.005) {
                        val depStatus = orderDepositStatusLabel(order) ?: "مسجل"
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("العربون ($depStatus):", style = MaterialTheme.typography.bodySmall, color = Color(0xFF2E7D32))
                            Text(
                                "%.2f %s".format(order.depositAmount, currency),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF2E7D32),
                                modifier = Modifier.testTag("order_details_deposit_amount")
                            )
                        }
                    }
                    if (order.actualShippingCost != null && order.actualShippingCost > 0.005) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = if (order.status == OrderStatus.RETURNED.name) "تكلفة الشحن المدفوعة (مرتجع):"
                                else "تكلفة الشحن الفعلية (مصروف):",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "%.2f %s".format(order.actualShippingCost, currency),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("order_details_actual_shipping")
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (order.status != OrderStatus.CANCELLED.name && order.status != OrderStatus.RETURNED.name) {
                    OutlinedButton(
                        onClick = {
                            if (onOpenWaybill != null) {
                                onOpenWaybill()
                            } else {
                                showInternalWaybillDialog = true
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("order_waybill_button")
                    ) {
                        Icon(Icons.Default.LocalShipping, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (hasShipment) "بوليصة شحن (موجودة)" else "بوليصة شحن")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (order.status != OrderStatus.CANCELLED.name &&
                    order.status != OrderStatus.RETURNED.name &&
                    order.status != OrderStatus.DELIVERED.name &&
                    order.saleId == null
                ) {
                    Text("تغيير حالة الطلب:", style = MaterialTheme.typography.labelSmall)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { onUpdateStatus(OrderStatus.PREPARING) }, modifier = Modifier.weight(1f)) {
                            Text("تجهيز", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                if (order.status == OrderStatus.PREPARING.name && !hasShipment) {
                                    showWaybillPromptOnShip = true
                                } else {
                                    onUpdateStatus(OrderStatus.SHIPPED)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("شحن", fontSize = 11.sp)
                        }
                        Button(
                            onClick = {
                                if (onRequestDeliver != null) onRequestDeliver()
                                else onUpdateStatus(OrderStatus.DELIVERED)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                            modifier = Modifier.weight(1f).testTag("order_details_deliver_button")
                        ) {
                            Text("تسليم", fontSize = 11.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            val isShippedReturnEligible = order.status == OrderStatus.SHIPPED.name && order.saleId == null
                            if ((isShippedReturnEligible || orderHasUnresolvedDeposit(order)) && onRequestCancel != null) {
                                onRequestCancel()
                            } else {
                                showCancelOrderDialog = true
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().testTag("order_details_cancel_button")
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (order.status == OrderStatus.SHIPPED.name) "إلغاء / مرتجع من الشحن"
                            else "إلغاء الطلب (حفظ كطلب ملغي)",
                            fontSize = 12.sp
                        )
                    }
                } else if (order.status == OrderStatus.DELIVERED.name || order.saleId != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF2E7D32).copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تم تسليم الطلب وإصدار فاتورة بيع للمبيعات والخزينة. الإرجاع يتم حصراً عبر شاشة المرتجعات.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF1B5E20)
                            )
                        }
                    }
                } else if (order.status == OrderStatus.RETURNED.name) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFFBE9E7),
                        modifier = Modifier.fillMaxWidth().testTag("order_details_returned_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.AssignmentReturn, contentDescription = null, tint = Color(0xFFD84315), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تم تسجيل الطلب كمرتجع من الشحن وتحرير المخزون المحجوز تلقائياً دون إصدار فاتورة بيع.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFBF360C)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWaybillPromptOnShip) {
        AlertDialog(
            onDismissRequest = { showWaybillPromptOnShip = false },
            icon = { Icon(Icons.Default.LocalShipping, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("عمل بوليصة شحن الآن؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("سيتم تحويل حالة الطلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)} إلى «تم الشحن». هل تريد إعداد وطباعة بوليصة الشحن الآن؟")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWaybillPromptOnShip = false
                        onUpdateStatus(OrderStatus.SHIPPED)
                        if (onOpenWaybill != null) {
                            onOpenWaybill()
                        } else {
                            showInternalWaybillDialog = true
                        }
                    },
                    modifier = Modifier.testTag("waybill_prompt_yes_button")
                ) {
                    Text("نعم")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showWaybillPromptOnShip = false
                        onUpdateStatus(OrderStatus.SHIPPED)
                    },
                    modifier = Modifier.testTag("waybill_prompt_later_button")
                ) {
                    Text("لاحقاً")
                }
            }
        )
    }

    if (showInternalWaybillDialog) {
        ShipmentDialog(
            order = order,
            viewModel = viewModel,
            onDismiss = { showInternalWaybillDialog = false }
        )
    }

    if (showCancelOrderDialog) {
        AlertDialog(
            onDismissRequest = { showCancelOrderDialog = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("إلغاء الطلب؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("هل أنت متأكد من إلغاء هذا الطلب؟ سيتم حفظ الطلب كـ 'ملغي' في السجل مع الاحتفاظ بكافة بياناته وتاريخه دون حذفه نهائياً.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateStatus(OrderStatus.CANCELLED)
                        showCancelOrderDialog = false
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("نعم، إلغاء الطلب")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showCancelOrderDialog = false }) {
                    Text("تراجع")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShipmentDialog(
    order: OrderEntity,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsState by viewModel.storeSettings.collectAsStateWithLifecycle()
    val effectiveSettings = settingsState ?: StoreSettingsEntity()
    val existingShipmentFlow = remember(order.id) { viewModel.getShipmentForOrderFlow(order.id) }
    val existingShipment by existingShipmentFlow.collectAsStateWithLifecycle(initialValue = null)

    var orderItems by remember { mutableStateOf<List<OrderItemEntity>>(emptyList()) }
    LaunchedEffect(order.id) {
        orderItems = viewModel.getOrderItems(order.id)
    }

    val companies = remember(effectiveSettings.shippingCompaniesJson) {
        parseShippingCompaniesJson(effectiveSettings.shippingCompaniesJson)
    }
    val companyNames = remember(companies) { companies.map { it.name } }

    var initializedForShipmentId by remember { mutableStateOf<String?>(null) }

    val initialCompany = existingShipment?.shippingCompany ?: companies.firstOrNull()?.name.orEmpty()
    val isInitialCustomCompany = initialCompany.isNotBlank() && companyNames.none { it.equals(initialCompany, ignoreCase = true) }

    var selectedCompanyChip by remember {
        mutableStateOf(if (isInitialCustomCompany) "أخرى" else initialCompany)
    }
    var customCompanyName by remember {
        mutableStateOf(if (isInitialCustomCompany) initialCompany else "")
    }
    var trackingNumber by remember { mutableStateOf(existingShipment?.trackingNumber.orEmpty()) }
    var trackingUrl by remember { mutableStateOf(existingShipment?.trackingUrl.orEmpty()) }

    val initialGov = existingShipment?.governorate.orEmpty()
    val isInitialCustomGov = initialGov.isNotBlank() && EGYPT_GOVERNORATES.none { it == initialGov }
    var selectedGovernorate by remember {
        mutableStateOf(if (isInitialCustomGov) "أخرى" else initialGov)
    }
    var customGovernorate by remember {
        mutableStateOf(if (isInitialCustomGov) initialGov else "")
    }
    var govMenuExpanded by remember { mutableStateOf(false) }

    var city by remember { mutableStateOf(existingShipment?.city.orEmpty()) }
    var receiverPhone2 by remember { mutableStateOf(existingShipment?.receiverPhone2.orEmpty()) }
    var parcelCountText by remember { mutableStateOf((existingShipment?.parcelCount ?: 1).toString()) }
    var weightKgText by remember { mutableStateOf(existingShipment?.weightKg?.toString().orEmpty()) }
    var codAmountText by remember {
        mutableStateOf(
            String.format(Locale.US, "%.2f", existingShipment?.codAmount ?: defaultCodAmount(order))
        )
    }
    var allowOpenPackage by remember { mutableStateOf(existingShipment?.allowOpenPackage ?: false) }
    var isFragile by remember { mutableStateOf(existingShipment?.isFragile ?: false) }
    var deliveryNotes by remember {
        mutableStateOf(existingShipment?.deliveryNotes ?: order.notes)
    }
    var showItemsOnLabel by remember { mutableStateOf(existingShipment?.showItemsOnLabel ?: true) }
    var selectedPaperCode by remember {
        mutableStateOf(effectiveSettings.waybillPaperSize.ifBlank { "A6" })
    }

    LaunchedEffect(existingShipment?.id) {
        val sh = existingShipment
        if (sh != null && initializedForShipmentId != sh.id) {
            initializedForShipmentId = sh.id
            val isCustomComp = sh.shippingCompany.isNotBlank() && companyNames.none { it.equals(sh.shippingCompany, ignoreCase = true) }
            selectedCompanyChip = if (isCustomComp) "أخرى" else sh.shippingCompany
            customCompanyName = if (isCustomComp) sh.shippingCompany else ""
            trackingNumber = sh.trackingNumber
            trackingUrl = sh.trackingUrl
            val isCustomG = sh.governorate.isNotBlank() && EGYPT_GOVERNORATES.none { it == sh.governorate }
            selectedGovernorate = if (isCustomG) "أخرى" else sh.governorate
            customGovernorate = if (isCustomG) sh.governorate else ""
            city = sh.city
            receiverPhone2 = sh.receiverPhone2
            parcelCountText = sh.parcelCount.toString()
            weightKgText = sh.weightKg?.toString().orEmpty()
            codAmountText = String.format(Locale.US, "%.2f", sh.codAmount)
            allowOpenPackage = sh.allowOpenPackage
            isFragile = sh.isFragile
            deliveryNotes = sh.deliveryNotes
            showItemsOnLabel = sh.showItemsOnLabel
        }
    }

    val resolvedCompanyName = if (selectedCompanyChip == "أخرى") {
        customCompanyName.trim()
    } else {
        selectedCompanyChip.trim()
    }

    val resolvedGovernorate = if (selectedGovernorate == "أخرى") {
        customGovernorate.trim()
    } else {
        selectedGovernorate.trim()
    }

    val parsedParcelCount = parcelCountText.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val parsedWeightKg = weightKgText.toDoubleOrNull()?.takeIf { it > 0.0 }
    val parsedCodAmount = codAmountText.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0

    val defaultCreatedAt = remember(existingShipment?.id, order.id) {
        existingShipment?.createdAt ?: System.currentTimeMillis()
    }

    val draftShipment = remember(
        existingShipment,
        order.id,
        resolvedCompanyName,
        trackingNumber,
        trackingUrl,
        receiverPhone2,
        resolvedGovernorate,
        city,
        parsedParcelCount,
        parsedWeightKg,
        parsedCodAmount,
        allowOpenPackage,
        isFragile,
        deliveryNotes,
        showItemsOnLabel,
        defaultCreatedAt
    ) {
        ShipmentEntity(
            id = existingShipment?.id ?: "draft_${order.id}",
            orderId = order.id,
            shippingCompany = resolvedCompanyName,
            trackingNumber = trackingNumber.trim(),
            trackingUrl = trackingUrl.trim(),
            receiverPhone2 = receiverPhone2.trim(),
            governorate = resolvedGovernorate,
            city = city.trim(),
            parcelCount = parsedParcelCount,
            weightKg = parsedWeightKg,
            codAmount = parsedCodAmount,
            allowOpenPackage = allowOpenPackage,
            isFragile = isFragile,
            deliveryNotes = deliveryNotes.trim(),
            showItemsOnLabel = showItemsOnLabel,
            createdAt = defaultCreatedAt,
            updatedAt = defaultCreatedAt,
            printedCount = existingShipment?.printedCount ?: 0,
            lastPrintedAt = existingShipment?.lastPrintedAt
        )
    }

    val selectedPaperSpec = remember(selectedPaperCode) {
        PaperSpec.fromWaybillCode(selectedPaperCode)
    }

    val waybillDocument = remember(order, orderItems, draftShipment, effectiveSettings) {
        WaybillDocument.from(
            order = order,
            items = orderItems,
            shipment = draftShipment,
            storeSettings = effectiveSettings
        )
    }

    var previewBitmap by remember {
        mutableStateOf<Bitmap?>(
            WaybillRenderer.renderPreviewBitmap(context, waybillDocument, selectedPaperSpec)
        )
    }
    val previewImageBitmap = remember(previewBitmap) {
        previewBitmap?.asImageBitmap()
    }
    var isInitialPreview by remember { mutableStateOf(true) }

    LaunchedEffect(waybillDocument, selectedPaperSpec) {
        if (isInitialPreview) {
            isInitialPreview = false
            return@LaunchedEffect
        }
        val bmp = if (com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime()) {
            WaybillRenderer.renderPreviewBitmap(context, waybillDocument, selectedPaperSpec)
        } else {
            delay(300)
            withContext(Dispatchers.Default) {
                WaybillRenderer.renderPreviewBitmap(context, waybillDocument, selectedPaperSpec)
            }
        }
        previewBitmap = bmp
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .dialogMaxWidth(540.dp)
                .fillMaxHeight(0.92f)
                .testTag("shipment_dialog")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "بوليصة شحن — طلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)}",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        if ((existingShipment?.printedCount ?: 0) > 0) {
                            Text(
                                text = "تمت الطباعة ${existingShipment?.printedCount} مرة",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF2E7D32)
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1. Live Waybill Preview Card
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shipment_live_preview")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "معاينة البوليصة (${selectedPaperSpec.arabicLabel})",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = order.customerName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .background(Color(0xFFE5E7EB), RoundedCornerShape(8.dp))
                                    .padding(6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                previewImageBitmap?.let { imgBmp ->
                                    Image(
                                        bitmap = imgBmp,
                                        contentDescription = "معاينة البوليصة",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("shipment_preview_bitmap")
                                    )
                                }
                            }
                        }
                    }

                    // 2. Paper Size Selector
                    Text("مقاس الطباعة:", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PaperSpec.waybillEntries.forEach { spec ->
                            FilterChip(
                                selected = selectedPaperSpec == spec,
                                onClick = { selectedPaperCode = spec.code },
                                label = { Text(spec.arabicLabel, fontSize = 12.sp) },
                                modifier = Modifier.testTag("shipment_paper_chip_${spec.code}")
                            )
                        }
                    }

                    // 3. Shipping Company Selector
                    val allCompanyOptions = remember(companyNames) { companyNames + "أخرى" }
                    Text("شركة الشحن:", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        allCompanyOptions.forEach { compName ->
                            FilterChip(
                                selected = selectedCompanyChip.equals(compName, ignoreCase = true),
                                onClick = { selectedCompanyChip = compName },
                                label = { Text(compName, fontSize = 12.sp) },
                                modifier = Modifier.testTag("shipment_company_chip_$compName")
                            )
                        }
                    }
                    if (selectedCompanyChip == "أخرى") {
                        OutlinedTextField(
                            value = customCompanyName,
                            onValueChange = { customCompanyName = it },
                            label = { Text("اسم شركة الشحن") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("shipment_company_custom_input")
                        )
                    }

                    // 4. Tracking Number + Paste Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = trackingNumber,
                            onValueChange = { trackingNumber = normalizeArabicDigits(it) },
                            label = { Text("رقم التتبع / البوليصة") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_tracking_input")
                        )
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (pasted.isNotEmpty()) {
                                    trackingNumber = normalizeArabicDigits(pasted)
                                }
                            },
                            modifier = Modifier.testTag("shipment_paste_tracking_button")
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "لصق", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("لصق", fontSize = 12.sp)
                        }
                    }

                    // 5. Governorate & City/Area
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedTextField(
                                value = selectedGovernorate.ifBlank { "اختر المحافظة" },
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("المحافظة") },
                                trailingIcon = {
                                    IconButton(onClick = { govMenuExpanded = !govMenuExpanded }) {
                                        Icon(
                                            if (govMenuExpanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                                            contentDescription = "اختيار المحافظة"
                                        )
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { govMenuExpanded = true }
                                    .testTag("shipment_governorate_selector")
                            )
                            if (govMenuExpanded) {
                                DropdownMenu(
                                    expanded = true,
                                    onDismissRequest = { govMenuExpanded = false }
                                ) {
                                    (EGYPT_GOVERNORATES + "أخرى").forEach { gov ->
                                        DropdownMenuItem(
                                            text = { Text(gov) },
                                            onClick = {
                                                selectedGovernorate = gov
                                                govMenuExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = city,
                            onValueChange = { city = it },
                            label = { Text("المنطقة / المدينة") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_city_input")
                        )
                    }

                    if (selectedGovernorate == "أخرى") {
                        OutlinedTextField(
                            value = customGovernorate,
                            onValueChange = { customGovernorate = it },
                            label = { Text("اسم المحافظة") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("shipment_governorate_custom_input")
                        )
                    }

                    // 6. Receiver Phone 2 & Parcel Count & Weight
                    OutlinedTextField(
                        value = receiverPhone2,
                        onValueChange = { receiverPhone2 = normalizeArabicDigits(it) },
                        label = { Text("تليفون ثانٍ (اختياري)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shipment_phone2_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = parcelCountText,
                            onValueChange = { parcelCountText = normalizeArabicDigits(it).filter { ch -> ch.isDigit() } },
                            label = { Text("عدد الطرود") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_parcel_count_input")
                        )
                        OutlinedTextField(
                            value = weightKgText,
                            onValueChange = { weightKgText = normalizeArabicDigits(it) },
                            label = { Text("الوزن كجم") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_weight_input")
                        )
                    }

                    // 7. COD Amount + Warning if different from order.finalAmount
                    OutlinedTextField(
                        value = codAmountText,
                        onValueChange = { codAmountText = normalizeArabicDigits(it) },
                        label = { Text("مبلغ التحصيل عند الاستلام (${effectiveSettings.currencySymbol})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        trailingIcon = {
                            TextButton(
                                onClick = {
                                    codAmountText = String.format(Locale.US, "%.2f", defaultCodAmount(order))
                                },
                                modifier = Modifier.testTag("shipment_cod_reset_button")
                            ) {
                                Text("الافتراضي", fontSize = 11.sp)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shipment_cod_input")
                    )

                    if (abs(parsedCodAmount - order.finalAmount) > 0.01) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFFFF3E0),
                            border = BorderStroke(1.dp, Color(0xFFFFB74D)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("shipment_cod_mismatch_warning")
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFE65100),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "تنبيه: مبلغ التحصيل (${formatCurrencyAmount(parsedCodAmount)}) يختلف عن إجمالي الطلب (${formatCurrencyAmount(order.finalAmount)}) — هذا التعديل على البوليصة فقط ولا يغير حسابات الطلب.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFE65100)
                                )
                            }
                        }
                    }

                    // 8. Package Flags & Show Items Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = isFragile,
                            onClick = { isFragile = !isFragile },
                            label = { Text("⚠️ قابل للكسر (هش)") },
                            modifier = Modifier.testTag("shipment_fragile_toggle")
                        )
                        FilterChip(
                            selected = allowOpenPackage,
                            onClick = { allowOpenPackage = !allowOpenPackage },
                            label = { Text("📦 يُفتح عند الاستلام") },
                            modifier = Modifier.testTag("shipment_open_package_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("إظهار الأصناف على البوليصة (اسم وكمية فقط بدون أسعار)", fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = showItemsOnLabel,
                            onCheckedChange = { showItemsOnLabel = it },
                            modifier = Modifier.testTag("shipment_show_items_switch")
                        )
                    }

                    // 9. Delivery Notes
                    OutlinedTextField(
                        value = deliveryNotes,
                        onValueChange = { deliveryNotes = it },
                        label = { Text("تعليمات التسليم للمندوب") },
                        minLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shipment_delivery_notes_input")
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // Action Buttons
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    viewModel.saveShipmentSuspend(draftShipment)
                                    viewModel.showMessage("تم حفظ بوليصة الشحن")
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_save_button")
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("حفظ", fontSize = 12.sp)
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                    if (saveRes.isSuccess) {
                                        val savedDoc = WaybillDocument.from(
                                            order = order,
                                            items = orderItems,
                                            shipment = saveRes.getOrNull(),
                                            storeSettings = effectiveSettings
                                        )
                                        PrintCoordinator(context).printDocument(
                                            doc = WaybillPrintableDocument(savedDoc),
                                            paper = selectedPaperSpec,
                                            onPrinted = { viewModel.markShipmentPrinted(order.id) },
                                            onMessage = { viewModel.showMessage(it) }
                                        )
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_print_button")
                        ) {
                            Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("طباعة", fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                    if (saveRes.isSuccess) {
                                        val savedDoc = WaybillDocument.from(
                                            order = order,
                                            items = orderItems,
                                            shipment = saveRes.getOrNull(),
                                            storeSettings = effectiveSettings
                                        )
                                        ShareHelper.shareWaybillPdf(context, savedDoc, selectedPaperSpec)
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_share_pdf_button")
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("مشاركة PDF", fontSize = 11.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                    if (saveRes.isSuccess) {
                                        val savedDoc = WaybillDocument.from(
                                            order = order,
                                            items = orderItems,
                                            shipment = saveRes.getOrNull(),
                                            storeSettings = effectiveSettings
                                        )
                                        ShareHelper.shareWaybillImage(context, savedDoc, selectedPaperSpec)
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_share_image_button")
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("مشاركة صورة", fontSize = 11.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                    if (saveRes.isSuccess) {
                                        val savedDoc = WaybillDocument.from(
                                            order = order,
                                            items = orderItems,
                                            shipment = saveRes.getOrNull(),
                                            storeSettings = effectiveSettings
                                        )
                                        val pdfFile = com.example.util.invoice.WaybillRenderer.renderToPdfFile(context, savedDoc, selectedPaperSpec)
                                        if (pdfFile != null) {
                                            ShareHelper.sharePdfToWhatsApp(
                                                context = context,
                                                file = pdfFile,
                                                title = "بوليصة شحن #${com.example.util.InvoiceNumbering.format(order.orderNumber)}",
                                                recipientPhone = order.customerPhone,
                                                defaultCountryCode = effectiveSettings.defaultCountryCode
                                            )
                                        } else {
                                            viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF1B5E20)),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_whatsapp_pdf_button")
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("PDF واتساب", fontSize = 11.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                    if (saveRes.isSuccess) {
                                        val savedDoc = WaybillDocument.from(
                                            order = order,
                                            items = orderItems,
                                            shipment = saveRes.getOrNull(),
                                            storeSettings = effectiveSettings
                                        )
                                        val pngFile = com.example.util.invoice.WaybillRenderer.renderToPngFile(context, savedDoc, selectedPaperSpec)
                                        if (pngFile != null) {
                                            ShareHelper.shareImageToWhatsApp(
                                                context = context,
                                                file = pngFile,
                                                title = "بوليصة شحن #${com.example.util.InvoiceNumbering.format(order.orderNumber)}",
                                                recipientPhone = order.customerPhone,
                                                defaultCountryCode = effectiveSettings.defaultCountryCode
                                            )
                                        } else {
                                            viewModel.showMessage("حدث خطأ أثناء إنشاء صورة البوليصة")
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF1B5E20)),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipment_whatsapp_image_button")
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("صورة واتساب", fontSize = 11.sp)
                        }
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                val saveRes = viewModel.saveShipmentSuspend(draftShipment)
                                val savedSh = saveRes.getOrDefault(draftShipment)
                                val matchingComp = companies.firstOrNull {
                                    it.name.equals(savedSh.shippingCompany, ignoreCase = true)
                                }
                                val resolvedUrl = resolveTrackingUrl(
                                    trackingNumber = savedSh.trackingNumber,
                                    explicitTrackingUrl = savedSh.trackingUrl,
                                    companyTemplate = matchingComp?.trackingUrlTemplate
                                )
                                val totalOrderDiscount = com.example.util.round2(
                                    com.example.util.sumMoney(orderItems.map { com.example.util.round2(it.discount.coerceAtLeast(0.0)) }) +
                                        com.example.util.round2(order.discount.coerceAtLeast(0.0))
                                )
                                val waMsg = formatWhatsAppShippingMessage(
                                    template = effectiveSettings.whatsappShippingTemplate,
                                    customerName = order.customerName,
                                    orderNumber = order.orderNumber,
                                    shippingCompany = savedSh.shippingCompany,
                                    trackingNumber = savedSh.trackingNumber,
                                    codAmount = savedSh.codAmount,
                                    currencySymbol = effectiveSettings.currencySymbol,
                                    trackingUrl = resolvedUrl,
                                    discountAmount = totalOrderDiscount
                                )
                                ShareHelper.openWhatsAppChat(
                                    context = context,
                                    phone = order.customerPhone,
                                    message = waMsg,
                                    defaultCountryCode = effectiveSettings.defaultCountryCode
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF25D366)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shipment_whatsapp_button")
                    ) {
                        Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("إرسال للعميل على واتساب", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
