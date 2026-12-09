# 任务：MoreMenu 命名新建、关闭文件、退出与双语文案

- **ID**：T-0062
- **里程碑**：M2
- **类型**：feat
- **状态**：Ready（2026-12-09 起草，Q-T62-2 / Q-T62-5 待人类确认）
- **负责人**：（未领取）
- **分支**：`feat/m2-t62-more-menu-actions`（本任务单在 `docs/m2-t62-more-menu-task`）
- **依赖**：T-0038（Reviewed by HBcao，`CloseRequest` 三选状态机已实现）、T-0039（Reviewed，草稿以 `tabId` 为主键、快照持久化 `displayName`）、ADR-0005 §2/§8（Accepted）；`backlog.md` §4.1 的 T-0062 条目
- **涉及模块**：ui（`MoreMenu`、`MainScreen`、命名对话框、`strings.xml` × 2）、state（`MainViewModel.newTab` 带名与关闭/退出入口）、`MainActivity`（退出回调）、测试
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

M2 的多文档能力（T-0037/T-0038/T-0039）已经落地，但 `ui/MoreMenu.kt` 仍停在 M1 的占位状态：13 个条目里只有“创建新文件 / 保存 / 另存为 / 打开文件”接了线，而且**全部文案是硬编码中文**，`values/strings.xml` 里没有任何 `menu_*` 字符串（`conventions.md` §1 要求用户可见文案进资源文件、中英双语）。

ADR-0005 §8 已确认：“菜单‘创建新文件’可以创建带文件名（弹窗输入）的空白标签；‘未命名标签’相当于一个文件名为 `untitled.txt` 的标签”。T-0038 当时按“范围 §不包含”只做了标签栏尾部的 `+` 未命名标签，并把这条差异写进了 T-0038 的“阻塞”（`Q-T38-2` 自相矛盾，需人类裁决）。本任务用命名对话框正式收口这个问题，同时补上菜单里两个明显缺失的用户动作——“关闭文件”与“退出”，它们目前都是 `onClick = { showMenu = false }` 的空实现。

## 现状与约束（实现前必读）

- **`ui/MoreMenu.kt`（已核对）**：`MoreMenuButton(coreStatus, saveEnabled, onNewTab, onSave, onSaveAs, openEnabled, onOpenFile)`；条目顺序为 创建新文件 / 保存 / 另存为 / 打开文件 / 关闭文件 / 最近打开 / 查找文件 / 控制台 / 终端 / 正在运行中的进程 /（分隔线）设置 / 帮助 /（分隔线）退出 / 版本号行。已接线 4 项，其余 7 项都只 `showMenu = false`；按钮 `contentDescription = "更多选项"` 也是硬编码。整个文件没有任何 `testTag`，Compose 测试只能靠文案选择节点（`EditorSettingsMenuTest` 的做法是加 tag，见下）。
- **`state/session/DocumentSessionHost.appendBlankTab(displayName)` 已存在**，参数默认 `DocumentSession.UNTITLED_DISPLAY_NAME`，注释里已写明“a user-given name (T-0062) is the only difference — a name is not a URI, so `documentKey` stays `null`”。**不需要新增 host 状态或 FFI**（ADR-0005 §8 明确要求）。
- **`DocumentSession.isReusableBlank`** 已经把“用户命名但无 URI 的标签”排除在“打开文件时复用空标签”之外（名称 != `untitled.txt` 即可），本任务不需要改。
- **`MainViewModel.newTab()`** 走 `leaveActiveTab()` → `documentHost.appendBlankTab()` → `attachDraftAutosaveIfMissing` → `bindActiveTabToView` → `publishActive` → `syntaxHighlight.onDocumentOpened(tab.session, null)` → `historyBudget/memoryPressure` → `scheduleSnapshot()`。命名新建应**复用同一条路径**，只多传 `displayName` 和语言提示（见 Q-T62-3），不得另写一套。
- **关闭脏标签的三选已实现**：`requestCloseTab(tabId)` 在 `isTabStripFrozen` 时忽略、`tab.isSaving` 时忽略、非脏直接 `closeTab`、脏标签先激活再发一次性 `CloseRequest`；`MainScreen` 已有 `AlertDialog` 三选与 `tabStripEnabled` 冻结逻辑。“关闭文件”应当是**同一个入口**，不新增状态机。
- **最后一个标签关闭后** `DocumentSessionHost.close` 会自动 `appendBlankTab()`，所以“关闭文件”在单标签时表现为“清空并回到 `untitled.txt`”，这是既有契约（T-0038 V3），不改。
- **退出目前只有返回键路径**：`MainActivity` 用 `OnBackPressedCallback` 实现“两秒内连按两次返回退出”（`Q-T22-6`），`onStop()` 里已经 `flushSessionSnapshot()` + `flushDraftNow()`。菜单里的“退出”需要一个从 Compose 到 Activity 的出口；`MainScreen` 目前的签名是 `MainScreen(viewModel: MainViewModel)`，被 2 个仪器测试直接调用，所以新增参数必须有默认值或同步改测试。
- **名称长度上限是硬约束**：`SessionSnapshotStore.MAX_NAME_BYTES = 4 * 1024` 且 `writeBytes` 超限**抛 `IOException`**（不是截断）；`FileDraftStore.MAX_NAME_BYTES` 同样是 4 KiB。命名对话框必须在 UI/ViewModel 侧夹取，否则超长名字会让快照写入失败、丢掉整份标签快照。
- **文案规范**：`res/values/strings.xml` 为英文默认、`res/values-zh-rCN/strings.xml` 为中文；现有前缀有 `action_bar_*`、`editor_*`、`tabs_*`、`crash_report_*`。本任务新增 `menu_*` 前缀，键名要覆盖菜单全部条目（含未接线项），`MoreMenu.kt` 里不得再出现中文字面量。
- **无设备**：`adb devices` 为空（Q32）。仪器测试必须编译通过，执行结果记录为阻塞，不得写成“通过”。
- **范围控制**：`conventions.md` §1 建议单个任务 ≤ 400 行有效改动；本任务只动 `MoreMenu.kt`、`MainScreen` 的少量接线、`MainViewModel.newTab` 一个函数、`MainActivity` 一行、两份 `strings.xml` 和测试，符合预算。不要顺手做“最近打开/查找文件/控制台/终端/设置/帮助”的功能实现。

