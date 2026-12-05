@file:OptIn(ExperimentalMaterial3Api::class)

package com.ibis.expense.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ibis.expense.updater.UpdateInfo
import com.ibis.expense.updater.UpdateManager
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

@Composable
fun CsvImportDialog(vm: AppViewModel, uri: Uri, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isImporting by remember { mutableStateOf(false) }

    fun runImport(replace: Boolean) {
        if (isImporting) return
        isImporting = true
        scope.launch {
            try {
                vm.importCsv(uri, replace)
                    .onSuccess { outcome ->
                        val msg = if (outcome.skipped > 0) {
                            "成功导入 ${outcome.imported} 条，跳过 ${outcome.skipped} 条无效记录"
                        } else {
                            "成功导入 ${outcome.imported} 条记录"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        onDismiss()
                    }
                    .onFailure { e ->
                        Toast.makeText(context, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
            } finally {
                isImporting = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        title = { Text("导入数据") },
        text = {
            Column {
                Text(if (isImporting) "正在导入，请稍候…" else "选择导入方式：")
                Spacer(Modifier.height(8.dp))
                Text(
                    "合并导入：保留现有记录，追加 CSV 中的记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { runImport(replace = true) },
                    enabled = !isImporting,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("清空后导入")
                }
                Text(
                    "清空后导入：替换全部流水。CSV 不含余额、预算和规则，换机请用完整备份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { runImport(replace = false) }, enabled = !isImporting) {
                Text("合并导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isImporting) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun ImportSourceDialog(
    onPickLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入 CSV") },
        text = {
            Column {
                Text("从哪里导入？")
                Spacer(Modifier.height(16.dp))
                Button(onClick = onPickLocal, modifier = Modifier.fillMaxWidth()) {
                    Text("📁 从本机文件选择")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "通过系统文件选择器从下载、文档等位置选取 CSV 文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text("💬 从微信等应用导入")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "在微信中点击收到的 CSV 文件 → 右上角「···」→「用其他应用打开」→ 选择「记账」，即可直接导入，无需先保存到本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun ExportSourceDialog(
    onShare: () -> Unit,
    onSaveLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出 CSV") },
        text = {
            Column {
                Text("导出到哪里？")
                Spacer(Modifier.height(16.dp))
                Button(onClick = onShare, modifier = Modifier.fillMaxWidth()) {
                    Text("💬 分享到微信等应用")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "通过系统分享面板发送，可直接发到微信聊天或文件传输助手。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onSaveLocal, modifier = Modifier.fillMaxWidth()) {
                    Text("💾 保存到本机")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "通过系统保存对话框存到下载、文档等任意位置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
fun SettingsScreen(
    vm: AppViewModel,
    onDone: () -> Unit,
    onOpenTrash: () -> Unit = onDone,
    onOpenRecurring: () -> Unit = onDone,
    onOpenCategories: () -> Unit = onDone
) {
    val budget by vm.budgetCents.collectAsState()
    var text by remember(budget) { mutableStateOf(centsToInput(budget)) }
    val cents = parseAmountToCents(text)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lastBackup by vm.lastBackup.collectAsState()
    val backupError by vm.backupError.collectAsState()
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showImportSource by remember { mutableStateOf(false) }
    var showExportSource by remember { mutableStateOf(false) }
    val currentVersion = remember { UpdateManager.currentVersion(context) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloadProgress by remember { mutableIntStateOf(-1) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }

    fun checkForUpdate() {
        if (isCheckingUpdate) return
        isCheckingUpdate = true
        scope.launch {
            try {
                val info = UpdateManager.checkLatest(currentVersion)
                isCheckingUpdate = false
                if (info == null) {
                    Toast.makeText(context, "已是最新版本 v$currentVersion", Toast.LENGTH_SHORT).show()
                } else {
                    updateInfo = info
                }
            } catch (e: Exception) {
                isCheckingUpdate = false
                Toast.makeText(context, "检查失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun startDownload(info: UpdateInfo) {
        updateInfo = null
        downloadProgress = 0
        scope.launch {
            try {
                val file = UpdateManager.downloadApk(context, info.apkUrl) { p -> downloadProgress = p }
                downloadProgress = -1
                if (!UpdateManager.canRequestInstall(context)) {
                    Toast.makeText(context, "请先允许本应用安装未知应用，授权后重试", Toast.LENGTH_LONG).show()
                    context.startActivity(UpdateManager.installPermissionIntent(context))
                } else {
                    UpdateManager.installApk(context, file)
                }
            } catch (e: Exception) {
                downloadProgress = -1
                updateError = "下载失败：${e.message}。可在 GitHub Releases 手动下载。"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> pendingImportUri = uri }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                vm.exportCsvTo(uri)
                    .onSuccess { Toast.makeText(context, "已导出 $it 条记录", Toast.LENGTH_LONG).show() }
                    .onFailure { e -> Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    fun shareCsv() {
        scope.launch {
            val file = vm.exportCsvForShare()
            if (file == null) {
                Toast.makeText(context, "暂无记录可导出", Toast.LENGTH_SHORT).show()
            } else {
                val uri = FileProvider.getUriForFile(context, "com.ibis.expense.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "分享记账数据"))
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text("每月预算", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter { c -> c.isDigit() || c == '.' } },
                label = { Text("金额（元）") },
                modifier = Modifier.fillMaxWidth(),
                isError = text.isNotBlank() && cents == null,
                supportingText = {
                    if (text.isNotBlank() && cents == null) Text("请输入正确金额，最多两位小数")
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "每月 1 号自动重置为该预算，无需手动操作。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    cents?.let {
                        vm.setBudgetCents(it)
                        onDone()
                    }
                },
                enabled = cents != null,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("保存", style = MaterialTheme.typography.titleMedium)
            }

            Spacer(Modifier.height(32.dp))
            Text("数据", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "自动备份",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = lastBackup?.let {
                            "每天首次打开应用时自动备份，保留最近 7 份。\n最近备份：${it.format(DateTimeFormatter.ofPattern("yyyy年M月d日"))}"
                        } ?: "每天首次打开应用时自动备份，保留最近 7 份。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            backupError?.let { Text("自动备份失败：$it", style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(12.dp))
            BackupSection(vm)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { showExportSource = true },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("📤 导出 CSV")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showImportSource = true },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("📥 导入 CSV")
            }
            Spacer(Modifier.height(8.dp))
            BankImportSection(vm)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenRecurring,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("🔁 周期记账")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenCategories,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("🏷 分类管理")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenTrash,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("🗑 回收站")
            }

            Spacer(Modifier.height(32.dp))
            Text("关于", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { checkForUpdate() },
                enabled = !isCheckingUpdate,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(if (isCheckingUpdate) "检查中…" else "🔍 检查更新")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "当前版本：v$currentVersion",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "更新源：jsDelivr CDN（国内直连）+ GitHub 兜底，仅检查更新时联网，记账数据不出本机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LocalApkExportSection()
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showExportSource) {
        ExportSourceDialog(
            onShare = {
                showExportSource = false
                shareCsv()
            },
            onSaveLocal = {
                showExportSource = false
                val stamp = java.time.LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
                exportLauncher.launch("记账-$stamp.csv")
            },
            onDismiss = { showExportSource = false }
        )
    }

    if (showImportSource) {
        ImportSourceDialog(
            onPickLocal = {
                showImportSource = false
                importLauncher.launch(
                    arrayOf("text/csv", "text/comma-separated-values", "application/csv", "text/plain")
                )
            },
            onDismiss = { showImportSource = false }
        )
    }

    pendingImportUri?.let { uri ->
        CsvImportDialog(vm = vm, uri = uri, onDismiss = { pendingImportUri = null })
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { updateInfo = null },
            title = { Text("发现新版本 v${info.version}") },
            text = {
                Column {
                    Text("当前版本 v$currentVersion")
                    Spacer(Modifier.height(12.dp))
                    Text(
                        info.notes,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 12
                    )
                }
            },
            confirmButton = {
                Button(onClick = { startDownload(info) }) { Text("立即更新") }
            },
            dismissButton = {
                TextButton(onClick = { updateInfo = null }) { Text("下次再说") }
            }
        )
    }

    if (downloadProgress >= 0) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在下载新版本") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = { downloadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "$downloadProgress%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = {}
        )
    }

    updateError?.let { msg ->
        AlertDialog(
            onDismissRequest = { updateError = null },
            title = { Text("更新失败") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { updateError = null }) { Text("知道了") }
            }
        )
    }
}
