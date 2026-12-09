# 任务：多草稿与工作区恢复（草稿以持久化 tabId 为身份）

- **ID**：T-0039
- **里程碑**：M2
- **类型**：feat（含一次草稿身份/格式重构）
- **状态**：In Progress
- **负责人**：deepseek-v4p1-flash-1017（实现 agent）
- **分支**：`feat/m2-t39-multi-draft-recovery`
- **依赖**：T-0037（Reviewed）、T-0038（Reviewed，设备用例待补测）、T-0036 / ADR-0005（Accepted，需按本任务修订）、M1 的 T-0022 / T-0023；backlog Q18、Q23、Q32
- **涉及模块**：`platform/draft`、`platform/session`（新增快照存储）、`state`、`state/session`、`ui`（装载/失败态文案）、`platform/document`（恢复走 `adopt`）、测试与 `architecture.md` / ADR-0005 / glossary
- **相关 skill**：testing-qa、kotlin-compose-ui、android-build（本任务不改 Rust，无 `uniffi-bridge` / `rust-core`）

## 背景

M1 的草稿模型是单文档的：`DraftKey` 是 SAF URI（未命名用哨兵 `"untitled"`），启动时 `DraftStore.list()` 取 `savedAtMillis` **最新的一份**恢复（Q-T23-2），其余原样留在磁盘；损坏/无法 `open` 的草稿直接删除（Q-T23-5）。

T-0037 把草稿控制器改成**每标签一个**（`DocumentSession.draftAutosave`，切走 `flushNow()`，关闭删除），T-0038 做了标签栏与关闭三选。ADR-0005 的契约是：T-0039 负责**工作区文件（标签顺序 + 活动标签 + tabId）与多草稿恢复**（§6），并且 §1 已经规定 `tabId` 的用途包含“草稿映射”，由本任务持久化。

由此产生的核心结论（人类 2026-12-09 确认，未发布不考虑兼容）：

- **草稿身份从 `DraftKey` 改为持久化的 `tabId`**。未命名标签本来就只能靠 `tabId` 区分（`untitled:<tabId>`，commit `fcb3a0f`），文件标签用 URI 反而在“同一文件两个标签”时互相覆盖；`tabId` 是唯一且已存在的主键，`DraftKey` 退化为无信息量的包装。另存为（`replaceSession`/`switchTo`）时 `tabId` 不变，草稿槽位天然稳定。
- 因为不再是“一个文件一份草稿”，恢复必须同时知道**每个标签是哪个文档**，所以 `DraftRecord` / `DraftMetadata` 在 `tabId` 之外**保留 `documentKey`**（可为 `null` = 未命名），用于恢复时挑选文件句柄与校验。
- 草稿二进制格式随之改变。ADR-0005 §6 写的“`DraftRecord` 格式不变、顺序由工作区文件提供”**已过时**，本任务必须修订该 ADR；`FORMAT_VERSION` 从 1 提到 2，旧文件按版本检查跳过（不是迁移）。

## 现状与约束（实现前必读）

### 当前分支状态（必须先处理）

`main` 上有一批**未提交且不能编译**的身份重构改动（`git status`，2026-12-09）。已知断点：

- `platform/draft/FileDraftStore.kt:210`：`writeBytes(output, record.tabId, MAX_KEY_BYTES)`，而 `writeBytes` 收 `String`（类型错）。
- `state/DraftAutosaveController.kt`：参数已改成 `tabId`，内部仍用 `key`（约 108、112、162–166、180–206 行）；`onDiscarded(key: DraftKey)` 未改。
- `state/session/DocumentSession.kt:66` `var draftKey: DraftKey`；`DocumentSessionHost.kt:7/101/131/154/275`；`MainViewModel.kt:19/418/427/636/1101–1242/1310/1427/1449`；`DraftRecoveryState.kt:3` 仍在用 `DraftKey`。
- `ui/MainScreen.kt:576` 仍在读 `documentState.isUntitled`，而 `DocumentUiState` 已被扁平化为 `path: String?`（无 `isUntitled`）；测试里还有约 15 处 `isUntitled = ...` 构造。
- 测试侧：`FileDraftStoreTest`、`DraftAutosaveControllerTest`、`MainViewModelRecoveryTest`、`MainViewModelDraftTest`、`DocumentSessionHostTest`、`FileDraftStoreInstrumentedTest`、`DraftRecoveryInstrumentedTest` 未同步。
- `FileDraftStore` 的类注释仍描述 `sha256(key).rcdraft` 与 v1 布局；`architecture.md` §3.6、`state/session/README.md` 同样。

