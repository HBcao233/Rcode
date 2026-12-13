# 任务：编辑器视图收尾（重构 12/12）

- **ID**：T-0085
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Pending
- **负责人**：未领取
- **分支**：`refactor/t85-editor-finalize`（计划）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorViewTestHooks.kt`、`README.md`；改 `EditorView.kt`、
  `EditorScrollController.kt`；按 Q-T85-4 可能改
  `EditorSelectionController.kt` 一处调用）
- **相关 skill**：editor-rendering、testing-qa、task-handoff

## 背景

T-0074…T-0084 已完成：字段分组、`EditorViewHost` 接缝、布局、渲染、
命中测试、滚动、选区、剪贴板、指针输入、键盘与 IME、文档绑定与外观
都已成为独立控制器。本任务是 §4.8 的最后一步。

`main`（`a5e79e2`）实测：`EditorView.kt` **819** 行、`private fun`
**2**（`openSoftKeyboard`、`isRowDrawn`）、`override fun` **26**、
`override val` **20**、`internal` 成员 **54**、`rg -c ForTest`
**32** 行。
`internal` 成员分解：`InputConnection` 用的 11 个 IME 委派、2 个滚动
偏移属性、41 个 test hook 方法。

视图里仍有三类不属于“构造 + 组装 + host 实现 + 一行委派”的代码：

- **test hook**：41 个方法 + 3 个测试专用属性（`firstVisibleLine`、
  `scrollXPixels`、`scrollYPixels`）只在 `app/src/androidTest` 使用，
  却占了视图约 200 行（含 KDoc 与空行）。
- **KDoc 冗余**：16 个字段/控制器的多段说明与类头说明，职责已可由
  模块 README + 控制器自身 KDoc 承载。
- **可见性欠账**（§4.8）：`EditorScrollController` 的
  `contentHeight`/`clampScrollOffsets`/`revealCaretHorizontally` 仍为
  public，`maxScrollX`/`maxScrollY` 只被视图 test hook 使用。

**起草时的事实修正**：§4.8 写的“32 个 test hook”只统计了名字带
`ForTest` 的成员；真正只服务测试的是 **41 个方法 + 3 个属性 = 44 个
成员**。§4.8 的“终态 ≤ 300 行”按实测不可达（见 Q-T85-2），需要人类
在 Q-T85-2 中裁决目标值。

- 上游：T-0084（`EditorDocumentBinder`/`EditorAppearance` 已把最后
  两个控制器抽出；`applyHighlightedVersion` 的公共委派留在视图）。
- 下游：完成后解除 T-0073 的阻塞（其缺陷定位依赖控制器分离完成）。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；单分支单提交；提交前
  `:app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug` 通过。
- 测试欠账：§4.8 建议在 T-0085 或单独 `chore` 补
  `EditorLayoutController`/`EditorRenderer` 的假 host 单测，见
  Q-T85-6。

## 范围

### 包含

1. 新增 `editor/EditorViewTestHooks.kt`（按 Q-T85-1 的方案），把下列
   **44 个成员逐字搬入**，方法体与签名不变，androidTest 调用点与
   import 不变（Q-T85-1 方案 A）：

   - 视口/滚动：`scrollXPixels`、`scrollYPixels`、
     `scrollOffsetsForTest`、`scrollContentForTest`、
     `maxScrollXPixels`、`maxScrollYPixels`、`firstVisibleLine`
   - 布局/排版：`visibleTextAt`、`visibleRowTextAt`、
     `visualRowCountForTest`、`softWrapEnabledForTest`、
     `rowTopForTest`、`cachedLayoutCount`、`visibleRowsForTest`、
     `textOriginXPixels`、`lineNumberLabelForTest`
   - 字体/行号/配色：`lineHeightPx`、`textSizeSpForTest`、
     `lineNumbersVisibleForTest`、`gutterWidthPixels`、
     `caretScreenXPixels`、`colorsForTest`
   - 光标/选区：`moveCaretForTest`、`longPressForTest`、
     `selectionForTest`、`isComposingForTest`、
     `selectionRowCountForTest`、`handleKindsForTest`、
     `handleCenterForTest`、`handleScreenXForTest`、
     `dragHandleForTest`、`dragSelectionToForTest`、
     `endSelectionDragForTest`、`isSelectionDraggingForTest`
   - 剪贴板/菜单：`copySelectionForTest`、`pasteForTest`、
     `isSelectionMenuShowingForTest`、`selectionMenuRootViewForTest`、
     `isSelectionMenuOutsideTouchableForTest`
   - 输入/键盘：`keyboardShowCountForTest`、
     `recordKeyboardAtWindowFocusLossForTest`
   - 高亮：`drawnRunCountForTest`、`highlightedVersionForTest`、
     `highlightRunsForTest`

   行号基线（`a5e79e2`）：属性 551–561，hook 区 563–745 与
   806–815。实现前重测。

2. `EditorView` 删除上述 44 个成员与它们的两处 `region` 标记，删除
   `isRowDrawn`（移入 hooks 文件，见 Q-T85-7），改为实现 hooks 接口：
   每个访问器一行 `override`，指向原私有字段。视图不再出现任何
   `?ForTest`/测试专用成员。

3. 按 Q-T85-2 压缩 `EditorView.kt` 的 KDoc：类头保留不变式与哪条
   ADR 生效；16 个字段/控制器各留一句“职责 + 声明顺序原因”，其余
   细节移入 `editor/README.md`。不改变任何代码语句。

4. 按 Q-T85-4 收窄 `EditorScrollController` 的可见性：新增
   `revealCaret()` 组合 `contentHeight()` + `clampScrollOffsets()` +
   `revealCaretHorizontally()`；`contentHeight`/`revealCaretHorizontally`
   收 private；`clampScrollOffsets` 保持 internal（布局控制器的回调
   lambda 在视图构造中调用它）；`maxScrollX`/`maxScrollY` 收 internal
   （只剩 hooks 与类内使用）；类内其余多余 `public` 一律去掉。

5. 新增 `editor/README.md`（中文，按 `ui/README.md` 的风格）：职责
   一句话、`EditorView` 与 16 个字段的装配顺序、状态所有权（哪个状态
   持有者归谁写）、控制器边界（谁能 import 什么）、绘制约束（`onDraw`
   不调 FFI、不分配、只画缓存）、test hook 约定（只在 androidTest
   用，不得从 `ui/`/`state/` 调用）。

6. 更新 `backlog.md` §4.8：本任务行填入任务单文件名、分支、收敛后
   的范围；把“32 个 test hook”改为实测值。若 Q-T85-2 获批修改目标
   行数，同步改 §4.8 的“终态”句与目标结构表。

### 不包含

- 不改任何用户可见行为；不新增/修改测试文件（Q-T85-6 若批准并入
  则另计）；不修 T-0073。
- 不改 `ui/`、`state/`、`platform/`、`app/src/test`、
  `app/src/androidTest`；不改 Rust/FFI；不改包名；不新增依赖。
- 不改其它控制器的方法体（唯一例外是 Q-T85-4 批准的
  `EditorSelectionController.refreshSelectionVisual` 4 行 → 1 行
  `scroll.revealCaret()`）。
- 不把 `applyHighlightedVersion` 移出视图（Q-T85-5）。
- 不新增 ADR：本任务不改变分层，只做成员搬家与可见性收窄。

## 测试方案

- 编译与静态检查（必须全绿，命令写入交接记录）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：全套 ≥ **535** 例（T-0084 基线），0 failures / 0 errors /
    0 skipped。
  - 仪器（Q32：无设备，只编译）：10 个 `app/src/androidTest` 文件
    依赖 test hook，编译通过即证明签名与可见性未破；不声称执行
    通过。
- 人工核对：`git diff -w` 逐 hunk 确认只有成员搬家、访问器、可见性
  关键字与 KDoc；`git diff --stat` 确认 forbidden 目录为空。
- 性能：不新增基准；本任务不新增分配、FFI 或跨线程。
- 行数基线：V3 记录 `wc -l`、`rg -c 'private fun'`、
  `override fun`、`override val`、`rg -c 'ForTest'` 前后对比。

## 待确认/已确认

- [ ] **Q-T85-1 test hook 的归位方式**：
  - 背景：44 个成员分布在 androidTest 的 10 个文件中，以
    `view.colorsForTest()` 形式调用；§4.8 要求“签名不变，
    androidTest 直接调用”。
  - 推荐 A：新增
    `interface EditorViewTestHooks`（同包），44 个成员作为带默认实现
    的成员搬入，**全部声明为 `internal`**；接口声明 10 个 `internal`
    抽象属性（`paintForTests`、`layoutForTests`、
    `selectionInteractionForTests`、`inputForTests`、`scrollForTests`、
    `geometryForTests`、`selectionForTests`、`clipboardForTests`、
    `menuForTests`、`sessionForTests`），`EditorView` 各一行 override
    指向现有私有字段。注意：接口本身不能是 `internal`（`EditorView`
    是 public，Kotlin 不允许 public class 继承 internal supertype），
    所以用“public 接口 + internal 成员”保持模块外不可调用。继承
    成员不需要 import，androidTest 零改动；`internal` 成员对
    androidTest 可见（现有 `internal` 成员已被调用）。
  - 备选 A2：把 `EditorView` 与接口都改成 `internal`（全仓库单模块，
    androidTest 有 friend 访问）；少一个公开类型，但改了视图可见性。
  - 备选 B：同包的 `internal fun EditorView.xyzForTest()` 扩展函数；
    需要在 10 个 androidTest 文件补 `import`（调用表达式不变），
    视图侧只需把 10 个字段改 `internal`，外表面更小。
  - 备选 C：保留成员、方法体委托到新类；仍有 44×2 行，达不到行数
    目标。不推荐。

- [ ] **Q-T85-2 `EditorView.kt` 的目标行数**：
  - 背景：§4.8 终态写“≤ 300 行”。实测当前 819 行；去掉注释与空行
    为 436 行，其中 44 个 hook 占 144 行。移出 hook 后非空约 292 行，
    加空行与保留的 KDoc 约 620 行。即使删掉全部 KDoc 与空行也刚好
    ≈ 300，且仍需保留 46 个 `override`、11 个 IME 委派与 16 个字段
    （5 个状态持有者 + 11 个控制器）。300 行不可达。
  - 推荐：目标改为 **≤ 500 行**。可达路径：hook 移出（−200）、
    字段/控制器 KDoc 压缩（−70~100）、类头与 IME 段 KDoc 压缩
    （−40~50），预计 460–520；V3 写入实测值。
  - 备选：维持 ≤ 300，需删掉全部 KDoc/空行，并把 11 个 IME 委派改为
    `EditorInputConnection` 直连 `EditorKeyInputController`、公开
    setter 改由调用方持有控制器；改动面扩大到 `ui/`，文档全丢。
    不推荐。

- [ ] **Q-T85-3 测试专用属性是否一并移出**：
  - 背景：`firstVisibleLine` 是 public val，`scrollXPixels`/
    `scrollYPixels` 是 internal val，三者只被 androidTest 使用
    （`rg` 在 `app/src/main` 除视图外 0 命中）。
  - 推荐：三者一并移入 hooks 接口；`firstVisibleLine` 的有效可见性
    降为 internal。调用点不变。
  - 备选：保留 `firstVisibleLine` 在视图（3 行），因为它曾被文档描述
    为无障碍滚动描述的输入（当前无使用者）。

- [ ] **Q-T85-4 `EditorScrollController` 可见性收窄口径**：
  - 背景（§4.8 可见性欠账）：`contentHeight`/`clampScrollOffsets`/
    `revealCaretHorizontally` 被 `EditorSelectionController` 与布局
    回调使用；`maxScrollX`/`maxScrollY` 只被视图 hooks 与类内使用。
  - 推荐：在滚动控制器内新增 `fun revealCaret()`（依次
    `contentHeight()`、`clampScrollOffsets()`、`revealCaretHorizontally()`、
    `clampScrollOffsets()`，与今天 `refreshSelectionVisual` 的四行等价），
    选区控制器改调它；`contentHeight`/`revealCaretHorizontally` 收
    private；`clampScrollOffsets` 留 internal（视图构造给布局控制器的
    lambda 仍调用）；`maxScrollX`/`maxScrollY` 收 internal。其余成员
    去 `public`（类已是 `internal`）。
  - 备选：布局控制器的 `clampScrollOffsets` lambda 改成
    `onWindowChanged`，由控制器自己注册回调；会把构造顺序约束扩散到
    布局控制器，收益只是把 `clampScrollOffsets` 也收 private。
  - 需同时确认：允许把 T-0080“逐字搬移”的选区控制器改动 4 行 →
    1 行（行为等价，V9 需逐条说明）。

- [ ] **Q-T85-5 `applyHighlightedVersion` 的归宿**：
  - 背景：`MainScreen.kt:478` 调用 `EditorView.applyHighlightedVersion`
    （T-0084 备注留给本任务）。
  - 推荐：保留为 1 行委派（`renderer.applyHighlightedVersion`），
    在 README 标注“高亮完成的唯一公共入口”；不把 `EditorRenderer`
    暴露给 `ui/`。
  - 备选：让 `MainScreen` 直接调用渲染器；需要把 renderer 提升为视图
    公开属性，破坏封装，不推荐。

- [ ] **Q-T85-6 假 host 单测（`EditorLayoutController`/
  `EditorRenderer`）是否并入**：
  - 背景：§4.8“测试欠账”建议在 T-0085 或单独 `chore` 任务补。
  - 推荐：另立 `chore` 任务（本任务已有约 250 行搬移 + README，
    且 §4.8 约定本系列“不新增测试”）；本任务行只登记该欠账。
  - 备选：并入本任务，新增两个假 host 单测（约 +200 行）、JVM 用例
    数上升；需要人类同意扩大范围。

- [ ] **Q-T85-7 视图剩余 `private fun` 的处置**：
  - 背景：`isRowDrawn` 只服务两个 hook，可以进 hooks 文件；
    `openSoftKeyboard` 是 `showKeyboard()`（host 成员）的实现，必须
    接触 `InputMethodManager` 与 `View`。
  - 推荐：`isRowDrawn` 移入 hooks 文件（带默认实现的私有成员，Kotlin
    2.2 支持）；视图保留 `openSoftKeyboard` 一个 `private fun`，
    V2 写“private fun = 1”。不新增 host 原语。
  - 备选：给 `EditorViewHost` 加 `showSoftInput()` 原语并把 5 行搬进
    指针/键盘控制器，`private fun = 0`；但会改 host 接口并挪动 IME
    行为，收益仅 5 行。

## 验收标准

- [ ] **V1** 新增 `editor/EditorViewTestHooks.kt`，含范围 §1 的 44 个
  成员与 10 个访问器（Q-T85-1 的 public 接口 + internal 成员形态）；
  `git diff --stat` 中 `app/src/androidTest` 为空（方案 A）。
- [ ] **V2** `EditorView.kt`：`private fun` = **1**
  （`openSoftKeyboard`）；不存在 `ForTest`；不存在
  `visibleTextAt`/`visibleRowTextAt`/`cachedLayoutCount`/
  `lineHeightPx`/`gutterWidthPixels`/`textOriginXPixels`/
  `caretScreenXPixels`/`selectionForTest`/`firstVisibleLine` 等测试专用
  成员；`rg -n 'Canvas|MotionEvent|GestureDetector|Paint'` 只在
  import 与 `onDraw`/`onTouchEvent`/`onGenericMotionEvent` 的委派行
  命中。
- [ ] **V3** 指标写入“实现记录”：`wc -l EditorView.kt` ≤ Q-T85-2 的
  目标值；`override fun`/`override val` 与基线差异逐项解释（预期
  +10 个 hooks 访问器 `override val`）；新文件行数。
- [ ] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件开头的
  hooks 接口、视图的删除/新增访问器、可见性关键字、KDoc 压缩、
  Q-T85-4 的一处调用；无条件、顺序或逻辑改写。
- [ ] **V5** `git diff --stat` 中 `ui/`、`state/`、`platform/`、
  `app/src/test`、`app/src/androidTest` 为空；`EditorViewport.kt`、
  `EditorInputConnection.kt`、`EditorInputHandler.kt`、
  `EditorPointerController.kt`、`EditorKeyInputController.kt`、
  `EditorClipboardController.kt`、`EditorHitTester.kt`、
  `EditorLayoutController.kt`、`EditorDocumentBinder.kt`、
  `EditorAppearance.kt` 无改动。
- [ ] **V6** 四条 gradle 命令全部 `BUILD SUCCESSFUL`，命令与结果摘要
  写入“交接记录”。
- [ ] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures / 0
  errors / 0 skipped。
- [ ] **V8** 单个提交，信息形如
  `refactor(editor): finalize the EditorView and move the test hooks
  (T-0085)`；在 `refactor/t85-editor-finalize` 上；无 `CHANGELOG.md`
  改动。
- [ ] **V9** Q-T85-4 的 `revealCaret()` 与今天 `refreshSelectionVisual`
  的滚动分支逐句等价（列出 4 条调用及顺序）；`git diff -w` 中滚动/
  选区两处改动只此一处。
- [ ] **V10** `editor/README.md` 存在且含范围 §5 的六部分；文件表
  覆盖 §4.8 目标结构的 15 个文件（含 hooks），其余 27 个文件按
  “状态持有者 / 几何与排版 / 输入与命中 / 文档类型”四类归组
  （`editor/` 共 41 个文件）。
- [ ] **V11** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

1. 重测基线：行数、`private fun`、override、`internal` 成员、44 个
   hook 的行号与依赖字段（`paint`/`layout`/`sel`/`input`/`scroll`/
   `layoutController`/`selection`/`clipboard`/`selectionMenu`），写入
   任务单。
2. 新建 `EditorViewTestHooks.kt`：先落 10 个访问器与 `isRowDrawn`，
   再按范围 §1 的表逐块搬 44 个成员（逐字，只改接收者）。
3. `EditorView` 实现接口、删 44 个成员与两处 region、删 `isRowDrawn`；
   编译确认签名与 androidTest 兼容。
4. 按 Q-T85-2 压缩视图 KDoc（先字段/控制器，再类头与 IME 段）；
   `wc -l` 对目标。
5. 按 Q-T85-4 加 `revealCaret()`、改选区控制器一处、收窄可见性；
   核对 V9 的 4 条调用顺序。
6. 写 `editor/README.md`；自查 V1–V5、V9、V10。
7. 跑 V6 的四条命令；更新本任务单与 `backlog.md`；写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
- **起草时 Q-T85-1…7 待确认**：状态为 Pending，确认后才能领取。

## 交接记录

- 日期：2026-12-13 19:42
- 分支与提交：未领取
- 已完成：任务单起草；`backlog.md` §4.8 条目更新
- 未完成：全部实现
- 测试结果：未运行
- 下一步建议：人类先回答 Q-T85-1、Q-T85-2（其余可随实现确认），
  再把状态改为 Ready
