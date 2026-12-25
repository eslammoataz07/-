package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.DamagedStockEntryEntity
import com.example.data.model.DamagedStockKind
import com.example.data.model.DamagedStockReason
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.StockMovementEntity
import com.example.data.model.StockMovementType
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.util.UnitPolicy
import com.example.util.round2
import java.util.UUID

/**
 * Aggregated open damaged stock balance for a single product.
 * Derived strictly from append-only `damaged_stock_entries`.
 */
data class DamagedProductSummary(
    val productId: String,
    val damagedQty: Double,
    val valueAtCost: Double,
    val avgUnitCost: Double
) {
    companion object {
        fun fromRaw(productId: String, rawQty: Double, rawValue: Double, fallbackUnitCost: Double): DamagedProductSummary {
            val qty = UnitPolicy.roundQty(rawQty).let { if (it <= 1e-6) 0.0 else it }
            val value = if (qty <= 0.0) 0.0 else round2(rawValue.coerceAtLeast(0.0))
            val avgCost = if (qty > 0.0) {
                if (value > 0.0) round2(value / qty) else round2(fallbackUnitCost.coerceAtLeast(0.0))
            } else {
                0.0
            }
            return DamagedProductSummary(
                productId = productId,
                damagedQty = qty,
                valueAtCost = value,
                avgUnitCost = avgCost
            )
        }
    }
}

/**
 * Transactional, idempotent delegate for the append-only Damaged Stock Ledger («رصيد التالف»).
 *
 * Security & Accounting invariants:
 * - Gated by [Permissions.INVENTORY_ADJUST] via [StoreRepository.requireAuthorizedActor].
 * - `ItemType.SERVICE` items are rejected (non-stock items).
 * - `ProductEntity.currentStock` stays strictly equal to `SUM(stock_movements.quantityChange)`.
 * - Moving stock to damaged writes `StockMovementType.DAMAGE` (`-qty`); restoring writes
 *   `StockMovementType.DAMAGE_RESTORE` (`+qty`).
 * - Writing off damaged stock (`WRITE_OFF`) records loss = `qty * unitCost` with NO stock movement
 *   (already deducted when moved to damaged) and NO cash transaction.
 * - All operations are idempotent by caller-supplied entry UUID.
 */
