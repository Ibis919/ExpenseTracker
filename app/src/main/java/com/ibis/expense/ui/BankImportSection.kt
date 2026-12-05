package com.ibis.expense.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ibis.expense.data.TransactionType
import java.time.LocalDate
import kotlinx.coroutines.launch

@Composable
internal fun BankImportSection(vm: AppViewModel) {
    var picking by remember { mutableStateOf(false) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (picking) uri = it
        picking = false
    }
    OutlinedButton(
        onClick = {
            if (!picking && uri == null) {
                picking = true
                message = null
                try {
                    picker.launch(arrayOf("*/*"))
                } catch (e: android.content.ActivityNotFoundException) {
                    picking = false
                    message = "无法打开系统文件选择器"
                }
            }
        },
        enabled = !picking && uri == null,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp)
    ) { Text("导入银行流水") }
    message?.let { Text(it) }
    uri?.let { file ->
        BankWizard(vm, file, onClose = { uri = null }, onSuccess = {
            message = "已追加 $it 条流水"
            uri = null
        })
    }
}

internal fun BankMapping.validFor(headers: List<String>): Boolean {
    val active = buildList {
        add(date)
        if (split) { add(outflow); add(inflow) } else add(amount)
        if (note != -1) add(note)
    }
    return active.all { it in headers.indices } && active.distinct().size == active.size
}

