# 任务：会话层多文档支持（DocumentSession 持有者与每标签会话）

- **ID**：T-0037
- **里程碑**：M2
- **类型**：feat
- **状态**：Review（2026-12-08 11:16 实现完成，DoD 自检通过，待独立审查）
- **负责人**：实现 agent `deepseek-v4p1-flash-1017 <high>`
- **分支**：`feat/m2-t37-document-sessions`（从 `main` 创建；本草稿提交在 `docs/m2-t37-draft-session-task`）
- **依赖**：T-0036 / ADR-0005（Accepted）；M1 的 T-0011（编辑会话）、T-0012（SAF 打开）、T-0013（保存事务）、T-0020（语法高亮）、T-0022/T-0023（草稿）；backlog Q16–Q18、Q32
- **涉及模块**：ffi（`rcode-ffi` 附加接口）、syntax（共享 `SyntaxEngine`、可取消解析）、buffer（历史计量/裁剪原语）、state（`MainViewModel`、`DocumentSession`、`HistoryBudgetController`）、editor（`EditorView` 会话重绑与布局缓存）、platform（`DocumentIo` 引用计数）、`MainActivity`、测试与 `architecture.md`
- **相关 skill**：uniffi-bridge、rust-core、editor-rendering、kotlin-compose-ui、testing-qa

## 背景

M2 要交付多标签页（`roadmap.md` §M2），而 M1 的会话模型是单文档的：

- `app/src/main/kotlin/com/hbcao/rcode/state/MainViewModel.kt` 只有一个 `editorSession`，以及单份 `currentKey`、`currentDocument`、`lastSavedVersion`、`currentFormat`、`documentId`、`dirty`、`draftAutosave`、`syntaxHighlight`。打开另一个文件是**对同一个** `EditorSession` 调 `open`，原地替换文本。
- `MainActivity` 直接构造一个 `UniffiEditorSession()` 注入 ViewModel；`EditorView` 的构造参数 `session` 与 `inputHandler` 也是 `val`，没有重绑路径。
- `EditorView` 的行布局缓存键是 `(documentId, version, lineIndex, fontConfig)`；M1 的 `documentId` 在每次成功 `open` 后 `+1`，专门用来在打开新文件时失效视口与布局缓存。
- `SyntaxHighlightController` 绑定唯一 session；`rcode-ffi` 的 `SyntaxState` 每个 session 各自懒建一个 `SyntaxEngine`；`refresh_highlight` 目前不可取消。
- 撤销历史上限是每文档 64 MiB（`rcode-buffer` 的 `UNDO_BYTE_LIMIT`），没有跨标签预算。
- 草稿 key 是 SAF URI，未命名文档统一使用哨兵 `DraftKey.UNTITLED`，因此 M1 只能有一份未命名草稿。

ADR-0005 已选择**方案 A**：Kotlin 每个标签持有一个 `EditorSession`，Rust 不引入全局文档注册表，也不给现有编辑接口增加文档 id。该 ADR 进一步确定了 `TabId`/`DocumentId` 语义、标签生命周期、切换顺序、前台高亮、全局 128 MiB 撤销预算、200 MiB 软提示与草稿映射。本任务只落地**会话层与所需 Rust 原语**；标签栏 UI 与多草稿恢复分别由 T-0038、T-0039 负责。

与 `tasks/backlog.md` 的两处差异（以 ADR-0005 为准，不另开范围变更）：

1. backlog 原文“标签数量上限的强制（超出时拒绝并提示）”写于 Q17 确认前，已被 Q17/ADR-0005 取代：**不设硬上限**，只按总字节数做 200 MiB 软提示（180 MiB 迟滞）；提示 UI 归 T-0038，本任务只提供计量与事件。
2. backlog 原文“若选 A，只做 Kotlin 侧”是相对方案 B 的破坏性接口而言；ADR-0005 §7 仍要求新增 `history_bytes`、`trim_history_to`、`cancel_highlight`、`release_highlight` 四个**附加** FFI 方法，并共享 `SyntaxEngine`。现有编辑接口签名不变。

## 现状与约束（实现前必读）

