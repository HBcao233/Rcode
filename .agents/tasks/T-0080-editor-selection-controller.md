# 任务：选区控制器 `EditorSelectionController`（重构 7/12）

- **ID**：T-0080
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Ready（2026-12-13 起草；Q-T80-1…Q-T80-4 已给推荐，
  待人类确认后开工）
- **负责人**：（未领取）
- **分支**：`refactor/t80-editor-selection`（实现分支；本任务单提交在
  `main`）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorSelectionController.kt`；改 `EditorView.kt`；
  若 Q-T80-2 选推荐，改 `EditorViewHost.kt` 并新增
  `updateImeSelection`；布局控制器的构造回调在 `EditorView.kt` 内
  改接控制器）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）、
T-0077（渲染器）、T-0078（命中测试）与 T-0079（滚动控制器）已完成并
合并到 `main`（`78bc292`）。当前实测：`EditorView.kt` **2497 行**、
`private fun` **63**、`override fun` **28**、`override val` **19**、
`internal fun …ForTest` **32**；`EditorScrollController.kt` 362 行、
`EditorLayoutController.kt` 501 行。

本任务搬第七个控制器：长按/双击选词、手柄拖动、边缘自动滚动、选区
几何与手柄中心、IME 选区上报。要搬 **26** 个 `private fun` 与 1 个
`Runnable` 字段，约 **490** 行：

| 函数 | 行号 | 说明 |
|---|---|---|
| `moveCaretTo` | 1087–1093 | 点按 → `placeCaretOrExtend`（Q-T80-1） |
| `placeCaretOrExtend` | 1095–1106 | 折叠定位或按 Shift 锚点扩选 |
| `notifySelectionChanged` | 1108–1120 | 刷新缓存选区并上报 IME |
| `selectionUtf16` | 1122–1144 | 选区端点换算成 UTF-16 |
| `handleLongPress` | 1146–1197 | 选词 + 起拖 + 菜单 |
| `handleDoubleTap` | 1199–1219 | 双击选词 + 菜单 |
| `selectWordAt` | 1221–1234 | 空白/gutter/末行外规则 |
| `handleAt` | 1236–1251 | 手柄命中（32 dp 触摸半径） |
| `beginHandleDrag` | 1253–1279 | 记录固定端点与起始行 |
| `trackSelectionDrag` | 1281–1290 | 一帧拖动 + 边缘判定 |
| `applyDragTo` | 1292–1315 | 手指下的字节 → `setSelection` |
| `finishSelectionDrag` | 1317–1330 | 收尾、同步、可选弹菜单 |
| `syncFromSession` | 1332–1337 | 只同步缓存，不调 `viewport` |
| `selectionInLoadedWindow` | 1339–1347 | 端点是否仍在已装载行内 |
| `edgeScrollRunnable` | 1349–1360 | 边缘自动滚动的一帧（字段） |
| `updateEdgeAutoScroll` | 1362–1386 | 24 dp 边缘 → 方向 |
| `startEdgeAutoScroll` | 1388–1392 | 去重后 `postOnAnimation` |
| `stopEdgeAutoScroll` | 1394–1406 | 清零方向并撤销回调 |
| `rebuildSelectionVisuals` | 1409–1448 | 高亮矩形 + 手柄中心 |
| `wrappedSelectionRows` | 1450–1472 | 软换行按视觉行分段 |
| `rowOfByte` | 1474–1484 | 字节 → 全局视觉行 |
| `endpointLineIndex` | 1486–1504 | 端点所在逻辑行 |
| `selectionLayout` | 1506–1514 | 端点行用加宽测量（Q-T15-4） |
| `buildHandleCenters` | 1516–1531 | 只给可见行建手柄 |
| `endpointCenter` | 1533–1561 | 端点手柄内容坐标 |
| `caretHandleCenter` | 1563–1574 | 光标手柄中心 |
| `refreshSelectionVisual` | 1576–1605 | 重算几何 + 可选滚到光标 |

这条链是选区的唯一写入口：手势与鼠标（T-0082 会接）、`Shift` 点按
（`placeCaretOrExtend`）、底部动作与 IME 的既有
`notifySelectionChanged` 调用点、以及测试钩子。本任务只搬函数本体；
手势检测器、鼠标按下路径与 `onTouchEvent` 仍在视图（T-0082）。

- 上游：T-0076 的布局控制器提供 `textOriginX`/`rowCount`/`caretRow`/
  `loadViewport`/`ensureVisibleLinesLaidOut`/`updateCaretGeometry`/
  `refreshLineLabels`/`rowAt`/`rowTop`/`layoutAt`；T-0078 的
  `EditorHitTester` 提供 `byteOffsetAt`/`byteForDrag`；T-0079 的
  `EditorScrollController` 提供 `refreshViewport`/`scrollContentBy`/
  `contentHeight`/`clampScrollOffsets`/`revealCaretHorizontally`。
- 下游：T-0081 用本控制器替换两个菜单回调；T-0082 把
  `handleLongPress`/`handleDoubleTap`/`handleAt`/拖动入口接到手势与
  鼠标路径；T-0083 搬 `selectionAnchorForExtension` 与 IME 桥；
  T-0084 搬 `onDocumentOpened` 里的选区重置与 `setShiftSelecting`。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数接收 `EditorViewHost`、状态持有者
  与其它控制器，**不接收** `View`/`EditorView`。
- 与 T-0079 的差别：滚动控制器是“几何出口”，本控制器既读几何也写
  选区，并且**驱动**滚动（露出光标、边缘滚动）与布局（装载窗口、
  重算光标几何），因此允许间接 FFI（`host.session` 与 `geometry`）。

## 范围

### 包含

1. 新增
   `app/src/main/kotlin/com/hbcao/rcode/editor/EditorSelectionController.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：`x`/`y` 入参是**屏幕**坐标（未减偏移、未减 padding）；
     手柄中心、选区矩形、`scroll*` 是**内容**像素坐标；字节偏移是
     UTF-8，字符串索引是 UTF-16；`lineIndex`/`row` 是全局视觉行。
   - **线程**：只在主线程调用；FFI 只经 `host.session` 与布局控制器，
     且是同步调用。一次拖动帧在已装载窗口内不调 `viewport`。
   - **状态所有权**：`EditorSelectionInteractionState` 由视图创建并
     注入；本控制器写 `selection`/`selectionRows`/`handleCenters`/
     `selectionDrag`/`drag*`/`edgeScrollScheduled`，不写
     `shiftSelecting`/`shiftAnchorByte`（归 T-0084 的
     `setShiftSelecting`），不 new 状态、不替换持有者、不缓存
     `host.session`。
   - **边界**：不得 import `android.view.View`、不得出现
     `MotionEvent`、不得引用 `EditorView`；只经 `EditorViewHost`、
     状态持有者与其它控制器取平台能力。菜单副作用只有两个 lambda。
