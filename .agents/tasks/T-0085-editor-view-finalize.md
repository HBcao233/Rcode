# 任务：编辑器视图收尾（重构 12/12）

- **ID**：T-0085
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t85-editor-finalize`（实现分支）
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
  Q-T85-6；已在本任务范围 §7 补齐。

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

7. 按 Q-T85-6 补两个假 host JVM 单测：
   `app/src/test/.../EditorLayoutControllerTest.kt`（取窗窗口与
   `MAX_VIEWPORT_LINES` 夹取、gutter/行号同步、版本上报、尺寸变更、
   窗口重排）与 `EditorRendererTest.kt`（高亮版本门控、单次
   `viewport` 刷新、run 重建）；新增 `FakeEditorViewHost`，并给
   `FakeEditorSession` 加 `viewportCalls` 记录。`app/build.gradle.kts`
   打开 `unitTests.isReturnDefaultValues`（原因见“实现记录”）。

### 不包含

- 不改任何用户可见行为；不修 T-0073。
- 除范围 §7 的两个测试类、`FakeEditorViewHost` 与
  `FakeEditorSession.viewportCalls` 外，不改其它测试文件；不改
  `ui/`、`state/`、`platform/`、`app/src/androidTest`；不改 Rust/FFI；
  不改包名；不新增依赖（Robolectric 属依赖审批，本任务不用）。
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
- 回归证据：
  - JVM：全套 ≥ **555** 例（T-0084 基线 535 + 本任务 20 个假 host
    用例），0 failures / 0 errors / 0 skipped。
  - 仪器（Q32：无设备，只编译）：10 个 `app/src/androidTest` 文件
    依赖 test hook，编译通过即证明签名与可见性未破；不声称执行
    通过。
- 人工核对：`git diff -w` 逐 hunk 确认只有成员搬家、访问器、可见性
  关键字与 KDoc；`git diff --stat` 确认 `ui/`、`state/`、`platform/`
  与 `app/src/androidTest` 为空（`app/src/test` 只新增范围 §7 的文件）。
- 性能：不新增基准；本任务不新增分配、FFI 或跨线程。
- 行数基线：V3 记录 `wc -l`、`rg -c 'private fun'`、
  `override fun`、`override val`、`rg -c 'ForTest'` 前后对比。

## 待确认/已确认

- [x] **Q-T85-1 test hook 的归位方式**：
  - 背景：44 个成员分布在 androidTest 的 10 个文件中，以
    `view.colorsForTest()` 形式调用；§4.8 要求“签名不变，
    androidTest 直接调用”。
  - 新增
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

- [x] **Q-T85-2 `EditorView.kt` 的目标行数**：
  - 背景：§4.8 终态写“≤ 300 行”。实测当前 819 行；去掉注释与空行
    为 436 行，其中 44 个 hook 占 144 行。移出 hook 后非空约 292 行，
    加空行与保留的 KDoc 约 620 行。即使删掉全部 KDoc 与空行也刚好
    ≈ 300，且仍需保留 46 个 `override`、11 个 IME 委派与 16 个字段
    （5 个状态持有者 + 11 个控制器）。300 行不可达。
  - 目标改为 **≤ 500 行**。可达路径：hook 移出（−200）、
    字段/控制器 KDoc 压缩（−70~100）、类头与 IME 段 KDoc 压缩
    （−40~50），预计 460–520；V3 写入实测值。

- [x] **Q-T85-3 测试专用属性是否一并移出**：
  - 背景：`firstVisibleLine` 是 public val，`scrollXPixels`/
    `scrollYPixels` 是 internal val，三者只被 androidTest 使用
    （`rg` 在 `app/src/main` 除视图外 0 命中）。
  - 三者一并移入 hooks 接口；`firstVisibleLine` 的有效可见性
    降为 internal。调用点不变。

- [x] **Q-T85-4 `EditorScrollController` 可见性收窄口径**：
  - 背景（§4.8 可见性欠账）：`contentHeight`/`clampScrollOffsets`/
    `revealCaretHorizontally` 被 `EditorSelectionController` 与布局
    回调使用；`maxScrollX`/`maxScrollY` 只被视图 hooks 与类内使用。
  - 在滚动控制器内新增 `fun revealCaret()`（依次
    `contentHeight()`、`clampScrollOffsets()`、`revealCaretHorizontally()`、
    `clampScrollOffsets()`，与今天 `refreshSelectionVisual` 的四行等价），
    选区控制器改调它；`contentHeight`/`revealCaretHorizontally` 收
    private；`clampScrollOffsets` 留 internal（视图构造给布局控制器的
    lambda 仍调用）；`maxScrollX`/`maxScrollY` 收 internal。其余成员
    去 `public`（类已是 `internal`）。
  - 允许把 T-0080“逐字搬移”的选区控制器改动 4 行 →
    1 行（行为等价，V9 需逐条说明）。

- [x] **Q-T85-5 `applyHighlightedVersion` 的归宿**：
  - 背景：`MainScreen.kt:478` 调用 `EditorView.applyHighlightedVersion`
    （T-0084 备注留给本任务）。
  - 保留为 1 行委派（`renderer.applyHighlightedVersion`），
    在 README 标注“高亮完成的唯一公共入口”；不把 `EditorRenderer`
    暴露给 `ui/`。

- [x] **Q-T85-6 假 host 单测（`EditorLayoutController`/
  `EditorRenderer`）是否并入**：
  - 并入本任务，新增两个假 host 单测（约 +200 行）、JVM 用例
    数上升。落地时给 `app/build.gradle.kts` 打开
    `unitTests.isReturnDefaultValues`：状态持有者在构造期就碰
    `Paint`/`Path`/`RectF`/`TypedValue`/`DisplayMetrics`，JVM 无
    Robolectric 时抛 “Stub!”；不新增依赖（Robolectric 需审批且要
    联网）。详见“实现记录 → 补齐 Q-T85-6”。

- [x] **Q-T85-7 视图剩余 `private fun` 的处置**：
  - 背景：`isRowDrawn` 只服务两个 hook，可以进 hooks 文件；
    `openSoftKeyboard` 是 `showKeyboard()`（host 成员）的实现，必须
    接触 `InputMethodManager` 与 `View`。
  - `isRowDrawn` 移入 hooks 文件（带默认实现的私有成员，Kotlin
    2.2 支持）；视图保留 `openSoftKeyboard` 一个 `private fun`，
    V2 写“private fun = 1”。不新增 host 原语。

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
- [ ] **V5** `git diff --stat` 中 `ui/`、`state/`、`platform/` 与
  `app/src/androidTest` 为空；`app/src/test` 只含范围 §7 的新增文件与
  `FakeEditorSession` 的记录属性；
  `EditorViewport.kt`、
  `EditorInputConnection.kt`、`EditorInputHandler.kt`、
  `EditorPointerController.kt`、`EditorKeyInputController.kt`、
  `EditorClipboardController.kt`、`EditorHitTester.kt`、
  `EditorLayoutController.kt`、`EditorDocumentBinder.kt`、
  `EditorAppearance.kt` 无改动。
- [ ] **V6** 四条 gradle 命令全部 `BUILD SUCCESSFUL`，命令与结果摘要
  写入“交接记录”。
- [ ] **V7** `testDebugUnitTest` 用例数 ≥ **555**（535 + 20）、0
  failures / 0 errors / 0 skipped。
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
- [ ] **V12** Q-T85-6 落地：新增 `EditorLayoutControllerTest`（14 例）、
  `EditorRendererTest`（6 例）与 `FakeEditorViewHost`；测试只经
  `EditorViewHost` 触碰平台，不构造 `View`；`isReturnDefaultValues`
  的开启原因与实测（去掉后 6/6 渲染器用例 RuntimeException）写入
  “实现记录”。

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
7. 按 Q-T85-6 补假 host 单测，再跑 V6 的四条命令（用例数计入 V7）。
8. 更新本任务单与 `backlog.md`；写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。

## 实现记录

### 基线（领取时重测，`3694e72`）

- `wc -l EditorView.kt` = **819**；`private fun` = **2**；
  `override fun` = **26**；`override val` = **20**；
  `internal` 成员 = **54**；`rg -c ForTest` = **32**。
- 44 个测试成员的行号：属性 551–561；hook 区 564–745
  （`// region test hooks (T-0031)` 在 667）；尾部三块 806–816。