- **文本权威在 Rust**（`architecture.md` §3.1）：Kotlin 不得为了切换标签缓存全文，也不得把文本搬到 Kotlin 再搬回去。
- **同步 FFI ≤ 4 ms**（`architecture.md` §3.4）：切换标签、打开、关闭不得把 O(文档长度) 的工作放到 UI 线程。`open`/`encode`/草稿写入/保存仍在后台调度器；`viewport`、编辑、光标/选区仍在 UI/IME 线程。
- **FFI 粗粒度**：不按行、不按字符增加接口；新增的四个方法都附加在 `EditorSession` 上，不暴露内部类型，不 panic（`skills/uniffi-bridge`、`conventions.md` §3）。
- **`SyntaxSession` 是 `Send + !Sync`**：只能由单个 worker 串行使用；`SyntaxEngine` 是 `Send + Sync` 的不可变对象，适合进程级共享（ADR-0004 §4、ADR-0005 §4）。
- **高亮依赖 tree-sitter 进度回调**：`tree-sitter 0.27.2` 提供 `ParseOptions::progress_callback` 与 query 的进度回调；取消时必须同时覆盖 parse 与 query，否则大文件查询阶段仍不可中断。
- **M1 行为不能回退**：单标签下的打开、保存、草稿恢复、语法高亮、IME 行为保持；M1 的草稿文件仍可读取。
- **无新依赖**：本任务只使用已有 `tree-sitter`、`thiserror` 等；`DataStore`、`ignore`、`regex` 等属于其它任务。
- **无设备**：当前环境 `adb devices` 为空（Q32）。仪器测试必须编译通过，执行结果作为阻塞项记录，不得写成“通过”。

## 范围

### 包含

1. **Rust 历史计量与裁剪原语**（`rcode-buffer` + `rcode-ffi`）
   - `EditorSession.history_bytes() -> u64`：返回该会话 undo/redo/pending 组文本字节之和，口径与 `History::byte_len()` 一致，只读、不改变任何状态。
   - `EditorSession.trim_history_to(max_bytes: u64) -> HistoryTrim`：从最旧的**已闭合** undo/redo 组开始丢弃，直到不超过 `max_bytes`，或只剩最新组（打开中的组合组可保留并计入剩余字节）；**不得**修改文本、版本、光标、选区、`dirty`、`DocumentFormat`。
   - `HistoryTrim` 至少含 `remaining_bytes: u64`、`groups_removed: u32`；通过 UniFFI 记录类型暴露，不暴露 `History` 内部结构。
   - 单元测试与（必要时）proptest 覆盖：空历史、只读调用、裁剪到 0、max 大于当前值、redo 组、pending 组、裁剪后 `byte_len` 与再次 `history_bytes` 一致、文本/版本/光标不变。单文档 64 MiB 硬上限保持不变。

2. **进程级共享 `SyntaxEngine` 与可取消高亮**（`rcode-syntax` + `rcode-ffi`）
   - `SyntaxEngine` 改为进程内惰性创建并共享（例如 `rcode-syntax` 内的 `OnceLock<Result<Arc<SyntaxEngine>, String>>` 或等价实现），所有 `EditorSession` 引用同一个 `Arc`；构造失败结果也缓存，失败时所有会话按 ADR-0004 §7 降级为不高亮。
   - 新增 `EditorSession.cancel_highlight()`：无阻塞设置取消标志/epoch；正在执行的 `refresh_highlight` 在 parse 与 query 的进度回调中尽早退出，返回 `complete == false`，**不得**把取消结果安装到 `HighlightCache`。取消语义必须限定在调用前已开始的那一次 pass：下一次 `refresh_highlight` 正常执行。
   - 新增 `EditorSession.release_highlight(keep_span_cache: bool)`：总是丢弃 `SyntaxState.session`（增量树）；
     - `keep_span_cache = true` 时保留 `HighlightCache`，**不得**改变 `Doc::syntax_generation` 或 `HighlightCache.generation`，切回标签可先显示旧颜色；
     - `false` 时同时丢弃 span 缓存并失效 generation。
     - 不得修改文本、版本、光标、选区、历史、`DocumentFormat`。
   - 高亮取消/释放的路径必须有 Rust 单元测试；取消延迟目标 < 100 ms（ADR-0005 §4），在仪器或 Rust 侧用大文档实测并记录。