internal class StoreDamagedStockDelegate(
    private val db: AppDatabase,
    private val repo: StoreRepository
) {
    suspend fun markStockDamaged(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        currentUser: UserEntity?,
        entryId: String = UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.INVENTORY_ADJUST,
            "تحويل مخزون إلى تالف"
        )
        val existing = db.damagedStockDao().getEntryById(entryId)
        if (existing != null) return@withTransaction existing

        val qty = UnitPolicy.roundQty(quantity)
        require(qty.isFinite() && qty > 0.0) { "الكمية يجب أن تكون أكبر من صفر" }

        val product = db.productDao().getProductById(productId)
            ?: throw IllegalArgumentException("الصنف غير موجود")
        require(product.itemType != ItemType.SERVICE.name) { "لا يمكن تحويل خدمة إلى رصيد تالف" }

        val settings = db.storeSettingsDao().getSettings()
        val allowNegative = settings?.allowNegativeStock == true
        if (!allowNegative && product.currentStock + 1e-6 < qty) {
            throw IllegalStateException(
                "الرصيد القابل للبيع (${UnitPolicy.formatQty(product.currentStock)}) غير كافٍ لتحويل (${UnitPolicy.formatQty(qty)}) إلى تالف"
            )
        }

        val now = System.currentTimeMillis()
        val normalizedReason = DamagedStockReason.fromString(reason).name
        val unitCost = round2(product.buyPrice.coerceAtLeast(0.0))
        val newStock = UnitPolicy.roundQty(product.currentStock - qty)
        val resolvedDeviceId = deviceId.ifBlank { db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID) ?: "" }

        val entry = DamagedStockEntryEntity(
            id = entryId,
            productId = product.id,
            productName = product.name,
            kind = DamagedStockKind.DAMAGE.name,
            quantity = qty,
            unitCost = unitCost,
            reason = normalizedReason,
            notes = notes.trim(),
            sourceEntryId = null,
            createdAt = now,
            createdBy = actor.fullName.ifBlank { actor.username },
            deviceId = resolvedDeviceId
        )
        db.damagedStockDao().insertEntryIgnore(entry)

        db.productDao().updateProduct(product.copy(currentStock = newStock))
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                productId = product.id,
                productName = product.name,
                type = StockMovementType.DAMAGE.name,
                quantityChange = -qty,
                remainingStockAfter = newStock,
                referenceId = entry.id,
                referenceNumber = "DMG-${entry.id.take(6).uppercase()}",
                notes = "تحويل إلى تالف (${DamagedStockReason.fromString(normalizedReason).labelAr})" +
                    if (notes.isNotBlank()) " — ${notes.trim()}" else "",
                userId = actor.id,
                date = now
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName.ifBlank { actor.username },
                action = "تحويل مخزون إلى تالف",
                details = "${product.name}: كمية ${UnitPolicy.formatQty(qty)} | السبب: ${DamagedStockReason.fromString(normalizedReason).labelAr} | تكلفة الوحدة: $unitCost",
                timestamp = now
            )
        )
        entry
    }

    suspend fun restoreDamagedStock(
        productId: String,
        quantity: Double,
        notes: String = "",
        sourceEntryId: String? = null,
        currentUser: UserEntity?,
        entryId: String = UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.INVENTORY_ADJUST,
            "إعادة تالف إلى المخزون"
        )
        val existing = db.damagedStockDao().getEntryById(entryId)
        if (existing != null) return@withTransaction existing

        val qty = UnitPolicy.roundQty(quantity)
        require(qty.isFinite() && qty > 0.0) { "الكمية يجب أن تكون أكبر من صفر" }

        val product = db.productDao().getProductById(productId)
            ?: throw IllegalArgumentException("الصنف غير موجود")
        require(product.itemType != ItemType.SERVICE.name) { "لا يمكن استعادة خدمة من رصيد التالف" }

        val rawBal = db.damagedStockDao().getRawDamagedBalanceForProductSync(productId)
        val availableDamaged = UnitPolicy.roundQty(rawBal.coerceAtLeast(0.0))
        if (qty > availableDamaged + 1e-6) {
            throw IllegalStateException(
                "رصيد التالف المتاح (${UnitPolicy.formatQty(availableDamaged)}) أقل من الكمية المطلوب إعادتها (${UnitPolicy.formatQty(qty)})"
            )
        }

        val source = sourceEntryId?.let { db.damagedStockDao().getEntryById(it) }
        val rawVal = db.damagedStockDao().getRawDamagedValueForProductSync(productId)
        val avgCost = if (availableDamaged > 0.0 && rawVal > 0.0) round2(rawVal / availableDamaged) else round2(product.buyPrice.coerceAtLeast(0.0))
        val unitCost = round2((source?.unitCost ?: avgCost).coerceAtLeast(0.0))
        val now = System.currentTimeMillis()
        val newStock = UnitPolicy.roundQty(product.currentStock + qty)
        val resolvedDeviceId = deviceId.ifBlank { db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID) ?: "" }

        val entry = DamagedStockEntryEntity(
            id = entryId,
            productId = product.id,
            productName = product.name,
            kind = DamagedStockKind.RESTORE.name,
            quantity = qty,
            unitCost = unitCost,
            reason = source?.reason ?: DamagedStockReason.OTHER.name,
            notes = notes.trim(),
            sourceEntryId = source?.id,
            createdAt = now,
            createdBy = actor.fullName.ifBlank { actor.username },
            deviceId = resolvedDeviceId
        )
        db.damagedStockDao().insertEntryIgnore(entry)

        db.productDao().updateProduct(product.copy(currentStock = newStock))
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                productId = product.id,
                productName = product.name,
                type = StockMovementType.DAMAGE_RESTORE.name,
                quantityChange = qty,
                remainingStockAfter = newStock,
                referenceId = entry.id,
                referenceNumber = "RST-${entry.id.take(6).uppercase()}",
                notes = "إعادة من التالف إلى المخزون" + if (notes.isNotBlank()) " — ${notes.trim()}" else "",
                userId = actor.id,
                date = now
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName.ifBlank { actor.username },
                action = "إعادة تالف إلى المخزون",
                details = "${product.name}: كمية ${UnitPolicy.formatQty(qty)} | تكلفة الوحدة: $unitCost",
                timestamp = now
            )
        )
        entry
    }

    suspend fun writeOffDamagedStock(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        sourceEntryId: String? = null,
        currentUser: UserEntity?,
        entryId: String = UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.INVENTORY_WRITE_OFF,
            "إعدام رصيد تالف"
        )
        val existing = db.damagedStockDao().getEntryById(entryId)
        if (existing != null) return@withTransaction existing

        val qty = UnitPolicy.roundQty(quantity)
        require(qty.isFinite() && qty > 0.0) { "الكمية يجب أن تكون أكبر من صفر" }

        val product = db.productDao().getProductById(productId)
            ?: throw IllegalArgumentException("الصنف غير موجود")
        require(product.itemType != ItemType.SERVICE.name) { "لا يمكن إعدام خدمة" }

        val rawBal = db.damagedStockDao().getRawDamagedBalanceForProductSync(productId)
        val availableDamaged = UnitPolicy.roundQty(rawBal.coerceAtLeast(0.0))
        if (qty > availableDamaged + 1e-6) {
            throw IllegalStateException(
                "رصيد التالف المتاح (${UnitPolicy.formatQty(availableDamaged)}) أقل من الكمية المطلوب إعدامها (${UnitPolicy.formatQty(qty)})"
            )
        }

        val source = sourceEntryId?.let { db.damagedStockDao().getEntryById(it) }
        val rawVal = db.damagedStockDao().getRawDamagedValueForProductSync(productId)
        val avgCost = if (availableDamaged > 0.0 && rawVal > 0.0) round2(rawVal / availableDamaged) else round2(product.buyPrice.coerceAtLeast(0.0))
        val unitCost = round2((source?.unitCost ?: avgCost).coerceAtLeast(0.0))
        val loss = round2(qty * unitCost)
        val normalizedReason = DamagedStockReason.fromString(reason.ifBlank { source?.reason ?: "" }).name
        val now = System.currentTimeMillis()
        val resolvedDeviceId = deviceId.ifBlank { db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID) ?: "" }

        val entry = DamagedStockEntryEntity(
            id = entryId,
            productId = product.id,
            productName = product.name,
            kind = DamagedStockKind.WRITE_OFF.name,
            quantity = qty,
            unitCost = unitCost,
            reason = normalizedReason,
            notes = notes.trim(),
            sourceEntryId = source?.id,
            createdAt = now,
            createdBy = actor.fullName.ifBlank { actor.username },
            deviceId = resolvedDeviceId
        )
        db.damagedStockDao().insertEntryIgnore(entry)

        // No stock_movement (already deducted at DAMAGE) and NO financial_transaction (non-cash loss)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName.ifBlank { actor.username },
                action = "إعدام رصيد تالف",
                details = "${product.name}: كمية ${UnitPolicy.formatQty(qty)} | السبب: ${DamagedStockReason.fromString(normalizedReason).labelAr} | خسارة الهالك: $loss (بدون أثر نقدي)",
                timestamp = now
            )
        )
        entry
    }

    suspend fun writeOffDirectly(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        currentUser: UserEntity?,
        damageEntryId: String = UUID.randomUUID().toString(),
        writeOffEntryId: String = UUID.randomUUID().toString(),
        deviceId: String = ""
    ): Pair<DamagedStockEntryEntity, DamagedStockEntryEntity> = db.withTransaction {
        repo.requireAuthorizedActor(
            currentUser,
            Permissions.INVENTORY_WRITE_OFF,
            "الإعدام المباشر للمخزون (هالك)"
        )
        val dmg = markStockDamaged(
            productId = productId,
            quantity = quantity,
            reason = reason,
            notes = notes,
            currentUser = currentUser,
            entryId = damageEntryId,
            deviceId = deviceId
        )
        val wo = writeOffDamagedStock(
            productId = productId,
            quantity = quantity,
            reason = reason,
            notes = notes,
            sourceEntryId = dmg.id,
            currentUser = currentUser,
            entryId = writeOffEntryId,
            deviceId = deviceId
        )
        dmg to wo
    }
}
