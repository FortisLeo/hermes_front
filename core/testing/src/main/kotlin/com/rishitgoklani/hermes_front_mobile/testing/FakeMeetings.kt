package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.meeting.ContinuousTranscriber
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingNote
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingStore
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MicOwner
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

class FakeTranscriber : ContinuousTranscriber {
    private val said = Channel<String>(Channel.UNLIMITED)
    fun say(text: String) { said.trySend(text) }
    override fun phrases() = said.receiveAsFlow()
}

class FakeMeetingStore : MeetingStore {
    override val changes = MutableStateFlow<List<MeetingNote>>(emptyList())
    override suspend fun all() = changes.value
    override suspend fun save(note: MeetingNote) { changes.value = listOf(note) + changes.value.filterNot { it.id == note.id } }
    override suspend fun delete(id: String): Boolean { val before = changes.value.size; changes.value = changes.value.filterNot { it.id == id }; return changes.value.size < before }
}

class FakeMicOwner : MicOwner {
    var held = false
    override suspend fun acquire() { held = true }
    override fun release() { held = false }
}
