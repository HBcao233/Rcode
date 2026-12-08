# 任务：标签页 UI（标签栏、切换时序、关闭三选与内存提示）

- **ID**：T-0038
- **里程碑**：M2
- **类型**：feat
- **状态**：Ready（2026-12-08 起草，未领取）
- **负责人**：未领取（规划 agent `deepseek-v4p1-flash-1017 <high>` 起草）
- **分支**：领取时创建 `feat/m2-t38-tab-strip`；本草稿提交在 `docs/m2-t38-draft-tab-strip-task`
- **依赖**：T-0037（Reviewed by HBcao，设备用例待补测）；T-0036 / ADR-0005（Accepted）；T-0024（Compose UI 测试骨架，尚未完成，见“阻塞”）；backlog Q16–Q18、Q32
- **涉及模块**：ui（标签栏、关闭对话框、内存提示、资源文案）、state（`MainViewModel` 标签动作与关闭状态机）、editor（`EditorView` 滚动读写与切换时序）、session（`TabUiState` 扩展）、`MainScreen`、测试与 `architecture.md`
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

M2 承诺“多标签页”（`roadmap.md` §M2），ADR-0005 已定下会话模型；T-0037 已把**会话层**做完，但用户还看不到任何标签：

- `state/session/DocumentSessionHost` 提供有序标签集合、`tabs: StateFlow<List<TabUiState>>`、`activeTabId`、`activate`、`appendUntitledTab`、`close`、`documentId/tabId` 语义；`TabUiState` 目前只有 `tabId`、`documentId`、`displayName`、`dirty`、`documentKey`。
- `MainViewModel` 已有 `tabs`/`activeTabId` 投影与 `activateSession(tabId)`、`closeTab(tabId)`；`closeTab` **不看 `dirty`，直接关闭并删除草稿**，没有“保存/丢弃/取消”对话框，也没有防重入。
- `MainScreen` 没有收集 `viewModel.tabs`/`activeTabId`，只有 `TopAppBar` 标题 + 一个 `AndroidView`，`documentId` 从 `DocumentUiState.Opened` 推出来。新建、切换、关闭标签**没有 UI 入口**。
- `EditorView.rebindSession(newSession, documentId)` 只做最小重绑（提交/结束组合、重置选区/手柄/菜单/fling/布局缓存、`restartInput`）；没有公开的滚动读写，ADR-0005 §3 的五步切换时序（提交 IME 组合 → 保存 `scrollX`/`scrollY` → 重绑 → 恢复并夹取 → `restartInput`）尚未实现。
- `MemoryPressureController` 已实现 200 MiB / 180 MiB 迟滞计量，但 `MainViewModel.memoryPressure` 是 `private`，没有任何提示 UI。
- 既有仪器测试 `EditorScreenTest`、`DraftRecoveryInstrumentedTest` 用 `onNodeWithText("untitled.txt").assertIsDisplayed()`；标签栏出现后“untitled.txt”会同时出现在标题与标签上，这些断言需要改成 testTag 或按节点集合断言。

本任务只做**标签栏与切换/关闭的用户可见行为**，多草稿与工作区恢复仍归 T-0039。

## 现状与约束（实现前必读）

- **切换是 O(1) 视图重绑**（ADR-0005 §3、§7）：不得为切换把文本搬到 Kotlin，不得调用 `encode`/`open`，`activateSession` 不触发整库重排或重新解析全文。
- **切换顺序是契约**：ADR-0005 §3 的五步顺序不得调整；组合输入中切换必须先提交旧标签的组合文本，只有“丢弃并关闭”才取消组合。
- **文本权威在 Rust**：标签栏只显示元数据（名称、脏点、大小），名称取自 `DocumentSession.displayName`，不得为显示去读文件。
- **同步 FFI ≤ 4 ms**（`architecture.md` §3.4）：滚动读写、`rebindSession`、`restartInput` 都在 UI 线程，必须保持廉价；`history_bytes`/草稿/保存仍在后台。
- **关闭顺序**（ADR-0005 §2、§4）：先取消高亮、由 worker 释放并关闭会话，再删草稿/释放 URI；保存期间不得关闭目标标签（`closeTab` 已守卫）。
- **M1 行为不能回退**：启动仍直接显示 `untitled.txt` 并可输入（A0），单标签下打开/保存/草稿恢复/高亮/IME 不变；主编辑器内容区不被标签栏遮挡。
- **纯 Compose**（`conventions.md` §2）：标签栏用 Compose 实现，不新增 XML 布局；用户可见文案进 `strings.xml`，中英文都要有。
- **无新依赖**：Compose Material3 已具备 `AlertDialog`、`ModalBottomSheet`、`LazyRow`；不引入 `TabRow` 之外的第三方库。图标按需新增 `icons/Add.kt`（沿用现有 `icons/` 的写法）。
- **无设备**：当前环境 `adb devices` 为空（Q32）。仪器测试必须编译通过，执行结果与耗时记录作为阻塞项，不得写成“通过”。

