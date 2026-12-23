package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.NoteEntity
import com.example.data.model.NoteFilter
import com.example.ui.MainViewModel
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import com.example.ui.components.rememberWidthClass
import com.example.util.NoteChecklistHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotesDialog(
    viewModel: MainViewModel,
    initialOpenNoteId: String? = null,
    onInitialNoteHandled: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val notes by viewModel.notesList.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.notesFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.notesSearchQuery.collectAsStateWithLifecycle()
    val notesLimit by viewModel.notesLimit.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var quickNoteText by remember { mutableStateOf("") }
    var editingNote by remember { mutableStateOf<NoteEntity?>(null) }
    var isCreatingNewNote by remember { mutableStateOf(false) }

    val widthClass = rememberWidthClass()
    val isCompact = widthClass == WidthClass.COMPACT
    val gridColumns = when (widthClass) {
        WidthClass.COMPACT -> 2
        WidthClass.MEDIUM -> 2
        WidthClass.EXPANDED -> 3
    }

    val notificationsPermitted = remember {
        viewModel.autoBackupManager.isNotificationPermissionGranted()
    }

    // Automatically purge trash notes older than 30 days on open
    LaunchedEffect(Unit) {
        viewModel.purgeExpiredTrashNotes()
        viewModel.refreshDueNoteReminderStatus()
    }

    // Open specific note when launched from reminder notification
    LaunchedEffect(initialOpenNoteId, currentUser?.id) {
        if (!initialOpenNoteId.isNullOrBlank() && currentUser != null) {
            val targetNote = viewModel.getNoteByIdForCurrentUser(initialOpenNoteId)
            if (targetNote != null) {
                editingNote = targetNote
                isCreatingNewNote = false
            }
            onInitialNoteHandled()
        }
    }

    fun submitQuickNote() {
        val trimmed = quickNoteText.trim()
        if (trimmed.isNotBlank()) {
            viewModel.quickAddNote(trimmed)
            quickNoteText = ""
        }
    }

    val notesGridState = rememberLazyGridState()
    val notesFabVisible = rememberFabVisibility(notesGridState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = !isCompact)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = if (isCompact) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                modifier = if (isCompact) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .fillMaxWidth()
                        .dialogMaxWidth(720.dp)
                        .fillMaxHeight(0.92f)
                }
                    .testTag("notes_dialog")
            ) {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    contentWindowInsets = if (isCompact) WindowInsets.safeDrawing else WindowInsets(0),
                    containerColor = MaterialTheme.colorScheme.surface,
                    floatingActionButton = {
                        if (selectedFilter != NoteFilter.TRASH) {
                            FabSafeAnimatedVisibility(visible = notesFabVisible) {
                                FloatingActionButton(
                                    onClick = {
                                        editingNote = null
                                        isCreatingNewNote = true
                                    },
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.testTag("notes_fab")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "إضافة ملاحظة جديدة"
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Header Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.StickyNote2,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column {
                                    Text(
                                        text = "الملاحظات",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${notes.size} ملاحظة • ${selectedFilter.labelAr}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("notes_close_btn")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "إغلاق الملاحظات")
                            }
                        }

                        // Quick Note Input at the Top (Type + Enter to save)
                        if (selectedFilter != NoteFilter.TRASH && selectedFilter != NoteFilter.ARCHIVED) {
                            OutlinedTextField(
                                value = quickNoteText,
                                onValueChange = { quickNoteText = it },
                                placeholder = { Text("ملاحظة سريعة... اكتب واضغط Enter للحفظ") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Bolt,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                trailingIcon = {
                                    if (quickNoteText.isNotBlank()) {
                                        IconButton(
                                            onClick = { submitQuickNote() },
                                            modifier = Modifier.testTag("notes_quick_save_btn")
                                        ) {
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = "حفظ الملاحظة السريعة",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submitQuickNote() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyUp &&
                                            (event.key == Key.Enter || event.key == Key.NumPadEnter)
                                        ) {
                                            submitQuickNote()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .testTag("notes_quick_input")
                            )
                        }

                        // Search Bar (SQL LIKE with 250ms debounce)
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { viewModel.setNotesSearchQuery(it) },
                            placeholder = { Text("ابحث في العنوان أو المحتوى...") },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.setNotesSearchQuery("") }) {
                                        Icon(Icons.Default.Clear, contentDescription = "مسح البحث")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("notes_search")
                        )

                        // Filter Chips Row
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(NoteFilter.entries, key = { it.name }) { filter ->
                                FilterChip(
                                    selected = selectedFilter == filter,
                                    onClick = { viewModel.setNotesFilter(filter) },
                                    label = { Text(filter.labelAr) },
                                    leadingIcon = {
                                        val icon = when (filter) {
                                            NoteFilter.ALL -> Icons.Default.Notes
                                            NoteFilter.PINNED -> Icons.Default.PushPin
                                            NoteFilter.CHECKLIST -> Icons.Default.Checklist
                                            NoteFilter.ARCHIVED -> Icons.Default.Archive
                                            NoteFilter.TRASH -> Icons.Default.Delete
                                        }
                                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    modifier = Modifier.testTag("notes_filter_${filter.name}")
                                )
                            }
                        }

                        // Trash 30-day notice
                        if (selectedFilter == NoteFilter.TRASH) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.AutoDelete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "تُحذف الملاحظات في سلة المحذوفات نهائياً تلقائياً بعد 30 يوماً.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        // Notes Grid or Empty State
                        if (notes.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = when (selectedFilter) {
                                            NoteFilter.TRASH -> Icons.Default.DeleteOutline
                                            NoteFilter.ARCHIVED -> Icons.Default.Archive
                                            NoteFilter.PINNED -> Icons.Default.PushPin
                                            NoteFilter.CHECKLIST -> Icons.Default.Checklist
                                            NoteFilter.ALL -> Icons.Default.StickyNote2
                                        },
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.size(52.dp)
                                    )
                                    Text(
                                        text = if (searchQuery.isNotBlank()) {
                                            "لا توجد ملاحظات مطابقة للبحث"
                                        } else {
                                            when (selectedFilter) {
                                                NoteFilter.ALL -> "لا توجد ملاحظات بعد — اكتب ملاحظة سريعة أو اضغط +"
                                                NoteFilter.PINNED -> "لا توجد ملاحظات مثبّتة"
                                                NoteFilter.CHECKLIST -> "لا توجد قوائم مهام بعد"
                                                NoteFilter.ARCHIVED -> "الأرشيف فارغ"
                                                NoteFilter.TRASH -> "سلة المحذوفات فارغة"
                                            }
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            val now = System.currentTimeMillis()
                            LazyVerticalGrid(
                                state = notesGridState,
                                columns = GridCells.Fixed(gridColumns),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(
                                    bottom = if (selectedFilter != NoteFilter.TRASH) fabSafeBottomPadding() else 16.dp
                                )
                            ) {
                                items(notes, key = { it.id }) { note ->
                                    NoteGridCard(
                                        note = note,
                                        currentUserId = currentUser?.id.orEmpty(),
                                        nowMillis = now,
                                        isTrashView = selectedFilter == NoteFilter.TRASH,
                                        onClick = {
                                            editingNote = note
                                            isCreatingNewNote = false
                                        },
                                        onRestore = { viewModel.restoreNote(note.id) },
                                        onDeleteForever = { viewModel.deleteNotePermanently(note.id) }
                                    )
                                }

                                if (notes.size >= notesLimit) {
                                    item(span = { GridItemSpan(gridColumns) }) {
                                        OutlinedButton(
                                            onClick = { viewModel.loadMoreNotes() },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 4.dp)
                                                .testTag("notes_load_more_btn")
                                        ) {
                                            Text("عرض المزيد (+100)")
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

    val activeUser = currentUser
    if ((isCreatingNewNote || editingNote != null) && activeUser != null) {
        NoteEditorDialog(
            existingNote = if (isCreatingNewNote) null else editingNote,
            currentUser = activeUser,
            notificationsPermitted = notificationsPermitted,
            onSave = { updatedNote ->
                viewModel.saveNote(updatedNote) { success, _ ->
                    if (success) {
                        editingNote = null
                        isCreatingNewNote = false
                    }
                }
            },
            onArchiveToggle = { id ->
                viewModel.toggleNoteArchive(id) {
                    editingNote = null
                    isCreatingNewNote = false
                }
            },
            onSoftDelete = { id ->
                viewModel.softDeleteNote(id) {
                    editingNote = null
                    isCreatingNewNote = false
                }
            },
            onRestore = { id ->
                viewModel.restoreNote(id)
                editingNote = null
                isCreatingNewNote = false
            },
            onDeletePermanently = { id ->
                viewModel.deleteNotePermanently(id)
                editingNote = null
                isCreatingNewNote = false
            },
            onDismiss = {
                editingNote = null
                isCreatingNewNote = false
            }
        )
    }
}

@Composable
private fun NoteGridCard(
    note: NoteEntity,
    currentUserId: String,
    nowMillis: Long,
    isTrashView: Boolean,
    onClick: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val bgColor = noteCardContainerColor(note.colorKey)
    val checklistItems = remember(note.isChecklist, note.checklistJson) {
        if (note.isChecklist) NoteChecklistHelper.parseChecklist(note.checklistJson) else emptyList()
    }
    val dateText = remember(note.updatedAt) {
        SimpleDateFormat("dd/MM HH:mm", Locale("ar")).format(Date(note.updatedAt))
    }
    val isReminderDue = note.reminderAt != null && note.reminderAt <= nowMillis && !note.isArchived && note.deletedAt == null

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(
            width = if (note.isPinned) 1.5.dp else 1.dp,
            color = if (note.isPinned) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("note_card_${note.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Top badges row: Title + Pin icon
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = note.title.ifBlank { if (note.isChecklist) "قائمة مهام" else "ملاحظة" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (note.isPinned) {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = "مثبّتة",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .size(16.dp)
                    )
                }
            }

            // Content Preview OR Checklist Preview + Progress
            if (note.isChecklist) {
                val (doneCount, totalCount) = NoteChecklistHelper.progressOf(checklistItems)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "$doneCount/$totalCount",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                checklistItems.take(3).forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (item.done) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                            contentDescription = null,
                            tint = if (item.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                        )
                    }
                }
            } else if (note.content.isNotBlank()) {
                Text(
                    text = note.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Metadata chips (Shared, Reminder)
            if (note.isShared || note.reminderAt != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (note.isShared) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    Icons.Default.Group,
                                    contentDescription = "مشتركة",
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = if (note.ownerUserId == currentUserId) "مشتركة" else note.ownerName.ifBlank { "مشتركة" },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (note.reminderAt != null && !isTrashView) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isReminderDue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    Icons.Default.Alarm,
                                    contentDescription = "تذكير",
                                    modifier = Modifier.size(12.dp),
                                    tint = if (isReminderDue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = if (isReminderDue) "مستحق" else "تذكير",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isReminderDue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // Footer: Date (or Trash quick buttons)
            Text(
                text = dateText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )

            if (isTrashView) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilledTonalButton(
                        onClick = onRestore,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp)
                            .testTag("note_restore_${note.id}")
                    ) {
                        Text("استرجاع", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = onDeleteForever,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp)
                            .testTag("note_delete_forever_${note.id}")
                    ) {
                        Text("حذف نهائي", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