**决定（建议）**：这些改动作为第 1 步“草稿身份重构”收尾并单独提交，让 `main` 先回到可编译、results 全绿的状态，再开始工作区/恢复部分。不要在同一批未完成改动上叠加新功能。

### 硬约束

- **未发布 = 不迁移，但必须跳过旧格式**：开发机上的 v1 草稿与实现机上的 v2 布局 magic 相同、版本号若不变会被**误解析**（`readMetadata` 不做 tabId 校验）。`FORMAT_VERSION` 必须 bump 到 2；不要靠“tabId 不匹配”兜底。
- **`tabId` 必须跨进程稳定**：现在 `DocumentSessionHost.nextTabId: Long = 1L` 每次启动重置（`:101`）。作为草稿主键后必须持久化并注入水位，否则新标签会覆盖/误读上次崩溃遗留的孤儿草稿。
- **`DraftRecord.documentKey` 必须可空**：没有落盘文件的标签（含“用户命名但未保存”的 `a.txt`）没有 URI，当前工作树把它写成非空 `DocumentKey`，这类草稿无法表示。序列化时用长度 0 表示 `null`。
- **`DocumentKey` 只承载 SAF URI，不得用文件名冒充**：`platform/document/DocumentIo.kt:4-11` 的契约是“a SAF URI string in production”，`read`/`adopt`/`release`/`takePersistableUriPermission`/`documentPath` 都假设它可解析。把 `"a.txt"` 塞进 `DocumentKey` 会让 `adopt` 失败（被当成只读恢复）、`release` 对假 URI 调用 `ContentResolver`、header 直接把 `a.txt` 当路径显示。
- **名称与 URI 正交**（ADR-0005 §8：“未命名标签相当于一个文件名为 `untitled.txt` 的标签”）：`displayName` 是名字，`documentKey` 是否为空只表示“有没有已持久化的 SAF 文档”。`documentKey == null && displayName == "a.txt"` 就是“命名但未落盘”的标签，保存时应触发 `ACTION_CREATE_DOCUMENT` 并以 `a.txt` 作为建议名（`MainViewModel.kt:1278-1283` 的 `saveAsReasonFor` + `MainScreen.kt:157` 的 `suggestedSaveName = documentState.fileName` 已经具备这条链路）。
- **`documentKey == null` 现在有两种含义**：默认名空白标签（可被打开文件复用）与用户命名但未落盘的标签（**不可**复用）。`DocumentSession.isPristineUntitled`（`:101-104`）只看 `documentKey == null && document == null && !dirty && byteLength == 0`，会把后者误判为前者，打开文件时丢弃用户给的名字。推荐直接用名字区分：复用条件加上 `displayName == UNTITLED_DISPLAY_NAME`（ADR-0005 §8 已经定义“未命名标签”就是名为 `untitled.txt` 的标签，所以名字就是状态）；不引入额外的 `isScratch` 字段，也不给快照加字节。唯一“丢失”情形是用户把标签命名为 `untitled.txt`，而那个标签本来就是空白、干净、默认名，复用不丢可见信息。
- **文本权威在 Rust**：恢复仍走 `EditorSession.open(payload)`；光标用现成的 `cursor()` / `setSelection(anchor, focus)` 恢复，**不新增 FFI、不新增依赖**。
- **Q18 懒加载**：启动只装载**活动标签**的内容；其它标签占位，首次激活才读文件或草稿。不得为恢复把全部文件读进内存。
- **`EditorSessionFactory.create()` 是 O(1) 且可安全在 UI 线程调用**，因此“每标签一个空会话”占位方案成本可控（`state/session/EditorSessionFactory.kt:13`）。
- **M1 行为不能回退**：没有任何快照文件（首次升级）时，仍按 T-0023 恢复最新一份草稿到单标签：不弹对话框、`dirty = true`、失败删除坏草稿。
- **无新依赖**：工作区/快照持久化用手写二进制（与 `FileDraftStore` 同风格），不引入 DataStore / kotlinx.serialization；DataStore 由 T-0048 评估。
- **命名区分**：本任务的“工作区”是**标签会话快照**，与 T-0041 的“文件夹工作区（SAF tree）”不是一回事。建议命名为 **`SessionSnapshot` / `SessionSnapshotStore`**，存储 `filesDir/session/session.rcsnap`，避免与 T-0041 撞概念（Q-T39-2）。
- **无设备**（Q32）：仪器测试只要求编译通过；杀进程重启、光标恢复等设备用例列“阻塞”，不得写成“通过”。

