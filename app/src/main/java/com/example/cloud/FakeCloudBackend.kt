package com.example.cloud

/**
 * تنفيذ وهمي داخل الذاكرة لـ [CloudBackend] مخصص للاختبارات دون الحاجة للإنترنت أو google-services.json.
 * يعتمد على [identityProvider] و `uid` فقط (نفس قواعد الملكية الموجودة في firestore.rules: `storeId == uid`).
 */
class FakeCloudBackend(
    override val identityProvider: CloudIdentityProvider = FakeIdentityProvider(),
    var databaseId: String = "(default)",
    var clock: () -> Long = { System.currentTimeMillis() }
) : CloudBackend {

    val storeMetaByUid = linkedMapOf<String, CloudStoreMeta>()
    val devicesByUid = linkedMapOf<String, MutableMap<String, CloudDevice>>()

    /** سجل للعمليات المنفّذة للتحقق في الاختبارات أن المرحلة 1 لا ترسل أي بيانات تجارية */
    val recordedOperations = mutableListOf<String>()

    override fun firestoreDatabaseId(): String = databaseId

    private fun requireOwnerUid(storeId: String): String? {
        val uid = currentUid() ?: return null
        return if (uid == storeId) uid else null
    }

    override suspend fun getStoreMeta(storeId: String): Result<CloudStoreMeta?> {
        recordedOperations.add("getStoreMeta")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        return Result.success(storeMetaByUid[storeId])
    }

    override suspend fun createStoreAsPrimary(
        storeName: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudStoreMeta> {
        recordedOperations.add("createStoreAsPrimary")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        val storeId = currentUid() ?: return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (storeMetaByUid.containsKey(storeId)) {
            return Result.failure(IllegalStateException("STORE_ALREADY_EXISTS"))
        }
        val now = clock()
        val cleanName = storeName.trim().ifBlank { "متجري" }.take(120)
        val cleanDeviceName = deviceName.trim().ifBlank { "جهاز Android" }.take(120)
        val meta = CloudStoreMeta(
            storeId = storeId,
            name = cleanName,
            createdAt = now,
            schemaVersion = 1,
            primaryDeviceId = deviceId,
            primaryDeviceName = cleanDeviceName,
            requiresAppLock = true
        )
        storeMetaByUid[storeId] = meta
        devicesByUid.getOrPut(storeId) { linkedMapOf() }[deviceId] = CloudDevice(
            deviceId = deviceId,
            name = cleanDeviceName,
            role = CloudDeviceRole.PRIMARY,
            active = true,
            appVersion = appVersion.trim().take(40),
            createdAt = now,
            lastSeenAt = now
        )
        return Result.success(meta)
    }

    override suspend fun joinStoreAsSecondary(
        storeId: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudDevice> {
        recordedOperations.add("joinStoreAsSecondary")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        if (!storeMetaByUid.containsKey(storeId)) {
            return Result.failure(IllegalStateException("المتجر السحابي غير موجود"))
        }
        val now = clock()
        val cleanDeviceName = deviceName.trim().ifBlank { "جهاز Android" }.take(120)
        val map = devicesByUid.getOrPut(storeId) { linkedMapOf() }
        val existing = map[deviceId]
        if (existing != null) {
            if (!existing.active) {
                return Result.failure(IllegalStateException("DEVICE_DISABLED"))
            }
            val updated = existing.copy(
                name = cleanDeviceName,
                appVersion = appVersion.trim().take(40),
                lastSeenAt = now
            )
            map[deviceId] = updated
            return Result.success(updated)
        }
        val device = CloudDevice(
            deviceId = deviceId,
            name = cleanDeviceName,
            role = CloudDeviceRole.SECONDARY,
            active = true,
            appVersion = appVersion.trim().take(40),
            createdAt = now,
            lastSeenAt = now
        )
        map[deviceId] = device
        return Result.success(device)
    }

    override suspend fun listDevices(storeId: String): Result<List<CloudDevice>> {
        recordedOperations.add("listDevices")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        val list = devicesByUid[storeId]?.values
            ?.sortedWith(
                compareByDescending<CloudDevice> { it.role == CloudDeviceRole.PRIMARY }
                    .thenByDescending { it.active }
                    .thenByDescending { it.lastSeenAt }
            )
            .orEmpty()
        return Result.success(list)
    }

    override suspend fun updateDeviceLastSeen(
        storeId: String,
        deviceId: String,
        nowMillis: Long
    ): Result<Unit> {
        recordedOperations.add("updateDeviceLastSeen")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        val map = devicesByUid[storeId] ?: return Result.success(Unit)
        val existing = map[deviceId] ?: return Result.success(Unit)
        if (!existing.active) {
            return Result.failure(IllegalStateException("DEVICE_DISABLED"))
        }
        map[deviceId] = existing.copy(lastSeenAt = nowMillis)
        return Result.success(Unit)
    }

    override suspend fun setDeviceActive(
        storeId: String,
        deviceId: String,
        active: Boolean
    ): Result<Unit> {
        recordedOperations.add("setDeviceActive")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        val map = devicesByUid[storeId] ?: return Result.failure(IllegalArgumentException("الجهاز غير موجود"))
        val existing = map[deviceId] ?: return Result.failure(IllegalArgumentException("الجهاز غير موجود"))
        map[deviceId] = existing.copy(active = active)
        return Result.success(Unit)
    }

    override suspend fun transferPrimaryRole(
        storeId: String,
        newPrimaryDeviceId: String,
        newPrimaryDeviceName: String
    ): Result<CloudStoreMeta> {
        recordedOperations.add("transferPrimaryRole")
        if (!isConfigured()) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (requireOwnerUid(storeId) == null) return Result.failure(IllegalStateException("PERMISSION_DENIED"))
        val meta = storeMetaByUid[storeId]
            ?: return Result.failure(IllegalStateException("المتجر السحابي غير موجود"))
        val map = devicesByUid[storeId]
            ?: return Result.failure(IllegalArgumentException("الجهاز المستهدف غير موجود"))
        val target = map[newPrimaryDeviceId]
            ?: return Result.failure(IllegalArgumentException("الجهاز المستهدف غير موجود"))
        if (!target.active) {
            return Result.failure(IllegalStateException("DEVICE_DISABLED"))
        }

        val oldPrimaryId = meta.primaryDeviceId
        if (oldPrimaryId.isNotBlank() && oldPrimaryId != newPrimaryDeviceId) {
            map[oldPrimaryId]?.let { old ->
                map[oldPrimaryId] = old.copy(role = CloudDeviceRole.SECONDARY)
            }
        }
        val cleanName = newPrimaryDeviceName.trim().ifBlank { target.name }.take(120)
        map[newPrimaryDeviceId] = target.copy(
            role = CloudDeviceRole.PRIMARY,
            active = true,
            lastSeenAt = clock()
        )
        val updatedMeta = meta.copy(
            primaryDeviceId = newPrimaryDeviceId,
            primaryDeviceName = cleanName
        )
        storeMetaByUid[storeId] = updatedMeta
        return Result.success(updatedMeta)
    }

    fun markBootstrapCompleted(storeId: String) {
        val existing = storeMetaByUid[storeId] ?: return
        storeMetaByUid[storeId] = existing.copy(bootstrapCompleted = true)
    }
}
