package com.rishitgoklani.hermes_front_mobile.data.avatar

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarFiles
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarLibrary
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarTraitReader
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarTraitSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarTraits
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarVoiceStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.GlbJson
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.StoredVoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** Per-avatar voices as one small JSON file (id -> [StoredVoice]); a corrupt file reads as empty and is rewritten on the next change. No Room migration needed. */
class FileAvatarVoiceStore(private val file: File) : AvatarVoiceStore {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val ser = MapSerializer(String.serializer(), StoredVoice.serializer())
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val changes: Flow<Unit> = _changes

    private fun read(): Map<String, StoredVoice> = runCatching { json.decodeFromString(ser, file.readText()) }.getOrDefault(emptyMap())
    private fun write(m: Map<String, StoredVoice>) { file.parentFile?.mkdirs(); val tmp = File(file.path + ".tmp"); tmp.writeText(json.encodeToString(ser, m)); if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() } }

    override suspend fun get(id: String): StoredVoice? = lock.withLock { read()[id] }
    override suspend fun put(id: String, voice: StoredVoice) { lock.withLock { write(read() + (id to voice)) }; _changes.tryEmit(Unit) }
    override suspend fun remove(id: String) { lock.withLock { write(read() - id) }; _changes.tryEmit(Unit) }
}

/** Reads the model JSON of an installed avatar (the optimized .vrm keeps the original names) for the voice classifier. */
class LibraryTraitSource(private val library: AvatarLibrary, private val files: AvatarFiles) : AvatarTraitSource {
    override suspend fun traits(id: String): AvatarTraits? {
        val bytes = files.read(id) ?: return null
        val entry = library.get(id)
        return AvatarTraitReader.read(GlbJson.text(bytes), entry?.name.orEmpty(), entry?.author.orEmpty())
    }
}