## 范围

### 包含

1. **草稿身份重构与格式 v2**（`platform/draft`）
   - 移除 `DraftKey`（连同 `isUntitled()`、`UNTITLED_VALUE`、`untitled(tabId)`、`uri()`）；新增 `@JvmInline value class DraftId(val value: Long)` 作为平台层身份（与 `tabId` 同值，注释写明“跨进程稳定、需持久化”），或直接在 `DraftStore` 用 `Long`——二选一由 Q-T39-1 确认。
   - `DraftRecord` / `DraftMetadata`：`tabId: Long` + `documentKey: DocumentKey?`（`null` = 没有 URI）+ 现有 `path`/`displayName`/`documentVersion`/`savedAtMillis`/`format`。
   - `DraftStore.read(tabId)` / `delete(tabId)` / `list()`；`read` 同时校验 `header.tabId` 与请求值。
   - `FileDraftStore`：文件名 `"<tabId>.rcdraft"`（Long 无路径字符，去掉 SHA-256）；`FORMAT_VERSION = 2`；`documentKey` 空串 = 没有 URI；`MAX_KEY_BYTES` 改名/复用为 `MAX_DOCUMENT_KEY_BYTES`；类注释与布局说明同步；`writtenVersions` 仍按 tabId。
   - `DraftAutosaveController`：`onVersionChanged(tabId, documentKey: DocumentKey?, ...)`、`onSaved(tabId, version)`、`onDiscarded(tabId)`；`writtenVersions: MutableMap<Long, Long>`。
   - `DocumentSession` 删除 `draftKey` 字段（身份就是 `tabId`）；`DocumentUiState` 保持工作树已扁平化的形态（`fileName`/`path: String?`/`canWrite`/`documentId`），清除 `isUntitled` 的残留引用（`ui/MainScreen.kt:576`）；“未落盘”由 `documentKey == null` 表示，但**不得**用它判断名字是否为默认值。
   - `DocumentSessionHost`：`appendBlankTab` / `appendOpenedTab` / `replaceSession` 删除 `draftKey` 参数；`UNTITLED_DISPLAY_NAME` 常量迁到 `session/` 内（如 `DocumentSession.UNTITLED_DISPLAY_NAME`）。
   - `MainViewModel`：`currentDraftKey()` 改为 `currentDraftTabId()`；恢复区域改用 `record.documentKey` 判断是否文件标签（不再 `record.key.isUntitled()`）。
   - 测试同步（见“测试方案”），并保留 `FileDraftStoreTest` 中已有的原子写、CRC、长度上限、过期清理用例。

2. **文档身份：名称与 URI 正交**（`state/session`、`state`、`ui`）
   - 不变式：`displayName` 是标签/文件的名字（默认 `untitled.txt`）；`documentKey` **只**表示“已持久化的 SAF 文档”，`null` = 还没有 URI。禁止把文件名放进 `DocumentKey`。
   - `DocumentSession` **不新增字段**：复用判定由名字推导。`isPristineUntitled` 改名为 `isReusableBlank`，条件为 `displayName == UNTITLED_DISPLAY_NAME && documentKey == null && document == null && !dirty && byteLength == 0`。
   - `DocumentSessionHost.appendUntitledTab(documentKey: DocumentKey? = null)` 改名为 `appendBlankTab(displayName: String = UNTITLED_DISPLAY_NAME)`：这个函数创建的是**内容空白、没有 URI 的标签**，名字只是默认值，所以 T-0062 的“命名新建”也能直接用（`appendBlankTab(displayName = "a.txt")`）。不用 `appendUntitledTab`（带名字时语义错）、也不用 `appendPlainTab`（“plain” 会被误读为纯文本格式）。
   - `saveAsReasonFor` / `SaveAsReason.Untitled` 的语义改为“没有可写入的 URI”，建议改名 `Unbacked`（纯命名，行为不变：`documentKey == null` → `ACTION_CREATE_DOCUMENT`）。
   - 快照**不增加字段**（没有 `isScratch`）；草稿记录同理。
   - 单测：`a.txt` 空标签（`displayName = "a.txt"`、`documentKey = null`）在 `openDocument` 时**不被复用**；名为 `untitled.txt` 的干净空标签仍被复用；命名未落盘标签保存时走 `SaveRequest.SaveAs`，且 `documentState.fileName == "a.txt"`（SAF 建议名由 UI 读该字段，`MainScreen.kt:157`）。

