package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.sqrt

/**
 * What a VRM model says about the character it shows, gathered for [AvatarVoiceClassifier]: its names (title, library name, author),
 * the names of its parts (nodes, meshes, materials, images, expressions) and two body measures from the rest pose.
 * [headHeight] is head bone above the feet and [shoulderWidth] the distance between the upper arms, both in model units (null when the bones are missing).
 */
data class AvatarTraits(
    val names: List<String> = emptyList(),
    val author: String = "",
    val nodes: List<String> = emptyList(),
    val meshes: List<String> = emptyList(),
    val materials: List<String> = emptyList(),
    val images: List<String> = emptyList(),
    val expressions: List<String> = emptyList(),
    val textureCount: Int = 0,
    val headHeight: Float? = null,
    val shoulderWidth: Float? = null,
) {
    /** Shoulder width over standing height: stylised slim figures sit near 0.15, adult men near 0.24, bulky mascots above 0.3. Scale-free. */
    val shoulderRatio: Float? get() = if (headHeight != null && shoulderWidth != null && headHeight > 0.01f) shoulderWidth / headHeight else null
}

/** The JSON chunk of a GLB file (a .vrm is a GLB), or null when the bytes are not a GLB. */
object GlbJson {
    fun text(glb: ByteArray): String? {
        if (glb.size < 20 || String(glb, 0, 4, Charsets.US_ASCII) != "glTF") return null
        val len = le(glb, 12)
        if (len <= 0 || 20 + len > glb.size || String(glb, 16, 4, Charsets.US_ASCII) != "JSON") return null
        return String(glb, 20, len, Charsets.UTF_8)
    }
    /** Little-endian Int at [o]: GLB headers are little-endian. */
    fun le(b: ByteArray, o: Int): Int = (b[o].toInt() and 255) or (b[o + 1].toInt() and 255 shl 8) or (b[o + 2].toInt() and 255 shl 16) or (b[o + 3].toInt() and 255 shl 24)
}

/** Reads [AvatarTraits] from the glTF JSON of a VRM 0.x or 1.0 model. Never throws: an unreadable model gives traits with just the names. */
object AvatarTraitReader {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** [libraryName] is the name the app shows (often the file name, possibly %-encoded); [libraryAuthor] the author recorded at import. */
    fun read(gltfJson: String?, libraryName: String = "", libraryAuthor: String = ""): AvatarTraits {
        val names = listOf(decode(libraryName))
        val root = gltfJson?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return AvatarTraits(names.filter { it.isNotBlank() }, libraryAuthor)
        val ext = root.obj("extensions"); val v0 = ext?.obj("VRM"); val v1 = ext?.obj("VRMC_vrm")
        val meta = v0?.obj("meta") ?: v1?.obj("meta")
        val title = meta?.str("title") ?: meta?.str("name") ?: ""
        val author = meta?.str("author") ?: (meta?.get("authors") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(", ") ?: libraryAuthor
        val nodes = root.arr("nodes")
        val expressions = if (v0 != null) v0.obj("blendShapeMaster")?.arr("blendShapeGroups")?.flatMap { g -> listOfNotNull((g as? JsonObject)?.str("name"), (g as? JsonObject)?.str("presetName")) }?.distinct().orEmpty()
            else v1?.obj("expressions")?.let { e -> e.obj("preset")?.keys.orEmpty() + e.obj("custom")?.keys.orEmpty() }?.toList().orEmpty()
        val bones = humanBones(v0, v1)
        val world = WorldPositions(nodes)
        val head = bones["head"]?.let(world::of); val feet = listOfNotNull(bones["leftFoot"]?.let(world::of), bones["rightFoot"]?.let(world::of))
        val lArm = bones["leftUpperArm"]?.let(world::of); val rArm = bones["rightUpperArm"]?.let(world::of)
        return AvatarTraits(
            names = (names + title).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            author = author.ifBlank { libraryAuthor },
            nodes = names(nodes), meshes = names(root.arr("meshes")), materials = names(root.arr("materials")), images = names(root.arr("images")),
            expressions = expressions, textureCount = root.arr("textures")?.size ?: 0,
            headHeight = head?.let { h -> h[1] - (if (feet.isEmpty()) 0f else minOf(0f, feet.minOf { it[1] })) },
            shoulderWidth = if (lArm != null && rArm != null) dist(lArm, rArm) else null,
        )
    }

    /** "%E3%81%84%E3%82%8D%E3%81%AF" (a file name kept %-encoded) back to "いろは"; text that is not %-encoded is returned as is. */
    fun decode(name: String): String = if ('%' !in name) name else runCatching { java.net.URLDecoder.decode(name.replace("+", "%2B"), "UTF-8") }.getOrDefault(name)

    /** Humanoid bone name to node index, VRM 0.x (array of {bone,node}) or 1.0 (object of {node}). */
    private fun humanBones(v0: JsonObject?, v1: JsonObject?): Map<String, Int> {
        v0?.obj("humanoid")?.arr("humanBones")?.let { list ->
            return list.mapNotNull { b -> (b as? JsonObject)?.let { o -> o.str("bone")?.let { name -> o.int("node")?.let { name to it } } } }.toMap()
        }
        val obj = v1?.obj("humanoid")?.obj("humanBones") ?: return emptyMap()
        return obj.mapNotNull { (name, v) -> (v as? JsonObject)?.int("node")?.let { name to it } }.toMap()
    }

    private fun names(arr: JsonArray?): List<String> = arr?.mapNotNull { (it as? JsonObject)?.str("name")?.takeIf(String::isNotBlank) }.orEmpty()
    private fun dist(a: FloatArray, b: FloatArray): Float { val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]; return sqrt(x * x + y * y + z * z) }

