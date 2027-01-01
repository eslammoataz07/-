package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.MatgariApp
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.pos.HeldCustomProductSnapshot
import com.example.util.pos.HeldSaleLine
import com.example.util.pos.HeldSaleRecord
import com.example.util.pos.HeldSaleSummary
import com.example.util.pos.HeldSalesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainViewModel @JvmOverloads constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : AndroidViewModel(application) {

    private val repository: StoreRepository = (application as MatgariApp).repository
    val db = (application as MatgariApp).database

    val authManager: com.example.core.security.AuthManager = (application as MatgariApp).authManager
    val biometricSettings: com.example.core.security.BiometricSettingsManager = (application as MatgariApp).biometricSettings
    val autoBackupManager: com.example.util.AutoBackupManager = (application as MatgariApp).autoBackupManager
    val googleDriveManager: com.example.util.GoogleDriveManager = (application as MatgariApp).googleDriveManager
    val driveState: StateFlow<com.example.util.DriveState> = googleDriveManager.state
    val cloudSyncManager: com.example.cloud.CloudSyncManager
        get() = (getApplication<Application>() as MatgariApp).cloudSyncManager
    var biometricAuthenticator: com.example.core.security.BiometricAuthenticator
        get() = (getApplication<Application>() as MatgariApp).biometricAuthenticator
        set(value) {
            (getApplication<Application>() as MatgariApp).biometricAuthenticator = value
        }

    @androidx.annotation.VisibleForTesting
    internal var preClearBackupRunnerForTesting: (() -> Result<File>)? = null

    // Current User & Auth Session (delegated to AuthManager)
    val currentUser: StateFlow<UserEntity?> = authManager.currentUser
    val isLocked: StateFlow<Boolean> = authManager.isLocked
    val isAuthReady: StateFlow<Boolean> = authManager.isAuthReady
    val appLockEnabled: StateFlow<Boolean> = authManager.appLockEnabled
    val passwordResetNotice: StateFlow<String?> = authManager.passwordResetNotice
    val pendingPinChangeUser: StateFlow<UserEntity?> = authManager.pendingPinChangeUser
    val mustChangePinUser: StateFlow<UserEntity?> = authManager.mustChangePinUser
    val selectedLoginUserId: StateFlow<String?> = authManager.selectedLoginUserId
    val lastLoginUserId: StateFlow<String?> = authManager.lastLoginUserId
    val reauthSessionActive: StateFlow<Boolean> = authManager.reauthSessionActive
    val lastReauthTimestamp: StateFlow<Long> = authManager.lastReauthTimestamp
    val skipScreenReauthAfterUnlock: StateFlow<Boolean> = authManager.skipScreenReauthAfterUnlock
    val autoBackupState: StateFlow<com.example.util.AutoBackupState> = autoBackupManager.state

    private val _biometricSuggestionUser = MutableStateFlow<UserEntity?>(null)
    val biometricSuggestionUser: StateFlow<UserEntity?> = _biometricSuggestionUser.asStateFlow()

    companion object {
        const val CONFIRMATION_WORD_WIPE = "مسح"
        const val CONFIRMATION_WORD_RESTORE = "استعادة"
        private const val SAVED_KEY_CART_JSON = "pos_saved_cart_json"
        private const val SAVED_KEY_CUSTOMER_JSON = "pos_saved_customer_json"
        private const val SAVED_KEY_DISCOUNT = "pos_saved_discount"
        private const val SAVED_KEY_TAX_ENABLED = "pos_saved_tax_enabled"
    }

    // Store Settings
    val storeSettings = repository.storeSettings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        StoreSettingsEntity()
    )

    // Media Subsystem (Phase A-E)
    val mediaPrefs: com.example.util.media.MediaPrefs by lazy {
        com.example.util.media.MediaPrefs(getApplication())
    }
    val mediaStorage: com.example.util.media.MediaStorage by lazy {
        com.example.util.media.MediaStorage(getApplication())
    }
    val mediaRepository: com.example.util.media.MediaRepository by lazy {
        com.example.util.media.MediaRepository(
            db = db,
            storage = mediaStorage,
            prefs = mediaPrefs,
            deviceIdProvider = { (getApplication<Application>() as MatgariApp).deviceIdentity.deviceId }
        )
    }
    private val _showThumbsInLists = MutableStateFlow(mediaPrefs.showThumbsInLists)
    val showThumbsInLists: StateFlow<Boolean> = _showThumbsInLists.asStateFlow()
    fun setShowThumbsInLists(enabled: Boolean) {
        mediaPrefs.showThumbsInLists = enabled
        _showThumbsInLists.value = enabled
    }
    private val _showThumbsInPos = MutableStateFlow(mediaPrefs.showThumbsInPos)
    val showThumbsInPos: StateFlow<Boolean> = _showThumbsInPos.asStateFlow()
    fun setShowThumbsInPos(enabled: Boolean) {
        mediaPrefs.showThumbsInPos = enabled
        _showThumbsInPos.value = enabled
    }
    val productThumbMap: StateFlow<Map<String, String>> = mediaRepository
        .observeProductPrimaryThumbMap()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val purchaseDocCounts: StateFlow<Map<String, Int>> = mediaRepository
        .observePurchaseDocCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val damageImageCounts: StateFlow<Map<String, Int>> = mediaRepository
        .observeDamageImageCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // Master & Small Configuration Flows (growing transactional tables use SQL aggregates & paged queries)
    val products = repository.allProducts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeProducts = repository.activeProducts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val lowStockProducts = repository.lowStockProducts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = repository.allCategories.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val customers = repository.allCustomers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeCustomers = repository.activeCustomers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val customersWithDebt = repository.customersWithDebt.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val suppliers = repository.allSuppliers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeSuppliers = repository.activeSuppliers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val accounts = repository.allAccounts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val users = repository.allUsers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingOrdersCount = repository.pendingOrdersCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val materials = repository.allMaterials.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeMaterials = repository.activeMaterials.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sellableItems = repository.sellableItems.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reservedStockMap = repository.getReservedStockByProductFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // Lightweight Counts & Recent Items
    val recentDashboardSales = repository.recentSales.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val totalSalesCount = repository.totalSalesCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalPurchasesCount = repository.totalPurchasesCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalExpensesCount = repository.totalExpensesCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalIncomesCount = repository.totalIncomesCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalTransactionsCount = repository.totalTransactionsCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalAuditLogsCount = repository.totalAuditLogsCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val totalOrdersCount = repository.totalOrdersCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    // SQL-backed alert badge counts & lazy dialog lists
    val lowStockAlertCount = repository.lowStockAlertCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val customerDebtsAlertCount = repository.customerDebtsAlertCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val supplierDebtsAlertCount = repository.supplierDebtsAlertCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun observeLowStockAlertItems(): Flow<List<ProductEntity>> = repository.lowStockAlertItems
    fun observeCustomersWithDebtAlert(): Flow<List<CustomerEntity>> = repository.customersWithDebtAlert
    fun observeSuppliersWithDebtAlert(): Flow<List<SupplierEntity>> = repository.suppliersWithDebtAlert

    fun searchProductsLimited(query: String, limit: Int): Flow<List<ProductEntity>> =
        repository.searchProductsLimited(query, limit)

    fun searchCustomersLimited(query: String, limit: Int): Flow<List<CustomerEntity>> =
        repository.searchCustomersLimited(query, limit)

    fun searchSuppliersLimited(query: String, limit: Int): Flow<List<SupplierEntity>> =
        repository.searchSuppliersLimited(query, limit)

    // Aggregates
    val totalInventoryCost = repository.totalInventoryCost.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)
    val totalInventoryRetail = repository.totalInventoryRetail.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)
    val totalCustomerDebt = repository.totalCustomerDebt.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)
    val totalSupplierDebt = repository.totalSupplierDebt.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)
    val totalAccountsBalance = repository.totalAccountsBalance.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    val capitalSnapshot: StateFlow<CapitalSnapshot?> = combine(
        combine(
            repository.totalBalance,
            repository.inventoryTotals,
            repository.receivablesTotal
        ) { cash, inv, rec -> Triple(cash, inv, rec) },
        combine(
            repository.supplierAdvancesTotal,
            repository.payablesTotal,
            repository.customerCreditsTotal
        ) { suppAdv, pay, custCred -> Triple(suppAdv, pay, custCred) }
    ) { (cash, inv, rec), (suppAdv, pay, custCred) ->
        CapitalSnapshot.fromAggregates(
            cash = cash,
            inventoryTotals = inv,
            receivables = rec,
            supplierAdvances = suppAdv,
            payables = pay,
            customerCredits = custCred
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    // POS Cart State
    private val _cart = MutableStateFlow<List<CartItem>>(emptyList())
    val cart: StateFlow<List<CartItem>> = _cart.asStateFlow()

    private val _selectedCustomer = MutableStateFlow<CustomerEntity?>(null)
    val selectedCustomer: StateFlow<CustomerEntity?> = _selectedCustomer.asStateFlow()

    private val _posDiscount = MutableStateFlow(0.0)
    val posDiscount: StateFlow<Double> = _posDiscount.asStateFlow()

    private val _posDefaultDiscountSuggestedPercent = MutableStateFlow<Double?>(null)
    val posDefaultDiscountSuggestedPercent: StateFlow<Double?> = _posDefaultDiscountSuggestedPercent.asStateFlow()
    private val _posMerchantDiscountAppliedPercent = MutableStateFlow<Double?>(null)
    val posMerchantDiscountAppliedPercent: StateFlow<Double?> = _posMerchantDiscountAppliedPercent.asStateFlow()
    private val _posMerchantDiscountDismissed = MutableStateFlow(false)
    val posMerchantDiscountDismissed: StateFlow<Boolean> = _posMerchantDiscountDismissed.asStateFlow()

    private val _posTaxEnabled = MutableStateFlow(false)
    val posTaxEnabled: StateFlow<Boolean> = _posTaxEnabled.asStateFlow()

    // Checkout concurrency guard & per-attempt idempotent saleId
    private val checkoutMutex = Mutex()
    private val _isCheckoutInProgress = MutableStateFlow(false)
    val isCheckoutInProgress: StateFlow<Boolean> = _isCheckoutInProgress.asStateFlow()

    // Sale Return concurrency guard
    private val returnMutex = Mutex()
    private val _isReturnInProgress = MutableStateFlow(false)
    val isReturnInProgress: StateFlow<Boolean> = _isReturnInProgress.asStateFlow()

    // Purchase Return concurrency guard
    private val purchaseReturnMutex = Mutex()
    private val _isPurchaseReturnInProgress = MutableStateFlow(false)
    val isPurchaseReturnInProgress: StateFlow<Boolean> = _isPurchaseReturnInProgress.asStateFlow()

    // Order Creation concurrency guard
    private val orderCreateMutex = Mutex()
    private val _isOrderSaving = MutableStateFlow(false)
    val isOrderSaving: StateFlow<Boolean> = _isOrderSaving.asStateFlow()

    // Purchase Checkout concurrency guard & per-attempt idempotent purchaseId
    private val purchaseCheckoutMutex = Mutex()
    private val _isPurchaseCheckoutInProgress = MutableStateFlow(false)
    val isPurchaseCheckoutInProgress: StateFlow<Boolean> = _isPurchaseCheckoutInProgress.asStateFlow()

    // Supplier Payment concurrency guard
    private val supplierPaymentMutex = Mutex()
    private val _isSupplierPaymentInProgress = MutableStateFlow(false)
    val isSupplierPaymentInProgress: StateFlow<Boolean> = _isSupplierPaymentInProgress.asStateFlow()

    // Inventory Count approval concurrency guard & draft auto-save state
    private val approveInventoryCountMutex = Mutex()
    private val _isApprovingInventoryCount = MutableStateFlow(false)
    val isApprovingInventoryCount: StateFlow<Boolean> = _isApprovingInventoryCount.asStateFlow()
    private var inventoryDraftSaveJob: kotlinx.coroutines.Job? = null

    // Product & Customer save concurrency guards
    private val _isProductSaving = MutableStateFlow(false)
    val isProductSaving: StateFlow<Boolean> = _isProductSaving.asStateFlow()

    private val _isCustomerSaving = MutableStateFlow(false)
    val isCustomerSaving: StateFlow<Boolean> = _isCustomerSaving.asStateFlow()

    private val _isCustomerActionSaving = MutableStateFlow(false)
    val isCustomerActionSaving: StateFlow<Boolean> = _isCustomerActionSaving.asStateFlow()

    val activeInventoryDraft: StateFlow<InventoryCountDraftEntity?> = repository.getActiveInventoryDraftFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeInventoryDraftItems: StateFlow<List<InventoryCountDraftItemEntity>> = repository.getActiveInventoryDraftFlow()
        .flatMapLatest { draft ->
            if (draft == null) flowOf(emptyList()) else repository.getInventoryDraftItemsFlow(draft.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val purchaseAttemptLock = Any()
    @Volatile
    private var currentPurchaseAttemptId: String? = null

    internal fun getOrCreatePurchaseAttemptId(): String = synchronized(purchaseAttemptLock) {
        currentPurchaseAttemptId ?: UUID.randomUUID().toString().also { currentPurchaseAttemptId = it }
    }

    internal fun invalidatePurchaseAttemptId() {
        synchronized(purchaseAttemptLock) {
            currentPurchaseAttemptId = null
        }
    }

    private val saleAttemptLock = Any()
    @Volatile
    private var currentSaleAttemptId: String? = null

    internal fun getOrCreateSaleAttemptId(): String = synchronized(saleAttemptLock) {
        currentSaleAttemptId ?: UUID.randomUUID().toString().also { currentSaleAttemptId = it }
    }

    internal fun invalidateSaleAttemptId() {
        synchronized(saleAttemptLock) {
            currentSaleAttemptId = null
        }
        persistPosStateToSavedState()
    }

    private fun persistPosStateToSavedState() {
        runCatching {
            val cartList = _cart.value
            if (cartList.isEmpty()) {
                savedStateHandle.remove<String>(SAVED_KEY_CART_JSON)
            } else {
                savedStateHandle[SAVED_KEY_CART_JSON] = PosSavedStateCodec.encodeCart(cartList)
            }
            val custJson = PosSavedStateCodec.encodeCustomer(_selectedCustomer.value)
            if (custJson == null) {
                savedStateHandle.remove<String>(SAVED_KEY_CUSTOMER_JSON)
            } else {
                savedStateHandle[SAVED_KEY_CUSTOMER_JSON] = custJson
            }
            savedStateHandle[SAVED_KEY_DISCOUNT] = _posDiscount.value
            savedStateHandle[SAVED_KEY_TAX_ENABLED] = _posTaxEnabled.value
        }
    }

    private fun restorePosStateFromSavedState() {
        runCatching {
            val cartJson = savedStateHandle.get<String>(SAVED_KEY_CART_JSON)
            if (!cartJson.isNullOrBlank()) {
                val restoredCart = PosSavedStateCodec.decodeCart(cartJson)
                if (restoredCart.isNotEmpty()) {
                    _cart.value = restoredCart
                }
            }
            val custJson = savedStateHandle.get<String>(SAVED_KEY_CUSTOMER_JSON)
            if (!custJson.isNullOrBlank()) {
                _selectedCustomer.value = PosSavedStateCodec.decodeCustomer(custJson)
            }
            savedStateHandle.get<Double>(SAVED_KEY_DISCOUNT)?.let { disc ->
                _posDiscount.value = com.example.util.round2(disc.coerceAtLeast(0.0))
            }
            savedStateHandle.get<Boolean>(SAVED_KEY_TAX_ENABLED)?.let { tax ->
                _posTaxEnabled.value = tax
            }
        }
    }

    // Held POS Sales State
    var heldSalesClock: () -> Long = { System.currentTimeMillis() }
    private val _heldSales = MutableStateFlow<List<HeldSaleSummary>>(emptyList())
    val heldSales: StateFlow<List<HeldSaleSummary>> = _heldSales.asStateFlow()

    init {
        restorePosStateFromSavedState()
        refreshHeldSalesAsync()
    }

    // Purchases Cart State
    private val _purchaseCart = MutableStateFlow<List<PurchaseCartItem>>(emptyList())
    val purchaseCart: StateFlow<List<PurchaseCartItem>> = _purchaseCart.asStateFlow()

    private val _selectedSupplier = MutableStateFlow<SupplierEntity?>(null)
    val selectedSupplier: StateFlow<SupplierEntity?> = _selectedSupplier.asStateFlow()

    // UI Feedback
    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun clearMessage() {
        _snackbarMessage.value = null
    }

    // ----------------------------------------------------
    // Authentication & PIN Management (AuthManager)
    // ----------------------------------------------------
    fun login(userId: String, pin: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val result = authManager.login(userId, pin)
            if (result.isSuccess) {
                showMessage("مرحباً ${result.getOrNull()?.fullName}")
                onResult(true, null)
            } else {
                val err = result.exceptionOrNull()?.message ?: "فشل تسجيل الدخول"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun unlock(pin: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val result = authManager.unlock(pin)
            if (result.isSuccess) {
                onResult(true, null)
            } else {
                val err = result.exceptionOrNull()?.message ?: "رمز PIN غير صحيح"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun lockApp() {
        authManager.lock()
    }

    fun switchUser(targetUserId: String? = null) {
        authManager.switchUser(targetUserId)
    }

    fun logout() {
        authManager.logout()
        showMessage("تم تسجيل الخروج وقفل النظام")
    }

    suspend fun changeUserPinDirect(userId: String, newPin: String): Result<Unit> {
        val wasMandatoryChange = authManager.pendingPinChangeUser.value?.id == userId ||
                authManager.currentUser.value?.let { it.id == userId && it.mustChangePin } == true
        val res = authManager.changePin(userId, newPin)
        if (res.isSuccess) {
            showMessage("تم تحديث رمز PIN بنجاح")
            if (wasMandatoryChange) {
                val updatedUser = authManager.currentUser.value ?: db.userDao().getUserById(userId)
                if (updatedUser != null &&
                    biometricSettings.isGlobalBiometricEnabled() &&
                    !biometricSettings.isBiometricEnabledForUser(updatedUser.id)
                ) {
                    val cap = biometricAuthenticator.checkCapability(getApplication())
                    val eligible = cap == com.example.core.security.BiometricCapability.STRONG_AVAILABLE ||
                            (cap == com.example.core.security.BiometricCapability.WEAK_ONLY &&
                                    biometricSettings.isUserEligibleForWeakBiometric(updatedUser))
                    if (eligible) {
                        _biometricSuggestionUser.value = updatedUser
                    }
                }
            }
        } else {
            val err = res.exceptionOrNull()?.message ?: "فشل تحديث رمز PIN"
            showMessage(err)
        }
        return res
    }

    fun changeUserPin(
        userId: String,
        newPin: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ): kotlinx.coroutines.Job = viewModelScope.launch {
        val res = changeUserPinDirect(userId, newPin)
        if (res.isSuccess) {
            onSuccess()
        } else {
            val err = res.exceptionOrNull()?.message ?: "فشل تحديث رمز PIN"
            onError(err)
        }
    }

    fun dismissBiometricSuggestion() {
        _biometricSuggestionUser.value = null
    }

    fun isScreenReauthenticated(): Boolean {
        return authManager.isScreenReauthenticated()
    }

    fun enableSkipScreenReauthWithPin(
        pin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.enableSkipScreenReauthWithPin(pin)
            if (res.isSuccess) {
                showMessage("تم تفعيل الدخول المباشر للشاشات الحساسة")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تفعيل هذا الخيار"
                onResult(false, err)
            }
        }
    }

    fun enableSkipScreenReauthWithBiometric(
        authResult: com.example.core.security.BiometricAuthResult = com.example.core.security.BiometricAuthResult.Success,
        capability: com.example.core.security.BiometricCapability = biometricAuthenticator.checkCapability(getApplication()),
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.enableSkipScreenReauthWithBiometric(authResult, capability)
            if (res.isSuccess) {
                showMessage("تم تفعيل الدخول المباشر للشاشات الحساسة")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "فشل التحقق بالبصمة"
                onResult(false, err)
            }
        }
    }

    fun disableSkipScreenReauth(
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.disableSkipScreenReauth()
            if (res.isSuccess) {
                showMessage("تمت إعادة تفعيل التحقق للشاشات الحساسة")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تغيير هذا الإعداد"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun invalidateScreenReauth() {
        authManager.invalidateScreenReauth()
    }

    fun reauthenticateScreenWithPin(
        pin: String,
        screenName: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val res = authManager.reauthenticateWithPin(pin, screenName)
            if (res.isSuccess) {
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "رمز PIN غير صحيح"
                onResult(false, err)
            }
        }
    }

    fun reauthenticateScreenWithBiometric(
        screenName: String,
        authResult: com.example.core.security.BiometricAuthResult = com.example.core.security.BiometricAuthResult.Success,
        capability: com.example.core.security.BiometricCapability = biometricAuthenticator.checkCapability(getApplication()),
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val res = authManager.reauthenticateWithBiometric(screenName, authResult, capability)
            if (res.isSuccess) {
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "فشل التحقق بالبصمة"
                onResult(false, err)
            }
        }
    }

    suspend fun verifyAdminPin(pin: String, operationDescription: String = "تفويض عملية حساسة"): Result<UserEntity> {
        return authManager.verifyAdminPin(pin, operationDescription)
    }

    fun loginWithBiometric(userId: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val capability = biometricAuthenticator.checkCapability(getApplication())
            val result = authManager.loginWithBiometric(userId, capability)
            if (result.isSuccess) {
                showMessage("مرحباً ${result.getOrNull()?.fullName}")
                onResult(true, null)
            } else {
                val err = result.exceptionOrNull()?.message ?: "فشل تسجيل الدخول بالبصمة"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun loginWithPattern(userId: String, pattern: List<Int>, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val result = authManager.loginWithPattern(userId, pattern)
            if (result.isSuccess) {
                showMessage("مرحباً ${result.getOrNull()?.fullName}")
                onResult(true, null)
            } else {
                val err = result.exceptionOrNull()?.message ?: com.example.ui.components.PatternLockUtils.MSG_PATTERN_INVALID
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun unlockWithPattern(pattern: List<Int>, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val result = authManager.unlockWithPattern(pattern)
            if (result.isSuccess) {
                onResult(true, null)
            } else {
                val err = result.exceptionOrNull()?.message ?: com.example.ui.components.PatternLockUtils.MSG_PATTERN_INVALID
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun setAllowWeakAuthForPrivileged(
        enabled: Boolean,
        adminPin: String = "",
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.setAllowWeakAuthForPrivileged(enabled, adminPin)
            if (res.isSuccess) {
                showMessage(
                    if (enabled) "تم السماح بالدخول بالوجه للمدير وأصحاب الصلاحيات الحساسة"
                    else "تم إيقاف الدخول بالوجه للمدير وأصحاب الصلاحيات الحساسة"
                )
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تعديل إعداد الوجه"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun setPatternForUser(
        targetUserId: String,
        currentPin: String,
        pattern: List<Int>,
        confirmPattern: List<Int> = pattern,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.setPatternForUser(targetUserId, currentPin, pattern, confirmPattern)
            if (res.isSuccess) {
                showMessage(com.example.ui.components.PatternLockUtils.MSG_PATTERN_ENABLED)
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر حفظ النقش"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun removePatternForUser(
        targetUserId: String,
        currentPin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.removePatternForUser(targetUserId, currentPin)
            if (res.isSuccess) {
                showMessage("تم إلغاء النقش بنجاح")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر إلغاء النقش"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun enableBiometricForUser(targetUser: UserEntity, adminUser: UserEntity, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val capability = biometricAuthenticator.checkCapability(getApplication())
            val res = authManager.enableBiometricForUser(targetUser, adminUser, capability)
            if (res.isSuccess) {
                showMessage("تم تفعيل الدخول بالبصمة للمستخدم: ${targetUser.fullName}")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تفعيل البصمة"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun disableBiometricForUser(targetUser: UserEntity, reason: String = "إلغاء من إدارة المستخدمين") {
        viewModelScope.launch {
            authManager.disableBiometricForUserWithAudit(targetUser, currentUser.value, reason)
            showMessage("تم إيقاف الدخول بالبصمة للمستخدم: ${targetUser.fullName}")
        }
    }

    fun enableAppLock(
        newPin: String,
        confirmPin: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.enableAppLock(
                newPin = newPin,
                confirmPin = confirmPin,
                question1 = question1,
                answer1 = answer1,
                question2 = question2,
                answer2 = answer2
            )
            if (res.isSuccess) {
                showMessage("تم تفعيل حماية التطبيق بكلمة المرور وأسئلة الاسترداد بنجاح")
                val updatedUser = authManager.currentUser.value
                if (updatedUser != null &&
                    biometricSettings.isGlobalBiometricEnabled() &&
                    !biometricSettings.isBiometricEnabledForUser(updatedUser.id)
                ) {
                    val cap = biometricAuthenticator.checkCapability(getApplication())
                    val eligible = cap == com.example.core.security.BiometricCapability.STRONG_AVAILABLE ||
                            (cap == com.example.core.security.BiometricCapability.WEAK_ONLY &&
                                    biometricSettings.isUserEligibleForWeakBiometric(updatedUser))
                    if (eligible) {
                        _biometricSuggestionUser.value = updatedUser
                    }
                }
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تفعيل كلمة المرور"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun disableAppLock(
        currentPin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.disableAppLock(currentPin)
            if (res.isSuccess) {
                showMessage("تم إيقاف حماية التطبيق بكلمة المرور")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر إيقاف كلمة المرور"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    suspend fun verifyAdminPinForCloudAction(adminPin: String, actionDescription: String): Result<UserEntity> {
        return authManager.verifyAdminPin(adminPin.trim(), actionDescription)
    }

    fun changeOwnPinWithOldPin(
        oldPin: String,
        newPin: String,
        confirmPin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val user = currentUser.value
            if (user == null) {
                onResult(false, "لا توجد جلسة مستخدم نشطة")
                return@launch
            }
            if (newPin != confirmPin) {
                onResult(false, "الرقمان السريان الجديدان غير متطابقين")
                return@launch
            }
            val verifyRes = authManager.reauthenticateWithPin(oldPin, "تغيير كلمة المرور")
            if (verifyRes.isFailure) {
                val err = verifyRes.exceptionOrNull()?.message ?: "كلمة المرور الحالية غير صحيحة"
                onResult(false, err)
                return@launch
            }
            val changeRes = changeUserPinDirect(user.id, newPin)
            if (changeRes.isSuccess) {
                onResult(true, null)
            } else {
                onResult(false, changeRes.exceptionOrNull()?.message ?: "فشل تغيير كلمة المرور")
            }
        }
    }

    fun updateRecoveryQuestions(
        currentPin: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.updateRecoveryQuestions(
                currentPin = currentPin,
                question1 = question1,
                answer1 = answer1,
                question2 = question2,
                answer2 = answer2
            )
            if (res.isSuccess) {
                showMessage("تم تحديث أسئلة الاسترداد بنجاح")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "تعذر تحديث أسئلة الاسترداد"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    fun resetAdminPinWithRecovery(
        userId: String,
        answer1: String,
        answer2: String,
        newPin: String,
        confirmPin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = authManager.resetAdminPinWithRecovery(
                userId = userId,
                answer1 = answer1,
                answer2 = answer2,
                newPin = newPin,
                confirmPin = confirmPin
            )
            if (res.isSuccess) {
                showMessage("تم استرداد الحساب وتعيين كلمة المرور الجديدة بنجاح")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "الإجابات غير صحيحة"
                onResult(false, err)
            }
        }
    }

    fun hasRecoveryQuestions(userId: String = currentUser.value?.id ?: "admin_user"): Boolean {
        return authManager.hasRecoveryQuestions(userId)
    }

    fun getRecoveryQuestions(userId: String = currentUser.value?.id ?: "admin_user"): Pair<String, String>? {
        val cfg = authManager.getRecoveryQuestions(userId) ?: return null
        return Pair(cfg.question1, cfg.question2)
    }

    fun dismissPasswordResetNotice() {
        authManager.dismissPasswordResetNotice()
    }

    fun logUnreliableCustomerProceed(
        customerName: String,
        customerId: String?,
        contextAction: String,
        reason: String = "",
        currentDebt: Double = 0.0
    ) {
        viewModelScope.launch {
            val actor = currentUser.value
            val reasonPart = if (reason.isNotBlank()) " - السبب المسجل: $reason" else ""
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor?.id ?: "",
                    userName = actor?.fullName ?: "النظام",
                    action = "تجاوز تحذير عميل غير ملتزم",
                    details = "المتابعة في ($contextAction) للعميل: $customerName (${customerId ?: "غير مسجل"}) - المديونية الحالية: $currentDebt ج.م$reasonPart"
                )
            )
        }
    }

    // POS Cart Operations
    fun addToCart(product: ProductEntity, quantity: Double = 1.0) {
        val qtyToAdd = if (quantity > 0) quantity else 1.0
        if (product.itemType == ItemType.SERVICE.name) {
            viewModelScope.launch {
                val recipe = repository.getRecipeForServiceSync(product.id)
                val currentList = _cart.value.toMutableList()
                val index = currentList.indexOfFirst { it.product.id == product.id && it.itemType != "CUSTOM_JOB" }
                if (index >= 0) {
                    val existing = currentList[index]
                    val newQty = existing.quantity + qtyToAdd
                    val updatedMats = recipe.map { r ->
                        val mat = repository.getProductById(r.materialId)
                        CustomJobMaterialInput(
                            materialId = r.materialId,
                            materialName = r.materialName,
                            quantity = r.quantityPerUnit * newQty,
                            unitCost = mat?.buyPrice ?: 0.0,
                            unit = r.unit
                        )
                    }
                    currentList[index] = existing.copy(quantity = newQty, customMaterials = updatedMats)
                } else {
                    val initialMats = recipe.map { r ->
                        val mat = repository.getProductById(r.materialId)
                        CustomJobMaterialInput(
                            materialId = r.materialId,
                            materialName = r.materialName,
                            quantity = r.quantityPerUnit * qtyToAdd,
                            unitCost = mat?.buyPrice ?: 0.0,
                            unit = r.unit
                        )
                    }
                    currentList.add(
                        CartItem(
                            product = product,
                            quantity = qtyToAdd,
                            unitPrice = product.sellPrice,
                            itemType = product.itemType,
                            customMaterials = initialMats
                        )
                    )
                }
                _cart.value = currentList
                invalidateSaleAttemptId()
            }
            return
        }
        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst { it.product.id == product.id && it.itemType != "CUSTOM_JOB" }
        if (index >= 0) {
            val existing = currentList[index]
            currentList[index] = existing.copy(quantity = existing.quantity + qtyToAdd)
        } else {
            val requestedTier = com.example.data.model.CustomerPricing.effectiveTierForCustomer(_selectedCustomer.value)
            val resolved = com.example.data.model.CustomerPricing.resolvePrice(product, requestedTier)
            currentList.add(
                CartItem(
                    product = product,
                    quantity = qtyToAdd,
                    unitPrice = resolved.unitPrice,
                    itemType = product.itemType,
                    priceTier = resolved.appliedTier.name,
                    priceTierHint = resolved.hint
                )
            )
            if (resolved.fellBackToRetail && !resolved.hint.isNullOrBlank()) {
                showMessage("${resolved.hint} (${product.name})")
            }
        }
        _cart.value = currentList
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    fun addCustomJobToCart(
        title: String,
        description: String,
        quantity: Double,
        unitPrice: Double,
        materials: List<CustomJobMaterialInput>,
        notes: String
    ) {
        val totalMatCost = com.example.util.sumMoney(materials.map { it.totalCost })
        val unitCost = if (quantity > 0) {
            java.math.BigDecimal(totalMatCost.toString())
                .divide(java.math.BigDecimal(quantity.toString()), 2, java.math.RoundingMode.HALF_UP)
                .toDouble()
                .let { if (it == 0.0) 0.0 else it }
        } else 0.0
        val dummyProduct = ProductEntity(
            id = "custom_" + UUID.randomUUID().toString(),
            name = title,
            sellPrice = unitPrice,
            buyPrice = unitCost,
            itemType = "CUSTOM_JOB",
            description = description
        )
        val cartItem = CartItem(
            product = dummyProduct,
            quantity = quantity,
            unitPrice = unitPrice,
            itemType = "CUSTOM_JOB",
            customJobTitle = title,
            customJobDescription = description,
            customMaterials = materials,
            notes = notes
        )
        _cart.value = _cart.value + cartItem
        invalidateSaleAttemptId()
    }

    fun updateCartItemMaterials(cartItemId: String, materials: List<CustomJobMaterialInput>) {
        _cart.value = _cart.value.map {
            if (it.id == cartItemId) it.copy(customMaterials = materials) else it
        }
        invalidateSaleAttemptId()
    }

    fun updateCartItemQuantity(productId: String, newQty: Double) {
        val roundedQty = com.example.util.UnitPolicy.roundQty(newQty)
        if (roundedQty <= 0.0) {
            removeFromCart(productId)
            return
        }
        _cart.value = _cart.value.map { item ->
            if (item.product.id == productId) {
                val oldQty = if (item.quantity > 0) item.quantity else 1.0
                val ratio = roundedQty / oldQty
                val scaledMats = if (item.itemType == ItemType.SERVICE.name && item.customMaterials.isNotEmpty()) {
                    item.customMaterials.map {
                        it.copy(quantity = com.example.util.UnitPolicy.roundQty(it.quantity * ratio))
                    }
                } else item.customMaterials
                item.copy(quantity = roundedQty, customMaterials = scaledMats)
            } else item
        }
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    fun updateCartItemPrice(productId: String, newPrice: Double) {
        _cart.value = _cart.value.map {
            if (it.product.id == productId) it.copy(unitPrice = newPrice) else it
        }
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    fun updateCartItemDiscount(productId: String, discountAmount: Double) {
        _cart.value = _cart.value.map {
            if (it.product.id == productId) it.copy(discount = discountAmount.coerceAtLeast(0.0)) else it
        }
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    fun updateCartItemNotes(productId: String, notes: String) {
        _cart.value = _cart.value.map {
            if (it.product.id == productId) it.copy(notes = notes) else it
        }
        invalidateSaleAttemptId()
    }

    fun removeFromCart(productId: String) {
        _cart.value = _cart.value.filterNot { it.product.id == productId }
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    fun clearCart() {
        _cart.value = emptyList()
        _selectedCustomer.value = null
        _posDiscount.value = 0.0
        _posDefaultDiscountSuggestedPercent.value = null
        _posMerchantDiscountAppliedPercent.value = null
        _posMerchantDiscountDismissed.value = false
        invalidateSaleAttemptId()
    }

    fun selectCustomer(customer: CustomerEntity?) {
        val prevId = _selectedCustomer.value?.id
        val prevCust = _selectedCustomer.value
        _selectedCustomer.value = customer
        val requestedTier = com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer)
        val tierChanged = prevId != customer?.id ||
            com.example.data.model.CustomerPricing.effectiveTierForCustomer(prevCust) != requestedTier
        if (tierChanged && _cart.value.isNotEmpty()) {
            val fallbackNames = mutableListOf<String>()
            _cart.value = _cart.value.map { item ->
                if (item.itemType == "CUSTOM_JOB") {
                    item
                } else {
                    val resolved = com.example.data.model.CustomerPricing.resolvePrice(item.product, requestedTier)
                    if (resolved.fellBackToRetail) fallbackNames.add(item.displayName)
                    item.copy(
                        unitPrice = resolved.unitPrice,
                        priceTier = resolved.appliedTier.name,
                        priceTierHint = resolved.hint
                    )
                }
            }
            if (fallbackNames.isNotEmpty()) {
                val tierLabel = requestedTier.labelAr
                showMessage("لا يوجد سعر $tierLabel لبعض الأصناف؛ تم استخدام سعر التجزئة: ${fallbackNames.take(3).joinToString("، ")}")
            }
        }
        if (prevId != customer?.id) {
            updateSuggestedMerchantDiscountForCustomer(customer)
            invalidateSaleAttemptId()
        } else {
            persistPosStateToSavedState()
        }
    }

    fun setCartItemPriceTier(productId: String, tier: com.example.data.model.PriceTier) {
        val user = currentUser.value
        val canChangeTier = user?.hasPermission(Permissions.POS_PRICE_TIER) == true
        if (!canChangeTier) {
            showMessage("تغيير فئة السعر يتطلب صلاحية تغيير فئة السعر يدوياً")
            return
        }
        var fallbackHint: String? = null
        _cart.value = _cart.value.map { item ->
            if (item.product.id == productId && item.itemType != "CUSTOM_JOB") {
                val resolved = com.example.data.model.CustomerPricing.resolvePrice(item.product, tier)
                if (resolved.fellBackToRetail) fallbackHint = resolved.hint
                item.copy(
                    unitPrice = resolved.unitPrice,
                    priceTier = resolved.appliedTier.name,
                    priceTierHint = resolved.hint
                )
            } else {
                item
            }
        }
        if (!fallbackHint.isNullOrBlank()) showMessage(fallbackHint!!)
        recalculateAppliedMerchantDiscountIfActive()
        invalidateSaleAttemptId()
    }

    private fun computeMerchantDiscountAmount(percent: Double, items: List<CartItem>): Double {
        val subtotal = com.example.util.sumMoney(items.map { it.subtotal })
        if (subtotal <= 0.0 || percent <= 0.0) return 0.0
        return java.math.BigDecimal(subtotal.toString())
            .multiply(java.math.BigDecimal(percent.toString()))
            .divide(java.math.BigDecimal("100"), 2, java.math.RoundingMode.HALF_UP)
            .toDouble()
    }

    private fun updateSuggestedMerchantDiscountForCustomer(customer: CustomerEntity?) {
        val pct = customer?.defaultDiscountPercent?.coerceIn(0.0, 100.0) ?: 0.0
        // NEVER auto-apply merchant discount. Clear any previously applied merchant discount when switching customers.
        if (_posMerchantDiscountAppliedPercent.value != null) {
            _posMerchantDiscountAppliedPercent.value = null
            _posDiscount.value = 0.0
        }
        _posMerchantDiscountDismissed.value = false
        _posDefaultDiscountSuggestedPercent.value = if (pct > 0.0) pct else null
    }

    private fun recalculateAppliedMerchantDiscountIfActive() {
        val appliedPct = _posMerchantDiscountAppliedPercent.value ?: return
        _posDiscount.value = computeMerchantDiscountAmount(appliedPct, _cart.value)
    }

    fun applySuggestedMerchantDiscount(): Boolean {
        val pct = _posDefaultDiscountSuggestedPercent.value ?: return false
        if (pct <= 0.0) return false
        val user = currentUser.value
        val canApplyDiscount = user?.hasPermission(Permissions.POS_DISCOUNT) == true
        if (!canApplyDiscount) {
            showMessage("تطبيق خصم التاجر المقترح يتطلب صلاحية تطبيق الخصومات")
            return false
        }
        val discountAmount = computeMerchantDiscountAmount(pct, _cart.value)
        _posMerchantDiscountAppliedPercent.value = pct
        _posMerchantDiscountDismissed.value = false
        _posDiscount.value = discountAmount
        invalidateSaleAttemptId()
        return true
    }

    fun dismissSuggestedMerchantDiscount() {
        _posMerchantDiscountDismissed.value = true
    }

    fun clearAppliedMerchantDiscount() {
        if (_posMerchantDiscountAppliedPercent.value != null) {
            _posMerchantDiscountAppliedPercent.value = null
            _posDiscount.value = 0.0
            invalidateSaleAttemptId()
        }
    }

    fun setPosDiscount(discount: Double, preserveMerchantSource: Boolean = false) {
        val normalized = com.example.util.round2(discount.coerceAtLeast(0.0))
        if (!preserveMerchantSource && _posMerchantDiscountAppliedPercent.value != null) {
            val expected = computeMerchantDiscountAmount(_posMerchantDiscountAppliedPercent.value!!, _cart.value)
            if (kotlin.math.abs(expected - normalized) > 0.005) {
                _posMerchantDiscountAppliedPercent.value = null
            }
        }
        if (kotlin.math.abs(_posDiscount.value - normalized) > 0.0001) {
            _posDiscount.value = normalized
            invalidateSaleAttemptId()
        }
    }

    fun togglePosTax(enabled: Boolean) {
        if (_posTaxEnabled.value != enabled) {
            _posTaxEnabled.value = enabled
            invalidateSaleAttemptId()
        }
    }

    internal fun restoreCart(
        items: List<CartItem>,
        customer: CustomerEntity?,
        discount: Double,
        taxEnabled: Boolean
    ) {
        _cart.value = items
        _selectedCustomer.value = customer
        _posDiscount.value = com.example.util.round2(discount.coerceAtLeast(0.0))
        _posTaxEnabled.value = taxEnabled
        invalidateSaleAttemptId()
    }

    fun refreshHeldSalesAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshHeldSales()
        }
    }

    fun refreshHeldSales() {
        val store = HeldSalesStore(getApplication(), heldSalesClock)
        val records = store.getAllRecords()
        _heldSales.value = records.map { rec ->
            rec.toSummary(rec.customerName)
        }
        if (records.any { !it.customerId.isNullOrBlank() }) {
            viewModelScope.launch(Dispatchers.IO) {
                val dbCustomers = db.customerDao().getAllCustomersList().associateBy { it.id }
                val updated = store.getAllRecords().map { rec ->
                    val resolvedName = rec.customerId?.let { cid ->
                        dbCustomers[cid]?.name
                    } ?: rec.customerName
                    rec.toSummary(resolvedName)
                }
                _heldSales.value = updated
            }
        }
    }

    fun holdCurrentCart(label: String? = null, protectedId: String? = null): Boolean {
        val currentItems = _cart.value
        if (currentItems.isEmpty()) {
            showMessage("السلة فارغة — لا يمكن تعليق فاتورة فارغة")
            return false
        }
        val store = HeldSalesStore(getApplication(), heldSalesClock)
        val cust = _selectedCustomer.value
        val isCashCust = cust == null || cust.name.trim().let {
            it == "عميل نقدي" || it == "عميل نقدي (افتراضي)" || it == "عميل نقدي (عام)" || it == "نقدي"
        }
        val effectiveCustomer = if (isCashCust) null else cust
        val effectiveLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            ?: effectiveCustomer?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: "فاتورة معلّقة #${store.nextCounter()}"

        val lines = currentItems.map { item ->
            val snapshot = if (item.itemType == "CUSTOM_JOB") {
                HeldCustomProductSnapshot(
                    name = item.customJobTitle.ifBlank { item.product.name },
                    sellPrice = item.unitPrice,
                    buyPrice = item.product.buyPrice,
                    description = item.customJobDescription.ifBlank { item.product.description }
                )
            } else null

            HeldSaleLine(
                productId = item.product.id,
                productName = item.displayName,
                itemType = item.itemType,
                quantity = item.quantity,
                unitPrice = item.unitPrice,
                discount = item.discount,
                notes = item.notes,
                customJobTitle = item.customJobTitle,
                customJobDescription = item.customJobDescription,
                customMaterials = item.customMaterials,
                customProductSnapshot = snapshot
            )
        }

        val record = HeldSaleRecord(
            createdAt = heldSalesClock(),
            createdByName = currentUser.value?.fullName ?: "الكاشير",
            label = effectiveLabel,
            customerId = effectiveCustomer?.id,
            customerName = effectiveCustomer?.name ?: "",
            posDiscount = _posDiscount.value,
            taxEnabled = _posTaxEnabled.value,
            lines = lines
        )

        val addRes = store.addHeldSale(record, protectedId = protectedId)
        val itemCount = lines.size
        clearCart()
        refreshHeldSales()

        viewModelScope.launch {
            try {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = currentUser.value?.id ?: "",
                        userName = currentUser.value?.fullName ?: "النظام",
                        action = "تعليق فاتورة بيع",
                        details = "تعليق فاتورة بعدد $itemCount أصناف"
                    )
                )
            } catch (_: Exception) {
            }
        }

        if (addRes.droppedOldest) {
            showMessage("تم تعليق الفاتورة (تم حذف أقدم فاتورة معلّقة لتجاوز الحد الأقصى 20)")
        } else {
            showMessage("تم تعليق الفاتورة")
        }
        return true
    }

    suspend fun resumeHeldSale(id: String, mode: ResumeMode): ResumeResult {
        val store = HeldSalesStore(getApplication(), heldSalesClock)
        val record = store.getRecordById(id)
            ?: return ResumeResult(
                restoredCount = 0,
                droppedItemNames = emptyList(),
                priceChanges = emptyList(),
                customerMissing = false
            )

        if (mode == ResumeMode.HOLD_CURRENT_FIRST && _cart.value.isNotEmpty()) {
            holdCurrentCart(null, protectedId = record.id)
        }

        val productIds = record.lines
            .filter { it.itemType != "CUSTOM_JOB" }
            .map { it.productId }
            .distinct()

        val (productsById, dbCust) = withContext(Dispatchers.IO) {
            val loadedProducts = if (productIds.isEmpty()) {
                emptyMap()
            } else {
                productIds.chunked(500)
                    .flatMap { chunk -> db.productDao().getProductsByIds(chunk) }
                    .associateBy { it.id }
            }
            val loadedCustomer = if (!record.customerId.isNullOrBlank()) {
                db.customerDao().getCustomerById(record.customerId)
            } else {
                null
            }
            loadedProducts to loadedCustomer
        }

        val restoredItems = mutableListOf<CartItem>()
        val droppedItemNames = mutableListOf<String>()
        val priceChanges = mutableListOf<HeldPriceChange>()

        for (line in record.lines) {
            if (line.itemType == "CUSTOM_JOB") {
                val snap = line.customProductSnapshot
                val title = line.customJobTitle.ifBlank { snap?.name ?: line.productName.ifBlank { "شغل مخصص" } }
                val desc = line.customJobDescription.ifBlank { snap?.description ?: "" }
                val totalMatCost = com.example.util.sumMoney(line.customMaterials.map { it.totalCost })
                val buyPrice = snap?.buyPrice ?: if (line.quantity > 0) com.example.util.round2(totalMatCost / line.quantity) else 0.0
                val tempProduct = ProductEntity(
                    id = "custom_" + UUID.randomUUID().toString(),
                    name = title,
                    sellPrice = line.unitPrice,
                    buyPrice = buyPrice,
                    itemType = "CUSTOM_JOB",
                    description = desc
                )
                restoredItems.add(
                    CartItem(
                        product = tempProduct,
                        quantity = line.quantity,
                        unitPrice = line.unitPrice,
                        discount = line.discount,
                        itemType = "CUSTOM_JOB",
                        customJobTitle = title,
                        customJobDescription = desc,
                        customMaterials = line.customMaterials,
                        notes = line.notes
                    )
                )
            } else {
                val dbProd = productsById[line.productId]
                if (dbProd == null || !dbProd.isActive || dbProd.itemType == ItemType.MATERIAL.name) {
                    droppedItemNames.add(line.productName.ifBlank { dbProd?.name ?: line.productId })
                } else {
                    val heldPriceRounded = com.example.util.round2(line.unitPrice)
                    val currentPriceRounded = com.example.util.round2(dbProd.sellPrice)
                    if (kotlin.math.abs(heldPriceRounded - currentPriceRounded) > 0.001) {
                        priceChanges.add(
                            HeldPriceChange(
                                productName = dbProd.name,
                                heldPrice = heldPriceRounded,
                                currentPrice = currentPriceRounded
                            )
                        )
                    }
                    restoredItems.add(
                        CartItem(
                            product = dbProd,
                            quantity = line.quantity,
                            unitPrice = line.unitPrice,
                            discount = line.discount,
                            itemType = dbProd.itemType,
                            customMaterials = if (dbProd.itemType == ItemType.SERVICE.name) line.customMaterials else emptyList(),
                            notes = line.notes
                        )
                    )
                }
            }
        }

        var restoredCustomer: CustomerEntity? = null
        var customerMissing = false
        if (!record.customerId.isNullOrBlank()) {
            if (dbCust == null || !dbCust.isActive) {
                customerMissing = true
                restoredCustomer = null
            } else {
                restoredCustomer = dbCust
            }
        }

        if (store.getRecordById(record.id) != null) {
            store.removeHeldSale(record.id)
        }
        restoreCart(
            items = restoredItems,
            customer = restoredCustomer,
            discount = record.posDiscount,
            taxEnabled = record.taxEnabled
        )
        refreshHeldSales()

        val restoredCount = restoredItems.size
        viewModelScope.launch {
            try {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = currentUser.value?.id ?: "",
                        userName = currentUser.value?.fullName ?: "النظام",
                        action = "استرجاع فاتورة معلّقة",
                        details = "استرجاع فاتورة معلّقة بعدد $restoredCount أصناف"
                    )
                )
            } catch (_: Exception) {
            }
        }

        return ResumeResult(
            restoredCount = restoredCount,
            droppedItemNames = droppedItemNames,
            priceChanges = priceChanges,
            customerMissing = customerMissing,
            heldLabel = record.label
        )
    }

    fun deleteHeldSale(id: String) {
        val store = HeldSalesStore(getApplication(), heldSalesClock)
        store.removeHeldSale(id)
        refreshHeldSales()
    }

    var customPrinterTransportFactory: ((com.example.util.invoice.PrinterPreferencesData) -> com.example.util.invoice.PrinterTransport)? = null

    @Volatile
    var lastAutoPrintJob: kotlinx.coroutines.Job? = null

    // Complete POS Sale
    fun checkoutSale(
        paidAmount: Double,
        paymentMethod: String,
        accountId: String?,
        notes: String,
        paymentLines: List<com.example.util.SalePaymentLine> = emptyList(),
        onSuccess: (SaleEntity) -> Unit
    ) {
        val cartItems = _cart.value
        if (cartItems.isEmpty()) {
            showMessage("السلة فارغة!")
            return
        }
        // Atomic concurrency guard: ignore any overlapping checkout invocation while one is in progress
        if (!checkoutMutex.tryLock()) {
            return
        }
        _isCheckoutInProgress.value = true

        viewModelScope.launch {
            try {
                val settings = repository.getSettings()
                val baseTotals = com.example.util.SaleTotalsCalculator.calculate(
                    lines = cartItems.map { com.example.util.SaleLineInput(it.unitPrice, it.quantity, it.discount) },
                    invoiceDiscount = _posDiscount.value,
                    posTaxEnabled = _posTaxEnabled.value,
                    settings = settings,
                    paidAmount = if (paymentLines.isNotEmpty()) null else paidAmount
                )
                val normalizedSplit = if (paymentLines.isNotEmpty()) {
                    com.example.util.SplitPaymentCalculator.validateAndNormalize(paymentLines, baseTotals.finalAmount)
                } else {
                    null
                }
                val grossAmount = baseTotals.grossAmount
                val totalDiscount = baseTotals.totalDiscount
                val tax = baseTotals.taxAmount
                val grandTotal = baseTotals.finalAmount
                val roundedPaid = normalizedSplit?.totalPaid ?: baseTotals.paidAmount
                val remaining = normalizedSplit?.remainingAmount ?: baseTotals.remainingAmount

                val isCustomerCash = _selectedCustomer.value == null || _selectedCustomer.value!!.name.trim().let {
                    it == "عميل نقدي" || it == "عميل نقدي (افتراضي)" || it == "عميل نقدي (عام)" || it == "نقدي"
                }

                if (remaining > 0.001 && isCustomerCash) {
                    showMessage("لا يمكن البيع الآجل أو تسجيل متبقي على «عميل نقدي». يرجى تسجيل أو تحديد عميل مسجل لتسجيل المديونية على حسابه.")
                    return@launch
                }

                // Stable idempotent saleId tied to this cart attempt; reused on retry so insertSaleIgnore rejects duplicates
                val saleId = getOrCreateSaleAttemptId()
                val materialsPerItem = mutableMapOf<String, List<CustomJobMaterialInput>>()
                val saleItems = cartItems.map { item ->
                    val sItemId = UUID.randomUUID().toString()
                    if (item.customMaterials.isNotEmpty()) {
                        materialsPerItem[sItemId] = item.customMaterials
                    }
                    val effectiveCost = if (item.itemType == "CUSTOM_JOB" && item.customMaterials.isNotEmpty()) {
                        if (item.quantity > 0) {
                            val totalMatCost = com.example.util.sumMoney(item.customMaterials.map { it.totalCost })
                            java.math.BigDecimal(totalMatCost.toString())
                                .divide(java.math.BigDecimal(item.quantity.toString()), 2, java.math.RoundingMode.HALF_UP)
                                .toDouble()
                                .let { if (it == 0.0) 0.0 else it }
                        } else 0.0
                    } else if (item.product.buyPrice > 0.0) {
                        com.example.util.round2(item.product.buyPrice)
                    } else {
                        0.0
                    }
                    SaleItemEntity(
                        id = sItemId,
                        saleId = saleId,
                        productId = item.product.id,
                        productName = item.displayName,
                        sku = item.product.sku,
                        unitPrice = item.unitPrice,
                        buyCost = effectiveCost,
                        quantity = item.quantity,
                        discount = com.example.util.round2(item.discount),
                        subtotal = item.subtotal,
                        itemType = item.itemType,
                        notes = if (item.itemType == "CUSTOM_JOB") item.customJobDescription else item.notes,
                        priceTier = com.example.data.model.PriceTier.normalize(item.priceTier)
                    )
                }

                val effectivePaymentMethod = normalizedSplit?.effectivePaymentMethod ?: if (remaining > 0.001) {
                    if (roundedPaid <= 0.001) "آجل (مديونية)" else "$paymentMethod (متبقي آجل)"
                } else {
                    paymentMethod
                }
                val effectiveAccountId = if (normalizedSplit != null) normalizedSplit.primaryAccountId else accountId

                val targetCustomerId = if (isCustomerCash) null else _selectedCustomer.value?.id
                val targetCustomerName = if (isCustomerCash) "عميل نقدي" else (_selectedCustomer.value?.name ?: "عميل نقدي")

                val sale = SaleEntity(
                    id = saleId,
                    customerId = targetCustomerId,
                    customerName = targetCustomerName,
                    totalAmount = grossAmount,
                    discountAmount = totalDiscount,
                    taxAmount = tax,
                    finalAmount = grandTotal,
                    paidAmount = roundedPaid,
                    remainingAmount = remaining,
                    paidAtSale = roundedPaid,
                    creditAtSale = remaining,
                    paymentMethod = effectivePaymentMethod,
                    accountId = effectiveAccountId,
                    notes = notes
                )

                val customerPhoneForPrint = if (isCustomerCash) "" else (_selectedCustomer.value?.phone.orEmpty())
                val savedSale = repository.createSale(
                    sale = sale,
                    items = saleItems,
                    materialsPerItem = materialsPerItem,
                    currentUser = currentUser.value,
                    paymentLines = paymentLines
                )
                clearCart()
                val invLabel = com.example.util.InvoiceNumbering.format(savedSale.invoiceNumber)
                if (remaining > 0.001) {
                    showMessage("تم حفظ الفاتورة #$invLabel بنجاح وتسجيل مديونية %.2f ج.م على حساب «$targetCustomerName»".format(remaining))
                } else {
                    showMessage("تم حفظ الفاتورة بنجاح رقم #$invLabel")
                }
                onSuccess(savedSale)

                // Non-blocking auto-print after sale in PrintCoordinator.coordinatorScope (independent of viewModelScope)
                val appCtx = getApplication<android.app.Application>()
                val printerPrefs = com.example.util.invoice.PrinterPrefs.load(appCtx)
                val spec = com.example.util.invoice.PaperSpec.fromCode(settings.invoicePaperSize)
                val autoRoute = com.example.util.invoice.PrintCoordinator.resolvePrintRoute(
                    spec = spec,
                    prefs = printerPrefs,
                    forAutoPrint = true
                )
                if (autoRoute == com.example.util.invoice.PrintRoute.DIRECT_THERMAL) {
                    val weakVm = java.lang.ref.WeakReference(this@MainViewModel)
                    lastAutoPrintJob = com.example.util.invoice.PrintCoordinator(
                        context = appCtx,
                        transportFactory = customPrinterTransportFactory
                    ).launchAutoPrintAfterSale(
                        database = db,
                        repository = repository,
                        sale = savedSale,
                        saleItems = saleItems,
                        settings = settings,
                        customerPhone = customerPhoneForPrint,
                        prefs = printerPrefs,
                        onMessage = { msg -> weakVm.get()?.showMessage(msg) }
                    )
                }
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء حفظ الفاتورة: ${e.message}")
            } finally {
                _isCheckoutInProgress.value = false
                if (checkoutMutex.isLocked) {
                    checkoutMutex.unlock()
                }
            }
        }
    }

    // Purchase Cart Operations
    fun addToPurchaseCart(product: ProductEntity) {
        val currentList = _purchaseCart.value.toMutableList()
        val index = currentList.indexOfFirst { it.product.id == product.id }
        if (index >= 0) {
            val existing = currentList[index]
            currentList[index] = existing.copy(quantity = existing.quantity + 1.0)
        } else {
            currentList.add(PurchaseCartItem(product = product, quantity = 1.0, unitBuyPrice = product.buyPrice))
        }
        _purchaseCart.value = currentList
        invalidatePurchaseAttemptId()
    }

    fun updatePurchaseCartItem(productId: String, qty: Double, buyPrice: Double) {
        if (qty.isNaN() || qty.isInfinite()) return
        if (qty <= 0) {
            _purchaseCart.value = _purchaseCart.value.filterNot { it.product.id == productId }
            invalidatePurchaseAttemptId()
            return
        }
        if (buyPrice.isNaN() || buyPrice.isInfinite() || buyPrice < 0.0) return
        val normalizedPrice = if (buyPrice == 0.0) 0.0 else buyPrice
        _purchaseCart.value = _purchaseCart.value.map {
            if (it.product.id == productId) it.copy(
                quantity = com.example.util.UnitPolicy.roundQty(qty),
                unitBuyPrice = normalizedPrice
            ) else it
        }
        invalidatePurchaseAttemptId()
    }

    fun clearPurchaseCart() {
        _purchaseCart.value = emptyList()
        _selectedSupplier.value = null
        invalidatePurchaseAttemptId()
    }

    fun selectSupplier(supplier: SupplierEntity?) {
        _selectedSupplier.value = supplier
        invalidatePurchaseAttemptId()
    }

    fun checkoutPurchase(
        paidAmount: Double,
        paymentMethod: String,
        accountId: String?,
        notes: String,
        onSuccess: () -> Unit
    ) {
        val items = _purchaseCart.value
        if (items.isEmpty()) {
            showMessage("قائمة المشتريات فارغة!")
            return
        }
        // Atomic concurrency guard: ignore overlapping purchase checkout calls while one is running
        if (!purchaseCheckoutMutex.tryLock()) {
            return
        }
        _isPurchaseCheckoutInProgress.value = true

        viewModelScope.launch {
            try {
                val subtotal = com.example.util.sumMoney(items.map { it.subtotal })
                val purchaseId = getOrCreatePurchaseAttemptId()
                val purchaseItems = items.map { item ->
                    PurchaseItemEntity(
                        purchaseId = purchaseId,
                        productId = item.product.id,
                        productName = item.product.name,
                        unitBuyPrice = item.unitBuyPrice,
                        quantity = item.quantity,
                        subtotal = item.subtotal
                    )
                }

                val roundedPaid = com.example.util.round2(paidAmount)
                val remaining = com.example.util.round2((subtotal - roundedPaid).coerceAtLeast(0.0))
                val purchase = PurchaseEntity(
                    id = purchaseId,
                    supplierId = _selectedSupplier.value?.id,
                    supplierName = _selectedSupplier.value?.name ?: "مورد عام",
                    totalAmount = subtotal,
                    finalAmount = subtotal,
                    paidAmount = roundedPaid,
                    remainingAmount = remaining,
                    paidAtPurchase = roundedPaid,
                    creditAtPurchase = remaining,
                    paymentMethod = paymentMethod,
                    accountId = accountId,
                    notes = notes
                )

                val saved = repository.createPurchase(purchase, purchaseItems, currentUser.value)
                clearPurchaseCart()
                val advanceApplied = com.example.util.round2(
                    (saved.paidAmount - saved.paidAtPurchase).coerceAtLeast(0.0)
                )
                val formattedNumber = com.example.util.InvoiceNumbering.format(saved.invoiceNumber)
                val msg = if (advanceApplied > 0.005) {
                    "تم حفظ فاتورة الشراء رقم #$formattedNumber (تم توزيع ${String.format(java.util.Locale.US, "%.2f", advanceApplied)} ج.م من الرصيد المقدم للمورد)"
                } else {
                    "تم حفظ فاتورة الشراء رقم #$formattedNumber"
                }
                showMessage(msg)
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء حفظ فاتورة الشراء: ${e.message}")
            } finally {
                _isPurchaseCheckoutInProgress.value = false
                if (purchaseCheckoutMutex.isLocked) {
                    purchaseCheckoutMutex.unlock()
                }
            }
        }
    }

    // Product / Item Management
    fun saveProduct(product: ProductEntity, isNew: Boolean, onSuccess: () -> Unit) {
        saveProductWithRecipe(product, emptyList(), isNew, onSuccess)
    }

    suspend fun generateUniqueSku(excludeProductId: String? = null): String {
        return repository.generateUniqueSku(excludeProductId)
    }

    fun saveProductWithRecipe(
        product: ProductEntity,
        recipe: List<ServiceRecipeItemEntity>,
        isNew: Boolean,
        onSuccess: () -> Unit,
        expectedCurrentStock: Double? = null,
        stockEdited: Boolean? = null
    ) {
        if (!_isProductSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val typeAr = ItemType.fromString(product.itemType).getArabicName()
                if (isNew) {
                    repository.insertProductWithRecipe(product, recipe, currentUser.value)
                    showMessage("تم إضافة $typeAr ${product.name} بنجاح")
                } else {
                    repository.updateProductWithRecipe(
                        product = product,
                        recipe = recipe,
                        currentUser = currentUser.value,
                        expectedCurrentStock = expectedCurrentStock,
                        stockEdited = stockEdited
                    )
                    showMessage("تم تحديث بيانات $typeAr ${product.name}")
                }
                onSuccess()
            } catch (e: com.example.util.DuplicateEntityException) {
                showMessage(e.message ?: "الصنف مسجل من قبل")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ الصنف: ${e.message}")
            } finally {
                _isProductSaving.value = false
            }
        }
    }

    suspend fun getRecipeForServiceSync(serviceId: String): List<ServiceRecipeItemEntity> {
        return repository.getRecipeForServiceSync(serviceId)
    }

    suspend fun getMaterialsForSale(saleId: String): List<SaleItemMaterialEntity> {
        return repository.getMaterialsForSale(saleId)
    }

    suspend fun productHasHistory(productId: String): Boolean = repository.productHasHistory(productId)
    suspend fun customerHasHistory(customerId: String): Boolean = repository.customerHasHistory(customerId)
    suspend fun supplierHasHistory(supplierId: String): Boolean = repository.supplierHasHistory(supplierId)

    fun toggleProductActive(product: ProductEntity) {
        viewModelScope.launch {
            try {
                val updated = product.copy(isActive = !product.isActive)
                repository.updateProductWithRecipe(updated, emptyList(), currentUser.value, stockEdited = false)
                showMessage(if (updated.isActive) "تم إعادة تفعيل المنتج ${product.name}" else "تم تعطيل المنتج ${product.name}")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    fun toggleCustomerActive(customer: CustomerEntity) {
        viewModelScope.launch {
            try {
                val updated = customer.copy(isActive = !customer.isActive)
                repository.updateCustomer(updated, currentUser.value)
                showMessage(if (updated.isActive) "تم إعادة تفعيل العميل ${customer.name}" else "تم تعطيل العميل ${customer.name}")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    fun toggleSupplierActive(supplier: SupplierEntity) {
        viewModelScope.launch {
            try {
                val updated = supplier.copy(isActive = !supplier.isActive)
                repository.updateSupplier(updated, currentUser.value)
                showMessage(if (updated.isActive) "تم إعادة تفعيل المورد ${supplier.name}" else "تم تعطيل المورد ${supplier.name}")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    fun voidSale(
        saleId: String,
        reason: String = "طلب المستخدم",
        depositAction: OrderDepositCancelAction = OrderDepositCancelAction.REFUND_CASH,
        depositRefundAccountId: String? = null,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val msg = repository.voidSale(saleId, reason, currentUser.value, depositAction, depositRefundAccountId)
                showMessage(msg.ifBlank { "تم إلغاء الفاتورة وعكس المخزون والحسابات بنجاح" })
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء إلغاء الفاتورة: ${e.message}")
            }
        }
    }

    fun voidPurchase(purchaseId: String, reason: String = "طلب المستخدم", onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                repository.voidPurchase(purchaseId, reason, currentUser.value)
                showMessage("تم إلغاء فاتورة الشراء وعكس المخزون بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء إلغاء فاتورة الشراء: ${e.message}")
            }
        }
    }

    fun deleteExpenseSafe(expense: ExpenseEntity) {
        viewModelScope.launch {
            try {
                repository.deleteExpenseSafe(expense, currentUser.value)
                showMessage("تم حذف المصروف وعكس المبلغ للخزينة بنجاح")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    fun deleteIncomeSafe(income: IncomeEntity) {
        viewModelScope.launch {
            try {
                repository.deleteIncomeSafe(income, currentUser.value)
                showMessage("تم حذف الإيراد وعكس الرصيد بنجاح")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    fun deleteProduct(product: ProductEntity) {
        viewModelScope.launch {
            try {
                if (repository.productHasHistory(product.id)) {
                    val updated = product.copy(isActive = false)
                    repository.updateProductWithRecipe(updated, emptyList(), currentUser.value, stockEdited = false)
                    showMessage("لا يمكن حذف هذا الصنف لوجود حركات سابقة أو خامات مرتبطة به. تم تعطيله بدلاً من الحذف.")
                    return@launch
                }
                repository.deleteProduct(product, currentUser.value)
                val typeAr = ItemType.fromString(product.itemType).getArabicName()
                showMessage("تم حذف $typeAr ${product.name}")
            } catch (e: Exception) {
                showMessage("تعذر حذف الصنف: ${e.message}")
            }
        }
    }

    // Category Management
    fun saveCategory(category: CategoryEntity, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                repository.insertCategory(category, currentUser.value)
                showMessage("تم حفظ التصنيف ${category.name}")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ التصنيف: ${e.message}")
            }
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            try {
                repository.deleteCategory(category, currentUser.value)
                showMessage("تم حذف التصنيف")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حذف التصنيف: ${e.message}")
            }
        }
    }

    // Customer Management
    fun saveCustomer(customer: CustomerEntity, onSuccess: () -> Unit) {
        if (!_isCustomerSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val existing = repository.getCustomerById(customer.id)
                if (existing != null) {
                    repository.updateCustomer(customer, currentUser.value)
                } else {
                    repository.insertCustomer(customer, currentUser.value)
                }
                showMessage("تم حفظ بيانات العميل: ${customer.name}")
                onSuccess()
            } catch (e: com.example.util.DuplicateEntityException) {
                showMessage(e.message ?: "العميل مسجل من قبل")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ العميل: ${e.message}")
            } finally {
                _isCustomerSaving.value = false
            }
        }
    }

    fun saveCustomerWithCallback(customer: CustomerEntity, onSaved: (CustomerEntity) -> Unit) {
        if (!_isCustomerSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.insertCustomer(customer, currentUser.value)
                showMessage("تم حفظ بيانات العميل: ${customer.name}")
                onSaved(customer)
            } catch (e: com.example.util.DuplicateEntityException) {
                showMessage(e.message ?: "العميل مسجل من قبل")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ العميل: ${e.message}")
            } finally {
                _isCustomerSaving.value = false
            }
        }
    }

    fun deleteCustomer(customer: CustomerEntity) {
        viewModelScope.launch {
            try {
                repository.deleteCustomer(customer, currentUser.value)
                showMessage("تم حذف العميل")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حذف العميل: ${e.message}")
            }
        }
    }

    fun recordCustomerPayment(customerId: String, amount: Double, accountId: String, notes: String) {
        recordCustomerPaymentWithReceipt(
            customerId = customerId,
            amount = amount,
            accountId = accountId,
            notes = notes
        )
    }

    fun recordCustomerPaymentWithReceipt(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetSaleId: String? = null,
        onReceipt: (com.example.data.repository.CustomerPaymentReceipt) -> Unit = {}
    ) {
        if (!_isCustomerActionSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val receipt = repository.recordCustomerPaymentWithReceipt(
                    customerId = customerId,
                    amount = amount,
                    accountId = accountId,
                    notes = notes,
                    currentUser = currentUser.value,
                    paymentDate = paymentDate,
                    paymentMethod = paymentMethod,
                    targetSaleId = targetSaleId
                )
                showMessage("تم تسجيل دفعة العميل بنجاح (إيصال ${receipt.receiptNumber})")
                onReceipt(receipt)
            } catch (e: Exception) {
                showMessage("حدث خطأ في تسجيل الدفعة: ${e.message}")
            } finally {
                _isCustomerActionSaving.value = false
            }
        }
    }

    suspend fun getReceiptByNumber(receiptNumber: String): com.example.data.repository.CustomerPaymentReceipt? =
        repository.getReceiptByNumber(receiptNumber)

    fun voidCustomerPayment(
        receiptNumber: String,
        reason: String,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.voidCustomerPayment(receiptNumber, reason, currentUser.value)
                showMessage("تم إلغاء إيصال التحصيل ($receiptNumber) وعكس أثره بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("تعذر إلغاء الإيصال: ${e.message}")
            }
        }
    }

    fun mergeDuplicateCustomers(
        sourceCustomerId: String,
        targetCustomerId: String,
        adminPin: String,
        onSuccess: (CustomerEntity) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val merged = repository.mergeDuplicateCustomers(
                    sourceCustomerId = sourceCustomerId,
                    targetCustomerId = targetCustomerId,
                    adminPin = adminPin,
                    currentUser = currentUser.value
                )
                showMessage("تم دمج العميلين بنجاح في حساب «${merged.name}»")
                onSuccess(merged)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر دمج العملاء")
            }
        }
    }

    suspend fun getCustomerProfileAggregate(customerId: String, nowMs: Long = System.currentTimeMillis()) =
        repository.getCustomerProfileAggregate(customerId, nowMs)

    fun getCustomerOverdueSummaries(nowMs: Long = System.currentTimeMillis()) =
        repository.getCustomerOverdueSummaries(nowMs)

    fun getOpenInvoicesForCustomerFlow(customerId: String, limit: Int = 50) =
        repository.getOpenInvoicesForCustomerFlow(customerId, limit)

    fun getSalesByCustomerPaged(customerId: String, limit: Int = 30, offset: Int = 0) =
        repository.getSalesByCustomerPaged(customerId, limit, offset)

    fun getOrdersByCustomerPaged(customerId: String, limit: Int = 30) =
        repository.getOrdersByCustomerPaged(customerId, limit)

    fun getReturnsForCustomerPaged(customerId: String, limit: Int = 30) =
        repository.getReturnsForCustomerPaged(customerId, limit)

    fun getCustomerReceiptsPaged(customerId: String, limit: Int = 30) =
        repository.getCustomerReceiptsPaged(customerId, limit)

    suspend fun getCustomerLedgerPaged(customerId: String, limit: Int, offset: Int) =
        repository.getCustomerLedgerPaged(customerId, limit, offset)

    suspend fun getCustomerLedgerAscPaged(customerId: String, limit: Int, offset: Int) =
        repository.getCustomerLedgerAscPaged(customerId, limit, offset)

    fun getCustomerLedgerRecentFlow(customerId: String, limit: Int = 50) =
        repository.getCustomerLedgerRecentFlow(customerId, limit)

    fun getAllOpenCreditSalesForAging() = repository.getAllOpenCreditSalesForAging()

    fun payoutCustomerCredit(customerId: String, amount: Double, accountId: String, notes: String, onSuccess: () -> Unit = {}) {
        if (!_isCustomerActionSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.payoutCustomerCredit(customerId, amount, accountId, notes, currentUser.value)
                showMessage("تم صرف $amount ج.م نقداً للعميل لتسوية رصيده بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء صرف الرصيد: ${e.message}")
            } finally {
                _isCustomerActionSaving.value = false
            }
        }
    }

    fun adjustCustomerBalance(customerId: String, newBalance: Double, reason: String, onSuccess: () -> Unit = {}) {
        if (!_isCustomerActionSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.adjustCustomerBalance(customerId, newBalance, reason, currentUser.value)
                showMessage("تم تعديل رصيد العميل إلى $newBalance ج.م بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في تعديل الرصيد: ${e.message}")
            } finally {
                _isCustomerActionSaving.value = false
            }
        }
    }

    // Supplier Management
    fun saveSupplier(supplier: SupplierEntity, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                repository.insertSupplier(supplier, currentUser.value)
                showMessage("تم حفظ المورد: ${supplier.name}")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ المورد: ${e.message}")
            }
        }
    }

    fun deleteSupplier(supplier: SupplierEntity) {
        viewModelScope.launch {
            try {
                repository.deleteSupplier(supplier, currentUser.value)
                showMessage("تم حذف المورد")
            } catch (e: Exception) {
                showMessage("حدث خطأ في حذف المورد: ${e.message}")
            }
        }
    }

    fun recordSupplierPayment(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetPurchaseId: String? = null,
        onReceipt: (com.example.data.repository.SupplierPaymentReceipt) -> Unit = {}
    ) {
        if (!supplierPaymentMutex.tryLock()) {
            return
        }
        _isSupplierPaymentInProgress.value = true
        viewModelScope.launch {
            try {
                val receipt = repository.recordSupplierPaymentWithReceipt(
                    supplierId = supplierId,
                    amount = amount,
                    accountId = accountId,
                    notes = notes,
                    currentUser = currentUser.value,
                    paymentDate = paymentDate,
                    paymentMethod = paymentMethod,
                    targetPurchaseId = targetPurchaseId
                )
                showMessage("تم تسجيل دفعة المورد بنجاح (سند ${receipt.voucherNumber})")
                onReceipt(receipt)
            } catch (e: Exception) {
                showMessage("حدث خطأ في سداد المورد: ${e.message}")
            } finally {
                _isSupplierPaymentInProgress.value = false
                if (supplierPaymentMutex.isLocked) {
                    supplierPaymentMutex.unlock()
                }
            }
        }
    }

    suspend fun getSupplierPaymentByNumber(voucherNumber: String): com.example.data.repository.SupplierPaymentReceipt? =
        repository.getSupplierPaymentByNumber(voucherNumber)

    fun voidSupplierPayment(
        voucherNumber: String,
        reason: String,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.voidSupplierPayment(voucherNumber, reason, currentUser.value)
                showMessage("تم إلغاء سند سداد المورد ($voucherNumber) وعكس أثره بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("تعذر إلغاء سند السداد: ${e.message}")
            }
        }
    }

    fun getOpenPurchasesForSupplierFlow(supplierId: String) =
        repository.getOpenPurchasesForSupplierFlow(supplierId)

    fun getSupplierPaymentsPaged(supplierId: String, limit: Int = 50) =
        repository.getSupplierPaymentsPaged(supplierId, limit)

    fun getSupplierLedger(supplierId: String) =
        repository.getSupplierLedger(supplierId)

    // Stock Adjustments
    fun adjustStock(productId: String, newStock: Double, reason: String, type: StockMovementType) {
        viewModelScope.launch {
            try {
                repository.adjustProductStock(productId, newStock, reason, type, currentUser.value)
                showMessage("تم تعديل المخزون بنجاح")
            } catch (e: Exception) {
                showMessage("حدث خطأ: ${e.message}")
            }
        }
    }

    // Inventory Count Drafts & Approval
    suspend fun getActiveInventoryDraftSnapshot(): Pair<InventoryCountDraftEntity?, List<InventoryCountDraftItemEntity>> =
        withContext(Dispatchers.IO) {
            val draft = repository.getActiveInventoryDraftSync() ?: return@withContext null to emptyList()
            val items = repository.getInventoryDraftItemsSync(draft.id)
            draft to items
        }

    fun scheduleSaveInventoryDraft(
        draft: InventoryCountDraftEntity,
        items: List<InventoryCountDraftItemEntity>
    ) {
        inventoryDraftSaveJob?.cancel()
        inventoryDraftSaveJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(400L)
            runCatching {
                repository.saveInventoryCountDraft(draft, items)
            }
        }
    }

    suspend fun saveInventoryDraftNow(
        draft: InventoryCountDraftEntity,
        items: List<InventoryCountDraftItemEntity>
    ) {
        inventoryDraftSaveJob?.cancel()
        withContext(Dispatchers.IO) {
            repository.saveInventoryCountDraft(draft, items)
        }
    }

    fun discardInventoryDraft(draftId: String, onDone: () -> Unit = {}) {
        inventoryDraftSaveJob?.cancel()
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    repository.deleteInventoryCountDraft(draftId)
                }
            }
            onDone()
        }
    }

    suspend fun getPostCountStockChanges(
        lines: List<InventoryCountLineInput>
    ): Map<String, PostCountStockChangeSummary> = withContext(Dispatchers.IO) {
        repository.getPostCountStockChanges(lines)
    }

    fun approveInventoryCountLines(
        lines: List<InventoryCountLineInput>,
        title: String = "جرد فعلي للمخزون",
        notes: String = "",
        countId: String = UUID.randomUUID().toString(),
        draftIdToDelete: String? = null,
        categoryId: String? = null,
        onError: (String) -> Unit = {},
        onSuccess: (InventoryCountEntity) -> Unit = {}
    ) {
        if (!approveInventoryCountMutex.tryLock()) return
        _isApprovingInventoryCount.value = true
        inventoryDraftSaveJob?.cancel()
        viewModelScope.launch {
            try {
                val result = repository.approveInventoryCount(
                    lines = lines,
                    title = title,
                    notes = notes,
                    currentUser = currentUser.value,
                    countId = countId,
                    draftIdToDelete = draftIdToDelete,
                    categoryId = categoryId
                )
                showMessage("تم اعتماد الجرد الفعلي وتسوية الفروقات بنجاح")
                onSuccess(result)
            } catch (e: Exception) {
                val msg = e.message ?: "خطأ غير متوقع"
                showMessage("حدث خطأ أثناء اعتماد الجرد: $msg")
                onError(msg)
            } finally {
                _isApprovingInventoryCount.value = false
                if (approveInventoryCountMutex.isLocked) {
                    approveInventoryCountMutex.unlock()
                }
            }
        }
    }

    fun approveInventoryCount(adjustments: Map<String, Double>, title: String = "جرد فعلي للمخزون", notes: String = "", onSuccess: () -> Unit = {}) {
        if (!approveInventoryCountMutex.tryLock()) return
        _isApprovingInventoryCount.value = true
        viewModelScope.launch {
            try {
                repository.approveInventoryCount(adjustments, title, notes, currentUser.value)
                showMessage("تم اعتماد الجرد الفعلي وتسوية الفروقات بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء اعتماد الجرد: ${e.message}")
            } finally {
                _isApprovingInventoryCount.value = false
                if (approveInventoryCountMutex.isLocked) {
                    approveInventoryCountMutex.unlock()
                }
            }
        }
    }

    // Sale Return
    fun returnSale(
        saleId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        refundMode: String = "AUTO",
        autoDistributeRefund: Boolean = false,
        onSuccess: () -> Unit
    ) {
        if (!returnMutex.tryLock()) {
            return
        }
        _isReturnInProgress.value = true
        viewModelScope.launch {
            try {
                repository.createSaleReturn(
                    saleId = saleId,
                    itemsToReturn = itemsToReturn,
                    reason = reason,
                    refundAccountId = if (autoDistributeRefund) null else refundAccountId,
                    currentUser = currentUser.value,
                    refundMode = refundMode,
                    autoDistributeRefund = autoDistributeRefund
                )
                showMessage("تم إنشاء مرتجع المبيعات بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("فشل إنشاء المرتجع: ${e.message}")
            } finally {
                _isReturnInProgress.value = false
                if (returnMutex.isLocked) {
                    returnMutex.unlock()
                }
            }
        }
    }

    suspend fun getSalePaymentBreakdown(saleId: String): List<com.example.util.SalePaymentBreakdownItem> =
        withContext(Dispatchers.IO) { repository.getSalePaymentBreakdown(saleId) }

    suspend fun getSalesPaymentMethodBreakdown(startTime: Long, endTime: Long): List<com.example.util.PaymentMethodReportRow> =
        withContext(Dispatchers.IO) { repository.getSalesPaymentMethodBreakdown(startTime, endTime) }

    suspend fun getSalesByCustomerTypeSummary(
        startTime: Long,
        endTime: Long
    ): List<com.example.data.local.dao.CustomerTypeSalesSummaryRow> =
        withContext(Dispatchers.IO) { repository.getSalesByCustomerTypeSummary(startTime, endTime) }

    suspend fun getSalesByPriceTierSummary(
        startTime: Long,
        endTime: Long
    ): List<com.example.data.local.dao.PriceTierSalesSummaryRow> =
        withContext(Dispatchers.IO) { repository.getSalesByPriceTierSummary(startTime, endTime) }

    suspend fun getReturnedItemsForSale(saleId: String): List<ReturnItemEntity> =
        repository.getReturnedItemsForSale(saleId)

    suspend fun getReturnedItemsForPurchase(purchaseId: String): List<ReturnItemEntity> =
        withContext(Dispatchers.IO) { repository.getReturnedItemsForPurchase(purchaseId) }

    suspend fun getReturnsForPurchase(purchaseId: String): List<ReturnEntity> =
        withContext(Dispatchers.IO) { repository.getReturnsForPurchase(purchaseId) }

    suspend fun getActivePurchaseReturnsForInvoice(purchaseId: String): List<ReturnEntity> =
        withContext(Dispatchers.IO) { repository.getActivePurchaseReturnsForInvoice(purchaseId) }

    suspend fun getReturnItemsByReturnId(returnId: String): List<ReturnItemEntity> =
        withContext(Dispatchers.IO) { repository.getReturnItemsByReturnId(returnId) }

    fun getReturnsForSupplierPaged(supplierId: String, limit: Int = 50): Flow<List<ReturnEntity>> =
        repository.getReturnsForSupplierPaged(supplierId, limit)

    fun getVoidedPurchaseReturnIdsFlow(): Flow<List<String>> =
        repository.getVoidedPurchaseReturnIdsFlow()

    fun createPurchaseReturn(
        purchaseId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        refundMode: String = com.example.util.PurchaseReturnCalculator.MODE_AUTO,
        returnId: String = java.util.UUID.randomUUID().toString(),
        onSuccess: (ReturnEntity) -> Unit = {}
    ) {
        if (!purchaseReturnMutex.tryLock()) {
            return
        }
        _isPurchaseReturnInProgress.value = true
        viewModelScope.launch {
            try {
                val created = withContext(Dispatchers.IO) {
                    repository.createPurchaseReturn(
                        purchaseId = purchaseId,
                        itemsToReturn = itemsToReturn,
                        reason = reason,
                        refundAccountId = refundAccountId,
                        currentUser = currentUser.value,
                        refundMode = refundMode,
                        returnId = returnId
                    )
                }
                showMessage("تم إنشاء مرتجع المشتريات #${com.example.util.InvoiceNumbering.format(created.returnNumber)} بنجاح")
                onSuccess(created)
            } catch (e: Exception) {
                showMessage("فشل إنشاء مرتجع المشتريات: ${e.message}")
            } finally {
                _isPurchaseReturnInProgress.value = false
                if (purchaseReturnMutex.isLocked) {
                    purchaseReturnMutex.unlock()
                }
            }
        }
    }

    fun voidPurchaseReturn(
        returnId: String,
        reason: String,
        onSuccess: () -> Unit = {}
    ) {
        if (!purchaseReturnMutex.tryLock()) {
            return
        }
        _isPurchaseReturnInProgress.value = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.voidPurchaseReturn(
                        returnId = returnId,
                        reason = reason,
                        currentUser = currentUser.value
                    )
                }
                showMessage("تم إلغاء مرتجع المشتريات وعكس المخزون والحسابات بنجاح")
                onSuccess()
            } catch (e: Exception) {
                showMessage("فشل إلغاء مرتجع المشتريات: ${e.message}")
            } finally {
                _isPurchaseReturnInProgress.value = false
                if (purchaseReturnMutex.isLocked) {
                    purchaseReturnMutex.unlock()
                }
            }
        }
    }

    suspend fun getOrderBySaleId(saleId: String): OrderEntity? =
        repository.getOrderBySaleId(saleId)

    // Expenses & Income
    fun addExpense(category: String, amount: Double, accountId: String, notes: String, onSuccess: () -> Unit) {
        if (accountId.isBlank()) {
            showMessage("اختر الخزينة")
            return
        }
        viewModelScope.launch {
            try {
                val acc = withContext(Dispatchers.IO) { db.accountDao().getAccountById(accountId) }
                if (acc == null) {
                    showMessage("اختر الخزينة")
                    return@launch
                }
                val expense = ExpenseEntity(
                    category = category,
                    amount = amount,
                    accountId = accountId,
                    accountName = acc.name,
                    notes = notes,
                    userId = currentUser.value?.id ?: ""
                )
                repository.addExpense(expense, currentUser.value)
                showMessage("تم تسجيل المصروف بقيمة $amount")
                onSuccess()
            } catch (e: Exception) {
                showMessage(e.message ?: "حدث خطأ في حفظ المصروف")
            }
        }
    }

    fun addIncome(source: String, amount: Double, accountId: String, notes: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                val acc = withContext(Dispatchers.IO) { db.accountDao().getAccountById(accountId) }
                val income = IncomeEntity(
                    source = source,
                    amount = amount,
                    accountId = accountId,
                    accountName = acc?.name ?: "",
                    notes = notes,
                    userId = currentUser.value?.id ?: ""
                )
                repository.addIncome(income, currentUser.value)
                showMessage("تم تسجيل الإيراد بقيمة $amount")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في حفظ الإيراد: ${e.message}")
            }
        }
    }

    // Accounts & Transfers
    fun addPersonalTransaction(
        type: TransactionType,
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            try {
                if (type == TransactionType.PERSONAL_WITHDRAWAL) {
                    repository.recordPersonalWithdrawal(amount, accountId, notes, date, currentUser.value)
                    showMessage("تم تسجيل سحب شخصي بمبلغ $amount")
                } else {
                    repository.recordPersonalDeposit(amount, accountId, notes, date, currentUser.value)
                    showMessage("تم تسجيل إيداع شخصي بمبلغ $amount")
                }
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء تسجيل الحركة: ${e.message}")
            }
        }
    }

    fun transferBetweenAccounts(fromId: String, toId: String, amount: Double, notes: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                repository.transferBetweenAccounts(fromId, toId, amount, notes, currentUser.value)
                showMessage("تم التحويل المالي بنجاح بمبلغ $amount")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في التحويل: ${e.message}")
            }
        }
    }

    fun addAccount(name: String, type: String, initialBalance: Double, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                val account = AccountEntity(
                    name = name,
                    type = type,
                    balance = initialBalance
                )
                repository.insertAccount(account, currentUser.value)
                showMessage("تمت إضافة الحساب: $name")
                onSuccess()
            } catch (e: Exception) {
                showMessage("حدث خطأ في إضافة الحساب: ${e.message}")
            }
        }
    }

    // User Management
    fun saveUser(
        user: UserEntity,
        newPin: String?,
        isNew: Boolean,
        onError: ((String) -> Unit)? = null,
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.saveUser(user, newPin, isNew, currentUser.value)
                }
                authManager.syncSessionWithDatabase()
                showMessage(if (isNew) "تمت إضافة المستخدم: ${user.fullName}" else "تم تحديث بيانات المستخدم: ${user.fullName}")
                onSuccess()
            } catch (e: Exception) {
                val msg = e.message ?: "تعذر حفظ بيانات المستخدم"
                onError?.invoke(msg)
                showMessage("خطأ: $msg")
            }
        }
    }

    fun deleteUser(user: UserEntity) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.deleteOrDeactivateUser(user, currentUser.value)
                }
                authManager.syncSessionWithDatabase()
                showMessage("تم تنفيذ العملية بنجاح")
            } catch (e: Exception) {
                showMessage("خطأ: ${e.message}")
            }
        }
    }

    private val _customerPhoneRecomputeProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val customerPhoneRecomputeProgress: StateFlow<Pair<Int, Int>?> = _customerPhoneRecomputeProgress.asStateFlow()

    suspend fun findDuplicateCustomerGroupsFromDb(): List<com.example.util.DuplicateCustomerGroup> =
        withContext(Dispatchers.IO) { repository.findDuplicateCustomerGroupsFromDb() }

    // Settings & Operational Data Management
    fun updateStoreSettings(
        settings: StoreSettingsEntity,
        baseline: StoreSettingsEntity? = null,
        onError: ((String) -> Unit)? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                var concurrentFields: List<String> = emptyList()
                var wasNoOp = false
                withContext(Dispatchers.IO) {
                    repository.updateSettings(
                        settings = settings,
                        currentUser = currentUser.value,
                        baseline = baseline,
                        onPhoneRecomputeProgress = { processed, total ->
                            _customerPhoneRecomputeProgress.value = processed to total
                        },
                        onRemoteConcurrentChanges = { fields ->
                            concurrentFields = fields
                        },
                        onNoOp = {
                            wasNoOp = true
                        }
                    )
                }
                when {
                    wasNoOp && concurrentFields.isEmpty() -> {
                        showMessage("لا توجد تغييرات جديدة للحفظ")
                    }
                    concurrentFields.isNotEmpty() -> {
                        showMessage("تم حفظ تعديلاتك مع الإبقاء على تحديثات متزامنة في: ${concurrentFields.joinToString("، ")}")
                    }
                    else -> {
                        showMessage("تم حفظ إعدادات المتجر بنجاح")
                    }
                }
                onSuccess?.invoke()
            } catch (e: Exception) {
                val msg = e.message ?: "تعذر حفظ الإعدادات"
                onError?.invoke(msg)
                showMessage("حدث خطأ في حفظ الإعدادات: $msg")
            } finally {
                _customerPhoneRecomputeProgress.value = null
            }
        }
    }

    /**
     * Resets all operational data (products, customers, suppliers, sales, purchases,
     * expenses, incomes, inventory movements, orders) while preserving admin user,
     * login credentials, and store configurations.
     * Requires typed Admin PIN verified via authManager.verifyAdminPin (never accepts biometric).
     */
    fun resetOperationalData(
        adminPin: String = "",
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = executeResetOperationalData(adminPin)
            if (res.isSuccess) {
                onResult(true, null)
            } else {
                onResult(false, res.exceptionOrNull()?.message)
            }
        }
    }

    suspend fun executeResetOperationalData(adminPin: String): Result<Unit> {
        val opDesc = "تصفير ومسح كافة بيانات المتجر التشغيلية"
        val approvedAdmin: UserEntity? = if (appLockEnabled.value) {
            val pinRes = authManager.verifyAdminPin(adminPin.trim(), opDesc)
            if (pinRes.isFailure) {
                val err = pinRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
                showMessage(err)
                return Result.failure(pinRes.exceptionOrNull() ?: SecurityException(err))
            }
            pinRes.getOrThrow()
        } else {
            if (adminPin.trim() != CONFIRMATION_WORD_WIPE) {
                val err = "يرجى كتابة كلمة «$CONFIRMATION_WORD_WIPE» للتأكيد"
                showMessage(err)
                return Result.failure(IllegalArgumentException(err))
            }
            currentUser.value
        }

        return try {
            if (currentUser.value?.hasPermission(Permissions.DATA_WIPE) != true) {
                repository.clearOperationalData(currentUser.value)
            }
            val backupRes = preClearBackupRunnerForTesting?.invoke()
                ?: com.example.util.DatabaseBackupUtils.backupDatabaseFileResult(getApplication(), "pre_clear", db)
            if (backupRes.isFailure) {
                val reason = backupRes.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "تعذر إنشاء النسخة الاحتياطية الوقائية"
                val err = "تم إيقاف مسح البيانات لأن النسخة الاحتياطية الوقائية فشلت: $reason"
                showMessage(err)
                return Result.failure(backupRes.exceptionOrNull() ?: java.io.IOException(err))
            }
            cloudSyncManager.pauseSyncForRestore()
            try {
                repository.clearOperationalData(currentUser.value)
            } finally {
                cloudSyncManager.resumeSyncAfterRestore()
            }
            if (cloudSyncManager.isCloudLinkActive()) {
                cloudSyncManager.markRequiresExplicitSyncConfirmation(
                    "تم تصفير البيانات التشغيلية؛ أُوقفت المزامنة التلقائية مؤقتاً حتى تؤكد المتابعة يدوياً."
                )
            }
            googleDriveManager.signOut()
            clearCart()
            clearPurchaseCart()
            if (approvedAdmin != null && appLockEnabled.value) {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = approvedAdmin.id,
                        userName = approvedAdmin.fullName,
                        action = "موافقة تفويض مدير",
                        details = "تم اعتماد تفويض: $opDesc بواسطة المدير ${approvedAdmin.fullName}"
                    )
                )
            }
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser.value?.id ?: approvedAdmin?.id ?: "admin_user",
                    userName = currentUser.value?.fullName ?: approvedAdmin?.fullName ?: "مدير المتجر",
                    action = "تصفير البيانات التشغيلية",
                    details = "تم مسح السجلات التشغيلية مع الاحتفاظ بنسخة أمان تلقائية"
                )
            )
            showMessage("تم تصفير جميع البيانات التشغيلية بنجاح. المتجر الآن فارغ وجاهز للاستخدام.")
            Result.success(Unit)
        } catch (e: Exception) {
            val err = "تعذر مسح البيانات: ${e.message}"
            showMessage(err)
            Result.failure(e)
        }
    }

    fun clearAllStoreData(
        adminPin: String = "",
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = executeClearAllStoreData(adminPin)
            if (res.isSuccess) {
                onResult(true, null)
            } else {
                onResult(false, res.exceptionOrNull()?.message)
            }
        }
    }

    suspend fun executeClearAllStoreData(adminPin: String): Result<Unit> {
        val opDesc = "مسح كافة بيانات المتجر والبدء من جديد"
        val approvedAdmin: UserEntity? = if (appLockEnabled.value) {
            val pinRes = authManager.verifyAdminPin(adminPin.trim(), opDesc)
            if (pinRes.isFailure) {
                val err = pinRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
                showMessage(err)
                return Result.failure(pinRes.exceptionOrNull() ?: SecurityException(err))
            }
            pinRes.getOrThrow()
        } else {
            if (adminPin.trim() != CONFIRMATION_WORD_WIPE) {
                val err = "يرجى كتابة كلمة «$CONFIRMATION_WORD_WIPE» للتأكيد"
                showMessage(err)
                return Result.failure(IllegalArgumentException(err))
            }
            currentUser.value
        }

        return try {
            if (currentUser.value?.hasPermission(Permissions.DATA_WIPE) != true) {
                repository.clearOperationalData(currentUser.value)
            }
            val backupRes = preClearBackupRunnerForTesting?.invoke()
                ?: withContext(Dispatchers.IO) {
                    com.example.util.DatabaseBackupUtils.backupDatabaseFileResult(getApplication(), "pre_clear", db)
                }
            if (backupRes.isFailure) {
                val reason = backupRes.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "تعذر إنشاء النسخة الاحتياطية الوقائية"
                val err = "تم إيقاف مسح البيانات لأن النسخة الاحتياطية الوقائية فشلت: $reason"
                showMessage(err)
                return Result.failure(backupRes.exceptionOrNull() ?: java.io.IOException(err))
            }
            repository.clearOperationalData(currentUser.value)
            com.example.util.NoteReminderScheduler.cancelAllReminders(getApplication())
            refreshDueNoteReminderStatus()
            com.example.util.invoice.PrinterPrefs.clear(getApplication())
            com.example.util.scan.PosPrefs.clear(getApplication())
            refreshHeldSales()
            googleDriveManager.signOut()
            cloudSyncManager.clearLocalLinkOnStoreWipe()
            clearCart()
            clearPurchaseCart()
            if (approvedAdmin != null && appLockEnabled.value) {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = approvedAdmin.id,
                        userName = approvedAdmin.fullName,
                        action = "موافقة تفويض مدير",
                        details = "تم اعتماد تفويض: $opDesc بواسطة المدير ${approvedAdmin.fullName}"
                    )
                )
            }
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser.value?.id ?: approvedAdmin?.id ?: "admin_user",
                    userName = currentUser.value?.fullName ?: approvedAdmin?.fullName ?: "مدير المتجر",
                    action = "مسح كافة بيانات المتجر",
                    details = "تم مسح كافة بيانات المتجر والبدء من جديد مع حفظ نسخة أمان تلقائية"
                )
            )
            showMessage("تم تصفير جميع البيانات التشغيلية بنجاح.")
            Result.success(Unit)
        } catch (e: Exception) {
            val err = "تعذر مسح البيانات: ${e.message}"
            showMessage(err)
            Result.failure(e)
        }
    }

    // Backup & Restore
    fun exportBackup(backupPassword: String? = null, onResult: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val payload = BackupHelper.createBackupPayload(db, backupPassword)
                onResult(payload)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر إنشاء النسخة الاحتياطية")
            }
        }
    }

    fun exportBackupFile(backupPassword: String? = null, onResult: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val timeStamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
                val isEncrypted = !backupPassword.isNullOrBlank()
                val fileName = if (isEncrypted) "matgari_backup_$timeStamp.mtgbkp" else "matgari_backup_$timeStamp.json.gz"
                val exportsDir = File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
                val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
                exportsDir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }
                val exportFile = File(exportsDir, fileName)
                BackupHelper.writeFullBackupToFile(
                    db = db,
                    outputFile = exportFile,
                    backupPassword = backupPassword,
                    gzipOutput = true
                )
                onResult(exportFile)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر إنشاء ملف النسخة الاحتياطية")
            }
        }
    }

    fun restoreBackup(
        jsonString: String,
        adminPin: String = "",
        backupPassword: String? = null,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = executeRestoreBackup(jsonString, adminPin, backupPassword)
            onResult(res.isSuccess)
        }
    }

    fun restoreBackupBytes(
        bytes: ByteArray,
        adminPin: String = "",
        backupPassword: String? = null,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = executeRestoreBackup("", adminPin, backupPassword, rawBytes = bytes)
            onResult(res.isSuccess)
        }
    }

    fun restoreBackupFile(
        file: File,
        adminPin: String = "",
        backupPassword: String? = null,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = executeRestoreBackup("", adminPin, backupPassword, sourceFile = file)
            onResult(res.isSuccess)
        }
    }

    suspend fun executeRestoreBackup(
        jsonString: String,
        adminPin: String,
        backupPassword: String? = null,
        rawBytes: ByteArray? = null,
        sourceFile: File? = null,
        resetDriveOnSuccess: Boolean = true,
        forceAdminPin: Boolean = false
    ): Result<com.example.util.RestoreOutcome> {
        val opDesc = "استعادة نسخة احتياطية للبيانات"
        val approvedAdmin: UserEntity? = if (appLockEnabled.value || forceAdminPin) {
            val pinRes = authManager.verifyAdminPin(adminPin.trim(), opDesc)
            if (pinRes.isFailure) {
                val err = pinRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
                showMessage(err)
                return Result.failure(pinRes.exceptionOrNull() ?: SecurityException(err))
            }
            pinRes.getOrThrow()
        } else {
            if (adminPin.trim() != CONFIRMATION_WORD_RESTORE) {
                val err = "يرجى كتابة كلمة «$CONFIRMATION_WORD_RESTORE» للتأكيد"
                showMessage(err)
                return Result.failure(IllegalArgumentException(err))
            }
            currentUser.value
        }

        return try {
            cloudSyncManager.pauseSyncForRestore()
            val outcome = try {
                repository.restoreBackup(
                    jsonString = jsonString,
                    currentUser = currentUser.value,
                    context = getApplication(),
                    backupPassword = backupPassword,
                    rawBytes = rawBytes,
                    sourceFile = sourceFile,
                    resetDriveOnSuccess = resetDriveOnSuccess
                )
            } finally {
                cloudSyncManager.resumeSyncAfterRestore()
            }
            if (outcome.success) {
                if (resetDriveOnSuccess) {
                    googleDriveManager.signOut()
                }
                if (cloudSyncManager.isCloudLinkActive()) {
                    cloudSyncManager.markRequiresExplicitSyncConfirmation(
                        "تمت استعادة نسخة احتياطية؛ أُوقفت المزامنة التلقائية مؤقتاً حتى تؤكد صراحةً رغبتك في متابعة المزامنة."
                    )
                }
                authManager.syncSessionWithDatabase()
                clearCart()
                clearPurchaseCart()
                if (approvedAdmin != null && appLockEnabled.value) {
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            userId = approvedAdmin.id,
                            userName = approvedAdmin.fullName,
                            action = "موافقة تفويض مدير",
                            details = "تم اعتماد تفويض: $opDesc بواسطة المدير ${approvedAdmin.fullName}"
                        )
                    )
                }
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = currentUser.value?.id ?: approvedAdmin?.id ?: "admin_user",
                        userName = currentUser.value?.fullName ?: approvedAdmin?.fullName ?: "مدير المتجر",
                        action = "استعادة نسخة احتياطية",
                        details = "تمت استعادة النسخة الاحتياطية بنجاح"
                    )
                )
                val pathMsg = if (outcome.safetyBackupPath != null) "\n(حُفظت نسخة أمان تلقائية في: ${outcome.safetyBackupPath})" else ""
                showMessage("تمت استعادة النسخة الاحتياطية بنجاح!$pathMsg")
                Result.success(outcome)
            } else {
                showMessage(outcome.message)
                Result.failure(
                    if (outcome.requiresBackupPassword) {
                        com.example.util.BackupPasswordRequiredException(outcome.message)
                    } else {
                        IllegalStateException(outcome.message)
                    }
                )
            }
        } catch (e: Exception) {
            val err = "تعذر استعادة النسخة الاحتياطية: ${e.message}"
            showMessage(err)
            Result.failure(e)
        }
    }

    fun canPerformBackup(actor: UserEntity? = currentUser.value): Boolean {
        return actor?.hasPermission(Permissions.BACKUP_RESTORE) == true
    }

    // Auto-Backup & Backup Encryption Actions
    fun setAutoBackupEnabled(enabled: Boolean) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            showMessage("ليست لديك صلاحية إدارة النسخ الاحتياطي")
            return
        }
        autoBackupManager.setAutoBackupEnabled(enabled)
        viewModelScope.launch {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor!!.id,
                    userName = actor.fullName,
                    action = if (enabled) "تفعيل النسخ الاحتياطي التلقائي" else "إيقاف النسخ الاحتياطي التلقائي",
                    details = if (enabled) "تم تفعيل النسخ الاحتياطي التلقائي (${autoBackupState.value.interval.labelAr})" else "تم إيقاف النسخ الاحتياطي التلقائي"
                )
            )
        }
        showMessage(if (enabled) "تم تفعيل النسخ الاحتياطي التلقائي" else "تم إيقاف النسخ الاحتياطي التلقائي")
    }

    fun setAutoBackupInterval(interval: com.example.util.AutoBackupInterval) {
        if (!canPerformBackup()) return
        autoBackupManager.setInterval(interval)
        showMessage("تم ضبط فترة النسخ التلقائي: ${interval.labelAr}")
    }

    fun setAutoBackupRetentionCount(count: Int) {
        if (!canPerformBackup()) return
        autoBackupManager.setRetentionCount(count)
    }

    fun setAutoBackupSafUri(uriString: String?) {
        if (!canPerformBackup()) return
        autoBackupManager.setSafTreeUri(uriString)
        showMessage(if (uriString.isNullOrBlank()) "تم التحويل لمجلد التطبيق للنسخ التلقائي" else "تم اختيار مجلد النسخ الاحتياطي التلقائي")
    }

    fun enableBackupEncryption(password: String, onResult: (Boolean, String?) -> Unit = { _, _ -> }) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            onResult(false, "ليست لديك صلاحية إدارة النسخ الاحتياطي")
            return
        }
        val res = autoBackupManager.enableBackupEncryption(password)
        if (res.isSuccess) {
            viewModelScope.launch {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor!!.id,
                        userName = actor.fullName,
                        action = "تفعيل تشفير النسخ الاحتياطي",
                        details = "تم تفعيل تشفير AES-256-GCM للنسخ الاحتياطي"
                    )
                )
            }
            showMessage("تم تفعيل تشفير النسخ الاحتياطي بنجاح")
            onResult(true, null)
        } else {
            val err = res.exceptionOrNull()?.message ?: "تعذر تفعيل تشفير النسخ الاحتياطي"
            showMessage(err)
            onResult(false, err)
        }
    }

    fun disableBackupEncryption() {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) return
        autoBackupManager.disableBackupEncryption()
        viewModelScope.launch {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor!!.id,
                    userName = actor.fullName,
                    action = "إيقاف تشفير النسخ الاحتياطي",
                    details = "تم إيقاف تشفير النسخ الاحتياطي"
                )
            )
        }
        showMessage("تم إيقاف تشفير النسخ الاحتياطي")
    }

    fun setAutoBackupSafFolder(uriString: String?) = setAutoBackupSafUri(uriString)

    fun configureAutoBackup(
        enabled: Boolean,
        intervalCode: String,
        retentionCount: Int,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية إدارة النسخ الاحتياطي"
            showMessage(msg)
            onResult(false, msg)
            return
        }
        autoBackupManager.setRetentionCount(retentionCount)
        autoBackupManager.setInterval(com.example.util.AutoBackupInterval.fromId(intervalCode))
        setAutoBackupEnabled(enabled)
        onResult(true, null)
    }

    fun configureBackupEncryption(
        enabled: Boolean,
        password: String?,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        if (!enabled) {
            disableBackupEncryption()
            onResult(true, "تم إيقاف تشفير النسخ الاحتياطي")
        } else {
            enableBackupEncryption(password ?: "") { ok, err ->
                onResult(ok, err ?: "تم تفعيل تشفير النسخ الاحتياطي بنجاح")
            }
        }
    }

    fun runAutoBackupNow(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        runAutoBackupNowWithDetails { res ->
            onResult(res.success, res.message)
        }
    }

    fun runAutoBackupNowWithDetails(onResult: (com.example.util.AutoBackupRunResult) -> Unit = {}) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية إدارة النسخ الاحتياطي"
            showMessage(msg)
            onResult(com.example.util.AutoBackupRunResult(success = false, message = msg))
            return
        }
        viewModelScope.launch {
            val result = autoBackupManager.runAutoBackupNow()
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor!!.id,
                    userName = actor.fullName,
                    action = if (result.success) "نسخ احتياطي تلقائي فوري" else "فشل نسخ احتياطي تلقائي",
                    details = result.message
                )
            )
            showMessage(result.message)
            onResult(result)
        }
    }

    fun verifyLatestBackup(
        backupPassword: String? = null,
        onResult: (com.example.util.BackupVerificationResult) -> Unit = {}
    ) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية إدارة النسخ الاحتياطي"
            showMessage(msg)
            onResult(
                com.example.util.BackupVerificationResult(
                    valid = false,
                    statusLabelAr = "غير مصرح",
                    message = msg
                )
            )
            return
        }
        viewModelScope.launch {
            val verifyRes = autoBackupManager.verifyLatestBackupInDestination(backupPassword)
            showMessage(verifyRes.message)
            onResult(verifyRes)
        }
    }

    // Synchronous queries for sale details
    suspend fun getSaleDetails(saleId: String): Pair<SaleEntity?, List<SaleItemEntity>> {
        val sale = repository.getSaleById(saleId)
        val items = repository.getSaleItems(saleId)
        return Pair(sale, items)
    }

    suspend fun getConsumedMaterialsForSale(saleId: String): List<SaleItemMaterialEntity> {
        return repository.getMaterialsForSale(saleId)
    }

    suspend fun getPurchaseDetails(purchaseId: String): Pair<PurchaseEntity?, List<PurchaseItemEntity>> {
        val purchase = repository.getPurchaseById(purchaseId)
        val items = repository.getPurchaseItems(purchaseId)
        return Pair(purchase, items)
    }

    // Paginated & Range Queries for History & Reports
    fun getSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleEntity>> =
        repository.getSalesBetween(startTime, endTime)

    suspend fun getSalesBetweenSync(startTime: Long, endTime: Long): List<SaleEntity> =
        withContext(Dispatchers.IO) { repository.getSalesBetweenSync(startTime, endTime) }

    fun getSaleItemsForSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleItemEntity>> =
        repository.getSaleItemsForSalesBetween(startTime, endTime)

    suspend fun getSaleItemsForSalesBetweenSync(startTime: Long, endTime: Long): List<SaleItemEntity> =
        withContext(Dispatchers.IO) { repository.getSaleItemsForSalesBetweenSync(startTime, endTime) }

    fun getReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnEntity>> =
        repository.getReturnsBetween(startTime, endTime)

    suspend fun getReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnEntity> =
        withContext(Dispatchers.IO) { repository.getReturnsBetweenSync(startTime, endTime) }

    fun getReturnItemsForReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnItemEntity>> =
        repository.getReturnItemsForReturnsBetween(startTime, endTime)

    suspend fun getReturnItemsForReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnItemEntity> =
        withContext(Dispatchers.IO) { repository.getReturnItemsForReturnsBetweenSync(startTime, endTime) }

    fun getExpensesBetween(startTime: Long, endTime: Long): Flow<List<ExpenseEntity>> =
        repository.getExpensesBetween(startTime, endTime)

    suspend fun getExpensesBetweenSync(startTime: Long, endTime: Long): List<ExpenseEntity> =
        withContext(Dispatchers.IO) { repository.getExpensesBetweenSync(startTime, endTime) }

    fun getIncomesBetween(startTime: Long, endTime: Long): Flow<List<IncomeEntity>> =
        repository.getIncomesBetween(startTime, endTime)

    suspend fun getIncomesBetweenSync(startTime: Long, endTime: Long): List<IncomeEntity> =
        withContext(Dispatchers.IO) { repository.getIncomesBetweenSync(startTime, endTime) }

    fun getPurchasesBetween(startTime: Long, endTime: Long): Flow<List<PurchaseEntity>> =
        repository.getPurchasesBetween(startTime, endTime)

    suspend fun getPurchasesBetweenSync(startTime: Long, endTime: Long): List<PurchaseEntity> =
        withContext(Dispatchers.IO) { repository.getPurchasesBetweenSync(startTime, endTime) }

    fun getSalesHistoryPaged(query: String, limit: Int): Flow<List<SaleEntity>> =
        repository.getSalesHistoryPaged(query, limit)

    fun getSalesHistoryMatchingCount(query: String): Flow<Int> =
        repository.getSalesHistoryMatchingCount(query)

    fun getCustomerSalesPaged(customerId: String, customerName: String, customerPhone: String, query: String, limit: Int): Flow<List<SaleEntity>> =
        repository.getCustomerSalesPaged(customerId, customerName, customerPhone, query, limit)

    fun getCustomerSalesMatchingCount(customerId: String, customerName: String, customerPhone: String, query: String): Flow<Int> =
        repository.getCustomerSalesMatchingCount(customerId, customerName, customerPhone, query)

    fun getPurchasesHistoryPaged(query: String, limit: Int): Flow<List<PurchaseEntity>> =
        repository.getPurchasesHistoryPaged(query, limit)

    fun getPurchasesHistoryMatchingCount(query: String): Flow<Int> =
        repository.getPurchasesHistoryMatchingCount(query)

    fun getSupplierPurchasesPaged(supplierId: String, limit: Int): Flow<List<PurchaseEntity>> =
        repository.getSupplierPurchasesPaged(supplierId, limit)

    fun getSupplierPurchasesMatchingCount(supplierId: String): Flow<Int> =
        repository.getSupplierPurchasesMatchingCount(supplierId)

    fun getReturnsHistoryPaged(query: String, limit: Int, typeFilter: String = ""): Flow<List<ReturnEntity>> =
        repository.getReturnsHistoryPaged(query, limit, typeFilter)

    fun getReturnsHistoryMatchingCount(query: String, typeFilter: String = ""): Flow<Int> =
        repository.getReturnsHistoryMatchingCount(query, typeFilter)

    fun getExpensesHistoryPaged(query: String, limit: Int): Flow<List<ExpenseEntity>> =
        repository.getExpensesHistoryPaged(query, limit)

    fun getExpensesHistoryMatchingCount(query: String): Flow<Int> =
        repository.getExpensesHistoryMatchingCount(query)

    fun getIncomesHistoryPaged(query: String, limit: Int): Flow<List<IncomeEntity>> =
        repository.getIncomesHistoryPaged(query, limit)

    fun getIncomesHistoryMatchingCount(query: String): Flow<Int> =
        repository.getIncomesHistoryMatchingCount(query)

    fun getTransactionsBetween(startTime: Long, endTime: Long): Flow<List<FinancialTransactionEntity>> =
        repository.getTransactionsBetween(startTime, endTime)

    suspend fun getTransactionsBetweenSync(startTime: Long, endTime: Long): List<FinancialTransactionEntity> =
        repository.getTransactionsBetweenSync(startTime, endTime)

    fun getActivityTransactionsPaged(typeFilter: String, query: String, limit: Int): Flow<List<FinancialTransactionEntity>> =
        repository.getActivityTransactionsPaged(typeFilter, query, limit)

    fun getActivityTransactionsMatchingCount(typeFilter: String, query: String): Flow<Int> =
        repository.getActivityTransactionsMatchingCount(typeFilter, query)

    fun getMovementsForProductPaged(productId: String, limit: Int): Flow<List<StockMovementEntity>> =
        repository.getMovementsForProductPaged(productId, limit)

    fun getMovementsCountForProduct(productId: String): Flow<Int> =
        repository.getMovementsCountForProduct(productId)

    fun getAuditLogsPaged(limit: Int): Flow<List<AuditLogEntity>> =
        repository.getAuditLogsPaged(limit)

    fun getOrdersPaged(
        statusFilter: String,
        query: String,
        limit: Int,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<List<OrderEntity>> =
        repository.getOrdersPaged(
            statusFilter = statusFilter,
            query = query,
            limit = limit,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate,
            shippingCompany = shippingCompany
        )

    fun getOrdersMatchingCount(
        statusFilter: String,
        query: String,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<Int> =
        repository.getOrdersMatchingCount(
            statusFilter = statusFilter,
            query = query,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate,
            shippingCompany = shippingCompany
        )

    fun getOrderStatusCounts(
        query: String = "",
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<com.example.data.local.dao.OrderStatusCounts> =
        repository.getOrderStatusCounts(
            query = query,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate,
            shippingCompany = shippingCompany
        )

    fun getDistinctShipmentGovernorates(): Flow<List<String>> =
        repository.getDistinctShipmentGovernorates()

    fun getDistinctShippingCompanies(): Flow<List<String>> =
        repository.getDistinctShippingCompanies()

    fun getShipmentsForOrderIds(orderIds: List<String>): Flow<List<ShipmentEntity>> =
        repository.getShipmentsForOrderIds(orderIds)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun cumulativeCashTotalsFor(endTime: Flow<Long>): Flow<Map<String, Double>> {
        return endTime
            .distinctUntilChanged()
            .flatMapLatest { end ->
                repository.getCumulativeTotalsByTypeUntil(end).map { rows ->
                    rows.associate { it.type to it.total }
                }
            }
            .flowOn(Dispatchers.Default)
    }

    fun cumulativeCashTotalsFor(endTime: Long): Flow<Map<String, Double>> =
        cumulativeCashTotalsFor(flowOf(endTime))

    // SQL Period Aggregates & Paged Limit/Offset Accessors
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun periodTransactionTotalsFor(rangeFlow: Flow<com.example.domain.model.DateRangeBounds>): Flow<Map<String, Double>> {
        return rangeFlow
            .distinctUntilChanged { old, new -> old.startMillis == new.startMillis && old.endMillis == new.endMillis }
            .flatMapLatest { b ->
                repository.getPeriodTotalsByType(b.startMillis, b.endMillis).map { rows ->
                    rows.associate { it.type to it.total }
                }
            }
            .flowOn(Dispatchers.Default)
    }

    fun getPeriodTotalsByAccount(startTime: Long, endTime: Long) =
        repository.getPeriodTotalsByAccount(startTime, endTime)

    suspend fun getPeriodTotalsByAccountSync(startTime: Long, endTime: Long) =
        withContext(Dispatchers.IO) { repository.getPeriodTotalsByAccountSync(startTime, endTime) }

    fun getPeriodTotalsByDay(startTime: Long, endTime: Long, tzOffsetMillis: Long = com.example.domain.model.DateRangeHelper.CAIRO_TZ.getOffset(startTime).toLong()) =
        repository.getPeriodTotalsByDay(startTime, endTime, tzOffsetMillis)

    suspend fun getPeriodTotalsByDaySync(startTime: Long, endTime: Long, tzOffsetMillis: Long = com.example.domain.model.DateRangeHelper.CAIRO_TZ.getOffset(startTime).toLong()) =
        withContext(Dispatchers.IO) { repository.getPeriodTotalsByDaySync(startTime, endTime, tzOffsetMillis) }

    fun getDailySalesAggregates(startTime: Long, endTime: Long, tzOffsetMillis: Long = com.example.domain.model.DateRangeHelper.CAIRO_TZ.getOffset(startTime).toLong()) =
        repository.getDailySalesAggregates(startTime, endTime, tzOffsetMillis)

    suspend fun getDailySalesAggregatesSync(startTime: Long, endTime: Long, tzOffsetMillis: Long = com.example.domain.model.DateRangeHelper.CAIRO_TZ.getOffset(startTime).toLong()) =
        withContext(Dispatchers.IO) { repository.getDailySalesAggregatesSync(startTime, endTime, tzOffsetMillis) }

    fun getCategorySalesAggregates(startTime: Long, endTime: Long) =
        repository.getCategorySalesAggregates(startTime, endTime)

    suspend fun getCategorySalesAggregatesSync(startTime: Long, endTime: Long) =
        withContext(Dispatchers.IO) { repository.getCategorySalesAggregatesSync(startTime, endTime) }

    fun getTopSellingItemsBetween(startTime: Long, endTime: Long, limit: Int = 5) =
        repository.getTopSellingItemsBetween(startTime, endTime, limit)

    fun getExpensesPeriodSummary(startTime: Long, endTime: Long) =
        repository.getExpensesPeriodSummary(startTime, endTime)

    fun getExpensesByCategoryBetween(startTime: Long, endTime: Long) =
        repository.getExpensesByCategoryBetween(startTime, endTime)

    fun getExpensesByCategoryBetweenPaged(category: String, startTime: Long, endTime: Long, limit: Int, offset: Int = 0) =
        repository.getExpensesByCategoryBetweenPaged(category, startTime, endTime, limit, offset)

    fun getIncomesPeriodSummary(startTime: Long, endTime: Long) =
        repository.getIncomesPeriodSummary(startTime, endTime)

    fun getReturnsPeriodSummary(startTime: Long, endTime: Long) =
        repository.getReturnsPeriodSummary(startTime, endTime)

    suspend fun getReturnsForSale(saleId: String): List<ReturnEntity> =
        withContext(Dispatchers.IO) { repository.getReturnsForSale(saleId) }

    suspend fun getSaleReturnsByReason(
        startTime: Long,
        endTime: Long
    ): List<com.example.data.local.dao.SaleReturnByReasonRow> =
        withContext(Dispatchers.IO) { repository.getSaleReturnsByReasonSync(startTime, endTime) }

    fun getRecentPersonalTransactionsBetween(startTime: Long, endTime: Long, limit: Int = 10) =
        repository.getRecentPersonalTransactionsBetween(startTime, endTime, limit)

    fun getActiveSalesBetweenPaged(startTime: Long, endTime: Long, limit: Int, offset: Int = 0) =
        repository.getActiveSalesBetweenPaged(startTime, endTime, limit, offset)

    fun getSaleItemsForProductBetweenPaged(
        productId: String,
        productName: String,
        startTime: Long,
        endTime: Long,
        limit: Int,
        offset: Int = 0
    ) = repository.getSaleItemsForProductBetweenPaged(productId, productName, startTime, endTime, limit, offset)

    fun getTransactionsForAccountPaged(accountId: String, limit: Int, offset: Int = 0) =
        repository.getTransactionsForAccountPaged(accountId, limit, offset)

    // Unified Report Reactive Flow powered by SQL period aggregates (O(1) JVM memory)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun unifiedReportFor(rangeFlow: Flow<com.example.domain.model.DateRangeBounds>): Flow<com.example.domain.model.UnifiedFinancialReport> {
        return rangeFlow
            .distinctUntilChanged { old, new -> old.startMillis == new.startMillis && old.endMillis == new.endMillis }
            .flatMapLatest { bounds ->
                val start = bounds.startMillis
                val end = bounds.endMillis
                combine(
                    combine(
                        repository.getSalesPeriodAggregate(start, end),
                        repository.getSaleItemsCogsAggregate(start, end),
                        repository.getReturnsPeriodSummary(start, end)
                    ) { s, cogs, ret -> Triple(s, cogs, ret) },
                    combine(
                        repository.getReturnItemsPeriodAggregate(start, end),
                        repository.getExpensesPeriodSummary(start, end),
                        repository.getIncomesPeriodSummary(start, end)
                    ) { retItems, exp, inc -> Triple(retItems, exp, inc) },
                    repository.getDamagedWriteOffSummaryBetweenFlow(start, end)
                ) { (salesAgg, cogsAgg, returnsSummary), (returnItemsAgg, expensesSummary, incomesSummary), writeOffSummary ->
                    com.example.util.ProfitCalculator.fromSqlAggregates(
                        salesAgg = salesAgg,
                        cogsAgg = cogsAgg,
                        returnsSummary = returnsSummary,
                        returnItemsAgg = returnItemsAgg,
                        expensesSummary = expensesSummary,
                        incomesSummary = incomesSummary,
                        damagedWriteOffLoss = writeOffSummary.totalLoss,
                        damagedWriteOffCount = writeOffSummary.entryCount
                    )
                }
            }
            .flowOn(Dispatchers.Default)
    }

    fun unifiedReportFor(bounds: com.example.domain.model.DateRangeBounds): Flow<com.example.domain.model.UnifiedFinancialReport> =
        unifiedReportFor(flowOf(bounds))

    fun unifiedReportFor(
        rangeType: com.example.domain.model.DateRangeType,
        customStart: Long = 0L,
        customEnd: Long = Long.MAX_VALUE
    ): Flow<com.example.domain.model.UnifiedFinancialReport> =
        unifiedReportFor(
            flowOf(
                com.example.domain.model.DateRangeHelper.getBounds(
                    type = rangeType,
                    customStart = customStart,
                    customEnd = customEnd
                )
            )
        )

    fun unifiedReportFor(startTime: Long, endTime: Long): Flow<com.example.domain.model.UnifiedFinancialReport> =
        unifiedReportFor(
            flowOf(
                com.example.domain.model.DateRangeBounds(
                    type = com.example.domain.model.DateRangeType.CUSTOM,
                    startMillis = startTime,
                    endMillis = endTime,
                    label = "فترة مخصصة"
                )
            )
        )

    private fun todayBoundsTickerFlow(): Flow<com.example.domain.model.DateRangeBounds> = flow {
        while (true) {
            val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
            emit(bounds)
            val now = System.currentTimeMillis()
            val delayMs = (bounds.endMillis - now + 500L).coerceAtLeast(1_000L)
            kotlinx.coroutines.delay(delayMs)
        }
    }

    val todayReport: StateFlow<com.example.domain.model.UnifiedFinancialReport?> =
        unifiedReportFor(todayBoundsTickerFlow())
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = null
            )

    // Financial Profit Calculation (Gross & Net Profit) - Unified on Cairo Timezone (DateRangeHelper)
    suspend fun calculateTodaySalesTotal(salesList: List<SaleEntity>? = null): Double = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        val total = if (salesList != null) {
            salesList
                .filter { it.createdAt in bounds.startMillis..bounds.endMillis && it.status != SaleStatus.VOIDED.name }
                .sumOf { it.finalAmount }
        } else {
            db.saleDao().getSalesTotalBetweenSync(bounds.startMillis, bounds.endMillis)
        }
        com.example.util.round2(total)
    }

    suspend fun calculateMonthSalesTotal(salesList: List<SaleEntity>? = null): Double = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.THIS_MONTH)
        val total = if (salesList != null) {
            salesList
                .filter { it.createdAt in bounds.startMillis..bounds.endMillis && it.status != SaleStatus.VOIDED.name }
                .sumOf { it.finalAmount }
        } else {
            db.saleDao().getSalesTotalBetweenSync(bounds.startMillis, bounds.endMillis)
        }
        com.example.util.round2(total)
    }

    suspend fun calculateTodayPurchasesTotal(purchasesList: List<PurchaseEntity>? = null): Double = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        val total = if (purchasesList != null) {
            purchasesList
                .filter { it.createdAt in bounds.startMillis..bounds.endMillis }
                .sumOf { it.finalAmount }
        } else {
            db.purchaseDao().getPurchasesTotalBetweenSync(bounds.startMillis, bounds.endMillis)
        }
        com.example.util.round2(total)
    }

    suspend fun calculateTotalExpenses(): Double = withContext(Dispatchers.IO) {
        com.example.util.round2(db.expenseDao().getTotalExpensesSync())
    }

    suspend fun calculateTotalIncomes(): Double = withContext(Dispatchers.IO) {
        com.example.util.round2(db.incomeDao().getTotalIncomesSync())
    }

    suspend fun getUnifiedReport(
        rangeType: com.example.domain.model.DateRangeType = com.example.domain.model.DateRangeType.TODAY,
        customStart: Long = 0L,
        customEnd: Long = Long.MAX_VALUE
    ): com.example.domain.model.UnifiedFinancialReport = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(
            type = rangeType,
            customStart = customStart,
            customEnd = customEnd
        )
        val start = bounds.startMillis
        val end = bounds.endMillis
        val salesAgg = db.saleDao().getSalesPeriodAggregateSync(start, end)
        val cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(start, end)
        val returnsSummary = db.returnDao().getReturnsPeriodSummarySync(start, end)
        val returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(start, end)
        val expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(start, end)
        val incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(start, end)
        val writeOffSummary = db.damagedStockDao().getWriteOffSummaryBetweenSync(start, end)
        com.example.util.ProfitCalculator.fromSqlAggregates(
            salesAgg = salesAgg,
            cogsAgg = cogsAgg,
            returnsSummary = returnsSummary,
            returnItemsAgg = returnItemsAgg,
            expensesSummary = expensesSummary,
            incomesSummary = incomesSummary,
            damagedWriteOffLoss = writeOffSummary.totalLoss,
            damagedWriteOffCount = writeOffSummary.entryCount
        )
    }

    // -------------------------------------------------------------------------
    // Damaged Stock Ledger («رصيد التالف»)
    // -------------------------------------------------------------------------
    val damagedBalancesMap: StateFlow<Map<String, com.example.data.repository.DamagedProductSummary>> =
        combine(
            repository.getDamagedBalancesFlow(),
            products
        ) { rows, prods ->
            val byId = prods.associateBy { it.id }
            rows.associate { row ->
                val summary = com.example.data.repository.DamagedProductSummary.fromRaw(
                    productId = row.productId,
                    rawQty = row.rawBalance,
                    rawValue = row.damagedValueRaw,
                    fallbackUnitCost = byId[row.productId]?.buyPrice ?: 0.0
                )
                row.productId to summary
            }.filterValues { it.damagedQty > 0.0 }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val allDamagedEntries: StateFlow<List<DamagedStockEntryEntity>> =
        repository.getAllDamagedEntriesFlow()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    suspend fun getDamagedWriteOffSummaryBetween(startTime: Long, endTime: Long) =
        withContext(Dispatchers.IO) { repository.getDamagedWriteOffSummaryBetween(startTime, endTime) }

    suspend fun getDamagedWriteOffByReason(startTime: Long, endTime: Long) =
        withContext(Dispatchers.IO) { repository.getDamagedWriteOffByReason(startTime, endTime) }

    suspend fun getDamagedWriteOffByProduct(startTime: Long, endTime: Long) =
        withContext(Dispatchers.IO) { repository.getDamagedWriteOffByProduct(startTime, endTime) }

    fun markStockDamaged(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        writeOffNow: Boolean = false,
        onComplete: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                if (writeOffNow) {
                    repository.writeOffDirectly(
                        productId = productId,
                        quantity = quantity,
                        reason = reason,
                        notes = notes,
                        currentUser = currentUser.value
                    )
                    showMessage("تم إعدام الكمية وتسجيلها كخسارة هالك")
                } else {
                    repository.markStockDamaged(
                        productId = productId,
                        quantity = quantity,
                        reason = reason,
                        notes = notes,
                        currentUser = currentUser.value
                    )
                    showMessage("تم تحويل الكمية إلى رصيد التالف")
                }
                onComplete(true)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر تسجيل التالف")
                onComplete(false)
            }
        }
    }

    fun restoreDamagedStock(
        productId: String,
        quantity: Double,
        notes: String = "",
        onComplete: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.restoreDamagedStock(
                    productId = productId,
                    quantity = quantity,
                    notes = notes,
                    currentUser = currentUser.value
                )
                showMessage("تمت إعادة الكمية إلى المخزون القابل للبيع")
                onComplete(true)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر إعادة الكمية للمخزون")
                onComplete(false)
            }
        }
    }

    fun writeOffDamagedStock(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        onComplete: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.writeOffDamagedStock(
                    productId = productId,
                    quantity = quantity,
                    reason = reason,
                    notes = notes,
                    currentUser = currentUser.value
                )
                showMessage("تم إعدام التالف وتسجيله كخسارة هالك")
                onComplete(true)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر إعدام التالف")
                onComplete(false)
            }
        }
    }

    suspend fun exportManualReport(
        context: android.content.Context,
        request: com.example.util.reports.ReportExportRequest,
        isCancelled: java.util.concurrent.atomic.AtomicBoolean? = null,
        onProgress: ((com.example.util.reports.ReportExportProgress) -> Unit)? = null
    ): com.example.util.reports.ReportExportResult {
        return com.example.util.reports.ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repository,
            request = request,
            actor = currentUser.value,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    suspend fun calculateTodaySalesCount(): Int = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        db.saleDao().getSalesCountBetweenSync(bounds.startMillis, bounds.endMillis)
    }

    suspend fun calculateTodayExpenses(): Double = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        com.example.util.round2(db.expenseDao().getExpensesTotalBetweenSync(bounds.startMillis, bounds.endMillis))
    }

    suspend fun calculateTodayIncomes(): Double = withContext(Dispatchers.IO) {
        val bounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        com.example.util.round2(db.incomeDao().getIncomesTotalBetweenSync(bounds.startMillis, bounds.endMillis))
    }

    suspend fun calculateTodayProfit(): Double {
        return getUnifiedReport(com.example.domain.model.DateRangeType.TODAY).netProfit
    }

    suspend fun calculateApproxTodayProfit(): Double = calculateTodayProfit()

    // Orders Actions
    fun createOrder(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false,
        onError: ((String) -> Unit)? = null,
        onSuccess: () -> Unit
    ) {
        if (!orderCreateMutex.tryLock()) {
            return
        }
        _isOrderSaving.value = true
        viewModelScope.launch {
            try {
                val outcome = repository.createOrderWithOutcome(
                    order = order,
                    items = items,
                    currentUser = currentUser.value,
                    itemMaterials = itemMaterials,
                    allowOverbookReserved = allowOverbookReserved
                )
                val baseMsg = "تم حفظ الطلب الجديد #${com.example.util.InvoiceNumbering.format(outcome.order.orderNumber)}"
                val fullMsg = if (!outcome.customerNotice.isNullOrBlank()) {
                    "$baseMsg • ${outcome.customerNotice}"
                } else {
                    baseMsg
                }
                showMessage(fullMsg)
                onSuccess()
            } catch (e: Exception) {
                val errMsg = e.message ?: "حدث خطأ أثناء حفظ الطلب"
                showMessage("حدث خطأ أثناء حفظ الطلب: $errMsg")
                onError?.invoke(errMsg)
            } finally {
                _isOrderSaving.value = false
                if (orderCreateMutex.isLocked) {
                    orderCreateMutex.unlock()
                }
            }
        }
    }

    fun updateOrder(
        orderId: String,
        updatedOrder: OrderEntity,
        items: List<OrderItemEntity>,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false,
        onError: ((String) -> Unit)? = null,
        onSuccess: () -> Unit
    ) {
        if (!orderCreateMutex.tryLock()) {
            return
        }
        _isOrderSaving.value = true
        viewModelScope.launch {
            try {
                val previousUpdatedAt = repository.getOrderById(orderId)?.updatedAt
                val outcome = repository.updateOrderWithOutcome(
                    orderId = orderId,
                    updatedOrder = updatedOrder,
                    items = items,
                    currentUser = currentUser.value,
                    itemMaterials = itemMaterials,
                    allowOverbookReserved = allowOverbookReserved
                )
                val formattedNum = com.example.util.InvoiceNumbering.format(outcome.order.orderNumber)
                val msg = if (previousUpdatedAt != null && outcome.order.updatedAt == previousUpdatedAt) {
                    "لم يتم إجراء أي تغييرات على الطلب #$formattedNum"
                } else {
                    val base = "تم حفظ تعديلات الطلب #$formattedNum"
                    if (!outcome.customerNotice.isNullOrBlank()) "$base • ${outcome.customerNotice}" else base
                }
                showMessage(msg)
                onSuccess()
            } catch (e: Exception) {
                val errMsg = e.message ?: "حدث خطأ أثناء تعديل الطلب"
                showMessage(errMsg)
                onError?.invoke(errMsg)
            } finally {
                _isOrderSaving.value = false
                if (orderCreateMutex.isLocked) {
                    orderCreateMutex.unlock()
                }
            }
        }
    }

    fun updateOrderStatus(
        orderId: String,
        newStatus: OrderStatus,
        deliveryAccountId: String? = null,
        actualShippingCost: Double? = null,
        shippingExpenseAccountId: String? = null,
        cancelDepositAction: OrderDepositCancelAction? = null,
        cancelRefundAccountId: String? = null,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                repository.updateOrderStatus(
                    orderId = orderId,
                    newStatus = newStatus,
                    currentUser = currentUser.value,
                    deliveryAccountId = deliveryAccountId,
                    actualShippingCost = actualShippingCost,
                    shippingExpenseAccountId = shippingExpenseAccountId,
                    cancelDepositAction = cancelDepositAction,
                    cancelRefundAccountId = cancelRefundAccountId
                )
                showMessage("تم تحديث حالة الطلب")
                onComplete?.invoke()
            } catch (e: IllegalStateException) {
                showMessage(e.message ?: "لا يمكن تحديث حالة الطلب")
            } catch (e: Exception) {
                showMessage("حدث خطأ في تحديث الطلب: ${e.message}")
            }
        }
    }

    fun recordOrderCancelDeliverCorrection(
        orderId: String,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val summary = repository.recordOrderCancelDeliverCorrection(orderId, currentUser.value)
                cloudSyncManager.refreshLocalSyncStats()
                showMessage(summary)
                onComplete?.invoke()
            } catch (e: SecurityException) {
                showMessage(e.message ?: "تسجيل قيد التصحيح متاح للمدير فقط")
            } catch (e: IllegalStateException) {
                showMessage(e.message ?: "لا يمكن تسجيل قيد التصحيح")
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء تسجيل قيد التصحيح: ${e.message}")
            }
        }
    }

    fun resolveDoubleDepositRefundConflict(
        orderId: String,
        keepRefundCash: Boolean,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val summary = repository.resolveDoubleDepositRefundConflict(
                    orderId = orderId,
                    keepRefundCash = keepRefundCash,
                    currentUser = currentUser.value
                )
                cloudSyncManager.refreshLocalSyncStats()
                showMessage(summary)
                onComplete?.invoke()
            } catch (e: SecurityException) {
                showMessage(e.message ?: "تسوية تعارض رد العربون المزدوج متاحة للمدير فقط")
            } catch (e: IllegalStateException) {
                showMessage(e.message ?: "لا يمكن تسوية التعارض حالياً")
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء تسوية التعارض: ${e.message}")
            }
        }
    }

    fun correctFalseDuplicateDeliveryReversals(
        orderId: String,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val summary = repository.correctFalseDuplicateDeliveryReversals(
                    orderId = orderId,
                    currentUser = currentUser.value
                )
                cloudSyncManager.refreshLocalSyncStats()
                showMessage(summary)
                onComplete?.invoke()
            } catch (e: SecurityException) {
                showMessage(e.message ?: "تصحيح القيود العكسية الخاطئة متاح للمدير فقط")
            } catch (e: IllegalStateException) {
                showMessage(e.message ?: "لا يمكن تصحيح القيود العكسية حالياً")
            } catch (e: Exception) {
                showMessage("حدث خطأ أثناء التصحيح: ${e.message}")
            }
        }
    }

    fun skipCorruptSyncSegment(
        fileName: String,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            val res = cloudSyncManager.skipCorruptSegment(fileName, currentUser.value)
            if (res.isSuccess) {
                showMessage("تم تخطي الملف التالف ($fileName) وتقديم مؤشر المزامنة وتسجيل ذلك في السجل")
                onComplete?.invoke()
            } else {
                showMessage("تعذّر تخطي الملف التالف: ${res.exceptionOrNull()?.message ?: "خطأ غير معروف"}")
            }
        }
    }

    suspend fun getOrderItems(orderId: String): List<OrderItemEntity> {
        return repository.getOrderItems(orderId)
    }

    suspend fun getOrderItemMaterials(orderId: String): List<OrderItemMaterialEntity> {
        return repository.getOrderItemMaterials(orderId)
    }

    fun getOrderItemMaterialsFlow(orderId: String): Flow<List<OrderItemMaterialEntity>> {
        return repository.getOrderItemMaterialsFlow(orderId)
    }

    suspend fun getShipmentForOrder(orderId: String): ShipmentEntity? {
        return repository.getShipmentForOrder(orderId)
    }

    fun getShipmentForOrderFlow(orderId: String): Flow<ShipmentEntity?> {
        return repository.getShipmentForOrderFlow(orderId)
    }

    suspend fun saveShipmentSuspend(shipment: ShipmentEntity): Result<ShipmentEntity> {
        return try {
            val saved = repository.saveShipment(shipment, currentUser.value)
            Result.success(saved)
        } catch (e: Exception) {
            showMessage("تعذر حفظ بوليصة الشحن: ${e.message}")
            Result.failure(e)
        }
    }

    fun saveShipment(
        shipment: ShipmentEntity,
        showToast: Boolean = true,
        onSaved: (ShipmentEntity) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val saved = repository.saveShipment(shipment, currentUser.value)
                if (showToast) {
                    showMessage("تم حفظ بوليصة الشحن")
                }
                onSaved(saved)
            } catch (e: Exception) {
                showMessage("تعذر حفظ بوليصة الشحن: ${e.message}")
            }
        }
    }

    fun deleteShipment(orderId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                repository.deleteShipment(orderId, currentUser.value)
                showMessage("تم حذف بوليصة الشحن")
                onDeleted()
            } catch (e: Exception) {
                showMessage("تعذر حذف بوليصة الشحن: ${e.message}")
            }
        }
    }

    fun markShipmentPrinted(orderId: String) {
        viewModelScope.launch {
            try {
                repository.markShipmentPrinted(orderId, currentUser.value)
            } catch (_: Exception) {
            }
        }
    }

    fun getDriveSignInIntent(): Intent = googleDriveManager.getSignInIntent()

    fun handleDriveSignInResult(data: Intent?, onResult: (Boolean, String?) -> Unit = { _, _ -> }) {
        val result = googleDriveManager.handleSignInResult(data)
        if (result.isSuccess) {
            showMessage("تم ربط حساب Google بنجاح: ${result.getOrNull()}")
            onResult(true, result.getOrNull())
        } else {
            val err = result.exceptionOrNull()?.localizedMessage ?: "فشل ربط الحساب"
            showMessage(err)
            onResult(false, err)
        }
    }

    fun disconnectDrive() {
        googleDriveManager.signOut()
        showMessage("تم فصل حساب Google Drive")
    }

    fun setDriveAutoUploadEnabled(enabled: Boolean) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            showMessage("ليست لديك صلاحية إدارة النسخ الاحتياطي")
            return
        }
        googleDriveManager.setAutoUploadEnabled(enabled)
        showMessage(if (enabled) "تم تفعيل الرفع التلقائي إلى Google Drive" else "تم إيقاف الرفع التلقائي")
    }

    fun setDriveRetentionCount(count: Int) {
        googleDriveManager.setRetentionCount(count)
    }

    fun setDriveWifiOnly(wifiOnly: Boolean) {
        googleDriveManager.setWifiOnly(wifiOnly)
    }

    fun acceptDrivePrivacyNotice() {
        googleDriveManager.acceptPrivacyNotice()
    }

    fun recordOffDeviceBackup(uri: android.net.Uri?) {
        if (uri != null && com.example.util.isCloudUri(uri, getApplication<Application>().packageName)) {
            val now = System.currentTimeMillis()
            googleDriveManager.recordOffDeviceBackup(now)
        }
    }

    fun uploadToDriveNow(backupPassword: String? = null, onComplete: (Boolean, String) -> Unit = { _, _ -> }) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية إدارة النسخ الاحتياطي"
            showMessage(msg)
            onComplete(false, msg)
            return
        }
        viewModelScope.launch {
            val result = googleDriveManager.uploadCurrentDatabase(db, backupPassword)
            if (result.isSuccess) {
                val item = result.getOrThrow()
                val msg = "تم رفع النسخة الاحتياطية (${item.name}) إلى Google Drive بنجاح"
                showMessage(msg)
                onComplete(true, msg)
            } else {
                val msg = result.exceptionOrNull()?.localizedMessage ?: "فشل الرفع إلى Google Drive"
                showMessage(msg)
                onComplete(false, msg)
            }
        }
    }

    fun listDriveBackups(onResult: (List<com.example.util.DriveBackupItem>) -> Unit) {
        viewModelScope.launch {
            val res = googleDriveManager.listBackups()
            onResult(res.getOrDefault(emptyList()))
        }
    }

    fun restoreFromDrive(
        fileId: String,
        adminPin: String,
        password: String? = null,
        onResult: (com.example.util.RestoreOutcome) -> Unit
    ) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية استرجاع النسخ الاحتياطية"
            showMessage(msg)
            onResult(com.example.util.RestoreOutcome(success = false, message = msg))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val stagingDir = File(getApplication<Application>().cacheDir, "drive_restore_staging").apply { mkdirs() }
            val tempFile = File(stagingDir, "drive_${fileId.hashCode()}_${System.currentTimeMillis()}.tmp")
            try {
                val downloadRes = googleDriveManager.downloadBackupToFile(fileId, tempFile)
                if (downloadRes.isFailure) {
                    val msg = downloadRes.exceptionOrNull()?.localizedMessage ?: "فشل تنزيل ملف النسخة من Google Drive"
                    showMessage(msg)
                    onResult(com.example.util.RestoreOutcome(success = false, message = msg))
                    return@launch
                }
                val restoreRes = executeRestoreBackup(
                    jsonString = "",
                    adminPin = adminPin,
                    backupPassword = password,
                    sourceFile = tempFile,
                    resetDriveOnSuccess = false,
                    forceAdminPin = true
                )
                if (restoreRes.isSuccess) {
                    onResult(restoreRes.getOrThrow())
                } else {
                    val e = restoreRes.exceptionOrNull()
                    onResult(
                        com.example.util.RestoreOutcome(
                            success = false,
                            message = e?.message ?: "تعذر استعادة النسخة الاحتياطية",
                            requiresBackupPassword = e is com.example.util.BackupPasswordRequiredException
                        )
                    )
                }
            } finally {
                try { tempFile.delete() } catch (_: Exception) {}
            }
        }
    }

    fun deleteDriveBackup(fileId: String, onResult: (Boolean, String?) -> Unit) {
        val actor = currentUser.value
        if (!canPerformBackup(actor)) {
            val msg = "ليست لديك صلاحية حذف النسخ الاحتياطية"
            showMessage(msg)
            onResult(false, msg)
            return
        }
        viewModelScope.launch {
            val res = googleDriveManager.deleteBackup(fileId)
            if (res.isSuccess) {
                showMessage("تم حذف النسخة من Google Drive")
                onResult(true, null)
            } else {
                val err = res.exceptionOrNull()?.localizedMessage ?: "فشل الحذف"
                showMessage(err)
                onResult(false, err)
            }
        }
    }

    // =========================================================================
    // NOTES (Lazy WhileSubscribed(5_000), SQL LIMIT 100, LIKE search 250ms debounce)
    // =========================================================================

    private val _notesFilter = MutableStateFlow(NoteFilter.ALL)
    val notesFilter: StateFlow<NoteFilter> = _notesFilter.asStateFlow()

    private val _notesSearchQuery = MutableStateFlow("")
    val notesSearchQuery: StateFlow<String> = _notesSearchQuery.asStateFlow()

    private val _notesLimit = MutableStateFlow(100)
    val notesLimit: StateFlow<Int> = _notesLimit.asStateFlow()

    private val _notesReminderTick = MutableStateFlow(0L)

    private data class NotesQueryParams(
        val userId: String,
        val filter: NoteFilter,
        val query: String,
        val limit: Int
    )

    @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notesList: StateFlow<List<NoteEntity>> = combine(
        currentUser.map { it?.id.orEmpty() }.distinctUntilChanged(),
        _notesFilter,
        _notesSearchQuery
            .debounce { q -> if (q.isEmpty()) 0L else 250L }
            .distinctUntilChanged(),
        _notesLimit
    ) { userId, filter, query, limit ->
        NotesQueryParams(userId = userId, filter = filter, query = query, limit = limit)
    }
        .flatMapLatest { params ->
            if (params.userId.isBlank()) {
                flowOf(emptyList())
            } else {
                repository.observeNotes(
                    userId = params.userId,
                    filter = params.filter,
                    query = params.query,
                    limit = params.limit
                )
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val hasDueNoteReminder: StateFlow<Boolean> = combine(
        currentUser.map { it?.id.orEmpty() }.distinctUntilChanged(),
        _notesReminderTick,
        flow {
            while (true) {
                emit(System.currentTimeMillis())
                kotlinx.coroutines.delay(60_000L)
            }
        }
    ) { userId, _, tickNow ->
        userId to maxOf(tickNow, System.currentTimeMillis())
    }
        .flatMapLatest { (userId, now) ->
            if (userId.isBlank()) {
                flowOf(false)
            } else {
                repository.observeDueRemindersCount(userId, now).map { it > 0 }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = false
        )

    fun refreshDueNoteReminderStatus() {
        _notesReminderTick.value = System.currentTimeMillis()
    }

    fun setNotesFilter(filter: NoteFilter) {
        _notesFilter.value = filter
        _notesLimit.value = 100
    }

    fun setNotesSearchQuery(query: String) {
        _notesSearchQuery.value = query
    }

    fun loadMoreNotes() {
        _notesLimit.value = _notesLimit.value + 100
    }

    fun purgeExpiredTrashNotes() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.purgeExpiredTrashNotes()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun getNoteByIdForCurrentUser(noteId: String): NoteEntity? {
        val uid = currentUser.value?.id ?: return null
        return withContext(Dispatchers.IO) {
            repository.getNoteByIdForUser(noteId, uid)
        }
    }

    fun quickAddNote(rawText: String, onSaved: ((NoteEntity) -> Unit)? = null) {
        val text = rawText.trim()
        if (text.isBlank()) return
        val actor = currentUser.value ?: return
        val lines = text.lines()
        val firstLine = lines.firstOrNull()?.trim().orEmpty()
        val rest = lines.drop(1).joinToString("\n").trim()
        val note = if (rest.isNotEmpty() || firstLine.length <= 60) {
            NoteEntity(
                title = firstLine,
                content = rest,
                ownerUserId = actor.id,
                ownerName = actor.fullName.ifBlank { actor.username }
            )
        } else {
            NoteEntity(
                title = "",
                content = text,
                ownerUserId = actor.id,
                ownerName = actor.fullName.ifBlank { actor.username }
            )
        }
        saveNote(note) { ok, saved ->
            if (ok && saved != null) {
                onSaved?.invoke(saved)
            }
        }
    }

    fun saveNote(
        note: NoteEntity,
        onResult: ((Boolean, NoteEntity?) -> Unit)? = null
    ) {
        val actor = currentUser.value
        if (actor == null) {
            onResult?.invoke(false, null)
            return
        }
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    repository.saveNote(note, actor)
                }
                if (saved.reminderAt != null && saved.deletedAt == null && !saved.isArchived) {
                    com.example.util.NoteReminderScheduler.scheduleReminder(getApplication(), saved)
                } else {
                    com.example.util.NoteReminderScheduler.cancelReminder(getApplication(), saved.id)
                }
                refreshDueNoteReminderStatus()
                onResult?.invoke(true, saved)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر حفظ الملاحظة")
                onResult?.invoke(false, null)
            }
        }
    }

    fun toggleNotePin(noteId: String) {
        val actor = currentUser.value ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.toggleNotePin(noteId, actor)
                }
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر تحديث التثبيت")
            }
        }
    }

    fun toggleNoteArchive(noteId: String, onDone: (() -> Unit)? = null) {
        val actor = currentUser.value ?: return
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    repository.toggleNoteArchive(noteId, actor)
                }
                if (updated.isArchived) {
                    com.example.util.NoteReminderScheduler.cancelReminder(getApplication(), updated.id)
                    showMessage("تمت أرشفة الملاحظة")
                } else {
                    showMessage("تمت استعادة الملاحظة من الأرشيف")
                }
                refreshDueNoteReminderStatus()
                onDone?.invoke()
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر تحديث حالة الأرشفة")
            }
        }
    }

    fun softDeleteNote(noteId: String, onDone: (() -> Unit)? = null) {
        val actor = currentUser.value ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.softDeleteNote(noteId, actor)
                }
                com.example.util.NoteReminderScheduler.cancelReminder(getApplication(), noteId)
                refreshDueNoteReminderStatus()
                showMessage("تم نقل الملاحظة إلى سلة المحذوفات")
                onDone?.invoke()
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر حذف الملاحظة")
            }
        }
    }

    fun restoreNote(noteId: String) {
        val actor = currentUser.value ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.restoreNote(noteId, actor)
                }
                refreshDueNoteReminderStatus()
                showMessage("تم استرجاع الملاحظة")
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر استرجاع الملاحظة")
            }
        }
    }

    fun deleteNotePermanently(noteId: String) {
        val actor = currentUser.value ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.deleteNotePermanently(noteId, actor)
                }
                com.example.util.NoteReminderScheduler.cancelReminder(getApplication(), noteId)
                refreshDueNoteReminderStatus()
                showMessage("تم حذف الملاحظة نهائياً")
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر الحذف النهائي")
            }
        }
    }

    // ----------------------------------------------------
    // Balance Integrity Checker (فحص سلامة الأرصدة - المرحلة ب)
    // ----------------------------------------------------
    data class IntegrityCheckUiState(
        val isChecking: Boolean = false,
        val isReconciling: Boolean = false,
        val hasChecked: Boolean = false,
        val checkedAtMillis: Long = 0L,
        val discrepancies: List<com.example.util.IntegrityDiscrepancy> = emptyList(),
        val lastError: String? = null
    )

    val integrityChecker = com.example.util.IntegrityChecker(db)

    private val _integrityCheckState = MutableStateFlow(IntegrityCheckUiState())
    val integrityCheckState: StateFlow<IntegrityCheckUiState> = _integrityCheckState.asStateFlow()

    fun runIntegrityCheck() {
        viewModelScope.launch {
            _integrityCheckState.value = _integrityCheckState.value.copy(
                isChecking = true,
                lastError = null
            )
            try {
                val results = integrityChecker.checkAll()
                _integrityCheckState.value = IntegrityCheckUiState(
                    isChecking = false,
                    isReconciling = false,
                    hasChecked = true,
                    checkedAtMillis = System.currentTimeMillis(),
                    discrepancies = results,
                    lastError = null
                )
            } catch (e: Exception) {
                val err = e.message ?: "تعذر إتمام فحص سلامة الأرصدة"
                _integrityCheckState.value = _integrityCheckState.value.copy(
                    isChecking = false,
                    lastError = err
                )
                showMessage(err)
            }
        }
    }

    fun reconcileIntegrityDiscrepancies(
        adminPin: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = executeReconcileIntegrityDiscrepancies(adminPin)
            if (res.isSuccess) {
                onResult(true, null)
            } else {
                onResult(false, res.exceptionOrNull()?.message)
            }
        }
    }

    suspend fun executeReconcileIntegrityDiscrepancies(adminPin: String): Result<Int> {
        val actor = currentUser.value
        if (actor == null || actor.role != UserRole.ADMIN.name) {
            val err = "هذه العملية متاحة لمدير النظام فقط"
            showMessage(err)
            return Result.failure(SecurityException(err))
        }

        val currentDiscrepancies = _integrityCheckState.value.discrepancies.ifEmpty {
            integrityChecker.checkAll()
        }
        if (currentDiscrepancies.isEmpty()) {
            showMessage("لا توجد فروق تحتاج إلى تسوية")
            return Result.success(0)
        }

        val pinRes = authManager.verifyAdminPin(
            pin = adminPin.trim(),
            operationDescription = "تسوية فروق سلامة الأرصدة (${currentDiscrepancies.size} قيد)"
        )
        if (pinRes.isFailure) {
            val err = pinRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
            showMessage(err)
            return Result.failure(pinRes.exceptionOrNull() ?: SecurityException(err))
        }
        val approvedAdmin = pinRes.getOrThrow()

        _integrityCheckState.value = _integrityCheckState.value.copy(
            isReconciling = true,
            lastError = null
        )

        return try {
            // Automatic safety backup BEFORE applying any reconciliation adjustments
            withContext(Dispatchers.IO) {
                com.example.util.DatabaseBackupUtils.backupDatabaseFile(
                    getApplication(),
                    "safety_pre_integrity_reconcile",
                    db
                )
            }

            val appliedCount = integrityChecker.reconcileDiscrepancies(
                discrepancies = currentDiscrepancies,
                actor = approvedAdmin
            )
            val remaining = integrityChecker.checkAll()
            _integrityCheckState.value = IntegrityCheckUiState(
                isChecking = false,
                isReconciling = false,
                hasChecked = true,
                checkedAtMillis = System.currentTimeMillis(),
                discrepancies = remaining,
                lastError = null
            )
            showMessage("تمت تسوية $appliedCount فرق بنجاح وحفظ نسخة احتياطية تلقائية قبل التسوية")
            Result.success(appliedCount)
        } catch (e: Exception) {
            val err = e.message ?: "حدث خطأ أثناء تسوية الفروق"
            _integrityCheckState.value = _integrityCheckState.value.copy(
                isReconciling = false,
                lastError = err
            )
            showMessage(err)
            Result.failure(e)
        }
    }

    // ----------------------------------------------------
    // Products Streaming Excel Import / Export & Duplicate Barcodes
    // ----------------------------------------------------

    data class ProductExcelUiState(
        val isPreviewing: Boolean = false,
        val isImporting: Boolean = false,
        val isExporting: Boolean = false,
        val selectedFile: File? = null,
        val selectedFileName: String? = null,
        val options: com.example.util.excel.ProductImportOptions = com.example.util.excel.ProductImportOptions(),
        val preview: com.example.util.excel.ProductImportPreview? = null,
        val importProgress: com.example.util.excel.ProductImportProgress? = null,
        val importResult: com.example.util.excel.ProductImportResult? = null,
        val exportProgressRows: Int = 0,
        val exportTotalRows: Int = 0,
        val lastExportResult: com.example.util.excel.ProductExportResult? = null,
        val lastError: String? = null
    )

    private val _productExcelState = MutableStateFlow(ProductExcelUiState())
    val productExcelState: StateFlow<ProductExcelUiState> = _productExcelState.asStateFlow()

    private var activeExcelJob: kotlinx.coroutines.Job? = null
    private val excelCancelRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _duplicateBarcodeGroups = MutableStateFlow<List<com.example.data.repository.DuplicateBarcodeGroup>>(emptyList())
    val duplicateBarcodeGroups: StateFlow<List<com.example.data.repository.DuplicateBarcodeGroup>> = _duplicateBarcodeGroups.asStateFlow()

    private val _isScanningDuplicates = MutableStateFlow(false)
    val isScanningDuplicates: StateFlow<Boolean> = _isScanningDuplicates.asStateFlow()

    fun resetProductExcelDialogState() {
        if (_productExcelState.value.isImporting || _productExcelState.value.isExporting || _productExcelState.value.isPreviewing) {
            return
        }
        _productExcelState.value = ProductExcelUiState()
    }

    fun updateProductExcelOptions(options: com.example.util.excel.ProductImportOptions) {
        val prev = _productExcelState.value
        _productExcelState.value = prev.copy(options = options, preview = null, importResult = null, lastError = null)
        val file = prev.selectedFile
        if (file != null && file.exists()) {
            runProductExcelPreview(file, prev.selectedFileName, options)
        }
    }

    fun cancelActiveProductExcelOperation() {
        excelCancelRequested.set(true)
    }

    fun loadExcelFileFromUriForPreview(uri: android.net.Uri, displayName: String?) {
        activeExcelJob?.cancel()
        excelCancelRequested.set(false)
        activeExcelJob = viewModelScope.launch(Dispatchers.IO) {
            _productExcelState.value = _productExcelState.value.copy(
                isPreviewing = true,
                preview = null,
                importResult = null,
                lastError = null
            )
            try {
                val app = getApplication<Application>()
                val importDir = File(app.cacheDir, "excel_imports").apply { mkdirs() }
                val safeName = (displayName ?: "products_import.xlsx").replace(Regex("[^A-Za-z0-9._\\-\u0600-\u06FF ]"), "_")
                val copiedFile = File(importDir, "staging_${System.currentTimeMillis()}_$safeName")
                app.contentResolver.openInputStream(uri)?.use { input ->
                    copiedFile.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                } ?: throw IllegalArgumentException("تعذر قراءة الملف المختار.")

                _productExcelState.value = _productExcelState.value.copy(
                    selectedFile = copiedFile,
                    selectedFileName = displayName ?: safeName
                )
                runPreviewInternal(copiedFile, displayName ?: safeName, _productExcelState.value.options)
            } catch (e: Exception) {
                _productExcelState.value = _productExcelState.value.copy(
                    isPreviewing = false,
                    lastError = e.message ?: "تعذر تحليل الملف المختار"
                )
            }
        }
    }

    fun runProductExcelPreview(
        file: File,
        fileNameHint: String? = null,
        options: com.example.util.excel.ProductImportOptions = _productExcelState.value.options
    ) {
        activeExcelJob?.cancel()
        excelCancelRequested.set(false)
        activeExcelJob = viewModelScope.launch(Dispatchers.IO) {
            runPreviewInternal(file, fileNameHint, options)
        }
    }

    private suspend fun runPreviewInternal(
        file: File,
        fileNameHint: String?,
        options: com.example.util.excel.ProductImportOptions
    ) {
        _productExcelState.value = _productExcelState.value.copy(
            isPreviewing = true,
            preview = null,
            importResult = null,
            lastError = null
        )
        try {
            val app = getApplication<Application>()
            val errFile = File(
                File(app.cacheDir, "excel_exports").apply { mkdirs() },
                "اخطاء_معاينة_${System.currentTimeMillis()}.xlsx"
            )
            val preview = repository.previewProductsExcelImport(
                file = file,
                fileNameHint = fileNameHint,
                currentUser = currentUser.value,
                options = options,
                errorReportOutputFile = errFile,
                isCancelled = { excelCancelRequested.get() }
            )
            _productExcelState.value = _productExcelState.value.copy(
                isPreviewing = false,
                preview = preview,
                lastError = null
            )
        } catch (e: Exception) {
            _productExcelState.value = _productExcelState.value.copy(
                isPreviewing = false,
                lastError = e.message ?: "فشلت معاينة الملف"
            )
        }
    }

    fun startProductExcelImport() {
        val state = _productExcelState.value
        val file = state.selectedFile ?: return
        if (state.isImporting) return

        activeExcelJob?.cancel()
        excelCancelRequested.set(false)
        activeExcelJob = viewModelScope.launch(Dispatchers.IO) {
            _productExcelState.value = state.copy(
                isImporting = true,
                importProgress = com.example.util.excel.ProductImportProgress(0, state.preview?.totalDataRows ?: 0, 0, 0, 0, 0, 0, 0),
                importResult = null,
                lastError = null
            )
            try {
                val app = getApplication<Application>()
                val errFile = File(
                    File(app.cacheDir, "excel_exports").apply { mkdirs() },
                    "اخطاء_الاستيراد_${System.currentTimeMillis()}.xlsx"
                )
                val result = repository.importProductsFromExcel(
                    context = app,
                    file = file,
                    fileNameHint = state.selectedFileName,
                    currentUser = currentUser.value,
                    options = state.options,
                    totalRowsEstimate = state.preview?.totalDataRows ?: 0,
                    errorReportOutputFile = errFile,
                    cloudSyncManager = cloudSyncManager,
                    syncScope = viewModelScope,
                    isCancelled = { excelCancelRequested.get() },
                    onProgress = { progress ->
                        _productExcelState.value = _productExcelState.value.copy(importProgress = progress)
                    }
                )
                _productExcelState.value = _productExcelState.value.copy(
                    isImporting = false,
                    importResult = result,
                    lastError = null
                )
                val statusMsg = if (result.cancelled) {
                    "تم إيقاف الاستيراد — حُفظت ${result.addedCount} إضافة و ${result.updatedCount} تحديث في الدفعات السابقة"
                } else {
                    "اكتمل الاستيراد: +${result.addedCount} جديد، ${result.updatedCount} محدث، ${result.errorCount} خطأ"
                }
                showMessage(statusMsg)
            } catch (e: Exception) {
                val err = e.message ?: "حدث خطأ أثناء الاستيراد"
                _productExcelState.value = _productExcelState.value.copy(
                    isImporting = false,
                    lastError = err
                )
                showMessage(err)
            }
        }
    }

    fun generateAndShareProductExcelTemplate(onReady: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val dir = File(app.cacheDir, "excel_exports").apply { mkdirs() }
                val outFile = File(dir, "نموذج_استيراد_المنتجات_متجري.xlsx")
                val includeCost = currentUser.value?.hasPermission(Permissions.PRODUCTS_VIEW_COST) != false
                com.example.util.excel.ProductExcelManager.generateTemplateXlsx(outFile, includeCost)
                withContext(Dispatchers.Main) {
                    onReady(outFile)
                }
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر إنشاء نموذج Excel")
            }
        }
    }

    fun exportProductsStreamingToExcel(onCompleted: (com.example.util.excel.ProductExportResult) -> Unit) {
        if (_productExcelState.value.isExporting) return
        excelCancelRequested.set(false)
        activeExcelJob = viewModelScope.launch(Dispatchers.IO) {
            _productExcelState.value = _productExcelState.value.copy(
                isExporting = true,
                exportProgressRows = 0,
                exportTotalRows = 0,
                lastError = null
            )
            try {
                val app = getApplication<Application>()
                val outDir = File(app.cacheDir, "excel_exports").apply { mkdirs() }
                val res = repository.exportProductsToExcel(
                    outputDir = outDir,
                    currentUser = currentUser.value,
                    isCancelled = { excelCancelRequested.get() },
                    onProgress = { exported, total ->
                        _productExcelState.value = _productExcelState.value.copy(
                            exportProgressRows = exported,
                            exportTotalRows = total
                        )
                    }
                )
                _productExcelState.value = _productExcelState.value.copy(
                    isExporting = false,
                    lastExportResult = res
                )
                showMessage("تم تصدير ${res.totalExported} منتج بنجاح (${res.files.size} ملف)")
                withContext(Dispatchers.Main) {
                    onCompleted(res)
                }
            } catch (e: Exception) {
                val err = e.message ?: "تعذر تصدير المنتجات إلى Excel"
                _productExcelState.value = _productExcelState.value.copy(
                    isExporting = false,
                    lastError = err
                )
                showMessage(err)
            }
        }
    }

    fun scanDuplicateBarcodes() {
        viewModelScope.launch(Dispatchers.IO) {
            _isScanningDuplicates.value = true
            try {
                _duplicateBarcodeGroups.value = repository.findDuplicateBarcodes(currentUser.value)
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر فحص الباركودات المكررة")
            } finally {
                _isScanningDuplicates.value = false
            }
        }
    }

    fun resolveDuplicateBarcode(productId: String, newBarcode: String, onDone: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.resolveDuplicateBarcode(productId, newBarcode, currentUser.value)
                _duplicateBarcodeGroups.value = repository.findDuplicateBarcodes(currentUser.value)
                showMessage("تم تحديث الباركود بنجاح")
                withContext(Dispatchers.Main) { onDone() }
            } catch (e: Exception) {
                showMessage(e.message ?: "تعذر تحديث الباركود")
            }
        }
    }

    suspend fun getProductsWithoutBarcode(): List<ProductEntity> = withContext(Dispatchers.IO) {
        repository.getProductsWithoutBarcode(currentUser.value)
    }

    suspend fun getAllNonEmptyBarcodes(): Set<String> = withContext(Dispatchers.IO) {
        repository.getAllNonEmptyBarcodes()
    }

    suspend fun assignGeneratedBarcodes(assignments: Map<String, String>): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val count = repository.assignGeneratedBarcodes(assignments, currentUser.value)
            showMessage("تم توليد وحفظ الباركود الداخلي لعدد $count منتج")
            Result.success(count)
        } catch (e: Exception) {
            val err = e.message ?: "تعذر حفظ الباركودات المولدة"
            showMessage(err)
            Result.failure(e)
        }
    }
}