## 范围

### 包含

1. **MoreMenu 文案资源化（中英双语）**
   - `res/values/strings.xml`（英文）+ `res/values-zh-rCN/strings.xml`（中文）新增全部菜单条目：创建新文件、保存、另存为、打开文件、关闭文件、最近打开、查找文件、控制台、终端、正在运行中的进程、设置、帮助、退出，以及按钮的无障碍描述“更多选项”。未接线项也要有字符串（只换文案，行为仍是 `showMenu = false`）。
   - `MoreMenu.kt` 全部 `Text("…")` / `contentDescription = "…"` 改为 `stringResource(...)`；不得残留中文字面量。
   - 命名对话框自己的一组字符串：标题/输入框标签/取消/确认/名称为空的错误（若采用 Q-T62-2 的推荐方案）。
   - 语言区域未翻译时回退到英文默认值，不出现空白或键名。

2. **“创建新文件”：命名对话框 + 带名空白标签**
   - 菜单项点击 → 先收起菜单，再打开命名对话框（`AlertDialog` + `OutlinedTextField`，`rememberSaveable` 保存草稿文本，旋转后不丢）。
   - 标题按 `backlog.md` 原文 `新建 - 请输入文件名`（Q-T62-2 提供拆分备选）；确认按钮在去掉首尾空白后为空时禁用，不允许只输入空格建标签。
   - 确认 → `viewModel.newTab(displayName)`；`MainViewModel.newTab` 增加带 `displayName` 参数（默认 `DocumentSession.UNTITLED_DISPLAY_NAME`），内部 `trim` + 长度夹取后走现有 `newTab` 路径：
     - `appendBlankTab(displayName)`，`documentKey` 保持 `null`，**不创建 SAF 文件、不落盘、不弹 `ACTION_CREATE_DOCUMENT`**（保存时才走 M1 的另存为流程）；
     - 草稿自动保存沿用 `attachDraftAutosaveIfMissing`（命名标签编辑后与未命名标签一致，草稿记录里已带 `displayName`，重启由 T-0039 的快照恢复）；
     - 语言提示按 Q-T62-3 的结论传入（推荐传 `displayName`，让 `a.kt` 立刻高亮）。
   - 取消 / 点外部 / 返回键 → 不创建标签，不改变活动标签。
   - 名称重复允许（标签身份是 `tabId`）；如人类选 Q-T62-2 备选，则自动追加序号。