## 范围

### 包含

1. **标签栏 UI**（新增 `ui/tabs/TabStrip.kt` 或 `ui/TabStrip.kt`）
   - 位置：`TopAppBar` 之下、编辑器内容之上的固定高度（建议 44 dp）横向滚动条；不覆盖编辑器，不重复消费 `windowInsets`（Q-T38-1）。
   - 横向滚动（`LazyRow` 或 `Row` + `horizontalScroll`）；每标签自适应宽度并设最小/最大宽度；超长名称 `maxLines = 1` + `TextOverflow.Ellipsis`。
   - 活动标签高亮（`MaterialTheme.colorScheme` 容器色/指示条），非活动标签弱化；脏点（`TabUiState.dirty`，建议名称左侧 6 dp 圆点）；关闭按钮恒显（复用 `icons/Close.kt`，触摸目标 ≥ 44 dp）（Q-T38-3）。
   - 尾部 “+” 新建按钮（新增 `icons/Add.kt`）：创建并激活未命名标签（Q-T38-2）。
   - 活动标签变化时自动滚动到可见（`LaunchedEffect(activeTabId)` + `scrollTo`/`animateScrollTo`），不做标签切换动画。
   - testTag：`tab_strip`、`tab_<tabId>`、`tab_close_<tabId>`、`tab_dirty_<tabId>`、`tab_new`，供 Compose UI 测试与既有仪器断言选择节点。
   - 无障碍：标签 `contentDescription`（“切换到 <name>”）、`selected` 语义、关闭按钮 “关闭 <name>”、新建 “新建标签页”；标签栏整体可横向滚动说明。
   - 标签数量不设上限（ADR-0005 §6）：只横向滚动，不做溢出菜单、不隐藏标签。

2. **标签动作与关闭状态机**（`MainViewModel`）
   - `newTab()`：`documentHost.appendUntitledTab()`，激活、`attachDraftAutosaveIfMissing`、`publishActive`，焦点回到编辑器但不主动弹键盘。
   - `requestActivateTab(tabId)`：走 `activateSession`；切换前按第 3 节完成 IME/滚动时序；保存中的标签仍拒绝切换（沿用现有守卫）。
   - `requestCloseTab(tabId)`：
     - 非脏标签 → 立即关闭；
     - 脏标签 → 发布一次性 `CloseRequest`（不可变 data class：请求 id、`tabId`、`displayName`、允许的动作 Save/Discard/Cancel），由 UI 弹三选对话框；
     - 同一标签已有未处理的关闭请求、或标签正在保存时，重复请求忽略（防重入）；
     - 关闭非活动标签不改变活动标签（`DocumentSessionHost.close` 已按 `wasActive` 处理，测试覆盖）。
   - 三选行为（ADR-0005 §2）：
     - **取消**：清除请求，标签、草稿、内容、活动标签都不变；
     - **丢弃**：若是活动标签，先**取消**（不是提交）IME 组合，再执行既有 `closeTab` 路径（删除草稿、取消高亮、worker 释放会话、引用计数释放 URI）；
     - **保存**：未命名/只读文档走 M1 的 `ACTION_CREATE_DOCUMENT`（`SaveRequest.SaveAs`），可原地保存的走 `saveDocument`；保存成功后**自动关闭该标签**；另存为被取消 → 中止关闭；保存失败 → 标签保留并显示 M1 既有错误提示。
   - 对话框与保存期间冻结标签栏交互（禁止激活/关闭/新建），保证 `pendingClose` 的标签始终是活动标签，`runSave` 的“只作用于活动标签”前提成立；对话框本身不可被误关导致状态泄漏（点外部/返回键等同“取消”）。
   - 关闭最后一个标签后由 host 自动创建新未命名标签；`closeTab` 现有的高亮重绑、草稿重绑、`activeTabId`/`documentState`/`dirty`/`editHistoryState` 刷新保持不变，并补测试。
   - 关闭活动标签后的新活动标签：编辑器重绑、焦点与 `restartInput` 交给第 3 节；滚动位置取其 `TabViewState`（若为空则 0）。

