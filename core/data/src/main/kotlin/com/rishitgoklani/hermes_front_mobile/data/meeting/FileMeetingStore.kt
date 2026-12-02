package com.rishitgoklani.hermes_front_mobile.data.meeting

import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingNote
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** One JSON file per meeting in app-private storage (not backed up). A damaged file is skipped, never fatal. */
class FileMeetingStore(private val dir: File) : MeetingStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val notes = MutableStateFlow<List<MeetingNote>>(emptyList())
    override val changes: Flow<List<MeetingNote>> = notes.onStart { all() }

    private fun read(): List<MeetingNote> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f -> runCatching { json.decodeFromString(MeetingNote.serializer(), f.readText()) }.getOrNull() }.sortedByDescending { it.startedAt }

    override suspend fun all(): List<MeetingNote> = withContext(Dispatchers.IO) { lock.withLock { read().also { notes.value = it } } }

    override suspend fun save(note: MeetingNote) = withContext(Dispatchers.IO) {
        lock.withLock {
            dir.mkdirs()
            val tmp = File(dir, "${safe(note.id)}.tmp"); tmp.writeText(json.encodeToString(MeetingNote.serializer(), note))
            val target = File(dir, "${safe(note.id)}.json")
            if (!tmp.renameTo(target)) { target.writeText(tmp.readText()); tmp.delete() }
            notes.value = read()
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) { lock.withLock { File(dir, "${safe(id)}.json").delete().also { notes.value = read() } } }

    private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "note" }
}
