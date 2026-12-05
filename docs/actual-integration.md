# v0.13.0 本地升级：从 Actual Budget 取了什么

本版在原 Kotlin/Compose 应用上选择性移植功能，不是将另一个应用改名，也不导入整仓 Git 历史。上游基准是 [Actual Budget v25.6.0](https://github.com/actualbudget/actual/tree/09b12b82189886467bcab8bcbc1b760b2f400975)，MIT，Copyright James Long。选择它是因为银行 CSV 的字段映射和现金流的计算能独立使用，不需要换数据库或运行服务器。[完整许可随源码和 APK 分发](../app/src/main/assets/licenses/actual-budget-MIT.txt)。

| 上游依据 | 在本应用里的用途 | 有意留下的差异 |
|---|---|---|
| [导入字段、日期与金额处理](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/modals/ImportTransactionsModal/utils.ts)、[上游日期用例](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/modals/ImportTransactionsModal/utils.test.ts) | 设置 → 导入银行流水；Kotlin 按列映射日期、金额或借贷双列、摘要，先预览再追加 | 用整数分；借贷同时非零、日期错误或金额超限都不能入账。重复提示和并发防重由本应用实现，不把猜到的相似记录合并或删除。详见[解析约定](bank-csv.md)。 |
| [现金流报表](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/reports/reports/CashFlow.tsx)、[分组与转账处理](https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/reports/spreadsheets/cash-flow-spreadsheet.tsx) | 统计 → 现金流报告；所选月及前五个月，无记录的月也保留 | 按本账本类型计算：收入和退款流入，支出（含代付）流出，内部转账和回收站不计入。净流入不是账户余额，不引入期初余额、预测或新预算体系。 |

## 三种文件别混用

- **银行流水 CSV**：逗号分隔，首行为列名，UTF-8 或 GB18030；每次最多 2 MiB、5000 条记录。只接受普通收支。单列金额必须有方向（负支出、正收入），或分别映射借方与贷方两列；只有绝对值加方向文字的文件须先整理。转账和关联退款请在预览中取消勾选，再按原类型手工记。默认不关联现有支付账户。
- **原应用 CSV / 完整 JSON**：账本自己导出的 CSV 仍走原入口，不改旧格式；换机或升级前留档用完整 JSON。相同日期、类型、金额、账户和摘要只表示“可能重复”，不是自动对账。文件内重复、已记入或回收站内的记录默认不选；确是两笔时可以手选。确认前账本若出现影响重复判断的变动，必须重新预览。不会修改已有流水或覆盖全库。
- **安装包 APK**：「设置 → 关于 → 导出当前安装的 APK」只导出程序，不是备份。使用系统文档选择器，在本机存一份与当前单 APK 字节校验一致的文件，不增加权限或联网需求。拆分安装不会导出一个无法独立安装的 base.apk。

## 怎样检查没有换账本

Android 包名仍是 `com.ibis.expense`，数据库仍是 `expenses.db` / Room 9；没有破坏性迁移、重建数据库或更换原备份格式。本地安装包用与 v0.12.5 相同的正式证书，版本码由 32 增至 33。升级应覆盖安装，不卸载；升级前建议另存完整 JSON。GitHub/CDN 的现有公开版本不随本地打包而变更。

`PublishedV0125DatabaseTest` 使用从发布版 APK 核对的旧建表 SQL、Room 身份值和虚构流水，直接用新版打开并继续保存；`BankImportStoreTest` 核对旧账、回收站、关联、配置和事务回滚；`BankAndCashFlowInteractionTest` 从选文件、取消、重新预览、勾选到报表金额跑通实际 Compose 界面。这些都是合成数据自动验证，不是对用户手机做安装或读取账本。
