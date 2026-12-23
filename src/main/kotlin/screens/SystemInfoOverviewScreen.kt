// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import components.ExpressiveEmptyState
import components.ExpressiveLoadingState
import components.MaterialSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import utils.StaticSystemInfo
import utils.SystemInfoProvider
import utils.NetworkConnectionType
import utils.ai.rawErrorMessage
import java.util.Locale

/**
 * 系统信息总览页。
 *
 * 只展示静态信息：硬件型号、容量、系统版本、磁盘与显卡型号等。
 * CPU/内存占用率、网络速率、进程数、电量百分比等实时数据不在本页显示。
 * Windows 额外读取 systeminfo；Linux 额外读取 uname -a 与 /etc/os-release。
 */
@Composable
fun SystemInfoOverviewScreen() {
    var info by remember { mutableStateOf<StaticSystemInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        error = null
        try {
            info = withContext(Dispatchers.IO) {
                val static = SystemInfoProvider.getStaticSystemInfo()
                val (label, output) = SystemInfoProvider.getSystemInfoCommand()
                static.copy(commandLabel = label, commandOutput = output)
            }
        } catch (e: Exception) {
            error = rawErrorMessage(e)
        } finally {
            loading = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val current = info
        when {
            current == null && loading -> {
                ExpressiveLoadingState(
                    label = "正在读取系统信息",
                    detail = "正在获取操作系统和设备信息…",
                    modifier = Modifier.align(Alignment.Center).widthIn(max = 420.dp)
                )
            }

            current == null && error != null -> {
                ExpressiveEmptyState(
                    icon = MaterialSymbols.Warning,
                    title = "读取系统信息失败",
                    message = error.orEmpty(),
                    modifier = Modifier.align(Alignment.Center).widthIn(max = 560.dp),
                    actions = {
                        Button(
                            onClick = { reload++ },
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Icon(
                                MaterialSymbols.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("重试")
                        }
                    }
                )
            }

            current != null -> {
                StaticInfoContent(
                    info = current,
                    loading = loading,
                    onRefresh = { reload++ },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun StaticInfoContent(
    info: StaticSystemInfo,
    loading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "系统信息总览",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "当前设备和操作系统的详细信息。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            FilledTonalButton(
                onClick = onRefresh,
                enabled = !loading,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    MaterialSymbols.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (loading) "读取中…" else "重新读取")
            }
        }

        InfoCard("系统") {
            InfoRow("计算机名", info.computerName.ifBlank { "未知" })
            InfoRow("操作系统", info.osVersion.ifBlank { "未知" })
            InfoRow("系统架构", info.architecture.ifBlank { "未知" })
            InfoRow("型号", info.platform.ifBlank { "未知" })
            InfoRow("制造商", info.manufacturer.ifBlank { "未知" }, last = true)
        }

        InfoCard("处理器") {
            InfoRow("型号", info.cpu.model.ifBlank { "未知" })
            InfoRow("厂商", info.cpu.vendor.ifBlank { "未知" })
            InfoRow("步进", info.cpu.stepping.ifBlank { "未知" })
            InfoRow(
                "核心数",
                if (info.cpu.physicalCores > 0 || info.cpu.logicalCores > 0) {
                    "${info.cpu.physicalCores} 物理 / ${info.cpu.logicalCores} 逻辑"
                } else {
                    "未知"
                }
            )
            InfoRow("标识", info.cpu.identifier.ifBlank { "未知" }, last = true)
        }

        InfoCard("内存") {
            InfoRow("总容量", formatGB(info.ramTotalGB))
            InfoRow(
                "配置速率",
                if (info.ramConfiguredSpeedMTs > 0) "${info.ramConfiguredSpeedMTs} MT/s" else "未知",
                last = info.ramRatedSpeedMTs <= 0
            )
            if (info.ramRatedSpeedMTs > 0) {
                InfoRow(
                    "额定速率",
                    "${info.ramRatedSpeedMTs} MT/s",
                    last = true
                )
            }
        }

        InfoCard("显卡") {
            if (info.gpus.isEmpty()) {
                Text(
                    text = "未检测到显卡信息",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                info.gpus.forEachIndexed { index, gpu ->
                    InfoRow(
                        label = if (info.gpus.size == 1) "型号" else "显卡 ${index + 1}",
                        value = gpu,
                        last = index == info.gpus.lastIndex
                    )
                }
            }
        }

        InfoCard("磁盘") {
            if (info.disks.isEmpty()) {
                Text(
                    text = "未检测到磁盘信息",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                info.disks.forEachIndexed { index, disk ->
                    val label = if (disk.name.isNotBlank()) {
                        disk.name +
                            if (disk.mount.isNotBlank() && disk.mount != disk.name) " (${disk.mount})" else ""
                    } else {
                        disk.mount.ifBlank { "磁盘 ${index + 1}" }
                    }
                    val value = buildString {
                        append(disk.model.ifBlank { "未知型号" })
                        append(" · ")
                        append(formatGB(disk.totalGB))
                    }
                    InfoRow(label = label, value = value, last = index == info.disks.lastIndex)
                }
            }
        }

        InfoCard("显示器") {
            InfoRow("分辨率", info.screenResolution.ifBlank { "未知" })
            InfoRow(
                "缩放",
                if (info.screenScalePercent > 0) "${info.screenScalePercent}%" else "未知",
                last = true
            )
        }

        if (info.hasBattery) {
            InfoCard("电池") {
                InfoRow("健康状况", info.batteryHealth.ifBlank { "未知" })
                InfoRow(
                    "循环次数",
                    if (info.batteryCycleCount > 0) info.batteryCycleCount.toString() else "未知",
                    last = true
                )
            }
        }

        InfoCard("蓝牙") {
            if (info.hasBluetooth) {
                InfoRow("适配器", info.bluetoothAdapter.ifBlank { "未知" }, last = true)
            } else {
                Text(
                    text = "未检测到蓝牙适配器",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        InfoCard("网络") {
            InfoRow("连接类型", connectionTypeLabel(info.networkConnectionType))
            InfoRow("运营商", info.networkOperator.ifBlank { "未知" })
            InfoRow("IPv4", info.networkIpv4.ifBlank { "未知" })
            InfoRow("MAC", info.networkMac.ifBlank { "未知" })
            if (info.networkAdapters.isEmpty()) {
                InfoRow("适配器", "未检测到网络适配器", last = true)
            } else {
                info.networkAdapters.forEachIndexed { index, adapter ->
                    InfoRow(
                        label = if (info.networkAdapters.size == 1) "适配器" else "适配器 ${index + 1}",
                        value = adapter,
                        last = index == info.networkAdapters.lastIndex
                    )
                }
            }
        }

        InfoCard("运行环境") {
            InfoRow("Java", info.javaVersion.ifBlank { "未知" }, last = true)
        }

        InfoCard("系统命令信息") {
            Text(
                text = "命令：${info.commandLabel.ifBlank { "systeminfo" }}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                ) {
                    Text(
                        text = info.commandOutput.ifBlank { "（命令无输出）" },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    last: Boolean = false
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(96.dp)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }
        if (!last) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        }
    }
}

private fun formatGB(value: Double): String =
    if (value > 0.0) String.format(Locale.US, "%.2f GB", value) else "未知"

private fun connectionTypeLabel(type: NetworkConnectionType): String = when (type) {
    NetworkConnectionType.NONE -> "未连接"
    NetworkConnectionType.WIFI -> "Wi-Fi"
    NetworkConnectionType.ETHERNET -> "以太网"
    NetworkConnectionType.CELLULAR -> "蜂窝网络"
    NetworkConnectionType.OTHER -> "其他"
}
