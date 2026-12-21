// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package utils.ai

import utils.PackageManagerType
import kotlin.test.Test
import kotlin.test.assertNotNull

class ChatSessionTest {

    @Test
    fun `session initialization with no tools does not dereference allSpecs before it is ready`() {
        val session = ChatSession(
            model = AiModelConfig(
                id = "m1",
                name = "Test",
                provider = LlmProvider.DEEPSEEK,
                modelName = "deepseek-chat",
                apiKeyEnc = ""
            ),
            apiKey = "test-key",
            specs = emptyList(),
            toolEnv = ToolEnv(manager = PackageManagerType.UNKNOWN),
            envSummary = ""
        )
        assertNotNull(session)
    }
}