@Composable
private fun BankWizard(vm: AppViewModel, uri: Uri, onClose: () -> Unit, onSuccess: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var table by remember { mutableStateOf<BankTable?>(null) }
    var mapping by remember { mutableStateOf(BankMapping()) }
    var account by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<BankPreview?>(null) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var generating by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }

    // Read only. No append is launched from composition or restored state.
    LaunchedEffect(uri) {
        vm.readBankFile(uri).onSuccess {
            mapping = guessBankMapping(it)
            table = it
        }.onFailure { error = "读取失败：${it.localizedMessage ?: "无法解析此文件"}" }
    }

    val source = table
    val review = preview
    Dialog(onDismissRequest = { if (!submitting) onClose() }) {
        Surface(shape = RoundedCornerShape(16.dp)) {
            // Keep actions in the scroll area too: even landscape at large font sizes stays usable.
            key(review != null) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item { Text(if (review == null) "银行流水 · 字段映射" else "银行流水 · 只读预览",
                        style = MaterialTheme.typography.titleMedium) }
                    item { TextButton(onClick = { if (!submitting) onClose() }, enabled = !submitting) { Text("取消") } }
                    error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    when {
                        source == null -> if (error == null) item { Text("正在读取文件…") }
                        generating -> item { Text("正在生成只读预览…") }
                        review == null -> {
                            item { BankMappingForm(source.headers, mapping, account, { mapping = it }, { account = it }) }
                            item {
                                val valid = mapping.validFor(source.headers)
                                if (!valid) Text("请选择日期及金额所需的列，各字段不能使用同一列。")
                                Button(onClick = {
                                    if (!generating && preview == null && mapping.validFor(source.headers)) {
                                        generating = true
                                        error = null
                                        scope.launch {
                                            try {
                                                vm.previewBankImport(source, mapping, account).onSuccess { next ->
                                                    selected = next.rows.asSequence().filter { it.record != null && !it.possibleDuplicate }
                                                        .map { it.number }.toSet()
                                                    preview = next
                                                }.onFailure { error = "预览失败：${it.localizedMessage ?: "请检查字段映射"}" }
                                            } finally { generating = false }
                                        }
                                    }
                                }, enabled = valid) { Text("生成只读预览") }
                            }
                        }
                        else -> {
                            item {
                                Text("已选 ${selected.size} / ${review.rows.size} 条 · ${account.ifEmpty { "未关联账户" }}")
                                Text("只追加勾选的流水，不替换已有记录。疑似重复项默认不选；确为两笔时可手动勾选。")
                                TextButton(onClick = { if (!submitting) preview = null }, enabled = !submitting) { Text("返回字段映射") }
                                Button(onClick = {
                                    val numbers = selected
                                    if (!submitting && preview === review && numbers.isNotEmpty()) {
                                        submitting = true
                                        scope.launch {
                                            vm.appendBankImport(review, numbers).onSuccess(onSuccess).onFailure {
                                                // Never retry an old preview, including after concurrent ledger changes.
                                                error = "追加失败：${it.localizedMessage ?: "无法写入"}。请重新预览后再确认。"
                                                preview = null
                                                submitting = false
                                            }
                                        }
                                    }
                                }, enabled = !submitting && selected.isNotEmpty()) {
                                    Text(if (submitting) "正在追加…" else "确认追加 ${selected.size} 条")
                                }
                            }
                            items(review.rows, key = { it.number }) { row ->
                                BankReviewItem(row, row.number in selected, !submitting) { checked ->
                                    if (!submitting) selected = if (checked) selected + row.number else selected - row.number
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BankMappingForm(headers: List<String>, m: BankMapping, account: String,
                            change: (BankMapping) -> Unit, setAccount: (String) -> Unit) {
    val columns = remember(headers) { listOf("不指定") + headers.mapIndexed { i, h -> "第 ${i + 1} 列：$h" } }
    Column {
        BankChoice("日期", columns, m.date + 1) { change(m.copy(date = it - 1)) }
        val orders = listOf(BankDateOrder.YMD, BankDateOrder.DMY, BankDateOrder.MDY)
        BankChoice("日期顺序", listOf("年月日", "日月年", "月日年"), orders.indexOf(m.order)) { change(m.copy(order = orders[it])) }
        BankChoice("金额格式", listOf("单列金额", "借方 / 贷方双列"), if (m.split) 1 else 0) { change(m.copy(split = it == 1)) }
        if (m.split) {
            BankChoice("借方（支出）", columns, m.outflow + 1) { change(m.copy(outflow = it - 1)) }
            BankChoice("贷方（收入）", columns, m.inflow + 1) { change(m.copy(inflow = it - 1)) }
        } else {
            BankChoice("金额", columns, m.amount + 1) { change(m.copy(amount = it - 1)) }
            Text("单列金额：负数是支出，正数是收入。如果原表用单独的收支标记区分方向，请先整理成带正负号的金额列。")
        }
        Text("只导入普通收入和支出。账户互转、关联退款请在预览中取消勾选，再到「记一笔」按原类型记录。")
        BankChoice("摘要（可选）", columns, m.note + 1) { change(m.copy(note = it - 1)) }
        val accounts = listOf("", PaymentMethod.WECHAT, PaymentMethod.ALIPAY)
        BankChoice("本次账户", listOf("未关联", PaymentMethod.WECHAT, PaymentMethod.ALIPAY), accounts.indexOf(account)) { setAccount(accounts[it]) }
        Text(if (account.isEmpty()) "未关联：只记流水，不影响微信或支付宝余额。" else "确认追加后，收支将计入${account}余额。")
    }
}

@Composable
private fun BankChoice(label: String, choices: List<String>, index: Int, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label：${choices.getOrNull(index) ?: "请选择"}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEachIndexed { i, text -> DropdownMenuItem(text = { Text(text) }, onClick = { open = false; choose(i) }) }
        }
    }
}

@Composable
internal fun BankReviewItem(row: BankReviewRow, checked: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    val record = row.record
    Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled && record != null,
        role = Role.Checkbox, onValueChange = toggle).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled && record != null)
        Column(Modifier.padding(start = 8.dp)) {
            Text("第 ${row.number} 行", style = MaterialTheme.typography.labelLarge)
            if (record != null) {
                Text("${LocalDate.ofEpochDay(record.epochDay)} · ${TransactionType.label(record.type)} ${centsToInput(record.amountCents)} 元")
                if (record.note.isNotBlank()) Text(record.note)
            }
            if (row.possibleDuplicate) Text("疑似重复（账本中已存在或文件内相同）")
            row.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (record == null && row.problem.isNullOrBlank()) Text("无法识别此行，不可追加")
        }
    }
}