3. **Kotlin 会话层**
   - 新增 `EditorSessionFactory`（或等价接口），把 `MainActivity` 的 `UniffiEditorSession()` 构造改为可注入工厂；`MainViewModel` 不再只接收一个 session，而是接收工厂并创建首个未命名会话。JVM 测试用工厂返回假 session。
   - 新增 `DocumentSession`（名称可调整）持有 ADR-0005 §1 的字段：稳定 `tabId`、进程内 `documentId`、`EditorSessionApi`、可选 `documentKey`、`displayName`、`draftKey`、`lastSavedVersion`、`format`、`viewState`（至少 `scrollX`/`scrollY`）、每会话互斥量。
   - 新增 `DocumentSessionHost`（名称可调整）管理有序标签集合、`activeTabId`、`tabs: StateFlow<List<TabUiState>>`，并向 `MainViewModel` 提供活动标签投影（`documentState`、`dirty`、`editHistoryState`、活动 session 等），尽量减少 `MainScreen` 的改动面。
   - 身份语义严格按 ADR-0005 §1：
     - `tabId` 创建时分配、标签生命周期内不变；`documentId` 仅在**创建新的 `EditorSession`** 时分配，进程内单调递增、不持久化；保存/另存为、同一文件显式重载都不改变 `documentId`。
     - 把新文件加载进已有标签（复用原始空白未命名标签）时分配新 `documentId`，让 `EditorView.showDocument` 重置视口与布局缓存。
     - 文件标签按 `DocumentKey.uri` 去重；未命名标签一般使用 `untitled:<tabId>`，首个/兼容 M1 的未命名标签使用 `DraftKey.UNTITLED`（具体恢复与迁移归 T-0039，见 Q-T37-3）。
   - 标签生命周期按 ADR-0005 §2：
     - 打开同一 URI 激活已有标签，不创建第二个会话；
     - 当前活动标签是“原始空白未命名标签”时复用它：先在新会话中 `open` 成功，再关闭旧会话并把标签指向新会话；期间用户输入则改用新标签；
     - 否则末尾追加新标签并激活；打开失败不保留新标签、活动标签不变；
     - 关闭标签取消高亮、释放会话、删除草稿、移除视图状态，激活右邻或左邻；关闭最后一个标签后创建新的空未命名标签；
     - `DocumentIo.release` 按 URI 引用计数延迟到最后一次引用关闭（M2 不允许同 URI 多标签，引用计数是防御性约束）。
   - 每会话串行化：`open`、`save-as`、`close`、历史裁剪由该 `DocumentSession` 的互斥量串行；不同标签的 I/O 可并行，但保存事务全局一次一个（沿用 M1）。保存期间关闭目标标签必须等待或拒绝。

4. **`MainViewModel` 拆分**
   - 把 `currentKey`、`currentDocument`、`lastSavedVersion`、`currentFormat`、`documentId`、`dirty`、`draftAutosave` 从“ViewModel 单份”迁移到 `DocumentSession`；`MainViewModel` 只保留标签层协调与活动标签投影。
   - 打开/另存为/保存/草稿恢复只作用于活动标签；未命名文档与只读文档仍走 `ACTION_CREATE_DOCUMENT`；另存为成功后 `documentId` 不变。
   - 保留 M1 的失败回滚：读取失败、`open` 失败、另存为取消都不得改变当前活动标签的内容与身份；复用空白标签时旧会话在新会话 `open` 成功后才释放。
   - 更新 `MainScreen` 使用活动 session 与活动 `documentId`；`EditorView`、`EditorInputHandler` 的 session 从 `val` 改为可重绑。
   - 更新依赖单会话假设的 JVM/仪器测试（如 `MainViewModelTest`、`MainViewModelSaveTest`、`MainViewModelRecoveryTest`、`DocumentUiState` 的 `documentId` 期望）。