3. **tabId 持久化与分配水位**（`state/session` + 快照）
   - 新增 `DocumentSessionHost.restoreTabs(snapshot, factory)`（或等价构造参数）：按快照顺序创建标签，沿用持久化 `tabId`，分配新 `documentId`，并为每个标签建空 `EditorSession` 占位（Q-T39-4）。
   - `nextTabId` 由注入的 `initialNextTabId` 设置；启动时取 `max(快照里的 tabId, 快照.nextTabId, DraftStore.list() 的 tabId) + 1`，保证新 id 永不复用、永不超过任何已存在草稿的 id。
   - 快照写入时保守记录 `nextTabId`（即使在新建标签后立刻崩溃，水位不倒退）。
   - 单测：注入水位后 `appendBlankTab` 不复用；磁盘上有孤儿草稿时新标签不会命中它。

4. **会话快照存储**（新增 `platform/session/SessionSnapshotStore.kt`）
   - 模型：`SessionSnapshot(activeTabId: Long, nextTabId: Long, tabs: List<SessionTab>)`；`SessionTab(tabId, documentKey: DocumentKey?, displayName, path, dirty, caretByte: Int, scrollX: Float, scrollY: Float)`。
   - 手写大端记录：`magic "RCSNAP01"`、`formatVersion 1`、`activeTabId`、`nextTabId`、`tabCount`，每标签：`tabId`、`documentKey`（长度 0 = 没有 URI）、`displayName`、`path`、`dirty` u8、`caretByte` u32、`scrollX` f32、`scrollY` f32。
   - 读取校验 magic / version / 每个长度上限 / `tabCount` 上限 / 标签 `tabId` 不重复，任一不符返回 `null`（= 当作没有快照，走 M1 路径）并删除坏文件；**绝不抛到启动路径**。
   - 写入复用 `FileDraftStore` 的协议：同目录 `.tmp` → `flush` → 尽力 `sync` → `close` → `rename`；失败保留上一份快照，只记日志。
   - 调用点是 `Dispatchers.IO`，串行 + 合并（同一时刻最多一次写；期间再有变更则写最新快照）；`MainActivity.onStop` 除 `flushDraftNow()` 外也触发一次快照写入。
   - 生命周期：新建/关闭/切换标签、保存成功、编辑使 `dirty` 变化、切走标签（视图状态变化）时标记“需写快照”，由合并写入落盘。

5. **启动多标签恢复**（`MainViewModel` 恢复区域，替换 `recoverLatestDraft`）
   - 严格顺序：`deleteExpired(now)` → `snapshotStore.read()` → `DraftStore.list()`（都读一次，供活动标签恢复与水位计算）。
   - **有快照**：恢复标签集合、顺序、活动标签；`nextTabId` 按第 3 节计算；活动标签走现有 T-0023 恢复流程（读草稿 → `adopt` → `open(payload)` → `lastSavedVersion = opened.version - 1` 使 `dirty = true`），并 `setSelection(caretByte, caretByte)` 恢复光标；非活动标签保持未装载占位。
   - **没有 URI 的标签**（`documentKey == null`）：没有文件可读。`dirty` 时按草稿恢复；`dirty = false` 时保持空会话，首次激活只清除 `unloaded`、不做 I/O；`displayName` 按快照恢复（`a.txt` 空标签重启后名字还在，也仍不会被打开文件复用）。
   - **无快照（首次升级/快照损坏）**：保持 M1 行为——取 `savedAtMillis` 最新的一份草稿恢复到单标签；若该草稿是未命名（`documentKey == null`）也照常恢复。
   - **校验与隔离**：草稿的 `documentKey` 必须与快照中该 `tabId` 的 `documentKey` 一致，否则视为孤儿（删除该草稿，不恢复）；单份草稿损坏/CRC 失败/`open` 失败只影响该标签：删除坏草稿、标签保留为空内容（装载失败策略见 Q-T39-3），其它标签照常恢复。
   - 恢复不弹对话框（沿用 Q-T23-1）；是否给一次性“已恢复 N 个标签”提示见 Q-T39-6。
   - 恢复全程 `pause()` 所有草稿控制器（不只是活动标签），`finally` 中 `resume()`。

