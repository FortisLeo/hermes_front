package com.rishitgoklani.hermes_front_mobile.ui.avatar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarCatalogSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.ModelInstaller
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarEntry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarLibrary
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ImportProgress
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.RemoveAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.SelectAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.CatalogAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.CatalogCollection
import com.rishitgoklani.hermes_front_mobile.domain.avatar.InstallResult
import com.rishitgoklani.hermes_front_mobile.domain.avatar.OsaCatalog
import com.rishitgoklani.hermes_front_mobile.domain.avatar.VrmLicense
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MessageKind { Info, Success, Error }

data class AvatarLibraryState(
    val collections: List<CatalogCollection> = emptyList(),
    val collection: CatalogCollection? = null,
    val query: String = "",
    val avatars: List<CatalogAvatar> = emptyList(),
    val loading: Boolean = false,
    val installingId: String? = null,
    /** Installed avatars (from Room) and the slot being shown. */
    val installed: List<AvatarEntry> = emptyList(),
    val activeSlot: AvatarSlot = AvatarSlot.Eyes,
    /** Import/optimize progress while a model is being added. */
    val progress: ImportProgress? = null,
    /** One-shot result line for the user ("Using 'Devil'", "Model rejected: …"). */
    val message: String? = null,
    /** Error messages stay on screen until dismissed; success/info messages fade on their own. */
    val messageKind: MessageKind = MessageKind.Info,
    /** False until the first read of the Room library, so the empty call-to-action does not flash while loading. */
    val libraryReady: Boolean = false,
    /** Voice shown per installed avatar id (see AvatarVoiceResolver). */
    val voices: Map<String, VoiceChoice> = emptyMap(),
) {
    /** The empty-library call-to-action (Upload / Catalog) is shown only once we know the library is empty and nothing is being imported. */
    val showEmptyLibrary: Boolean get() = libraryReady && installed.isEmpty() && installingId == null
    val importing: Boolean get() = installingId != null
    /** Entries that still need a retry or removal. */
    val brokenCount: Int get() = installed.count { it.status == AvatarStatus.BROKEN }
    val messageIsError: Boolean get() = message != null && messageKind == MessageKind.Error
    val shown: List<CatalogAvatar> get() = OsaCatalog.search(avatars, query)
}

/** The voice an avatar has: [archetype] in effect, [chosen] = the user picked it (false = detected automatically). */
data class VoiceChoice(val archetype: com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype, val chosen: Boolean, val personality: String = "", val written: Boolean = false)

