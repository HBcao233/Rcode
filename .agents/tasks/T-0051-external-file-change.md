# 任务：外部文件变化检测与冲突处理

- **ID**：T-0051
- **里程碑**：M2（`roadmap.md` §M2“外部文件变化检测”）
- **类型**：feat
- **状态**：Pending
- **负责人**：-
- **分支**：`feat/m2-t51-external-file-change`
- **依赖**：T-0048（Done：设置存储/持久化基础）、T-0039（Reviewed：
  多标签恢复、草稿 v2 与懒加载）、T-0010/T-0013（保存事务与另存为
  链路）、T-0070（不可用文档与重选入口）、ADR-0006 §6/§8、ADR-0005
  （同一文件重载保持 `documentId`）、Q29、Q30、Q32；`backlog.md` §4.6
  的 T-0051 条目。T-0061（文件对比）不在本任务实现，仅在 Q-T51-2
  中确定其位置
- **涉及模块**：`platform/document`（元数据/前 4 KiB 哈希探测）、
  `platform/draft`（基线持久化与 v3/v2 兼容）、`state`、
  `state/session`、`editor`（原地重载的视口刷新入口）、`ui`（冲突
  对话框与文案）、`MainActivity`、资源、测试、文档；不改 Rust/FFI、
  不新增依赖与权限
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

M2 承诺“外部文件变化检测”。Q29 已确认检测机制与冲突处理方向；Q30
确认 M2 的保存前校验；ADR-0006 §6 要求优先复用 `SIZE`/
`LAST_MODIFIED`，元数据不可用时回退到“前 4 KiB 哈希”；ADR-0005
规定同一文件重载保持 `documentId` 以恢复滚动/光标附近位置；
`architecture.md` §3.6 末尾把“原文件在进程死亡期间的变化检测”留到
M2，正是本任务要补的部分。

现状（以代码为准）：

- `platform/document/ContentResolverDocumentIo.kt` 的 `open()` 一次
  性读取整个文件，仅查询 `OpenableColumns.SIZE` 做“报告了大小却读到
  空流”的校验并查询 `DISPLAY_NAME`；没有 `LAST_MODIFIED`、没有前
  4 KiB 哈希、没有基线概念，也没有对外部元数据的探测接口。
- `ReadDocument` 只带 `key/displayName/path/bytes/canWrite/savable`；
  `MainViewModel` 的打开/恢复/保存/另存为链路与 `DocumentSession`
  都不保存任何外部基线。
- `MainViewModel.runSave()` 直接编码后调用 `DocumentSaver.save()`；
  `platform/document/AtomicDocumentSaver.kt` 把原文件复制到备份后
  截断覆盖并在失败时回滚，没有任何“原文件是否已被外部改写”的前置
  校验；`SaveStage`/`SaveResult` 只有写入失败阶段。
- `platform/draft/FileDraftStore.kt` 当前 `FORMAT_VERSION = 2`，
  `readHeader()` 只接受 v2；`DraftRecord`/`DraftMetadata` 没有
  `externalSize`/`externalMtime`/`externalHash` 字段；
  `DraftAutosaveController` 的 `PendingWrite` 与
  `refreshDraftMetadata()` 也不携带基线。
- `state/session/DocumentSessionHost.replaceSession()` 每次都分配新
  `documentId` 并清空 `viewState`；`EditorDocumentBinder.showDocument`/
  `rebindSession` 在 `session` 与 `documentId` 都相同时是 no-op。因此
  同一文件原地重载不能复用现有替换路径，需要一个保留 `documentId`、
  但强制刷新布局/高亮/IME 的入口。
- `MainActivity.kt` 只有 `onStop()`（写快照与草稿），没有回前台回调；
  `StateFlow` 中已有 `unavailableDocument`/`relinkRequest`/
  `openError`/`saveOutcome`/`closeRequest` 等一次性 UI 通道，但没有
  外部变化冲突状态或冲突对话框。用户可见文案在
  `values/strings.xml` 与 `values-zh-rCN/strings.xml`。
- 无设备（Q32）：仪器测试只能保证编译通过，真机用例记阻塞。
- 文档间存在措辞差异，需在 Q-T51-2 裁决：Q29 写冲突弹窗为“丢弃 /
  对比 / 覆盖”，backlog T-0051 写“重载 / 保留我的内容 / 另存为”，
  而“对比”已拆到独立任务 T-0061（尚未实现）。