3. **切换时序与视图状态**（`EditorView` + `MainViewModel`/`MainScreen`）
   - `EditorView` 新增最小公开 API（不改变内部布局算法）：
     - `fun scrollOffsets(): Pair<Float, Float>`：返回当前像素 `scrollX`/`scrollY`；
     - `fun restoreScroll(x: Float, y: Float)`：重绑后按当前内容高度/最大行宽夹取到合法范围并 `invalidate`，不启动 fling/scroller；软换行开启时 `scrollX` 归零；
     - 组合状态查询（`fun isComposing(): Boolean`）或把 `finishComposingText()` 提升为公开，供 ViewModel 判定是否需要提交。
   - 固定顺序（ADR-0005 §3）：提交旧标签 IME 组合 → 读取并写入旧 `DocumentSession.viewState` → `rebindSession(newSession, newDocumentId)` → `restoreScroll`（夹取）→ `restartInput`。若 `rebindSession` 内部已有 `restartInput`，要么把 `viewState` 作为参数传入并在 `restartInput` 前恢复滚动，要么拆出一个“恢复后再 `restartInput`”的路径；不得出现 `restartInput` 之后再改滚动导致的输入法定位错位。
   - “丢弃并关闭”路径：取消组合（`endComposition` 等价路径），不提交旧文本。
   - `MainScreen` 的 `AndroidView.update` 改为按活动 `TabUiState`/`documentId` 重绑，并调用新的滚动恢复入口；`TabViewState` 的读取只在切换回调里做，不在每次重组里覆盖。
   - 重置项（已在 `onDocumentOpened` 中）：Shift 锚点、拖动手柄、浮动菜单、`OverScroller` fling、布局缓存；测试确认不回归。

4. **200 MiB 软提示 UI**（ADR-0005 §6）
   - `MainViewModel` 公开 `memoryPressure: StateFlow<Boolean>`（控制器与迟滞逻辑不变，仍为 200 MiB 触发 / 180 MiB 重置、不阻断打开）。
   - 提示形态（Q-T38-4）：`AlertDialog`，文案含当前总大小与“继续”“管理标签”；“继续”只关闭对话框，不重置迟滞。
   - “管理标签”：`ModalBottomSheet` + `LazyColumn` 列出所有标签（名称、当前大小 MiB、脏点、当前活动标记、关闭按钮、点击切换）；关闭走同一个 `requestCloseTab`，切换走同一个 `requestActivateTab`。
   - 为列表提供数据：`TabUiState` 增加 `byteLength: Long`（`DocumentSession.uiState()` 提供），并更新受影响的 JVM 测试构造。
   - 提示只由 `memoryPressure == true` 触发一次；降到 180 MiB 以下后再次升高才重新提示。

5. **焦点、IME 与输入**
   - 切换后不强制弹出软键盘；切换前键盘可见则保持可见。沿用 `ImeVisibility` 的现有判断，不新增启发式。
   - 关闭活动标签后新活动标签获得焦点；`restartInput` 不得导致输入法上下抖动（记入手测步骤）。
   - 对话框打开时编辑器不接收输入；关闭对话框后按原状态恢复（组合输入已结束）。

