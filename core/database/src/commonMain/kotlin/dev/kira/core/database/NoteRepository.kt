package dev.kira.core.database

import dev.kira.core.database.db.Checklist_item
import dev.kira.core.database.db.Note
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Space-scoped notes and checklists repository (T-R1-TOOL-01). */
class NoteRepository internal constructor(private val store: KiraStore) {
    fun createNote(spaceId: String, title: String, body: String = "", pinned: Boolean = false): Note = store.write {
        val id = newId()
        db.noteQueries.insertNote(id, spaceId, title.trim(), body, if (pinned) 1L else 0L, now, identity.lineageId, identity.epoch)
        event(spaceId, "note", id, "create", buildJsonObject { put("title", title.trim()) })
        db.noteQueries.getNote(id).executeAsOne()
    }

    fun getNote(id: String): Note? = store.db.noteQueries.getNote(id).executeAsOneOrNull()

    fun getNoteIncludingTrashed(id: String): Note? = store.db.noteQueries.getNoteIncludingTrashed(id).executeAsOneOrNull()

    fun listNotes(spaceId: String, limit: Long = 100): List<Note> =
        store.db.noteQueries.listNotesInSpace(spaceId, limit).executeAsList()

    fun listTrashedNotes(spaceId: String): List<Note> =
        store.db.noteQueries.listTrashedNotesInSpace(spaceId).executeAsList()

    fun updateNote(id: String, title: String, body: String): Note = store.write {
        val old = requireNotNull(db.noteQueries.getNote(id).executeAsOneOrNull()) { "no note $id" }
        db.noteQueries.updateNote(title.trim(), body, now, id)
        event(old.space_id, "note", id, "update")
        db.noteQueries.getNote(id).executeAsOne()
    }

    /** Soft-deletes a note into 7-day Recently Deleted trash while keeping checklist items intact for restore. */
    fun deleteNote(id: String): Boolean = store.write {
        val old = db.noteQueries.getNote(id).executeAsOneOrNull() ?: return@write false
        db.noteQueries.trashNote(now, id)
        event(old.space_id, "note", id, "trash")
        true
    }

    fun restoreNote(spaceId: String, id: String): Note? = store.write {
        val old = db.noteQueries.getNoteIncludingTrashed(id).executeAsOneOrNull() ?: return@write null
        if (old.space_id != spaceId || old.deleted_at == null) return@write null
        db.noteQueries.restoreNote(now, id)
        event(old.space_id, "note", id, "restore")
        db.noteQueries.getNote(id).executeAsOneOrNull()
    }

    fun hardDeleteNote(id: String): Boolean = store.write {
        val old = db.noteQueries.getNoteIncludingTrashed(id).executeAsOneOrNull() ?: return@write false
        db.noteQueries.deleteChecklistForNote(id)
        db.noteQueries.deleteNote(id)
        recordDeletionTombstone("note", id)
        event(old.space_id, "note", id, "delete")
        true
    }

    fun purgeExpiredTrash(cutoffMillis: Long): Int = store.write {
        val expired = db.noteQueries.listExpiredTrashedNotes(cutoffMillis).executeAsList()
        expired.count { hardDeleteNote(it.id) }
    }

    fun addChecklistItem(spaceId: String, noteId: String, text: String, position: Long = 0L): Checklist_item = store.write {
        val note = requireNotNull(db.noteQueries.getNote(noteId).executeAsOneOrNull()) { "no note $noteId" }
        require(note.space_id == spaceId) { "note not in space" }
        val id = newId()
        db.noteQueries.insertChecklistItem(id, spaceId, noteId, text.trim(), 0L, position, now, identity.lineageId, identity.epoch)
        event(spaceId, "checklist_item", id, "create", buildJsonObject { put("note_id", noteId) })
        db.noteQueries.listChecklistForNote(noteId).executeAsList().first { it.id == id }
    }

    fun listChecklist(noteId: String): List<Checklist_item> =
        store.db.noteQueries.listChecklistForNote(noteId).executeAsList()

    /** Loads all checklist items for every note in [spaceId] in one query (eliminates N+1 per-note queries). */
    fun listChecklistForSpace(spaceId: String): Map<String, List<Checklist_item>> =
        store.db.noteQueries.listChecklistForSpace(spaceId).executeAsList().groupBy { it.note_id }

    /**
     * Marks [itemId] done or open only when it belongs to [spaceId] (Issue #130). Returns false, with no row changed and
     * no event written, for an unknown item or one owned by another Space.
     */
    fun setChecklistDone(spaceId: String, itemId: String, done: Boolean): Boolean = store.write {
        db.noteQueries.toggleChecklistItem(if (done) 1L else 0L, now, itemId, spaceId)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) return@write false
        event(spaceId, "checklist_item", itemId, "toggle", buildJsonObject { put("done", done) })
        true
    }
}