6. **未装载标签的首次激活（懒加载）**
   - `DocumentSession` 增加 `var unloaded: Boolean`（默认 `false`；占位标签为 `true`），激活时若 `unloaded`：
     - 若该标签有草稿（`dirty`）：`read(tabId)` → `open(payload)`（IO/Default 上），失败按 Q-T39-3；
     - 若 `documentKey != null` 且无草稿：`documentIo.read(documentKey)` → `open(bytes)`，并获得 `WritableDocument`（授权丢失 → 只读，沿用 Q-T23-3）；
     - 若 `documentKey == null` 且无草稿：无需 I/O，只清除 `unloaded`（例如用户命名但未保存的空标签）。
     - 成功后恢复 `viewState`（`setSelection(caretByte, caretByte)`；`scrollX/scrollY` 交给 T-0038 的 `bindActiveTabToView`，夹取由 `EditorView` 负责），`lastSavedVersion` 设为打开版本使 clean 标签 `dirty = false`，清除 `unloaded`。
   - 装载期间：冻结标签栏与关闭/新建（复用 T-0038 的 `isTabStripFrozen` 或等价守卫），UI 显示“正在打开”状态（新增 `DocumentUiState` 变体或一次性 `openError` 之外的可见提示）；装载完成后解冻。
   - 卸载/内存：不主动卸载已装载的后台标签（Q17 的内存由 T-0037 的软提示管理）；仅在启动占位时使用 `unloaded`。
   - 单测（假 session + 假 `DocumentIo`）：启动只 `open` 一次；首次激活每个标签只读一次；重复激活不再读。

7. **视图状态与光标持久化**
   - `TabViewState` 增加 `caretByte: Int = 0`；`leaveActiveTab()` 时从 `session.cursor()` 写入；`bindActiveTabToView()` 之后（或激活装载完成后）用 `setSelection(caretByte, caretByte)` 恢复。
   - 注意：光标是 **UTF-8 字节偏移**，只在 payload 与文本一致时有效；恢复顺序必须是 `open(payload)` → `setSelection`，不能先设光标。
   - 滚动（`scrollX/scrollY`）继续由 T-0038 的内存 `TabViewState` 管理，但**随快照持久化**，重启后活动标签的滚动位置也恢复（推荐；若人类认为非必需可降级为只在同一进程内有效）。

8. **清理与一致性**
   - 关闭标签：删草稿（已有）→ 更新快照；`tabId` 不复用，因此“关闭后立即崩溃”只会留下孤儿草稿，7 天后清理。
   - 保存成功：删草稿 + 快照中该标签 `dirty = false`、`displayName/path/documentKey` 更新（另存为）。
   - 7 天草稿清理与 1 小时 `.tmp` 清理保持不变（V7）；不新增“按工作区引用主动删除草稿”的逻辑（避免删掉正在写队列里的草稿）。
   - 快照文件本身不做保留期：损坏即删除并降级。

9. **测试与文档**
   - JVM：
     - `FileDraftStoreTest`：v2 布局往返、`documentKey = null`、`tabId != header.tabId` 返回 `null`、v1 文件被跳过、`deleteExpired` 对 v2 生效。
     - 新增 `SessionSnapshotStoreTest`：往返、`documentKey = null`、长度/tabCount/重复 tabId 校验、损坏文件返回 `null`、原子写失败保留上一份、`rename` 失败路径。
     - `DocumentSessionHostTest`：水位注入、`restoreTabs` 顺序/活动标签/`documentId` 重新分配、`tabId` 不变。
     - `MainViewModelRecoveryTest`（重写）：有快照多标签恢复、顺序/活动标签/dirty/光标；无快照 M1 路径；单份草稿损坏隔离；孤儿草稿（documentKey 不匹配）删除；快照损坏降级；恢复期间用户输入/打开文件的既有守卫。
     - `MainViewModelDraftTest` / `DraftAutosaveControllerTest`：`tabId` 主键、`onSaved`/`onDiscarded` 按 tabId、保存后不再写。
   - 仪器（`app/src/androidTest`，编译必须通过）：`DraftRecoveryInstrumentedTest` 改为“构造快照 + 多份草稿 → 启动恢复 → 断言标签栏集合/顺序与活动标签内容”；`FileDraftStoreInstrumentedTest` 补 v2 布局。
   - 手测（真机）：建 3 个标签（1 个文件脏、1 个未命名脏、1 个 clean）→ `adb shell am kill` → 重启，核对集合/顺序/活动标签/内容/光标；只读授权丢失的标签首次激活的降级；单份草稿手写破坏后的隔离；7 天清理（可用 `touch` 改 `lastModified`）。
   - 文档：ADR-0005 修订（§1 草稿身份、§6 快照与格式变更、懒加载）；`architecture.md` §3.6（草稿）与 §3.1（`DocumentSession.unloaded`/`caretByte`）；`glossary.md` 增加 `DraftId` / `SessionSnapshot`；`state/session/README.md`；`CHANGELOG.md`（用户可见：重启恢复标签集合与光标）；`backlog.md` T-0039 勾选并链接本任务单。

