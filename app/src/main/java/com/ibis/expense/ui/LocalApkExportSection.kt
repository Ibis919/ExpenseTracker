package com.ibis.expense.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private object CreateLocalApk : ActivityResultContracts.CreateDocument("application/vnd.android.package-archive") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun LocalApkExportSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val busy = picking || working
    fun source() = context.applicationInfo.run { localApkSource(publicSourceDir, sourceDir, splitSourceDirs) }

    val picker = rememberLauncherForActivityResult(CreateLocalApk) { uri ->
        picking = false
        if (uri != null) {
            working = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        copyLocalApk(source(), { resolver.openOutputStream(uri, "wt") }, { resolver.openInputStream(uri) })
                    }
                    message = "APK 已导出。"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The provider may have offered replacement of an existing document. Never guess ownership.
                    message = "导出失败：${e.localizedMessage.orEmpty()} 请检查剩余空间和目标位置，勿使用可能残缺的文件。"
                } finally {
                    working = false
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    OutlinedButton(
        onClick = {
            if (!picking && !working) {
                working = true
                message = ""
                scope.launch {
                    try {
                        val name = withContext(Dispatchers.IO) {
                            source() // Reject split or missing APKs before creating a document.
                            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
                            check(!version.isNullOrBlank()) { "无法读取当前版本。" }
                            "ExpenseTracker-$version.apk"
                        }
                        picking = true
                        picker.launch(name)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        picking = false
                        message = "无法导出：${e.localizedMessage.orEmpty()}"
                    } finally {
                        working = false
                    }
                }
            }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(16.dp)
    ) { Text(if (busy) "正在导出…" else "导出当前安装的 APK") }
    Text("APK 不含记账流水。换机时，请另外导出完整备份。", style = MaterialTheme.typography.bodySmall)
    if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
}
