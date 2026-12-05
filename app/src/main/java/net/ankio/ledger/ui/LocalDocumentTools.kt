package net.ankio.ledger.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.ankio.ledger.data.LegacyLedgerImport
import net.ankio.ledger.ledger

/** Main-thread owner of the two local-only document flows. No document bytes enter the WebView. */
internal class LocalDocumentTools(private val activity: MainActivity) {
    private val resolver get() = activity.contentResolver
    private var pending = 0
    private var busy = false
    private var preview: MintDialog? = null

    fun pickLegacy() = pick(LEGACY, Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "text/csv", "application/csv", "text/comma-separated-values", "text/plain", "application/octet-stream", "application/vnd.ms-excel"))
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
    })

    fun showArchive() {
        if (pending != 0 || preview != null) return
        loadArchive(0)
    }

    private fun loadArchive(offset: Int): Unit = runOperation("旧账档案读取失败，请重新打开") {
        val store = activity.ledger.store
        val (ext, page) = withContext(Dispatchers.IO) {
            val ext = LegacyLedgerImport.originalExtension(store)
            ext to ext?.let { LegacyLedgerImport.archive(store, offset, PAGE_SIZE) }
        }
        if (activity.isFinishing || activity.isDestroyed) return@runOperation
        if (page == null) {
            activity.message("暂无旧账原件，请先导入旧账")
            return@runOperation
        }
        val sheet = MintDialog(activity, "旧账原件与明细", "关联退款、代付等仅作只读档案，不计入新的原生消费图。")
        preview = sheet
        sheet.dialog.setOnDismissListener { if (preview === sheet) preview = null }
        sheet.label("第 ${offset / PAGE_SIZE + 1} 页 · 共 ${page.total} 条明细")
        sheet.content.addView(sheet.text(page.text).apply { setTextIsSelectable(true) })
        val previous = sheet.action("上一页") { sheet.dismiss(); loadArchive(offset - PAGE_SIZE) }
        previous.isEnabled = offset > 0
        val next = sheet.action("下一页") { sheet.dismiss(); loadArchive(offset + PAGE_SIZE) }
        next.isEnabled = page.hasNext
        sheet.fixedActions(previous, next)
        sheet.action("原样导出旧账") {
            if (ext != "json" && ext != "csv") return@action
            preview = null
            sheet.dismiss()
            pick(ORIGINAL, Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = if (ext == "json") "application/json" else "text/csv"
                putExtra(Intent.EXTRA_TITLE, "旧账原件.$ext")
            })
        }
        sheet.show()
    }

    fun pickApkTarget() {
        if (!activity.applicationInfo.splitSourceDirs.isNullOrEmpty()) {
            activity.message("当前为拆分 APK，不能保存为单个安装包")
            return
        }
        pick(APK, Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            type = "application/vnd.android.package-archive"
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            putExtra(Intent.EXTRA_TITLE, "ExpenseTracker-${info.versionName ?: info.longVersionCode}.apk")
        })
    }

    private fun pick(code: Int, intent: Intent) {
        if (busy || pending != 0 || preview != null) return
        pending = code
        try {
            intent.addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            activity.startActivityForResult(intent, code)
        } catch (_: Exception) {
            pending = 0
            activity.message("无法打开系统文件选择器")
        }
    }

    fun result(code: Int, result: Int, data: Intent?): Boolean {
        if (code != LEGACY && code != APK && code != ORIGINAL) return false
        if (pending != code) return true
        pending = 0
        if (result != Activity.RESULT_OK) return true
        val uri = data?.data
        if (uri == null || uri.scheme != "content" || data.clipData != null) {
            activity.message("请选择一个本机文档")
        } else when (code) {
            APK -> saveApk(uri)
            ORIGINAL -> runOperation("未能保存旧账原件，请检查原件和目标位置") {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use {
                        check(LegacyLedgerImport.exportOriginal(activity.ledger.store, it))
                    }
                }
                activity.message("旧账原件已保存")
            }
            LEGACY -> readLegacy(uri)
        }
        return true
    }

    fun saveState(out: android.os.Bundle) = out.putInt("localDocumentRequest", pending)
    fun restoreState(state: android.os.Bundle?) { pending = state?.getInt("localDocumentRequest") ?: 0 }
    fun close() { preview?.dismiss(); preview = null }

    private fun runOperation(failure: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        activity.uiScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { activity.message(failure) }
            finally { busy = false }
        }
    }

    private fun readLegacy(uri: Uri) = runOperation("无法读取旧版账本，请选择 v0.13.0 完整 JSON 或九列原生 CSV") {
        val doc = try {
            withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { LegacyLedgerImport.read(it) }
            }
        } catch (e: IllegalArgumentException) {
            android.widget.Toast.makeText(activity, legacyReadWarning(e.message), android.widget.Toast.LENGTH_LONG).show()
            return@runOperation
        }
        val info = withContext(Dispatchers.IO) { LegacyLedgerImport.preview(activity.ledger.store, doc) }
        if (activity.isFinishing || activity.isDestroyed) return@runOperation
        val sheet = MintDialog(activity, "从旧版记账导入", "只读预览 · 尚未写入账本")
        preview = sheet
        sheet.content.addView(sheet.text(info.summary))
        val confirmation = LegacyConfirmation(info.canImport) {
            sheet.dismiss()
            runOperation("旧版账本导入失败") {
                val count = withContext(Dispatchers.IO) { LegacyLedgerImport.apply(activity.ledger.store, doc) }
                activity.ledger.changed()
                activity.message(if (count == 0) "旧账原件已归档，可在旧账明细中查看" else "已转入新账本 $count 笔，原件已归档")
            }
        }
        sheet.dialog.setOnDismissListener {
            confirmation.cancel()
            if (preview === sheet) preview = null
        }
        if (info.canImport) sheet.action(if (info.count == 0) "确认保存旧账档案" else "确认转入 ${info.count} 笔并保存原件", true) {
            if (sheet.dialog.isShowing) confirmation.confirm()
        } else sheet.content.addView(sheet.text("当前文件不可导入", 14, MintDialog.MUTED))
        sheet.action(if (info.canImport) "取消" else "关闭") { sheet.dismiss() }
        sheet.show()
    }

    private fun saveApk(uri: Uri) = runOperation("安装包未能保存或未通过校验，请检查目标位置") {
        withContext(Dispatchers.IO) {
            val app = activity.applicationInfo
            val source = installedApk(app.publicSourceDir, app.sourceDir, app.splitSourceDirs)
            copyVerifiedApk(source, { resolver.openOutputStream(uri, "wt") }, { resolver.openInputStream(uri) })
        }
        activity.message("安装包已保存，长度和 SHA-256 校验一致")
    }

    private companion object {
        const val LEGACY = 7411
        const val APK = 7412
        const val ORIGINAL = 7413
        const val PAGE_SIZE = 20
    }
}