### 不包含

- 原文件变化检测与冲突提示（T-0051）。
- 打开文件夹/工作区、文件树、全局搜索（T-0040–T-0047）。
- 设置持久化与 DataStore（T-0048）；本任务不引入新依赖。
- 撤销历史持久化或跨进程恢复（恢复后历史为空，沿用 `open` 语义）。
- 标签拖动重排、固定、分组、搜索、溢出菜单、多窗口。
- 未命名标签的命名对话框（ADR-0005 §8 的后续任务）。
- v1 草稿/`DraftKey.UNTITLED` 的迁移读取（未发布，直接忽略）。
- 掉电级原子性/目录项持久性（Q-T10-1）。
- 后台标签预读、预热或主动卸载。

## 测试方案

| 层 | 命令 | 覆盖 |
|---|---|---|
| Kotlin 单元 | `./gradlew :app:testDebugUnitTest` | 草稿 v2、快照存储、水位、恢复顺序与隔离、懒加载、M1 回归 |
| 格式检查 | `./gradlew :app:ktlintCheck` | main / test / androidTest |
| 构建 | `./gradlew :app:assembleDebug` | 资源与打包 |
| 仪器（编译） | `./gradlew :app:compileDebugAndroidTestKotlin` | 多标签恢复、v2 布局 |
| 仪器（执行） | `./gradlew :app:connectedDebugAndroidTest` | 仅在有设备时；否则列阻塞（Q32） |
| 手测 | 见上文第 8 节 | 杀进程重启、光标、授权丢失、损坏隔离、7 天清理 |

不涉及 `cargo`（无 Rust 改动）；若最终改动了 FFI 则按 `conventions.md` §7 补跑 Rust 四件套。

## 待确认/已确认

- [x] **Q-T39-1 草稿身份与格式**：
  - 人类 2026-12-09 在会话中确认：删除 `DraftKey`，草稿以**持久化 `tabId`** 为主键；未发布，不做 v1 迁移；`DraftRecord` 保留 `documentKey`（可空）。
  - 待办：修订 ADR-0005 §6“`DraftRecord` 格式不变”的表述；`FORMAT_VERSION` bump 到 2。
  - 子问题（实现时二选一，默认按推荐）：推荐 `@JvmInline value class DraftId(Long)`；备选：`DraftStore` 直接用 `Long`。
- [x] **Q-T39-2 快照存储的位置/格式/命名**：
  - 新增 `platform/session/SessionSnapshotStore`，手写二进制 `filesDir/session/session.rcsnap`，原子写 + 损坏降级；名字与 T-0041 的“文件夹工作区”区分开。不引入依赖。
- [x] **Q-T39-3 未装载标签首次激活失败**（文件被删/授权丢失/草稿损坏）：
  - **保留标签**，内容为空（未命名样式）并显示 M1 的一次性 `openError`；若是草稿不可读则删草稿后尝试读原文件；不自动关标签，用户可自行关闭。
- [x] **Q-T39-4 占位标签是否有空会话**：
  - 恢复时为每个标签建空 `EditorSessionApi`（`create()` 是 O(1)），用 `unloaded = true` 标记未装载。改动小、`documentId` 语义不变。
- [x] **Q-T39-5 名称与路径是两件事**（人类 2026-12-09 修订）：
  - 显示文件名，默认 `untitled.txt`（标签栏靠 tabId 区分）。
  - “未命名标签” 这一表述不正确：“未命名标签” 实际上是文件名为 `untitled.txt`（也可以是其他文件名）、path 为 null 的标签。
  - **`DocumentKey` 不能表示“只有文件名”**：它的契约是 SAF URI（`DocumentIo.kt:4-11`），`adopt`/`read`/`release`/`documentPath` 都按可解析 URI 处理。文件名只能用 `displayName` 表示，`documentKey == null` 只表示“没有落盘 URI”。
  - 因此 `documentKey == null` 同时覆盖“默认名空白标签”与“用户命名但未落盘标签”，需用 `displayName` 区分（见包含 §2）；`isPristineUntitled` 现在会把后者误当占位，在 `openDocument` 时丢弃用户给的名字。
- [x] **Q-T39-6 恢复成功后是否提示**：
  - 不提示（沿用 Q-T23-1 的“不弹对话框”），只在失败时沿用既有一次性失败提示；恢复 N 个标签的事实写入日志。