2. 推荐的构造签名（Q-T80-1…Q-T80-4 决定，先按此实现）：

   ```kotlin
   internal class EditorSelectionController(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val selection: EditorSelectionInteractionState,
       private val geometry: EditorLayoutController,
       private val scroll: EditorScrollController,
       private val hitTester: EditorHitTester,
       private val dismissSelectionMenu: () -> Unit,
       private val showSelectionMenu: () -> Unit,
   )
   ```

   两个菜单回调沿用今天的调用点（长按/双击/起拖关闭，长按/双击/
   点按扩选/拖动结束打开），归 T-0081 换成真实实现；本任务只把它们
   改成构造参数。
3. 搬入的函数按上表逐字搬移，只改接收者：
   `width`/`height` → `host.widthPx`/`host.heightPx`、`paddingTop`/
   `paddingBottom` → `host.paddingTopPx`/`host.paddingBottomPx`、
   `isFocused` → `host.focused`、`requestFocus()`/`showKeyboard()`/
   `performClick()`/`postOnAnimation()`/`removeCallbacks()` →
   `host.*`、`layoutController` → `geometry`、`hitTester` 字段名不变、
   `sel` → `selection`、`input.inputHandler` → `host.inputHandler`、
   `session` → `host.session`、`dp(EDGE_SCROLL_DP)`
   → `dp(EDGE_SCROLL_DP, host.density)`。不重排语句、不改条件、不改
   注释（`dp` 换成纯函数形式，算式相同）。
   可见性：`moveCaretTo`、`placeCaretOrExtend`、
   `notifySelectionChanged`、`selectionUtf16`、`handleLongPress`、
   `handleDoubleTap`、`handleAt`、`beginHandleDrag`、
   `trackSelectionDrag`、`finishSelectionDrag`、
   `rebuildSelectionVisuals`、`refreshSelectionVisual`、
   `syncFromSession`、`stopEdgeAutoScroll`、
   `onCaretGeometryChanged` 为模块内方法（视图、测试钩子、T-0081…
   T-0084 调用）；其余为 `private fun`。`applyDragTo` 只由控制器
   内部调用，保持 `private`。