3. **“关闭文件”：关闭活动标签**
   - 菜单项 → `viewModel.requestCloseTab(viewModel.activeTabId.value)`，与标签栏关闭按钮**完全同一条路径**（脏标签三选、保存中/加载中忽略、最后一个标签自动补一个 `untitled.txt`）。
   - 启用条件与标签栏一致：`tabStripEnabled`（`closeRequest != null || saveRequest != null` 时冻结）；菜单打开时状态与 `openEnabled` 同源，不新增布尔字段。
   - 不新增关闭状态机、不新增对话框。

4. **“退出”：结束界面**
   - `MainScreen` 增加 `onExit: () -> Unit = {}` 参数并透传给 `MoreMenuButton`；`MainActivity` 传 `onExit = { finish() }`。
   - 行为按 Q-T62-5 的结论（推荐：直接 `finish()`，依赖 `onStop` 的 `flushSessionSnapshot`/`flushDraftNow`；不弹脏标签对话框、不 `killProcess`）。
   - 退出时若正有保存/打开进行中，按推荐方案仍直接 `finish()`（保存事务本身在后台继续到进程被回收前；如果需要更严格的行为，见 Q-T62-5 备选）。

5. **测试**
   - JVM（`app/src/test/.../state/`）：
     - `MainViewModelTabActionsTest` 增加：`newTab("a.kt")` 的 `displayName`/`documentKey == null`/激活/`isReusableBlank == false`；名称首尾空白被 trim；空名回落为 `untitled.txt`；超长名被夹取到上限（快照可写）；带扩展名时 `FakeEditorSession.languageHint` 为对应语言（若 Q-T62-3 采纳推荐）。
     - 关闭文件路径不新增 JVM 用例（复用 T-0038 已有的 `requestCloseTab` 用例），只断言菜单入口调用的是 `requestCloseTab(activeTabId)`。
   - Compose 仪器测试（`app/src/androidTest/`，编译必须通过；无设备时只记编译结果）：
     - `MoreMenuInstrumentedTest`：打开菜单后所有条目按 `testTag` 可见（不依赖语区）；“创建新文件”→ 对话框出现 → 取消不建标签 → 确认建出带名标签并激活；“关闭文件”关闭活动标签；“退出”触发 `onExit` 回调（用 `MainScreen(vm, onExit = { exited = true })` 断言）。
   - 既有测试不回归：`TabStripInstrumentedTest`（`+` 仍是 `untitled.txt`）、`MainViewModelTabActionsTest.newTab` 现有断言、`EditorSettingsMenuTest`。
   - 手测（真机，Q32 阻塞）：中文/英文系统语言下菜单全条目文案；命名对话框旋转、输入法遮挡、超长名、空格名；“关闭文件”在脏标签与单标签下的行为；菜单“退出”后重启能恢复标签集合与草稿。

6. **文档**
   - `ui/README.md`：`MoreMenu.kt` 一行说明新增的三项动作与命名对话框；`testTag` 清单补 `more_menu_*`。
   - `CHANGELOG.md`（`[Unreleased]` → T-0062 小节）：命名新建、关闭文件、退出、菜单中英双语。
   - `.agents/tasks/backlog.md`：T-0062 条目改为指向本任务单并记录状态；T-0038 的 `Q-T38-2` 在“待确认/已确认”里标记为“由 T-0062 关闭”，并更新其“阻塞”中该条为已解决。
   - `architecture.md` **不需要改**：无新状态、无新 FFI、无新模块（ADR-0005 §8 已记录名称与 URI 正交）。

### 不包含

- 未接线菜单项的功能实现：最近打开（T-0053）、查找文件（T-0045/T-0047）、控制台、终端、正在运行中的进程、设置（T-0049）、帮助。
- 菜单里的“设置/帮助”跳转页面、图标重做、菜单分组重构、菜单动画。
- 在磁盘上真正创建文件（`ACTION_CREATE_DOCUMENT` 在保存时由 M1 既有流程负责）。
- 重名自动去重之外的文件名合法性校验（Android 文件名非法字符、路径分隔符）；除非 Q-T62-2 指定。
- `MainScreen` 里 `navigationIcon` 的 `contentDescription = "Sidebar"` 硬编码（相邻问题，建议另开 `chore`，见“阻塞”）。
- 退出前的脏标签确认流程（除非 Q-T62-5 选备选）。
- 标签拖动重排、标签上限、主题、工作区等其他 M2 功能。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - `newTab(displayName)` 的名称归一化（trim/空名/超长夹取）、`documentKey == null`、激活、`isReusableBlank == false`、语言提示。
- **仪器（编译必须通过）**：`./gradlew :app:compileDebugAndroidTestKotlin`；有设备时 `./gradlew :app:connectedDebugAndroidTest`
  - `MoreMenuInstrumentedTest` 覆盖三动作与对话框取消；既有菜单/标签测试不回归。
