package com.example.apps

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.MainActivity
import com.example.service.AppLimitAccessibilityService
import com.example.ui.theme.MinimalBg
import com.example.ui.theme.MinimalPurpleLight
import com.example.ui.theme.MinimalPurplePrimary
import com.example.ui.theme.MinimalTextMain
import com.example.ui.theme.MinimalTextMuted
import com.example.ui.theme.MinimalTileBg
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch

class LauncherActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                LauncherScreen()
            }
        }
    }
}

@Composable
private fun LauncherScreen() {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val store = remember { AppControlStore(appContext) }
    val limitStore = remember { AppLimitStore(appContext) }
    val repository = remember { InstalledAppRepository(appContext) }
    val coroutineScope = rememberCoroutineScope()

    var apps by remember { mutableStateOf<List<LauncherAppInfo>>(emptyList()) }
    var pinned by remember { mutableStateOf(store.getPinnedPackages()) }
    var hidden by remember { mutableStateOf(store.getHiddenPackages()) }
    var limits by remember { mutableStateOf(effectiveLimits(limitStore)) }
    var isLoading by remember { mutableStateOf(true) }
    var statusMessage by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var hasUsageAccess by remember { mutableStateOf(repository.hasUsageAccess()) }
    var isDefaultHome by remember { mutableStateOf(context.isDefaultHome()) }
    var pendingLaunch by remember { mutableStateOf<LauncherAppInfo?>(null) }
    var drawerOpen by remember { mutableStateOf(false) }
    var folders by remember { mutableStateOf(store.getFolders()) }
    var openFolder by remember { mutableStateOf<String?>(null) }
    var folderTarget by remember { mutableStateOf<LauncherAppInfo?>(null) }

    fun reloadApps(resort: Boolean = false) {
        coroutineScope.launch {
            // Only the very first load shows a spinner; returning home keeps
            // the current grid on screen while data refreshes silently.
            if (apps.isEmpty()) isLoading = true
            try {
                apps = repository.loadLauncherApps(store, resort = resort)
                pinned = store.getPinnedPackages()
                hidden = store.getHiddenPackages()
                limits = effectiveLimits(limitStore)
                folders = store.getFolders()
                statusMessage = if (resort) "已按最新使用数据重新排序" else ""
            } catch (e: Exception) {
                statusMessage = "读取应用列表失败：${e.message.orEmpty()}"
            } finally {
                hasUsageAccess = repository.hasUsageAccess()
                isDefaultHome = context.isDefaultHome()
                isLoading = false
            }
        }
    }

    val homeRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultHome = context.isDefaultHome()
        reloadApps()
    }

    LifecycleResumeEffect(Unit) {
        reloadApps()
        onPauseOrDispose { }
    }

    BackHandler(enabled = isDefaultHome) {
        // A home screen must not finish itself when the user presses Back.
    }

    fun onAppClicked(app: LauncherAppInfo) {
        // Friction for limited apps: show today's usage before opening.
        if (limits.containsKey(app.packageName)) {
            pendingLaunch = app
        } else {
            launchApp(context, store, app)
        }
    }

    @Composable
    fun AppTile(app: LauncherAppInfo) {
        LauncherAppTile(
            app = app,
            limitMinutes = limits[app.packageName],
            usedMinutesToday = limitStore.getUsedSecondsToday(app.packageName) / 60,
            isPinned = app.packageName in pinned,
            isHidden = app.packageName in hidden,
            folderName = folders.entries.firstOrNull {
                app.packageName in it.value
            }?.key,
            onClick = { onAppClicked(app) },
            onTogglePin = {
                store.setPinned(app.packageName, app.packageName !in pinned)
                pinned = store.getPinnedPackages()
            },
            onToggleHidden = {
                store.setHidden(app.packageName, app.packageName !in hidden)
                hidden = store.getHiddenPackages()
            },
            onAddToFolder = { folderTarget = app },
            onRemoveFromFolder = {
                store.removeFromFolder(app.packageName)
                folders = store.getFolders()
            },
            onSetLimit = { openAppLimit(context) },
            onAppInfo = { openAppInfo(context, app.packageName) },
            onUninstall = { uninstallApp(context, app.packageName) }
        )
    }

    val searching = query.isNotBlank()
    val visibleApps = apps.filter { app ->
        if (searching) {
            app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        } else {
            app.packageName !in hidden
        }
    }
    val pinnedApps = if (searching) {
        emptyList()
    } else {
        pinned.mapNotNull { pkg -> visibleApps.firstOrNull { it.packageName == pkg } }
    }
    val folderMembers = folders.values.flatten().toSet()
    val restApps = visibleApps.filter {
        it.packageName !in pinned && it.packageName !in folderMembers
    }
    val frequentApps = if (searching) visibleApps else restApps.take(HOME_FREQUENT_COUNT)
    val drawerApps = apps
        .filter { app ->
            if (searching) {
                app.label.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)
            } else {
                app.packageName !in hidden
            }
        }
        .sortedBy { it.label.lowercase() }
    val todayTotalMillis = apps.sumOf { it.todayUsageMillis }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MinimalBg
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (!AppLimitAccessibilityService.lockScreen()) {
                                statusMessage =
                                    "双击锁屏需要先开启无障碍服务（应用限时页里开）"
                            }
                        }
                    )
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Apps,
                    contentDescription = null,
                    tint = MinimalPurplePrimary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "常用优先",
                        color = MinimalTextMain,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (hasUsageAccess) {
                            "今日已用 ${formatDuration(todayTotalMillis)}"
                        } else {
                            "顺序固定，点刷新才按使用频率重排"
                        },
                        color = MinimalTextMuted,
                        fontSize = 12.sp
                    )
                }
                IconButton(onClick = { reloadApps(resort = true) }) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "按使用频率重新排序",
                        tint = MinimalPurplePrimary
                    )
                }
                IconButton(onClick = { openNetworkWhitelist(context) }) {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = "联网白名单",
                        tint = MinimalPurplePrimary
                    )
                }
                IconButton(onClick = { openHomeSettings(context) }) {
                    Icon(
                        imageVector = Icons.Default.Home,
                        contentDescription = "切换桌面",
                        tint = MinimalPurplePrimary
                    )
                }
                IconButton(onClick = { openDetoxSettings(context) }) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "设置",
                        tint = MinimalPurplePrimary
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜索应用") },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null)
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "清空搜索")
                        }
                    }
                } else {
                    null
                },
                shape = RoundedCornerShape(16.dp)
            )

            if (!isDefaultHome) {
                HomeRoleCard(
                    onRequestHomeRole = {
                        requestHomeRole(context, homeRoleLauncher)
                    }
                )
            }

            if (!hasUsageAccess) {
                UsageAccessCard(
                    onRequestUsageAccess = {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                )
            }

            if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    color = MinimalTextMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }

            when {
                isLoading && apps.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MinimalPurplePrimary)
                    }
                }

                visibleApps.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (searching) "没有匹配的应用" else "未找到可启动的应用",
                            color = MinimalTextMuted
                        )
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (pinnedApps.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                SectionLabel("置顶")
                            }
                            items(items = pinnedApps, key = { "pin_${it.packageName}" }) { app ->
                                AppTile(app)
                            }
                        }
                        if (!searching && folders.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                SectionLabel("文件夹")
                            }
                            items(
                                items = folders.entries.toList(),
                                key = { "folder_${it.key}" }
                            ) { (name, members) ->
                                FolderTile(
                                    name = name,
                                    memberApps = members.mapNotNull { pkg ->
                                        apps.firstOrNull { it.packageName == pkg }
                                    },
                                    onClick = { openFolder = name }
                                )
                            }
                        }
                        if (frequentApps.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                SectionLabel(if (searching) "搜索结果" else "常用")
                            }
                            items(items = frequentApps, key = { it.packageName }) { app ->
                                AppTile(app)
                            }
                        }
                    }
                }
            }

            // Bottom bar: swipe up or tap to open the app drawer.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MinimalTileBg)
                    .clickable { drawerOpen = true }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures { _, dragAmount ->
                            if (dragAmount < -12f) drawerOpen = true
                        }
                    }
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowUp,
                    contentDescription = null,
                    tint = MinimalPurplePrimary
                )
                Text(
                    text = "全部应用（上滑打开 · 双击空白锁屏）",
                    color = MinimalTextMuted,
                    fontSize = 12.sp
                )
            }
            }
        }
    }

    if (drawerOpen) {
        AppDrawer(
            apps = drawerApps,
            query = query,
            onQueryChange = { query = it },
            onClose = { drawerOpen = false },
            tile = { app -> AppTile(app) }
        )
    }

    openFolder?.let { folderName ->
        val members = folders[folderName].orEmpty()
            .mapNotNull { pkg -> apps.firstOrNull { it.packageName == pkg } }
        AlertDialog(
            onDismissRequest = { openFolder = null },
            title = { Text(folderName) },
            text = {
                if (members.isEmpty()) {
                    Text("文件夹是空的")
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.heightIn(max = 420.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(items = members, key = { it.packageName }) { app ->
                            AppTile(app)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { openFolder = null }) { Text("关闭") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        store.deleteFolder(folderName)
                        folders = store.getFolders()
                        openFolder = null
                    }
                ) { Text("解散文件夹") }
            }
        )
    }

    folderTarget?.let { app ->
        var newFolderName by remember(app.packageName) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { folderTarget = null },
            title = { Text("把「${app.label}」加入文件夹") },
            text = {
                Column {
                    folders.keys.forEach { name ->
                        TextButton(
                            onClick = {
                                store.addToFolder(app.packageName, name)
                                folders = store.getFolders()
                                folderTarget = null
                            }
                        ) { Text(name) }
                    }
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it },
                        label = { Text("新建文件夹") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newFolderName.isNotBlank()) {
                            store.addToFolder(app.packageName, newFolderName)
                            folders = store.getFolders()
                        }
                        folderTarget = null
                    }
                ) { Text("创建并加入") }
            },
            dismissButton = {
                TextButton(onClick = { folderTarget = null }) { Text("取消") }
            }
        )
    }

    pendingLaunch?.let { app ->
        val limit = limits[app.packageName] ?: 0
        val usedMinutes = limitStore.getUsedSecondsToday(app.packageName) / 60
        val overLimit = usedMinutes >= limit
        AlertDialog(
            onDismissRequest = { pendingLaunch = null },
            title = { Text(app.label) },
            text = {
                Text(
                    if (overLimit) {
                        "今天已经用了 $usedMinutes 分钟，超过了 $limit 分钟的限时。还要打开吗？"
                    } else {
                        "今天已用 $usedMinutes 分钟，限时 $limit 分钟，还剩 ${limit - usedMinutes} 分钟。"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingLaunch = null
                        launchApp(context, store, app)
                    }
                ) {
                    Text(if (overLimit) "仍然打开" else "打开")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingLaunch = null }) {
                    Text("不打开了")
                }
            }
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = MinimalTextMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun HomeRoleCard(onRequestHomeRole: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MinimalPurpleLight),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "设为默认桌面",
                color = MinimalTextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "按 Home 键直接回到这里，常用应用永远在顺手的位置。",
                color = MinimalTextMuted,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(onClick = onRequestHomeRole) {
                Text("设为默认桌面")
            }
        }
    }
}

