// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)

package screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import components.ExpressiveEmptyState
import components.ExpressiveLoadingState
import components.ExpressivePillTabs
import components.MaterialSymbols
import components.PillTab
import components.StatusPill
import components.TonalIcon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.net.URI
import utils.BackgroundTaskManager
import utils.PackageManagerUtils
import utils.PackageManagerType
import utils.CommonPackages
import utils.PackageInfo
import utils.PackageListLoader
import utils.PackageDetector
import utils.DetectionStatus
import utils.UpdateChecker
import utils.UpdateCheckStatus
import utils.TerminalSessionManager
import theme.warningColors
import config.loadOfflineItems
import config.addOfflineItem
import config.updateOfflineItem
import config.deleteOfflineItem
import config.MOfflineEntryType
import config.OfflineItem
import java.awt.FileDialog

/** 工具搜索来源筛选 */
private enum class ToolFilter { ALL, ONLINE, OFFLINE }

/** 全局搜索结果封装 */
private data class GlobalResult(
    val isOnline: Boolean,
    val packageInfo: PackageInfo? = null,
    val offlineItem: OfflineItem? = null
)


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    selectedPackageManager: PackageManagerType = PackageManagerType.UNKNOWN,
    isDebug: Boolean = true,
    useProxy: Boolean = false,
    proxyUrl: String = "https://ghproxy.net",
    searchVisible: Boolean = false,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    sourceTab: Int = 0,
    onSourceTabChange: (Int) -> Unit = {},
    packageRefreshToken: Int = 0,
    onNavigateToTerminal: () -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var toolFilter by rememberSaveable { mutableStateOf(ToolFilter.ALL) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var remotePackages by remember { mutableStateOf<List<PackageInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // 推荐列表是否已成功获取；远程失败时不能继续做包管理器更新扫描
    var listReady by remember { mutableStateOf(isDebug) }
    var reloadTrigger by remember { mutableStateOf(0) }
    var offlineItems by remember { mutableStateOf(loadOfflineItems()) }
    var showLinuxInputDialog by remember { mutableStateOf(false) }
    var editCommandId by remember { mutableStateOf<String?>(null) }
    var fabMenuExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    var isExecuting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isWindows = remember { System.getProperty("os.name").lowercase().contains("windows") }

    LaunchedEffect(Unit) {
        TerminalSessionManager.isRunning.collect { running ->
            if (isExecuting && !running) {
                isExecuting = false
                val exitCode = TerminalSessionManager.lastExitCode.value
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (exitCode == 0) "已执行指令"
                        else "指令执行错误，查看\"终端\"页面获得更多信息"
                    )
                }
            }
        }
    }

    val currentPackages = remember(selectedPackageManager, isDebug, remotePackages) {
        when {
            !isDebug && remotePackages.isNotEmpty() -> remotePackages
            isDebug -> if (selectedPackageManager != PackageManagerType.UNKNOWN)
                CommonPackages.loadPackagesForManager(selectedPackageManager, true)
            else CommonPackages.loadPackagesForCurrentPlatform(true)
            else -> emptyList()
        }
    }

    // 实际生效的包管理器（未显式选择时自动检测；该调用带进程级缓存）
    val effectiveManager = remember(selectedPackageManager) {
        if (selectedPackageManager != PackageManagerType.UNKNOWN) selectedPackageManager
        else PackageManagerUtils.detectPackageManager()
    }

    // 已安装检测：仅在本进程确实需要时执行（首次进入 / 切换包管理器 / 缓存被删除）。
    // 反复进出工具页会命中进程内快照，既不读盘也不扫描。
    // 检测只跟随包管理器变化，不能随 listReady / sourceTab 重启：
    // 否则推荐列表返回时会把进行中的扫描协程取消，状态可能停在 SCANNING。
    LaunchedEffect(effectiveManager) {
        PackageDetector.detectIfNeeded(effectiveManager)
    }

    // 更新检查：只有推荐列表成功获取后才进行，并等待检测结束，避免两段命令叠加。
    // 快捷方式页不检查更新；包管理页进入时会立即强制重查，这里避免重复检查。
    LaunchedEffect(effectiveManager, listReady, sourceTab) {
        if (sourceTab == 0 && listReady) {
            PackageDetector.state.first {
                it.manager == effectiveManager && it.status != DetectionStatus.SCANNING
            }
            UpdateChecker.checkIfNeeded(effectiveManager)
        }
    }

    // 检测中：显示转圈并隐藏卡片
    val detection by PackageDetector.state.collectAsState()
    val isDetecting = detection.status == DetectionStatus.SCANNING

    // 更新检查中：顶栏显示非确定进度；“推荐”内容区显示检查加载页
    val checkState by UpdateChecker.state.collectAsState()
    val checkingUpdates = checkState.status == UpdateCheckStatus.CHECKING &&
        checkState.manager == effectiveManager
    var warningSnackbarVisible by remember { mutableStateOf(false) }

    // 检测失败（如离线导致 RPM/Winget 命令不可用）时提示用户
    val detectionMessage by PackageDetector.message.collectAsState()
    LaunchedEffect(detectionMessage) {
        detectionMessage?.let { snackbarHostState.showSnackbar(it) }
    }

    // 更新检查的警告提示（黄色）：不支持检查 / 检查失败
    LaunchedEffect(checkState.supported, checkState.failed, checkState.noticeReported, effectiveManager) {
        if (checkState.noticeReported) return@LaunchedEffect
        val noticeMessage = when {
            !checkState.supported -> "您设备上的包管理器不支持更新检查，请自行判断"
            checkState.failed -> "更新检查失败，您需要自行判断"
            else -> null
        } ?: return@LaunchedEffect

        UpdateChecker.markNoticeReported()
        warningSnackbarVisible = true
        val result = snackbarHostState.showSnackbar(
            message = noticeMessage,
            actionLabel = if (checkState.failed) "重试" else null,
            duration = SnackbarDuration.Long
        )
        warningSnackbarVisible = false
        if (result == SnackbarResult.ActionPerformed) {
            UpdateChecker.retryCheck(effectiveManager)
        }
    }

    LaunchedEffect(selectedPackageManager, isDebug, useProxy, proxyUrl, reloadTrigger) {
        if (!isDebug) {
            isLoading = true
            listReady = false
            errorMessage = null
            remotePackages = emptyList()
            val manager = if (selectedPackageManager != PackageManagerType.UNKNOWN)
                selectedPackageManager else PackageManagerUtils.detectPackageManager()
            if (manager != PackageManagerType.UNKNOWN) {
                val result = PackageListLoader.fetchPackagesFromRemote(manager, if (useProxy) proxyUrl else null)
                result.fold(
                    onSuccess = { packages ->
                        remotePackages = packages
                        errorMessage = null
                        listReady = true
                    },
                    onFailure = { error ->
                        remotePackages = emptyList()
                        errorMessage = error.message ?: "未知错误"
                        listReady = false
                    }
                )
            } else {
                errorMessage = "未检测到包管理器"
                listReady = false
            }
            isLoading = false
        } else {
            listReady = true
        }
    }

    val packagesByCategory = remember(currentPackages) {
        currentPackages.filter { it.category != null }.groupBy { it.category!! }
    }
    val categories = remember(currentPackages) {
        val cats = linkedSetOf<String>()
        currentPackages.sortedBy { it.name }.forEach { if (it.category != null) cats.add(it.category) }
        cats.toList()
    }

    // 点击 Search 按钮后即隐藏 Tabs，进入全局搜索模式
    val isSearching = searchVisible
    // 搜索框有输入才算真正开始搜索
    val hasQuery = searchVisible && searchQuery.isNotBlank()
    val filteredPackages = remember(currentPackages, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) currentPackages
        else currentPackages.filter { it.name.contains(q, true) || it.description?.contains(q, true) == true }
    }
    val filteredOfflineItems = remember(offlineItems, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) offlineItems else offlineItems.filter { it.value.contains(q, true) }
    }
    val showOnline = toolFilter != ToolFilter.OFFLINE
    val showOffline = toolFilter != ToolFilter.ONLINE
    val globalResults = remember(filteredPackages, filteredOfflineItems, toolFilter) {
        buildList {
            if (showOnline) addAll(filteredPackages.map { GlobalResult(true, packageInfo = it) })
            if (showOffline) addAll(filteredOfflineItems.map { GlobalResult(false, offlineItem = it) })
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 搜索行（searchVisible 由 TopBar 按钮控制，显示搜索框 + 筛选按钮）
        if (searchVisible) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("键入来搜索...") },
                    leadingIcon = { Icon(MaterialSymbols.Search, contentDescription = "搜索") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty())
                            IconButton(onClick = { onSearchQueryChange("") }) { Icon(MaterialSymbols.Close, contentDescription = "清除") }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge
                )
                Box {
                    FilledTonalIconButton(onClick = { filterMenuExpanded = true }) { Icon(MaterialSymbols.FilterList, contentDescription = "筛选") }
                    DropdownMenu(expanded = filterMenuExpanded, onDismissRequest = { filterMenuExpanded = false }) {
                        ToolFilter.entries.forEach { f ->
                            DropdownMenuItem(
                                text = { Text(when (f) { ToolFilter.ALL -> "全部"; ToolFilter.ONLINE -> "推荐"; ToolFilter.OFFLINE -> "快捷方式" }) },
                                trailingIcon = { if (toolFilter == f) Icon(MaterialSymbols.Check, contentDescription = null) },
                                onClick = { toolFilter = f; filterMenuExpanded = false }
                            )
                        }
                    }
                }
            }
        }

        if (isSearching && !hasQuery) {
            // 搜索框展开但无输入：居中提示"键入来搜索"，不展示卡片
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                SearchPromptHint()
                SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter)) { data ->
                    WarningAwareSnackbar(data, warningSnackbarVisible)
                }
            }
        } else if (isSearching && hasQuery) {
            // 全局搜索模式：隐藏 Tabs，显示所有匹配项
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isLoading -> LoadingHint()
                    !isDebug && errorMessage != null && remotePackages.isEmpty() ->
                        EmptyPackageListHint(errorMessage, onRetry = { reloadTrigger++ })
                    isDetecting -> DetectingHint()
                    globalResults.isEmpty() -> EmptySearchHint()
                    else -> GlobalResultGrid(
                        results = globalResults,
                        selectedPackageManager = effectiveManager,
                        onRunOffline = { item ->
                            isExecuting = true
                            if (item.type == MOfflineEntryType.PATH) {
                                val workingDir = java.io.File(item.value).parent ?: ""
                                TerminalSessionManager.executeCommandAndWait("\"${item.value}\"", workingDir)
                            } else {
                                TerminalSessionManager.executeCommandAndWait(item.value)
                                onNavigateToTerminal()
                            }
                        },
                        onDeleteOffline = { item -> deleteOfflineItem(item.id); offlineItems = loadOfflineItems() },
                        onEditOffline = { item -> if (item.type == MOfflineEntryType.COMMAND) editCommandId = item.id }
                    )
                }
                SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter)) { data ->
                    WarningAwareSnackbar(data, warningSnackbarVisible)
                }
            }
        } else {
            // 非搜索模式：Expressive 胶囊式一级导航
            ExpressivePillTabs(
                tabs = listOf(
                    PillTab("推荐", MaterialSymbols.Editor_Choice),
                    PillTab("快捷方式", MaterialSymbols.Arrow_Outward),
                    PillTab("包管理", MaterialSymbols.Package)
                ),
                selectedIndex = sourceTab,
                onSelect = onSourceTabChange,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            if (sourceTab == 0 && showOnline) {
                // 推荐模式
                if (categories.isNotEmpty()) {
                    ExpressivePillTabs(
                        tabs = categories.map { PillTab(it) },
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        scrollable = true
                    )
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                    when {
                        isLoading -> LoadingHint()
                        !isDebug && errorMessage != null && remotePackages.isEmpty() ->
                            EmptyPackageListHint(errorMessage, onRetry = { reloadTrigger++ })
                        isDetecting -> DetectingHint()
                        checkingUpdates && !checkState.dismissed ->
                            CheckingUpdatesHint(onShowNow = { UpdateChecker.dismiss() })
                        filteredPackages.isEmpty() -> EmptyPackageListHint(errorMessage, onRetry = { reloadTrigger++ })
                        categories.isNotEmpty() && selectedTab < categories.size -> {
                            val tools = (packagesByCategory[categories[selectedTab]] ?: emptyList())
                                .filter { t -> searchQuery.isBlank() || t.name.contains(searchQuery.trim(), true) || t.description?.contains(searchQuery.trim(), true) == true }
                            if (tools.isEmpty()) EmptySearchHint() else ToolCardGrid(tools, effectiveManager)
                        }
                    }
                    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter)) { data ->
                        WarningAwareSnackbar(data, warningSnackbarVisible)
                    }
                }
            } else if (sourceTab == 1 && showOffline) {
                // 快捷方式模式
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        offlineItems.isEmpty() -> EmptyOfflineHint(
                            isWindows = isWindows,
                            onAddPathClick = { handleAddExecutable { path -> if (path.isNotBlank()) { addOfflineItem(MOfflineEntryType.PATH, path); offlineItems = loadOfflineItems() } } },
                            onAddCommandClick = { showLinuxInputDialog = true }
                        )
                        filteredOfflineItems.isEmpty() -> EmptySearchHint()
                        else -> {
                            LocalToolCardGrid(
                                items = filteredOfflineItems,
                                onRun = { item ->
                                    isExecuting = true
                                    if (item.type == MOfflineEntryType.PATH) {
                                        val workingDir = java.io.File(item.value).parent ?: ""
                                        TerminalSessionManager.executeCommandAndWait("\"${item.value}\"", workingDir)
                                    } else {
                                        TerminalSessionManager.executeCommandAndWait(item.value)
                                        onNavigateToTerminal()
                                    }
                                },
                                onDelete = { item -> deleteOfflineItem(item.id); offlineItems = loadOfflineItems() },
                                onEdit = { item -> if (item.type == MOfflineEntryType.COMMAND) editCommandId = item.id }
                            )
                            // Windows 悬浮操作按钮（FAB）菜单
                            Box(modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                                if (isWindows) {
                                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Bottom, modifier = Modifier.fillMaxSize()) {
                                        if (fabMenuExpanded) {
                                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text("添加指令", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
                                                    SmallFloatingActionButton(
                                                        onClick = { fabMenuExpanded = false; showLinuxInputDialog = true },
                                                        shape = MaterialTheme.shapes.large,
                                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                    ) {
                                                        Icon(MaterialSymbols.Terminal2, contentDescription = "添加指令")
                                                    }
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text("添加可执行文件", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
                                                    SmallFloatingActionButton(
                                                        onClick = {
                                                            fabMenuExpanded = false
                                                            handleAddExecutable { path -> if (path.isNotBlank()) { addOfflineItem(MOfflineEntryType.PATH, path); offlineItems = loadOfflineItems() } }
                                                        },
                                                        shape = MaterialTheme.shapes.large,
                                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                    ) {
                                                        Icon(MaterialSymbols.AppRegistration, contentDescription = "添加可执行文件")
                                                    }
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        FloatingActionButton(
                                            onClick = { fabMenuExpanded = !fabMenuExpanded },
                                            shape = MaterialTheme.shapes.extraLarge,
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        ) {
                                            Icon(if (fabMenuExpanded) MaterialSymbols.Close else MaterialSymbols.Add, if (fabMenuExpanded) "收起" else "添加")
                                        }
                                    }
                                } else {
                                    FloatingActionButton(
                                        onClick = { showLinuxInputDialog = true },
                                        shape = MaterialTheme.shapes.extraLarge,
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ) { Icon(MaterialSymbols.Add, "添加") }
                                }
                            }
                        }
                    }
                    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter)) { data ->
                        WarningAwareSnackbar(data, warningSnackbarVisible)
                    }
                }
            } else if (sourceTab == 2) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    PackageManagementTab(
                        catalog = currentPackages,
                        manager = effectiveManager,
                        snapshot = detection.snapshot,
                        isDetecting = isDetecting,
                        refreshToken = packageRefreshToken,
                        detectionMessage = detectionMessage,
                        modifier = Modifier.fillMaxSize()
                    )
                    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter)) { data ->
                        WarningAwareSnackbar(data, warningSnackbarVisible)
                    }
                }
            }
        }
    }

    if (showLinuxInputDialog) {
        LinuxCommandInputDialog(
            initialValue = "", isEdit = false,
            onDismiss = { showLinuxInputDialog = false },
            onConfirm = { cmd -> if (cmd.isNotBlank()) { addOfflineItem(MOfflineEntryType.COMMAND, cmd); offlineItems = loadOfflineItems() }; showLinuxInputDialog = false }
        )
    }
    editCommandId?.let { editId ->
        val editing = offlineItems.firstOrNull { it.id == editId }
        if (editing != null) {
            LinuxCommandInputDialog(
                initialValue = editing.value, isEdit = true,
                onDismiss = { editCommandId = null },
                onConfirm = { cmd -> if (cmd.isNotBlank()) { updateOfflineItem(editId, cmd); offlineItems = loadOfflineItems() }; editCommandId = null }
            )
        }
    }
}