5. **高亮生命周期（前台标签）**
   - 只有活动标签允许存在/更新 `SyntaxSession` 与 `HighlightCache`；后台标签不解析、不排队。实现可以是“单个控制器随活动标签重绑”，也可以是“每标签控制器 + 单 worker、切走即取消”，但都必须满足：同一时刻只有一个 worker 在解析，且旧 session 在 `close` 之后不再被调用（ADR-0005 §4）。
   - `SyntaxHighlightController` 的 generation 必须同时覆盖“文档切换”和“取消”，旧结果不得发布到新标签的 `highlightVersion`。
   - 切走/关闭：先 `cancel_highlight()`，等 worker 退出路径完成（不得在 UI 线程等待长解析），再 `release_highlight(keep_span_cache = byteLength <= 1 MiB)`；关闭标签时 `keep_span_cache = false`。切回时 `set_language_hint`（语言未变是 no-op）并按现有 120 ms 防抖/500 ms 上限调度一次刷新。
   - **与 T-0038 的边界**：本任务只提供 `EditorView` 的**最小重绑**——session/`EditorInputHandler` 可替换、`showDocument(newDocumentId)` 使布局缓存与视口失效、重置 Shift 锚点/拖动手柄/浮动菜单/fling、旧 `InputConnection` 不再写入旧会话。完整的切换时序（提交旧标签 IME 组合 → 保存 `scrollX/scrollY` → 重绑 → 恢复并夹取滚动 → `restartInput`）由 T-0038 实现并验收；T-0037 的测试只覆盖“重绑后不串会话、缓存正确失效”，不把 T-0038 的滚动/IME 行为算作本任务完成条件。

6. **全局撤销预算**
   - 新增 `HistoryBudgetController`（名称可调整）：全局有效预算 128 MiB，每文档 64 MiB 硬上限不变。
   - 检查时机：编辑/撤销/重做后约 500 ms 防抖；切换标签、关闭标签、打开文件时立即检查。
   - 超过预算时先按“后台标签最后编辑时间由旧到新”逐个 `trim_history_to`，后台全部清空后仍超预算才裁活动标签；不裁正在组合输入或保存事务中的会话；不要求跨标签做全局组级排序。
   - 裁剪后刷新受影响标签的 `editHistoryState`（`canUndo/canRedo` 可能变化）；版本不变，不触发重绘或 `dirty`。
   - `history_bytes` 与 `trim_history_to` 不在 UI 线程调用；预算检查不得与同一会话的 `open`/`save`/`encode` 并发。

7. **200 MiB 软提示的计量**
   - 以所有标签 `byteLength()` 之和（解码后 UTF-8 字节）为软指标；达到 200 MiB 时发布一次“内存压力”事件，降到 180 MiB 以下后重置（迟滞）。
   - 检查时机：打开/新建/关闭/切换后，以及编辑后约 2 s 低频检查；不得每次按键遍历全部会话。该事件只供 UI 使用，**提示文案与“继续/管理标签”界面归 T-0038**，本任务不阻断打开。

8. **每标签草稿的归属**
   - 每个 `DocumentSession` 拥有自己的 `DraftAutosaveController`（或等价的按 key 管理），只有活动标签持有 pending/定时器；切走时对旧标签 `flushNow()`，允许写入在后台完成，不阻塞切换；后台标签不再产生新草稿写入；关闭/丢弃删除对应草稿；保存成功后删除旧 key 的草稿。
   - 未命名标签使用 `untitled:<tabId>`；M1 的 `DraftKey.UNTITLED` 兼容规则见 §3。
   - **不改变** `DraftRecord` 格式、不实现启动时多标签恢复、不实现工作区文件；这些归 T-0039。

9. **测试**
   - Rust：历史裁剪、取消、释放缓存、共享引擎失败缓存；覆盖取消后不安装结果、`keep_span_cache` 不让缓存过期、裁剪不改变文本/版本。
   - Kotlin JVM：标签生命周期（新建、URI 去重、复用空白、关闭右邻/左邻、关闭最后一个、引用计数）、`documentId` 语义、打开失败回滚、另存为身份不变、活动标签投影、历史预算（小预算 + 假 session）、软提示迟滞、后台标签不写草稿。
   - 仪器（有设备时）：两个真实 session 切换后文本/光标/选区/撤销互不串扰；切换后旧标签停止解析（`CountingSession` 计数）；`EditorView` 最小重绑后布局缓存按 `documentId` 失效、旧输入不再写入旧会话；取消延迟实测。滚动恢复与 IME 组合提交时序的仪器用例归 T-0038，可复用本任务的切换/重绑钩子。无设备时至少 `compileDebugAndroidTestKotlin` 通过，并把执行结果列为阻塞。
   - 回归：M1 的 `MainViewModelTest`、`MainViewModelSaveTest`、`MainViewModelDraftTest`、`MainViewModelRecoveryTest`、`SyntaxHighlightControllerTest` 与仪器套件全绿；单标签行为逐项不变。

