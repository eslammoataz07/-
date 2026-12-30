package com.example.data.local.dao

import androidx.room.*
import com.example.data.model.*
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {
    @Query("SELECT * FROM users ORDER BY fullName ASC")
    fun getAllUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE id = :id LIMIT 1")
    suspend fun getUserById(id: String): UserEntity?

    @Query("SELECT * FROM users WHERE username = :username LIMIT 1")
    suspend fun getUserByUsername(username: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Update
    suspend fun updateUser(user: UserEntity)

    @Delete
    suspend fun deleteUser(user: UserEntity)

    @Query("SELECT COUNT(*) FROM users")
    suspend fun getUserCount(): Int

    @Query("SELECT * FROM users")
    suspend fun getAllUsersList(): List<UserEntity>

    @Query("SELECT * FROM users WHERE isActive = 1 ORDER BY fullName ASC")
    fun getActiveUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE isActive = 1 ORDER BY fullName ASC")
    suspend fun getActiveUsersList(): List<UserEntity>

    @Query("SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND isActive = 1")
    suspend fun getActiveAdminCount(): Int

    @Upsert
    suspend fun upsertUser(user: UserEntity)

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteUserById(id: String)

    @Query("DELETE FROM users")
    suspend fun deleteAllUsers()

    @Query("SELECT * FROM users WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getUsersPageAfterId(lastId: String, limit: Int): List<UserEntity>
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY name ASC")
    fun getAllCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getCategoryById(id: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategory(category: CategoryEntity)

    @Update
    suspend fun updateCategory(category: CategoryEntity)

    @Delete
    suspend fun deleteCategory(category: CategoryEntity)

    @Query("DELETE FROM categories")
    suspend fun deleteAllCategories()

    @Query("SELECT * FROM categories ORDER BY name ASC")
    suspend fun getAllCategoriesList(): List<CategoryEntity>

    @Upsert
    suspend fun upsertCategory(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategoryById(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategories(categories: List<CategoryEntity>)

    @Query("SELECT * FROM categories WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getCategoriesPageAfterId(lastId: String, limit: Int): List<CategoryEntity>
}

@Dao
interface ProductDao {
    @Query("SELECT * FROM products ORDER BY name ASC")
    fun getAllProducts(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products ORDER BY name ASC")
    suspend fun getAllProductsList(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE isActive = 1 ORDER BY name ASC")
    fun getActiveProducts(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    suspend fun getProductById(id: String): ProductEntity?

    @Query("SELECT * FROM products WHERE id IN (:ids)")
    suspend fun getProductsByIds(ids: List<String>): List<ProductEntity>

    @Query("SELECT * FROM products WHERE barcode = :barcode LIMIT 1")
    suspend fun getProductByBarcode(barcode: String): ProductEntity?

    @Query("SELECT * FROM products WHERE sku = :sku LIMIT 1")
    suspend fun getProductBySku(sku: String): ProductEntity?

    @Query("SELECT * FROM products WHERE categoryId = :categoryId ORDER BY name ASC")
    fun getProductsByCategory(categoryId: String): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE currentStock <= minStock ORDER BY currentStock ASC")
    fun getLowStockProducts(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE currentStock <= 0 ORDER BY name ASC")
    fun getOutOfStockProducts(): Flow<List<ProductEntity>>

    @Query("""
        SELECT * FROM products 
        WHERE name LIKE '%' || :query || '%' 
           OR barcode LIKE '%' || :query || '%' 
           OR sku LIKE '%' || :query || '%'
        ORDER BY name ASC
    """)
    fun searchProducts(query: String): Flow<List<ProductEntity>>

    @Query("""
        SELECT * FROM products 
        WHERE name LIKE '%' || :query || '%' 
           OR barcode LIKE '%' || :query || '%' 
           OR sku LIKE '%' || :query || '%'
        ORDER BY name ASC
        LIMIT :limit
    """)
    fun searchProductsLimited(query: String, limit: Int): Flow<List<ProductEntity>>

    @Query("SELECT COUNT(*) FROM products WHERE isActive = 1 AND itemType != 'SERVICE' AND currentStock <= minStock")
    fun getLowStockAlertCount(): Flow<Int>

    @Query("SELECT * FROM products WHERE isActive = 1 AND itemType != 'SERVICE' AND currentStock <= minStock ORDER BY currentStock ASC, name ASC")
    fun getLowStockAlertItems(): Flow<List<ProductEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProduct(product: ProductEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProducts(products: List<ProductEntity>)

    @Update
    suspend fun updateProduct(product: ProductEntity)

    @Update
    suspend fun updateProducts(products: List<ProductEntity>)

    @Query("UPDATE products SET currentStock = CASE WHEN ROUND(currentStock + :delta, :scale) = 0.0 THEN 0.0 ELSE ROUND(currentStock + :delta, :scale) END WHERE id = :productId")
    suspend fun adjustStock(
        productId: String,
        delta: Double,
        scale: Int = com.example.util.UnitPolicy.QTY_SCALE
    )

    @Query("UPDATE products SET currentStock = :newStock WHERE id = :productId")
    suspend fun setStock(productId: String, newStock: Double)

    @Delete
    suspend fun deleteProduct(product: ProductEntity)

    @Query("SELECT COUNT(*) FROM sale_items WHERE productId = :productId")
    suspend fun getSaleItemCountForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM purchase_items WHERE productId = :productId")
    suspend fun getPurchaseItemCountForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM return_items WHERE productId = :productId")
    suspend fun getReturnItemCountForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM order_items WHERE productId = :productId")
    suspend fun getOrderItemCountForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM stock_movements WHERE productId = :productId AND type != 'INITIAL_STOCK'")
    suspend fun getStockMovementCountForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM products")
    suspend fun getProductCount(): Int

    @Query("SELECT * FROM products WHERE itemType = :type ORDER BY name ASC")
    fun getItemsByType(type: String): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE itemType = 'MATERIAL' AND isActive = 1 ORDER BY name ASC")
    fun getActiveMaterials(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE itemType = 'MATERIAL' ORDER BY name ASC")
    fun getAllMaterials(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE itemType = 'MATERIAL' ORDER BY name ASC")
    suspend fun getMaterialsSync(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE itemType IN ('PRODUCT', 'SERVICE') AND isActive = 1 ORDER BY name ASC")
    fun getSellableItems(): Flow<List<ProductEntity>>

    @Query("SELECT COUNT(*) FROM sale_item_materials WHERE materialId = :materialId")
    suspend fun getMaterialUsageCount(materialId: String): Int

    @Query("SELECT COUNT(*) FROM service_recipe_items WHERE materialId = :materialId")
    suspend fun getServiceRecipeUsageCount(materialId: String): Int

    @Query("SELECT SUM(currentStock * buyPrice) FROM products")
    fun getTotalInventoryCostValue(): Flow<Double?>

    @Query("SELECT SUM(currentStock * sellPrice) FROM products")
    fun getTotalInventoryRetailValue(): Flow<Double?>

    @Query("""
        SELECT
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType != 'SERVICE' THEN currentStock * buyPrice ELSE 0.0 END), 0.0) AS costTotal,
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType = 'PRODUCT' THEN currentStock * sellPrice ELSE 0.0 END), 0.0) AS retailTotal,
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType != 'SERVICE' THEN 1 ELSE 0 END), 0) AS itemsCount,
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType != 'SERVICE' THEN currentStock ELSE 0.0 END), 0.0) AS totalUnits,
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType != 'SERVICE' AND buyPrice <= 0 THEN 1 ELSE 0 END), 0) AS missingCostCount,
            COALESCE(SUM(CASE WHEN currentStock < 0 AND itemType != 'SERVICE' THEN 1 ELSE 0 END), 0) AS negativeStockCount,
            COALESCE(SUM(CASE WHEN currentStock > 0 AND itemType = 'PRODUCT' THEN currentStock * buyPrice ELSE 0.0 END), 0.0) AS productCostTotal
        FROM products
    """)
    fun getInventoryTotals(): Flow<InventoryTotals>

    @Query("DELETE FROM products")
    suspend fun deleteAllProducts()

    @Upsert
    suspend fun upsertProduct(product: ProductEntity)

    @Query("DELETE FROM products WHERE id = :id")
    suspend fun deleteProductById(id: String)

    // Keyset-paginated streaming query for large exports (constant RAM, no OFFSET scan)
    @Query("SELECT * FROM products WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getProductsPageAfterId(lastId: String, limit: Int): List<ProductEntity>

    // Lightweight lookup projection for streaming Excel import matching
    @Query("SELECT id, barcode, sku, currentStock, buyPrice, sellPrice, itemType FROM products WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getProductLookupPageAfterId(lastId: String, limit: Int): List<ProductImportLookup>

    // Duplicate barcode detection (e.g. after multi-device sync)
    @Query("""
        SELECT * FROM products
        WHERE TRIM(barcode) != '' AND TRIM(barcode) IN (
            SELECT TRIM(barcode) FROM products
            WHERE TRIM(barcode) != ''
            GROUP BY TRIM(barcode)
            HAVING COUNT(*) > 1
        )
        ORDER BY TRIM(barcode) ASC, name ASC
    """)
    suspend fun getProductsWithDuplicateBarcodes(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE TRIM(barcode) = TRIM(:barcode)")
    suspend fun getAllProductsByBarcode(barcode: String): List<ProductEntity>

    @Query("SELECT DISTINCT TRIM(barcode) FROM products WHERE TRIM(barcode) != ''")
    suspend fun getAllNonEmptyBarcodes(): List<String>

    @Query("SELECT * FROM products WHERE TRIM(barcode) = '' ORDER BY name ASC")
    suspend fun getProductsWithoutBarcode(): List<ProductEntity>

    @Query("UPDATE products SET barcode = :barcode, updatedAt = :updatedAt WHERE id = :productId")
    suspend fun updateProductBarcode(productId: String, barcode: String, updatedAt: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM products LIMIT 1)")
    suspend fun hasAnyProduct(): Boolean
}

data class ProductImportLookup(
    val id: String,
    val barcode: String,
    val sku: String,
    val currentStock: Double,
    val buyPrice: Double,
    val sellPrice: Double,
    val itemType: String
)

data class InventoryTotals(
    val costTotal: Double = 0.0,
    val retailTotal: Double = 0.0,
    val itemsCount: Int = 0,
    val totalUnits: Double = 0.0,
    val missingCostCount: Int = 0,
    val negativeStockCount: Int = 0,
    val productCostTotal: Double = costTotal
)

@Dao
interface CustomerDao {
    @Query("SELECT * FROM customers ORDER BY name ASC")
    fun getAllCustomers(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE isActive = 1 ORDER BY name ASC")
    fun getActiveCustomers(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE isActive = 0 ORDER BY name ASC")
    fun getInactiveCustomers(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE id = :id LIMIT 1")
    suspend fun getCustomerById(id: String): CustomerEntity?

    @Query("SELECT * FROM customers WHERE name LIKE '%' || :query || '%' OR phone LIKE '%' || :query || '%'")
    fun searchCustomers(query: String): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE name LIKE '%' || :query || '%' OR phone LIKE '%' || :query || '%' ORDER BY name ASC LIMIT :limit")
    fun searchCustomersLimited(query: String, limit: Int): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE balance > 0 ORDER BY balance DESC")
    fun getCustomersWithDebt(): Flow<List<CustomerEntity>>

    @Query("SELECT COUNT(*) FROM customers WHERE isActive = 1 AND balance > 0")
    fun getActiveCustomersWithDebtCount(): Flow<Int>

    @Query("SELECT * FROM customers WHERE isActive = 1 AND balance > 0 ORDER BY balance DESC")
    fun getActiveCustomersWithDebt(): Flow<List<CustomerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomer(customer: CustomerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomers(customers: List<CustomerEntity>)

    @Update
    suspend fun updateCustomer(customer: CustomerEntity)

    @Query("UPDATE customers SET balance = ROUND(COALESCE(balance, 0.0) + :delta, 2) WHERE id = :customerId")
    suspend fun updateCustomerBalance(customerId: String, delta: Double)

    @Query("UPDATE customers SET balance = :newBalance WHERE id = :customerId")
    suspend fun setCustomerBalance(customerId: String, newBalance: Double)

    @Delete
    suspend fun deleteCustomer(customer: CustomerEntity)

    @Query("SELECT COUNT(*) FROM sales WHERE customerId = :customerId")
    suspend fun getSaleCountForCustomer(customerId: String): Int

    @Query("SELECT * FROM customers")
    suspend fun getAllCustomersList(): List<CustomerEntity>

    @Query("SELECT COUNT(*) FROM returns WHERE entityId = :customerId")
    suspend fun getReturnCountForCustomer(customerId: String): Int

    @Query("SELECT COALESCE(SUM(balance), 0.0) FROM customers WHERE balance > 0")
    fun getTotalCustomerDebt(): Flow<Double?>

    @Query("SELECT COALESCE(SUM(balance), 0.0) FROM customers WHERE balance > 0")
    fun getReceivablesTotal(): Flow<Double>

    @Query("SELECT COALESCE(SUM(ABS(balance)), 0.0) FROM customers WHERE balance < 0")
    fun getCustomerCreditsTotal(): Flow<Double>

    @Query("DELETE FROM customers")
    suspend fun deleteAllCustomers()

    @Upsert
    suspend fun upsertCustomer(customer: CustomerEntity)

    @Query("DELETE FROM customers WHERE id = :id")
    suspend fun deleteCustomerById(id: String)

    @Query("SELECT * FROM customers WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getCustomersPageAfterId(lastId: String, limit: Int): List<CustomerEntity>

    @Query("SELECT COUNT(*) FROM customers")
    suspend fun getCustomersCount(): Int

    @Query("SELECT * FROM customers WHERE phoneNormalized = :phoneNormalized ORDER BY isActive DESC, updatedAt DESC, createdAt DESC")
    suspend fun findCustomersByNormalizedPhone(phoneNormalized: String): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE phoneNormalized = :phoneNormalized AND isActive = 1 ORDER BY updatedAt DESC, createdAt DESC")
    suspend fun findActiveCustomersByNormalizedPhone(phoneNormalized: String): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE phoneNormalized = :phoneNormalized AND id != :excludeId LIMIT 1")
    suspend fun findOtherCustomerByNormalizedPhone(phoneNormalized: String, excludeId: String): CustomerEntity?

    @Query("""
        SELECT * FROM customers
        WHERE isActive = 1
          AND phoneNormalized != ''
          AND phoneNormalized IN (
              SELECT phoneNormalized FROM customers
              WHERE isActive = 1 AND phoneNormalized != ''
              GROUP BY phoneNormalized
              HAVING COUNT(*) > 1
          )
        ORDER BY phoneNormalized ASC, createdAt ASC
    """)
    suspend fun getDuplicateActiveCustomersByNormalizedPhone(): List<CustomerEntity>

    @Query("UPDATE customers SET phoneNormalized = :phoneNormalized WHERE id = :id")
    suspend fun updateCustomerPhoneNormalized(id: String, phoneNormalized: String)

    @Query("SELECT * FROM customers WHERE phoneNormalized = '' AND (phone != '' OR whatsapp != '')")
    suspend fun findUnnormalizedCustomersWithPhone(): List<CustomerEntity>

    @Query("SELECT COUNT(*) FROM orders WHERE customerId = :customerId")
    suspend fun getOrderCountForCustomer(customerId: String): Int

    @Query("SELECT COUNT(*) FROM customer_ledger WHERE customerId = :customerId")
    suspend fun getLedgerCountForCustomer(customerId: String): Int

    @Query("""
        SELECT
            (SELECT COUNT(*) FROM sales WHERE customerId = :customerId AND status != 'VOIDED') AS salesCount,
            (SELECT COUNT(*) FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001) AS openInvoicesCount,
            (SELECT COUNT(*) FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 AND dueDate IS NOT NULL AND dueDate < :nowMs) AS overdueInvoicesCount,
            (SELECT COALESCE(SUM(remainingAmount - debtOffsetAmount), 0.0) FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 AND dueDate IS NOT NULL AND dueDate < :nowMs) AS overdueAmount,
            (SELECT COALESCE(SUM(finalAmount), 0.0) FROM sales WHERE customerId = :customerId AND status != 'VOIDED') AS totalSalesAmount,
            (SELECT COALESCE(SUM(credit), 0.0) FROM customer_ledger WHERE customerId = :customerId AND type = 'PAYMENT')
                - (SELECT COALESCE(SUM(debit), 0.0) FROM customer_ledger WHERE customerId = :customerId AND type = 'VOID' AND refNumber LIKE 'VOID-RCP-%') AS totalPaymentsAmount,
            (SELECT COUNT(*) FROM orders WHERE customerId = :customerId) AS ordersCount,
            (SELECT COUNT(*) FROM returns WHERE entityId = :customerId) AS returnsCount,
            (SELECT COUNT(*) FROM customer_ledger WHERE customerId = :customerId) AS ledgerCount,
            (SELECT MIN(dueDate) FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 AND dueDate IS NOT NULL AND dueDate < :nowMs) AS oldestOverdueDueDate
    """)
    suspend fun getCustomerProfileAggregate(customerId: String, nowMs: Long): CustomerProfileAggregate

    @Query("""
        SELECT
            customerId AS customerId,
            COUNT(*) AS overdueCount,
            COALESCE(SUM(remainingAmount - debtOffsetAmount), 0.0) AS overdueAmount,
            MIN(dueDate) AS oldestDueDate
        FROM sales
        WHERE customerId IS NOT NULL
          AND customerId != ''
          AND status IN ('COMPLETED', 'PARTIALLY_RETURNED')
          AND (remainingAmount - debtOffsetAmount) > 0.001
          AND dueDate IS NOT NULL
          AND dueDate < :nowMs
        GROUP BY customerId
    """)
    fun getCustomerOverdueSummaries(nowMs: Long): Flow<List<CustomerOverdueSummary>>

    @Query("UPDATE sales SET customerId = :targetCustomerId, customerName = :targetCustomerName WHERE customerId = :sourceCustomerId")
    suspend fun relinkSalesCustomer(sourceCustomerId: String, targetCustomerId: String, targetCustomerName: String)

    @Query("UPDATE returns SET entityId = :targetCustomerId, entityName = :targetCustomerName WHERE entityId = :sourceCustomerId")
    suspend fun relinkReturnsCustomer(sourceCustomerId: String, targetCustomerId: String, targetCustomerName: String)

    @Query("UPDATE orders SET customerId = :targetCustomerId WHERE customerId = :sourceCustomerId")
    suspend fun relinkOrdersCustomer(sourceCustomerId: String, targetCustomerId: String)

    @Query("UPDATE customer_ledger SET customerId = :targetCustomerId WHERE customerId = :sourceCustomerId")
    suspend fun relinkLedgerCustomer(sourceCustomerId: String, targetCustomerId: String)

    @Query("UPDATE financial_transactions SET referenceId = :targetCustomerId WHERE referenceId = :sourceCustomerId AND type IN ('CUSTOMER_PAYMENT', 'CUSTOMER_CREDIT_PAYOUT', 'ADJUSTMENT')")
    suspend fun relinkTransactionsCustomer(sourceCustomerId: String, targetCustomerId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM customers LIMIT 1)")
    suspend fun hasAnyCustomer(): Boolean
}

data class CustomerProfileAggregate(
    val salesCount: Int = 0,
    val openInvoicesCount: Int = 0,
    val overdueInvoicesCount: Int = 0,
    val overdueAmount: Double = 0.0,
    val totalSalesAmount: Double = 0.0,
    val totalPaymentsAmount: Double = 0.0,
    val ordersCount: Int = 0,
    val returnsCount: Int = 0,
    val ledgerCount: Int = 0,
    val oldestOverdueDueDate: Long? = null
)

data class CustomerOverdueSummary(
    val customerId: String,
    val overdueCount: Int,
    val overdueAmount: Double,
    val oldestDueDate: Long
)

data class CustomerReceiptRow(
    val refNumber: String,
    val date: Long,
    val totalAmount: Double,
    val entriesCount: Int,
    val notes: String,
    val isVoided: Int
)

data class SupplierPaymentRow(
    val refNumber: String,
    val date: Long,
    val totalAmount: Double,
    val entriesCount: Int,
    val notes: String,
    val isVoided: Int
)

@Dao
interface SupplierDao {
    @Query("SELECT * FROM suppliers ORDER BY name ASC")
    fun getAllSuppliers(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE isActive = 1 ORDER BY name ASC")
    fun getActiveSuppliers(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE isActive = 0 ORDER BY name ASC")
    fun getInactiveSuppliers(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE id = :id LIMIT 1")
    suspend fun getSupplierById(id: String): SupplierEntity?

    @Query("SELECT * FROM suppliers WHERE name LIKE '%' || :query || '%' OR phone LIKE '%' || :query || '%'")
    fun searchSuppliers(query: String): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE name LIKE '%' || :query || '%' OR phone LIKE '%' || :query || '%' ORDER BY name ASC LIMIT :limit")
    fun searchSuppliersLimited(query: String, limit: Int): Flow<List<SupplierEntity>>

    @Query("SELECT COUNT(*) FROM suppliers WHERE isActive = 1 AND balance > 0")
    fun getActiveSuppliersWithDebtCount(): Flow<Int>

    @Query("SELECT * FROM suppliers WHERE isActive = 1 AND balance > 0 ORDER BY balance DESC")
    fun getActiveSuppliersWithDebt(): Flow<List<SupplierEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplier(supplier: SupplierEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSuppliers(suppliers: List<SupplierEntity>)

    @Update
    suspend fun updateSupplier(supplier: SupplierEntity)

    @Query("UPDATE suppliers SET balance = ROUND(COALESCE(balance, 0.0) + :delta, 2) WHERE id = :supplierId")
    suspend fun updateSupplierBalance(supplierId: String, delta: Double)

    @Query("UPDATE suppliers SET balance = :newBalance WHERE id = :supplierId")
    suspend fun setSupplierBalance(supplierId: String, newBalance: Double)

    @Delete
    suspend fun deleteSupplier(supplier: SupplierEntity)

    @Query("SELECT COUNT(*) FROM purchases WHERE supplierId = :supplierId")
    suspend fun getPurchaseCountForSupplier(supplierId: String): Int

    @Query("SELECT COUNT(*) FROM returns WHERE entityId = :supplierId")
    suspend fun getReturnCountForSupplier(supplierId: String): Int

    @Query("SELECT COUNT(*) FROM supplier_ledger WHERE supplierId = :supplierId")
    suspend fun getLedgerCountForSupplier(supplierId: String): Int

    @Query("""
        SELECT COUNT(*) FROM financial_transactions
        WHERE (referenceId = :supplierId AND type IN ('SUPPLIER_PAYMENT', 'ADJUSTMENT'))
           OR referenceId IN (SELECT id FROM purchases WHERE supplierId = :supplierId)
    """)
    suspend fun getTransactionCountForSupplier(supplierId: String): Int

    @Query("SELECT COALESCE(SUM(balance), 0.0) FROM suppliers WHERE balance > 0")
    fun getTotalSupplierDebt(): Flow<Double?>

    @Query("SELECT COALESCE(SUM(balance), 0.0) FROM suppliers WHERE balance > 0")
    fun getPayablesTotal(): Flow<Double>

    @Query("SELECT COALESCE(SUM(ABS(balance)), 0.0) FROM suppliers WHERE balance < 0")
    fun getSupplierAdvancesTotal(): Flow<Double>

    @Query("DELETE FROM suppliers")
    suspend fun deleteAllSuppliers()

    @Query("SELECT * FROM suppliers")
    suspend fun getAllSuppliersList(): List<SupplierEntity>

    @Upsert
    suspend fun upsertSupplier(supplier: SupplierEntity)

    @Query("DELETE FROM suppliers WHERE id = :id")
    suspend fun deleteSupplierById(id: String)

    @Query("SELECT * FROM suppliers WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getSuppliersPageAfterId(lastId: String, limit: Int): List<SupplierEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM suppliers LIMIT 1)")
    suspend fun hasAnySupplier(): Boolean
}

data class SalesPeriodAggregate(
    val invoiceCount: Int = 0,
    val grossSales: Double = 0.0,
    val totalTaxCollected: Double = 0.0,
    val totalCashSales: Double = 0.0,
    val totalCreditSales: Double = 0.0
)

data class SaleItemsCogsAggregate(
    val soldCogs: Double = 0.0,
    val hasMissingCostFlag: Int = 0
)

data class DailySalesAggregate(
    val dayBucket: Long,
    val invoiceCount: Int,
    val grossSales: Double,
    val finalSales: Double
)

data class CategorySalesAggregate(
    val categoryName: String,
    val totalQuantity: Double,
    val totalRevenue: Double,
    val totalCost: Double
)

data class TopSellingItemRow(
    val productId: String,
    val productName: String,
    val itemType: String,
    val quantity: Double,
    val totalRevenue: Double,
    val salesCount: Int
)

data class SaleItemWithSaleInfo(
    val id: String,
    val saleId: String,
    val productId: String,
    val productName: String,
    val unitPrice: Double,
    val quantity: Double,
    val subtotal: Double,
    val invoiceNumber: Long,
    val customerName: String,
    val saleCreatedAt: Long
)

@Dao
interface SaleDao {
    @Query("SELECT * FROM sales ORDER BY createdAt DESC")
    fun getAllSales(): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales ORDER BY createdAt DESC LIMIT :limit")
    fun getRecentSales(limit: Int = 4): Flow<List<SaleEntity>>

    @Query("SELECT COUNT(*) FROM sales")
    fun getTotalSalesCountFlow(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM sales LIMIT 1)")
    suspend fun hasAnySale(): Boolean

    @Query("""
        SELECT sales.* FROM sales
        LEFT JOIN customers ON sales.customerId = customers.id
        WHERE (:query = ''
            OR CAST(sales.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND sales.invoiceNumber = :parsedNumber)
            OR sales.customerName LIKE '%' || :query || '%'
            OR sales.paymentMethod LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%')
        ORDER BY sales.createdAt DESC
        LIMIT :limit
    """)
    fun getSalesHistoryPaged(query: String, limit: Int, parsedNumber: Long? = null): Flow<List<SaleEntity>>

    @Query("""
        SELECT COUNT(*) FROM sales
        LEFT JOIN customers ON sales.customerId = customers.id
        WHERE (:query = ''
            OR CAST(sales.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND sales.invoiceNumber = :parsedNumber)
            OR sales.customerName LIKE '%' || :query || '%'
            OR sales.paymentMethod LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%')
    """)
    fun getSalesHistoryMatchingCount(query: String, parsedNumber: Long? = null): Flow<Int>

    @Query("""
        SELECT sales.* FROM sales
        LEFT JOIN customers ON sales.customerId = customers.id
        WHERE (sales.customerId = :customerId
            OR ((sales.customerId IS NULL OR sales.customerId = '') AND LOWER(TRIM(sales.customerName)) = LOWER(TRIM(:customerName))))
          AND (:query = ''
            OR CAST(sales.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND sales.invoiceNumber = :parsedNumber)
            OR sales.customerName LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, :customerPhone) LIKE '%' || :query || '%')
        ORDER BY sales.createdAt DESC
        LIMIT :limit
    """)
    fun getCustomerSalesPaged(
        customerId: String,
        customerName: String,
        customerPhone: String,
        query: String,
        limit: Int,
        parsedNumber: Long? = null
    ): Flow<List<SaleEntity>>

    @Query("""
        SELECT COUNT(*) FROM sales
        LEFT JOIN customers ON sales.customerId = customers.id
        WHERE (sales.customerId = :customerId
            OR ((sales.customerId IS NULL OR sales.customerId = '') AND LOWER(TRIM(sales.customerName)) = LOWER(TRIM(:customerName))))
          AND (:query = ''
            OR CAST(sales.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND sales.invoiceNumber = :parsedNumber)
            OR sales.customerName LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, :customerPhone) LIKE '%' || :query || '%')
    """)
    fun getCustomerSalesMatchingCount(
        customerId: String,
        customerName: String,
        customerPhone: String,
        query: String,
        parsedNumber: Long? = null
    ): Flow<Int>

    @Query("SELECT * FROM sales WHERE id = :id LIMIT 1")
    suspend fun getSaleById(id: String): SaleEntity?

    @Query("SELECT * FROM sales WHERE invoiceNumber = :invoiceNumber LIMIT 1")
    suspend fun getSaleByInvoiceNumber(invoiceNumber: Long): SaleEntity?

    @Query("SELECT * FROM sales WHERE customerId = :customerId ORDER BY createdAt DESC")
    fun getSalesByCustomer(customerId: String): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE customerId = :customerId ORDER BY createdAt ASC, id ASC")
    suspend fun getSalesByCustomerAscSync(customerId: String): List<SaleEntity>

    @Query("SELECT * FROM sales WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getSalesByDateRange(startTime: Long, endTime: Long): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    suspend fun getSalesBetweenSync(startTime: Long, endTime: Long): List<SaleEntity>

    @Query("SELECT MAX(invoiceNumber) FROM sales")
    suspend fun getMaxInvoiceNumber(): Long?

    @Query("SELECT MAX(invoiceNumber) FROM sales WHERE invoiceNumber BETWEEN :minVal AND :maxVal")
    suspend fun getMaxInvoiceNumberInRange(minVal: Long, maxVal: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSale(sale: SaleEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSaleIgnore(sale: SaleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSales(sales: List<SaleEntity>)

    @Update
    suspend fun updateSale(sale: SaleEntity)

    @Query("UPDATE sales SET invoiceNumber = :newInvoiceNumber WHERE id = :saleId")
    suspend fun updateSaleInvoiceNumber(saleId: String, newInvoiceNumber: Long)

    // Items
    @Query("SELECT * FROM sale_items")
    fun getAllSaleItems(): Flow<List<SaleItemEntity>>

    @Query("""
        SELECT sale_items.* FROM sale_items
        INNER JOIN sales ON sale_items.saleId = sales.id
        WHERE sales.createdAt >= :startTime AND sales.createdAt <= :endTime
    """)
    fun getSaleItemsForSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleItemEntity>>

    @Query("""
        SELECT sale_items.* FROM sale_items
        INNER JOIN sales ON sale_items.saleId = sales.id
        WHERE sales.createdAt >= :startTime AND sales.createdAt <= :endTime
    """)
    suspend fun getSaleItemsForSalesBetweenSync(startTime: Long, endTime: Long): List<SaleItemEntity>

    @Query("SELECT * FROM sale_items WHERE saleId = :saleId")
    fun getItemsForSale(saleId: String): Flow<List<SaleItemEntity>>

    @Query("SELECT * FROM sale_items WHERE saleId = :saleId")
    suspend fun getItemsForSaleSync(saleId: String): List<SaleItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSaleItems(items: List<SaleItemEntity>)

    // Aggregates for Dashboard & Reports
    @Query("SELECT SUM(finalAmount) FROM sales WHERE createdAt >= :startTime AND status != 'VOIDED'")
    fun getSalesTotalSince(startTime: Long): Flow<Double?>

    @Query("SELECT COALESCE(SUM(finalAmount), 0.0) FROM sales WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'")
    suspend fun getSalesTotalBetweenSync(startTime: Long, endTime: Long): Double

    @Query("SELECT COUNT(*) FROM sales WHERE createdAt >= :startTime AND status != 'VOIDED'")
    fun getSalesCountSince(startTime: Long): Flow<Int?>

    @Query("SELECT COUNT(*) FROM sales WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'")
    suspend fun getSalesCountBetweenSync(startTime: Long, endTime: Long): Int

    @Query("SELECT * FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 ORDER BY createdAt ASC")
    suspend fun getOpenInvoicesForCustomer(customerId: String): List<SaleEntity>

    @Query("SELECT * FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 ORDER BY CASE WHEN dueDate IS NOT NULL THEN dueDate ELSE createdAt END ASC LIMIT :limit")
    fun getOpenInvoicesForCustomerFlow(customerId: String, limit: Int): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE customerId = :customerId AND status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 ORDER BY createdAt ASC LIMIT :limit OFFSET :offset")
    suspend fun getOpenInvoicesForCustomerPaged(customerId: String, limit: Int, offset: Int): List<SaleEntity>

    @Query("SELECT * FROM sales WHERE customerId = :customerId ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getSalesByCustomerPaged(customerId: String, limit: Int, offset: Int = 0): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 ORDER BY COALESCE(dueDate, createdAt) ASC")
    fun getAllOpenCreditSalesForAging(): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE status IN ('COMPLETED', 'PARTIALLY_RETURNED') AND (remainingAmount - debtOffsetAmount) > 0.001 ORDER BY COALESCE(dueDate, createdAt) ASC")
    suspend fun getAllOpenCreditSalesForAgingSync(): List<SaleEntity>

    @Query("SELECT COUNT(*) FROM sales WHERE userId = :userId")
    suspend fun getSalesCountByUser(userId: String): Int

    @Query("DELETE FROM sales")
    suspend fun deleteAllSales()

    @Query("SELECT * FROM sale_items")
    suspend fun getAllSaleItemsSync(): List<SaleItemEntity>

    // Period SQL Aggregates & Paged Queries (avoids loading all sales/items into memory)
    @Query("""
        SELECT
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount - taxAmount), 0.0) AS grossSales,
            COALESCE(SUM(taxAmount), 0.0) AS totalTaxCollected,
            COALESCE(SUM(
                CASE
                    WHEN paidAtSale = 0.0 AND creditAtSale = 0.0 AND finalAmount > 0.0 THEN paidAmount
                    ELSE paidAtSale
                END
            ), 0.0) AS totalCashSales,
            COALESCE(SUM(
                CASE
                    WHEN paidAtSale = 0.0 AND creditAtSale = 0.0 AND finalAmount > 0.0 THEN remainingAmount
                    ELSE creditAtSale
                END
            ), 0.0) AS totalCreditSales
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
    """)
    fun getSalesPeriodAggregate(startTime: Long, endTime: Long): Flow<SalesPeriodAggregate>

    @Query("""
        SELECT
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount - taxAmount), 0.0) AS grossSales,
            COALESCE(SUM(taxAmount), 0.0) AS totalTaxCollected,
            COALESCE(SUM(
                CASE
                    WHEN paidAtSale = 0.0 AND creditAtSale = 0.0 AND finalAmount > 0.0 THEN paidAmount
                    ELSE paidAtSale
                END
            ), 0.0) AS totalCashSales,
            COALESCE(SUM(
                CASE
                    WHEN paidAtSale = 0.0 AND creditAtSale = 0.0 AND finalAmount > 0.0 THEN remainingAmount
                    ELSE creditAtSale
                END
            ), 0.0) AS totalCreditSales
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
    """)
    suspend fun getSalesPeriodAggregateSync(startTime: Long, endTime: Long): SalesPeriodAggregate

    @Query("""
        SELECT
            COALESCE(SUM(
                CASE
                    WHEN si.buyCost > 0.0 THEN si.buyCost * si.quantity
                    WHEN COALESCE(p.buyPrice, 0.0) > 0.0 THEN p.buyPrice * si.quantity
                    ELSE 0.0
                END
            ), 0.0) AS soldCogs,
            COALESCE(MAX(
                CASE
                    WHEN si.buyCost <= 0.0 AND COALESCE(p.buyPrice, 0.0) <= 0.0 AND si.itemType = 'PRODUCT' THEN 1
                    ELSE 0
                END
            ), 0) AS hasMissingCostFlag
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        LEFT JOIN products p ON si.productId = p.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
    """)
    fun getSaleItemsCogsAggregate(startTime: Long, endTime: Long): Flow<SaleItemsCogsAggregate>

    @Query("""
        SELECT
            COALESCE(SUM(
                CASE
                    WHEN si.buyCost > 0.0 THEN si.buyCost * si.quantity
                    WHEN COALESCE(p.buyPrice, 0.0) > 0.0 THEN p.buyPrice * si.quantity
                    ELSE 0.0
                END
            ), 0.0) AS soldCogs,
            COALESCE(MAX(
                CASE
                    WHEN si.buyCost <= 0.0 AND COALESCE(p.buyPrice, 0.0) <= 0.0 AND si.itemType = 'PRODUCT' THEN 1
                    ELSE 0
                END
            ), 0) AS hasMissingCostFlag
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        LEFT JOIN products p ON si.productId = p.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
    """)
    suspend fun getSaleItemsCogsAggregateSync(startTime: Long, endTime: Long): SaleItemsCogsAggregate

    @Query("""
        SELECT
            ((createdAt + :tzOffsetMillis) / 86400000) AS dayBucket,
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount - taxAmount), 0.0) AS grossSales,
            COALESCE(SUM(finalAmount), 0.0) AS finalSales
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        GROUP BY ((createdAt + :tzOffsetMillis) / 86400000)
        ORDER BY dayBucket ASC
    """)
    fun getDailySalesAggregates(startTime: Long, endTime: Long, tzOffsetMillis: Long): Flow<List<DailySalesAggregate>>

    @Query("""
        SELECT
            ((createdAt + :tzOffsetMillis) / 86400000) AS dayBucket,
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount - taxAmount), 0.0) AS grossSales,
            COALESCE(SUM(finalAmount), 0.0) AS finalSales
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        GROUP BY ((createdAt + :tzOffsetMillis) / 86400000)
        ORDER BY dayBucket ASC
    """)
    suspend fun getDailySalesAggregatesSync(startTime: Long, endTime: Long, tzOffsetMillis: Long): List<DailySalesAggregate>

    @Query("""
        SELECT
            COALESCE(NULLIF(TRIM(c.name), ''), 'بدون تصنيف') AS categoryName,
            COALESCE(SUM(si.quantity), 0.0) AS totalQuantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalRevenue,
            COALESCE(SUM(
                CASE
                    WHEN si.buyCost > 0.0 THEN si.buyCost * si.quantity
                    WHEN COALESCE(p.buyPrice, 0.0) > 0.0 THEN p.buyPrice * si.quantity
                    ELSE 0.0
                END
            ), 0.0) AS totalCost
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        LEFT JOIN products p ON si.productId = p.id
        LEFT JOIN categories c ON p.categoryId = c.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY COALESCE(NULLIF(TRIM(c.name), ''), 'بدون تصنيف')
        ORDER BY totalRevenue DESC
    """)
    fun getCategorySalesAggregates(startTime: Long, endTime: Long): Flow<List<CategorySalesAggregate>>

    @Query("""
        SELECT
            COALESCE(NULLIF(TRIM(c.name), ''), 'بدون تصنيف') AS categoryName,
            COALESCE(SUM(si.quantity), 0.0) AS totalQuantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalRevenue,
            COALESCE(SUM(
                CASE
                    WHEN si.buyCost > 0.0 THEN si.buyCost * si.quantity
                    WHEN COALESCE(p.buyPrice, 0.0) > 0.0 THEN p.buyPrice * si.quantity
                    ELSE 0.0
                END
            ), 0.0) AS totalCost
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        LEFT JOIN products p ON si.productId = p.id
        LEFT JOIN categories c ON p.categoryId = c.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY COALESCE(NULLIF(TRIM(c.name), ''), 'بدون تصنيف')
        ORDER BY totalRevenue DESC
    """)
    suspend fun getCategorySalesAggregatesSync(startTime: Long, endTime: Long): List<CategorySalesAggregate>

    @Query("""
        SELECT
            MIN(si.productId) AS productId,
            MIN(si.productName) AS productName,
            MIN(si.itemType) AS itemType,
            COALESCE(SUM(si.quantity), 0.0) AS quantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalRevenue,
            COUNT(DISTINCT si.saleId) AS salesCount
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY CASE WHEN TRIM(si.productId) != '' THEN si.productId ELSE si.productName END
        ORDER BY quantity DESC, productName ASC
        LIMIT :limit
    """)
    fun getTopSellingItemsBetween(startTime: Long, endTime: Long, limit: Int = 5): Flow<List<TopSellingItemRow>>

    @Query("""
        SELECT
            MIN(si.productId) AS productId,
            MIN(si.productName) AS productName,
            MIN(si.itemType) AS itemType,
            COALESCE(SUM(si.quantity), 0.0) AS quantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalRevenue,
            COUNT(DISTINCT si.saleId) AS salesCount
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY CASE WHEN TRIM(si.productId) != '' THEN si.productId ELSE si.productName END
        ORDER BY quantity DESC, productName ASC
        LIMIT :limit
    """)
    suspend fun getTopSellingItemsBetweenSync(startTime: Long, endTime: Long, limit: Int = 5): List<TopSellingItemRow>

    @Query("""
        SELECT * FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        ORDER BY createdAt DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    fun getActiveSalesBetweenPaged(startTime: Long, endTime: Long, limit: Int, offset: Int = 0): Flow<List<SaleEntity>>

    @Query("""
        SELECT * FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        ORDER BY createdAt DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getActiveSalesBetweenPagedSync(startTime: Long, endTime: Long, limit: Int, offset: Int = 0): List<SaleEntity>

    @Query("""
        SELECT
            si.id AS id,
            si.saleId AS saleId,
            si.productId AS productId,
            si.productName AS productName,
            si.unitPrice AS unitPrice,
            si.quantity AS quantity,
            si.subtotal AS subtotal,
            s.invoiceNumber AS invoiceNumber,
            s.customerName AS customerName,
            s.createdAt AS saleCreatedAt
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
          AND ((:productId != '' AND si.productId = :productId) OR si.productName = :productName)
        ORDER BY s.createdAt DESC, si.id DESC
        LIMIT :limit OFFSET :offset
    """)
    fun getSaleItemsForProductBetweenPaged(
        productId: String,
        productName: String,
        startTime: Long,
        endTime: Long,
        limit: Int,
        offset: Int = 0
    ): Flow<List<SaleItemWithSaleInfo>>

    @Query("DELETE FROM sale_items")
    suspend fun deleteAllSaleItems()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSalesIgnore(sales: List<SaleEntity>): List<Long>

    @Query("SELECT * FROM sales WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getSalesPageAfterId(lastId: String, limit: Int): List<SaleEntity>

    @Query("SELECT * FROM sale_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getSaleItemsPageAfterId(lastId: String, limit: Int): List<SaleItemEntity>

    @Query("SELECT * FROM sale_items WHERE id = :id LIMIT 1")
    suspend fun getSaleItemById(id: String): SaleItemEntity?

    // Keyset-paginated active sales in date range (O(1) RAM streaming for 100k+ report exports)
    @Query("""
        SELECT * FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
          AND (createdAt > :lastCreatedAt OR (createdAt = :lastCreatedAt AND id > :lastId))
        ORDER BY createdAt ASC, id ASC
        LIMIT :limit
    """)
    suspend fun getActiveSalesBetweenKeysetPage(
        startTime: Long,
        endTime: Long,
        lastCreatedAt: Long,
        lastId: String,
        limit: Int
    ): List<SaleEntity>

    @Query("""
        SELECT
            COALESCE(NULLIF(TRIM(customerName), ''), 'عميل نقدي') AS groupName,
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount), 0.0) AS totalAmount,
            COALESCE(SUM(paidAmount), 0.0) AS paidAmount,
            COALESCE(SUM(remainingAmount), 0.0) AS remainingAmount,
            COALESCE(SUM(discountAmount), 0.0) AS discountAmount
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        GROUP BY COALESCE(NULLIF(TRIM(customerName), ''), 'عميل نقدي')
        ORDER BY totalAmount DESC
    """)
    suspend fun getSalesByCustomerSummarySync(startTime: Long, endTime: Long): List<SalesGroupSummaryRow>

    @Query("""
        SELECT
            COALESCE(NULLIF(TRIM(userName), ''), 'غير محدد') AS groupName,
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(finalAmount), 0.0) AS totalAmount,
            COALESCE(SUM(paidAmount), 0.0) AS paidAmount,
            COALESCE(SUM(remainingAmount), 0.0) AS remainingAmount,
            COALESCE(SUM(discountAmount), 0.0) AS discountAmount
        FROM sales
        WHERE createdAt >= :startTime AND createdAt <= :endTime AND status != 'VOIDED'
        GROUP BY COALESCE(NULLIF(TRIM(userName), ''), 'غير محدد')
        ORDER BY totalAmount DESC
    """)
    suspend fun getSalesByCashierSummarySync(startTime: Long, endTime: Long): List<SalesGroupSummaryRow>

    @Query("""
        SELECT
            MIN(si.productId) AS productId,
            MIN(si.productName) AS productName,
            MIN(si.itemType) AS itemType,
            COALESCE(SUM(si.quantity), 0.0) AS quantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalRevenue,
            COALESCE(SUM(
                CASE
                    WHEN si.buyCost > 0.0 THEN si.buyCost * si.quantity
                    WHEN COALESCE(p.buyPrice, 0.0) > 0.0 THEN p.buyPrice * si.quantity
                    ELSE 0.0
                END
            ), 0.0) AS totalCost,
            COUNT(DISTINCT si.saleId) AS salesCount
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        LEFT JOIN products p ON si.productId = p.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY CASE WHEN TRIM(si.productId) != '' THEN si.productId ELSE si.productName END
        ORDER BY totalRevenue DESC, productName ASC
    """)
    suspend fun getProductSalesSummarySync(startTime: Long, endTime: Long): List<ProductSalesSummaryRow>

    @Query("""
        SELECT
            CASE WHEN UPPER(TRIM(COALESCE(c.customerType, ''))) = 'MERCHANT' THEN 'MERCHANT' ELSE 'RETAIL' END AS customerType,
            COUNT(*) AS invoiceCount,
            COALESCE(SUM(s.finalAmount), 0.0) AS totalAmount,
            COALESCE(SUM(s.paidAmount), 0.0) AS paidAmount,
            COALESCE(SUM(s.remainingAmount), 0.0) AS remainingAmount,
            COALESCE(SUM(s.discountAmount), 0.0) AS discountAmount
        FROM sales s
        LEFT JOIN customers c ON s.customerId = c.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY CASE WHEN UPPER(TRIM(COALESCE(c.customerType, ''))) = 'MERCHANT' THEN 'MERCHANT' ELSE 'RETAIL' END
    """)
    suspend fun getSalesByCustomerTypeSummarySync(startTime: Long, endTime: Long): List<CustomerTypeSalesSummaryRow>

    @Query("""
        SELECT
            CASE
                WHEN UPPER(TRIM(COALESCE(si.priceTier, ''))) = 'WHOLESALE' THEN 'WHOLESALE'
                WHEN UPPER(TRIM(COALESCE(si.priceTier, ''))) = 'SPECIAL' THEN 'SPECIAL'
                ELSE 'RETAIL'
            END AS priceTier,
            COUNT(*) AS lineCount,
            COALESCE(SUM(si.quantity), 0.0) AS quantity,
            COALESCE(SUM(si.subtotal), 0.0) AS totalAmount
        FROM sale_items si
        INNER JOIN sales s ON si.saleId = s.id
        WHERE s.createdAt >= :startTime AND s.createdAt <= :endTime AND s.status != 'VOIDED'
        GROUP BY CASE
            WHEN UPPER(TRIM(COALESCE(si.priceTier, ''))) = 'WHOLESALE' THEN 'WHOLESALE'
            WHEN UPPER(TRIM(COALESCE(si.priceTier, ''))) = 'SPECIAL' THEN 'SPECIAL'
            ELSE 'RETAIL'
        END
    """)
    suspend fun getSalesByPriceTierSummarySync(startTime: Long, endTime: Long): List<PriceTierSalesSummaryRow>
}

data class SalesGroupSummaryRow(
    val groupName: String,
    val invoiceCount: Int,
    val totalAmount: Double,
    val paidAmount: Double,
    val remainingAmount: Double,
    val discountAmount: Double
)

data class CustomerTypeSalesSummaryRow(
    val customerType: String,
    val invoiceCount: Int,
    val totalAmount: Double,
    val paidAmount: Double,
    val remainingAmount: Double,
    val discountAmount: Double
)

data class PriceTierSalesSummaryRow(
    val priceTier: String,
    val lineCount: Int,
    val quantity: Double,
    val totalAmount: Double
)

data class ProductSalesSummaryRow(
    val productId: String,
    val productName: String,
    val itemType: String,
    val quantity: Double,
    val totalRevenue: Double,
    val totalCost: Double,
    val salesCount: Int
)

@Dao
interface PurchaseDao {
    @Query("SELECT * FROM purchases ORDER BY createdAt DESC")
    fun getAllPurchases(): Flow<List<PurchaseEntity>>

    @Query("SELECT COUNT(*) FROM purchases")
    fun getTotalPurchasesCountFlow(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM purchases LIMIT 1)")
    suspend fun hasAnyPurchase(): Boolean

    @Query("""
        SELECT purchases.* FROM purchases
        LEFT JOIN suppliers ON purchases.supplierId = suppliers.id
        WHERE (:query = ''
            OR CAST(purchases.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND purchases.invoiceNumber = :parsedNumber)
            OR purchases.supplierName LIKE '%' || :query || '%'
            OR COALESCE(suppliers.phone, '') LIKE '%' || :query || '%')
        ORDER BY purchases.createdAt DESC
        LIMIT :limit
    """)
    fun getPurchasesHistoryPaged(query: String, limit: Int, parsedNumber: Long? = null): Flow<List<PurchaseEntity>>

    @Query("""
        SELECT COUNT(*) FROM purchases
        LEFT JOIN suppliers ON purchases.supplierId = suppliers.id
        WHERE (:query = ''
            OR CAST(purchases.invoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND purchases.invoiceNumber = :parsedNumber)
            OR purchases.supplierName LIKE '%' || :query || '%'
            OR COALESCE(suppliers.phone, '') LIKE '%' || :query || '%')
    """)
    fun getPurchasesHistoryMatchingCount(query: String, parsedNumber: Long? = null): Flow<Int>

    @Query("SELECT * FROM purchases WHERE supplierId = :supplierId ORDER BY createdAt DESC LIMIT :limit")
    fun getSupplierPurchasesPaged(supplierId: String, limit: Int): Flow<List<PurchaseEntity>>

    @Query("SELECT COUNT(*) FROM purchases WHERE supplierId = :supplierId")
    fun getSupplierPurchasesMatchingCount(supplierId: String): Flow<Int>

    @Query("SELECT * FROM purchases WHERE id = :id LIMIT 1")
    suspend fun getPurchaseById(id: String): PurchaseEntity?

    @Query("SELECT * FROM purchases WHERE supplierId = :supplierId ORDER BY createdAt DESC")
    fun getPurchasesBySupplier(supplierId: String): Flow<List<PurchaseEntity>>

    @Query("SELECT * FROM purchases WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getPurchasesByDateRange(startTime: Long, endTime: Long): Flow<List<PurchaseEntity>>

    @Query("SELECT * FROM purchases WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getPurchasesBetween(startTime: Long, endTime: Long): Flow<List<PurchaseEntity>>

    @Query("SELECT * FROM purchases WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    suspend fun getPurchasesBetweenSync(startTime: Long, endTime: Long): List<PurchaseEntity>

    @Query("SELECT MAX(invoiceNumber) FROM purchases")
    suspend fun getMaxInvoiceNumber(): Long?

    @Query("SELECT MAX(invoiceNumber) FROM purchases WHERE invoiceNumber BETWEEN :minVal AND :maxVal")
    suspend fun getMaxInvoiceNumberInRange(minVal: Long, maxVal: Long): Long?

    @Query("SELECT * FROM purchases WHERE supplierId = :supplierId ORDER BY createdAt ASC, id ASC")
    suspend fun getPurchasesBySupplierAscSync(supplierId: String): List<PurchaseEntity>

    @Query("""
        SELECT * FROM purchases
        WHERE supplierId = :supplierId
          AND status != 'VOIDED'
          AND remainingAmount > 0.005
        ORDER BY createdAt ASC, id ASC
    """)
    suspend fun getOpenPurchasesForSupplier(supplierId: String): List<PurchaseEntity>

    @Query("""
        SELECT * FROM purchases
        WHERE supplierId = :supplierId
          AND status != 'VOIDED'
          AND remainingAmount > 0.005
        ORDER BY createdAt ASC, id ASC
    """)
    fun getOpenPurchasesForSupplierFlow(supplierId: String): Flow<List<PurchaseEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchase(purchase: PurchaseEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPurchaseIgnore(purchase: PurchaseEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchases(purchases: List<PurchaseEntity>)

    @Update
    suspend fun updatePurchase(purchase: PurchaseEntity)

    @Query("SELECT * FROM purchase_items WHERE purchaseId = :purchaseId")
    fun getItemsForPurchase(purchaseId: String): Flow<List<PurchaseItemEntity>>

    @Query("SELECT * FROM purchase_items WHERE purchaseId = :purchaseId")
    suspend fun getItemsForPurchaseSync(purchaseId: String): List<PurchaseItemEntity>

    @Query("SELECT * FROM purchase_items")
    fun getAllPurchaseItems(): Flow<List<PurchaseItemEntity>>

    @Query("SELECT * FROM purchase_items")
    suspend fun getAllPurchaseItemsSync(): List<PurchaseItemEntity>

    @Query("SELECT * FROM purchase_items WHERE id = :id LIMIT 1")
    suspend fun getPurchaseItemById(id: String): PurchaseItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseItems(items: List<PurchaseItemEntity>)

    @Query("SELECT SUM(finalAmount) FROM purchases WHERE createdAt >= :startTime")
    fun getPurchasesTotalSince(startTime: Long): Flow<Double?>

    @Query("SELECT COALESCE(SUM(finalAmount), 0.0) FROM purchases WHERE createdAt >= :startTime AND createdAt <= :endTime")
    suspend fun getPurchasesTotalBetweenSync(startTime: Long, endTime: Long): Double

    @Query("DELETE FROM purchases")
    suspend fun deleteAllPurchases()

    @Query("DELETE FROM purchase_items")
    suspend fun deleteAllPurchaseItems()

    @Query("SELECT * FROM purchases WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getPurchasesPageAfterId(lastId: String, limit: Int): List<PurchaseEntity>

    @Query("SELECT * FROM purchase_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getPurchaseItemsPageAfterId(lastId: String, limit: Int): List<PurchaseItemEntity>
}

data class ReturnsPeriodSummary(
    val returnCount: Int = 0,
    val saleReturnsCount: Int = 0,
    val saleReturnsTotal: Double = 0.0
)

data class ReturnItemsPeriodAggregate(
    val returnsNetSum: Double = 0.0,
    val returnTaxSum: Double = 0.0,
    val returnedCogs: Double = 0.0
)

data class SaleReturnByReasonRow(
    val reason: String,
    val returnCount: Int,
    val totalAmount: Double
)

@Dao
interface ReturnDao {
    @Query("SELECT * FROM returns ORDER BY createdAt DESC")
    fun getAllReturns(): Flow<List<ReturnEntity>>

    @Query("""
        SELECT returns.* FROM returns
        LEFT JOIN customers ON returns.entityId = customers.id
        LEFT JOIN suppliers ON returns.entityId = suppliers.id
        WHERE (:typeFilter = '' OR returns.type = :typeFilter)
          AND (:query = ''
            OR CAST(returns.returnNumber AS TEXT) LIKE '%' || :query || '%'
            OR CAST(returns.originalInvoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND (returns.returnNumber = :parsedNumber OR returns.originalInvoiceNumber = :parsedNumber))
            OR returns.entityName LIKE '%' || :query || '%'
            OR returns.reason LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%'
            OR COALESCE(suppliers.phone, '') LIKE '%' || :query || '%')
        ORDER BY returns.createdAt DESC
        LIMIT :limit
    """)
    fun getReturnsHistoryPaged(query: String, limit: Int, parsedNumber: Long? = null, typeFilter: String = ""): Flow<List<ReturnEntity>>

    @Query("""
        SELECT COUNT(*) FROM returns
        LEFT JOIN customers ON returns.entityId = customers.id
        LEFT JOIN suppliers ON returns.entityId = suppliers.id
        WHERE (:typeFilter = '' OR returns.type = :typeFilter)
          AND (:query = ''
            OR CAST(returns.returnNumber AS TEXT) LIKE '%' || :query || '%'
            OR CAST(returns.originalInvoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND (returns.returnNumber = :parsedNumber OR returns.originalInvoiceNumber = :parsedNumber))
            OR returns.entityName LIKE '%' || :query || '%'
            OR returns.reason LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%'
            OR COALESCE(suppliers.phone, '') LIKE '%' || :query || '%')
    """)
    fun getReturnsHistoryMatchingCount(query: String, parsedNumber: Long? = null, typeFilter: String = ""): Flow<Int>

    @Query("SELECT * FROM returns WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnEntity>>

    @Query("SELECT * FROM returns WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    suspend fun getReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnEntity>

    @Query("SELECT * FROM returns WHERE id = :id LIMIT 1")
    suspend fun getReturnById(id: String): ReturnEntity?

    @Query("SELECT * FROM returns WHERE returnNumber = :returnNumber LIMIT 1")
    suspend fun getReturnByNumber(returnNumber: Long): ReturnEntity?

    @Query("SELECT MAX(returnNumber) FROM returns")
    suspend fun getMaxReturnNumber(): Long?

    @Query("SELECT MAX(returnNumber) FROM returns WHERE returnNumber BETWEEN :minVal AND :maxVal")
    suspend fun getMaxReturnNumberInRange(minVal: Long, maxVal: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReturn(returnEntity: ReturnEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReturnIgnore(returnEntity: ReturnEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReturns(returns: List<ReturnEntity>)

    @Query("UPDATE returns SET returnNumber = :newReturnNumber WHERE id = :returnId")
    suspend fun updateReturnNumber(returnId: String, newReturnNumber: Long)

    @Query("UPDATE returns SET originalInvoiceNumber = :newInvoiceNumber WHERE originalInvoiceId = :saleId")
    suspend fun updateOriginalInvoiceNumberForSale(saleId: String, newInvoiceNumber: Long)

    @Query("SELECT * FROM return_items WHERE returnId = :returnId")
    fun getItemsForReturn(returnId: String): Flow<List<ReturnItemEntity>>

    @Query("SELECT * FROM return_items")
    fun getAllReturnItems(): Flow<List<ReturnItemEntity>>

    @Query("SELECT * FROM return_items")
    suspend fun getAllReturnItemsSync(): List<ReturnItemEntity>

    @Query("SELECT * FROM return_items WHERE id = :id LIMIT 1")
    suspend fun getReturnItemById(id: String): ReturnItemEntity?

    @Query("""
        SELECT return_items.* FROM return_items
        INNER JOIN returns ON return_items.returnId = returns.id
        WHERE returns.createdAt >= :startTime AND returns.createdAt <= :endTime
    """)
    fun getReturnItemsForReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnItemEntity>>

    @Query("""
        SELECT return_items.* FROM return_items
        INNER JOIN returns ON return_items.returnId = returns.id
        WHERE returns.createdAt >= :startTime AND returns.createdAt <= :endTime
    """)
    suspend fun getReturnItemsForReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnItemEntity>

    @Query("SELECT return_items.* FROM return_items INNER JOIN returns ON return_items.returnId = returns.id WHERE returns.originalInvoiceId = :invoiceId")
    suspend fun getReturnedItemsForInvoice(invoiceId: String): List<ReturnItemEntity>

    @Query("SELECT * FROM returns WHERE originalInvoiceId = :invoiceId ORDER BY createdAt DESC")
    suspend fun getReturnsForInvoice(invoiceId: String): List<ReturnEntity>

    @Query("SELECT * FROM return_items WHERE returnId = :returnId")
    suspend fun getReturnItemsByReturnId(returnId: String): List<ReturnItemEntity>

    @Query("""
        SELECT * FROM returns
        WHERE originalInvoiceId = :purchaseId
          AND type = 'PURCHASE_RETURN'
          AND NOT EXISTS (
              SELECT 1 FROM sync_events e
              WHERE e.eventType = 'PURCHASE_RETURN_VOID' AND e.targetId = returns.id
          )
        ORDER BY createdAt DESC
    """)
    suspend fun getActivePurchaseReturnsForInvoice(purchaseId: String): List<ReturnEntity>

    @Query("""
        SELECT ri.* FROM return_items ri
        INNER JOIN returns r ON ri.returnId = r.id
        WHERE r.originalInvoiceId = :purchaseId
          AND r.type = 'PURCHASE_RETURN'
          AND NOT EXISTS (
              SELECT 1 FROM sync_events e
              WHERE e.eventType = 'PURCHASE_RETURN_VOID' AND e.targetId = r.id
          )
    """)
    suspend fun getActivePurchaseReturnItemsForInvoice(purchaseId: String): List<ReturnItemEntity>

    @Query("""
        SELECT COALESCE(SUM(ri.quantity), 0.0)
        FROM return_items ri
        INNER JOIN returns r ON ri.returnId = r.id
        WHERE ri.saleItemId = :saleItemId
          AND r.type = 'SALE_RETURN'
    """)
    suspend fun getTotalReturnedQtyForSaleItem(saleItemId: String): Double

    @Query("""
        SELECT COALESCE(SUM(ri.quantity), 0.0)
        FROM return_items ri
        INNER JOIN returns r ON ri.returnId = r.id
        WHERE ri.saleItemId = :purchaseItemId
          AND r.type = 'PURCHASE_RETURN'
          AND NOT EXISTS (
              SELECT 1 FROM sync_events e
              WHERE e.eventType = 'PURCHASE_RETURN_VOID' AND e.targetId = r.id
          )
    """)
    suspend fun getTotalReturnedQtyForPurchaseItem(purchaseItemId: String): Double

    @Query("SELECT DISTINCT targetId FROM sync_events WHERE eventType = 'PURCHASE_RETURN_VOID'")
    suspend fun getVoidedPurchaseReturnIds(): List<String>

    @Query("SELECT DISTINCT targetId FROM sync_events WHERE eventType = 'PURCHASE_RETURN_VOID'")
    fun getVoidedPurchaseReturnIdsFlow(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReturnItems(items: List<ReturnItemEntity>)

    @Query("DELETE FROM returns")
    suspend fun deleteAllReturns()

    @Query("""
        SELECT
            COUNT(*) AS returnCount,
            COALESCE(SUM(CASE WHEN type = 'SALE_RETURN' THEN 1 ELSE 0 END), 0) AS saleReturnsCount,
            COALESCE(SUM(CASE WHEN type = 'SALE_RETURN' THEN totalAmount ELSE 0.0 END), 0.0) AS saleReturnsTotal
        FROM returns
        WHERE createdAt >= :startTime AND createdAt <= :endTime
          AND type = 'SALE_RETURN'
    """)
    fun getReturnsPeriodSummary(startTime: Long, endTime: Long): Flow<ReturnsPeriodSummary>

    @Query("""
        SELECT
            COUNT(*) AS returnCount,
            COALESCE(SUM(CASE WHEN type = 'SALE_RETURN' THEN 1 ELSE 0 END), 0) AS saleReturnsCount,
            COALESCE(SUM(CASE WHEN type = 'SALE_RETURN' THEN totalAmount ELSE 0.0 END), 0.0) AS saleReturnsTotal
        FROM returns
        WHERE createdAt >= :startTime AND createdAt <= :endTime
          AND type = 'SALE_RETURN'
    """)
    suspend fun getReturnsPeriodSummarySync(startTime: Long, endTime: Long): ReturnsPeriodSummary

    @Query("""
        SELECT
            CASE WHEN TRIM(COALESCE(reason, '')) = '' THEN 'غير محدد' ELSE TRIM(reason) END AS reason,
            COUNT(*) AS returnCount,
            COALESCE(SUM(totalAmount), 0.0) AS totalAmount
        FROM returns
        WHERE createdAt >= :startTime AND createdAt <= :endTime
          AND type = 'SALE_RETURN'
        GROUP BY CASE WHEN TRIM(COALESCE(reason, '')) = '' THEN 'غير محدد' ELSE TRIM(reason) END
        ORDER BY totalAmount DESC, returnCount DESC
    """)
    suspend fun getSaleReturnsByReasonSync(startTime: Long, endTime: Long): List<SaleReturnByReasonRow>

    @Query("""
        SELECT
            COALESCE(SUM(ri.subtotal - ri.taxPortion), 0.0) AS returnsNetSum,
            COALESCE(SUM(ri.taxPortion), 0.0) AS returnTaxSum,
            COALESCE(SUM(
                (CASE
                    WHEN ri.unitCost > 0.0 THEN ri.unitCost
                    ELSE COALESCE(p.buyPrice, 0.0)
                END) * ri.quantity
            ), 0.0) AS returnedCogs
        FROM return_items ri
        INNER JOIN returns r ON ri.returnId = r.id
        LEFT JOIN products p ON ri.productId = p.id
        WHERE r.createdAt >= :startTime AND r.createdAt <= :endTime
          AND r.type = 'SALE_RETURN'
    """)
    fun getReturnItemsPeriodAggregate(startTime: Long, endTime: Long): Flow<ReturnItemsPeriodAggregate>

    @Query("""
        SELECT
            COALESCE(SUM(ri.subtotal - ri.taxPortion), 0.0) AS returnsNetSum,
            COALESCE(SUM(ri.taxPortion), 0.0) AS returnTaxSum,
            COALESCE(SUM(
                (CASE
                    WHEN ri.unitCost > 0.0 THEN ri.unitCost
                    ELSE COALESCE(p.buyPrice, 0.0)
                END) * ri.quantity
            ), 0.0) AS returnedCogs
        FROM return_items ri
        INNER JOIN returns r ON ri.returnId = r.id
        LEFT JOIN products p ON ri.productId = p.id
        WHERE r.createdAt >= :startTime AND r.createdAt <= :endTime
          AND r.type = 'SALE_RETURN'
    """)
    suspend fun getReturnItemsPeriodAggregateSync(startTime: Long, endTime: Long): ReturnItemsPeriodAggregate

    @Query("DELETE FROM return_items")
    suspend fun deleteAllReturnItems()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReturnsIgnore(returns: List<ReturnEntity>): List<Long>

    @Query("SELECT * FROM returns WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getReturnsPageAfterId(lastId: String, limit: Int): List<ReturnEntity>

    @Query("SELECT * FROM returns WHERE entityId = :customerId AND type = 'SALE_RETURN' ORDER BY createdAt DESC LIMIT :limit")
    fun getReturnsForCustomerPaged(customerId: String, limit: Int): Flow<List<ReturnEntity>>

    @Query("SELECT * FROM returns WHERE entityId = :supplierId AND type = 'PURCHASE_RETURN' ORDER BY createdAt DESC LIMIT :limit")
    fun getReturnsForSupplierPaged(supplierId: String, limit: Int): Flow<List<ReturnEntity>>

    @Query("SELECT * FROM return_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getReturnItemsPageAfterId(lastId: String, limit: Int): List<ReturnItemEntity>
}

data class TransactionTypeTotal(
    val type: String,
    val total: Double
)

data class AccountTransactionSummary(
    val accountId: String,
    val transactionCount: Int,
    val totalAmount: Double
)

data class DailyTransactionTotal(
    val dayBucket: Long,
    val type: String,
    val total: Double
)

data class PeriodAmountCount(
    val count: Int = 0,
    val total: Double = 0.0
)

data class ExpenseCategoryTotal(
    val category: String,
    val total: Double
)

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY isDefault DESC, name ASC")
    fun getAllAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getAccountById(id: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAccount(account: AccountEntity)

    @Update
    suspend fun updateAccount(account: AccountEntity)

    @Query("UPDATE accounts SET balance = ROUND(COALESCE(balance, 0.0) + :delta, 2) WHERE id = :accountId")
    suspend fun adjustAccountBalance(accountId: String, delta: Double)

    @Delete
    suspend fun deleteAccount(account: AccountEntity)

    @Query("SELECT SUM(balance) FROM accounts")
    fun getTotalAccountsBalance(): Flow<Double?>

    @Query("SELECT COALESCE(SUM(balance), 0.0) FROM accounts")
    fun getTotalBalance(): Flow<Double>

    // Financial Transactions
    @Query("SELECT * FROM financial_transactions ORDER BY date DESC")
    fun getAllTransactions(): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT type, COALESCE(SUM(amount), 0.0) AS total FROM financial_transactions WHERE date <= :endTime GROUP BY type")
    fun getCumulativeTotalsByTypeUntil(endTime: Long): Flow<List<TransactionTypeTotal>>

    @Query("SELECT type, COALESCE(SUM(amount), 0.0) AS total FROM financial_transactions WHERE date <= :endTime GROUP BY type")
    suspend fun getCumulativeTotalsByTypeUntilSync(endTime: Long): List<TransactionTypeTotal>

    @Query("SELECT * FROM financial_transactions WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    fun getTransactionsBetween(startTime: Long, endTime: Long): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM financial_transactions WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    suspend fun getTransactionsBetweenSync(startTime: Long, endTime: Long): List<FinancialTransactionEntity>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE (:typeFilter = 'ALL' OR type = :typeFilter)
        AND (:query = '' OR notes LIKE '%' || :query || '%' OR referenceNumber LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%')
        ORDER BY date DESC
        LIMIT :limit
    """)
    fun getActivityTransactionsPaged(typeFilter: String, query: String, limit: Int): Flow<List<FinancialTransactionEntity>>

    @Query("""
        SELECT COUNT(*) FROM financial_transactions
        WHERE (:typeFilter = 'ALL' OR type = :typeFilter)
        AND (:query = '' OR notes LIKE '%' || :query || '%' OR referenceNumber LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%')
    """)
    fun getActivityTransactionsMatchingCount(typeFilter: String, query: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM financial_transactions")
    fun getTotalTransactionsCountFlow(): Flow<Int>

    @Query("SELECT type, COALESCE(SUM(amount), 0.0) AS total FROM financial_transactions WHERE date >= :startTime AND date <= :endTime GROUP BY type")
    fun getPeriodTotalsByType(startTime: Long, endTime: Long): Flow<List<TransactionTypeTotal>>

    @Query("SELECT type, COALESCE(SUM(amount), 0.0) AS total FROM financial_transactions WHERE date >= :startTime AND date <= :endTime GROUP BY type")
    suspend fun getPeriodTotalsByTypeSync(startTime: Long, endTime: Long): List<TransactionTypeTotal>

    @Query("""
        SELECT accountId, COUNT(*) AS transactionCount, COALESCE(SUM(amount), 0.0) AS totalAmount
        FROM financial_transactions
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY accountId
        ORDER BY totalAmount DESC
    """)
    fun getPeriodTotalsByAccount(startTime: Long, endTime: Long): Flow<List<AccountTransactionSummary>>

    @Query("""
        SELECT accountId, COUNT(*) AS transactionCount, COALESCE(SUM(amount), 0.0) AS totalAmount
        FROM financial_transactions
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY accountId
        ORDER BY totalAmount DESC
    """)
    suspend fun getPeriodTotalsByAccountSync(startTime: Long, endTime: Long): List<AccountTransactionSummary>

    @Query("""
        SELECT
            ((date + :tzOffsetMillis) / 86400000) AS dayBucket,
            type,
            COALESCE(SUM(amount), 0.0) AS total
        FROM financial_transactions
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY ((date + :tzOffsetMillis) / 86400000), type
        ORDER BY dayBucket ASC, type ASC
    """)
    fun getPeriodTotalsByDay(startTime: Long, endTime: Long, tzOffsetMillis: Long): Flow<List<DailyTransactionTotal>>

    @Query("""
        SELECT
            ((date + :tzOffsetMillis) / 86400000) AS dayBucket,
            type,
            COALESCE(SUM(amount), 0.0) AS total
        FROM financial_transactions
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY ((date + :tzOffsetMillis) / 86400000), type
        ORDER BY dayBucket ASC, type ASC
    """)
    suspend fun getPeriodTotalsByDaySync(startTime: Long, endTime: Long, tzOffsetMillis: Long): List<DailyTransactionTotal>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE date >= :startTime AND date <= :endTime
          AND type IN ('PERSONAL_WITHDRAWAL', 'PERSONAL_DEPOSIT')
        ORDER BY date DESC, id DESC
        LIMIT :limit
    """)
    fun getRecentPersonalTransactionsBetween(startTime: Long, endTime: Long, limit: Int = 10): Flow<List<FinancialTransactionEntity>>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE (:typeFilter = 'ALL' OR type = :typeFilter)
          AND (:query = '' OR notes LIKE '%' || :query || '%' OR referenceNumber LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%')
        ORDER BY date DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getActivityTransactionsPagedOffsetSync(typeFilter: String, query: String, limit: Int, offset: Int): List<FinancialTransactionEntity>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE accountId = :accountId OR targetAccountId = :accountId
        ORDER BY date DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    fun getTransactionsForAccountPaged(accountId: String, limit: Int, offset: Int = 0): Flow<List<FinancialTransactionEntity>>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE accountId = :accountId OR targetAccountId = :accountId
        ORDER BY date DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getTransactionsForAccountPagedSync(accountId: String, limit: Int, offset: Int = 0): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE accountId = :accountId OR targetAccountId = :accountId ORDER BY date DESC")
    fun getTransactionsForAccount(accountId: String): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM financial_transactions WHERE type = :type AND referenceId = :referenceId ORDER BY date DESC LIMIT 1")
    suspend fun getTransactionByReference(type: String, referenceId: String): FinancialTransactionEntity?

    @Query("SELECT * FROM financial_transactions WHERE type = :type AND referenceId = :referenceId ORDER BY date ASC, id ASC")
    suspend fun getTransactionsByReference(type: String, referenceId: String): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE type = :type AND date >= :startTime AND date <= :endTime ORDER BY date DESC, id DESC")
    suspend fun getTransactionsByTypeBetweenSync(type: String, startTime: Long, endTime: Long): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE type = :type AND referenceNumber = :refNumber ORDER BY date DESC LIMIT 1")
    suspend fun getTransactionByTypeAndRef(type: String, refNumber: String): FinancialTransactionEntity?

    @Query("SELECT * FROM financial_transactions WHERE id = :id LIMIT 1")
    suspend fun getTransactionById(id: String): FinancialTransactionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransaction(transaction: FinancialTransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactions(transactions: List<FinancialTransactionEntity>)

    @Query("DELETE FROM financial_transactions")
    suspend fun deleteAllTransactions()

    @Query("DELETE FROM accounts WHERE isDefault = 0 AND id != 'acc_cash'")
    suspend fun deleteNonDefaultAccounts()

    @Query("DELETE FROM accounts")
    suspend fun deleteAllAccounts()

    @Query("SELECT * FROM accounts ORDER BY isDefault DESC, name ASC")
    suspend fun getAllAccountsList(): List<AccountEntity>

    @Upsert
    suspend fun upsertAccount(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun deleteAccountById(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAccounts(accounts: List<AccountEntity>)

    @Query("SELECT * FROM accounts WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getAccountsPageAfterId(lastId: String, limit: Int): List<AccountEntity>

    @Query("SELECT * FROM financial_transactions WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getTransactionsPageAfterId(lastId: String, limit: Int): List<FinancialTransactionEntity>
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expenses ORDER BY date DESC")
    fun getAllExpenses(): Flow<List<ExpenseEntity>>

    @Query("SELECT COUNT(*) FROM expenses")
    fun getTotalExpensesCountFlow(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM expenses LIMIT 1)")
    suspend fun hasAnyExpense(): Boolean

    @Query("""
        SELECT * FROM expenses
        WHERE (:query = ''
            OR category LIKE '%' || :query || '%'
            OR notes LIKE '%' || :query || '%'
            OR accountName LIKE '%' || :query || '%')
        ORDER BY date DESC
        LIMIT :limit
    """)
    fun getExpensesHistoryPaged(query: String, limit: Int): Flow<List<ExpenseEntity>>

    @Query("""
        SELECT COUNT(*) FROM expenses
        WHERE (:query = ''
            OR category LIKE '%' || :query || '%'
            OR notes LIKE '%' || :query || '%'
            OR accountName LIKE '%' || :query || '%')
    """)
    fun getExpensesHistoryMatchingCount(query: String): Flow<Int>

    @Query("SELECT * FROM expenses WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    fun getExpensesByDateRange(startTime: Long, endTime: Long): Flow<List<ExpenseEntity>>

    @Query("SELECT * FROM expenses WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    fun getExpensesBetween(startTime: Long, endTime: Long): Flow<List<ExpenseEntity>>

    @Query("SELECT * FROM expenses WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    suspend fun getExpensesBetweenSync(startTime: Long, endTime: Long): List<ExpenseEntity>

    @Query("SELECT SUM(amount) FROM expenses WHERE date >= :startTime")
    fun getTotalExpensesSince(startTime: Long): Flow<Double?>

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM expenses WHERE date >= :startTime AND date <= :endTime")
    suspend fun getExpensesTotalBetweenSync(startTime: Long, endTime: Long): Double

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM expenses")
    suspend fun getTotalExpensesSync(): Double

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(expense: ExpenseEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpenses(expenses: List<ExpenseEntity>)

    @Query("SELECT * FROM expenses WHERE id = :id LIMIT 1")
    suspend fun getExpenseById(id: String): ExpenseEntity?

    @Delete
    suspend fun deleteExpense(expense: ExpenseEntity)

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0.0) AS total FROM expenses WHERE date >= :startTime AND date <= :endTime")
    fun getExpensesPeriodSummary(startTime: Long, endTime: Long): Flow<PeriodAmountCount>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0.0) AS total FROM expenses WHERE date >= :startTime AND date <= :endTime")
    suspend fun getExpensesPeriodSummarySync(startTime: Long, endTime: Long): PeriodAmountCount

    @Query("""
        SELECT
            CASE WHEN TRIM(category) = '' THEN 'مصروفات عامة' ELSE category END AS category,
            COALESCE(SUM(amount), 0.0) AS total
        FROM expenses
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY CASE WHEN TRIM(category) = '' THEN 'مصروفات عامة' ELSE category END
        ORDER BY total DESC
    """)
    fun getExpensesByCategoryBetween(startTime: Long, endTime: Long): Flow<List<ExpenseCategoryTotal>>

    @Query("""
        SELECT
            CASE WHEN TRIM(category) = '' THEN 'مصروفات عامة' ELSE category END AS category,
            COALESCE(SUM(amount), 0.0) AS total
        FROM expenses
        WHERE date >= :startTime AND date <= :endTime
        GROUP BY CASE WHEN TRIM(category) = '' THEN 'مصروفات عامة' ELSE category END
        ORDER BY total DESC
    """)
    suspend fun getExpensesByCategoryBetweenSync(startTime: Long, endTime: Long): List<ExpenseCategoryTotal>

    @Query("""
        SELECT * FROM expenses
        WHERE date >= :startTime AND date <= :endTime
          AND (CASE WHEN TRIM(category) = '' THEN 'مصروفات عامة' ELSE category END) = :category
        ORDER BY date DESC, id DESC
        LIMIT :limit OFFSET :offset
    """)
    fun getExpensesByCategoryBetweenPaged(category: String, startTime: Long, endTime: Long, limit: Int, offset: Int = 0): Flow<List<ExpenseEntity>>

    @Query("DELETE FROM expenses")
    suspend fun deleteAllExpenses()

    @Query("SELECT * FROM expenses WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getExpensesPageAfterId(lastId: String, limit: Int): List<ExpenseEntity>
}

@Dao
interface IncomeDao {
    @Query("SELECT * FROM incomes ORDER BY date DESC")
    fun getAllIncomes(): Flow<List<IncomeEntity>>

    @Query("SELECT COUNT(*) FROM incomes")
    fun getTotalIncomesCountFlow(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM incomes LIMIT 1)")
    suspend fun hasAnyIncome(): Boolean

    @Query("""
        SELECT * FROM incomes
        WHERE (:query = ''
            OR source LIKE '%' || :query || '%'
            OR notes LIKE '%' || :query || '%'
            OR accountName LIKE '%' || :query || '%')
        ORDER BY date DESC
        LIMIT :limit
    """)
    fun getIncomesHistoryPaged(query: String, limit: Int): Flow<List<IncomeEntity>>

    @Query("""
        SELECT COUNT(*) FROM incomes
        WHERE (:query = ''
            OR source LIKE '%' || :query || '%'
            OR notes LIKE '%' || :query || '%'
            OR accountName LIKE '%' || :query || '%')
    """)
    fun getIncomesHistoryMatchingCount(query: String): Flow<Int>

    @Query("SELECT * FROM incomes WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    fun getIncomesByDateRange(startTime: Long, endTime: Long): Flow<List<IncomeEntity>>

    @Query("SELECT * FROM incomes WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    fun getIncomesBetween(startTime: Long, endTime: Long): Flow<List<IncomeEntity>>

    @Query("SELECT * FROM incomes WHERE date >= :startTime AND date <= :endTime ORDER BY date DESC")
    suspend fun getIncomesBetweenSync(startTime: Long, endTime: Long): List<IncomeEntity>

    @Query("SELECT SUM(amount) FROM incomes WHERE date >= :startTime")
    fun getTotalIncomesSince(startTime: Long): Flow<Double?>

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM incomes WHERE date >= :startTime AND date <= :endTime")
    suspend fun getIncomesTotalBetweenSync(startTime: Long, endTime: Long): Double

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM incomes")
    suspend fun getTotalIncomesSync(): Double

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIncome(income: IncomeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIncomes(incomes: List<IncomeEntity>)

    @Query("SELECT * FROM incomes WHERE id = :id LIMIT 1")
    suspend fun getIncomeById(id: String): IncomeEntity?

    @Delete
    suspend fun deleteIncome(income: IncomeEntity)

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0.0) AS total FROM incomes WHERE date >= :startTime AND date <= :endTime")
    fun getIncomesPeriodSummary(startTime: Long, endTime: Long): Flow<PeriodAmountCount>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0.0) AS total FROM incomes WHERE date >= :startTime AND date <= :endTime")
    suspend fun getIncomesPeriodSummarySync(startTime: Long, endTime: Long): PeriodAmountCount

    @Query("DELETE FROM incomes")
    suspend fun deleteAllIncomes()

    @Query("SELECT * FROM incomes WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getIncomesPageAfterId(lastId: String, limit: Int): List<IncomeEntity>
}

@Dao
interface StockMovementDao {
    @Query("SELECT * FROM stock_movements ORDER BY date DESC")
    fun getAllMovements(): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE productId = :productId ORDER BY date DESC")
    fun getMovementsForProduct(productId: String): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE productId = :productId ORDER BY date DESC LIMIT :limit")
    fun getMovementsForProductPaged(productId: String, limit: Int): Flow<List<StockMovementEntity>>

    @Query("SELECT COUNT(*) FROM stock_movements WHERE productId = :productId")
    fun getMovementsCountForProduct(productId: String): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovement(movement: StockMovementEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovements(movements: List<StockMovementEntity>)

    @Query("DELETE FROM stock_movements")
    suspend fun deleteAllStockMovements()

    @Query("SELECT * FROM stock_movements WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getMovementsPageAfterId(lastId: String, limit: Int): List<StockMovementEntity>

    @Query("SELECT * FROM stock_movements WHERE productId IN (:productIds) AND date > :minDate ORDER BY date ASC")
    suspend fun getMovementsForProductsSince(productIds: List<String>, minDate: Long): List<StockMovementEntity>
}

@Dao
interface InventoryCountDao {
    @Query("SELECT * FROM inventory_counts ORDER BY date DESC")
    fun getAllCounts(): Flow<List<InventoryCountEntity>>

    @Query("SELECT * FROM inventory_counts WHERE id = :id LIMIT 1")
    suspend fun getCountById(id: String): InventoryCountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCount(count: InventoryCountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCountItems(items: List<InventoryCountItemEntity>)

    @Query("SELECT * FROM inventory_count_items WHERE countId = :countId")
    fun getItemsForCount(countId: String): Flow<List<InventoryCountItemEntity>>

    @Query("SELECT * FROM inventory_count_items")
    fun getAllCountItems(): Flow<List<InventoryCountItemEntity>>

    @Query("SELECT * FROM inventory_count_items")
    suspend fun getAllCountItemsSync(): List<InventoryCountItemEntity>

    @Query("SELECT * FROM inventory_count_items WHERE id = :id LIMIT 1")
    suspend fun getCountItemById(id: String): InventoryCountItemEntity?

    @Query("DELETE FROM inventory_counts")
    suspend fun deleteAllInventoryCounts()

    @Query("DELETE FROM inventory_count_items")
    suspend fun deleteAllInventoryCountItems()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCounts(counts: List<InventoryCountEntity>)

    @Query("SELECT * FROM inventory_counts WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getCountsPageAfterId(lastId: String, limit: Int): List<InventoryCountEntity>

    @Query("SELECT * FROM inventory_count_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getCountItemsPageAfterId(lastId: String, limit: Int): List<InventoryCountItemEntity>

    // Local-only inventory count drafts
    @Query("SELECT * FROM inventory_count_drafts ORDER BY updatedAt DESC LIMIT 1")
    fun getActiveDraftFlow(): Flow<InventoryCountDraftEntity?>

    @Query("SELECT * FROM inventory_count_drafts ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getActiveDraftSync(): InventoryCountDraftEntity?

    @Upsert
    suspend fun upsertDraft(draft: InventoryCountDraftEntity)

    @Query("SELECT * FROM inventory_count_draft_items WHERE draftId = :draftId")
    fun getDraftItemsFlow(draftId: String): Flow<List<InventoryCountDraftItemEntity>>

    @Query("SELECT * FROM inventory_count_draft_items WHERE draftId = :draftId")
    suspend fun getDraftItemsSync(draftId: String): List<InventoryCountDraftItemEntity>

    @Upsert
    suspend fun upsertDraftItems(items: List<InventoryCountDraftItemEntity>)

    @Query("DELETE FROM inventory_count_draft_items WHERE draftId = :draftId")
    suspend fun deleteDraftItemsForDraft(draftId: String)

    @Query("DELETE FROM inventory_count_drafts WHERE id = :draftId")
    suspend fun deleteDraftById(draftId: String)

    @Query("DELETE FROM inventory_count_draft_items")
    suspend fun deleteAllDraftItems()

    @Query("DELETE FROM inventory_count_drafts")
    suspend fun deleteAllDrafts()
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT 500")
    fun getAllLogs(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT :limit")
    fun getLogsPaged(limit: Int): Flow<List<AuditLogEntity>>

    @Query("SELECT COUNT(*) FROM audit_logs")
    fun getTotalLogsCount(): Flow<Int>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp ASC")
    fun getAllAuditLogsList(): Flow<List<AuditLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: AuditLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLogs(logs: List<AuditLogEntity>)

    @Query("SELECT COUNT(*) FROM audit_logs WHERE userId = :userId")
    suspend fun getLogsCountByUser(userId: String): Int

    @Query("DELETE FROM audit_logs")
    suspend fun deleteAllAuditLogs()

    @Query("SELECT * FROM audit_logs WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getLogsPageAfterId(lastId: String, limit: Int): List<AuditLogEntity>
}

@Dao
interface StoreSettingsDao {
    @Query("SELECT * FROM store_settings WHERE id = 1 LIMIT 1")
    fun getSettingsFlow(): Flow<StoreSettingsEntity?>

    @Query("SELECT * FROM store_settings WHERE id = 1 LIMIT 1")
    suspend fun getSettings(): StoreSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateSettings(settings: StoreSettingsEntity)

    @Upsert
    suspend fun upsertSettings(settings: StoreSettingsEntity)
}

@Dao
interface OrderDao {
    @Query("SELECT * FROM orders ORDER BY createdAt DESC")
    fun getAllOrders(): Flow<List<OrderEntity>>

    @Query("SELECT COUNT(*) FROM orders")
    fun getTotalOrdersCount(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM orders LIMIT 1)")
    suspend fun hasAnyOrder(): Boolean

    @Query("""
        SELECT o.* FROM orders o
        LEFT JOIN order_shipments s ON s.orderId = o.id
        WHERE (:statusFilter = 'ALL' OR o.status = :statusFilter)
          AND (:startTimeMs IS NULL OR o.createdAt >= :startTimeMs)
          AND (:endTimeMs IS NULL OR o.createdAt <= :endTimeMs)
          AND (:governorate = '' OR TRIM(COALESCE(s.governorate, '')) = :governorate)
          AND (:shippingCompany = '' OR TRIM(COALESCE(s.shippingCompany, '')) = :shippingCompany)
          AND (:query = ''
            OR o.customerName LIKE '%' || :query || '%'
            OR o.customerPhone LIKE '%' || :query || '%'
            OR CAST(o.orderNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND o.orderNumber = :parsedNumber))
        ORDER BY o.createdAt DESC
        LIMIT :limit
    """)
    fun getOrdersPaged(
        statusFilter: String,
        query: String,
        limit: Int,
        parsedNumber: Long? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<List<OrderEntity>>

    @Query("""
        SELECT COUNT(*) FROM orders o
        LEFT JOIN order_shipments s ON s.orderId = o.id
        WHERE (:statusFilter = 'ALL' OR o.status = :statusFilter)
          AND (:startTimeMs IS NULL OR o.createdAt >= :startTimeMs)
          AND (:endTimeMs IS NULL OR o.createdAt <= :endTimeMs)
          AND (:governorate = '' OR TRIM(COALESCE(s.governorate, '')) = :governorate)
          AND (:shippingCompany = '' OR TRIM(COALESCE(s.shippingCompany, '')) = :shippingCompany)
          AND (:query = ''
            OR o.customerName LIKE '%' || :query || '%'
            OR o.customerPhone LIKE '%' || :query || '%'
            OR CAST(o.orderNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND o.orderNumber = :parsedNumber))
    """)
    fun getOrdersMatchingCount(
        statusFilter: String,
        query: String,
        parsedNumber: Long? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<Int>

    @Query("""
        SELECT
          COUNT(*) AS totalCount,
          COALESCE(SUM(CASE WHEN o.status = 'NEW' THEN 1 ELSE 0 END), 0) AS newCount,
          COALESCE(SUM(CASE WHEN o.status = 'PREPARING' THEN 1 ELSE 0 END), 0) AS preparingCount,
          COALESCE(SUM(CASE WHEN o.status = 'SHIPPED' THEN 1 ELSE 0 END), 0) AS shippedCount,
          COALESCE(SUM(CASE WHEN o.status = 'DELIVERED' THEN 1 ELSE 0 END), 0) AS deliveredCount,
          COALESCE(SUM(CASE WHEN o.status = 'CANCELLED' THEN 1 ELSE 0 END), 0) AS cancelledCount,
          COALESCE(SUM(CASE WHEN o.status = 'RETURNED' THEN 1 ELSE 0 END), 0) AS returnedCount
        FROM orders o
        LEFT JOIN order_shipments s ON s.orderId = o.id
        WHERE (:startTimeMs IS NULL OR o.createdAt >= :startTimeMs)
          AND (:endTimeMs IS NULL OR o.createdAt <= :endTimeMs)
          AND (:governorate = '' OR TRIM(COALESCE(s.governorate, '')) = :governorate)
          AND (:shippingCompany = '' OR TRIM(COALESCE(s.shippingCompany, '')) = :shippingCompany)
          AND (:query = ''
            OR o.customerName LIKE '%' || :query || '%'
            OR o.customerPhone LIKE '%' || :query || '%'
            OR CAST(o.orderNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND o.orderNumber = :parsedNumber))
    """)
    fun getOrderStatusCounts(
        query: String = "",
        parsedNumber: Long? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<OrderStatusCounts>

    @Query("SELECT * FROM orders WHERE status = :status ORDER BY createdAt DESC")
    fun getOrdersByStatus(status: String): Flow<List<OrderEntity>>

    @Query("SELECT * FROM orders WHERE id = :id LIMIT 1")
    suspend fun getOrderById(id: String): OrderEntity?

    @Query("SELECT * FROM orders WHERE saleId = :saleId LIMIT 1")
    suspend fun getOrderBySaleId(saleId: String): OrderEntity?

    @Query("SELECT MAX(orderNumber) FROM orders")
    suspend fun getMaxOrderNumber(): Long?

    @Query("SELECT MAX(orderNumber) FROM orders WHERE orderNumber BETWEEN :minVal AND :maxVal")
    suspend fun getMaxOrderNumberInRange(minVal: Long, maxVal: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrder(order: OrderEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrderIgnore(order: OrderEntity): Long

    @Update
    suspend fun updateOrder(order: OrderEntity)

    @Delete
    suspend fun deleteOrder(order: OrderEntity)

    @Query("SELECT * FROM order_items WHERE orderId = :orderId")
    fun getItemsForOrder(orderId: String): Flow<List<OrderItemEntity>>

    @Query("SELECT * FROM order_items WHERE orderId = :orderId")
    suspend fun getItemsForOrderSync(orderId: String): List<OrderItemEntity>

    @Query("SELECT * FROM order_items")
    suspend fun getAllOrderItemsSync(): List<OrderItemEntity>

    @Query("SELECT * FROM order_items WHERE id = :id LIMIT 1")
    suspend fun getOrderItemById(id: String): OrderItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrderItems(items: List<OrderItemEntity>)

    @Query("SELECT COUNT(*) FROM orders WHERE status IN ('NEW', 'PREPARING')")
    fun getPendingOrdersCount(): Flow<Int?>

    @Query("DELETE FROM orders")
    suspend fun deleteAllOrders()

    @Query("DELETE FROM order_items")
    suspend fun deleteAllOrderItems()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrders(orders: List<OrderEntity>)

    @Query("SELECT * FROM orders WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getOrdersPageAfterId(lastId: String, limit: Int): List<OrderEntity>

    @Query("SELECT * FROM orders WHERE customerId = :customerId ORDER BY createdAt DESC LIMIT :limit")
    fun getOrdersByCustomerPaged(customerId: String, limit: Int): Flow<List<OrderEntity>>

    @Query("DELETE FROM order_items WHERE orderId = :orderId")
    suspend fun deleteOrderItemsForOrder(orderId: String)

    @Query("DELETE FROM order_items WHERE id IN (:ids)")
    suspend fun deleteOrderItemsByIds(ids: List<String>)

    @Query("SELECT * FROM order_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getOrderItemsPageAfterId(lastId: String, limit: Int): List<OrderItemEntity>

    @Query("""
        SELECT productId, SUM(qty) AS reservedQty FROM (
            SELECT oi.productId AS productId, oi.quantity AS qty
            FROM orders o
            INNER JOIN order_items oi ON oi.orderId = o.id
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oi.itemType IN ('PRODUCT', 'MATERIAL')
              AND oi.productId != ''
            UNION ALL
            SELECT oim.materialId AS productId, oim.quantity AS qty
            FROM orders o
            INNER JOIN order_item_materials oim ON oim.orderId = o.id
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oim.materialId != ''
            UNION ALL
            SELECT sri.materialId AS productId, (sri.quantityPerUnit * oi.quantity) AS qty
            FROM orders o
            INNER JOIN order_items oi ON oi.orderId = o.id
            INNER JOIN service_recipe_items sri ON sri.serviceId = oi.productId
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oi.itemType = 'SERVICE'
              AND NOT EXISTS (
                  SELECT 1 FROM order_item_materials oim WHERE oim.orderItemId = oi.id
              )
        )
        GROUP BY productId
    """)
    fun getReservedStockByProductFlow(): Flow<List<ProductReservedQty>>

    @Query("""
        SELECT productId, SUM(qty) AS reservedQty FROM (
            SELECT oi.productId AS productId, oi.quantity AS qty
            FROM orders o
            INNER JOIN order_items oi ON oi.orderId = o.id
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oi.itemType IN ('PRODUCT', 'MATERIAL')
              AND oi.productId != ''
            UNION ALL
            SELECT oim.materialId AS productId, oim.quantity AS qty
            FROM orders o
            INNER JOIN order_item_materials oim ON oim.orderId = o.id
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oim.materialId != ''
            UNION ALL
            SELECT sri.materialId AS productId, (sri.quantityPerUnit * oi.quantity) AS qty
            FROM orders o
            INNER JOIN order_items oi ON oi.orderId = o.id
            INNER JOIN service_recipe_items sri ON sri.serviceId = oi.productId
            WHERE o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND oi.itemType = 'SERVICE'
              AND NOT EXISTS (
                  SELECT 1 FROM order_item_materials oim WHERE oim.orderItemId = oi.id
              )
        )
        GROUP BY productId
    """)
    suspend fun getReservedStockByProductSync(): List<ProductReservedQty>

    @Query("""
        SELECT productId, SUM(qty) AS reservedQty FROM (
            SELECT oi.productId AS productId, oi.quantity AS qty
            FROM order_items oi
            INNER JOIN orders o ON o.id = oi.orderId
            WHERE oi.productId IN (:productIds)
              AND oi.itemType IN ('PRODUCT', 'MATERIAL')
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
            UNION ALL
            SELECT oim.materialId AS productId, oim.quantity AS qty
            FROM order_item_materials oim
            INNER JOIN orders o ON o.id = oim.orderId
            WHERE oim.materialId IN (:productIds)
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
            UNION ALL
            SELECT sri.materialId AS productId, (sri.quantityPerUnit * oi.quantity) AS qty
            FROM service_recipe_items sri
            INNER JOIN order_items oi ON oi.productId = sri.serviceId
            INNER JOIN orders o ON o.id = oi.orderId
            WHERE sri.materialId IN (:productIds)
              AND oi.itemType = 'SERVICE'
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
              AND NOT EXISTS (
                  SELECT 1 FROM order_item_materials oim WHERE oim.orderItemId = oi.id
              )
        )
        GROUP BY productId
    """)
    suspend fun getReservedStockForProductsSync(
        productIds: List<String>,
        excludeOrderId: String = ""
    ): List<ProductReservedQty>

    @Query("""
        SELECT COALESCE(SUM(qty), 0.0) FROM (
            SELECT oi.quantity AS qty
            FROM order_items oi
            INNER JOIN orders o ON o.id = oi.orderId
            WHERE oi.productId = :productId
              AND oi.itemType IN ('PRODUCT', 'MATERIAL')
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
            UNION ALL
            SELECT oim.quantity AS qty
            FROM order_item_materials oim
            INNER JOIN orders o ON o.id = oim.orderId
            WHERE oim.materialId = :productId
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
            UNION ALL
            SELECT (sri.quantityPerUnit * oi.quantity) AS qty
            FROM service_recipe_items sri
            INNER JOIN order_items oi ON oi.productId = sri.serviceId
            INNER JOIN orders o ON o.id = oi.orderId
            WHERE sri.materialId = :productId
              AND oi.itemType = 'SERVICE'
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
              AND (:excludeOrderId = '' OR o.id != :excludeOrderId)
              AND NOT EXISTS (
                  SELECT 1 FROM order_item_materials oim WHERE oim.orderItemId = oi.id
              )
        )
    """)
    suspend fun getReservedStockForProductSync(
        productId: String,
        excludeOrderId: String = ""
    ): Double
}

data class ProductReservedQty(
    val productId: String,
    val reservedQty: Double
)

data class OrderStatusCounts(
    val totalCount: Int = 0,
    val newCount: Int = 0,
    val preparingCount: Int = 0,
    val shippedCount: Int = 0,
    val deliveredCount: Int = 0,
    val cancelledCount: Int = 0,
    val returnedCount: Int = 0
) {
    /** Return rate among final shipped outcomes: RETURNED / (DELIVERED + RETURNED) * 100. */
    val returnRatePercent: Double
        get() {
            val denominator = deliveredCount + returnedCount
            return if (denominator <= 0) 0.0 else (returnedCount.toDouble() / denominator.toDouble()) * 100.0
        }
}

@Dao
interface ServiceRecipeItemDao {
    @Query("SELECT * FROM service_recipe_items WHERE serviceId = :serviceId")
    fun getRecipeForService(serviceId: String): Flow<List<ServiceRecipeItemEntity>>

    @Query("SELECT * FROM service_recipe_items WHERE serviceId = :serviceId")
    suspend fun getRecipeForServiceSync(serviceId: String): List<ServiceRecipeItemEntity>

    @Query("SELECT * FROM service_recipe_items")
    fun getAllRecipeItems(): Flow<List<ServiceRecipeItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecipeItems(items: List<ServiceRecipeItemEntity>)

    @Query("DELETE FROM service_recipe_items WHERE serviceId = :serviceId")
    suspend fun deleteRecipeForService(serviceId: String)

    @Delete
    suspend fun deleteRecipeItem(item: ServiceRecipeItemEntity)

    @Query("DELETE FROM service_recipe_items")
    suspend fun deleteAll()

    @Query("SELECT * FROM service_recipe_items")
    suspend fun getAllRecipeItemsList(): List<ServiceRecipeItemEntity>

    @Query("SELECT * FROM service_recipe_items WHERE id = :id LIMIT 1")
    suspend fun getRecipeItemById(id: String): ServiceRecipeItemEntity?

    @Upsert
    suspend fun upsertRecipeItem(item: ServiceRecipeItemEntity)

    @Query("DELETE FROM service_recipe_items WHERE id = :id")
    suspend fun deleteRecipeItemById(id: String)

    @Query("SELECT * FROM service_recipe_items WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getRecipeItemsPageAfterId(lastId: String, limit: Int): List<ServiceRecipeItemEntity>
}

@Dao
interface SaleItemMaterialDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMaterials(materials: List<SaleItemMaterialEntity>)

    @Query("SELECT * FROM sale_item_materials WHERE saleId = :saleId")
    suspend fun getMaterialsForSale(saleId: String): List<SaleItemMaterialEntity>

    @Query("SELECT * FROM sale_item_materials ORDER BY id DESC")
    fun getAllConsumedMaterials(): Flow<List<SaleItemMaterialEntity>>

    @Query("SELECT * FROM sale_item_materials")
    suspend fun getAllMaterialsSync(): List<SaleItemMaterialEntity>

    @Query("SELECT * FROM sale_item_materials WHERE id = :id LIMIT 1")
    suspend fun getMaterialById(id: String): SaleItemMaterialEntity?

    @Query("DELETE FROM sale_item_materials WHERE saleId = :saleId")
    suspend fun deleteMaterialsForSale(saleId: String)

    @Query("DELETE FROM sale_item_materials")
    suspend fun deleteAll()

    @Query("SELECT * FROM sale_item_materials WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getMaterialsPageAfterId(lastId: String, limit: Int): List<SaleItemMaterialEntity>
}

@Dao
interface CustomerLedgerDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: CustomerLedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntries(entries: List<CustomerLedgerEntryEntity>)

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date ASC, id ASC")
    fun getLedgerForCustomer(customerId: String): Flow<List<CustomerLedgerEntryEntity>>

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date ASC, id ASC")
    suspend fun getLedgerForCustomerSync(customerId: String): List<CustomerLedgerEntryEntity>

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date DESC, id DESC LIMIT 1")
    suspend fun getLatestEntryForCustomer(customerId: String): CustomerLedgerEntryEntity?

    @Query("SELECT * FROM customer_ledger ORDER BY date DESC")
    fun getAllEntries(): Flow<List<CustomerLedgerEntryEntity>>

    @Query("SELECT * FROM customer_ledger ORDER BY date ASC, id ASC")
    suspend fun getAllEntriesSync(): List<CustomerLedgerEntryEntity>

    @Query("DELETE FROM customer_ledger WHERE customerId = :customerId")
    suspend fun deleteLedgerForCustomer(customerId: String)

    @Query("DELETE FROM customer_ledger")
    suspend fun deleteAll()

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun getLedgerForCustomerPaged(customerId: String, limit: Int, offset: Int): List<CustomerLedgerEntryEntity>

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date ASC, id ASC LIMIT :limit OFFSET :offset")
    suspend fun getLedgerForCustomerAscPaged(customerId: String, limit: Int, offset: Int): List<CustomerLedgerEntryEntity>

    @Query("SELECT * FROM customer_ledger WHERE customerId = :customerId ORDER BY date DESC, id DESC LIMIT :limit")
    fun getLedgerForCustomerRecentFlow(customerId: String, limit: Int): Flow<List<CustomerLedgerEntryEntity>>

    @Query("SELECT * FROM customer_ledger WHERE refNumber = :refNumber ORDER BY date ASC, id ASC")
    suspend fun getEntriesByRefNumber(refNumber: String): List<CustomerLedgerEntryEntity>

    @Query("SELECT DISTINCT refNumber FROM customer_ledger WHERE refNumber LIKE 'RCP-%'")
    suspend fun getPaymentReceiptRefNumbers(): List<String>

    @Query("""
        SELECT MAX(CAST(SUBSTR(refNumber, :substrStart) AS INTEGER))
        FROM customer_ledger
        WHERE refNumber >= :lowerBound
          AND refNumber < :upperBound
          AND LENGTH(SUBSTR(refNumber, :substrStart)) > 0
          AND SUBSTR(refNumber, :substrStart) NOT GLOB '*[^0-9]*'
          AND CAST(SUBSTR(refNumber, :substrStart) AS INTEGER) BETWEEN :minVal AND :maxVal
    """)
    suspend fun getMaxReceiptSeqInRange(
        lowerBound: String,
        upperBound: String,
        substrStart: Int,
        minVal: Long,
        maxVal: Long
    ): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM customer_ledger WHERE refNumber = :refNumber)")
    suspend fun receiptRefExists(refNumber: String): Boolean

    @Query("""
        SELECT
            cl.refNumber AS refNumber,
            MIN(cl.date) AS date,
            COALESCE(SUM(cl.credit), 0.0) AS totalAmount,
            COUNT(*) AS entriesCount,
            MIN(cl.notes) AS notes,
            CASE WHEN EXISTS (
                SELECT 1 FROM customer_ledger v
                WHERE v.customerId = :customerId
                  AND v.type = 'VOID'
                  AND v.refNumber = ('VOID-' || cl.refNumber)
            ) THEN 1 ELSE 0 END AS isVoided
        FROM customer_ledger cl
        WHERE cl.customerId = :customerId
          AND cl.type = 'PAYMENT'
          AND cl.refNumber LIKE 'RCP-%'
        GROUP BY cl.refNumber
        ORDER BY MIN(cl.date) DESC
        LIMIT :limit
    """)
    fun getCustomerReceiptsPaged(customerId: String, limit: Int): Flow<List<CustomerReceiptRow>>

    @Query("UPDATE customer_ledger SET runningBalance = :runningBalance WHERE id = :id")
    suspend fun updateRunningBalance(id: String, runningBalance: Double)

    @Query("SELECT * FROM customer_ledger WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getEntriesPageAfterId(lastId: String, limit: Int): List<CustomerLedgerEntryEntity>
}

@Dao
interface SupplierLedgerDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: SupplierLedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntries(entries: List<SupplierLedgerEntryEntity>)

    @Query("SELECT * FROM supplier_ledger WHERE supplierId = :supplierId ORDER BY date ASC, id ASC")
    fun getLedgerForSupplier(supplierId: String): Flow<List<SupplierLedgerEntryEntity>>

    @Query("SELECT * FROM supplier_ledger WHERE supplierId = :supplierId ORDER BY date ASC, id ASC")
    suspend fun getLedgerForSupplierSync(supplierId: String): List<SupplierLedgerEntryEntity>

    @Query("SELECT * FROM supplier_ledger WHERE supplierId = :supplierId ORDER BY date DESC, id DESC LIMIT 1")
    suspend fun getLatestEntryForSupplier(supplierId: String): SupplierLedgerEntryEntity?

    @Query("SELECT * FROM supplier_ledger ORDER BY date DESC")
    fun getAllEntries(): Flow<List<SupplierLedgerEntryEntity>>

    @Query("SELECT * FROM supplier_ledger ORDER BY date ASC, id ASC")
    suspend fun getAllEntriesSync(): List<SupplierLedgerEntryEntity>

    @Query("DELETE FROM supplier_ledger WHERE supplierId = :supplierId")
    suspend fun deleteLedgerForSupplier(supplierId: String)

    @Query("DELETE FROM supplier_ledger")
    suspend fun deleteAll()

    @Query("SELECT * FROM supplier_ledger WHERE refNumber = :refNumber ORDER BY date ASC, id ASC")
    suspend fun getEntriesByRefNumber(refNumber: String): List<SupplierLedgerEntryEntity>

    @Query("""
        SELECT MAX(CAST(SUBSTR(refNumber, :substrStart) AS INTEGER))
        FROM supplier_ledger
        WHERE refNumber >= :lowerBound
          AND refNumber < :upperBound
          AND LENGTH(SUBSTR(refNumber, :substrStart)) > 0
          AND SUBSTR(refNumber, :substrStart) NOT GLOB '*[^0-9]*'
          AND CAST(SUBSTR(refNumber, :substrStart) AS INTEGER) BETWEEN :minVal AND :maxVal
    """)
    suspend fun getMaxPaymentSeqInRange(
        lowerBound: String,
        upperBound: String,
        substrStart: Int,
        minVal: Long,
        maxVal: Long
    ): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM supplier_ledger WHERE refNumber = :refNumber)")
    suspend fun paymentRefExists(refNumber: String): Boolean

    @Query("""
        SELECT
            sl.refNumber AS refNumber,
            MIN(sl.date) AS date,
            COALESCE(SUM(sl.credit), 0.0) AS totalAmount,
            COUNT(*) AS entriesCount,
            MIN(sl.notes) AS notes,
            CASE WHEN EXISTS (
                SELECT 1 FROM supplier_ledger v
                WHERE v.supplierId = :supplierId
                  AND v.type = 'VOID'
                  AND v.refNumber = ('VOID-' || sl.refNumber)
            ) THEN 1 ELSE 0 END AS isVoided
        FROM supplier_ledger sl
        WHERE sl.supplierId = :supplierId
          AND sl.type = 'PAYMENT'
          AND (sl.refNumber LIKE 'PAY-SUPP-%' OR sl.refNumber = 'PAY-SUPP')
        GROUP BY sl.refNumber
        ORDER BY MIN(sl.date) DESC
        LIMIT :limit
    """)
    fun getSupplierPaymentsPaged(supplierId: String, limit: Int): Flow<List<SupplierPaymentRow>>

    @Query("UPDATE supplier_ledger SET runningBalance = :runningBalance WHERE id = :id")
    suspend fun updateRunningBalance(id: String, runningBalance: Double)

    @Query("SELECT * FROM supplier_ledger WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getEntriesPageAfterId(lastId: String, limit: Int): List<SupplierLedgerEntryEntity>
}

@Dao
interface ShipmentDao {
    @Query("SELECT * FROM order_shipments ORDER BY updatedAt DESC")
    fun getAllShipments(): Flow<List<ShipmentEntity>>

    @Query("SELECT * FROM order_shipments ORDER BY updatedAt DESC")
    suspend fun getAllShipmentsSync(): List<ShipmentEntity>

    @Query("SELECT * FROM order_shipments WHERE id = :id LIMIT 1")
    suspend fun getShipmentById(id: String): ShipmentEntity?

    @Query("SELECT * FROM order_shipments WHERE orderId = :orderId LIMIT 1")
    suspend fun getShipmentForOrder(orderId: String): ShipmentEntity?

    @Query("SELECT * FROM order_shipments WHERE orderId = :orderId LIMIT 1")
    fun getShipmentForOrderFlow(orderId: String): Flow<ShipmentEntity?>

    @Query("SELECT * FROM order_shipments WHERE orderId IN (:orderIds)")
    fun getShipmentsForOrderIds(orderIds: List<String>): Flow<List<ShipmentEntity>>

    @Query("SELECT DISTINCT TRIM(governorate) FROM order_shipments WHERE TRIM(governorate) != '' ORDER BY TRIM(governorate) ASC")
    fun getDistinctGovernorates(): Flow<List<String>>

    @Query("SELECT DISTINCT TRIM(shippingCompany) FROM order_shipments WHERE TRIM(shippingCompany) != '' ORDER BY TRIM(shippingCompany) ASC")
    fun getDistinctShippingCompanies(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShipment(shipment: ShipmentEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShipmentIgnore(shipment: ShipmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShipments(shipments: List<ShipmentEntity>)

    @Update
    suspend fun updateShipment(shipment: ShipmentEntity)

    @Query("UPDATE order_shipments SET printedCount = printedCount + 1, lastPrintedAt = :printedAt, updatedAt = :printedAt WHERE orderId = :orderId")
    suspend fun incrementPrintedCount(orderId: String, printedAt: Long)

    @Query("DELETE FROM order_shipments WHERE id = :id")
    suspend fun deleteShipmentById(id: String)

    @Query("DELETE FROM order_shipments WHERE orderId = :orderId")
    suspend fun deleteShipmentByOrderId(orderId: String)

    @Query("DELETE FROM order_shipments")
    suspend fun deleteAllShipments()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShipmentsIgnore(shipments: List<ShipmentEntity>): List<Long>

    @Query("SELECT * FROM order_shipments WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getShipmentsPageAfterId(lastId: String, limit: Int): List<ShipmentEntity>
}

@Dao
interface OrderItemMaterialDao {
    @Query("SELECT * FROM order_item_materials")
    fun getAllMaterials(): Flow<List<OrderItemMaterialEntity>>

    @Query("SELECT * FROM order_item_materials")
    suspend fun getAllMaterialsSync(): List<OrderItemMaterialEntity>

    @Query("SELECT * FROM order_item_materials WHERE id = :id LIMIT 1")
    suspend fun getMaterialById(id: String): OrderItemMaterialEntity?

    @Query("SELECT * FROM order_item_materials WHERE orderId = :orderId")
    suspend fun getMaterialsForOrder(orderId: String): List<OrderItemMaterialEntity>

    @Query("SELECT * FROM order_item_materials WHERE orderId = :orderId")
    fun getMaterialsForOrderFlow(orderId: String): Flow<List<OrderItemMaterialEntity>>

    @Query("SELECT * FROM order_item_materials WHERE orderItemId = :orderItemId")
    suspend fun getMaterialsForOrderItem(orderItemId: String): List<OrderItemMaterialEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMaterial(material: OrderItemMaterialEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMaterials(materials: List<OrderItemMaterialEntity>)

    @Query("DELETE FROM order_item_materials WHERE orderId = :orderId")
    suspend fun deleteMaterialsForOrder(orderId: String)

    @Query("DELETE FROM order_item_materials")
    suspend fun deleteAll()

    @Query("SELECT * FROM order_item_materials WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getMaterialsPageAfterId(lastId: String, limit: Int): List<OrderItemMaterialEntity>
}

@Dao
interface NoteDao {
    @Query(
        """
        SELECT * FROM notes
        WHERE (
            (:filter = 'ALL' AND deletedAt IS NULL AND isArchived = 0 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'PINNED' AND deletedAt IS NULL AND isArchived = 0 AND isPinned = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'CHECKLIST' AND deletedAt IS NULL AND isArchived = 0 AND isChecklist = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'ARCHIVED' AND deletedAt IS NULL AND isArchived = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'TRASH' AND deletedAt IS NOT NULL AND ownerUserId = :userId)
        )
        AND (
            :query = ''
            OR title LIKE '%' || :query || '%'
            OR content LIKE '%' || :query || '%'
            OR (isChecklist = 1 AND checklistJson LIKE '%' || :query || '%')
        )
        ORDER BY isPinned DESC, updatedAt DESC
        LIMIT :limit
        """
    )
    fun queryNotes(
        userId: String,
        filter: String,
        query: String,
        limit: Int = 100
    ): Flow<List<NoteEntity>>

    @Query(
        """
        SELECT * FROM notes
        WHERE (
            (:filter = 'ALL' AND deletedAt IS NULL AND isArchived = 0 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'PINNED' AND deletedAt IS NULL AND isArchived = 0 AND isPinned = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'CHECKLIST' AND deletedAt IS NULL AND isArchived = 0 AND isChecklist = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'ARCHIVED' AND deletedAt IS NULL AND isArchived = 1 AND (ownerUserId = :userId OR isShared = 1))
            OR (:filter = 'TRASH' AND deletedAt IS NOT NULL AND ownerUserId = :userId)
        )
        AND (
            :query = ''
            OR title LIKE '%' || :query || '%'
            OR content LIKE '%' || :query || '%'
            OR (isChecklist = 1 AND checklistJson LIKE '%' || :query || '%')
        )
        ORDER BY isPinned DESC, updatedAt DESC
        LIMIT :limit
        """
    )
    suspend fun queryNotesSync(
        userId: String,
        filter: String,
        query: String,
        limit: Int = 100
    ): List<NoteEntity>

    @Query(
        """
        SELECT COUNT(*) FROM notes
        WHERE deletedAt IS NULL
          AND isArchived = 0
          AND (ownerUserId = :userId OR isShared = 1)
          AND reminderAt IS NOT NULL
          AND reminderAt <= :now
        """
    )
    fun countDueReminders(userId: String, now: Long): Flow<Int>

    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: String): NoteEntity?

    @Query("SELECT * FROM notes ORDER BY updatedAt DESC")
    suspend fun getAllNotesSync(): List<NoteEntity>

    @Query("SELECT * FROM notes ORDER BY updatedAt DESC")
    suspend fun getAllNotesIncludingDeletedSync(): List<NoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNote(note: NoteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotes(notes: List<NoteEntity>)

    @Update
    suspend fun updateNote(note: NoteEntity)

    @Query("UPDATE notes SET deletedAt = :deletedAt, updatedAt = :updatedAt, reminderAt = NULL, isPinned = 0 WHERE id = :id")
    suspend fun softDeleteNote(id: String, deletedAt: Long, updatedAt: Long)

    @Query("UPDATE notes SET deletedAt = NULL, updatedAt = :updatedAt WHERE id = :id")
    suspend fun restoreNote(id: String, updatedAt: Long)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNotePermanently(id: String)

    @Query("DELETE FROM notes WHERE deletedAt IS NOT NULL AND deletedAt <= :cutoffMillis")
    suspend fun purgeExpiredTrash(cutoffMillis: Long): Int

    @Query("DELETE FROM notes")
    suspend fun deleteAll()

    @Upsert
    suspend fun upsertNote(note: NoteEntity)

    @Query("SELECT * FROM notes WHERE id > :lastId ORDER BY id ASC LIMIT :limit")
    suspend fun getNotesPageAfterId(lastId: String, limit: Int): List<NoteEntity>
}

@Dao
interface SyncDao {
    @Query("SELECT value FROM sync_state WHERE `key` = :key LIMIT 1")
    suspend fun getStateValue(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putState(entry: SyncStateEntity)

    @Query("DELETE FROM sync_state WHERE `key` = :key")
    suspend fun deleteStateKey(key: String)

    @Query("DELETE FROM sync_state WHERE `key` LIKE :prefix || '%'")
    suspend fun deleteStateByPrefix(prefix: String)

    @Query("SELECT * FROM sync_state WHERE `key` LIKE :prefix || '%'")
    suspend fun getStatesByPrefix(prefix: String): List<SyncStateEntity>

    suspend fun getStateLong(key: String, defaultValue: Long = 0L): Long =
        getStateValue(key)?.toLongOrNull() ?: defaultValue

    suspend fun putStateLong(key: String, value: Long) {
        putState(SyncStateEntity(key, value.toString()))
    }

    suspend fun setDeviceId(deviceId: String) {
        putState(SyncStateEntity(SyncStateEntity.KEY_DEVICE_ID, deviceId))
    }

    suspend fun setActiveUserId(userId: String?) {
        putState(SyncStateEntity(SyncStateEntity.KEY_ACTIVE_USER_ID, userId?.trim().orEmpty()))
    }

    suspend fun setApplyingRemote(applying: Boolean) {
        putState(SyncStateEntity(SyncStateEntity.KEY_APPLYING_REMOTE, if (applying) "1" else "0"))
    }

    @Query("SELECT * FROM sync_tombstones ORDER BY deletedAt ASC")
    suspend fun getAllTombstones(): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones WHERE entityType = :entityType AND entityId = :entityId LIMIT 1")
    suspend fun getTombstone(entityType: String, entityId: String): SyncTombstoneEntity?

    @Query("SELECT * FROM sync_tombstones WHERE entityType = :entityType ORDER BY deletedAt ASC")
    suspend fun getTombstonesForTable(entityType: String): List<SyncTombstoneEntity>

    @Query("SELECT COUNT(*) FROM sync_tombstones WHERE entityType = :entityType")
    suspend fun countTombstonesForTable(entityType: String): Int

    @Query("SELECT * FROM sync_tombstones WHERE deletedAt > :sinceMillis ORDER BY deletedAt ASC")
    suspend fun getTombstonesSince(sinceMillis: Long): List<SyncTombstoneEntity>

    @Query("SELECT COUNT(*) FROM sync_tombstones WHERE deletedAt > :sinceMillis")
    suspend fun countTombstonesSince(sinceMillis: Long): Int

    @Query("DELETE FROM sync_tombstones WHERE entityType = :entityType")
    suspend fun deleteTombstonesForTable(entityType: String)

    @Query("DELETE FROM sync_tombstones WHERE entityType = :entityType AND entityId IN (:entityIds)")
    suspend fun deleteTombstonesByIds(entityType: String, entityIds: List<String>)

    @Query("DELETE FROM sync_tombstones")
    suspend fun deleteAllTombstones()

    // --- Outbox ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOutboxEntry(entry: SyncOutboxEntity): Long

    @Query("SELECT * FROM sync_outbox WHERE uploaded = 0 ORDER BY seq ASC LIMIT :limit")
    suspend fun getPendingOutboxBatch(limit: Int): List<SyncOutboxEntity>

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE uploaded = 0")
    suspend fun countPendingOutbox(): Int

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE uploaded = 0")
    fun observePendingOutboxCount(): Flow<Int>

    @Query("SELECT MIN(createdAt) FROM sync_outbox WHERE uploaded = 0")
    suspend fun getOldestPendingOutboxTimestamp(): Long?

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE uploaded = 0 AND tableName = :tableName")
    suspend fun countPendingOutboxForTable(tableName: String): Int

    @Query("UPDATE sync_outbox SET uploaded = 1 WHERE seq <= :maxSeq AND uploaded = 0")
    suspend fun markOutboxUploadedUpTo(maxSeq: Long)

    @Query("DELETE FROM sync_outbox WHERE uploaded = 1 AND seq <= :maxSeq")
    suspend fun pruneUploadedOutboxUpTo(maxSeq: Long)

    @Query("DELETE FROM sync_outbox")
    suspend fun deleteAllOutbox()

    // --- Sync Events (VOID / ORDER_STATUS) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEventIgnore(event: SyncEventEntity)

    @Query("SELECT * FROM sync_events WHERE id = :id LIMIT 1")
    suspend fun getEventById(id: String): SyncEventEntity?

    @Query("SELECT * FROM sync_events ORDER BY createdAt ASC, id ASC")
    suspend fun getAllEvents(): List<SyncEventEntity>

    @Query("SELECT * FROM sync_events WHERE targetId = :targetId AND eventType = :eventType ORDER BY hlc ASC, createdAt ASC, id ASC")
    suspend fun getEventsForTarget(targetId: String, eventType: String): List<SyncEventEntity>

    @Query("SELECT * FROM sync_events WHERE eventType = :eventType")
    suspend fun getEventsByType(eventType: String): List<SyncEventEntity>

    @Query("DELETE FROM sync_events")
    suspend fun deleteAllEvents()

    // --- Sync Conflicts ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConflict(conflict: SyncConflictEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConflictIgnore(conflict: SyncConflictEntity): Long

    @Query("SELECT * FROM sync_conflicts WHERE id = :conflictId LIMIT 1")
    suspend fun getConflictById(conflictId: String): SyncConflictEntity?

    @Query("SELECT * FROM sync_conflicts WHERE resolved = 0 ORDER BY createdAt DESC")
    fun observeUnresolvedConflicts(): Flow<List<SyncConflictEntity>>

    @Query("SELECT * FROM sync_conflicts WHERE resolved = 0 ORDER BY createdAt DESC")
    suspend fun getUnresolvedConflicts(): List<SyncConflictEntity>

    @Query("SELECT * FROM sync_conflicts ORDER BY resolved ASC, createdAt DESC")
    fun observeAllConflicts(): Flow<List<SyncConflictEntity>>

    @Query("SELECT * FROM sync_conflicts ORDER BY createdAt DESC")
    suspend fun getAllConflicts(): List<SyncConflictEntity>

    @Query("UPDATE sync_conflicts SET resolved = 1 WHERE id = :conflictId")
    suspend fun resolveConflict(conflictId: String)

    @Query("DELETE FROM sync_conflicts WHERE id = :conflictId")
    suspend fun deleteConflict(conflictId: String)

    @Query("DELETE FROM sync_conflicts")
    suspend fun deleteAllConflicts()
}

data class DamagedBalanceRow(
    val productId: String,
    val rawBalance: Double,
    val damagedValueRaw: Double
)

data class DamagedWriteOffSummary(
    val totalLoss: Double,
    val entryCount: Int,
    val totalQty: Double
)

data class DamagedWriteOffByReasonRow(
    val reason: String,
    val entryCount: Int,
    val totalQty: Double,
    val totalLoss: Double
)

data class DamagedWriteOffByProductRow(
    val productId: String,
    val productName: String,
    val entryCount: Int,
    val totalQty: Double,
    val totalLoss: Double
)

@Dao
interface DamagedStockDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntryIgnore(entry: DamagedStockEntryEntity): Long

    @Query("SELECT * FROM damaged_stock_entries WHERE id = :id LIMIT 1")
    suspend fun getEntryById(id: String): DamagedStockEntryEntity?

    @Query("SELECT * FROM damaged_stock_entries ORDER BY createdAt DESC, id DESC")
    fun getAllEntriesFlow(): Flow<List<DamagedStockEntryEntity>>

    @Query("SELECT * FROM damaged_stock_entries ORDER BY createdAt ASC, id ASC")
    suspend fun getAllEntriesSync(): List<DamagedStockEntryEntity>

    @Query("SELECT * FROM damaged_stock_entries WHERE productId = :productId ORDER BY createdAt DESC, id DESC")
    fun getEntriesForProductFlow(productId: String): Flow<List<DamagedStockEntryEntity>>

    @Query("SELECT * FROM damaged_stock_entries WHERE productId = :productId ORDER BY createdAt ASC, id ASC")
    suspend fun getEntriesForProductSync(productId: String): List<DamagedStockEntryEntity>

    @Query("""
        SELECT COALESCE(SUM(
            CASE kind
                WHEN 'DAMAGE' THEN quantity
                WHEN 'RESTORE' THEN -quantity
                WHEN 'WRITE_OFF' THEN -quantity
                ELSE 0.0
            END
        ), 0.0)
        FROM damaged_stock_entries
        WHERE productId = :productId
    """)
    suspend fun getRawDamagedBalanceForProductSync(productId: String): Double

    @Query("""
        SELECT COALESCE(SUM(
            CASE kind
                WHEN 'DAMAGE' THEN quantity * unitCost
                WHEN 'RESTORE' THEN -quantity * unitCost
                WHEN 'WRITE_OFF' THEN -quantity * unitCost
                ELSE 0.0
            END
        ), 0.0)
        FROM damaged_stock_entries
        WHERE productId = :productId
    """)
    suspend fun getRawDamagedValueForProductSync(productId: String): Double

    @Query("""
        SELECT
            productId,
            COALESCE(SUM(
                CASE kind
                    WHEN 'DAMAGE' THEN quantity
                    WHEN 'RESTORE' THEN -quantity
                    WHEN 'WRITE_OFF' THEN -quantity
                    ELSE 0.0
                END
            ), 0.0) AS rawBalance,
            COALESCE(SUM(
                CASE kind
                    WHEN 'DAMAGE' THEN quantity * unitCost
                    WHEN 'RESTORE' THEN -quantity * unitCost
                    WHEN 'WRITE_OFF' THEN -quantity * unitCost
                    ELSE 0.0
                END
            ), 0.0) AS damagedValueRaw
        FROM damaged_stock_entries
        GROUP BY productId
    """)
    suspend fun getDamagedBalancesSync(): List<DamagedBalanceRow>

    @Query("""
        SELECT
            productId,
            COALESCE(SUM(
                CASE kind
                    WHEN 'DAMAGE' THEN quantity
                    WHEN 'RESTORE' THEN -quantity
                    WHEN 'WRITE_OFF' THEN -quantity
                    ELSE 0.0
                END
            ), 0.0) AS rawBalance,
            COALESCE(SUM(
                CASE kind
                    WHEN 'DAMAGE' THEN quantity * unitCost
                    WHEN 'RESTORE' THEN -quantity * unitCost
                    WHEN 'WRITE_OFF' THEN -quantity * unitCost
                    ELSE 0.0
                END
            ), 0.0) AS damagedValueRaw
        FROM damaged_stock_entries
        GROUP BY productId
    """)
    fun getDamagedBalancesFlow(): Flow<List<DamagedBalanceRow>>

    @Query("""
        SELECT
            COALESCE(SUM(quantity * unitCost), 0.0) AS totalLoss,
            COUNT(*) AS entryCount,
            COALESCE(SUM(quantity), 0.0) AS totalQty
        FROM damaged_stock_entries
        WHERE kind = 'WRITE_OFF' AND createdAt >= :startTime AND createdAt <= :endTime
    """)
    suspend fun getWriteOffSummaryBetweenSync(startTime: Long, endTime: Long): DamagedWriteOffSummary

    @Query("""
        SELECT
            COALESCE(SUM(quantity * unitCost), 0.0) AS totalLoss,
            COUNT(*) AS entryCount,
            COALESCE(SUM(quantity), 0.0) AS totalQty
        FROM damaged_stock_entries
        WHERE kind = 'WRITE_OFF' AND createdAt >= :startTime AND createdAt <= :endTime
    """)
    fun getWriteOffSummaryBetween(startTime: Long, endTime: Long): Flow<DamagedWriteOffSummary>

    @Query("""
        SELECT
            COALESCE(NULLIF(TRIM(reason), ''), 'OTHER') AS reason,
            COUNT(*) AS entryCount,
            COALESCE(SUM(quantity), 0.0) AS totalQty,
            COALESCE(SUM(quantity * unitCost), 0.0) AS totalLoss
        FROM damaged_stock_entries
        WHERE kind = 'WRITE_OFF' AND createdAt >= :startTime AND createdAt <= :endTime
        GROUP BY COALESCE(NULLIF(TRIM(reason), ''), 'OTHER')
        ORDER BY totalLoss DESC
    """)
    suspend fun getWriteOffSummaryByReasonSync(startTime: Long, endTime: Long): List<DamagedWriteOffByReasonRow>

    @Query("""
        SELECT
            productId,
            MIN(productName) AS productName,
            COUNT(*) AS entryCount,
            COALESCE(SUM(quantity), 0.0) AS totalQty,
            COALESCE(SUM(quantity * unitCost), 0.0) AS totalLoss
        FROM damaged_stock_entries
        WHERE kind = 'WRITE_OFF' AND createdAt >= :startTime AND createdAt <= :endTime
        GROUP BY productId
        ORDER BY totalLoss DESC
    """)
    suspend fun getWriteOffSummaryByProductSync(startTime: Long, endTime: Long): List<DamagedWriteOffByProductRow>

    @Query("""
        SELECT * FROM damaged_stock_entries
        WHERE createdAt >= :startTime AND createdAt <= :endTime
        ORDER BY createdAt DESC, id DESC
    """)
    suspend fun getEntriesBetweenSync(startTime: Long, endTime: Long): List<DamagedStockEntryEntity>

    @Query("DELETE FROM damaged_stock_entries")
    suspend fun deleteAllEntries()
}