### 事实修正：Q-T85-1 的“public 接口 + internal 成员”不可编译

- Kotlin 不允许接口成员带 `internal`：编译器报
  `Modifier 'internal' is not applicable inside 'interface'`（44 个 hook + 10 个
  访问器全部报错）。项目内已有的 `internal` 成员都在 class/object 上，没有可
  照抄的先例。
- 退路都不可行：public 接口成员不能暴露 internal 类型（9 个持有者/控制器与
  `SelectionHandleKind`/`SelectionHandleCenter`/`HighlightRun` 都是 internal）；
  `EditorView` 已继承 `View`，抽象类单继承不可用；把 12 个类型改 public 会扩大
  API，与 §4.8 的可见性收口方向相反。
- 采用方案：`app/src/main/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt`，包
  `com.hbcao.rcode`（与 `app/src/androidTest` 同包），44 个成员改为
  **internal 扩展函数/属性**。同包使 androidTest 的调用点不需要 import，
  `internal` 保证模块外不可见。
- 代价（与 V1/V3 的偏差，均在本任务单记录）：
  1. 文件不在 `editor/` 下（包必须与 androidTest 相同）；
  2. 视图保留 **9 个** `internal val test*` 访问器（不是 10 个 override；
     `session`/`widthPx`/`scrollOffsets()` 直接用 `EditorViewHost` 与
     `EditorViewport` 的公开成员）；
  3. `override val` 与基线相同（没有 +10）；
  4. `isRowDrawn` 变成 hooks 文件里的 private 扩展（Q-T85-7 的意图不变）。