10. **文档**
    - 更新 `architecture.md` §3.1（状态归属）、§3.3（`documentId` 新语义与布局缓存）、§3.3.1（共享引擎、前台高亮、可取消）、§3.4（线程与串行化）、§3.6（草稿 key 映射）。
    - 更新 ADR-0004 中“每个 session 一个 engine”的实现说明，改为共享 engine + 每文档增量树；ADR-0004 的 API、类别与失败语义不变。
    - 若新增 `state/session/` 等目录，补模块 `README.md`。
    - 本任务不改变用户可见行为（标签栏尚未出现），默认不写 `CHANGELOG.md`；若实现中出现了可观察的行为变化（例如打开文件变成新标签），在 PR 中说明并补 CHANGELOG。

### 不包含

- 标签栏 UI、脏点、关闭按钮、关闭脏标签的“保存/丢弃/取消”对话框、切换动画、软提示界面（T-0038）。
- 工作区文件、标签顺序持久化、启动时恢复标签集合与多草稿、`DraftRecord` 格式变更、`DraftKey.UNTITLED` 的迁移实现（T-0039）。
- 文件树、工作区打开、全局搜索、当前文件查找/替换、设置页、主题、外部文件变化检测、文件对比。
- 同一文件不同 URI 别名的规范化；M2 只按 URI 字符串去重。
- 标签拖动重排、固定、分组；同一 URI 多标签。
- 方案 B（Rust 全局文档注册表、所有编辑接口带文档 id）。
- 新增第三方依赖；修改包名、权限、签名配置。
- 顺带修复与本任务无关的 M1 代码规范问题。

## 测试方案

- **Rust 单元测试**（`cd core && cargo test --workspace`）：
  - `history_bytes` 与 `trim_history_to`：空历史、单组、多组、redo、pending、`max_bytes = 0`、`max_bytes` 大于当前、裁剪后再次计量一致；文本/版本/光标/选区/格式不变。
  - `cancel_highlight`：大文档 parse 中途取消在目标延迟内返回 `complete == false`；取消结果不进入 `HighlightCache`；随后一次 `refresh_highlight` 正常完成。
  - `release_highlight`：`keep_span_cache = true` 后 `viewport` 仍返回旧 span 且 generation 未变，下一次刷新重建增量树；`false` 后 span 缓存为空且重新全量解析。
  - 共享引擎：两个 session 拿到同一 `Arc`（测试钩子或指针相等）；构造失败只尝试一次，两个 session 都降级为不高亮。
- **Kotlin JVM**（`./gradlew :app:testDebugUnitTest`）：
  - `DocumentSessionHost` 用假 session 工厂：创建/激活/关闭、URI 去重、复用原始空白标签、关闭最后标签自动新建、`tabId` 稳定、`documentId` 只在新建 session 时递增、另存为/重载不变。
  - `MainViewModel`：打开只影响目标标签、失败回滚、保存只写活动标签、保存期间关闭被拒绝、保存后草稿 key 更新。
  - `HistoryBudgetController`：用可配置小预算验证“后台最旧优先”、pending/保存中跳过、裁剪后 `editHistoryState` 刷新。
  - 软提示：199/200/181/179 MiB 边界与迟滞；2 s 节流下不重复遍历。
  - `SyntaxHighlightController`：重绑后旧 generation 结果被丢弃；切走用取消/释放参数正确（≤1 MiB 保留缓存，>1 MiB 不保留，关闭不保留）。
- **仪器测试**（`./gradlew :app:connectedDebugAndroidTest`，有设备时）：
  - 两个 `UniffiEditorSession` + 一个 `EditorView`：切换后 `viewport`、光标、选区、undo/redo 互不串扰；切回后旧标签的文本仍正确。
  - `CountingSession` 包住后台 session：切走后没有新的 `refreshHighlight` 调用；`cancelHighlight`/`releaseHighlight` 调用顺序正确。
  - 布局缓存：两个 `documentId` 交替切换时，行布局不互相污染；`scrollX/scrollY` 恢复并夹取。
  - IME：组合输入中切换，旧标签的组合文本先提交，新标签不出现下划线残留；`restartInput` 后输入进入新会话。
  - 取消延迟：10 MB Markdown/JSON 解析中调用 `cancel_highlight`，记录从调用到 worker 退出的时间（目标 < 100 ms）。