6. **资源与图标**
   - `res/values/strings.xml` 与 `res/values-zh-rCN/strings.xml`：新建标签页、关闭、切换到、关闭标签、脏标签对话框（标题/正文/保存/丢弃/取消）、内存提示（标题/正文/继续/管理标签/标签列表标题/尺寸格式）。
   - 新增 `icons/Add.kt`（Material “add” 路径，与现有图标同风格）；复用 `icons/Close.kt`。不新增依赖。

7. **测试**
   - JVM（`app/src/test/.../state/`）：`MainViewModelTabActionsTest` 用假 session 覆盖新建/激活/关闭；三选各分支；保存成功后自动关闭；另存为取消中止关闭；保存失败保留标签；重复关闭与保存中关闭被忽略；对话框期间激活/新建被拒；关闭最后一个自动新建；关闭非活动标签活动不变；`TabUiState.dirty/byteLength` 在编辑/切换/保存后刷新；`request*` 的一次性事件被消费后不重复触发。
   - Compose UI 测试（`app/src/androidTest/`，编译必须通过；有设备时执行）：`TabStripInstrumentedTest` 覆盖新建两个标签、切换后活动高亮与内容、脏点出现、关闭非脏标签、脏标签三选对话框三个按钮、超长名称省略、`+` 新建、活动标签自动滚动可见、内存提示出现与“管理标签”列表。
   - `EditorView` 仪器测试：两个真实 `UniffiEditorSession` 交替切换后 `scrollX/scrollY` 按标签恢复并夹取；组合输入中切换先提交旧文本、新标签无下划线残留；`restartInput` 后输入进入新会话；关闭活动标签后新标签可继续输入。
   - 修正既有仪器断言：`EditorScreenTest`、`DraftRecoveryInstrumentedTest` 等依赖 `onNodeWithText("untitled.txt")` 的用例改用 `tab`/`title` testTag 或 `onAllNodesWithText(...)[0]`，不得因标签栏重复节点而失效。
   - 手测（真机，至少一款中端机）：新建/切换/关闭；脏标签三选的三条路径（含未命名标签的 SAF 另存为、取消、失败）；中文拼音组合输入中切换；横屏；软换行开/关后切换滚动恢复；连续关闭到只剩一个标签；200 MiB 提示（可用测试专用调试入口构造小阈值，不进入发布构建）。
   - 基准/耗时：记录两个 10 MB 标签 `activate → 首帧` 的耗时（`System.nanoTime` + `Log` 或 tracing）；正式基准与 A1–A3 归 T-0025。无设备时列阻塞。

8. **文档**
   - `architecture.md` §3.1（`TabViewState` 归属与切换顺序）、§3.3（`EditorView` 新滚动 API 与重绑时序）。
   - `CHANGELOG.md`：多标签栏、关闭脏标签三选、200 MiB 软提示（用户可见行为）。
   - `tasks/backlog.md` 的 T-0038 条目链接本任务单；`ui/` 目录补 `README.md`（若该目录尚无）。
   - 本任务单的验证记录与交接记录。

### 不包含

- 多草稿保存/恢复、工作区文件、标签顺序持久化、启动恢复标签集合（T-0039）。
- 标签拖动重排、固定、分组、多窗口、标签搜索、溢出菜单。
- 新建“带文件名”的文件（ADR-0005 §8 的命名对话框 + SAF 创建）：本任务只做 “+” 未命名标签，带名新建见 Q-T38-2。
- 工作区/文件树、全局搜索、查找替换、设置页、主题、外部文件变化检测、文件对比。
- 标签切换动画、共享元素转场。
- 后台标签内容预热或预读（Q18 保持惰性）。
- 跨标签撤销预算、共享 `SyntaxEngine`、高亮取消/释放（T-0037 已做）。
- 新增第三方依赖；修改包名、权限、签名配置。
- 顺带修复与本任务无关的 M1 规范问题。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - 关闭状态机：三种选择、保存成功/取消/失败、重复点击、保存中关闭、关闭非活动标签、关闭最后一个、对话框期间操作被拒。
  - 标签动作：`newTab` 分配 `tabId`/`documentId` 并激活；`requestActivateTab` 调用 host 且只发布一次切换；`TabUiState` 脏点与大小刷新。
  - 提示：`memoryPressure` 流转到 UI 状态一次；管理列表数据与关闭/切换回调。
