// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)

package utils

import java.util.concurrent.TimeUnit

/** 一次性命令的执行结果；[exitCode] 保留下来供需要区分退出码的调用方使用。 */
internal data class ProcessCommandResult(
    val exitCode: Int,
    val output: String
)

/**
 * 执行一次性命令并施加真正的墙钟超时。
 *
 * 注意：stdout 必须由独立线程持续读走。若先 `readText()` 再 `waitFor(timeout)`，
 * 命令一旦卡住、stdout 不关闭，读取会先无限阻塞，超时判断永远到不了。
 * 超时时连同子进程（例如 cmd.exe 拉起的 winget）一起结束，避免留下悬挂进程。
 */
internal fun runProcessCommand(command: String, timeoutSeconds: Long): ProcessCommandResult? {
    return try {
        val windows = System.getProperty("os.name").lowercase().contains("windows")
        val cmdArray = if (windows) {
            arrayOf("cmd.exe", "/c", command)
        } else {
            arrayOf("sh", "-c", command)
        }
        val process = ProcessBuilder(*cmdArray)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

        val output = StringBuilder()
        val reader = Thread({
            try {
                process.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) { output.append(buffer, 0, count) }
                    }
                }
            } catch (_: Exception) {
                // 进程被强制结束时管道会被关闭，这里的异常无需上报
            }
        }, "ntb-command-output-reader")
        reader.isDaemon = true
        reader.start()

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.descendants().forEach { runCatching { it.destroyForcibly() } }
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
            reader.join(1000)
            return null
        }

        // 进程退出后给读取线程一点收尾时间；个别子进程若继承了管道，也不会无限等
        reader.join(2000)
        val exitCode = process.exitValue()
        val text = synchronized(output) { output.toString() }
        ProcessCommandResult(exitCode, text)
    } catch (_: Exception) {
        null
    }
}
