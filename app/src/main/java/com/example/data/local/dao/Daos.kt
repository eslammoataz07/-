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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProduct(product: ProductEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProducts(products: List<ProductEntity>)

    @Update
    suspend fun updateProduct(product: ProductEntity)

    @Query("UPDATE products SET currentStock = currentStock + :delta WHERE id = :productId")
    suspend fun adjustStock(productId: String, delta: Double)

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
}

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

    @Query("SELECT * FROM customers WHERE balance > 0 ORDER BY balance DESC")
    fun getCustomersWithDebt(): Flow<List<CustomerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomer(customer: CustomerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomers(customers: List<CustomerEntity>)

    @Update
    suspend fun updateCustomer(customer: CustomerEntity)

    @Query("UPDATE customers SET balance = COALESCE(balance, 0.0) + :delta WHERE id = :customerId")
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
}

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplier(supplier: SupplierEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSuppliers(suppliers: List<SupplierEntity>)

    @Update
    suspend fun updateSupplier(supplier: SupplierEntity)

    @Query("UPDATE suppliers SET balance = balance + :delta WHERE id = :supplierId")
    suspend fun updateSupplierBalance(supplierId: String, delta: Double)

    @Delete
    suspend fun deleteSupplier(supplier: SupplierEntity)

    @Query("SELECT COUNT(*) FROM purchases WHERE supplierId = :supplierId")
    suspend fun getPurchaseCountForSupplier(supplierId: String): Int

    @Query("SELECT COUNT(*) FROM returns WHERE entityId = :supplierId")
    suspend fun getReturnCountForSupplier(supplierId: String): Int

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
}

@Dao
interface SaleDao {
    @Query("SELECT * FROM sales ORDER BY createdAt DESC")
    fun getAllSales(): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales ORDER BY createdAt DESC LIMIT :limit")
    fun getRecentSales(limit: Int = 4): Flow<List<SaleEntity>>

    @Query("SELECT COUNT(*) FROM sales")
    fun getTotalSalesCountFlow(): Flow<Int>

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

    @Query("SELECT COUNT(*) FROM sales WHERE userId = :userId")
    suspend fun getSalesCountByUser(userId: String): Int

    @Query("DELETE FROM sales")
    suspend fun deleteAllSales()

    @Query("SELECT * FROM sale_items")
    suspend fun getAllSaleItemsSync(): List<SaleItemEntity>

    @Query("DELETE FROM sale_items")
    suspend fun deleteAllSaleItems()
}

@Dao
interface PurchaseDao {
    @Query("SELECT * FROM purchases ORDER BY createdAt DESC")
    fun getAllPurchases(): Flow<List<PurchaseEntity>>

    @Query("SELECT COUNT(*) FROM purchases")
    fun getTotalPurchasesCountFlow(): Flow<Int>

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchase(purchase: PurchaseEntity): Long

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
}

@Dao
interface ReturnDao {
    @Query("SELECT * FROM returns ORDER BY createdAt DESC")
    fun getAllReturns(): Flow<List<ReturnEntity>>

    @Query("""
        SELECT returns.* FROM returns
        LEFT JOIN customers ON returns.entityId = customers.id
        WHERE (:query = ''
            OR CAST(returns.returnNumber AS TEXT) LIKE '%' || :query || '%'
            OR CAST(returns.originalInvoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND (returns.returnNumber = :parsedNumber OR returns.originalInvoiceNumber = :parsedNumber))
            OR returns.entityName LIKE '%' || :query || '%'
            OR returns.reason LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%')
        ORDER BY returns.createdAt DESC
        LIMIT :limit
    """)
    fun getReturnsHistoryPaged(query: String, limit: Int, parsedNumber: Long? = null): Flow<List<ReturnEntity>>

    @Query("""
        SELECT COUNT(*) FROM returns
        LEFT JOIN customers ON returns.entityId = customers.id
        WHERE (:query = ''
            OR CAST(returns.returnNumber AS TEXT) LIKE '%' || :query || '%'
            OR CAST(returns.originalInvoiceNumber AS TEXT) LIKE '%' || :query || '%'
            OR (:parsedNumber IS NOT NULL AND (returns.returnNumber = :parsedNumber OR returns.originalInvoiceNumber = :parsedNumber))
            OR returns.entityName LIKE '%' || :query || '%'
            OR returns.reason LIKE '%' || :query || '%'
            OR COALESCE(customers.phone, '') LIKE '%' || :query || '%')
    """)
    fun getReturnsHistoryMatchingCount(query: String, parsedNumber: Long? = null): Flow<Int>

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

    @Query("SELECT COALESCE(SUM(quantity), 0.0) FROM return_items WHERE saleItemId = :saleItemId")
    suspend fun getTotalReturnedQtyForSaleItem(saleItemId: String): Double

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReturnItems(items: List<ReturnItemEntity>)

    @Query("DELETE FROM returns")
    suspend fun deleteAllReturns()

