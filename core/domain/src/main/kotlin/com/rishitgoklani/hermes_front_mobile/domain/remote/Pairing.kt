package com.rishitgoklani.hermes_front_mobile.domain.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What one pairing string carries; any part may be missing. [toString] never shows the secrets. */
data class PairingData(val relayUrl: String = "", val hermesUrl: String = "", val apiKey: String = "", val token: String = "") {
    override fun toString() = "PairingData(relayUrl=$relayUrl, hermesUrl=$hermesUrl, apiKey=${if (apiKey.isEmpty()) "none" else "***"}, token=${if (token.isEmpty()) "none" else "***"})"
}

/** `deskbot1:` followed by base64url JSON `{"relay","hermes","key","token"}`, as `deskbot_relay.py pair` prints it. */
object PairingString {
    const val PREFIX = "deskbot1:"
    private const val MAX = 4096

    /** The failure message is written for the user and never repeats what was pasted. */
    fun parse(text: String): Result<PairingData> {
        // Terminals wrap long lines: white space inside the paste is not part of the string.
        val s = text.filterNot { it.isWhitespace() }
        fun bad(why: String) = Result.failure<PairingData>(IllegalArgumentException(why))
        if (!s.startsWith(PREFIX)) return bad("That is not a Deskbot pairing string. It starts with $PREFIX")
        if (s.length > MAX) return bad("That pairing string is too long.")
        val fields = runCatching { Json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(s.removePrefix(PREFIX)))) as JsonObject }.getOrNull()
            ?: return bad("That pairing string is damaged. Copy all of it again.")
        fun f(k: String) = (fields[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val data = PairingData(f("relay"), f("hermes"), f("key"), f("token"))
        return if (data == PairingData()) bad("That pairing string is empty.") else Result.success(data)
    }
}
