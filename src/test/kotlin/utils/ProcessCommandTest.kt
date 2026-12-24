// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only

package utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProcessCommandTest {
    @Test
    fun `returns output and exit code`() {
        val result = runProcessCommand("echo ntb-test", 10)
        assertNotNull(result)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("ntb-test"))
    }

    @Test
    fun `keeps exit code of failed command`() {
        val result = runProcessCommand("exit 3", 10)
        assertNotNull(result)
        assertEquals(3, result.exitCode)
    }

    @Test
    fun `times out when process keeps running`() {
        val windows = System.getProperty("os.name").lowercase().contains("windows")
        val command = if (windows) "ping -n 30 127.0.0.1" else "sleep 30"
        val started = System.currentTimeMillis()
        val result = runProcessCommand(command, 1)
        val elapsedMs = System.currentTimeMillis() - started

        assertNull(result)
        assertTrue(elapsedMs < 10_000, "timeout should not wait for the process to finish, took ${elapsedMs}ms")
    }
}