相关目标：G4（可靠保存，外部修改不被静默覆盖）、G1（原生体验）、
G5（可被 agent 持续开发与验证）。

## 范围

### 包含

1. **外部基线与平台探测（`platform/document`）**
   - 新增不可变基线模型（名称可调，如 `DocumentBaseline`）：
     `size`（打开/保存得到的字节长度）、`lastModifiedMillis`
     （provider 能提供时记录，否则 `null`）、`headSha256`（对前
     4096 字节计算；文件不足 4 KiB 则对全部字节计算）。基线在打开、
     保存、另存为、重载成功后从已经持有/读出的字节计算，不额外读取
     全文；mtime 通过 `DocumentsContract.Document.COLUMN_LAST_MODIFIED`
     与 `OpenableColumns.SIZE` 查询，provider 不返回或查询失败时为
     `null`，不得因此让打开/保存失败。
   - 新增平台探测接口（扩展 `DocumentIo` 或新增窄接口，二者择一，
     但生产实现必须走 `ContentResolverDocumentIo`）：查询当前 URI 的
     `SIZE`/`LAST_MODIFIED`；仅当元数据缺失、不可用或基线缺少可比较
     字段时，用 `ContentResolver.openInputStream` 读取至多前 4 KiB
     计算 SHA-256，不读全文。沿用 `GrantSource` 语义（树内文档继承
     树根前缀授权，不取/不释放逐文档授权）；所有调用只在 IO 调度器
     执行；捕获 provider 异常并映射为类型化结果（缺失、无权限、
     不可用、I/O 失败等），不把平台异常漏给 UI；传播
     `CancellationException`。不得用 `java.io.File`、显示路径或新依赖。
   - 新增纯函数比较策略（例如 `ExternalChangePolicy`）：基线为空
     （未命名标签、无 URI、v2 旧草稿）视为“无基线”，不报变化；元数据
     可用且与基线可比时优先比较 `size` 与 `lastModifiedMillis`，二者
     相同即视为未变、不读流；否则比较前 4 KiB 哈希，相同则未变；
     任一项不同即变化；探测失败与“无基线”区分，不触发冲突。
   - 如实记录保证边界：激活/回前台检查在元数据相同且前 4 KiB 未变时
     可能漏掉“同大小、同 mtime 的尾部修改”（Q29 已接受的元数据优先
     策略）；保存前的备份阶段校验只能看到备份读到的字节，见第 6 节。

2. **草稿格式 v3 与基线持久化（`platform/draft`、`state`）**
   - `DraftRecord`/`DraftMetadata` 增加 `externalSize`、
     `externalMtimeMillis`、`externalHash`（无基线时均为空）。用
     `FORMAT_VERSION = 3` 写入；读取同时接受 v2 与 v3，v2 旧草稿按
     “无基线”返回（**不得**像 v1 那样按版本跳过或删除，验收要求旧
     版本草稿仍可读）；保持 magic、`tabId` 双重校验、长度上限、CRC、
     `.tmp` + rename 原子写与 7 天清理不变；对哈希字段做长度/空值
     校验，损坏仍返回 `null`。
   - `DocumentSession` 增加基线字段并在生命周期中维护：打开/另存为
     成功后设置新基线；保存成功用本次写入的字节更新基线；重载成功后
     更新；无 URI/未命名标签为 `null`；“保留我的内容”时按 Q-T51-2
     更新为已观察到的磁盘基线。`loadTabContent()`/`restoreDraft()`
     从 v3 草稿恢复基线，v2 草稿保持 `null`。`switchTo`（另存为）
     更新为新 URI 的基线；旧 URI 的基线随标签切换丢弃。
   - `DraftAutosaveController` 的 `PendingWrite`、`onVersionChanged`、
     `refreshDraftMetadata` 与 `MainViewModel.scheduleDraft` 传递/
     写出基线；仅基线变化而文本版本未变时必须能强制重写该草稿的元数据
     （例如“保留我的内容”后、重启前），不能被 `writtenVersions` 跳过。
   - 会话快照不新增字段、不升级格式：干净标签重读文件时重建基线，
     脏标签从草稿取得基线；无草稿回退原文件时重建基线。

