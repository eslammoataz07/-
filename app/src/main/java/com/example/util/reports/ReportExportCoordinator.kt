package com.example.util.reports

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.UserEntity
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeHelper
import com.example.util.ShareHelper
import com.example.util.barcode.BarcodePdfRenderer
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * المنسّق الموحد لتصدير التقارير اليدوية (PDF وExcel):
 * - يفرض الصلاحيات داخل طبقة المستودع/التصدير قبل قراءة أي بيانات.
 * - يسجل في سجل التدقيق (audit_logs) نوع التقرير والصيغة والفترة فقط بدون أي أرقام مالية.
 * - يحذف الملف الجزئي تلقائياً عند الإلغاء أو الفشل.
 * - يوفر أدوات ما بعد التصدير: معاينة، مشاركة، حفظ عبر SAF بدون صلاحيات تخزين، وطباعة PDF عبر PrintManager.
 */
object ReportExportCoordinator {

    const val AUDIT_ACTION_EXPORT_REPORT = "تصدير تقرير"

    suspend fun exportReport(
        context: Context,
        db: AppDatabase,
        repository: StoreRepository,
        request: ReportExportRequest,
        actor: UserEntity?,
        isCancelled: AtomicBoolean? = null,
        nowMillis: Long = System.currentTimeMillis(),
        onProgress: ((ReportExportProgress) -> Unit)? = null
    ): ReportExportResult = withContext(Dispatchers.IO) {
        val loaded = ReportDataLoader.load(
            db = db,
            repository = repository,
            type = request.type,
            bounds = request.bounds,
            actor = actor,
            nowMillis = nowMillis,
            onProgress = onProgress
        )

        val targetFile = request.outputFile ?: buildDefaultExportFile(
            context = context,
            type = request.type,
            format = request.format,
            nowMillis = nowMillis
        )
        targetFile.parentFile?.mkdirs()

        try {
            com.example.util.StorageSpaceHelper.ensureSufficientStorage(
                targetPath = targetFile,
                actionLabelAr = "تصدير التقرير (${request.format.labelAr})"
            )
            val (rowCount, pageOrSheetCount) = when (request.format) {
                ReportExportFormat.EXCEL -> ReportExcelExporter.export(
                    db = db,
                    data = loaded,
                    outputFile = targetFile,
                    maxRowsPerSheet = request.maxRowsPerExcelSheet,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
                ReportExportFormat.PDF -> ReportPdfExporter.export(
                    context = context,
                    db = db,
                    data = loaded,
                    outputFile = targetFile,
                    maxDetailRows = request.maxPdfDetailRows,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
            }

            // سجل تدقيق بدون أي أرقام مالية (فقط اسم التقرير والصيغة والفترة)
            val safeDetails = "تقرير: ${request.type.titleAr} | الصيغة: ${request.format.labelAr} | الفترة: ${loaded.periodDisplayRange}"
            val authorizedActor = actor!!
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = authorizedActor.id,
                    userName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    action = AUDIT_ACTION_EXPORT_REPORT,
                    details = safeDetails,
                    timestamp = nowMillis
                )
            )

            ReportExportResult(
                file = targetFile,
                type = request.type,
                format = request.format,
                rowCount = rowCount,
                pageOrSheetCount = pageOrSheetCount,
                generatedAtMillis = nowMillis,
                periodLabel = loaded.periodDisplayRange,
                costAndProfitIncluded = loaded.allowProfitAndCost
            )
        } catch (ce: CancellationException) {
            runCatching { if (targetFile.exists()) targetFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { if (targetFile.exists()) targetFile.delete() }
            if (com.example.util.StorageSpaceHelper.isDiskFullThrowable(t)) {
                throw com.example.util.StorageSpaceHelper.toStorageIOException(t, "مساحة التخزين ممتلئة؛ تعذر حفظ التقرير.")
            }
            throw t
        }
    }

    fun buildDefaultExportFile(
        context: Context,
        type: ReportExportType,
        format: ReportExportFormat,
        nowMillis: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            timeZone = DateRangeHelper.CAIRO_TZ
        }.format(Date(nowMillis))
        val fileName = "matjari_${type.fileSlug}_$ts.${format.extension}"
        return File(dir, fileName)
    }

    fun openFileForPreview(context: Context, file: File, format: ReportExportFormat): Boolean {
        return try {
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, format.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(Intent.createChooser(intent, "فتح التقرير"))
            true
        } catch (_: Exception) {
            Toast.makeText(context, "لا يوجد تطبيق مثبت لفتح ملفات ${format.labelAr}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun shareExportedFile(context: Context, result: ReportExportResult) {
        ShareHelper.shareFile(
            context = context,
            file = result.file,
            mimeType = result.format.mimeType,
            title = "${result.type.shortTitleAr} (${result.format.labelAr})"
        )
    }

    fun printExportedPdf(context: Context, result: ReportExportResult): Boolean {
        if (result.format != ReportExportFormat.PDF) return false
        return BarcodePdfRenderer.printPdfFile(
            context = context,
            pdfFile = result.file,
            jobName = result.type.titleAr
        )
    }

    suspend fun copyFileToSafUri(context: Context, sourceFile: File, destUri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                    }
                } != null
            }.getOrDefault(false)
        }
}