@Composable
private fun UsageAccessCard(onRequestUsageAccess: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MinimalTileBg),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "开启使用情况访问",
                color = MinimalTextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "用于统计启动次数、今日屏幕时间和排序，不开启也能用，只是排得不准。",
                color = MinimalTextMuted,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(onClick = onRequestUsageAccess) {
                Text("去开启")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LauncherAppTile(
    app: LauncherAppInfo,
    limitMinutes: Int?,
    usedMinutesToday: Long,
    isPinned: Boolean,
    isHidden: Boolean,
    folderName: String?,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleHidden: () -> Unit,
    onAddToFolder: () -> Unit,
    onRemoveFromFolder: () -> Unit,
    onSetLimit: () -> Unit,
    onAppInfo: () -> Unit,
    onUninstall: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val overLimit = limitMinutes != null && usedMinutesToday >= limitMinutes

    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MinimalTileBg)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true }
                )
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                bitmap = app.icon,
                contentDescription = app.label,
                modifier = Modifier
                    .size(50.dp)
                    .alpha(if (overLimit || isHidden) 0.45f else 1f),
                colorFilter = if (overLimit) {
                    ColorFilter.colorMatrix(
                        ColorMatrix().apply { setToSaturation(0f) }
                    )
                } else {
                    null
                }
            )
            Spacer(modifier = Modifier.height(7.dp))
            Text(
                text = app.label,
                color = MinimalTextMain,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = when {
                    isHidden -> "已隐藏"
                    limitMinutes != null -> "$usedMinutesToday/$limitMinutes 分钟"
                    else -> frequencyLabel(app)
                },
                color = if (overLimit) {
                    MaterialTheme.colorScheme.error
                } else {
                    MinimalTextMuted
                },
                fontSize = 10.sp,
                maxLines = 1
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            DropdownMenuItem(
                text = { Text(if (isPinned) "取消置顶" else "置顶") },
                onClick = {
                    menuExpanded = false
                    onTogglePin()
                }
            )
            DropdownMenuItem(
                text = { Text(if (isHidden) "取消隐藏" else "隐藏") },
                onClick = {
                    menuExpanded = false
                    onToggleHidden()
                }
            )
            DropdownMenuItem(
                text = { Text("加入文件夹") },
                onClick = {
                    menuExpanded = false
                    onAddToFolder()
                }
            )
            if (folderName != null) {
                DropdownMenuItem(
                    text = { Text("移出文件夹「$folderName」") },
                    onClick = {
                        menuExpanded = false
                        onRemoveFromFolder()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("设置限时") },
                onClick = {
                    menuExpanded = false
                    onSetLimit()
                }
            )
            DropdownMenuItem(
                text = { Text("应用信息") },
                onClick = {
                    menuExpanded = false
                    onAppInfo()
                }
            )
            DropdownMenuItem(
                text = { Text("卸载") },
                onClick = {
                    menuExpanded = false
                    onUninstall()
                }
            )
        }
    }
}