- 实现过程中按 Q-T85-1 先在 `editor/` 下落过一个接口版本，编译失败后删除
  （该文件本会话自建、从未入库）。

### 实现结果

指标（与基线同口径）：

| 指标 | 基线 `3694e72` | 现在 |
|---|---|---|
| `wc -l EditorView.kt` | 819 | **500** |
| `rg -c 'private fun'` | 2 | **1** |
| `rg -c 'override fun'` | 26 | **26** |
| `rg -c 'override val'` | 20 | **20** |
| `rg -c 'ForTest'` | 32 | **0** |
| `rg -c '^\s*internal (fun\|val\|var)'` | 54 | **20**（9 访问器 + 11 IME 委派） |
| 新增文件 | — | `EditorViewTestHooks.kt` 248 行、`editor/README.md` 117 行 |

命令与结果（全部在 `refactor/t85-editor-finalize` 上运行）：

- `./gradlew --offline :app:ktlintCheck` → BUILD SUCCESSFUL
- `./gradlew --offline :app:compileDebugKotlin` → BUILD SUCCESSFUL
- `./gradlew --offline :app:testDebugUnitTest`（`--no-build-cache`
  强制重跑）→ BUILD SUCCESSFUL；
  `app/build/test-results/testDebugUnitTest/*.xml` 汇总 **555** 例，
  0 failures / 0 errors / 0 skipped
- `./gradlew --offline :app:compileDebugAndroidTestKotlin` → BUILD SUCCESSFUL
- `./gradlew --offline :app:assembleDebug` → BUILD SUCCESSFUL

验收标准逐条：

- [x] **V1**（按事实修正落地）新增
  `app/src/main/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt`，44 个成员逐字
  搬入（41 方法 + 3 属性，见下方名单核对）；`git diff --stat --
  app/src/androidTest` 为空。
