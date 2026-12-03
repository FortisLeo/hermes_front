package com.rishitgoklani.hermes_front_mobile.data.eval

import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalProfile
import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalStore
import java.io.File

/** [EvalStore] as one line ("profile millis") in the app's private storage; it exists only while an eval run is open. */
class FileEvalStore(private val file: File) : EvalStore {
    override fun save(profile: EvalProfile, atMs: Long) { file.parentFile?.mkdirs(); file.writeText("${profile.name} $atMs") }
    override fun clear() { file.delete() }
    override fun load(): Pair<EvalProfile, Long>? = runCatching {
        val (p, at) = file.readText().trim().split(' ')
        EvalProfile.parse(p) to at.toLong()
    }.getOrNull()
}