private fun frequencyLabel(app: LauncherAppInfo): String {
    if (app.launchCount > 0) return "${app.launchCount} 次"
    if (app.usageTimeMillis <= 0L) return "未使用"
    val minutes = app.usageTimeMillis / 60_000L
    return when {
        minutes < 1L -> "<1 分钟"
        minutes < 60L -> "$minutes 分钟"
        else -> "${minutes / 60L} 小时"
    }
}

private fun formatDuration(millis: Long): String {
    val minutes = millis / 60_000L
    return when {
        minutes < 1L -> "不到 1 分钟"
        minutes < 60L -> "$minutes 分钟"
        else -> "${minutes / 60L} 小时 ${minutes % 60L} 分钟"
    }
}

private fun launchApp(
    context: Context,
    store: AppControlStore,
    app: LauncherAppInfo
) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        ?: return
    store.recordAppLaunch(app.packageName)
    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    context.startActivity(launchIntent)
}

private fun openAppLimit(context: Context) {
    context.startActivity(Intent(context, AppLimitActivity::class.java))
}

private fun openAppInfo(context: Context, packageName: String) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun uninstallApp(context: Context, packageName: String) {
    val intent = Intent(
        Intent.ACTION_DELETE,
        Uri.fromParts("package", packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun requestHomeRole(
    context: Context,
    launcher: androidx.activity.result.ActivityResultLauncher<Intent>
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager.isRoleAvailable(RoleManager.ROLE_HOME) &&
            !roleManager.isRoleHeld(RoleManager.ROLE_HOME)
        ) {
            launcher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME))
            return
        }
    }
    openHomeSettings(context)
}