- **手动验证（真机，至少一款中端机）**：
  - 本任务没有标签栏，用户无法从 UI 新建/切换标签；多标签手选用例归 T-0038，T-0037 不把“手动切换两个标签”写成已验收。
  - 单标签 M1 回归：打开文件、编辑、撤销/重做、保存、另存为、草稿自动保存/恢复、语法高亮、中文输入法组合输入、软换行、行号、硬件键盘逐项复测，行为与 M1 一致。
  - 如需在设备上粗看多会话，只允许用测试专用的调试入口（不进入发布构建），并记录入口与结果；不得把调试入口当作产品功能。
  - 无设备时以上手动项列为阻塞，不填“通过”。
- **基准（如适用）**：记录切换两个 10 MB 标签的耗时与 GC/内存粗值；正式的 A1–A3 与“两个 10 MB 标签切换”基准归 T-0025/T-0038，本任务不新增指标。

## 待确认/已确认

- [x] **Q-T37-0 多文档模型**：按 ADR-0005 方案 A，Kotlin 每标签一个 `EditorSession`，Rust 不引入文档注册表、现有编辑接口不加文档 id。新增四个附加 FFI 方法（§范围 1–2）。
- [x] **Q-T37-1 标签上限**：不设硬上限；只做 200 MiB / 180 MiB 迟滞软提示，UI 归 T-0038。backlog 的“上限强制”表述作废。
- [x] **Q-T37-2 切换职责边界**：本任务提供 `DocumentSessionHost` 的激活 API、`EditorView` 的最小重绑与 `showDocument`、切换所需的取消/释放；T-0038 负责标签栏、完整切换时序（IME 组合提交、`scrollX/scrollY` 保存与恢复、`restartInput`）、脏标签三选与软提示界面。切换顺序的契约以 ADR-0005 §3 为准，但验收归 T-0038。
- [x] **Q-T37-3 草稿边界**：本任务只做“每标签一个 autosave 实例 + 切走 flush + 关闭删除”；启动恢复、工作区文件、`DraftRecord` 格式与 `DraftKey.UNTITLED` 迁移归 T-0039。首个未命名标签可继续使用 `DraftKey.UNTITLED` 以兼容 M1，新未命名标签使用 `untitled:<tabId>`。
- [x] **Q-T37-4 无设备验证**：按 Q32，`connectedDebugAndroidTest` 与真机手选用例本轮可能无法执行；必须编译仪器测试、跑通 JVM/Rust 检查，并把未执行项写入任务单“阻塞”和“验证记录”，不得声称通过。
- [x] **Q-T37-5 依赖与 ADR**：不新增依赖；FFI 变更是附加的，不构成新的架构决策，ADR-0005 已覆盖。`architecture.md` 与 ADR-0004 的实现说明在本任务内更新。

## 验收标准

- [x] **V1 会话隔离**：两个标签交替切换后，各自的文本、版本、光标、选区、undo/redo 互不影响；在 A 标签撤销不会改变 B 标签，切回 B 仍可继续 B 的撤销栈。
  - JVM：`MainViewModelTabsTest.tabs keep isolated text and undo history` 用两个独立假 session 验证文本、版本与 undo 不串；仪器用例 `DocumentSessionsInstrumentedTest.rebindingKeepsTwoDocumentsIsolated` 已编译（无设备未执行）。
- [x] **V2 身份语义**：`tabId` 在标签生命周期内不变；`documentId` 只在创建新 `EditorSession` 时递增；保存/另存为/同一文件重载不改变 `documentId`；复用原始空白标签加载文件时分配新 `documentId`。
  - `DocumentSessionHostTest` 与 `MainViewModelTabsTest` 覆盖；另存为身份不变沿用 `MainViewModelSaveTest`。
- [x] **V3 生命周期**：打开同一 URI 激活已有标签而非新建；原始空白未命名标签被复用且失败可回滚；关闭非脏标签激活右邻/左邻；关闭最后一个标签后自动创建空未命名标签；`DocumentIo.release` 引用计数到最后一次引用才释放。
  - `DocumentSessionHostTest` + `MainViewModelTabsTest`；打开失败回滚由 M1 测试继续覆盖（失败时不 `replaceSession`/`appendOpenedTab`）。
- [x] **V4 前台高亮**：切走标签后不再有该标签的 `refreshHighlight` 调用；切换时先取消、worker 退出后再释放；取消延迟实测 < 100 ms，或记录未达标原因与后续方案。
  - Rust：`cancel_highlight_stops_a_running_pass...` 在 1 MB Rust 文档上实测 **5.11 ms**（warm engine）；冷启动 554 ms 是进程级引擎首次编译，不属于取消延迟。仪器用例也已编译。