    /** Rest-pose world positions of nodes: each node's translation/rotation/scale (or matrix) composed up its parent chain. */
    private class WorldPositions(private val nodes: JsonArray?) {
        private val parent = HashMap<Int, Int>().also { p -> nodes?.forEachIndexed { i, n -> (n as? JsonObject)?.arr("children")?.forEach { c -> (c as? JsonPrimitive)?.intOrNull?.let { p[it] = i } } } }
        private val cache = HashMap<Int, FloatArray>()

        fun of(node: Int): FloatArray? { val m = world(node, 0) ?: return null; return floatArrayOf(m[12], m[13], m[14]) }

        private fun world(i: Int, depth: Int): FloatArray? {
            cache[i]?.let { return it }
            if (depth > 256) return null
            val n = nodes?.getOrNull(i) as? JsonObject ?: return null
            val local = local(n)
            val p = parent[i]
            val w = if (p == null) local else (world(p, depth + 1) ?: return null).let { mul(it, local) }
            cache[i] = w
            return w
        }

        private fun local(n: JsonObject): FloatArray {
            floats(n["matrix"], 16)?.let { return it }
            val t = floats(n["translation"], 3) ?: floatArrayOf(0f, 0f, 0f)
            val r = floats(n["rotation"], 4) ?: floatArrayOf(0f, 0f, 0f, 1f)
            val s = floats(n["scale"], 3) ?: floatArrayOf(1f, 1f, 1f)
            val (x, y, z, w) = r.toList()
            // Column-major T * R * S, as glTF defines it.
            return floatArrayOf(
                (1 - 2 * (y * y + z * z)) * s[0], (2 * (x * y + z * w)) * s[0], (2 * (x * z - y * w)) * s[0], 0f,
                (2 * (x * y - z * w)) * s[1], (1 - 2 * (x * x + z * z)) * s[1], (2 * (y * z + x * w)) * s[1], 0f,
                (2 * (x * z + y * w)) * s[2], (2 * (y * z - x * w)) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0f,
                t[0], t[1], t[2], 1f,
            )
        }

        private fun mul(a: FloatArray, b: FloatArray): FloatArray {
            val o = FloatArray(16)
            for (c in 0 until 4) for (r in 0 until 4) { var v = 0f; for (k in 0 until 4) v += a[k * 4 + r] * b[c * 4 + k]; o[c * 4 + r] = v }
            return o
        }

        private fun floats(e: JsonElement?, n: Int): FloatArray? {
            val a = e as? JsonArray ?: return null
            if (a.size != n) return null
            return FloatArray(n) { (a[it] as? JsonPrimitive)?.floatOrNull ?: return null }
        }
    }

    private fun JsonObject.obj(k: String) = this[k] as? JsonObject
    private fun JsonObject.arr(k: String) = this[k] as? JsonArray
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
}
