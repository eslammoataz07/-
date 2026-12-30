package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.SyncConflictEntity
import com.example.ui.MainViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConflictActionTarget {
    INVENTORY,
    PRODUCTS,
    CUSTOMERS,
    SALES,
    ORDERS,
    PURCHASES,
    USERS,
    MEDIA,
    NONE
}

data class ConflictPresentation(
    val titleAr: String,
    val whatHappenedAr: String,
    val suggestionAr: String,
    val actionLabelAr: String?,
    val actionTarget: ConflictActionTarget,
    val isCritical: Boolean
)

/**
 * يحوّل أي تعارض تقني إلى رسالة عربية بسيطة وواضحة للمدير:
 * إيه اللي حصل؟ إيه المقترح؟ وإيه الزر المناسب للإجراء؟
 * لا يتم أي حذف أو تعديل مالي تلقائي.
 */
fun presentSyncConflict(conflict: SyncConflictEntity): ConflictPresentation {
    val details = conflict.detailsAr.trim()
    val fallbackTitle = conflict.titleAr.trim().ifBlank { "تنبيه يحتاج مراجعة" }

    return when (conflict.type) {
        SyncConflictEntity.TYPE_NEGATIVE_STOCK -> ConflictPresentation(
            titleAr = fallbackTitle.replace("بعد دمج المزامنة", "بعد المزامنة"),
            whatHappenedAr = details.ifBlank {
                "أصبح رصيد أحد الأصناف بالسالب لأن جهازين باعا من نفس الكمية قبل أن تصل المزامنة بينهما."
            },
            suggestionAr = "لا تُحذف أي فاتورة تلقائياً. راجع الفواتير المذكورة ثم عدّل الجرد الفعلي للصنف في شاشة المخزون أو سجّل فاتورة شراء إن كانت البضاعة موجودة.",
            actionLabelAr = "فتح المخزون",
            actionTarget = ConflictActionTarget.INVENTORY,
            isCritical = true
        )

        SyncConflictEntity.TYPE_DAMAGED_STOCK_OVERDRAW -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تم تسجيل عملية إعادة أو إعدام تالف أكثر من الرصيد التالف المتاح بعد دمج أجهزة المتجر."
            },
            suggestionAr = "راجع كميات الهالك والتالف في المخزون وتأكد من صحة الرصيد الفعلي.",
            actionLabelAr = "فتح المخزون",
            actionTarget = ConflictActionTarget.INVENTORY,
            isCritical = true
        )

        SyncConflictEntity.TYPE_RESERVED_STOCK_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تم بيع كمية كانت محجوزة لطلب مفتوح على جهاز آخر قبل وصول المزامنة."
            },
            suggestionAr = "راجع الطلبات المفتوحة والمخزون الفعلي لتأكيد توافر الكمية المطلوبة للعميل.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = false
        )

        SyncConflictEntity.TYPE_CREDIT_LIMIT_EXCEEDED -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تجاوز رصيد العميل حد الائتمان المسموح به بعد دمج فواتير الآجل من أكثر من جهاز."
            },
            suggestionAr = "تواصل مع العميل لتحصيل جزء من المديونية أو راجع حد الائتمان في ملف العميل.",
            actionLabelAr = "فتح العملاء",
            actionTarget = ConflictActionTarget.CUSTOMERS,
            isCritical = false
        )

        SyncConflictEntity.TYPE_DELETED_PRODUCT_SOLD -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "باع أحد الأجهزة صنفاً تم حذفه على جهاز آخر قبل وصول المزامنة."
            },
            suggestionAr = "الفاتورة محفوظة كما هي. راجع الأصناف وتأكد هل يجب إعادة تفعيل الصنف أو تركه غير نشط.",
            actionLabelAr = "فتح الأصناف",
            actionTarget = ConflictActionTarget.PRODUCTS,
            isCritical = false
        )

        SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "حدث تعارض بين إلغاء فاتورة بيع وتسجيل مرتجع على نفس الفاتورة في نفس الوقت من جهازين مختلفين."
            },
            suggestionAr = "لم يتم حذف أي حركة مالية تلقائياً. افتح سجل الفواتير وراجع حالة الفاتورة والمرتجع يدوياً.",
            actionLabelAr = "مراجعة الفواتير",
            actionTarget = ConflictActionTarget.SALES,
            isCritical = true
        )

        SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "مجموع الكميات المرتجعة لأحد بنود فاتورة البيع تجاوز الكمية المباعة بعد دمج مرتجعات أكثر من جهاز."
            },
            suggestionAr = "لم يتم حذف أي مرتجع تلقائياً. راجع الفاتورة الأصلية وفواتير المرتجع والمبلغ الزائد مع العميل يدوياً.",
            actionLabelAr = "مراجعة الفواتير",
            actionTarget = ConflictActionTarget.SALES,
            isCritical = true
        )

        SyncConflictEntity.TYPE_PURCHASE_VOID_RETURN_CONFLICT,
        SyncConflictEntity.TYPE_PURCHASE_OVER_RETURN_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "حدث تعارض بين إلغاء أو مرتجع فاتورة شراء بعد دمج عمليات أكثر من جهاز."
            },
            suggestionAr = "افتح شاشة المشتريات وراجع الكميات والمبالغ مع المورد يدوياً.",
            actionLabelAr = "فتح المشتريات",
            actionTarget = ConflictActionTarget.PURCHASES,
            isCritical = true
        )

        SyncConflictEntity.TYPE_DUPLICATE_VOID_RECORDS -> {
            val isPurchase = conflict.entityType == "purchases"
            ConflictPresentation(
                titleAr = fallbackTitle,
                whatHappenedAr = details.ifBlank {
                    "وُجدت حركات إلغاء مكررة لنفس الفاتورة (غالباً من بيانات قديمة قبل التحديث)."
                },
                suggestionAr = "لم يتم حذف أو تعديل أي حركة تلقائياً. راجع الفاتورة وحركات المخزون والخزينة/الحساب ثم عدّل الفرق يدوياً عند التأكد.",
                actionLabelAr = if (isPurchase) "فتح المشتريات" else "مراجعة الفواتير",
                actionTarget = if (isPurchase) ConflictActionTarget.PURCHASES else ConflictActionTarget.SALES,
                isCritical = true
            )
        }

        SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تم تسليم نفس الطلب من جهازين أثناء العمل دون اتصال. تم اعتماد التسليم الأقدم (رقم الفاتورة والحساب المستلم) بشكل موحّد على كل الأجهزة ومنع خصم المخزون أو تحصيل المبلغ مرتين."
            },
            suggestionAr = "راجع الطلب والفاتورة والحساب المستلم للتأكد من صحة التسوية المالية مع العميل أو شركة الشحن.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = true
        )

        SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "حدث إلغاء وتسليم لنفس الطلب من جهازين مختلفين أثناء العمل دون اتصال. تم اعتماد التسليم لوجود فاتورة فعلية."
            },
            suggestionAr = "لم يتم حذف أي حركة تلقائياً. اضغط «تسجيل قيد تصحيح» لعكس رد العربون النقدي أو تحويله كرصيد للعميل بعد المراجعة.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = true
        )

        SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تم رد العربون نقداً على جهاز وتحويله رصيداً للعميل على جهاز آخر لنفس الطلب، مما يعيده للعميل مرتين."
            },
            suggestionAr = "لم يتم حذف أي حركة تلقائياً. اختر أيهما يبقى وسيتم تسجيل قيد عكسي حتمي للثاني.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = true
        )

        SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "وُجدت قيود عكسية خاطئة (_rev_) لنفس الطلب رغم عدم وجود دليل فعلي على تسليم مكرر (بسبب الانضمام من لقطة قديمة بدون originHlc)."
            },
            suggestionAr = "لم يتم حذف أي حركة أو قيد. اضغط «تصحيح القيود العكسية الخاطئة» لتسجيل قيود تصحيح حتمية (_rev_corr_) واستعادة الأرصدة الصحيحة.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = true
        )

        SyncConflictEntity.TYPE_ORDER_EDIT_STATUS_CONFLICT,
        SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT,
        SyncConflictEntity.TYPE_SHIPMENT_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "عدّل جهازان نفس الطلب في نفس الوقت أو تغيرت حالته أثناء التعديل."
            },
            suggestionAr = "افتح الطلب وتأكد من صحة الأصناف والحالة النهائية والعنوان قبل التسليم أو الشحن.",
            actionLabelAr = "فتح الطلبات",
            actionTarget = ConflictActionTarget.ORDERS,
            isCritical = false
        )

        SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تكرر نفس رقم الفاتورة بين جهازين، فقام التطبيق بتغيير رقم إحدى الفواتير بأمان حتى لا يضيع أي بيع."
            },
            suggestionAr = "راجع سجل الفواتير للتأكد من الرقم الجديد إذا كنت ستشارك الفاتورة مع العميل.",
            actionLabelAr = "مراجعة الفواتير",
            actionTarget = ConflictActionTarget.SALES,
            isCritical = false
        )

        SyncConflictEntity.TYPE_DELETE_UPDATE_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تم تعديل سجل على جهاز بينما حُذف على جهاز آخر، فحُفظت أحدث نسخة حتى لا تضيع البيانات."
            },
            suggestionAr = "راجع السجل وتأكد هل يجب إبقاؤه أو إيقافه يدوياً.",
            actionLabelAr = when (conflict.entityType) {
                "products" -> "فتح الأصناف"
                "customers" -> "فتح العملاء"
                else -> null
            },
            actionTarget = when (conflict.entityType) {
                "products" -> ConflictActionTarget.PRODUCTS
                "customers" -> ConflictActionTarget.CUSTOMERS
                else -> ConflictActionTarget.NONE
            },
            isCritical = false
        )

        SyncConflictEntity.TYPE_DUPLICATE_USERNAME_CONFLICT,
        SyncConflictEntity.TYPE_LAST_ADMIN_PROTECTION_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "حدث تعارض في بيانات المستخدمين وتم تطبيق الحماية التلقائية لمنع فقدان حساب المدير."
            },
            suggestionAr = "افتح شاشة المستخدمين وراجع الأسماء والصلاحيات.",
            actionLabelAr = "فتح المستخدمين",
            actionTarget = ConflictActionTarget.USERS,
            isCritical = false
        )

        SyncConflictEntity.TYPE_MEDIA_LIMIT_CONFLICT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تجاوز عدد الصور المرفقة لصنف الحد المسموح به بعد دمج صور من أكثر من جهاز."
            },
            suggestionAr = "راجع إعدادات الوسائط أو احذف الصور المكررة يدوياً.",
            actionLabelAr = "إعدادات الوسائط",
            actionTarget = ConflictActionTarget.MEDIA,
            isCritical = false
        )

        SyncConflictEntity.TYPE_CLOCK_SKEW -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "تاريخ أو وقت أحد الأجهزة مختلف عن باقي الأجهزة، مما قد يؤثر على ترتيب التعديلات."
            },
            suggestionAr = "فعّل «الوقت والتاريخ التلقائي» في إعدادات الهاتف على جميع الأجهزة.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = false
        )

        SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank {
                "فشل قراءة سطر أو أكثر داخل ملف مزامنة، ولم يُعتَبر الملف مستلماً بالكامل."
            },
            suggestionAr = "تم تسجيل الخطأ في سجل المزامنة ولم يُحذف أي شيء محلياً. أعد المحاولة لاحقاً أو شارك سجل المزامنة للدعم الفني.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = true
        )

        SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT -> ConflictPresentation(
            titleAr = fallbackTitle.ifBlank { "ملف مزامنة مفقود" },
            whatHappenedAr = details.ifBlank {
                "تم رصد فجوة في تسلسل ملفات المزامنة من جهاز آخر. أوقِف تطبيق الملفات اللاحقة وحُفظت عملياتك المحلية بأمان."
            },
            suggestionAr = "إذا لم توجد لقطة تغطي الفجوة، يُرسل طلب تلقائي للجهاز صاحب الملف ليُنشئ لقطة عند اتصاله. اضغط زر «إصلاح المزامنة» في إعدادات المزامنة لمتابعة الحالة وتطبيق الإصلاح فور توفر اللقطة دون مسح عملياتك غير المرفوعة.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = true
        )

        SyncConflictEntity.TYPE_SEGMENT_SEQ_COLLISION -> ConflictPresentation(
            titleAr = fallbackTitle.ifBlank { "تم حل تصادم رقم ملف مزامنة" },
            whatHappenedAr = details.ifBlank {
                "كان رقم ملف المزامنة مستخدماً على Google Drive بمحتوى مختلف، فلم يُكتب فوق الملف القديم."
            },
            suggestionAr = "تم حجز رقم ملف جديد أكبر ورفع نفس العمليات المحجوزة تلقائياً مع الحفاظ على السلسلة. لا يلزمك أي إجراء مالي — اضغط «تمت المراجعة» بعد الاطمئنان.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = false
        )

        SyncConflictEntity.TYPE_DEVICE_SYNC_STALE -> ConflictPresentation(
            titleAr = fallbackTitle.ifBlank { "جهاز لم يزامن منذ فترة" },
            whatHappenedAr = details.ifBlank {
                "لم يقم أحد أجهزة المتجر بالمزامنة مع Google Drive منذ أكثر من 24 ساعة."
            },
            suggestionAr = "افتح التطبيق على الجهاز المذكور وتأكد من اتصاله بالإنترنت حتى تصل بياناته ومبيعاته إلى باقي الأجهزة.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = true
        )

        SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE -> ConflictPresentation(
            titleAr = fallbackTitle.ifBlank { "عمليات معلقة منذ فترة طويلة" },
            whatHappenedAr = details.ifBlank {
                "يوجد جهاز لديه عمليات محلية معلقة لم تُرفع إلى Google Drive منذ فترة طويلة."
            },
            suggestionAr = "تحقق من اتصال الجهاز بالإنترنت واضغط «مزامنة الآن» عليه حتى لا تتأخر الأرصدة والتقارير بين الأجهزة.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = true
        )

        else -> ConflictPresentation(
            titleAr = fallbackTitle,
            whatHappenedAr = details.ifBlank { "تم اكتشاف اختلاف بين بيانات الأجهزة أثناء المزامنة." },
            suggestionAr = "راجع البيانات المرتبطة يدوياً ثم اضغط «تمت المراجعة» بعد الاطمئنان لصحتها.",
            actionLabelAr = null,
            actionTarget = ConflictActionTarget.NONE,
            isCritical = false
        )
    }
}