3. **检测时机、并发与状态（`state`、`MainActivity`）**
   - 三个时机：
     1. **标签激活**：切换到已装载标签时检查；懒加载标签装载完成
        后检查；启动恢复的活动标签在内容装载完成后检查（包括脏草稿
        与进程死亡期间对原文件的比较），不修改既有“启动恢复不弹恢复
        对话框”的规则（检测到变化才进入冲突流程）。
     2. **应用回到前台**：`MainActivity.onStart()` 调用
        `MainViewModel` 新入口（名称可调，如 `onAppForeground()`），
        只检查活动标签；启动恢复尚未完成或已有打开/装载任务时跳过或
        合并，避免与恢复竞态；旋转导致重复 `onStart` 不得造成重复
        提示或并发探测。
     3. **原地保存前**：保存入口（工具栏、快捷键、关闭前保存）在
        写盘前触发检查，细节见第 6 节。
   - 只检查已装载、有 `documentKey` 的标签（未命名/无 URI 标签跳过）；
     异步执行探测/读取，主线程零 SAF 调用；同一时刻同一标签只允许
     一个在途检测，重复触发合并。结果发布前校验 `tabId`、
     `documentId`、基线与文档代数仍匹配，标签被关闭、切换、保存、
     打开、另存为或重载后的过期结果必须丢弃；`ViewModel` 销毁时取消。
   - 未 dirty 且检测到变化：走第 4 节静默重载；dirty 且检测到变化：
     走第 5 节冲突流程；未变化：静默结束（可记日志）；探测/读取失败：
     不改文档、`dirty`、基线或草稿，不弹冲突框，按 Q-T51-5 提示。
   - 检测不改变文本版本、选区、滚动与脏状态，除非用户选定的重载
     真正成功。

4. **未 dirty 的静默重载（`state`、`state/session`、`editor`）**
   - 重新读取当前 URI（沿用 `GrantSource` 与 `DocumentIo` 的权限规则）
     并在工作调度器上对**现有** `EditorSessionApi` 调用
     `session.open(bytes)`，不新建 `EditorSessionApi`；`documentId`、
     `tabId`、标签顺序保持不变。
   - 成功后更新格式（BOM/换行）、显示名、路径、`canWrite`、保存
     句柄与基线；`lastSavedVersion = opened.version` 使 `dirty=false`；
     清空撤销/重做并刷新 `editHistoryState`；清空或折叠选区到恢复后
     的光标；光标按 UTF-8 字节夹取到新长度并吸附字符边界（按
     Q-T51-3），滚动偏移保留并由视口夹取；刷新语法高亮、`documentState`
     与快照；取消并删除该标签的草稿/待写草稿（`onDiscarded` 或等价
     路径），防止旧草稿覆盖干净内容。
   - 在 `DocumentSessionHost` 增加保留 `documentId`/`viewState` 的
     文档元数据更新入口；在 `EditorViewport`/`EditorDocumentBinder`
     增加显式原地刷新入口（或等价实现），使 `session`/`documentId`
     不变时仍重新布局、恢复滚动/光标并 `restartInput`——不能依赖当前
     对相同 session/id 为 no-op 的 `rebindSession`。
   - 重载过程中若读取、解码或权限失败：保留当前文本、`dirty`、撤销
     历史、基线、草稿与可用编辑状态，显示一次性可读提示，不关闭
     标签；不把旧缓冲区写回磁盘。
   - 未 dirty 但在保存入口检测到外部变化时：先静默重载，不把旧缓冲区
     写回；重载成功后不再执行覆盖写入（按 Q-T51-3）。

