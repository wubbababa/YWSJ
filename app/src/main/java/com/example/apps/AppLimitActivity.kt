package com.example.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.service.AppLimitAccessibilityService
import com.example.ui.theme.MinimalBg
import com.example.ui.theme.MinimalPurplePrimary
import com.example.ui.theme.MinimalTextMain
import com.example.ui.theme.MinimalTextMuted
import com.example.ui.theme.MinimalTileBg
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.TomatoRed
import kotlinx.coroutines.launch

class AppLimitActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                AppLimitScreen(onBack = { finish() })
            }
        }
    }
}

@Composable
private fun AppLimitScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val store = remember { AppLimitStore(appContext) }
    val controlStore = remember { AppControlStore(appContext) }
    val repository = remember { InstalledAppRepository(appContext) }
    val coroutineScope = rememberCoroutineScope()

    var apps by remember { mutableStateOf<List<LauncherAppInfo>>(emptyList()) }
    var limits by remember { mutableStateOf(store.getAllLimits()) }
    var isLoading by remember { mutableStateOf(true) }
    var statusMessage by remember { mutableStateOf("") }
    var searchText by remember { mutableStateOf("") }
    var editingApp by remember { mutableStateOf<LauncherAppInfo?>(null) }
    var accessibilityEnabled by remember {
        mutableStateOf(isAccessibilityServiceEnabled(context))
    }
    val lastStatus by AppLimitAccessibilityService.lastStatus.collectAsState()

    fun reload() {
        coroutineScope.launch {
            isLoading = true
            try {
                apps = repository.loadLauncherApps(controlStore)
                statusMessage = ""
            } catch (e: Exception) {
                apps = emptyList()
                statusMessage = "读取应用列表失败：${e.message.orEmpty()}"
            } finally {
                limits = store.getAllLimits()
                accessibilityEnabled = isAccessibilityServiceEnabled(context)
                isLoading = false
            }
        }
    }

    LifecycleResumeEffect(Unit) {
        reload()
        onPauseOrDispose { }
    }

    val visibleApps = remember(apps, limits, searchText) {
        val filtered = if (searchText.isBlank()) {
            apps
        } else {
            apps.filter {
                it.label.contains(searchText, ignoreCase = true) ||
                    it.packageName.contains(searchText, ignoreCase = true)
            }
        }
        // Limited apps first so the user sees what is actually enforced.
        filtered.sortedByDescending { limits.containsKey(it.packageName) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MinimalBg
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = "返回",
                        tint = MinimalTextMain
                    )
                }
                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    tint = MinimalPurplePrimary,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(modifier = Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "应用限时",
                        color = MinimalTextMain,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "每个应用单独限时，到时 1 分钟后锁屏",
                        color = MinimalTextMuted,
                        fontSize = 12.sp
                    )
                }
            }

            AccessibilityStatusCard(
                enabled = accessibilityEnabled,
                lastStatus = lastStatus,
                onOpenSettings = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            )

            Text(
                text = "限时按每天累计计算，0 点重置。到时顶部会出现 60 秒倒计时，" +
                    "离开该应用可取消，也可以点按钮增加 5/15 分钟（只对今天有效）；" +
                    "倒计时结束直接锁屏。已超限的应用再打开会重新倒计时。",
                color = MinimalTextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(vertical = 10.dp)
            )

            OutlinedTextField(
                value = searchText,
                onValueChange = { searchText = it },
                placeholder = { Text("搜索应用") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }

            if (isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MinimalPurplePrimary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items = visibleApps, key = { it.packageName }) { app ->
                        AppLimitRow(
                            app = app,
                            limitMinutes = limits[app.packageName],
                            usedSecondsToday = store.getUsedSecondsToday(app.packageName),
                            onClick = { editingApp = app }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(24.dp)) }
                }
            }
        }
    }

    editingApp?.let { app ->
        LimitEditDialog(
            app = app,
            currentLimitMinutes = limits[app.packageName],
            onDismiss = { editingApp = null },
            onSave = { minutes ->
                store.setLimitMinutes(app.packageName, minutes)
                limits = store.getAllLimits()
                editingApp = null
            }
        )
    }
}

@Composable
private fun AccessibilityStatusCard(
    enabled: Boolean,
    lastStatus: String,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) MinimalTileBg else Color(0xFFFFE9E9))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (enabled) "无障碍服务已开启，限时生效中" else "无障碍服务未开启，限时不会生效",
            color = if (enabled) MinimalTextMain else TomatoRed,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = if (enabled) {
                lastStatus
            } else {
                "限时需要靠无障碍服务识别当前应用并锁屏。点下面按钮，" +
                    "在「已安装的应用」里找到「又玩手机」并开启。" +
                    "如果开关是灰的，先到系统设置的应用信息里点右上角「允许受限设置」。"
            },
            color = MinimalTextMuted,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        if (!enabled) {
            Button(
                onClick = onOpenSettings,
                colors = ButtonDefaults.buttonColors(containerColor = MinimalPurplePrimary)
            ) {
                Text("去开启无障碍服务")
            }
        }
    }
}

@Composable
private fun AppLimitRow(
    app: LauncherAppInfo,
    limitMinutes: Int?,
    usedSecondsToday: Long,
    onClick: () -> Unit
) {
    val usedMinutes = usedSecondsToday / 60L
    val overLimit = limitMinutes != null && usedSecondsToday >= limitMinutes * 60L
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MinimalTileBg)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            bitmap = app.icon,
            contentDescription = null,
            modifier = Modifier.size(40.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                color = MinimalTextMain,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "今日已用 $usedMinutes 分钟",
                color = MinimalTextMuted,
                fontSize = 12.sp
            )
        }
        Text(
            text = when {
                limitMinutes == null -> "未限时"
                overLimit -> "已超限 · 限 $limitMinutes 分钟"
                else -> "限 $limitMinutes 分钟"
            },
            color = when {
                limitMinutes == null -> MinimalTextMuted
                overLimit -> TomatoRed
                else -> MinimalPurplePrimary
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun LimitEditDialog(
    app: LauncherAppInfo,
    currentLimitMinutes: Int?,
    onDismiss: () -> Unit,
    onSave: (Int?) -> Unit
) {
    var input by remember(app.packageName) {
        mutableStateOf(currentLimitMinutes?.toString() ?: "")
    }
    val parsed = input.toIntOrNull()
    val isValid = parsed != null && parsed in 1..AppLimitStore.MAX_LIMIT_MINUTES

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("限制「${app.label}」") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "每天最多用多少分钟？到时先倒计时 60 秒，然后锁屏。",
                    fontSize = 13.sp,
                    color = MinimalTextMuted
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60, 120).forEach { preset ->
                        TextButton(onClick = { input = preset.toString() }) {
                            Text("${preset}分钟")
                        }
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { value ->
                        input = value.filter { it.isDigit() }.take(4)
                    },
                    label = { Text("自定义分钟数（1-1440）") },
                    singleLine = true,
                    isError = input.isNotEmpty() && !isValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (isValid) onSave(parsed) },
                enabled = isValid
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            Row {
                if (currentLimitMinutes != null) {
                    TextButton(onClick = { onSave(null) }) {
                        Text("取消限时", color = TomatoRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
        }
    )
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = ComponentName(context, AppLimitAccessibilityService::class.java)
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    return enabledServices.split(':').any { entry ->
        ComponentName.unflattenFromString(entry) == expected
    }
}
