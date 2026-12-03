package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.NoteChecklistItem
import com.example.data.model.NoteColorKey
import com.example.data.model.NoteEntity
import com.example.data.model.UserEntity
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.rememberWidthClass
import com.example.util.NoteChecklistHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
internal fun noteCardContainerColor(colorKey: String, isDark: Boolean = isSystemInDarkTheme()): Color {
    return when (NoteColorKey.fromKey(colorKey)) {
        NoteColorKey.DEFAULT -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        NoteColorKey.YELLOW -> if (isDark) Color(0xFF4A421D) else Color(0xFFFFF8C5)
        NoteColorKey.GREEN -> if (isDark) Color(0xFF1E3F2B) else Color(0xFFDFF5E3)
        NoteColorKey.BLUE -> if (isDark) Color(0xFF1D354D) else Color(0xFFDCEEFF)
        NoteColorKey.RED -> if (isDark) Color(0xFF4A2226) else Color(0xFFFFE2E0)
        NoteColorKey.PURPLE -> if (isDark) Color(0xFF35244A) else Color(0xFFEEE2FF)
    }
}

internal fun noteColorSwatch(colorKey: NoteColorKey): Color {
    return when (colorKey) {
        NoteColorKey.DEFAULT -> Color(0xFFE5E7EB)
        NoteColorKey.YELLOW -> Color(0xFFFDE68A)
        NoteColorKey.GREEN -> Color(0xFFA7F3D0)
        NoteColorKey.BLUE -> Color(0xFFBFDBFE)
        NoteColorKey.RED -> Color(0xFFFECACA)
        NoteColorKey.PURPLE -> Color(0xFFDDD6FE)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditorDialog(
    existingNote: NoteEntity?,
    currentUser: UserEntity,
    notificationsPermitted: Boolean,
    onSave: (NoteEntity) -> Unit,
    onArchiveToggle: ((String) -> Unit)? = null,
    onSoftDelete: ((String) -> Unit)? = null,
    onRestore: ((String) -> Unit)? = null,
    onDeletePermanently: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val isReadOnly = existingNote != null && existingNote.ownerUserId != currentUser.id
    val isInTrash = existingNote?.deletedAt != null

    var title by remember(existingNote?.id) { mutableStateOf(existingNote?.title.orEmpty()) }
    var content by remember(existingNote?.id) { mutableStateOf(existingNote?.content.orEmpty()) }
    var isChecklist by remember(existingNote?.id) { mutableStateOf(existingNote?.isChecklist ?: false) }
    var checklistItems by remember(existingNote?.id) {
        mutableStateOf(
            if (existingNote?.isChecklist == true) {
                NoteChecklistHelper.parseChecklist(existingNote.checklistJson)
            } else {
                emptyList()
            }
        )
    }
    var newItemText by remember { mutableStateOf("") }
    var colorKey by remember(existingNote?.id) { mutableStateOf(NoteColorKey.fromKey(existingNote?.colorKey).name) }
    var isPinned by remember(existingNote?.id) { mutableStateOf(existingNote?.isPinned ?: false) }
    var isArchived by remember(existingNote?.id) { mutableStateOf(existingNote?.isArchived ?: false) }
    var isShared by remember(existingNote?.id) { mutableStateOf(existingNote?.isShared ?: false) }
    var reminderAt by remember(existingNote?.id) { mutableStateOf(existingNote?.reminderAt) }

    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showReminderPicker by remember { mutableStateOf(false) }

    val initialChecklistJson = remember(existingNote?.id) {
        existingNote?.checklistJson ?: "[]"
    }

    val currentChecklistJson = remember(isChecklist, checklistItems) {
        if (isChecklist) NoteChecklistHelper.serializeChecklist(checklistItems) else "[]"
    }

    val hasAnyContent = remember(title, content, isChecklist, checklistItems) {
        title.isNotBlank() ||
            (!isChecklist && content.isNotBlank()) ||
            (isChecklist && checklistItems.any { it.text.isNotBlank() })
    }

    val hasUnsavedChanges = remember(
        existingNote,
        title,
        content,
        isChecklist,
        currentChecklistJson,
        colorKey,
        isPinned,
        isArchived,
        isShared,
        reminderAt
    ) {
        if (isReadOnly) {
            false
        } else if (existingNote == null) {
            hasAnyContent || reminderAt != null || isPinned || isShared
        } else {
            title != existingNote.title ||
                content != existingNote.content ||
                isChecklist != existingNote.isChecklist ||
                currentChecklistJson != initialChecklistJson ||
                colorKey != existingNote.colorKey ||
                isPinned != existingNote.isPinned ||
                isArchived != existingNote.isArchived ||
                isShared != existingNote.isShared ||
                reminderAt != existingNote.reminderAt
        }
    }

    fun buildEditedNote(): NoteEntity {
        val cleanedItems = checklistItems.filter { it.text.isNotBlank() }
        val serialized = if (isChecklist) NoteChecklistHelper.serializeChecklist(cleanedItems) else "[]"
        val syncedContent = if (isChecklist) NoteChecklistHelper.checklistToText(cleanedItems) else content
        val base = existingNote ?: NoteEntity(
            ownerUserId = currentUser.id,
            ownerName = currentUser.fullName.ifBlank { currentUser.username }
        )
        return base.copy(
            title = title.trim(),
            content = syncedContent,
            colorKey = colorKey,
            isPinned = if (isArchived) false else isPinned,
            isArchived = isArchived,
            isChecklist = isChecklist,
            checklistJson = serialized,
            isShared = isShared,
            reminderAt = if (isArchived || isInTrash) null else reminderAt
        )
    }

    fun handleBackAutoSave() {
        if (isReadOnly || isInTrash) {
            onDismiss()
            return
        }
        if (hasUnsavedChanges && hasAnyContent) {
            onSave(buildEditedNote())
        } else {
            onDismiss()
        }
    }

    fun handleExplicitDiscardRequest() {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val widthClass = rememberWidthClass()
    val isCompact = widthClass == WidthClass.COMPACT
    val containerColor = noteCardContainerColor(colorKey)
    val dateFormatter = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale("ar")) }

    Dialog(
        onDismissRequest = { handleExplicitDiscardRequest() },
        properties = DialogProperties(usePlatformDefaultWidth = !isCompact)
    ) {
        BackHandler {
            handleBackAutoSave()
        }

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = if (isCompact) RoundedCornerShape(0.dp) else RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = if (isCompact) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .fillMaxWidth()
                        .dialogMaxWidth(640.dp)
                        .fillMaxHeight(0.92f)
                }
                    .testTag("note_editor_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(containerColor.copy(alpha = 0.35f))
                        .windowInsetsPadding(if (isCompact) WindowInsets.safeDrawing else WindowInsets(0))
                ) {
                    // Top Editor Toolbar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { handleBackAutoSave() },
                                modifier = Modifier.testTag("note_editor_back_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "رجوع وحفظ تلقائي"
                                )
                            }
                            Text(
                                text = when {
                                    isReadOnly -> "عرض الملاحظة"
                                    existingNote == null -> "ملاحظة جديدة"
                                    else -> "تعديل الملاحظة"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!isReadOnly && !isInTrash) {
                                IconButton(
                                    onClick = { isPinned = !isPinned },
                                    modifier = Modifier.testTag("note_editor_pin_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PushPin,
                                        contentDescription = if (isPinned) "إلغاء التثبيت" else "تثبيت الملاحظة",
                                        tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { handleExplicitDiscardRequest() },
                                    modifier = Modifier.testTag("note_editor_cancel_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "إغلاق بدون حفظ"
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        if (hasAnyContent) {
                                            onSave(buildEditedNote())
                                        }
                                    },
                                    enabled = hasAnyContent,
                                    modifier = Modifier
                                        .padding(start = 4.dp)
                                        .testTag("note_editor_save")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("حفظ", fontWeight = FontWeight.Bold)
                                }
                            } else {
                                IconButton(onClick = onDismiss) {
                                    Icon(Icons.Default.Close, contentDescription = "إغلاق")
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isReadOnly) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Visibility,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        Text(
                                            text = "ملاحظة مشتركة من ${existingNote?.ownerName?.ifBlank { "مستخدم آخر" }} (للقراءة فقط)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }

                        if (isInTrash && !isReadOnly) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "هذه الملاحظة في سلة المحذوفات",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TextButton(onClick = { existingNote?.id?.let { onRestore?.invoke(it) } }) {
                                                Text("استرجاع")
                                            }
                                            TextButton(
                                                onClick = { existingNote?.id?.let { onDeletePermanently?.invoke(it) } },
                                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                            ) {
                                                Text("حذف نهائي")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Title
                        item {
                            OutlinedTextField(
                                value = title,
                                onValueChange = { if (!isReadOnly && !isInTrash) title = it },
                                readOnly = isReadOnly || isInTrash,
                                label = { Text("العنوان") },
                                placeholder = { Text("عنوان الملاحظة...") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("note_editor_title")
                            )
                        }

                        // Checklist Mode Switch
                        if (!isReadOnly && !isInTrash) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Checklist,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = "قائمة مهام",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Switch(
                                            checked = isChecklist,
                                            onCheckedChange = { enableChecklist ->
                                                if (enableChecklist && !isChecklist) {
                                                    checklistItems = NoteChecklistHelper.textToChecklist(content)
                                                    isChecklist = true
                                                } else if (!enableChecklist && isChecklist) {
                                                    content = NoteChecklistHelper.checklistToText(checklistItems)
                                                    isChecklist = false
                                                }
                                            },
                                            modifier = Modifier.testTag("note_editor_checklist_switch")
                                        )
                                    }
                                }
                            }
                        }

                        // Body: Multiline text OR Checklist items
                        if (!isChecklist) {
                            item {
                                OutlinedTextField(
                                    value = content,
                                    onValueChange = { if (!isReadOnly && !isInTrash) content = it },
                                    readOnly = isReadOnly || isInTrash,
                                    label = { Text("المحتوى") },
                                    placeholder = { Text("اكتب ملاحظتك هنا...") },
                                    minLines = 5,
                                    maxLines = 14,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("note_editor_content")
                                )
                            }
                        } else {
                            itemsIndexed(checklistItems, key = { idx, _ -> "chk_$idx" }) { index, item ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = item.done,
                                            onCheckedChange = { checked ->
                                                if (!isReadOnly && !isInTrash) {
                                                    checklistItems = checklistItems.mapIndexed { i, it ->
                                                        if (i == index) it.copy(done = checked) else it
                                                    }
                                                }
                                            },
                                            enabled = !isReadOnly && !isInTrash,
                                            modifier = Modifier.testTag("note_checklist_checkbox_$index")
                                        )
                                        OutlinedTextField(
                                            value = item.text,
                                            onValueChange = { newVal ->
                                                if (!isReadOnly && !isInTrash) {
                                                    checklistItems = checklistItems.mapIndexed { i, it ->
                                                        if (i == index) it.copy(text = newVal) else it
                                                    }
                                                }
                                            },
                                            readOnly = isReadOnly || isInTrash,
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                                            ),
                                            modifier = Modifier.weight(1f),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                unfocusedBorderColor = Color.Transparent,
                                                focusedBorderColor = MaterialTheme.colorScheme.primary
                                            )
                                        )
                                        if (!isReadOnly && !isInTrash) {
                                            IconButton(
                                                onClick = {
                                                    checklistItems = checklistItems.filterIndexed { i, _ -> i != index }
                                                }
                                            ) {
                                                Icon(
                                                    Icons.Default.DeleteOutline,
                                                    contentDescription = "حذف العنصر",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (!isReadOnly && !isInTrash) {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = newItemText,
                                            onValueChange = { newItemText = it },
                                            placeholder = { Text("إضافة عنصر جديد...") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                            keyboardActions = KeyboardActions(
                                                onDone = {
                                                    val trimmed = newItemText.trim()
                                                    if (trimmed.isNotEmpty()) {
                                                        checklistItems = checklistItems + NoteChecklistItem(text = trimmed, done = false)
                                                        newItemText = ""
                                                    }
                                                }
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("note_checklist_new_item_input")
                                        )
                                        FilledTonalIconButton(
                                            onClick = {
                                                val trimmed = newItemText.trim()
                                                if (trimmed.isNotEmpty()) {
                                                    checklistItems = checklistItems + NoteChecklistItem(text = trimmed, done = false)
                                                    newItemText = ""
                                                }
                                            },
                                            modifier = Modifier.testTag("note_checklist_add_item_btn")
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = "إضافة عنصر")
                                        }
                                    }
                                }
                            }
                        }

                        // Color Picker
                        if (!isReadOnly && !isInTrash) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "لون الملاحظة",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        NoteColorKey.entries.forEach { option ->
                                            val isSelected = colorKey == option.name
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(noteColorSwatch(option))
                                                    .border(
                                                        width = if (isSelected) 2.5.dp else 1.dp,
                                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                        shape = CircleShape
                                                    )
                                                    .clickable { colorKey = option.name }
                                                    .testTag("note_color_${option.name}"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = option.labelAr,
                                                        tint = Color(0xFF1F2937),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Share with other users toggle
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                Icons.Default.Group,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column {
                                                Text(
                                                    text = "مشاركة مع باقي المستخدمين",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = if (isShared) "يراها كل مستخدمي الجهاز وتعدّلها أنت فقط" else "خاصة بك وحدك (لا يراها أي مستخدم آخر)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = isShared,
                                            onCheckedChange = { isShared = it },
                                            modifier = Modifier.testTag("note_editor_share_switch")
                                        )
                                    }
                                }
                            }

                            // Reminder Section
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(
                                                    Icons.Default.Alarm,
                                                    contentDescription = null,
                                                    tint = if (reminderAt != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Column {
                                                    Text(
                                                        text = "تذكير",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    Text(
                                                        text = reminderAt?.let { dateFormatter.format(Date(it)) } ?: "بدون تذكير",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (reminderAt != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                if (reminderAt != null) {
                                                    IconButton(
                                                        onClick = { reminderAt = null },
                                                        modifier = Modifier.testTag("note_editor_clear_reminder_btn")
                                                    ) {
                                                        Icon(
                                                            Icons.Default.AlarmOff,
                                                            contentDescription = "إلغاء التذكير",
                                                            tint = MaterialTheme.colorScheme.error
                                                        )
                                                    }
                                                }
                                                OutlinedButton(
                                                    onClick = { showReminderPicker = true },
                                                    modifier = Modifier.testTag("note_editor_reminder_btn")
                                                ) {
                                                    Text(if (reminderAt != null) "تغيير" else "تحديد وقت")
                                                }
                                            }
                                        }
                                        if (reminderAt != null && !notificationsPermitted) {
                                            Text(
                                                text = "ملاحظة: صلاحية الإشعارات غير مفعّلة حالياً، يمكنك تفعيلها من شاشة النسخ الاحتياطي والإشعارات.",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFFB45309)
                                            )
                                        }
                                    }
                                }
                            }

                            // Archive & Delete Actions (for existing saved notes)
                            if (existingNote != null) {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                onArchiveToggle?.invoke(existingNote.id)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("note_editor_archive_btn")
                                        ) {
                                            Icon(
                                                imageVector = if (existingNote.isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(if (existingNote.isArchived) "إلغاء الأرشفة" else "أرشفة")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                onSoftDelete?.invoke(existingNote.id)
                                            },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("note_editor_delete_btn")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("حذف")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("تعديلات غير محفوظة", fontWeight = FontWeight.Bold) },
            text = { Text("توجد تعديلات لم يتم حفظها في هذه الملاحظة. هل تريد حفظها أم تجاهلها؟") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardConfirm = false
                        if (hasAnyContent) {
                            onSave(buildEditedNote())
                        } else {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("note_discard_save_btn")
                ) {
                    Text("حفظ وخروج")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            showDiscardConfirm = false
                            onDismiss()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("note_discard_confirm_btn")
                    ) {
                        Text("تجاهل")
                    }
                    TextButton(onClick = { showDiscardConfirm = false }) {
                        Text("متابعة")
                    }
                }
            }
        )
    }

    if (showReminderPicker) {
        NoteReminderPickerDialog(
            initialTimeMillis = reminderAt ?: (System.currentTimeMillis() + 60 * 60 * 1000L),
            onDismiss = { showReminderPicker = false },
            onConfirm = { chosenMillis ->
                reminderAt = chosenMillis
                showReminderPicker = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteReminderPickerDialog(
    initialTimeMillis: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val initialCal = remember(initialTimeMillis) {
        Calendar.getInstance().apply { timeInMillis = initialTimeMillis }
    }
    var step by remember { mutableIntStateOf(0) } // 0 = Date + quick presets, 1 = Time
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialTimeMillis)
    val timePickerState = rememberTimePickerState(
        initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
        initialMinute = initialCal.get(Calendar.MINUTE),
        is24Hour = false
    )

    if (step == 0) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                Button(onClick = { step = 1 }) {
                    Text("التالي: اختيار الوقت")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("إلغاء")
                }
            }
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AssistChip(
                        onClick = {
                            onConfirm(System.currentTimeMillis() + 60L * 60L * 1000L)
                        },
                        label = { Text("بعد ساعة", fontSize = 12.sp) }
                    )
                    AssistChip(
                        onClick = {
                            val cal = Calendar.getInstance().apply {
                                add(Calendar.DAY_OF_YEAR, 1)
                                set(Calendar.HOUR_OF_DAY, 9)
                                set(Calendar.MINUTE, 0)
                                set(Calendar.SECOND, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            onConfirm(cal.timeInMillis)
                        },
                        label = { Text("غداً 9 ص", fontSize = 12.sp) }
                    )
                }
                DatePicker(state = datePickerState)
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("اختيار وقت التذكير", fontWeight = FontWeight.Bold) },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timePickerState)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val selectedDateUtc = datePickerState.selectedDateMillis ?: System.currentTimeMillis()
                        val utcCal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = selectedDateUtc
                        }
                        val localCal = Calendar.getInstance().apply {
                            set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
                            set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
                            set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
                            set(Calendar.HOUR_OF_DAY, timePickerState.hour)
                            set(Calendar.MINUTE, timePickerState.minute)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        onConfirm(localCal.timeInMillis)
                    }
                ) {
                    Text("تأكيد التذكير")
                }
            },
            dismissButton = {
                TextButton(onClick = { step = 0 }) {
                    Text("رجوع للتاريخ")
                }
            }
        )
    }
}