4. `EditorViewHost` 新增 `updateImeSelection(startUtf16, endUtf16)`：
   `notifySelectionChanged` 只调它，视图用 `context` 与 `this` 实现
   `InputMethodManager.updateSelection` 的一行调用。若 Q-T80-2 选择
   备选，则改为构造参数回调，host 不变。
5. 布局控制器的回调改由控制器接手：视图构造
   `EditorLayoutController` 时的 `onCaretGeometryChanged` 改成
   `{ snapshot -> selection.onCaretGeometryChanged(snapshot) }`；
   控制器内做今天的“写 `selection` + `rebuildSelectionVisuals()`”。
   因为 `selection` 字段声明在 `hitTester` 之后，lambda 只在调用时读，
   且字段必须显式标注类型（沿用 T-0079 的 `scroll` 写法）。
6. `EditorView` 侧：
   - 新增 `selection` 字段，声明在 `hitTester` 之后、`selectionMenu`
     之前；构造参数为 `(this, paint, layout, sel, layoutController,
     scroll, hitTester, { dismissSelectionMenu() },
     { showSelectionMenu() })`。
   - 删除上表函数（`moveCaretTo` 取决于 Q-T80-1）与
     `edgeScrollRunnable`；`// region selection (T-0031)`、
     `// region edge auto-scroll` 两个注释区随代码删除。
   - 视图内既有调用点改成 1 行委派：
     `handleLongPress`/`handleDoubleTap`（手势与测试钩子）、
     `handleAt`/`beginHandleDrag`/`trackSelectionDrag`/
     `finishSelectionDrag`（`onTouchEvent` 与鼠标路径）、
     `rebuildSelectionVisuals`（`onFocusChanged` 与布局回调）、
     `notifySelectionChanged`（IME/硬件键/底部动作/剪贴板路径）、
     `selectionUtf16`（`onCreateInputConnection`）、
     `stopEdgeAutoScroll`（`onDocumentOpened`、`onDetachedFromWindow`）。
   - 若 Q-T80-1 选推荐，`moveCaretTo` 也改为委派，手势回调与
     `moveCaretForTest` 调控制器；否则保留 1 行视图方法。
   - 测试钩子签名与行为不变（`longPressForTest`、`dragHandleForTest`、
     `dragSelectionToForTest`、`endSelectionDragForTest`、
     `isSelectionDraggingForTest`、`moveCaretForTest` 等），内部改调
     控制器或继续读 `sel`。
7. 本任务单与 `backlog.md` 的 T-0080 行（补任务单文件名、分支、Q
   结论与事实修正）；若 Q-T80-3 选推荐，同时修正 §4.8 的“可见性欠账”
   描述。

### 不包含

- 不搬手势检测器接线、`onTouchEvent` 主体、`handleMouseEvent`、
  `beginMousePress`、`showContextMenuAt`、`isInsideSelection`
  （T-0082）。
- 不搬浮动菜单与剪贴板主体：`dismissSelectionMenu`/
  `hideSelectionMenuForScroll`/`showPendingSelectionMenu`/
  `showSelectionMenu`/`copySelection`/`pasteFromClipboard`/
  `clipboard*`/`toast`（T-0081）；本任务只保留两个 lambda。
- 不搬 `moveCaretVertically`、`extendCaretBy`、`moveCaretToTarget`、
  `selectionAnchorForExtension`、`finishComposingForCaretMove`、
  硬件键与 IME 桥（T-0083）；不搬 `setShiftSelecting`（T-0084）。
  见 Q-T80-4。