/** Browse the OpenSourceAvatars catalog and install a model, either from the catalog or from a picked file. */
class AvatarLibraryViewModel(
    private val source: AvatarCatalogSource, private val installer: ModelInstaller, private val library: AvatarLibrary, private val active: ActiveSlotStore,
    private val select: SelectAvatar, private val remove: RemoveAvatar,
    private val voices: com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarVoiceResolver? = null,
    /** Plays a short sample of [VoiceProfile] on the phone's own speaker (Android TTS). */
    private val preview: (com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile, String) -> Unit = { _, _ -> },
) : ViewModel() {
    private val _state = MutableStateFlow(AvatarLibraryState())
    val state: StateFlow<AvatarLibraryState> = _state
    init {
        viewModelScope.launch { library.entries().collect { list -> _state.update { it.copy(installed = list, libraryReady = true) }; refreshVoices(list.map { it.id }) } }
        viewModelScope.launch { active.slot().collect { slot -> _state.update { it.copy(activeSlot = slot) } } }
    }
    private suspend fun refreshVoices(ids: List<String>) {
        val r = voices ?: return
        val map = ids.associateWith { id -> r.describe(id).let { (a, chosen) -> r.personality(id).let { (text, written) -> VoiceChoice(a, chosen, text, written) } } }
        _state.update { it.copy(voices = map) }
    }

    /** [archetype] null = automatic again. */
    fun setVoice(id: String, archetype: com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype?) {
        val r = voices ?: return
        viewModelScope.launch { r.setOverride(id, archetype); refreshVoices(_state.value.installed.map { it.id }) }
    }

    /** Blank or null goes back to the automatic personality. */
    fun setPersonality(id: String, text: String?) {
        val r = voices ?: return
        viewModelScope.launch { r.setPersonality(id, text); refreshVoices(_state.value.installed.map { it.id }) }
    }

    fun previewVoice(id: String) {
        val r = voices ?: return
        viewModelScope.launch { r.profile(AvatarSlot.Model(id))?.let { preview(it, "Hi! This is how I sound.") } }
    }

    private val thumbs = object : LinkedHashMap<String, ByteArray?>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray?>) = size > 80 }

    /** Loads the collection list (and the first collection) once; call again to retry after an error. */
    fun load() {
        if (_state.value.loading || _state.value.collections.isNotEmpty()) return
        _state.update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            try {
                val cols = source.collections()
                _state.update { it.copy(collections = cols, loading = false, message = if (cols.isEmpty()) "Catalog is empty" else null, messageKind = MessageKind.Info) }
                cols.firstOrNull()?.let { select(it) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { _state.update { it.copy(loading = false, message = "Catalog unavailable: ${e.message ?: "no network"}", messageKind = MessageKind.Error) } }
        }
    }

    fun select(c: CatalogCollection) {
        _state.update { it.copy(collection = c, avatars = emptyList(), loading = true, message = null) }
        viewModelScope.launch {
            try { val list = source.avatars(c); _state.update { if (it.collection == c) it.copy(avatars = list, loading = false) else it } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { _state.update { it.copy(loading = false, message = "Could not load ${c.name}: ${e.message ?: "no network"}", messageKind = MessageKind.Error) } }
        }
    }

    fun onQuery(q: String) = _state.update { it.copy(query = q) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    fun install(a: CatalogAvatar) {
        if (_state.value.installingId != null) return
        _state.update { it.copy(installingId = a.id, message = null) }
        viewModelScope.launch {
            val out = try { report(a.name, installer.install(source.download(a.modelUrl), true, a.name, AvatarSource.CATALOG, ::onProgress)) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Outcome("Download failed: ${e.message ?: "no network"}", MessageKind.Error) }
            _state.update { it.copy(installingId = null, progress = null, message = out.text, messageKind = out.kind) }
        }
    }

    /** A file the user picked on the phone. [bytes] is null when it could not be read. */
    fun importFile(name: String, bytes: ByteArray?) {
        if (bytes == null) { _state.update { it.copy(message = "Could not read $name", messageKind = MessageKind.Error) }; return }
        if (bytes.size > VrmLicense.MAX_BYTES) { _state.update { it.copy(message = "Model rejected: larger than 50 MB", messageKind = MessageKind.Error) }; return }
        viewModelScope.launch {
            _state.update { it.copy(installingId = IMPORT_ID, message = null) }
            val out = try { report(name, installer.install(bytes, false, name.removeSuffix(".vrm").removeSuffix(".VRM"), AvatarSource.UPLOAD, ::onProgress)) } catch (e: CancellationException) { throw e } catch (e: Exception) { Outcome("Import failed: ${e.message ?: "unknown error"}", MessageKind.Error) }
            _state.update { it.copy(installingId = null, progress = null, message = out.text, messageKind = out.kind) }
        }
    }

    /** Preview image bytes for a catalog entry, cached in memory. */
    suspend fun thumbnail(url: String): ByteArray? {
        if (url.isEmpty()) return null
        synchronized(thumbs) { if (thumbs.containsKey(url)) return thumbs[url] }
        val b = source.thumbnail(url)
        if (b != null) synchronized(thumbs) { thumbs[url] = b }
        return b
    }

    private fun onProgress(p: ImportProgress) { _state.update { it.copy(progress = p) } }

    /** Show this slot (an installed avatar, or the eyes). */
    fun use(slot: AvatarSlot) { viewModelScope.launch { select(slot) } }
    /** A model marked BROKEN (the app died while it was loading) can be tried again: it becomes PENDING and is shown; if the app dies again it is marked BROKEN again. */
    fun retry(id: String) { val name = nameOf(id); viewModelScope.launch { library.setStatus(id, AvatarStatus.PENDING); select(AvatarSlot.Model(id)); _state.update { it.copy(message = "Trying '$name' again", messageKind = MessageKind.Info) } } }
    fun removeAvatar(id: String) { val name = nameOf(id); viewModelScope.launch { remove(id); _state.update { it.copy(message = "Removed '$name'", messageKind = MessageKind.Success) } } }
    private fun nameOf(id: String) = _state.value.installed.firstOrNull { it.id == id }?.name ?: "avatar" 
    fun rename(id: String, name: String) { viewModelScope.launch { library.rename(id, name) } }

    private class Outcome(val text: String, val kind: MessageKind)
    private fun report(name: String, r: InstallResult) = when (r) {
        is InstallResult.Installed -> Outcome("Using '${r.info.title.ifEmpty { name }}' (${r.info.license})", MessageKind.Success)
        is InstallResult.Rejected -> Outcome("Model rejected: ${r.reason}", MessageKind.Error)
    }

    private companion object { const val IMPORT_ID = "__import__" }
}
