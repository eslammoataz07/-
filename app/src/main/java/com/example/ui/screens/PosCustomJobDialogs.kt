package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import com.example.data.model.CustomJobMaterialInput
import com.example.data.model.ProductEntity
import com.example.ui.CartItem
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import java.util.Locale

// ----------------- CUSTOM JOB DIALOG (شغل مخصص) -----------------
@Composable
fun CustomJobDialog(
    materials: List<ProductEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onAddJob: (
        title: String,
        description: String,
        quantity: Double,
        unitPrice: Double,
        materials: List<CustomJobMaterialInput>,
        notes: String
    ) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var quantityInput by remember { mutableStateOf("1") }
    var unitPriceInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    var usedMaterials by remember { mutableStateOf<List<CustomJobMaterialInput>>(emptyList()) }
    var showAddMaterialDialog by remember { mutableStateOf(false) }

    val parsedQuantity = com.example.util.UnitPolicy.parseQtyOrNull(quantityInput, allowDecimals = true)
    val parsedUnitPrice = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(unitPriceInput)
    val quantityError = when {
        quantityInput.isBlank() -> "يرجى إدخال الكمية"
        parsedQuantity == null -> "صيغة الكمية غير صالحة"
        parsedQuantity <= 0.0 -> "الكمية يجب أن تكون أكبر من الصفر"
        else -> null
    }
    val unitPriceError = when {
        unitPriceInput.isBlank() -> "يرجى إدخال السعر"
        parsedUnitPrice == null -> "صيغة السعر غير صالحة"
        parsedUnitPrice <= 0.0 -> "السعر يجب أن يكون أكبر من الصفر"
        else -> null
    }
    val isQtyValid = parsedQuantity != null && parsedQuantity > 0.0
    val isPriceValid = parsedUnitPrice != null && parsedUnitPrice > 0.0
    val quantity = parsedQuantity ?: 0.0
    val unitPrice = parsedUnitPrice ?: 0.0
    val totalMaterialsCost = remember(usedMaterials) { usedMaterials.sumOf { it.totalCost } }
    val totalRevenue = quantity * unitPrice
    val profit = totalRevenue - totalMaterialsCost

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.92f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("📝 إضافة شغل مخصص", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("للأعمال والطلبات الخاصة غير المسجلة كمنتج دائم", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("اسم الشغل (مثال: دعوات فرح أحمد، تصميم لوجو) *") },
                            modifier = Modifier.fillMaxWidth().testTag("custom_job_title_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            label = { Text("الوصف (مثال: 100 دعوة + 100 ظرف + تصميم خاص)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    item {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = quantityInput,
                                onValueChange = { quantityInput = it },
                                label = { Text("الكمية *") },
                                isError = quantityInput.isNotBlank() && !isQtyValid,
                                supportingText = quantityError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f).testTag("custom_job_quantity_input"),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = unitPriceInput,
                                onValueChange = { unitPriceInput = it },
                                label = { Text("سعر البيع للوحدة ($currency) *") },
                                isError = unitPriceInput.isNotBlank() && !isPriceValid,
                                supportingText = unitPriceError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1.5f).testTag("custom_job_price_input"),
                                singleLine = true
                            )
                        }
                    }

                    // Materials section (الخامات المستهلكة)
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
                                        Text("تُخصم من المخزون وتُحسب كتكلفة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Button(
                                        onClick = { showAddMaterialDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("إضافة خامة", fontSize = 11.sp)
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                if (usedMaterials.isEmpty()) {
                                    Text(
                                        text = "لم يتم تحديد خامات. (إذا كان العمل بدون خامات ملموسة يمكنك تركه فارغاً).",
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
                                                            usedMaterials = usedMaterials.mapIndexed { i, m ->
                                                                if (i == index) m.copy(quantity = newQ) else m
                                                            }
                                                        },
                                                        unit = mat.unit,
                                                        title = "خامة: ${mat.materialName}",
                                                        allowDecimals = allowDec,
                                                        minQuantity = if (allowDec) 0.01 else 1.0,
                                                        canDeleteWhenMin = true,
                                                        onDelete = {
                                                            usedMaterials = usedMaterials.filterIndexed { i, _ -> i != index }
                                                        }
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    IconButton(
                                                        onClick = {
                                                            usedMaterials = usedMaterials.filterIndexed { i, _ -> i != index }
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

                    // Cost & Profit Summary Card
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("إجمالي سعر البيع للعميل:")
                                    Text(String.format(Locale.US, "%.2f %s", totalRevenue, currency), fontWeight = FontWeight.Bold)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("تكلفة الخامات:")
                                    Text(
                                        if (usedMaterials.isNotEmpty()) String.format(Locale.US, "%.2f %s", totalMaterialsCost, currency)
                                        else "الربح غير مكتمل (بدون خامات مسجلة)",
                                        color = if (usedMaterials.isNotEmpty()) MaterialTheme.colorScheme.onSurface else Color(0xFFED6C02),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (usedMaterials.isNotEmpty()) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("الربح المتوقع قبل المصروفات:", fontWeight = FontWeight.Bold)
                                        Text(String.format(Locale.US, "%.2f %s", profit, currency), fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                                    }
                                }
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("ملاحظات إضافية") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            val finalQty = parsedQuantity ?: return@Button
                            val finalPrice = parsedUnitPrice ?: return@Button
                            if (title.isBlank() || finalQty <= 0.0 || finalPrice <= 0.0) return@Button
                            onAddJob(title.trim(), description.trim(), finalQty, finalPrice, usedMaterials, notes.trim())
                        },
                        enabled = title.isNotBlank() && isQtyValid && isPriceValid,
                        modifier = Modifier.weight(1.8f).testTag("confirm_add_custom_job")
                    ) {
                        Text("إضافة إلى الفاتورة")
                    }
                }
            }
        }
    }

    if (showAddMaterialDialog) {
        AddMaterialToJobDialog(
            materials = materials,
            onDismiss = { showAddMaterialDialog = false },
            onAdd = { chosenMat, qty ->
                usedMaterials = usedMaterials + CustomJobMaterialInput(
                    materialId = chosenMat.id,
                    materialName = chosenMat.name,
                    quantity = qty,
                    unitCost = chosenMat.buyPrice,
                    unit = chosenMat.unit
                )
                showAddMaterialDialog = false
            }
        )
    }
}