/**
 * شاشة تعارضات وتنبيهات المزامنة بلغة عربية بسيطة.
 * تشرح لكل تعارض: إيه اللي حصل، إيه المقترح، وزر للإجراء المناسب — دون حذف أو تعديل مالي تلقائي.
 */
@Composable
fun SyncConflictsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onNavigateToTarget: (ConflictActionTarget) -> Unit = {}
) {
    val cloudManager = viewModel.cloudSyncManager
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isAdmin = currentUser?.role == com.example.data.model.UserRole.ADMIN.name
    val scope = rememberCoroutineScope()
    val allConflicts by remember(cloudManager, cloudManager.syncEngine) {
        cloudManager.allConflictsFlow
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var showResolved by remember { mutableStateOf(false) }
    var corruptSegmentToSkip by remember { mutableStateOf<SyncConflictEntity?>(null) }

    val openCount = remember(allConflicts) { allConflicts.count { !it.resolved } }
    val visibleConflicts = remember(allConflicts, showResolved) {
        if (showResolved) allConflicts else allConflicts.filter { !it.resolved }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("sync_conflicts_screen")
    ) {
        item {
            SettingsBackRow(title = "تعارضات المزامنة", onBack = onBack)
        }

        // Reassurance banner: no automatic delete or financial edit
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sync_conflicts_safety_banner")
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "حماية البيانات",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "لا يتم حذف أي فاتورة أو تعديل أي مبلغ تلقائياً. التطبيق يحفظ جميع العمليات ويترك قرار المعالجة لك بعد المراجعة.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        // Filter chips
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !showResolved,
                    onClick = { showResolved = false },
                    label = { Text("تحتاج مراجعة ($openCount)") },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conflicts_filter_open_chip")
                )
                FilterChip(
                    selected = showResolved,
                    onClick = { showResolved = true },
                    label = { Text("الكل (${allConflicts.size})") },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conflicts_filter_all_chip")
                )
            }
        }

        if (visibleConflicts.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sync_conflicts_empty_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircleOutline,
                            contentDescription = "لا توجد تعارضات",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = if (allConflicts.isEmpty()) {
                                "كل شيء تمام — لا توجد تعارضات"
                            } else {
                                "تمت مراجعة جميع التعارضات المفتوحة"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "عند حدوث أي فرق بين أجهزة المتجر بعد المزامنة سيظهر هنا بشرح واضح وإجراء مقترح.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(visibleConflicts, key = { it.id }) { conflict ->
                val presentation = remember(conflict.id, conflict.type, conflict.titleAr, conflict.detailsAr) {
                    presentSyncConflict(conflict)
                }
                SyncConflictCard(
                    conflict = conflict,
                    presentation = presentation,
                    showCorrectionButton = isAdmin &&
                        !conflict.resolved &&
                        conflict.type == SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT,
                    onCorrectionClick = {
                        viewModel.recordOrderCancelDeliverCorrection(conflict.entityId)
                    },
                    showDoubleDepositButtons = isAdmin &&
                        !conflict.resolved &&
                        conflict.type == SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND,
                    onKeepRefundCashClick = {
                        viewModel.resolveDoubleDepositRefundConflict(conflict.entityId, keepRefundCash = true)
                    },
                    onKeepCustomerCreditClick = {
                        viewModel.resolveDoubleDepositRefundConflict(conflict.entityId, keepRefundCash = false)
                    },
                    showSkipCorruptButton = isAdmin &&
                        !conflict.resolved &&
                        conflict.type == SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT,
                    onSkipCorruptClick = {
                        corruptSegmentToSkip = conflict
                    },
                    showFixFalseRevButton = isAdmin &&
                        !conflict.resolved &&
                        conflict.type == SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL,
                    onFixFalseRevClick = {
                        viewModel.correctFalseDuplicateDeliveryReversals(conflict.entityId)
                    },
                    onActionClick = {
                        if (presentation.actionTarget != ConflictActionTarget.NONE) {
                            onNavigateToTarget(presentation.actionTarget)
                        }
                    },
                    onMarkReviewed = {
                        scope.launch { cloudManager.resolveConflict(conflict.id) }
                    }
                )
            }
        }
    }

    corruptSegmentToSkip?.let { targetConflict ->
        AlertDialog(
            onDismissRequest = { corruptSegmentToSkip = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = "تحذير",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = "تأكيد تخطي الملف التالف",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "تحذير: تخطي الملف (${targetConflict.entityId}) سيقدّم مؤشر المزامنة لهذا الجهاز لتتمكن من استلام تغييراته الأحدث.\n\nقد تكون هناك بيانات داخل هذا الملف لن تصل إلى هذا الجهاز وقد تضيع من هذه النسخة. لن يُحذف أي سجل محلي أو على Google Drive، وسيُسجّل هذا الإجراء في سجل المزامنة وسجل التدقيق."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val fileName = targetConflict.entityId
                        corruptSegmentToSkip = null
                        viewModel.skipCorruptSyncSegment(fileName)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("skip_corrupt_confirm_btn")
                ) {
                    Text("تأكيد التخطي", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { corruptSegmentToSkip = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("إلغاء")
                }
            },
            modifier = Modifier.testTag("skip_corrupt_confirm_dialog")
        )
    }
}

