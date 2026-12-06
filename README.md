# 记一笔

离线 Android 记账应用。新版基于花有谱，支持手工记账、微信和支付宝付款识别、账户余额、统计与本地备份。新建账户可选微信、支付宝、现金或自定义。[上游源码](https://github.com/AldenHe/huayoupu-ledger/tree/ea07c243198887b5c1131d29268c8ed0f7c0c13e)

**下载记一笔 v0.14.15**，适用于 Android 11 及以上的 ARM64 手机。已装 v0.14.0–v0.14.14 的可直接覆盖安装，账本与月限额保留。v0.13.0 和新版可以并排安装。[签名 APK](https://github.com/Ibis919/ExpenseTracker/releases/download/v0.14.15/JiYiBi-0.14.15-arm64.apk) · [发布说明与源码](https://github.com/Ibis919/ExpenseTracker/releases/tag/v0.14.15)

装好以后不需要再手动找下载链接：打开「关于 记一笔 → 检查更新」，有新版时可直接下载并安装。只有点这个按钮时应用才联网，平时记账、识别与备份全程离线；详见[隐私政策](app/src/main/assets/policies/privacy.txt)。

## 搬入旧账

1. 保留旧应用。在 v0.13.0 的「设置 → 完整备份与恢复 → 保存完整备份」把 JSON 存到手机的「下载」文件夹。
2. 安装上方下载的记一笔，打开「我的 → 账单与备份 → 从旧版记账导入」，选刚存的 JSON，预览后确认。建议先导入，再创建同名账户。
3. 在「资产」核对余额，在「旧账原件与明细」查归档或原样导出。旧版九列 CSV 也能迁流水，完整余额请用 JSON。[迁移指南](docs/personal-migration.md)

普通收支和内部转账进入新版账本。代付、有关联退款的整组支出和退款、回收站，以及超出新版字段限制的历史条目保存在只读档案。设置过的账户余额计入未删除旧流水的净额。预算、模板、周期规则等保留在原件。输入最多 4 MiB、20,000 项，同一原件重复导入不会增加账单。

## 首页与识别

- 首页本月支出分三排：月限额与剩余、微信与支付宝各自的支出、日均可用。日均可用按 `(月限额 − 本月已支出) ÷ 今天之后到月底的天数` 折算，今天已花的钱不占后续额度；看历史月份时按那个月的天数算。月份两侧的箭头可直接切到上/下个月，点中间月份打开「选择账本月份」弹层。
- 时间线里每天的总金额下面有一排小字，显示当天微信与支付宝各支出多少；某天没有渠道支出时不显示。筛选收入或搜索时不显示。
- 手动记账的键盘是计算器：支持 `+ − × ÷`，先乘除后加减，按 `=` 得到金额，右下角「保存入账」上方就是等号；没按等号直接保存也会先算好再入账。
- 微信/支付宝分渠道金额按账单**标明过的账户**归类；账单没有指定账户时，才回退到按支付来源判断。
- 自动识别须由你开启。可读取的付款页面在设备上识别，识别范围取决于支付应用和系统版本。摇一摇读不到任何账单文字时不再在首页留卡片。
- 摇一摇和截图识别只记支出：读到收入（比如收款到账）不入账，也不落成方向错误的账单。收入请手动记一笔。识别成功的卡片上可以直接填写备注。
- 识别结果按收支方向匹配已有分类。例如拼多多通常归入「购物」。找不到匹配时，支出归入「其他」，收入归入「其他收入」。
- 微信账单详情页的页面内容读不到（微信没有把它交给系统的页面识别），所以在该页面摇一摇即视为授权这一张截图：截图仍只在本机识别，密码和验证页面仍然跳过。支付宝等可读取的页面逻辑不变。
- 截图默认用完即删，也可保留至次日。应用只清理自己的识别副本，相册原图由你管理。主动导出的完整备份包含账单、识别文字和去重指纹，识别原图按设置清理。
- 「我的 → 账单与备份 → 保存当前安装包」可离线另存已安装的单 APK。「完整备份」可另存用于换机恢复的账本 ZIP。

[隐私政策](app/src/main/assets/policies/privacy.txt) · [使用条款](app/src/main/assets/policies/terms.txt) · [第三方许可](NOTICE.md) · [安全反馈](SECURITY.md)

## 构建与来源

新版包名为 `com.ibis.expense.personal`。Release 提供签名 APK、SHA-256 和对应源码 ZIP。旧版 `com.ibis.expense` 的安装包及应用内更新继续由 v0.13.0 提供。[旧版发布页](https://github.com/Ibis919/ExpenseTracker/releases/tag/v0.13.0)

构建需要 JDK 21、Android SDK 36、Python 和 Node.js。先运行 `python scripts/prepare-ledger-build.py --abi arm64-v8a` 准备固定依赖，再运行 `./gradlew -PledgerAbi=arm64-v8a :core:test :app:testDebugUnitTest :app:assembleRelease :app:lintVitalRelease`。Windows 使用 `gradlew.bat`。发布构建可使用外部签名配置，方法见[构建与验收说明](docs/personal-migration.md#本机验收)。

记一笔新版采用 GPL-3.0-only，保留花有谱及依赖的原始署名。与旧版 ExpenseTracker 相关的适配保留 MIT 许可。[GPL 全文](LICENSE) · [原 MIT 声明](app/src/main/assets/licenses/expensetracker-MIT.txt) · [上游和依赖来源](NOTICE.md)