5. **dirty 冲突处理与 UI（`state`、`ui`）**
   - 新增按标签的冲突状态/活动投影与模态对话框（`Dialog`/
     `AlertDialog` + 资源文案），只在活动标签显示；可通过 `testTag`
     与无障碍语义定位；不自动合并、不在用户选择前写盘。选项按
     Q-T51-2 裁决，推荐实现“重载 / 保留我的内容 / 另存为”：
     - **重载（丢弃本地修改）**：重新读取外部字节并走与第 4 节相同
       的原地重载路径；成功时 `dirty=false`、清空撤销历史、删除草稿、
       更新基线；保留标签与 `documentId`，光标/滚动按 Q-T51-3。
     - **保留我的内容**：保留文本、撤销历史、选区、滚动、`dirty` 与
       草稿槽位；把基线更新为本次观察到的外部指纹并强制重写草稿元数据
       （版本不变），使之后进程重启或显式保存不会对同一外部状态重复
       提示；此动作不立即写盘。
     - **另存为**：走既有 `SaveRequest.SaveAs`/`saveAs(key)` 流程，
       把本地内容保存到用户新选 URI，**不写入原 URI**；成功后沿用
       `switchTo` 更新标签键/名称/路径/句柄并把基线设为新文件状态，
       旧文件与旧授权处理保持现有规则；失败或取消不丢本地内容，冲突
       保持未决；只读/无 URI 标签沿用现有另存为原因。
   - 对话框的返回键/点击外部行为、同一外部指纹是否重复提示、是否保留
     未决状态按 Q-T51-4；任何路径都不得静默覆盖或静默丢弃本地内容。
   - 新增中英文文案、`testTag` 与必要的 `MainScreen` 接线；不把异常
     字符串直接显示给用户。

6. **保存前重读校验与保存事务衔接（`platform/document`、`state`）**
   - 保存流程在编码/写盘前先做第 1 节的快速探测：dirty 标签发现外部
     变化时中止本次保存并进入冲突流程；冲突未解决时不得写入原文件，
     关闭前保存也必须保持标签打开（不得绕过冲突完成关闭）。
   - 把基线校验接入 T-0010 的保存事务：`DocumentSaver`/
     `AtomicDocumentSaver` 接受可选的期望基线（接口形态由实现决定，
     需同步所有测试假实现），在复制原文件到备份的同一遍读取中核对
     原文件的大小与前 4 KiB 哈希；不一致时在截断原文件之前中止并返回
     可识别的“外部已变化”结果，清理临时文件、保持原文件逐字节不变，
     UI 进入冲突流程而不是显示普通保存失败；不匹配结果不得复用
     `SaveStage.WRITE_ORIGINAL` 等写入失败语义。现有失败原子性、
     备份回滚、`BackupLost` 与 A7 行为不变。
   - 无基线（v2 旧草稿、首次保存的无 URI 标签等）不执行冲突拦截，
     保持现有保存行为；保存成功后从本次写入字节与 provider 元数据更新
     基线并删除草稿；另存为不检查目标文件冲突，成功后为新 URI 建立
     基线。快速探测与备份校验之间仍存在外部写入窗口，需在文档/测试中
     如实说明，不声称完全无竞态。

7. **回前台的文件树刷新（按 Q-T51-7）**
   - 若人类确认，在 `onAppForeground()` 中对当前 `Active` 工作区调用
     现有 `FileTreeController.refresh()`（复用加载/取消/错误行语义），
     不新增监听、轮询、轮询定时器或后台服务；工作区不可用/无工作区
     时不列举；与文档检测互不阻塞。

