package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarVoiceStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.StoredVoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

class FakeAvatarVoiceStore : AvatarVoiceStore {
    val map = mutableMapOf<String, StoredVoice>()
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    override val changes: Flow<Unit> = _changes
    override suspend fun get(id: String) = map[id]
    override suspend fun put(id: String, voice: StoredVoice) { map[id] = voice; _changes.tryEmit(Unit) }
    override suspend fun remove(id: String) { map.remove(id); _changes.tryEmit(Unit) }
}