- [x] **Q-T39-7 “命名新建”的 UI 入口是否并入本任务**：
  - 不在本任务做。新任务 T-0062: MoreMenu “创建新文件”项 + 命名对话框 + `appendBlankTab(displayName)`；需要把 T-0038 的 `Q-T38-2` 正式关闭。

## 验收标准

- [x] **V1 草稿身份与格式 v2**：`DraftKey` 已删除；`DraftStore` 以 `tabId` 为主键；`DraftRecord.documentKey` 可空且没有 URI 的草稿可往返；`FORMAT_VERSION = 2`；v1 文件被跳过而非误解析；`read()` 双重校验 `tabId`。JVM 测试见 `FileDraftStoreTest`。
- [ ] **V2 tabId 稳定与水位**：JVM 侧已覆盖“注入水位 + 孤儿草稿”与 `restoreTabs`/`ensureNextTabIdAtLeast` 单测；**连续 3 次重启**的设备断言阻塞（Q32）。
- [x] **V3 快照持久化**：`SessionSnapshotStoreTest` 覆盖往返、空/重复 id、越界、损坏删除、`.tmp` 失败保留上一份；`MainViewModelRecoveryTest` 断言新建/切换/编辑后写出的顺序、活动标签、`dirty`、`caretByte`。设备上的写入失败路径未跑（Q32）。
- [ ] **V4 冷启动恢复**：JVM 侧覆盖集合/顺序/活动标签/脏草稿/光标/干净标签首次激活；杀进程重启的设备用例阻塞（Q32）。
- [x] **V5 懒加载**：JVM 断言启动只 `open` 活动标签、后台标签首次激活才读、重复激活不再读；装载期间 `isTabStripFrozen` 为真、头部显示既有“正在读取”。
- [x] **V6 故障隔离**：JVM 覆盖孤儿草稿（`documentKey` 不匹配）删除、不可读草稿回退原文件、快照损坏降级 M1；其它标签不受影响。
- [x] **V7 清理不变**：`FileDraftStoreTest.deleteExpired` 对 v2 生效；关闭/保存删除 `tabId` 草稿；快照 `dirty=false` 由保存路径刷新。7 天清理的真机手测阻塞（Q32）。
- [x] **V8 M1 回归**：无快照时 `MainViewModelRecoveryTest` 仍取最新草稿到单标签：不弹对话框、`dirty = true`、坏草稿删除、失败一次性提示。
- [x] **V9 边界与约束**：无新增 FFI、依赖、权限；光标用 `setSelection`；启动只读快照与草稿元数据，payload 仅在激活时读。
- [ ] **V10 完成定义**：`ktlintCheck`、`testDebugUnitTest`、`assembleDebug`、`compileDebugAndroidTestKotlin` 已跑通（见下）；architecture/glossary/session README/CHANGELOG 已更新；**ADR-0005 修订仍待人类批准**；`connectedDebugAndroidTest` 与手测阻塞（Q32）。
- [ ] **V11 名称与 URI 正交**：host 单测覆盖 `a.txt` 空标签不复用、`untitled.txt` 干净空标签可复用；`SaveAsReason.Unbacked` 走 `ACTION_CREATE_DOCUMENT`。**ViewModel 层的“命名未落盘标签保存”用例需要 T-0062 的命名入口**（当前无公开 API 创建该标签），暂由 host 单测 + `saveAsReasonFor` 代码路径覆盖。

## 计划

1. **收尾草稿身份重构（单独提交）**：`DraftId`/`tabId` 主键、`documentKey` 可空、`FORMAT_VERSION = 2`、文件名与校验、`DraftAutosaveController`/`DocumentSession`/`DocumentSessionHost`/`MainViewModel`/`DraftRecoveryState` 与全部测试同步；同时落地“名称与 URI 正交”（`isReusableBlank`、`appendBlankTab(displayName)`、`SaveAsReason.Unbacked`、`MainScreen` 的 `isUntitled` 残留），因为它和第 1 步改同一批文件；`ktlintCheck` + `testDebugUnitTest` 绿。
2. **快照存储**：`SessionSnapshotStore` + 模型 + 原子写 + 校验 + JVM 测试（Q-T39-2 已确认）。
3. **host 与水位**：`restoreTabs`、`initialNextTabId`、`unloaded`、`TabViewState.caretByte`；host 单测。
4. **启动恢复改造**：快照优先 + M1 回退 + 逐标签校验/隔离 + 多控制器 pause/resume；`MainViewModelRecoveryTest` 重写。
5. **懒加载激活**：装载路径、冻结与装载态、失败策略（Q-T39-3）、光标/滚动恢复；JVM + 仪器（编译）。
6. **UI 文案**：装载中/失败提示（中英文），按 Q-T39-6 决定是否加恢复提示。
7. **文档与 DoD**：ADR-0005 修订、architecture §3.1/§3.6、glossary、session README、CHANGELOG、backlog；跑完第四节全部命令并记录。