- **手测**：见“包含 5”，逐条记录；无设备时写入“阻塞”，不填“通过”。
- **基准**：不涉及（菜单动作不进入热路径；命名新建复用 `newTab` 的既有路径，无新增 FFI 调用）。
- **静态检查**：`./gradlew :app:ktlintCheck`。

## 待确认/已确认

- [x] **Q-T62-0 任务边界**：确认项来自 `backlog.md` §4.1 T-0062 标题与范围（“MoreMenu 创建新文件/关闭文件/退出 + 全部 Text 双语 + 关闭 `Q-T38-2`”），不加范围。
- [x] **Q-T62-1 “创建新文件”是否需要 SAF**：ADR-0005 §8 已确认——只创建带文件名的**空白标签**，`documentKey == null`，保存时才走另存为。本任务不新增 host/FFI 状态。
- [ ] **Q-T62-2 对话框文案与名称规则**：
  - [ ] 推荐：标题就用 `backlog.md` 的原文 `新建 - 请输入文件名`（英文 `New - enter a file name`），输入框占位 `文件名`，按钮“取消 / 确认”；trim 后为空 → 确认禁用；长度上限 **255 个字符且 ≤ 4 KiB UTF-8**（快照/草稿字段硬上限）；重名允许。
  - [ ] 备选：标题拆成 `新建文件` + 输入框标签 `请输入文件名`（i18n 更干净，但与 backlog 原文不同）；重名自动追加 ` (2)`；额外拒绝 `/` 与 `:` 等路径分隔符。
- [ ] **Q-T62-3 命名后是否立即启用语法高亮**：
  - [ ] 推荐：是。`newTab(displayName)` 把 `displayName` 传给 `syntaxHighlight.onDocumentOpened`，与打开文件一致（空缓冲区解析成本可忽略），`a.kt` 立刻高亮。
  - [ ] 备选：保持现状 `null`（先按纯文本显示，保存成文件后再高亮），实现更小但用户会觉得“命名了却没高亮”。
- [ ] **Q-T62-4 “关闭文件”的作用对象**：
  - [ ] 推荐：关闭**活动标签**，复用 `requestCloseTab`（脏标签三选、冻结期禁用、最后一个标签自动新建 `untitled.txt`），与标签栏关闭按钮行为完全一致。
  - [ ] 备选：无标签时禁用菜单项（当前 host 恒有至少一个标签，实际不会触发）；或“关闭全部标签”另立任务。
- [ ] **Q-T62-5 “退出”语义**：
  - [ ] 推荐：`finish()`，等价连按两次返回；依赖 `onStop` 的 `flushSessionSnapshot()` + `flushDraftNow()`，不弹脏标签对话框、不 `killProcess`。保存/打开进行中也直接退出（事务已提交到后台，进程回收前会完成或由草稿兜底）。
  - [ ] 备选：有脏标签时先弹三选/汇总提示；或延迟到 `saveJob` 结束再 `finish()`；或 `finishAffinity()` 一并结束 `ACTION_CREATE_DOCUMENT` 等次级 Activity。
- [ ] **Q-T62-6 菜单项 testTag**：
  - [ ] 推荐：给按钮与全部条目加 `testTag`（`more_menu_button`、`more_menu_new_file`、`more_menu_save`、`more_menu_save_as`、`more_menu_open`、`more_menu_close`、`more_menu_exit` 等），Compose 测试不依赖语区与文案。
  - [ ] 备选：不加 tag，测试用 `onNodeWithText` 断言英文文案（或 `values` 断言），代价是文案一改测试就红、且要覆盖中英两套。

## 验收标准