private fun openHomeSettings(context: Context) {
    val settingsIntent = Intent(Settings.ACTION_HOME_SETTINGS)
    if (settingsIntent.resolveActivity(context.packageManager) != null) {
        context.startActivity(settingsIntent)
        return
    }

    // Some vendor Android builds do not expose ACTION_HOME_SETTINGS.
    // Triggering HOME selection still lets the user choose another launcher.
    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
    }
    context.startActivity(Intent.createChooser(homeIntent, "选择桌面"))
}

private fun Context.isDefaultHome(): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = getSystemService(RoleManager::class.java)
        if (roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
            return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
        }
    }
    val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
    return resolved?.activityInfo?.packageName == packageName
}

private fun openNetworkWhitelist(context: Context) {
    context.startActivity(Intent(context, NetworkWhitelistActivity::class.java))
}

private fun openDetoxSettings(context: Context) {
    context.startActivity(Intent(context, MainActivity::class.java))
}

@Composable
private fun FolderTile(
    name: String,
    memberApps: List<LauncherAppInfo>,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MinimalPurpleLight)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(50.dp),
            contentAlignment = Alignment.Center
        ) {
            if (memberApps.isEmpty()) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = name,
                    tint = MinimalPurplePrimary,
                    modifier = Modifier.size(40.dp)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    memberApps.take(4).chunked(2).forEach { rowApps ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            rowApps.forEach { app ->
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = name,
            color = MinimalTextMain,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Text(
            text = "${memberApps.size} 个应用",
            color = MinimalTextMuted,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

/** Full-screen app drawer: every app, alphabetical, with search. */
@Composable
private fun AppDrawer(
    apps: List<LauncherAppInfo>,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    tile: @Composable (LauncherAppInfo) -> Unit
) {
    BackHandler { onClose() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "全部应用",
                    color = MinimalTextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "关闭抽屉",
                        tint = MinimalPurplePrimary
                    )
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜索应用") },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null)
                },
                shape = RoundedCornerShape(16.dp)
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(items = apps, key = { it.packageName }) { app ->
                    tile(app)
                }
            }
        }
    }
}

private const val HOME_FREQUENT_COUNT = 16

/** Standing limits plus today's granted extensions, for badges and prompts. */
private fun effectiveLimits(limitStore: AppLimitStore): Map<String, Int> {
    return limitStore.getAllLimits().keys.associateWith { packageName ->
        limitStore.getEffectiveLimitMinutes(packageName) ?: 0
    }
}