- 不搬 `onDocumentOpened`/`showDocument`/`rebindSession`/
  `applyInstalledVisualState` 与外观设置（T-0084）；本任务只让
  `onDocumentOpened` 和 `onDetachedFromWindow` 继续调
  `selection.stopEdgeAutoScroll()`。
- 不改 `EditorSelectionGeometry.kt`、`SelectionHandleGeometry.kt`、
  `EditorScrollGeometry.kt`、`EditorScrollBar.kt` 的纯函数、常量与
  测试；不改 `EditorViewState.kt`、`EditorViewConstants.kt`、
  `EditorViewport.kt`。
- 不改 `MainScreen`/`MainViewModel`/`state/`/`platform/`/`ui/`；不改
  测试文件；不新增测试文件（延续 T-0076…T-0079；假 host 单测仍见
  §4.8“测试欠账”）。
- 不改行为，逐字保持：
  - 长按：`performClick` → 取焦点 → `showKeyboard` → 关菜单 →
    结束组合 → 尺寸守卫 → gutter 守卫 → 末行外只移光标 →
    选词失败只移光标 → 固定端点/触摸点/方向清零 → 起拖 → 刷新 →
    上报 → 弹菜单。
  - 双击：不取焦点、不弹键盘；空白/ gutter/末行外关闭菜单并刷新；
    选词成功才弹菜单。
  - `placeCaretOrExtend`：`shiftSelecting` 时
    `setSelection(shiftAnchorByte, byte)`，否则 `moveCursor(byte)`；
    刷新视口后再上报，Shift 时最后弹菜单。
  - 拖动：`DRAG_CARET_HANDLE` 只 `moveCursor`，
    `DRAG_HANDLE_START`/`DRAG_HANDLE_END`/`DRAG_LONG_PRESS`/
    `DRAG_MOUSE` 按 `dragFixedByte` 定端点；离开已装载窗口才
    `loadViewport`；每帧 `ensureVisibleLinesLaidOut` 后刷新高亮。
  - 边缘滚动：边缘阈值 `EDGE_SCROLL_DP = 24dp`；长按扩选不滚动
    （W2）；每帧移动一行；只有偏移真的变了才再投递下一帧。
  - `rebuildSelectionVisuals`：无快照清空；空选区只在聚焦时给光标
    手柄；软换行走 `wrappedSelectionRows`；未软换行按端点行规则；
    端点行截断时用 `MAX_LINE_LAYOUT_WINDOW_PX` 加宽测量。
  - `refreshSelectionVisual`：先 `updateCaretGeometry`；`followCaret`
    时 `scrollYToRevealRow` → `clamp` → 水平露出 → `clamp`；
    `false` 时四项全跳过；末尾 `ensureVisibleLinesLaidOut` →
    `refreshLineLabels` → `invalidate`。
  - `pasteFromClipboard`/`copySelection` 的
    `notifySelectionChanged` 调用点不变（T-0081 再改调控制器）。
  - `selectionUtf16` 的 1 MiB 上限与非空选区端点推导不变。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、
  不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`EditorSelectionGeometryTest`（9 例）、
    `EditorWrappedSelectionGeometryTest`（5 例）、
    `SelectionHandleGeometryTest`（14 例）覆盖被搬函数的纯数学；
    `EditorSessionSelectionTest`（15 例）覆盖 `selectWordAt` 的 Rust
    语义。
  - 仪器（Q32：无设备，只编译）：`EditorSelectionInstrumentedTest`
    （29 例，长按/双击/手柄/Shift/复制粘贴/菜单）、
    `EditorTouchInstrumentedTest`（13 例，手柄优先与滚动条）、
    `EditorMouseInstrumentedTest`（20 例，拖动选区）、
    `SoftWrapInstrumentedTest`（8 例，软换行选区与手柄）。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体改写（只允许新文件、
  字段与回调接线、调用点改名、26 个函数体与两个 region 注释的删除、
  1 行委派）。
- 性能：不新增基准。拖动帧与边缘滚动都在主线程；搬移不得引入每帧
  分配或新增 FFI。设备可用时可记录一次“手柄拖动 100 帧”的耗时写进
  交接记录，但不作验收项。