- [x] **V2** `private fun` = 1（`openSoftKeyboard`）；视图无 `ForTest`、无
  `visibleTextAt`/`cachedLayoutCount`/`lineHeightPx`/`firstVisibleLine` 等成员。
  `rg -n 'Canvas\|MotionEvent\|GestureDetector\|Paint'` 只命中 import、字段
  声明/KDoc 与 `onDraw`/`onTouchEvent`/`onGenericMotionEvent` 的委派行，没有
  绘制代码。
- [x] **V3** 500 行（≤ Q-T85-2 的 500）；`override fun` 26、`override val`
  20 与基线相同——原因是没有接口，原本预期的 +10 个 hooks 访问器变成视图上的
  9 个 `internal val test*`（见“事实修正”）。新文件 248 行。
- [x] **V4** `git diff -w` 逐 hunk 核对：只含类头/字段/段落的 KDoc 压缩、44 个
  成员删除、9 个访问器新增、`OverScroller` 未用 import 删除、region 注释删除、
  `EditorScrollController` 的可见性关键字与 `revealCaret`、选区控制器的一处
  调用；无语句、顺序或逻辑改写。
- [x] **V5** `git diff --stat` 不含 `ui/`、`state/`、`platform/` 与
  `app/src/androidTest`；`app/src/test` 只新增范围 §7 的三个文件并给
  `FakeEditorSession` 加一个记录属性；§4.8 列出的
  10 个控制器文件无改动（只改了 `EditorScrollController`、
  `EditorSelectionController` 与 `EditorView`）。
- [x] **V6** 四条命令全部 BUILD SUCCESSFUL（见上）。
- [x] **V7** **555** 例（535 + 20）、0 failures / 0 errors / 0 skipped。
- [x] **V8** 待提交：单分支 `refactor/t85-editor-finalize`、单提交
  `refactor(editor): finalize the EditorView and move the test hooks (T-0085)`；
  无 `CHANGELOG.md` 改动。
- [x] **V9** `revealCaret(row)` 与今天 `refreshSelectionVisual` 的滚动分支逐句
  等价，顺序为：① `scrollY = scrollYToRevealRow(row, lineHeight, scrollY,
  contentHeight())`；② `clampScrollOffsets()`；③ `revealCaretHorizontally()`；
  ④ `clampScrollOffsets()`。选区控制器由这 4 行变为 `scroll.revealCaret(row)`，
  `git diff -w` 中没有第二处调用点改写（`refreshViewport` 内联的四行保持不变）。
- [x] **V10** `editor/README.md` 存在，含职责、16 个字段的装配顺序、状态所有权
  表、控制器边界、绘制约束、test hook 约定；文件表覆盖 §4.8 的 15 个文件
  （14 个在 `editor/`，hooks 文件在 app 根包并标注路径），其余 27 个文件按四类
  归组（`editor/` 共 41 个文件）。
- [x] **V11** Q32：`adb devices` 输出只有表头（无设备），仪器测试**未执行**，
  只做到 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
- [x] **V12** 新增 `EditorLayoutControllerTest` 14 例、`EditorRendererTest`
  6 例与 `FakeEditorViewHost`；测试不构造 `View`，只经 `EditorViewHost`；
  `isReturnDefaultValues` 的原因与“去掉后 6/6 RuntimeException”的实测记在
  “补齐 Q-T85-6”。

hook 名单核对（44/44）：

```
cachedLayoutCount caretScreenXPixels colorsForTest copySelectionForTest
dragHandleForTest dragSelectionToForTest drawnRunCountForTest
endSelectionDragForTest firstVisibleLine gutterWidthPixels
handleCenterForTest handleKindsForTest handleScreenXForTest
highlightRunsForTest highlightedVersionForTest isComposingForTest
isSelectionDraggingForTest isSelectionMenuOutsideTouchableForTest
isSelectionMenuShowingForTest keyboardShowCountForTest lineHeightPx
lineNumberLabelForTest lineNumbersVisibleForTest longPressForTest
maxScrollXPixels maxScrollYPixels moveCaretForTest pasteForTest
recordKeyboardAtWindowFocusLossForTest rowTopForTest scrollContentForTest
scrollOffsetsForTest scrollXPixels scrollYPixels selectionForTest
selectionMenuRootViewForTest selectionRowCountForTest softWrapEnabledForTest
textOriginXPixels textSizeSpForTest visibleRowTextAt visibleRowsForTest
visibleTextAt visualRowCountForTest
```