- [x] **V5 释放语义**：切走 ≤ 1 MiB 文档时保留 span 缓存且 generation 不变，切回先显示旧颜色；> 1 MiB 或关闭标签时增量树与 span 缓存均释放；释放不改变文本/版本/光标/选区/历史/格式。
  - Rust `release_highlight_keeps_or_drops_the_span_cache` 与 JVM `SyntaxHighlightControllerTest` 的 1 MiB 边界用例。
- [x] **V6 撤销预算**：全局 128 MiB、单文档 64 MiB 生效；超预算先裁最旧的后台标签，裁剪不改变文本/版本/`dirty`，`canUndo/canRedo` 正确刷新；组合输入与保存事务中的会话不被裁。
  - `HistoryBudgetControllerTest` 用可配置预算覆盖顺序、忙标签跳过、active 最后；Rust `trim_history_to_*` 验证不改变文本/版本/光标/选区/格式。
- [x] **V7 内存软提示**：总字节数达到 200 MiB 发布一次事件，降到 180 MiB 以下重置；检查节流，不在每次按键遍历全部会话；事件不阻断打开。
  - `MemoryPressureControllerTest` 覆盖 199/200/181/180/179 MiB 边界与迟滞；`MainViewModel` 编辑后 2 s 防抖、打开/关闭/切换立即检查。
- [ ] **V8 最小重绑**：切换后 `EditorView` 行布局缓存按新 `documentId` 失效、视口重置；Shift 锚点/手柄/浮动菜单重置；旧 `InputConnection` 不再写入旧会话；`selection` 从新 session 读取。完整的滚动恢复与 IME 组合提交时序由 **T-0038** 验收，不计入本任务。
  - 实现与仪器用例已编译（`rebindingKeepsTwoDocumentsIsolated`、`rebindingToAnotherDocumentIdInvalidatesTheLayoutCache`），**无设备未执行**；JVM 无法验证 Canvas 布局缓存，因此不勾选。
- [ ] **V9 无回归**：单标签下的打开、编辑、保存、另存为、草稿自动保存/恢复、语法高亮、IME、软换行、行号、硬件键盘行为与 M1 一致；相关 JVM 与仪器测试全绿（无设备时仪器测试仅编译）。
  - JVM 362 个既有测试 + 新增用例全绿；仪器仅编译。M1 的“打开另一个文件替换当前文档”按 ADR-0005 改成新标签，已写入 `CHANGELOG.md`；真机手选用例因无设备未执行，不勾选。
- [x] **V10 完成定义**：`cargo fmt --check`、`cargo clippy --workspace --all-targets -- -D warnings`、`cargo test --workspace`、`./gradlew :app:ktlintCheck`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；`compileDebugAndroidTestKotlin` 通过；`architecture.md` 与 ADR-0004 实现说明已更新；任务单附实际命令与结果摘要。

## 计划

1. **Rust 历史计量与裁剪**：`rcode-buffer::History::trim_to`（只删已闭合组、保留最新组、不改文本）+ `rcode-ffi` 的 `history_bytes` / `trim_history_to` / `HistoryTrim`，先写单元测试。
2. **Rust 共享引擎与高亮取消/释放**：`rcode-syntax::shared_engine()`（`OnceLock`，失败缓存）、`SyntaxEngine`/`SyntaxSession` 的可取消路径（parse 与 query 的 progress callback）、`cancel_highlight` / `release_highlight`，覆盖取消不安装、`keep_span_cache`、共享 `Arc`。
3. **Kotlin 会话层**：`EditorSessionFactory`、`DocumentSession`、`DocumentSessionHost`（有序标签、活动标签、URI 去重、空白标签复用、关闭策略、`tabId`/`documentId` 语义、`DocumentIo` 引用计数），JVM 假 session 测试先行。
4. **`MainViewModel` 拆分**：单文档字段迁入 `DocumentSession`，打开/保存/草稿/恢复只作用于活动标签，保留 M1 失败回滚；`MainActivity` 改为注入工厂。
5. **`EditorView` 最小重绑**：session/input handler 可替换、`showDocument` 失效布局缓存、重置 Shift 锚点/手柄/菜单/fling、旧 `InputConnection` 不写旧会话。
6. **历史预算与内存软提示**：`HistoryBudgetController`（128 MiB、后台最旧优先、500 ms 防抖/切换立即）与 200/180 MiB 迟滞计量。
7. **验证与文档**：补齐 JVM/仪器编译、Rust 取消延迟实测、`architecture.md` 与 ADR-0004 实现说明更新，任务单记录命令与结果。