## 待确认/已确认

- [ ] **Q-T80-1 `moveCaretTo` 是否随选区一起搬走**：
  - 推荐：搬进控制器。它是“点按 → 定位/扩选”的选区胶水
    （`hitTester.byteOffsetAt` + `placeCaretOrExtend`），T-0078 只因
    `placeCaretOrExtend` 尚在视图而暂留；搬走后 `onSingleTapUp`
    （T-0082）与 `moveCaretForTest` 直接调用控制器。
  - 备选：留在视图到 T-0082，作为 1 行
    `hitTester.byteOffsetAt(x, y)?.let { selection.placeCaretOrExtend(it) }`；
    代价是 T-0082 还要再搬一次这行胶水。

- [ ] **Q-T80-2 IME 选区上报如何跨 `EditorViewHost`**：
  - 背景：`notifySelectionChanged` 需要
    `InputMethodManager.updateSelection(view, …)`；host 故意不暴露
    `View`，控制器拿不到 `this`。
  - 推荐：`EditorViewHost` 新增
    `fun updateImeSelection(startUtf16: Int, endUtf16: Int)`，视图用
    `context` 与 `this` 实现；`notifySelectionChanged`/
    `selectionUtf16` 整体搬进控制器。与 `showKeyboard`/
    `getWindowVisibleDisplayFrame` 同一模式，假 host 也能记录调用。
  - 备选：控制器只算 `(start, end)`，经构造参数
    `onSelectionChanged: (Int, Int) -> Unit` 回调给视图，由视图调
    IMM；host 不变，代价是多一条与 T-0083 会重复的间接层。

- [ ] **Q-T80-3 T-0079 可见性欠账的收口口径**：
  - 背景：§4.8 的 T-0079 审查记录原文写“T-0080 搬
    `refreshSelectionVisual` 后，`contentHeight`/`clampScrollOffsets`/
    `revealCaretHorizontally` 可收为 `private`”（本次起草已附事实
    修正）。但三者在搬完后仍被选区控制器调用，且 `clampScrollOffsets`
    还是布局控制器构造参数的回调，无法私有。
  - 推荐：保持模块内可见，本任务只修正 §4.8 的收口描述：T-0082 搬
    `onFling` 后 `maxScrollX`/`maxScrollY` 只剩测试钩子，
    `contentHeight`/`clampScrollOffsets`/`revealCaretHorizontally`
    仍被选区控制器与布局回调使用；这些成员统一到 T-0085 复核
    （可先把三者合并成 `revealCaret()` 再收窄）。
  - 备选：本任务就在 `EditorScrollController` 增加 `revealCaret()`，
    把 `scrollYToRevealRow` + 两次 `clamp` + 水平露出收进去；代价是
    `refreshSelectionVisual` 不再是逐字搬移，且 `clampScrollOffsets`
    仍不能私有（布局回调）。

- [ ] **Q-T80-4 Shift 锚点与 `setShiftSelecting` 的归属**：
  - 背景：起草前的 T-0080 行写“Shift 锚点状态”，但
    `setShiftSelecting` 在 T-0084 的范围、`selectionAnchorForExtension`
    在 T-0083 的范围；两者都被搬运表以外的调用点使用。
  - 推荐：本任务只搬 `placeCaretOrExtend`（直接读
    `sel.shiftSelecting`/`sel.shiftAnchorByte`）；`setShiftSelecting`
    留到 T-0084、`selectionAnchorForExtension` 留到 T-0083，避免与
    两个已排期任务重复。
  - 备选：本任务把两者一并收进选区控制器，T-0082/T-0083/T-0084 改调
    控制器；好处是“选区写入只有一个入口”更早成立，代价是本任务多搬
    两个不属于选区几何的函数。

## 验收标准

- [ ] **V1** 新增 `editor/EditorSelectionController.kt`：
  `internal class`，构造签名与范围 §2 一致；KDoc 含“单位/线程/状态
  所有权/边界”四项，并写明允许的间接 FFI；
  `rg -n 'import android.view.View'` 与该文件无命中，
  `rg -n 'MotionEvent'` 无命中，`rg -n 'EditorView'` 只命中
  `EditorViewHost` 之类类型名。