- [ ] **V1 文案资源化**：`MoreMenu.kt` 中不再有中文字面量与硬编码 `contentDescription`；所有条目在 `values` 与 `values-zh-rCN` 都有字符串；`./gradlew :app:ktlintCheck` 通过。
- [ ] **V2 命名新建**：菜单“创建新文件”→ 对话框（标题/输入框/取消/确认）→ 确认后新标签 `displayName` 为输入值、`documentKey == null`、被激活、进入 dirty 之前不写任何文件；取消/返回不建标签；空名或纯空格不可确认；超长名被夹取且快照/草稿可正常写入。
- [ ] **V3 关闭文件**：菜单“关闭文件”关闭活动标签；脏标签弹 T-0038 的三选；单标签时回到新的 `untitled.txt`；冻结期（`closeRequest`/`saveRequest` 进行中）菜单项不可用。
- [ ] **V4 退出**：菜单“退出”触发 `MainScreen(onExit)` → `MainActivity.finish()`；`onStop` 仍刷新快照与草稿（用 JVM/仪器断言 `flushSessionSnapshot`+`flushDraftNow` 调用顺序，或手测重启恢复）。
- [ ] **V5 命名标签生命周期**：命名但未保存的标签不满足 `isReusableBlank`，打开文件时不会被复用；编辑后草稿按 `tabId` 写入、重启后名称与内容一起恢复（复用 T-0039 的快照/草稿路径，补一条 JVM 断言）。
- [ ] **V6 测试**：新增 JVM 用例与 `MoreMenuInstrumentedTest` 通过（无设备时仪器测试仅“编译通过”，明确记为阻塞）；`./gradlew :app:testDebugUnitTest` 全绿；既有 `TabStripInstrumentedTest`/`MainViewModelTabActionsTest`/`EditorSettingsMenuTest` 不回归。
- [ ] **V7 文档与 Q-T38-2 收口**：`ui/README.md`、`CHANGELOG.md`、`backlog.md` 已更新；T-0038 的 `Q-T38-2` 标记为“由 T-0062 关闭”，其“阻塞”中该条改为已解决并注明落地位置。
- [ ] **V8 完成定义**：`./gradlew :app:ktlintCheck`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug`、`./gradlew :app:compileDebugAndroidTestKotlin` 通过，并把实际命令与结果摘要贴进任务单；未改 Rust 代码，因此不涉及 `cargo fmt/clippy/test`。

## 计划

（实现 agent 领取后填写并勾选；以下为建议 6 步）

1. **字符串**：两份 `strings.xml` 加 `menu_*` 与 `menu_new_file_*` 组；`MoreMenu.kt` 全部改 `stringResource` + 补 `testTag`（先做纯文案改动，跑 `ktlintCheck`）。
2. **JVM 先行**：`MainViewModelTabActionsTest` 增加 `newTab(displayName)` 的名称归一化/`documentKey`/激活/`isReusableBlank`/语言提示用例（先红）。
3. **带名新建**：`MainViewModel.newTab(displayName = …)` 归一化 + 传给 `appendBlankTab` + 语言提示；`MainScreen` 命名对话框（`rememberSaveable` 文本、空白禁用、长度上限）接上菜单回调。
4. **关闭文件与退出**：`MainScreen(onExit)` + `MoreMenuButton(onExit)` + `MainActivity` 接线；“关闭文件”调 `requestCloseTab(activeTabId)` 并接 `tabStripEnabled`。
5. **仪器测试**：`MoreMenuInstrumentedTest`（菜单条目可见、对话框取消/确认、关闭文件、退出回调），编译通过。
6. **文档与验证**：`ui/README.md`、`CHANGELOG.md`、`backlog.md`、T-0038 的 `Q-T38-2`；跑 V8 的四条命令并记录结果；无设备项写“阻塞”。

## 阻塞

- **无真机/模拟器（Q32）**：菜单文案的中英手测、命名对话框输入法遮挡/旋转、退出后重启恢复只能列阻塞，仪器测试只做到编译通过。
- **相邻问题（不在本任务修）**：`MainScreen` 的 `navigationIcon` 仍是 `IconButton(onClick = { /* do something */ })` + `contentDescription = "Sidebar"`；`EditorMenu`/`BottomActionBar` 的字符串已资源化，但“最近打开/查找文件/控制台/终端/设置/帮助”在菜单里都是空实现。建议实现 agent 完成后另立 `chore`（硬编码描述）与后续功能任务，不在本任务顺带改。
- 未发现其他技术阻塞。

## 交接记录

- 日期：2026-12-09（起草）
- 分支与提交：本任务单在 `docs/m2-t62-more-menu-task`
- 已完成：任务单起草；核对 `MoreMenu.kt`、`DocumentSessionHost.appendBlankTab`、`DocumentSession.isReusableBlank`、`MainViewModel.newTab/requestCloseTab`、`MainActivity` 返回键退出、`strings.xml` 现状、`SessionSnapshotStore`/`FileDraftStore` 的 4 KiB 名称上限
- 未完成：未领取；未写任何代码
- 测试结果：未运行（本任务只有文档改动）
- 下一步建议：人类确认 Q-T62-2/Q-T62-5（其余推荐值若无异议可一并确认）后，由实现 agent 领取并创建 `feat/m2-t62-more-menu-actions`
