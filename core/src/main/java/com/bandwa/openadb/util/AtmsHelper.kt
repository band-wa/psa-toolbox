package com.bandwa.openadb.util

import android.util.Log

/** 解析 `am stack list` 并通过 `am display move-stack` 迁移 Task（Android 9）。 */
object AtmsHelper {
    private const val TAG = "AtmsHelper"

    data class RunningTask(
        val stackId: Int,
        val displayId: Int,
        val visible: Boolean
    )

    fun findRunningTask(packageName: String): RunningTask? {
        return try {
            val output = ShellUtils.exec("am stack list 2>&1").output
            if (output.isBlank()) {
                Log.w(TAG, "am stack list returned empty output")
                return null
            }

            parseTask(output, packageName)
        } catch (e: Exception) {
            Log.e(TAG, "findRunningTask failed: ${e.message}", e)
            null
        }
    }

    private val header = Regex("""Stack\s+id=(\d+).*displayId=(\d+)""")
    private val task = Regex("""taskId=\d+:\s+([^/\s]+)/""")

    internal fun parseTask(output: String, packageName: String): RunningTask? {
        var stack: MatchResult? = null
        var fallback: RunningTask? = null
        for (line in output.lineSequence()) {
            val text = line.trim()
            if (text.startsWith("Stack ")) {
                stack = header.find(text)
                continue
            }
            val ids = stack?.groupValues ?: continue
            if (task.find(text)?.groupValues?.get(1) != packageName) continue
            val visible = "visible=true" in text && "topActivity=ComponentInfo{$packageName/" in text
            val candidate = RunningTask(ids[1].toInt(), ids[2].toInt(), visible)
            if (visible) return candidate
            if (fallback == null) fallback = candidate
        }
        return fallback
    }

    internal fun isExternalLaunch(line: String, packageName: String, targetUid: Int): Boolean {
        val caller = line.substringAfterLast(" from uid ", "").substringBefore(' ').toIntOrNull()
        return caller != null && caller != targetUid && line.startsWith("START ") &&
            "android.intent.category.LAUNCHER" in line && "cmp=$packageName/" in line
    }

    fun moveTaskToDisplay(stackId: Int, displayId: Int): Boolean {
        val cmd = "am display move-stack $stackId $displayId 2>&1"
        return try {
            val result = ShellUtils.exec(cmd)
            val output = result.output

            val failed = !result.isSuccess || output.contains("Error", ignoreCase = true)
                || output.contains("Exception", ignoreCase = true)
                || output.contains("not found", ignoreCase = true)
                || output.contains("Unknown", ignoreCase = true)
            if (failed) {
                Log.e(TAG, "moveTaskToDisplay($stackId, $displayId) failed: $output")
            }
            !failed
        } catch (e: Exception) {
            Log.e(TAG, "$cmd failed: ${e.message}")
            false
        }
    }
}