private fun handleAddExecutable(onSelected: (String) -> Unit) {
    try {
        val dialog = FileDialog(null as java.awt.Frame?, "选择可执行文件", FileDialog.LOAD)
        dialog.isVisible = true
        val dir = dialog.directory; val f = dialog.file
        if (dir != null && f != null) onSelected(java.io.File(dir, f).absolutePath)
    } catch (e: Exception) { println("文件选择失败: ${e.message}") }
}

@Composable
private fun GlobalResultGrid(
    results: List<GlobalResult>,
    selectedPackageManager: PackageManagerType,
    onRunOffline: (OfflineItem) -> Unit,
    onDeleteOffline: (OfflineItem) -> Unit,
    onEditOffline: (OfflineItem) -> Unit
) {
    // 按离线/联机分组
    val offlineResults = results.filter { !it.isOnline }
    val onlineResults = results.filter { it.isOnline }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {

        // 联机分组标题（存在在线结果时显示）
        if (onlineResults.isNotEmpty()) {
            SectionTitle("推荐")
            onlineResults.chunked(2).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { r ->
                        if (r.packageInfo != null) {
                            ToolCard(r.packageInfo, selectedPackageManager, Modifier.weight(1f))
                        }
                    }
                    if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        // 离线分组标题（存在离线结果时显示）
        if (offlineResults.isNotEmpty()) {
            SectionTitle("快捷方式")
            offlineResults.chunked(2).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { r ->
                        if (r.offlineItem != null) {
                            LocalToolCard(r.offlineItem, onRun = { onRunOffline(r.offlineItem) }, onDelete = { onDeleteOffline(r.offlineItem) }, onEdit = { onEditOffline(r.offlineItem) }, modifier = Modifier.weight(1f))
                        }
                    }
                    if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Row(
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(20.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun EmptyOfflineHint(isWindows: Boolean, onAddPathClick: () -> Unit, onAddCommandClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveEmptyState(
            icon = MaterialSymbols.Terminal2,
            title = "列表为空",
            message = if (isWindows) {
                "添加一个本地可执行程序或指令来使用快捷方式"
            } else {
                "添加一个指令来使用快捷方式"
            },
            actions = {
                if (isWindows) {
                    Button(onClick = onAddPathClick, shape = CircleShape) {
                        Icon(MaterialSymbols.AppRegistration, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("添加一个可执行文件")
                    }
                    OutlinedButton(onClick = onAddCommandClick, shape = CircleShape) {
                        Icon(MaterialSymbols.Terminal2, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("添加一个指令")
                    }
                } else {
                    Button(onClick = onAddCommandClick, shape = CircleShape) {
                        Icon(MaterialSymbols.Terminal2, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("添加一个指令")
                    }
                }
            }
        )
    }
}

@Composable
private fun LocalToolCardGrid(items: List<OfflineItem>, onRun: (OfflineItem) -> Unit, onDelete: (OfflineItem) -> Unit, onEdit: (OfflineItem) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items.chunked(2).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { item -> LocalToolCard(item, onRun = { onRun(item) }, onDelete = { onDelete(item) }, onEdit = { onEdit(item) }, modifier = Modifier.weight(1f)) }
                if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LocalToolCard(item: OfflineItem, onRun: () -> Unit, onDelete: () -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val isPath = item.type == MOfflineEntryType.PATH
    Card(
        modifier = modifier.height(210.dp),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                TonalIcon(
                    icon = if (isPath) MaterialSymbols.AppRegistration else MaterialSymbols.Terminal2,
                    contentDescription = null,
                    size = 44.dp,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.value,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isPath) "可执行文件" else "快捷指令",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (item.type == MOfflineEntryType.COMMAND) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(MaterialSymbols.Edit, "修改", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(MaterialSymbols.Delete, "删除", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    text = if (isPath) "可执行文件" else "指令",
                    icon = if (isPath) MaterialSymbols.AppRegistration else MaterialSymbols.Terminal2
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = onRun,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                shape = CircleShape
            ) {
                Icon(MaterialSymbols.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isPath) "运行" else "执行")
            }
        }
    }
}

@Composable
private fun LinuxCommandInputDialog(initialValue: String = "", isEdit: Boolean = false, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var cmd by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (isEdit) "修改指令" else "添加指令") },
        text = {
            Column {
                Text("输入一个快捷指令，用于快捷执行:")
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = cmd,
                    onValueChange = { cmd = it },
                    placeholder = { Text("例如: sudo apt-get update") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge
                )
            }
        },
        confirmButton = { Button(onClick = { onConfirm(cmd) }, enabled = cmd.isNotBlank()) { Text(if (isEdit) "保存" else "添加") } },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun LoadingHint() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveLoadingState(label = "正在拉取应用列表", modifier = Modifier.widthIn(max = 420.dp))
    }
}

/** 检查可用更新期间占位：显示加载动画，并提供「立即显示列表」提前查看卡片 */
@Composable
private fun CheckingUpdatesHint(onShowNow: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveLoadingState(
            label = "正在检查可用更新",
            modifier = Modifier.widthIn(max = 420.dp),
            actions = {
                OutlinedButton(onClick = onShowNow, shape = CircleShape) {
                    Text("立即显示列表")
                }
            }
        )
    }
}

/** 检测已安装包期间占位：显示加载动画并隐藏卡片 */
@Composable
private fun DetectingHint() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveLoadingState(label = "正在检测已安装的应用", modifier = Modifier.widthIn(max = 420.dp))
    }
}

/** 警告类提示使用主题里的黄色警告色，其余 Snackbar 保持默认外观 */
@Composable
private fun WarningAwareSnackbar(data: SnackbarData, warning: Boolean) {
    if (warning) {
        val colors = MaterialTheme.warningColors
        Snackbar(
            snackbarData = data,
            shape = MaterialTheme.shapes.large,
            containerColor = colors.container,
            contentColor = colors.onContainer,
            actionColor = colors.action,
            actionContentColor = colors.action
        )
    } else {
        Snackbar(snackbarData = data, shape = MaterialTheme.shapes.large)
    }
}

@Composable
private fun SearchPromptHint() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveEmptyState(
            icon = MaterialSymbols.Search,
            title = "键入来搜索",
            message = "输入字符来进行搜索",
            modifier = Modifier.widthIn(max = 460.dp)
        )
    }
}