## 阻塞

- 环境限制：无真机/模拟器（Q32）。`connectedDebugAndroidTest` 与真机手选用例未执行；仪器用例只做到编译通过，V8/V9 中依赖设备的断言不勾选。
- 需设备后补测：`DocumentSessionsInstrumentedTest`（两会话隔离、布局缓存按 `documentId` 失效、取消延迟）、M1 单标签回归手选用例、切换标签的滚动/IME 时序（后者属 T-0038）。
- 未发现技术阻塞；Rust/JVM 实现与检查全部通过。

## 验证记录

环境：Termux（Android aarch64），cargo 1.99.1，JDK 21，Android SDK/NDK 已配置；`adb devices` 为空（Q32）。由于设备内存有限，Rust 测试用 `ulimit -v` 限制虚拟内存，避免测试进程拖垮系统；这也会在取消测试中阻止意外大分配。

实际运行的命令与结果：

| 命令 | 结果 |
|---|---|
| `cd core && cargo fmt --all -- --check` | 通过（无输出） |
| `cd core && cargo clippy --workspace --all-targets -- -D warnings` | 通过（`Finished dev profile`） |
| `cd core && cargo test --workspace` | 通过：rcode-buffer 76、rcode-ffi 90、rcode-fs 23+3、rcode-syntax 46 + 集成/快照/属性测试共 26、doc-tests 2；0 failed |
| `cargo test -p rcode-ffi --lib cancel_highlight -- --nocapture` | 通过；warm engine 取消延迟 **5.11 ms**（目标 < 100 ms）；冷启动首次引擎编译 554 ms 不计入取消延迟 |
| `./gradlew :app:ktlintCheck` | 通过 |
| `./gradlew :app:testDebugUnitTest` | 通过：391 个 JVM 测试（362 既有 + 新增 host/budget/memory/tabs/highlight 用例） |
| `./gradlew :app:assembleDebug` | 通过（APK 产出） |
| `./gradlew :app:compileDebugAndroidTestKotlin` | 通过；未执行 `connectedDebugAndroidTest`（无设备） |

未执行项：`./gradlew :app:connectedDebugAndroidTest`、真机手动回归、真机滚动/IME 切换时序（T-0038）、正式多标签切换基准（T-0025/T-0038）。

新增/更新的测试文件：`core/crates/rcode-buffer/src/history.rs`（trim）、`core/crates/rcode-ffi/src/editor.rs`（history/cancel/release/shared engine）、`core/crates/rcode-syntax/src/{engine,session}/tests.rs`（取消、共享引擎）、`app/src/test/.../session/DocumentSessionHostTest.kt`、`HistoryBudgetControllerTest.kt`、`MemoryPressureControllerTest.kt`、`MainViewModelTabsTest.kt`、`SyntaxHighlightControllerTest.kt`、`app/src/androidTest/.../DocumentSessionsInstrumentedTest.kt`。

## 交接记录

- 日期：2026-12-08
- 分支与提交：`feat/m2-t37-document-sessions`（从 `main` 创建）；最后一个提交见 `git log -1`。
- 已完成：Rust 历史计量/裁剪、进程级共享 `SyntaxEngine`、可取消/可释放高亮；Kotlin `state/session/`（工厂、`DocumentSession`、`DocumentSessionHost`、`HistoryBudgetController`、`MemoryPressureController`）；`MainViewModel` 单文档字段迁入标签、`EditorView` 最小重绑与 `MainScreen` 接入；JVM/Rust 测试与文档更新。
- 未完成：设备上的仪器断言与手动回归（Q32）；T-0038 的标签栏、完整切换时序、关闭脏标签三选与软提示 UI 不在本任务范围。
- 测试结果：见上表；仪器测试仅编译。
- 下一步建议：审查 `MainViewModel` 的打开/保存/关闭状态机与高亮 worker 的关闭时序。有设备后先跑 `connectedDebugAndroidTest`，再补 T-0038 的标签栏并复测切换。