### 补齐 Q-T85-6（审查后追加）

- 新增（`app/src/test/kotlin/com/hbcao/rcode/editor/`）：
  - `EditorLayoutControllerTest.kt`：14 例。覆盖 `visibleRowsFor` 的
    文本区除法与 1 行下限、`updateVisibleRows` 的缓存容量、gutter 宽度
    随行数位数/可见性、`textOriginX`/`textAreaWidthPx`、取窗
    `(firstLine, maxLines)`（三屏窗口、锚点一屏在上）、
    `MAX_VIEWPORT_LINES` 夹取、版本只上报一次、行号标签、caret 几何
    与 clamp 的先后、`applyViewSize` 的宽/高分支、窗口 bucket 变化后
    重排、软换行时 no-op、`rowCount`/`firstVisibleRow`/`rowTop`。
  - `EditorRendererTest.kt`：6 例。覆盖 `applyHighlightedVersion` 的
    0 版本、已应用版本、未排版版本、成功应用（单次 `viewport` 刷新、
    run 重建、一次 `invalidate`、`appliedHighlightVersion` 更新）以及
    刷新快照版本/高亮版本变化时的拒绝。
  - `FakeEditorViewHost.kt`：只提供几何与回调；`viewContext` 故意
    抛错，控制器若伸手拿平台会当场失败。
- `FakeEditorSession` 加 `viewportCalls`（记录每次 `viewport` 的
  `(firstLine, maxLines)`）。
- `app/build.gradle.kts` 打开 `testOptions.unitTests.isReturnDefaultValues`。
  原因：`EditorPaintState` 在构造期就创建 `Paint`/`Path`/`RectF` 并调用
  `TypedValue.applyDimension`、`DisplayMetrics`，JVM 单测没有 Robolectric
  时会抛 “Stub!”（实测：去掉该开关后 `EditorRendererTest` 6/6
  `java.lang.RuntimeException`）。Robolectric 是新依赖且需要联网，未采用；
  该开关只影响未 mock 的 Android 桩，测试断言的是控制器算术与会话参数，
  不依赖被 stub 的测量值。
- 不做：`draw` 仍无 JVM 用例（stub `Canvas` 的 `fontMetrics` 为 `null`，
  断言无意义）；软换行路径不测（stub `BreakIterator` 返回 `null`）。两者
  仍由仪器测试覆盖。
- 结果：`testDebugUnitTest` **535 → 555** 例，0 failures / 0 errors /
  0 skipped；ktlint / `compileDebugAndroidTestKotlin` / `assembleDebug`
  全绿。

## 交接记录

- 日期：2026-12-13 20:54
- 分支与提交：`refactor/t85-editor-finalize`，实现提交见 `git log -n 1`
  （单提交；审查后补的测试与本记录并入同一提交）
- 已完成：V1–V12 的自检（V11 按 Q32 只记录阻塞）；见“实现结果”与
  “补齐 Q-T85-6”
- 未完成：无代码项；等待审查
- 测试结果：ktlint / `compileDebugAndroidTestKotlin` / **555** 例 JVM /
  assembleDebug 全绿；仪器测试未执行（无设备）
- 待审阅的偏差：Q-T85-1 的接口形态（“事实修正”）、V1 的文件位置、V3 的
  override 数量预期；Q-T85-6 的测试依赖 `isReturnDefaultValues`
- 下一步建议：审查时重点看 `EditorView` 的 diff 与
  `EditorViewTestHooks.kt` 的可见性；若人类不接受根包扩展形态，需重新裁决
  Q-T85-1（替代形态只有“androidTest 加 import”或“扩大 12 个类型为 public”）