8. **测试与文档**
   - JVM：基线/比较纯函数（元数据相同/变化、缺字段、哈希回退、无
     基线、探测失败）；假 `DocumentIo` 的探测映射与授权来源；草稿
     v3 往返、v2 读回无基线、校验/原子写/过期清理回归；
     `DraftAutosaveController` 基线传递与同版本强制重写；
     `AtomicDocumentSaver` 备份阶段不匹配中止且原文件不变、既有失败/
     回滚回归；`MainViewModel` 覆盖三个时机、静默重载（`documentId`
     不变、清历史、清草稿、光标/滚动、失败保留）、dirty 三选各自的
     最终内容/`dirty`/草稿/基线、保存前冲突中止、关闭前保存不关闭、
     过期结果丢弃、恢复的脏草稿按基线比较、v2 旧草稿不触发冲突。
   - Compose UI（仪器，编译必须通过）：冲突对话框文案/三个动作/
     `testTag`/返回键行为、关闭后状态、无障碍语义；无设备按 Q32
     只编译，不声称通过。
   - 手测（真机，Q32 阻塞）：单文件与工作区树内文件、只读文件；
     外部改写后切换标签/回前台/按保存，分别验证未 dirty 静默重载与
     dirty 三选；杀进程后恢复脏草稿并与外部变化比对；v2 旧草稿可读；
     文件被删/授权丢失时的非破坏提示；大文件检测不阻塞 UI。
   - 静态检查：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
     :app:assembleDebug :app:compileDebugAndroidTestKotlin`；不改 Rust/
     FFI 时不涉及 `cargo` 检查；不得降低检查级别。
   - 文档：更新 `architecture.md` §3.6（基线、检测时机、草稿 v3、
     保存前校验与边界）、`glossary.md`（如新增基线/冲突术语）、
     `CHANGELOG.md`（用户可见的外部变化提示与重载）、`backlog.md`
     的 T-0051 状态与交接记录；如实现需要改变已 Accepted 的 ADR 或
     Q29/Q30 结论，先请求人类批准。

### 不包含

- 文件对比/diff、修改前后分栏与按区域接受（T-0061）；本任务不实现
  “对比”能力，其入口归属按 Q-T51-2 决定。
- 自动合并、三方合并、合并编辑器、冲突标记写入文件。
- 文件监听、`FileObserver`/`ContentObserver`、轮询、后台服务或
  进程不在前台时的自动检测；打开/保存格式转换（T-0054）、最近打开
  （T-0053）、全局搜索与文件树的其他增强。
- 会话快照格式变更、v2 旧草稿迁移为 v3（只要求可读并视为无基线）、
  草稿 payload 编码变更、Rust/FFI 修改、新增依赖或权限。
- 把整份文件读进 Kotlin 做比较；探测只允许在需要回退时读取前 4 KiB。

## 测试方案

- **JVM 单元测试**：`./gradlew :app:testDebugUnitTest`
  - 平台探测与比较策略、草稿 v3/v2、`DraftAutosaveController`、
    `AtomicDocumentSaver` 前置校验、`MainViewModel` 触发/重载/冲突/
    保存前校验/恢复/过期结果；复用现有假 `DocumentIo`、假会话、
    假 `DocumentSaver`、假草稿存储。
- **Compose UI 测试**：`./gradlew :app:compileDebugAndroidTestKotlin`，
  有设备时执行 `./gradlew :app:connectedDebugAndroidTest`；无设备时
  记录阻塞（Q32），不声称通过。
- **手测（Q32 阻塞）**：真机外部改写（文件管理器/Termux）、三个时机、
  三种选择、进程被杀重启、只读与树内文件、文件删除/授权丢失、
  大文件不阻塞 UI。
- **静态检查**：`./gradlew :app:ktlintCheck`、
  `./gradlew :app:assembleDebug`。
- **基准**：不新增 Rust 基准；要求检测只做元数据查询/读前 4 KiB，
  手测大文件时记录检测耗时与 UI 无卡顿，不新增性能门槛。

## 待确认/已确认

- [x] **已确认边界（来自既有文档）**：
  - Q29：SAF 元数据不可靠时用“前 4 KiB 哈希”兜底；Q30：M2 做保存前
    重读校验，不做 journal。
  - ADR-0006 §6：外部变化检测优先复用 `SIZE`/`LAST_MODIFIED`；
    provider 不给该列时回退前 4 KiB 哈希；不新增权限、不使用
    `java.io.File`。
  - ADR-0005：同一文件重载保持 `documentId` 以便恢复滚动/光标附近
    位置；保存/另存为不改变 `documentId`。
  - T-0039：草稿以持久化 `tabId` 为主键、v2 已发布；T-0061 是独立
    的“文件对比”任务，当前未实现。
  - Q32：当前无设备，仪器测试只要求编译通过。

- [ ] **Q-T51-1 基线内容与探测策略**：
  - 推荐：基线始终保存内容大小、前 4 KiB SHA-256 与可得的 provider
    `LAST_MODIFIED`；打开/保存时从已有字节计算，零额外读取。探测时
    查 `SIZE`/`LAST_MODIFIED`，可比且相同则视为未变、不读流；缺失或
    不可比时读前 4 KiB 哈希；保存事务在备份阶段再校验原文件大小与
    前 4 KiB 哈希。接受“同大小、同 mtime 的尾部修改在非保存时机可能
    漏检”的边界，并写入文档。
  - 备选：每次检测都读取前 4 KiB 计算哈希（更可靠，但每次激活/回
    前台多一次 provider 流读取）；或只比较元数据、不做哈希回退与
    备份校验；或在基线中保存全量 SHA-256（探测仍需读全文或只能校验
    前 4 KiB，成本更高）。

- [ ] **Q-T51-2 dirty 冲突选项与 Q29 措辞统一**：
  - 背景：Q29 写“丢弃 / 对比 / 覆盖”，backlog T-0051 写“重载 /
    保留我的内容 / 另存为”，T-0061 才实现对比。
  - 推荐：对话框提供三个动作：
    “重载（丢弃本地修改）/ 保留我的内容 / 另存为”。“重载”对应
    Q29 的“丢弃”；“保留我的内容”保留本地修改并把基线更新为已观察
    到的磁盘状态，之后显式保存可直接覆盖；另存为写入新 URI、原文件
    不动；不显示尚不可用的“对比”入口，待 T-0061 落地后作为第四个
    入口加入并同步更新 Q29。是否需要该措辞调整请人类确认。
  - 备选：按 Q29 原词实现“丢弃 / 覆盖”，其中“覆盖”立即写盘；
    或在本任务先保留禁用/占位“对比”按钮；或把“保持我的内容”与
    “覆盖”拆成两个独立动作。

- [ ] **Q-T51-3 静默重载与保存入口的细节**：
  - 推荐：重载后光标按原 UTF-8 字节偏移夹取并吸附到字符边界，滚动
    偏移保留并由视口夹取，选区折叠到光标；撤销/重做清空，草稿删除，
    `documentId` 不变；失败保留原内容与草稿。保存入口遇到未 dirty 的
    外部变化时先静默重载并跳过本次覆盖写入。
  - 备选：光标按“行号 + 列号”恢复（内容增删行更符合直觉，但需
    额外换算）；滚动归零或重新滚到光标；保存入口在静默重载后仍按
    原流程写入一次（内容相同但可能重编码字节）。

- [ ] **Q-T51-4 冲突 UI 形态、取消与重复提示**：
  - 推荐：仅活动标签弹出模态 `AlertDialog`；不可点击外部取消，返回键
    等同“保留我的内容”（不丢内容、不写盘并更新基线），因此三个
    动作中任一选择都会解决本次冲突；同一外部指纹不重复弹；后台标签
    的冲突在下次激活时提示。检测失败不弹冲突框，只显示一次性可读
    提示。
  - 备选：允许返回键只关闭对话框并保留未决状态，下次激活/回前台
    再提示；或使用常驻横幅/底栏按钮而非模态弹窗，允许稍后处理。

- [ ] **Q-T51-5 探测/重载失败与不可用处理**：
  - 推荐：探测或重载因 `NotFound`/权限丢失/I/O/超限/编码失败时，
    保留本地文本、`dirty`、撤销、基线、草稿与编辑能力，只显示一次
    性可读提示（记录日志）；不标空标签、不自动删草稿、不覆盖原
    文件；下次时机重试。保存前探测失败则中止保存并提示，避免盲目
    覆盖。
  - 备选：直接复用 `UnavailableDocument` 横幅与重选入口，把标签标为
    不可用并阻止原地保存；或只记日志不提示用户。

- [ ] **Q-T51-6 只读标签与工作区树内文档**：
  - 推荐：单文件、只读文件与树内文档都做检测；树内文档沿用
    `GrantSource.Tree`（不取/不释放逐文档授权），只读标签仍可静默
    重载与查看冲突，但保存类动作按现有只读/另存为降级（“保留我的
    内容”只更新内存与草稿，不写盘）。
  - 备选：只对可写单文件检测，只读与树内文档跳过；或只读标签仅
    检测但冲突时只提供“重载 / 保留我的内容”。

- [ ] **Q-T51-7 回前台是否同时刷新文件树**：
  - 推荐：是。`onAppForeground()` 在检测活动文档的同时，对当前
    `Active` 工作区调用现有 `FileTreeController.refresh()`（或等价
    刷新入口），复用 T-0043 的加载/取消/错误行语义；不新增文件监听、
    轮询或后台服务，工作区不可用/未打开时不列举。这样补齐 ADR-0006
    §8 的“回前台刷新”以及 T-0043/T-0063 留给 T-0051 的自动刷新。
  - 备选：本任务只检测打开文档，文件树回前台刷新另立任务或在 T-0043
    后续补充；或回前台只刷新已展开目录而非根目录全量重载（需要新的
    `FileTreeController` 入口）。

## 验收标准

- [ ] **V1 基线与平台探测**：基线包含大小、前 4 KiB SHA-256 与可得
  mtime；探测走 `ContentResolver`/`DocumentsContract`，只查元数据或
  读前 4 KiB，不在主线程执行，遵守 `GrantSource`，异常映射为类型化
  结果；无 `java.io.File`、无新依赖/权限、无 Rust/FFI 改动。
- [ ] **V2 草稿 v3 与 v2 兼容**：v3 记录往返保留基线；v2 旧草稿可
  正常读取且按无基线工作（不被跳过/删除）；v2/v3 损坏校验、原子写、
  CRC、保留期与 `tabId` 校验不回归；`DraftAutosaveController` 能传递
  基线并在版本不变时强制刷新元数据。
- [ ] **V3 三个时机与并发**：标签激活、应用回到前台、原地保存前均按
  规则触发；启动恢复的脏草稿在装载后比较基线；主线程零 SAF 调用，
  同标签检测合并、过期结果丢弃、关闭/销毁取消；不重复提示同一外部
  状态。
- [ ] **V4 静默重载**：未 dirty 的外部变化静默重载后文本/格式/BOM/
  保存句柄/基线正确、`dirty=false`、撤销历史清空、草稿删除、
  `documentId` 不变、光标/滚动按 Q-T51-3 保留；失败时原内容、dirty
  与草稿不变并显示可读提示。
- [ ] **V5 dirty 冲突**：冲突对话框按 Q-T51-2/Q-T51-4 提供选项且
  资源化/testTag 完整；模拟“外部改写 + 本地 dirty”后三种选择的最终
  文本、`dirty`、草稿、基线与磁盘内容符合约定；旧文件不被静默覆盖，
  另存为不修改原 URI，取消/失败不丢本地内容。
- [ ] **V6 保存前校验**：快速探测发现外部变化时中止保存并进入冲突
  流程；保存事务在备份阶段发现基线不匹配时于截断前中止，原文件字节
  不变、临时文件清理、结果映射为冲突而非普通保存失败；关闭前保存
  冲突不关闭标签；既有 A7/失败回滚测试不回归。
- [ ] **V7 边界与异常**：无基线/无 URI/未命名标签不误报；只读与树内
  文档按 Q-T51-6；`NotFound`/权限/I/O/超限/编码失败保留本地内容与
  草稿并给出可读提示；大文件检测不阻塞 UI；保存与外部写入之间的
  竞态边界已如实记录。
- [ ] **V8 UI 与文档**：冲突 UI 中英文文案、testTag、无障碍语义齐备；
  `architecture.md` §3.6、`glossary.md`（如需）、`CHANGELOG.md`、
  `backlog.md` 已更新；如 Q-T51-7 确认，文件树回前台刷新行为与测试
  一并落地。
- [ ] **V9 完成定义**：`./gradlew :app:testDebugUnitTest
  :app:ktlintCheck :app:assembleDebug :app:compileDebugAndroidTestKotlin`
  全部通过并贴出实际命令与结果摘要；未改 Rust/FFI 时不涉及 `cargo`；
  `connectedDebugAndroidTest` 与真机手测按 Q32 记阻塞，不声称通过。

## 计划

（实现 agent 领取后补充细节，保持 3–7 步）

1. ...
2. ...

## 阻塞

- 无技术阻塞。
- 无设备（Q32）：仪器测试只保证编译，真机手测与设备断言记阻塞，
  不声称通过。
- 待人类确认 Q-T51-1 至 Q-T51-7 后，任务单状态才能进入 Ready。

## 交接记录

- 日期：2026-12-24 14:28
- 分支与提交：`feat/m2-t51-external-file-change`（任务单起草提交）
- 已完成：任务单起草；核对 `ContentResolverDocumentIo`、
  `MainViewModel` 打开/保存/恢复/重载相关流程、`DocumentSession`/
  `DocumentSessionHost`、`AtomicDocumentSaver`、`FileDraftStore` v2 与
  `DraftAutosaveController`、`EditorDocumentBinder`/`EditorViewport`、
  `MainActivity` 生命周期、ADR-0005/ADR-0006、Q29/Q30/Q32 与 backlog
- 未完成：未领取；未写任何代码；Q-T51-1 至 Q-T51-7 待确认
- 测试结果：未运行（仅文档改动）
- 下一步建议：人类逐条确认 Q-T51-1 至 Q-T51-7（尤其 Q-T51-2 的
  冲突选项措辞与 T-0061 边界）；确认后更新状态为 Ready，由实现 agent
  领取 `feat/m2-t51-external-file-change`