- **仪器**：`./gradlew :app:compileDebugAndroidTestKotlin`（必须通过）；有设备时 `./gradlew :app:connectedDebugAndroidTest`
  - `TabStripInstrumentedTest` 及 `EditorView` 切换/滚动/IME 用例；既有断言修正后全绿。
- **手测**：上面第 7 节列出的真机用例，逐条记录结果；无设备时写入“阻塞”，不填“通过”。
- **基准**：两个 10 MB 标签切换耗时（目标：无可感知卡顿，且不触发全文重排/重新解析）；正式数值归 T-0025。

## 待确认/已确认

- [ ] **Q-T38-1 标签栏位置与单标签可见性**：
  - [ ] 推荐：固定放在 `TopAppBar` 下方，**始终可见**（单标签时也显示，“+” 入口可发现）；高度 44 dp。
  - [ ] 备选：只在标签数 ≥ 2 时显示，新建入口放到 `MoreMenuButton`。
- [ ] **Q-T38-2 新建入口与“带名新文件”的边界**：
  - [ ] 推荐：本任务 “+” 只创建未命名标签；带文件名的新文件（ADR-0005 §8）留到 T-0039 或候选任务 T-0053。
  - [ ] 备选：本任务实现命名对话框 + `ACTION_CREATE_DOCUMENT`（范围与测试量显著增加）。
- [ ] **Q-T38-3 关闭按钮与脏点样式**：
  - [ ] 推荐：关闭按钮恒显（触摸目标 ≥ 44 dp），脏点在名称左侧 6 dp。
  - [ ] 备选：仅活动标签显示关闭按钮；脏点替换关闭按钮（需点击两次才关闭）。
- [ ] **Q-T38-4 200 MiB 软提示形态**：
  - [ ] 推荐：`AlertDialog`（继续 / 管理标签）+“管理标签”打开 `ModalBottomSheet` 列表。
  - [ ] 备选：对话框只提供“继续”，管理入口复用标签栏滚动到末尾（不做 sheet）。
- [ ] **Q-T38-5 切换时保存哪些视图状态**：
  - [ ] 推荐：仅 `scrollX`/`scrollY`（ADR-0005 §3；M2 无折叠，`TabViewState` 不改结构）。
  - [ ] 备选：追加 `firstVisibleVisualRow`（字号/软换行变化后更稳，但需新增字段与测试）。
- [ ] **Q-T38-6 关闭脏标签的“保存”遇 SAF**：
  - [ ] 推荐：未命名/只读标签走 `ACTION_CREATE_DOCUMENT`，成功后自动关闭；取消或失败中止关闭并显示 M1 既有错误；对话框/保存期间冻结标签栏。
  - [ ] 备选：关闭流程只允许原地保存，未命名标签提示“请先另存为”（关闭中止）。
- [ ] **Q-T38-7 无设备验证**：按 Q32，仪器测试只编译；切换耗时、IME/滚动手测列“阻塞”，不勾选依赖设备的验收项。

## 验收标准

- [ ] **V1 标签栏功能**：新建未命名标签、点击切换、关闭按钮、活动高亮、脏点、超长名省略、活动标签自动滚动可见；标签数不设上限，只横向滚动。
  - JVM + `TabStripInstrumentedTest`（有设备时执行）。
- [ ] **V2 关闭脏标签三选**：取消不改任何状态；丢弃删除草稿并关闭；保存成功后落盘并关闭；另存为取消中止关闭；保存失败保留标签并显示错误。
  - JVM `MainViewModelTabActionsTest` 覆盖全部分支；真机手测未执行前不勾选设备相关断言。
- [ ] **V3 关闭生命周期与防重入**：关闭最后一个标签后自动出现新的未命名标签；关闭非活动标签不改变活动标签；保存中关闭被拒绝；重复点击关闭/三选按钮不产生二次关闭或状态泄漏；对话框期间激活/新建被拒。
  - JVM 覆盖；`DocumentSessionHost` 既有行为不回归。
