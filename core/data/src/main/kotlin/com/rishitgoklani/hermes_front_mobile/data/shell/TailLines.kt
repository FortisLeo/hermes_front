package com.rishitgoklani.hermes_front_mobile.data.shell

import java.io.File
import java.io.RandomAccessFile

/** Reads the end of a text file without loading the rest: the audit log can reach its size cap and was read whole for a 40-line view. */
object TailLines {
    /** The last [count] lines of [file], oldest first, looking at no more than [maxBytes] from the end. Missing or unreadable file: empty. */
    fun read(file: File, count: Int, maxBytes: Int = 256 * 1024): List<String> = runCatching {
        if (count <= 0 || !file.isFile) return@runCatching emptyList<String>()
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val start = maxOf(0L, len - maxBytes)
            val buf = ByteArray((len - start).toInt())
            raf.seek(start); raf.readFully(buf)
            var text = String(buf, Charsets.UTF_8)
            if (start > 0) text = text.substringAfter('\n', "")   // the first line is cut in the middle
            text.lines().dropLastWhile { it.isEmpty() }.takeLast(count)
        }
    }.getOrDefault(emptyList())

    /** Last [count] lines across a rotated file ([file].1, older) and [file]. */
    fun readRotated(file: File, count: Int, maxBytes: Int = 256 * 1024): List<String> {
        val current = read(file, count, maxBytes)
        if (current.size >= count) return current
        return read(File(file.path + ".1"), count - current.size, maxBytes) + current
    }
}
