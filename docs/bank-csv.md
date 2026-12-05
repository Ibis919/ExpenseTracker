# 银行 CSV：本地解析约定

`com.ibis.expense.ui` 下的三个 internal 接口不访问网络、数据库或时钟：

1. `readBankTable(input)` 从调用者管理的流读取 `BankTable(headers, rows)`。支持逗号分隔、双引号、双写引号、字段内换行和 UTF-8 BOM。先严格解码 UTF-8，无 BOM 且失败时才严格尝试 GB18030；两者都合法时选 UTF-8。语法或编码无效、缺少数据行、资源超限、能识别为本应用原生格式的文件均拒绝。这包括完整九列表头及原版三至六列顺序表头；旧版支出也是正金额，混用银行导入会把方向记反。此类文件请走原「导入 CSV」，保留收支方向及退款关联。
2. `guessBankMapping(table)` 只按已知表头的唯一匹配猜测零基索引，不用第一列代替未映射字段。日期顺序默认 YMD。用户可按位置区分同名列并手动覆盖。
3. `mapBankRows(table, mapping, paymentMethod)` 不跳过坏行。`BankRow.number` 是逻辑记录号（表头为 1；沿用原 parser 忽略空白行）。有效记录的 `id` 和 `createdAt` 均为 0；无效记录为 null，`problem` 给出原因。未关联账户传空串，仅另支持微信和支付宝。不从文件创建账户、退款或转账。

上限：2 MiB 原始字节、5000 条数据记录（不含表头）、每条 64 列、每字段 8192 个 UTF-16 代码单元；超限拒绝文件而不截断。银行行必须与表头等宽。原始记录 CSV 入口不启用这些新限制。

## 上游与本地差异

移植自 Actual Budget v25.6.0，提交 `09b12b82189886467bcab8bcbc1b760b2f400975`：[utils.ts](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/modals/ImportTransactionsModal/utils.ts) 的 `applyFieldMappings`、`parseDate` 和 `parseAmountFields`；日期样例来自同目录 [utils.test.ts](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/modals/ImportTransactionsModal/utils.test.ts)。

- Kotlin 按索引取字段，不沿用上游按同名键回退；只映射日期、金额/借贷和可选摘要。忽略非当前模式的索引，当前模式的必需索引必须有效且互异。不移植 payee、翻转、乘数或单独的方向标志。预览勾选和疑似重复提示由本应用的本地审核流程单独处理。
- 三种顺序合并上游的六种年份宽度；两位年按 20xx。支持紧凑数字、常见分隔符和英文月份。日期必须真实存在，不任意丢弃前后垃圾字符；ISO 时间戳验证后取文本中的本地日，不按设备时区换日。
- 净额负支出、正收入；双列以列方向为准，忽略其符号。两列均非零时不照搬上游的支出优先，而是拒绝。两列均空/零、任一非空值无法解析、超过 9,999,999.99 或多于两位小数也拒绝。不用浮点、补零兜底或四舍五入；仅接受点小数和正确的逗号三位分组。类别固定为「其他」/「收入」。

### 上游许可（MIT）

Copyright James Long

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
