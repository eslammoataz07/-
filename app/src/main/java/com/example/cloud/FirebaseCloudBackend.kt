package com.example.cloud

import android.content.Context
import com.example.R
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * التنفيذ الحقيقي لـ [CloudBackend] باستخدام Cloud Firestore تحت مسار `stores/{uid}/...`.
 * يعتمد بالكامل على [identityProvider] للحصول على `uid` فقط (دون أي ارتباط بـ Google Sign-In أو Credential Manager).
 * يقرأ معرّف قاعدة البيانات من المورد `matgari_firestore_database_id` في strings.xml.
 * لا يرفع أو ينقل أي بيانات تجارية في المرحلة 1.
 */
class FirebaseCloudBackend(
    private val appContext: Context,
    override val identityProvider: CloudIdentityProvider = GoogleIdentityProvider(appContext)
) : CloudBackend {

    /**
     * قراءة اسم قاعدة بيانات Firestore المخصصة لمتجري من strings.xml.
     * عند مشاركة مشروع Firebase مع تطبيق آخر (مثل «يومي») يُضبط إلى اسم منفصل (مثل matgari)
     * حتى لا تتعارض أو تُستبدل قواعد أمان التطبيق الآخر.
     */
    override fun firestoreDatabaseId(): String {
        return try {
            appContext.getString(R.string.matgari_firestore_database_id)
                .trim()
                .ifBlank { DEFAULT_DATABASE_ID }
        } catch (_: Throwable) {
            DEFAULT_DATABASE_ID
        }
    }

    private fun firestore(): FirebaseFirestore {
        val dbId = firestoreDatabaseId()
        return if (dbId == DEFAULT_DATABASE_ID) {
            FirebaseFirestore.getInstance()
        } else {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), dbId)
        }
    }

    private fun storeMetaRef(db: FirebaseFirestore, storeId: String) =
        db.collection("stores").document(storeId).collection("meta").document("store")

    private fun devicesCollection(db: FirebaseFirestore, storeId: String) =
        db.collection("stores").document(storeId).collection("devices")

    override suspend fun getStoreMeta(storeId: String): Result<CloudStoreMeta?> =
        withContext(Dispatchers.IO) {
            if (!isConfigured()) {
                return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            val uid = currentUid()
                ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
            if (uid != storeId) {
                return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
            }
            try {
                val doc = storeMetaRef(firestore(), storeId).get().awaitTask()
                if (!doc.exists()) return@withContext Result.success(null)
                Result.success(doc.toCloudStoreMeta(storeId))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun createStoreAsPrimary(
        storeName: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        val storeId = currentUid()
            ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        val cleanName = storeName.trim().ifBlank { "متجري" }.take(120)
        val cleanDeviceName = deviceName.trim().ifBlank { "جهاز Android" }.take(120)
        val cleanVersion = appVersion.trim().take(40)

        try {
            val db = firestore()
            val metaRef = storeMetaRef(db, storeId)
            val existing = metaRef.get().awaitTask()
            if (existing.exists()) {
                return@withContext Result.failure(IllegalStateException("STORE_ALREADY_EXISTS"))
            }

            val deviceRef = devicesCollection(db, storeId).document(deviceId)
            val now = System.currentTimeMillis()
            val batch = db.batch()
            batch.set(
                metaRef,
                mapOf(
                    "name" to cleanName,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "schemaVersion" to 1,
                    "primaryDeviceId" to deviceId,
                    "primaryDeviceName" to cleanDeviceName,
                    "requiresAppLock" to true
                )
            )
            batch.set(
                deviceRef,
                mapOf(
                    "name" to cleanDeviceName,
                    "role" to CloudDeviceRole.PRIMARY.name,
                    "active" to true,
                    "appVersion" to cleanVersion,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "lastSeenAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().awaitTask()

            val createdMeta = metaRef.get().awaitTask()
            Result.success(
                if (createdMeta.exists()) createdMeta.toCloudStoreMeta(storeId)
                else CloudStoreMeta(
                    storeId = storeId,
                    name = cleanName,
                    createdAt = now,
                    schemaVersion = 1,
                    primaryDeviceId = deviceId,
                    primaryDeviceName = cleanDeviceName,
                    requiresAppLock = true
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun joinStoreAsSecondary(
        storeId: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudDevice> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        val uid = currentUid()
            ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (uid != storeId) {
            return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        }

        val cleanDeviceName = deviceName.trim().ifBlank { "جهاز Android" }.take(120)
        val cleanVersion = appVersion.trim().take(40)

        try {
            val db = firestore()
            val metaSnap = storeMetaRef(db, storeId).get().awaitTask()
            if (!metaSnap.exists()) {
                return@withContext Result.failure(IllegalStateException("المتجر السحابي غير موجود"))
            }

            val devRef = devicesCollection(db, storeId).document(deviceId)
            val existing = devRef.get().awaitTask()
            val now = System.currentTimeMillis()
            if (existing.exists()) {
                val active = existing.getBoolean("active") ?: true
                if (!active) {
                    return@withContext Result.failure(IllegalStateException("DEVICE_DISABLED"))
                }
                devRef.update(
                    mapOf(
                        "name" to cleanDeviceName,
                        "appVersion" to cleanVersion,
                        "lastSeenAt" to FieldValue.serverTimestamp()
                    )
                ).awaitTask()
                val updated = devRef.get().awaitTask()
                return@withContext Result.success(updated.toCloudDevice())
            }

            devRef.set(
                mapOf(
                    "name" to cleanDeviceName,
                    "role" to CloudDeviceRole.SECONDARY.name,
                    "active" to true,
                    "appVersion" to cleanVersion,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "lastSeenAt" to FieldValue.serverTimestamp()
                )
            ).awaitTask()

            val created = devRef.get().awaitTask()
            Result.success(
                if (created.exists()) created.toCloudDevice()
                else CloudDevice(
                    deviceId = deviceId,
                    name = cleanDeviceName,
                    role = CloudDeviceRole.SECONDARY,
                    active = true,
                    appVersion = cleanVersion,
                    createdAt = now,
                    lastSeenAt = now
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun listDevices(storeId: String): Result<List<CloudDevice>> =
        withContext(Dispatchers.IO) {
            if (!isConfigured()) {
                return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            val uid = currentUid()
                ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
            if (uid != storeId) {
                return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
            }
            try {
                val snap = devicesCollection(firestore(), storeId).get().awaitTask()
                val devices = snap.documents.map { it.toCloudDevice() }
                    .sortedWith(
                        compareByDescending<CloudDevice> { it.role == CloudDeviceRole.PRIMARY }
                            .thenByDescending { it.active }
                            .thenByDescending { it.lastSeenAt }
                    )
                Result.success(devices)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun updateDeviceLastSeen(
        storeId: String,
        deviceId: String,
        nowMillis: Long
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        val uid = currentUid()
            ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (uid != storeId) {
            return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        }
        try {
            val devRef = devicesCollection(firestore(), storeId).document(deviceId)
            val snap = devRef.get().awaitTask()
            if (!snap.exists()) return@withContext Result.success(Unit)
            if (snap.getBoolean("active") == false) {
                return@withContext Result.failure(IllegalStateException("DEVICE_DISABLED"))
            }
            devRef.update("lastSeenAt", FieldValue.serverTimestamp()).awaitTask()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun setDeviceActive(
        storeId: String,
        deviceId: String,
        active: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        val uid = currentUid()
            ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (uid != storeId) {
            return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        }
        try {
            devicesCollection(firestore(), storeId).document(deviceId)
                .update("active", active)
                .awaitTask()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun transferPrimaryRole(
        storeId: String,
        newPrimaryDeviceId: String,
        newPrimaryDeviceName: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        val uid = currentUid()
            ?: return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (uid != storeId) {
            return@withContext Result.failure(IllegalStateException("PERMISSION_DENIED"))
        }

        try {
            val db = firestore()
            val metaRef = storeMetaRef(db, storeId)
            val metaSnap = metaRef.get().awaitTask()
            if (!metaSnap.exists()) {
                return@withContext Result.failure(IllegalStateException("المتجر السحابي غير موجود"))
            }
            val oldPrimaryId = metaSnap.getString("primaryDeviceId").orEmpty()
            val targetRef = devicesCollection(db, storeId).document(newPrimaryDeviceId)
            val targetSnap = targetRef.get().awaitTask()
            if (!targetSnap.exists()) {
                return@withContext Result.failure(IllegalArgumentException("الجهاز المستهدف غير موجود"))
            }
            if (targetSnap.getBoolean("active") == false) {
                return@withContext Result.failure(IllegalStateException("DEVICE_DISABLED"))
            }

            val cleanTargetName = newPrimaryDeviceName.trim()
                .ifBlank { targetSnap.getString("name").orEmpty().ifBlank { "جهاز Android" } }
                .take(120)

            val batch = db.batch()
            if (oldPrimaryId.isNotBlank() && oldPrimaryId != newPrimaryDeviceId) {
                val oldPrimaryRef = devicesCollection(db, storeId).document(oldPrimaryId)
                if (oldPrimaryRef.get().awaitTask().exists()) {
                    batch.update(oldPrimaryRef, "role", CloudDeviceRole.SECONDARY.name)
                }
            }
            batch.update(
                targetRef,
                mapOf(
                    "role" to CloudDeviceRole.PRIMARY.name,
                    "active" to true,
                    "lastSeenAt" to FieldValue.serverTimestamp()
                )
            )
            batch.update(
                metaRef,
                mapOf(
                    "primaryDeviceId" to newPrimaryDeviceId,
                    "primaryDeviceName" to cleanTargetName
                )
            )
            batch.commit().awaitTask()

            val updatedMeta = metaRef.get().awaitTask()
            Result.success(updatedMeta.toCloudStoreMeta(storeId))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun DocumentSnapshot.toCloudStoreMeta(storeId: String): CloudStoreMeta {
        val createdAtMillis = getTimestamp("createdAt")?.toDate()?.time
            ?: getLong("createdAt")
            ?: 0L
        return CloudStoreMeta(
            storeId = storeId,
            name = getString("name").orEmpty().ifBlank { "متجري" },
            createdAt = createdAtMillis,
            schemaVersion = (getLong("schemaVersion") ?: 1L).toInt(),
            primaryDeviceId = getString("primaryDeviceId").orEmpty(),
            primaryDeviceName = getString("primaryDeviceName").orEmpty(),
            requiresAppLock = getBoolean("requiresAppLock") ?: true,
            bootstrapCompleted = getBoolean("bootstrapCompleted") ?: false
        )
    }

    private fun DocumentSnapshot.toCloudDevice(): CloudDevice {
        val createdAtMillis = getTimestamp("createdAt")?.toDate()?.time
            ?: getLong("createdAt")
            ?: 0L
        val lastSeenMillis = getTimestamp("lastSeenAt")?.toDate()?.time
            ?: getLong("lastSeenAt")
            ?: 0L
        return CloudDevice(
            deviceId = id,
            name = getString("name").orEmpty().ifBlank { "جهاز Android" },
            role = CloudDeviceRole.fromString(getString("role")) ?: CloudDeviceRole.SECONDARY,
            active = getBoolean("active") ?: true,
            appVersion = getString("appVersion").orEmpty(),
            createdAt = createdAtMillis,
            lastSeenAt = lastSeenMillis
        )
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exception ->
            if (cont.isActive) cont.resumeWithException(exception)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resumeWithException(IllegalStateException("CANCELLED"))
        }
    }

    companion object {
        const val DEFAULT_DATABASE_ID = "(default)"
    }
}