@Composable
private fun EmptySearchHint() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveEmptyState(
            icon = MaterialSymbols.SearchOff,
            title = "没有匹配的软件包",
            message = "尝试更换搜索关键词",
            modifier = Modifier.widthIn(max = 460.dp)
        )
    }
}

@Composable
private fun EmptyPackageListHint(errorMessage: String? = null, onRetry: () -> Unit = {}) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ExpressiveEmptyState(
            icon = MaterialSymbols.FileDownloadOff,
            title = "Oops! 无法获取应用列表",
            message = errorMessage ?: "请稍后再试，或检查网络连接",
            modifier = Modifier.widthIn(max = 460.dp),
            actions = {
                Button(onClick = onRetry, shape = CircleShape) {
                    Icon(MaterialSymbols.Refresh, "重试", Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("重试")
                }
            }
        )
    }
}

@Composable
fun ToolCardGrid(
    tools: List<PackageInfo>,
    selectedPackageManager: PackageManagerType = PackageManagerType.UNKNOWN
) {
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        tools.chunked(2).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { tool -> ToolCard(tool, selectedPackageManager, Modifier.weight(1f)) }
                if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ToolCard(
    tool: PackageInfo,
    selectedPackageManager: PackageManagerType = PackageManagerType.UNKNOWN,
    modifier: Modifier = Modifier
) {
    // 包管理器由 ToolsScreen 统一解析（内部带进程级缓存），此处不再重复检测
    val packageManager = selectedPackageManager
    val packageName = remember(tool, packageManager) { tool.getPackageNameForManager(packageManager) }
    val licenseOrEulaUrl = remember(tool) { if (tool.isProprietarySoftware) tool.eulaUrl else tool.licenseUrl ?: getDefaultLicenseUrl(tool.url) }
    val supported = packageName != null && packageManager != PackageManagerType.UNKNOWN
    val installCommand = remember(packageName, packageManager) {
        if (supported) PackageManagerUtils.getInstallCommand(packageManager, packageName) else null
    }
    val updateCommand = remember(packageName, packageManager) {
        if (supported) PackageManagerUtils.getPackageUpdateCommand(packageManager, packageName) else null
    }
    val uninstallCommand = remember(packageName, packageManager) {
        if (supported) PackageManagerUtils.getUninstallCommand(packageManager, packageName) else null
    }
    // 待确认的包管理动作（安装 / 更新 / 卸载）
    var pendingAction by remember { mutableStateOf<PackageAction?>(null) }
    val scope = rememberCoroutineScope()

    // 已安装检测（响应式）：快照查表为 O(1)
    val detection by PackageDetector.state.collectAsState()
    val installedEntry = detection.takeIf { it.manager == packageManager }?.snapshot?.lookup(packageName)
    val isInstalled = installedEntry != null

    // 更新可用性（响应式）：
    // - 仅在「检查成功且确认无更新」或「正在检查」时禁用
    // - 不支持检查（EMERGE）或检查失败时保持可用，由用户自行判断
    val checkState by UpdateChecker.state.collectAsState()
    val sameManager = checkState.manager == packageManager
    val checkingUpdates = sameManager && checkState.status == UpdateCheckStatus.CHECKING
    val upToDate = isInstalled && sameManager && checkState.supported && !checkState.failed &&
            checkState.status == UpdateCheckStatus.READY &&
            !UpdateChecker.hasUpdate(packageManager, packageName)
    val canUpdate = updateCommand != null && !checkingUpdates && !upToDate

    // 可升级到的目标版本（无可用更新时为 null）
    val targetVersion = if (isInstalled) UpdateChecker.availableVersion(packageName) else null

    val pendingCommand = when (pendingAction) {
        PackageAction.INSTALL -> installCommand
        PackageAction.UPDATE -> updateCommand
        PackageAction.UNINSTALL -> uninstallCommand
        null -> null
    }

    val isWindows = remember { System.getProperty("os.name").lowercase().contains("windows") }
    val versionLabel = installedEntry?.version?.let { "已安装 · $it" } ?: "已安装"

    Card(
        modifier = modifier.height(240.dp),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TonalIcon(
                    icon = MaterialSymbols.Apps,
                    contentDescription = null,
                    size = 44.dp,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tool.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (packageName != null && packageManager != PackageManagerType.UNKNOWN) {
                        Text(
                            text = (if (isWindows) "包名 · " else "Linux 包名 · ") + packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                // 已安装：右上角提供卸载入口
                if (isInstalled) {
                    IconButton(
                        onClick = { pendingAction = PackageAction.UNINSTALL },
                        enabled = uninstallCommand != null,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(MaterialSymbols.Delete, "卸载", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Text(
                text = tool.description ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (tool.isProprietarySoftware) {
                    StatusPill(
                        text = listOfNotNull("专有软件", tool.licenseType).joinToString(" · "),
                        icon = MaterialSymbols.Warning,
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                } else {
                    StatusPill(
                        text = tool.licenseType ?: "开源软件",
                        icon = MaterialSymbols.Description,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                if (isInstalled) {
                    StatusPill(
                        text = versionLabel,
                        icon = MaterialSymbols.Check,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
            if (isInstalled && targetVersion != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(
                        text = "有更新 · $targetVersion",
                        icon = MaterialSymbols.Info,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isInstalled) {
                    Button(
                        onClick = { pendingAction = PackageAction.UPDATE },
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = CircleShape,
                        enabled = canUpdate,
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        // 确认无可用更新时，按钮改为「已是最新」并换用勾选图标
                        if (upToDate) {
                            Icon(MaterialSymbols.Check, "已是最新", Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("已是最新")
                        } else {
                            Icon(MaterialSymbols.Refresh, "更新", Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("更新")
                        }
                    }
                } else {
                    Button(
                        onClick = { pendingAction = PackageAction.INSTALL },
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = CircleShape,
                        enabled = installCommand != null,
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(MaterialSymbols.Download, "安装", Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("安装")
                    }
                }
                if (licenseOrEulaUrl != null) {
                    OutlinedButton(
                        onClick = { openToolWebsite(licenseOrEulaUrl) },
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(MaterialSymbols.OpenInNew, "查看", Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (tool.isProprietarySoftware) "用户协议" else "查看许可证")
                    }
                }
            }
        }
    }
    val action = pendingAction
    if (action != null && pendingCommand != null) {
        PackageActionDialog(
            toolName = tool.name,
            action = action,
            command = pendingCommand,
            onDismiss = { pendingAction = null },
            onConfirm = {
                TerminalSessionManager.executePackageCommandAndWait(
                    pendingCommand,
                    "包管理 · " + tool.name
                )
            },
            onSucceeded = {
                when (action) {
                    PackageAction.INSTALL ->
                        scope.launch { PackageDetector.onPackageInstalled(packageManager, packageName) }
                    PackageAction.UNINSTALL ->
                        scope.launch { PackageDetector.onPackageUninstalled(packageManager, packageName) }
                    PackageAction.UPDATE -> scope.launch {
                        // 更新后版本号已过时：静默重扫（不转圈、卡片不消失）
                        PackageDetector.rescanSilently(packageManager)
                        // 同步刷新可用更新信息，使「更新」按钮回到正确状态
                        UpdateChecker.recheckSilently(packageManager)
                    }
                }
            },
            onBackground = { sid ->
                BackgroundTaskManager.start(
                    title = tool.name,
                    actionLabel = when (action) {
                        PackageAction.INSTALL -> "安装"
                        PackageAction.UPDATE -> "更新"
                        PackageAction.UNINSTALL -> "卸载"
                    },
                    command = pendingCommand,
                    sessionId = sid,
                    onSuccess = {
                        when (action) {
                            PackageAction.INSTALL -> packageName?.let {
                                PackageDetector.onPackageInstalled(packageManager, it)
                            }
                            PackageAction.UNINSTALL -> packageName?.let {
                                PackageDetector.onPackageUninstalled(packageManager, it)
                            }
                            PackageAction.UPDATE -> {
                                PackageDetector.rescanSilently(packageManager)
                                UpdateChecker.recheckSilently(packageManager)
                            }
                        }
                    }
                )
            }
        )
    }
}

private fun getDefaultLicenseUrl(toolUrl: String?): String? {
    if (toolUrl == null) return null
    return when {
        toolUrl.contains("github.com") -> toolUrl.removeSuffix("/") + "/blob/main/LICENSE"
        toolUrl.contains("gitlab.com") -> toolUrl.removeSuffix("/") + "/-/blob/main/LICENSE"
        else -> null
    }
}

private fun openToolWebsite(url: String) {
    try { if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(URI(url)) }
    catch (e: Exception) { println("打开网站失败 $url: ${e.message}") }
}

/** 将终端输出解析为带 ANSI 颜色的 AnnotatedString（供 Dialog 内嵌入式终端展示） */
private fun parseAnsiForDialog(text: String): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    return buildAnnotatedString {
        TerminalSessionManager.parseAnsiText(text).forEach { styled ->
            val color = TerminalSessionManager.ansiColorToComposeColor(styled.foregroundColor)
            val bgColor = TerminalSessionManager.ansiColorToComposeColor(styled.backgroundColor)
            withStyle(
                SpanStyle(
                    color = color ?: Color(0xFFCCCCCC),
                    background = bgColor ?: Color.Transparent,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
            ) { append(styled.text) }
        }
    }
}

/** 包管理动作：安装 / 更新 / 卸载 */
enum class PackageAction { INSTALL, UPDATE, UNINSTALL }

private enum class PackageDialogState { CONFIRM, PROGRESS, RESULT }

@Composable
fun PackageActionDialog(
    toolName: String,
    action: PackageAction,
    command: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Long,
    onSucceeded: () -> Unit = {},
    onBackground: ((Long) -> Unit)? = null
) {
    var dialogState by remember { mutableStateOf(PackageDialogState.CONFIRM) }
    var installSuccess by remember { mutableStateOf(false) }
    var sessionId by remember { mutableStateOf<Long?>(null) }

    // 各动作的文案
    val confirmTitle = when (action) {
        PackageAction.INSTALL -> "确认安装"
        PackageAction.UPDATE -> "确认更新"
        PackageAction.UNINSTALL -> "确认卸载"
    }
    val confirmLead = when (action) {
        PackageAction.INSTALL -> "将执行以下命令安装 $toolName:"
        PackageAction.UPDATE -> "将执行以下命令更新 $toolName:"
        PackageAction.UNINSTALL -> "将执行以下命令卸载 $toolName:"
    }
    val confirmWarning = when (action) {
        PackageAction.INSTALL -> "注意：这需要管理员权限，可能会要求输入密码。"
        PackageAction.UPDATE -> "注意：这需要管理员权限，可能会要求输入密码。"
        PackageAction.UNINSTALL -> "注意：卸载后可能需要重新安装才能恢复；该操作需要管理员权限。"
    }
    val progressTitle = when (action) {
        PackageAction.INSTALL -> "正在安装"
        PackageAction.UPDATE -> "正在更新"
        PackageAction.UNINSTALL -> "正在卸载"
    }
    val resultTitle = when (action) {
        PackageAction.INSTALL -> if (installSuccess) "安装成功！" else "安装失败"
        PackageAction.UPDATE -> if (installSuccess) "更新成功！" else "更新失败"
        PackageAction.UNINSTALL -> if (installSuccess) "卸载成功！" else "卸载失败"
    }
    val resultText = when (action) {
        PackageAction.INSTALL -> if (installSuccess) "已成功安装 $toolName" else "无法安装 $toolName，详情请查看\"终端\"页面输出"
        PackageAction.UPDATE -> if (installSuccess) "已成功更新 $toolName" else "无法更新 $toolName，详情请查看\"终端\"页面输出"
        PackageAction.UNINSTALL -> if (installSuccess) "已成功卸载 $toolName" else "无法卸载 $toolName，详情请查看\"终端\"页面输出"
    }

    when (dialogState) {
        PackageDialogState.CONFIRM -> AlertDialog(onDismissRequest = onDismiss, shape = MaterialTheme.shapes.extraLarge, title = { Text(confirmTitle) },
            text = { Column { Text(confirmLead); Spacer(Modifier.height(8.dp)); Text(command, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium).padding(10.dp)); Spacer(Modifier.height(8.dp)); Text(confirmWarning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } },
            confirmButton = {
                Button(onClick = {
                    sessionId = onConfirm()
                    dialogState = PackageDialogState.PROGRESS
                }) { Text(confirmTitle) }
            },
            dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } })
        PackageDialogState.PROGRESS -> {
            val sid = sessionId
            val session = remember(sid) {
                sid?.let { TerminalSessionManager.getSession(it) }
            }
            var output by remember(sid) { mutableStateOf(session?.output?.value ?: "") }
            var running by remember(sid) { mutableStateOf(session?.isRunning?.value ?: false) }
            LaunchedEffect(sid) {
                if (session != null) {
                    session.output.collect { output = it }
                } else {
                    TerminalSessionManager.outputFlow.collect { output = it }
                }
            }
            LaunchedEffect(sid) {
                var sawRunning = false
                var resultHandled = false
                val runningFlow = session?.isRunning ?: TerminalSessionManager.isRunning
                runningFlow.collect { r ->
                    running = r
                    if (r) {
                        sawRunning = true
                    } else if (sawRunning && !resultHandled) {
                        resultHandled = true
                        installSuccess = (session?.lastExitCode?.value
                            ?: TerminalSessionManager.lastExitCode.value) == 0
                        if (installSuccess) onSucceeded()
                        dialogState = PackageDialogState.RESULT
                    }
                }
            }
            // 嵌入式终端样式的输出区域（深色背景 + ANSI 着色 + 等宽字体）
            val annotatedOutput = remember(output) { parseAnsiForDialog(output) }
            AlertDialog(onDismissRequest = {}, shape = MaterialTheme.shapes.extraLarge, title = { Text(progressTitle) },
                text = {
                    Column {
                        // 内嵌终端的输入状态（PROGRESS 期间持有）
                        var pendingInput by remember { mutableStateOf("") }
                        val inputFocusRequester = remember { FocusRequester() }
                        // 发送输入行到活动会话（运行中的安装命令的 stdin）
                        val sendPendingInput: () -> Unit = {
                            if (pendingInput.isNotBlank()) {
                                sid?.let { TerminalSessionManager.executeCommand(it, pendingInput) }
                                pendingInput = ""
                            }
                        }

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 320.dp),
                            shape = MaterialTheme.shapes.large,
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = Color(0xFF1E1E1E) // 深色终端背景
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    // 拦截 Ctrl+C（通过父级冒泡接收输入框未消费的按键）
                                    .onKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown &&
                                            event.key == Key.C && event.isCtrlPressed
                                        ) {
                                            sid?.let {
                                                TerminalSessionManager.sendRawInput(it, "\u0003")
                                            }
                                            true
                                        } else false
                                    }
                            ) {
                                // 输出区域：点击任意位置将焦点交给输入框
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .clickable { inputFocusRequester.requestFocus() }
                                ) {
                                    val scrollState = rememberScrollState()
                                    LaunchedEffect(output) { scrollState.animateScrollTo(scrollState.maxValue) }
                                    Text(
                                        text = annotatedOutput,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(12.dp)
                                            .verticalScroll(scrollState),
                                        style = androidx.compose.ui.text.TextStyle(
                                            fontSize = 12.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            color = Color(0xFFCCCCCC)
                                        )
                                    )
                                }

                                // 输入行：提示符 + 真正的文本输入框（系统处理 Shift/CapsLock/IME）
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "> ",
                                        style = androidx.compose.ui.text.TextStyle(
                                            fontSize = 12.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            color = Color(0xFFCCCCCC)
                                        )
                                    )
                                    BasicTextField(
                                        value = pendingInput,
                                        onValueChange = { pendingInput = it },
                                        modifier = Modifier
                                            .weight(1f)
                                            .focusRequester(inputFocusRequester),
                                        textStyle = androidx.compose.ui.text.TextStyle(
                                            fontSize = 12.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            color = Color(0xFFCCCCCC)
                                        ),
                                        cursorBrush = SolidColor(Color(0xFFCCCCCC)),
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(onSend = { sendPendingInput() }),
                                        decorationBox = { innerTextField ->
                                            Box(modifier = Modifier.fillMaxWidth()) {
                                                if (pendingInput.isEmpty()) {
                                                    Text(
                                                        text = "向运行中的命令发送输入…",
                                                        style = androidx.compose.ui.text.TextStyle(
                                                            fontSize = 12.sp,
                                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                                            color = Color(0xFF6E6E6E)
                                                        )
                                                    )
                                                }
                                                innerTextField()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (running && onBackground != null && sid != null) {
                            OutlinedButton(onClick = {
                                onBackground(sid)
                                onDismiss()
                            }) { Text("后台运行") }
                        }
                        if (running) {
                            OutlinedButton(onClick = {
                                if (sid != null) {
                                    TerminalSessionManager.stopSessionProcess(sid)
                                } else {
                                    TerminalSessionManager.stopCurrentProcess()
                                }
                            }) { Text("取消") }
                        }
                    }
                })
        }
        PackageDialogState.RESULT -> AlertDialog(onDismissRequest = onDismiss, shape = MaterialTheme.shapes.extraLarge, title = { Text(resultTitle, style = MaterialTheme.typography.titleLarge) },
            text = { Text(resultText, textAlign = TextAlign.Center) },
            confirmButton = { Button(onClick = onDismiss) { Text("完成") } })
    }
}