- [ ] **V2** 上表 26 个函数在 `EditorView.kt` 中不再有实现体
  （Q-T80-1 选备选时 `moveCaretTo` 除外）：逐个
  `rg -n 'private fun <名字>'` 均无结果；
  `rg -n 'edgeScrollRunnable'` 只命中控制器；
  `rg -n '// region selection'` 与
  `rg -n '// region edge auto-scroll'` 在视图无结果。
- [ ] **V3** 指标（实测写入交接记录）：`EditorView.kt` ≤ **2100** 行
  （预估 2000–2070）；`private fun` = **37**（Q-T80-1 选推荐）或
  38（选备选）；`override fun` = **28**、`override val` = **19**、
  `ForTest` = **32** 与基线相同；新控制器约 500–570 行。
- [ ] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、
  `selection` 字段块、布局回调与调用点改名、26 个函数体（含 KDoc 与
  两个 region 注释）删除、1 行委派、`updateImeSelection`（若 Q-T80-2
  选推荐）；不存在条件/顺序/注释改写。
- [ ] **V5** 下列路径在 `git diff --stat` 中为空：
  `app/src/test`、`app/src/androidTest`、
  `app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`；且
  `EditorScrollController.kt`、`EditorLayoutController.kt`、
  `EditorRenderer.kt`、`EditorHitTester.kt`、`EditorViewState.kt`、
  `EditorViewConstants.kt` 无改动。
- [ ] **V6** 下列命令全部 `BUILD SUCCESSFUL`，命令与结果摘要写入
  “交接记录”：`./gradlew --offline :app:ktlintCheck`、
  `./gradlew --offline :app:assembleDebug`、
  `./gradlew --offline :app:testDebugUnitTest`、
  `./gradlew --offline :app:compileDebugAndroidTestKotlin`。
- [ ] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0
  errors、0 skipped（T-0079 基线），且上述四个选区测试类在报告中且
  通过（预期 9 / 5 / 14 / 15 例）。
- [ ] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorSelectionController (T-0080)`；
  在 `refactor/t80-editor-selection` 上；无 `CHANGELOG.md` 改动。
- [ ] **V9** “不改行为”九条逐条核对并记录：长按顺序、双击顺序、
  Shift 点按、拖动端点规则、边缘滚动、重建高亮与手柄、刷新顺序、
  IME 上报、1 MiB 上限。（核对结论写入“实现记录”）
- [ ] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的 1080–1610（选区与边缘滚动）、1811–1820
   （`setShiftSelecting`）、2035–2100（测试钩子）、2120–2140
   （`onDocumentOpened` 的选区重置），确认接收者替换表；读
   `EditorViewHost.kt` 与 `EditorScrollController.kt` 的公开成员。
2. 按 Q-T80-2 的结论先改 host（推荐：新增 `updateImeSelection`）；
   在 `EditorView` 实现它并编译。
3. 新建 `EditorSelectionController.kt`：先搬
   `notifySelectionChanged`/`selectionUtf16`/`syncFromSession`，再搬
   长按/双击/选词/手柄命中与拖动，最后搬边缘滚动、选区几何与
   `refreshSelectionVisual`（含 `moveCaretTo`，若 Q-T80-1 选推荐）；
   编译。
4. `EditorView` 接上 `selection` 字段、布局回调、全部调用点委派，
   删除上表函数体（Q-T80-1 选备选时保留 `moveCaretTo`）与两个
   region；改测试钩子内部调用；编译。
5. `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
6. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
7. 更新本任务单、`backlog.md` 的 T-0080 行（与 §4.8 的可见性描述），
   写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只
  要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  实测：`adb devices` 输出 “List of devices attached” 后为空。

## 交接记录（起草）

- 日期：2026-12-13（起草）
- 分支与提交：`refactor/t80-editor-selection`（本任务单提交在 `main`）
- 已完成：任务单起草；`backlog.md` 的 T-0080 行补充任务单与分支
- 未完成：Q-T80-1…Q-T80-4 确认；实现与验证
- 测试结果：未运行
- 下一步建议：由人类确认四个 Q 后，实现 agent 按“计划”执行。