- [ ] **V4 切换时序**：组合输入中切换先提交旧标签文本、不丢字、新标签无组合下划线；`scrollX/scrollY` 按标签保存/恢复并按内容夹取；`restartInput` 后输入进入新会话；Shift 锚点/手柄/菜单/fling 重置。
  - 仪器用例（有设备时执行）；无设备时只编译并在“阻塞”记录。
- [ ] **V5 切换无整库重排**：两个 10 MB 标签交替切换的 `activate → 首帧` 耗时记录在任务单；不出现全文重排/重新解析（复用 T-0037 的取消/释放路径，不新增全文操作）。
  - 真机耗时记录；无法执行时列阻塞，不勾选。
- [ ] **V6 内存软提示**：达到 200 MiB 出现一次提示，降到 180 MiB 以下重置；提示不阻断打开/编辑；“管理标签”可切换与关闭标签；“继续”后不重复弹窗。
  - JVM（小阈值注入）+ 真机/仪器（调试入口）。
- [ ] **V7 M1 无回归**：启动直接显示 `untitled.txt`（A0）、单标签打开/保存/草稿恢复/高亮/软换行/行号/中英文 IME 行为不变；标签栏不遮挡编辑器内容与底栏。
  - 真机手测逐项记录。
- [ ] **V8 M2-A3 标签页测试**：标签栏页面的 Compose UI 测试通过（新建/切换/关闭/三选/提示）；无设备时记录为阻塞。
  - `TabStripInstrumentedTest` 执行结果。
- [ ] **V9 完成定义**：`./gradlew :app:ktlintCheck`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug`、`./gradlew :app:compileDebugAndroidTestKotlin` 通过；中英文案齐全；`CHANGELOG.md`、`architecture.md`、`backlog.md` 已更新；任务单附实际命令与结果摘要。

## 计划

1. **`EditorView` 滚动读写与重绑时序**：新增 `scrollOffsets()`/`restoreScroll()`（含夹取与软换行归零）、组合状态查询；把 `restartInput` 移到滚动恢复之后；先写仪器/单元可验证的测试。
2. **`TabUiState` 扩展**：增加 `byteLength`（及管理列表需要的字段），更新 `DocumentSession.uiState()` 与既有 JVM 测试。
3. **关闭状态机**：`CloseRequest`、`requestCloseTab`/`confirmClose`、保存成功后关闭、对话框期间冻结、防重入；JVM 测试先行。
4. **标签动作**：`newTab()`、`requestActivateTab()`，切换时读写 `TabViewState`；保持保存中守卫。
5. **标签栏 UI**：`TabStrip` + `+` + 关闭按钮 + 脏点 + testTag + 无障碍语义；接入 `MainScreen`（替代仅标题的顶部区，测试 tag 迁移）。
6. **关闭对话框与内存提示 UI**：三选 `AlertDialog`、200 MiB `AlertDialog` + 管理标签 `ModalBottomSheet`；中英文案与新增 `icons/Add.kt`。
7. **验证与文档**：补齐 JVM/Compose UI 测试、修正既有仪器断言、记录真机手测与切换耗时（无设备则列阻塞）、更新 `architecture.md`/`CHANGELOG.md`/`backlog.md`。

## 阻塞

- **无真机/模拟器（Q32）**：切换耗时、IME 组合切换、滚动恢复、内存提示的手测与 `connectedDebugAndroidTest` 无法执行；仪器测试只做到编译通过，V4/V5/V7/V8 的设备断言不勾选。
- **T-0024 未落地**：Compose UI 测试骨架尚未创建，本任务沿用现有 `createAndroidComposeRule`/`createComposeRule` 基础；M2-A3 的整套流程测试仍依赖 T-0024。
- 未发现其他技术阻塞。

## 交接记录

- 日期：2026-12-08（起草）
- 分支与提交：草稿提交在 `docs/m2-t38-draft-tab-strip-task`
- 已完成：任务单起草、现状核对、范围与验收标准拆分、Q-T38-1..7 待确认项
- 未完成：未领取；未实现任何代码
- 测试结果：未运行（本任务只有文档改动）
- 下一步建议：人类确认 Q-T38-1..6 后，由实现 agent 领取并创建 `feat/m2-t38-tab-strip`
