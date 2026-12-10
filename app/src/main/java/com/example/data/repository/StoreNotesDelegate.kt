package com.example.data.repository

import com.example.data.local.AppDatabase
import com.example.data.model.NoteColorKey
import com.example.data.model.NoteEntity
import com.example.data.model.NoteFilter
import com.example.data.model.UserEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Internal domain delegate for Private & Shared Notes extracted from StoreRepository.
 * Enforces per-user note ownership privacy rules verbatim.
 */
internal class StoreNotesDelegate(
    private val db: AppDatabase
) {
    fun observeNotes(
        userId: String,
        filter: NoteFilter,
        query: String,
        limit: Int = 100
    ): Flow<List<NoteEntity>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return db.noteDao().queryNotes(
            userId = userId,
            filter = filter.name,
            query = query.trim(),
            limit = limit.coerceAtLeast(1)
        )
    }

    suspend fun queryNotesSync(
        userId: String,
        filter: NoteFilter,
        query: String = "",
        limit: Int = 100
    ): List<NoteEntity> {
        if (userId.isBlank()) return emptyList()
        return db.noteDao().queryNotesSync(
            userId = userId,
            filter = filter.name,
            query = query.trim(),
            limit = limit.coerceAtLeast(1)
        )
    }

    fun observeDueRemindersCount(userId: String, now: Long): Flow<Int> {
        if (userId.isBlank()) return flowOf(0)
        return db.noteDao().countDueReminders(userId, now)
    }

    suspend fun getNoteByIdForUser(noteId: String, userId: String): NoteEntity? {
        if (userId.isBlank()) return null
        val note = db.noteDao().getNoteById(noteId) ?: return null
        // Strict privacy: private notes are ONLY visible to their owner (even ADMIN cannot view them)
        if (!note.isShared && note.ownerUserId != userId) return null
        // Deleted notes are only visible to their owner in Trash
        if (note.deletedAt != null && note.ownerUserId != userId) return null
        return note
    }

    suspend fun saveNote(note: NoteEntity, actor: UserEntity): NoteEntity {
        val now = System.currentTimeMillis()
        val existing = db.noteDao().getNoteById(note.id)
        if (existing != null && existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val normalizedColor = NoteColorKey.fromKey(note.colorKey).name
        val effectiveReminder = if (note.isArchived || note.deletedAt != null) null else note.reminderAt
        val toSave = if (existing == null) {
            note.copy(
                colorKey = normalizedColor,
                ownerUserId = actor.id,
                ownerName = actor.fullName.ifBlank { actor.username },
                reminderAt = effectiveReminder,
                createdAt = if (note.createdAt > 0L) note.createdAt else now,
                updatedAt = now
            )
        } else {
            note.copy(
                colorKey = normalizedColor,
                ownerUserId = existing.ownerUserId,
                ownerName = existing.ownerName.ifBlank { actor.fullName.ifBlank { actor.username } },
                reminderAt = effectiveReminder,
                createdAt = existing.createdAt,
                updatedAt = now
            )
        }
        db.noteDao().insertNote(toSave)
        return toSave
    }

    suspend fun toggleNotePin(noteId: String, actor: UserEntity): NoteEntity {
        val existing = db.noteDao().getNoteById(noteId)
            ?: throw IllegalStateException("الملاحظة غير موجودة")
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val updated = existing.copy(
            isPinned = !existing.isPinned,
            updatedAt = System.currentTimeMillis()
        )
        db.noteDao().updateNote(updated)
        return updated
    }

    suspend fun toggleNoteArchive(noteId: String, actor: UserEntity): NoteEntity {
        val existing = db.noteDao().getNoteById(noteId)
            ?: throw IllegalStateException("الملاحظة غير موجودة")
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val newArchived = !existing.isArchived
        val updated = existing.copy(
            isArchived = newArchived,
            isPinned = if (newArchived) false else existing.isPinned,
            reminderAt = if (newArchived) null else existing.reminderAt,
            updatedAt = System.currentTimeMillis()
        )
        db.noteDao().updateNote(updated)
        return updated
    }

    suspend fun softDeleteNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه حذفها")
        }
        db.noteDao().softDeleteNote(id = noteId, deletedAt = now, updatedAt = now)
    }

    suspend fun restoreNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه استرجاعها")
        }
        db.noteDao().restoreNote(id = noteId, updatedAt = now)
    }

    suspend fun deleteNotePermanently(noteId: String, actor: UserEntity) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه حذفها نهائياً")
        }
        db.noteDao().deleteNotePermanently(noteId)
    }

    suspend fun purgeExpiredTrashNotes(
        now: Long = System.currentTimeMillis(),
        retentionDays: Long = 30L
    ): Int {
        val cutoff = now - (retentionDays * 24L * 60L * 60L * 1000L)
        return db.noteDao().purgeExpiredTrash(cutoff)
    }
}
