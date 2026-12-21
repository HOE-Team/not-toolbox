// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)

package config

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import utils.ai.AiAppConfig
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** AI 功能配置文件（config/ai_config.json） */
private val aiConfigPath: Path = Path.of("config", "ai_config.json")
private val aiConfigBackupPath: Path = Path.of("config", "ai_config.json.bak")

private val aiJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

/**
 * 读取 AI 配置；文件缺失或损坏时返回空配置。
 *
 * 损坏的文件会先复制一份 `ai_config.json.corrupt-<时间>` 再返回空配置，
 * 避免下一次保存直接把用户原来的模型列表覆盖掉。
 */
fun loadAiConfig(): AiAppConfig {
    return try {
        if (!Files.exists(aiConfigPath)) return AiAppConfig()
        val text = Files.readString(aiConfigPath)
        aiJson.decodeFromString<AiAppConfig>(text)
    } catch (e: Exception) {
        backupCorruptConfig()
        AiAppConfig()
    }
}

private fun backupCorruptConfig() {
    try {
        if (!Files.exists(aiConfigPath)) return
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val target = aiConfigPath.resolveSibling("ai_config.json.corrupt-$stamp")
        Files.copy(aiConfigPath, target, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: Exception) {
        // 备份失败不影响主流程；返回值仍然为空配置
    }
}

/**
 * 原子写入 AI 配置。
 *
 * - 写入前保留一份 `.bak`，损坏/误操作时还有得救；
 * - `ATOMIC_MOVE` 在部分文件系统（FAT、网络盘）不支持，回退到普通替换；
 * - 返回 [Result]，调用方必须把失败告诉用户，不能像以前一样静默吞掉。
 */
fun saveAiConfig(config: AiAppConfig): Result<Unit> = runCatching {
    val dir = aiConfigPath.parent
    if (dir != null) Files.createDirectories(dir)

    // 备份旧文件。备份失败不阻止保存，但正常路径下应尽量保留。
    if (Files.exists(aiConfigPath)) {
        runCatching {
            Files.copy(aiConfigPath, aiConfigBackupPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    val tmp = aiConfigPath.resolveSibling("ai_config.json.tmp")
    Files.writeString(tmp, aiJson.encodeToString(config))
    try {
        Files.move(
            tmp,
            aiConfigPath,
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp, aiConfigPath, StandardCopyOption.REPLACE_EXISTING)
    }
}