@Composable
private fun SyncConflictCard(
    conflict: SyncConflictEntity,
    presentation: ConflictPresentation,
    showCorrectionButton: Boolean = false,
    onCorrectionClick: () -> Unit = {},
    showDoubleDepositButtons: Boolean = false,
    onKeepRefundCashClick: () -> Unit = {},
    onKeepCustomerCreditClick: () -> Unit = {},
    showSkipCorruptButton: Boolean = false,
    onSkipCorruptClick: () -> Unit = {},
    showFixFalseRevButton: Boolean = false,
    onFixFalseRevClick: () -> Unit = {},
    onActionClick: () -> Unit,
    onMarkReviewed: () -> Unit
) {
    val isUrgent = !conflict.resolved && presentation.isCritical
    val borderColor = when {
        conflict.resolved -> MaterialTheme.colorScheme.outlineVariant
        isUrgent -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
    }
    val containerColor = when {
        conflict.resolved -> MaterialTheme.colorScheme.surfaceContainerLow
        isUrgent -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val icon: ImageVector = when {
        conflict.resolved -> Icons.Default.CheckCircle
        isUrgent -> Icons.Default.WarningAmber
        else -> Icons.Default.Info
    }
    val iconTint = when {
        conflict.resolved -> MaterialTheme.colorScheme.primary
        isUrgent -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.tertiary
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_conflict_card_${conflict.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = if (conflict.resolved) "تمت المراجعة" else "تعارض",
                    tint = iconTint,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = presentation.titleAr,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(conflict.createdAt)) +
                            if (conflict.resolved) " • تمت المراجعة" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // What happened
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "إيه اللي حصل:",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = presentation.whatHappenedAr,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Suggestion
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "المقترح:",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = presentation.suggestionAr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Optional admin correction action for cancel-vs-deliver conflicts
            if (showCorrectionButton) {
                Button(
                    onClick = onCorrectionClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("conflict_correction_btn_${conflict.id}")
                ) {
                    Text("تسجيل قيد تصحيح", fontWeight = FontWeight.Bold)
                }
            }

            // Optional admin choice buttons for double deposit refund conflicts
            if (showDoubleDepositButtons) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onKeepRefundCashClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("conflict_keep_cash_refund_${conflict.id}")
                    ) {
                        Text("الإبقاء على الرد النقدي وعكس الرصيد", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onKeepCustomerCreditClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("conflict_keep_customer_credit_${conflict.id}")
                    ) {
                        Text("الإبقاء على رصيد العميل وعكس النقدي", fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Optional admin skip button for permanently corrupt sync segments
            if (showSkipCorruptButton) {
                Button(
                    onClick = onSkipCorruptClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("conflict_skip_corrupt_btn_${conflict.id}")
                ) {
                    Text("تخطي الملف التالف", fontWeight = FontWeight.Bold)
                }
            }

            // Optional admin correction button for legacy false duplicate-delivery _rev_ entries
            if (showFixFalseRevButton) {
                Button(
                    onClick = onFixFalseRevClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("conflict_fix_false_rev_btn_${conflict.id}")
                ) {
                    Text("تصحيح القيود العكسية الخاطئة", fontWeight = FontWeight.Bold)
                }
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (presentation.actionLabelAr != null && presentation.actionTarget != ConflictActionTarget.NONE) {
                    Button(
                        onClick = onActionClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("conflict_action_btn_${conflict.id}")
                    ) {
                        Text(presentation.actionLabelAr, fontWeight = FontWeight.Bold)
                    }
                }
                if (!conflict.resolved) {
                    OutlinedButton(
                        onClick = onMarkReviewed,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cloud_resolve_conflict_${conflict.id}")
                    ) {
                        Text("تمت المراجعة")
                    }
                }
            }
        }
    }
}