@Composable
fun AddMaterialToJobDialog(
    materials: List<ProductEntity>,
    onDismiss: () -> Unit,
    onAdd: (ProductEntity, Double) -> Unit
) {
    var selectedMat by remember { mutableStateOf<ProductEntity?>(materials.firstOrNull()) }
    var qty by remember { mutableDoubleStateOf(1.0) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("إضافة خامة مستخدمة", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(8.dp))

                if (materials.isEmpty()) {
                    Text("⚠️ لا توجد خامات مسجلة في المتجر. أضف خامات أولاً من قائمة \"الأصناف\" حتى تستطيع حساب استهلاكها.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("إغلاق") }
                } else {
                    Text("اختر الخامة:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 160.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(materials, key = { it.id }, contentType = { "material" }) { mat ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedMat = mat
                                },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (selectedMat?.id == mat.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(mat.name, fontWeight = FontWeight.Bold)
                                        Text("المتوفر: ${mat.currentStock} ${mat.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("تكلفة: ${mat.buyPrice} / ${mat.unit}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    selectedMat?.let { mat ->
                        val allowDec = mat.allowDecimalQty
                        Text("الكمية المستهلكة بالعملية (${mat.unit}):", style = MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            UnifiedQuantityStepper(
                                quantity = qty,
                                onQuantityChange = { qty = it },
                                unit = mat.unit,
                                title = "كمية خامة: ${mat.name}",
                                allowDecimals = allowDec,
                                minQuantity = if (allowDec) 0.001 else 1.0,
                                canDeleteWhenMin = false
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                        Button(
                            onClick = {
                                selectedMat?.let { onAdd(it, qty) }
                            },
                            enabled = selectedMat != null && qty > 0,
                            modifier = Modifier.weight(1.5f)
                        ) {
                            Text("إضافة")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EditCartItemMaterialsDialog(
    cartItem: CartItem,
    availableMaterials: List<ProductEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onSaveMaterials: (List<CustomJobMaterialInput>) -> Unit
) {
    var mats by remember { mutableStateOf(cartItem.customMaterials) }
    var showAddDialog by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "الخامات المستخدمة: ${cartItem.displayName}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "يمكنك تعديل الخامات التي ستُخصم من المخزون وتُحسب كتكلفة لهذه العملية",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("قائمة الخامات:", fontWeight = FontWeight.SemiBold)
                    Button(
                        onClick = { showAddDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إضافة خامة", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (mats.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد خامات مخصصة. انقر فوق \"إضافة خامة\" لتحديد استهلاك الخامات.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(mats, key = { it.materialId }, contentType = { "material" }) { m ->
                            val allowDec = availableMaterials.find { it.id == m.materialId }?.allowDecimalQty ?: com.example.util.UnitPolicy.allowsDecimal(m.unit)
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("🧱 ${m.materialName}", fontWeight = FontWeight.Bold)
                                        Text("تكلفة: %.2f %s / %s".format(m.unitCost, currency, m.unit), fontSize = 11.sp)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        UnifiedQuantityStepper(
                                            quantity = m.quantity,
                                            onQuantityChange = { newQ ->
                                                mats = mats.map {
                                                    if (it.materialId == m.materialId) it.copy(quantity = newQ) else it
                                                }
                                            },
                                            unit = m.unit,
                                            title = "خامة: ${m.materialName}",
                                            allowDecimals = allowDec,
                                            minQuantity = if (allowDec) 0.01 else 1.0,
                                            canDeleteWhenMin = true,
                                            onDelete = { mats = mats.filterNot { it.materialId == m.materialId } }
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        IconButton(onClick = { mats = mats.filterNot { it.materialId == m.materialId } }) {
                                            Icon(Icons.Default.Delete, contentDescription = null, tint = Color.Red, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val totalCost = remember(mats) { mats.sumOf { it.totalCost } }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("إجمالي تكلفة الخامات:", fontWeight = FontWeight.Bold)
                    Text(String.format(Locale.US, "%.2f %s", totalCost, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = { onSaveMaterials(mats) },
                        modifier = Modifier.weight(1.5f)
                    ) {
                        Text("حفظ الخامات")
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddMaterialToJobDialog(
            materials = availableMaterials,
            onDismiss = { showAddDialog = false },
            onAdd = { chosenMat, qty ->
                mats = mats + CustomJobMaterialInput(
                    materialId = chosenMat.id,
                    materialName = chosenMat.name,
                    quantity = qty,
                    unitCost = chosenMat.buyPrice,
                    unit = chosenMat.unit
                )
                showAddDialog = false
            }
        )
    }
}
