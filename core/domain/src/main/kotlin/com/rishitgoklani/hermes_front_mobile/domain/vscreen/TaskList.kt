package com.rishitgoklani.hermes_front_mobile.domain.vscreen

/** Reads the output of `am stack list`: which task is on which display. Lines for empty split-screen slots ("unknown") are skipped. */
object TaskListParser {
    private val root = Regex("""^RootTask id=\d+ .*?\bdisplayId=(\d+)""")
    private val task = Regex("""^\s+taskId=(\d+): ([A-Za-z0-9_.]+)/\S+.*?\bvisible=(true|false)""")

    fun parse(output: String): List<VTask> {
        var display = -1
        return output.lineSequence().mapNotNull { line ->
            root.find(line)?.let { display = it.groupValues[1].toInt(); return@mapNotNull null }
            if (display < 0) return@mapNotNull null
            task.find(line)?.let { VTask(it.groupValues[1].toInt(), display, it.groupValues[2], it.groupValues[3] == "true") }
        }.toList()
    }
}
