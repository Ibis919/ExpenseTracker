# 花有谱 · 个人账本 0.14.0

这是以 [花有谱 v0.5.114-v6](https://github.com/AldenHe/huayoupu-ledger/tree/ea07c243198887b5c1131d29268c8ed0f7c0c13e) 为主体的个人定制版，不是给原 ExpenseTracker 再加一组功能。账本界面、资产、统计、本机识别及备份沿用花有谱。新版没有银行账单导入、字段映射或银行连接。它与 [ExpenseTracker 0.13.0](https://github.com/Ibis919/ExpenseTracker/releases/tag/v0.13.0) 是两个独立安装的应用，不会自动读取旧版数据库。

## 先把旧账搬过来

1. **不要卸载旧版。** 在 ExpenseTracker 0.13.0 的「设置 → 完整备份与恢复 → 保存完整备份」把 JSON 存到手机文件夹。不要上传账单。
2. 安装本分支的 **Android 11+、ARM64** 单 APK。在创建同名微信/支付宝账户之前，打开新版「我的 → 账单与备份 → 从旧版记账导入」，选择刚保存的文件。先看预览，再确认。也可选旧版导出的固定九列 CSV，但 CSV 没有起始余额、预算和模板。
3. 在「资产」核对微信、支付宝余额；在「账单与备份 → 旧账原件与明细」查看旧账或原样导出。建议同时保留旧版备份，核对完再决定是否停用旧软件。

普通收支和内部转账会进入新账本。代付、有关联退款的整组支出和退款留在只读旧账里，不伪装成收入，也不会重复算进新版消费图；完整 JSON 的账户余额包括所有未删除旧流水的实际影响。回收站不复活，旧模板和周期规则不会自动执行。旧预算、分类图标和其他原始信息可从原件取回，不会覆盖新版设置。只允许一份旧账来源；再次导入同一文件不重记，另一份可能重叠的文件或目标账户冲突会被拒绝。输入最多 4 MiB、20,000 项。

## 支付识别与截图

- 微信、支付宝自动记账由你选择开启，使用本应用自己声明的 Android 无障碍服务和离线 OCR。识别成功页，不读取支付账户或账户密码；不可读、受保护、没有成功页的交易可能漏记，可手工补记。此定制版本的真机覆盖率尚未验证。
- 默认**用完即删**：成功/失败/取消后释放本应用的识别原图；若还有排队任务用同一张图，最后一个任务结束才会删除。也可以选择让完成的截图**保留到次日**。系统暂停后台时在下次打开补清，不需要相册写入权限。
- 清理只影响应用自己的识别副本，不改相册原图，不删账单。商户小图标、用户主动保存的报销附件及已导出的外部文件不是识别原图，不会被定时清理。新版生成的备份不会夹带识别原图。
- 「我的 → 账单与备份 → 保存当前安装包」可离线导出这次安装的完整单 APK，并回读校验。APK **不含账本**；换机请另存完整账本备份。普通账本 CSV/ZIP 和手工记账仍可使用。

## 构建与来源

本次为本地试装版，包名 `com.ibis.expense.personal`、versionCode `34`。它不会替换旧包 `com.ibis.expense` 或上游 `net.ankio.ledger`。不要用上游的 APK 或旧版更新清单代替本分支产物。

构建需要 JDK 21、Android SDK 36、Python 和 Node.js；先运行 `python scripts/prepare-ledger-build.py --abi arm64-v8a` 准备哈希锁定的 OCR 依赖，再运行 `./gradlew -PledgerAbi=arm64-v8a :core:test :app:testDebugUnitTest :app:assembleRelease :app:lintVitalRelease`（Windows 使用 `gradlew.bat`）。未签名的构建产物不能直接安装；本地签名后再分发。详见[改动与验收说明](docs/personal-v0.14.0.md)。

[上游界面预览](https://github.com/AldenHe/huayoupu-ledger/tree/ea07c243198887b5c1131d29268c8ed0f7c0c13e#界面预览)是上游参考图，不是个人版的实机验收。个人版保留上游 [GPL-3.0-only](LICENSE) 和[第三方署名](NOTICE.md)；旧项目的相关部分保留其 [MIT 声明](app/src/main/assets/licenses/expensetracker-MIT.txt)。