## 阻塞

- **无设备（Q32）**：杀进程重启、光标恢复、授权丢失、7 天清理的手测与 `connectedDebugAndroidTest` 无法执行；仪器测试只做到编译通过，V2/V4/V7 的设备断言不勾选。
- **前置任务设备用例未补测**：T-0037 / T-0038 的设备用例仍未执行，若其缺陷暴露在切换/关闭路径，会影响 V4/V5 的结论。
- **ADR-0005 修订待批准**：§1 的 `DraftKey` 表述、§6 的“`DraftRecord` 格式不变”与快照设计均已过时；本任务实现了 `tabId` 主键、v2 草稿与 `SessionSnapshot`，但按 `workflow.md` §4 未改动 Accepted ADR，等待人类批准后再改。
- **V11 的 ViewModel 用例**：命名但未落盘的标签目前只能由 `DocumentSessionHost.appendBlankTab(displayName)` 创建，T-0062 才加 UI 入口；该用例留到 T-0062。

## 交接记录

- 日期：2026-12-09（实现，按用户“--author 'deepseek-v4p1-flash-1017 <high>'”）
- 负责人：deepseek-v4p1-flash-1017
- 分支与提交：`feat/m2-t39-multi-draft-recovery`
  - `56f2068 refactor(draft): key drafts by persistent tab id`（计划第 1 步）
  - `b21db6f feat(session): persist the tab set in a binary snapshot`（第 2 步）
  - `7452339 feat(session): restore the tab set and load tabs lazily`（第 3–6 步）
  - `d4715af` / `333af34` / `8684622`：快照写入时序、onStop 视口捕获、M1 回退草稿重键的修正与回归测试
  - 崩溃修复：`init` 启动的恢复在 `restoreTabs` 后用 `bindActiveTabToView()` 把已创建的 `EditorView` 重绑到新会话，再允许高亮 worker 关闭启动会话（真机 `crash-20261209-132720-554.txt`：`EditorSession object has already been destroyed` 于 `EditorView.viewport`）；装载内容经 `replaceSession` 分配新 `documentId`，避免视图在装载期间绑到空会话后不重置布局。
- 已完成：计划第 1–6 步代码与 JVM/仪器（编译）测试；architecture §3.4/§3.6、glossary、`state/session/README.md`、CHANGELOG 已同步。
- 未完成：ADR-0005 修订（需要人类批准，见阻塞）；设备用例（杀进程重启、光标、授权丢失、7 天清理）无法执行；V11 的 ViewModel 层命名用例等 T-0062。
- 测试结果（实际运行）：
  - `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug :app:compileDebugAndroidTestKotlin --offline` → BUILD SUCCESSFUL；`testDebugUnitTest` 共 436 个测试全部通过（含新增 `SessionSnapshotStoreTest`、`SessionSnapshotWriterTest`、`DocumentSessionHostTest.restoreTabs`、`MainViewModelRecoveryTest` 多标签用例）。
  - `connectedDebugAndroidTest` 未执行（无设备）。
- 下一步建议：人类批准 ADR-0005 修订后补文档并勾选 V10；有设备时跑 `connectedDebugAndroidTest` 与手测；T-0062 落地后补 V11 的 ViewModel 用例。

---

- 日期：2026-12-09 12:16（人类修订 Q-T39-2..6）
- 变更：Q-T39-2..7 由人类逐条确认（快照存储、失败保留标签、空会话占位、名称语义、不提示、命名新建归 T-0062）；新增 Q-T39-5 的“名称与 URI 正交”结论与包含 §2；新增 V11。

---

- 日期：2026-12-09 12:42（命名与复用判定修订）
- 变更：`appendUntitledTab` → `appendBlankTab(displayName)`（T-0062 会传名字，“untitled” 不再准确）；`isPristineUntitled` → `isReusableBlank`，复用条件用 `displayName == UNTITLED_DISPLAY_NAME` 而不是新增 `isScratch` 字段；快照/草稿均不加字节。理由：ADR-0005 §8 把“未命名标签”定义为名为 `untitled.txt` 的标签，名字就是状态；唯一边界情形（用户命名 `untitled.txt`）复用一个空白干净标签不丢失任何可见信息。