    @Query("DELETE FROM return_items")
    suspend fun deleteAllReturnItems()
}

data class TransactionTypeTotal(
    val type: String,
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

    @Query("UPDATE accounts SET balance = balance + :delta WHERE id = :accountId")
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

    @Query("SELECT * FROM financial_transactions WHERE accountId = :accountId OR targetAccountId = :accountId ORDER BY date DESC")
    fun getTransactionsForAccount(accountId: String): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM financial_transactions WHERE type = :type AND referenceId = :referenceId ORDER BY date DESC LIMIT 1")
    suspend fun getTransactionByReference(type: String, referenceId: String): FinancialTransactionEntity?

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
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expenses ORDER BY date DESC")
    fun getAllExpenses(): Flow<List<ExpenseEntity>>

    @Query("SELECT COUNT(*) FROM expenses")
    fun getTotalExpensesCountFlow(): Flow<Int>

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

    @Delete
    suspend fun deleteExpense(expense: ExpenseEntity)

    @Query("DELETE FROM expenses")
    suspend fun deleteAllExpenses()
}

@Dao
interface IncomeDao {
    @Query("SELECT * FROM incomes ORDER BY date DESC")
    fun getAllIncomes(): Flow<List<IncomeEntity>>

    @Query("SELECT COUNT(*) FROM incomes")
    fun getTotalIncomesCountFlow(): Flow<Int>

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

    @Delete
    suspend fun deleteIncome(income: IncomeEntity)

    @Query("DELETE FROM incomes")
    suspend fun deleteAllIncomes()
}

@Dao
interface StockMovementDao {
    @Query("SELECT * FROM stock_movements ORDER BY date DESC")
    fun getAllMovements(): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE productId = :productId ORDER BY date DESC")
    fun getMovementsForProduct(productId: String): Flow<List<StockMovementEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovement(movement: StockMovementEntity)

    @Query("DELETE FROM stock_movements")
    suspend fun deleteAllStockMovements()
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

    @Query("DELETE FROM inventory_counts")
    suspend fun deleteAllInventoryCounts()

    @Query("DELETE FROM inventory_count_items")
    suspend fun deleteAllInventoryCountItems()
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT 500")
    fun getAllLogs(): Flow<List<AuditLogEntity>>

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

    @Query("SELECT * FROM orders WHERE status = :status ORDER BY createdAt DESC")
    fun getOrdersByStatus(status: String): Flow<List<OrderEntity>>

    @Query("SELECT * FROM orders WHERE id = :id LIMIT 1")
    suspend fun getOrderById(id: String): OrderEntity?

    @Query("SELECT MAX(orderNumber) FROM orders")
    suspend fun getMaxOrderNumber(): Long?

    @Query("SELECT MAX(orderNumber) FROM orders WHERE orderNumber BETWEEN :minVal AND :maxVal")
    suspend fun getMaxOrderNumberInRange(minVal: Long, maxVal: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrder(order: OrderEntity): Long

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrderItems(items: List<OrderItemEntity>)

    @Query("SELECT COUNT(*) FROM orders WHERE status IN ('NEW', 'PREPARING')")
    fun getPendingOrdersCount(): Flow<Int?>

    @Query("DELETE FROM orders")
    suspend fun deleteAllOrders()

    @Query("DELETE FROM order_items")
    suspend fun deleteAllOrderItems()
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

    @Query("DELETE FROM sale_item_materials WHERE saleId = :saleId")
    suspend fun deleteMaterialsForSale(saleId: String)

    @Query("DELETE FROM sale_item_materials")
    suspend fun deleteAll()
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
}

@Dao
interface OrderItemMaterialDao {
    @Query("SELECT * FROM order_item_materials")
    fun getAllMaterials(): Flow<List<OrderItemMaterialEntity>>

    @Query("SELECT * FROM order_item_materials")
    suspend fun getAllMaterialsSync(): List<OrderItemMaterialEntity>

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

    suspend fun getStateLong(key: String, defaultValue: Long = 0L): Long =
        getStateValue(key)?.toLongOrNull() ?: defaultValue

    suspend fun putStateLong(key: String, value: Long) {
        putState(SyncStateEntity(key, value.toString()))
    }

    suspend fun setDeviceId(deviceId: String) {
        putState(SyncStateEntity(SyncStateEntity.KEY_DEVICE_ID, deviceId))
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

    @Query("SELECT * FROM sync_conflicts ORDER BY createdAt DESC")
    suspend fun getAllConflicts(): List<SyncConflictEntity>

    @Query("UPDATE sync_conflicts SET resolved = 1 WHERE id = :conflictId")
    suspend fun resolveConflict(conflictId: String)

    @Query("DELETE FROM sync_conflicts WHERE id = :conflictId")
    suspend fun deleteConflict(conflictId: String)

    @Query("DELETE FROM sync_conflicts")
    suspend fun deleteAllConflicts()
}






