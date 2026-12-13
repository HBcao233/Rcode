# 任务：滚动控制器 `EditorScrollController`（重构 6/12）

- **ID**：T-0079
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t79-editor-scroll`（实现分支；本任务单提交在
  `main`）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorScrollController.kt`；改 `EditorView.kt`；
  改 `EditorLayoutController.kt`，新增 `applyViewSize`）
- **相关 skill**：editor-rendering、perf-benchmark、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）、
T-0077（渲染器）与 T-0078（命中测试）已完成并合并到 `main`（`7dd8935`）。
当前实测：`EditorView.kt` **2741 行**、`private fun` **76**、
`override fun` **28**、`override val` **19**、`internal fun …ForTest` **32**；
`EditorLayoutController.kt` 475 行、`EditorRenderer.kt` 259 行、
`EditorHitTester.kt` 167 行。

本任务搬第六个控制器，也是最后一个“几何类”控制器：像素滚动偏移、
惯性滚动的一帧、滚动条、视口刷新。要搬 13 个 `private fun`、
1 个 `override`（`computeScroll`）、1 个公开方法（`restoreScroll`）
与 `onSizeChanged` 里剩余的布局写入，约 280 行：

| 函数 | 行号 | 说明 |
|---|---|---|
| `scrollContentBy` | 1066–1071 | 拖动/滚轮的加法包装 |
| `scrollContentTo` | 1073–1088 | 夹取 + 重排版 + 行号 + 重绘 |
| `maxScrollX` | 1090–1100 | 软换行时恒为 `0`（Q-T34-4） |
| `maxScrollY` | 1102–1111 | 文档末行后可再上拉半屏 |
| `contentHeight` | 1113 | 可视内容高度 |
| `clampScrollOffsets` | 1116–1127 | 文档/视图/字号变化后的夹取 |
| `revealCaretHorizontally` | 1129–1145 | 只做水平方向 |
| `verticalScrollBarThumb` | 1151–1157 | 竖向滑块几何 |
| `horizontalScrollBarThumb` | 1159–1165 | 横向滑块几何 |
| `beginScrollBarDrag` | 1167–1215 | 命中条带 / 按下拇指 |
| `dragScrollBarTo` | 1217–1243 | 按拇指位置反解 `scrollY/X` |
| `handleScrollBarTouch` | 1245–1257 | MOVE 拖动，UP/CANCEL 收尾 |
| `refreshViewport(followCaret)` | 2114–2145 | 取窗 + 露出光标 + 重绘 |
| `computeScroll` | 969–974 | 惯性滚动的一帧（`override`） |
| `restoreScroll` | 2512–2528 | 标签切换后恢复视口（公开） |
| `onSizeChanged` 的写入 | 1962–1988 | 宽度变化重建缓存等 |

这条链是三类输入的公共出口：触摸拖动与 fling（`gestureDetector`
与 `computeScroll`）、滚轮（`onGenericMotionEvent`，804）、
滚动条（`onTouchEvent`，711/720）。本任务只搬这些函数本体，调用点
周围的指针/选区/手势逻辑随 T-0080/T-0082 搬。

- 上游：T-0076 已把 `textOriginX`/`textAreaWidthPx`/
  `computeLayoutWindowPx`/`relayoutIfWindowChanged`/
  `ensureVisibleLinesLaidOut`/`updateVisibleRows`/`loadViewport`
  收进 `EditorLayoutController`；本任务只调用它们，不重写排版。
- 下游：T-0080 的边缘自动滚动调用 `scrollContentBy`；T-0082 的
  `onTouchEvent`/`onFling` 读 `pointer.scroller` 与 `maxScrollX/Y`；
  T-0084 的 `restoreScroll`/`applySettings` 与外观刷新相邻。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数只接收 `EditorViewHost`、
  状态持有者与其它控制器，**不接收** `View`/`EditorView`。
- 与 T-0078 的差别：本控制器**驱动**布局控制器（取窗 / 重排版），
  因此允许间接 FFI（`loadViewport` 的 `viewport` 调用）。但
  `scrollContentTo` 在窗口内的一帧仍是零 FFI（`relayoutIfWindowChanged`
  只在缓存窗口变化时重排，`refreshLineLabels` 只读缓存）。

## 范围

### 包含

1. 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorScrollController.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：`scrollX`/`scrollY` 是 content 坐标的像素偏移
     （`scrollY = 0` 表示第一行贴 `paddingTop`，`scrollX = 0` 表示第 0 列
     贴 `textOriginX`）；`dx`/`dy` 是像素增量；`x`/`y` 入参是**屏幕**
     坐标（未减偏移、未减 padding）。
   - **线程**：只在主线程调用；FFI 只经布局控制器（`viewport`/
     `lineAtVisualRow`）发生，且是同步调用。
   - **状态所有权**：`EditorLayoutState`/`EditorPaintState` 由视图创建并
     注入；`EditorPointerState` 的 `scroller`/`scrollBarDragAxis`/
     `scrollBarGrabOffset` 是本控制器写入的三个字段（其余字段归
     T-0082）；控制器不 new 状态、不替换持有者、不缓存
     `host.session`。
   - **边界**：不得 import `android.view.View` 或引用 `EditorView`；
     `MotionEvent` 只在 `handleScrollBarTouch` 的签名上出现
     （见 Q-T79-2），且只读 `actionMasked`/`x`/`y`。

2. 推荐的构造签名（Q-T79-1…Q-T79-4 决定，先按此实现）：

   ```kotlin
   internal class EditorScrollController(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val pointer: EditorPointerState,
       private val geometry: EditorLayoutController,
       private val hideSelectionMenuForScroll: () -> Unit,
       private val showPendingSelectionMenu: () -> Unit,
   )
   ```

   两个菜单回调沿用今天的调用点（`hideSelectionMenuForScroll` 在
   滚动条 MOVE、`showPendingSelectionMenu` 在 UP/CANCEL 与 fling 结束），
   归 T-0081 换成真实实现；本任务只把它们改成构造参数。

3. 搬入的函数按上表逐字搬移，只改接收者：`width` → `host.widthPx`、
   `height` → `host.heightPx`、`paddingTop`/`paddingBottom` →
   `host.paddingTopPx`/`host.paddingBottomPx`、`layoutController` →
   `geometry`、`pointer`/`paint`/`layout` 字段名不变。不重排语句、
   不改条件、不改注释。

4. 对外方法（其余为 `private fun`）：
   - `scrollContentBy(dx, dy)`、`scrollContentTo(x, y)`、`scrollOffsets()`、
     `restoreScroll(x, y)`、`refreshViewport()`、
     `refreshViewport(followCaret)`（后者 `internal`，供视图的
     一次性刷新与 T-0080 用）；
   - `advanceFling(): Boolean` 与 `val flingFinished: Boolean`
     （Q-T79-1）；
   - `verticalThumb()`/`horizontalThumb()`：给渲染器取滑块几何；
   - `beginScrollBarDrag(x, y): Boolean`、`handleScrollBarTouch(event)`；
   - `onViewSizeChanged(heightPx, widthChanged)`（Q-T79-3）。

5. `EditorLayoutController` 新增 `applyViewSize(rows, widthChanged)`：
   把 `onSizeChanged` 的宽度变化分支逐字搬入（`layout.visibleRows = rows`、
   重建 `EditorLineLayoutCache`、`layoutWindowPx = 0f`、
   `maxLineWidth = 0f`，否则 `ensureCacheCapacity(rows)`）。这是 T-0076
   审查记录的欠账：不改它，“layout 状态只由控制器写”不成立。
   `textAreaWidthPx`/`computeLayoutWindowPx`/`relayoutIfWindowChanged`/
   `ensureVisibleLinesLaidOut` **留在** `EditorLayoutController`（Q-T79-7），
   本任务只调用。

6. `EditorView` 侧：
   - 新增 `scroll` 字段，声明在 `layoutController` 之后、`renderer`
     之前；构造参数为 `(this, paint, layout, pointer, layoutController,
     { hideSelectionMenuForScroll() }, { showPendingSelectionMenu() })`。
   - 渲染器两个 lambda 改读控制器：
     `verticalThumb = { scroll.verticalThumb() }`、
     `horizontalThumb = { scroll.horizontalThumb() }`。
   - `computeScroll` 的 `override` 保留 1–2 行委派（Q-T79-1）。
   - `onSizeChanged` 的 `override` 保留 `super` + 1 行
     `scroll.onViewSizeChanged(height, width != oldWidth)` +
     `requestWrapColumnsIfNeeded()`（后者属外观，T-0084）。
   - 公开入口 `refreshViewport()`、`restoreScroll(x, y)`、
     `override fun scrollOffsets()` 改成 1 行委派；测试钩子
     `scrollContentForTest`、`maxScrollXPixels`、`maxScrollYPixels`、
     `scrollOffsetsForTest`、`scrollXPixels`、`scrollYPixels` 签名与行为
     不变（内部改调控制器或继续读 `layout`）。
   - 删除上表 13 个 `private fun` 与 `onSizeChanged` 里的布局写入；
     `// region touch scrolling` 与 `// region scrollbars` 两个注释区
     随代码删除，`EditorView.kt` 不再有滚动实现。

7. 本任务单与 `backlog.md` §4.8 的 T-0079 行（补任务单文件名、分支、
   `onSizeChanged` 的收口与 Q 结论）。

### 不包含

- 不搬 `onTouchEvent` 主体、`onGenericMotionEvent`、`performClick`、
  手势检测器接线、鼠标路径（T-0082）；不搬 fling 的**起点**
  （`gestureDetector.onFling` 里的 `scroller.fling(...)`，T-0082），
  本任务只搬读它的那一帧（`computeScroll`）。
- 不搬边缘自动滚动（`updateEdgeAutoScroll`/`startEdgeAutoScroll`/
  `stopEdgeAutoScroll`，T-0080）与选区（T-0080）、剪贴板与浮动菜单
  主体（T-0081）。
- 不搬 `requestWrapColumnsIfNeeded`/`setSoftWrap`/`setWrapColumns`
  等外观与软换行设置（T-0084）。
- 不从 `EditorLayoutController` 抽走 `textAreaWidthPx`/
  `computeLayoutWindowPx`/`relayoutIfWindowChanged`/
  `ensureVisibleLinesLaidOut`（Q-T79-7）；`updateVisibleRows`/
  `loadViewport` 同理只调用。
- 不改 `EditorScrollGeometry.kt`、`EditorScrollBar.kt` 的纯函数、常量与
  测试；不改 `EditorViewHost.kt`、`EditorViewport.kt`、
  `EditorViewConstants.kt`、`EditorViewState.kt`（`applyViewSize` 加在
  布局控制器里，不改状态文件）。
- 不改 `MainScreen`/`MainViewModel`/`state/`/`platform/`/`ui/`；不改
  测试文件；不新增测试文件（Q-T79-6）。
- 不改行为，逐字保持：
  - Q-T34-4：软换行开启时 `maxScrollX() = 0` 且 `clampScrollOffsets`
    先把 `scrollX` 归零。
  - 垂直上限：`EditorScrollGeometry.maxScrollY` 的 `overscrollPx =
    height / 2f`（末行之后仍可上拉半屏）与 `lineCount`/`lineHeight`
    入参不变。
  - `scrollContentTo` 的早退：`width <= 0 || height <= 0` 或夹取后
    两个偏移都没变时直接 `return`（不发重排、不发重绘）。
  - 顺序：写入 `scrollX`/`scrollY` → `relayoutIfWindowChanged` →
    `ensureVisibleLinesLaidOut` → `refreshLineLabels` → `invalidate`。
  - `refreshViewport` 的取窗锚点仍是 `firstVisibleRow()`（不是光标），
    `followCaret` 时依次 `scrollYToRevealRow` → `clampScrollOffsets` →
    `revealCaretHorizontally` → `clampScrollOffsets`，
    `followCaret = false` 时四项都跳过；末尾仍 `ensureVisibleLinesLaidOut`
    + `invalidate`。
  - 滚动条命中：可视条宽 `scrollBarThickness`、可抓宽度
    `scrollBarTouchWidth`、点轨道把拇指中心移到手指、`forceFinished(true)`。
  - `restoreScroll` 在 `width <= 0 || height <= 0` 时只写偏移直接返回；
    否则 `loadViewport` → `clampScrollOffsets` →
    `ensureVisibleLinesLaidOut` → `refreshLineLabels` → `invalidate`。
  - 惯性：`computeScrollOffset()` 返回 false 时既不重绘也不弹菜单
    （现状如此，不改）。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、
  不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`EditorScrollGeometryTest`（14 例）、`EditorScrollBarTest`
    （5 例）覆盖被搬函数的纯数学；`TabWidthParityTest`、
    `EditorLineLayoutCacheTest` 覆盖 `applyViewSize` 重建缓存后的排版。
  - 仪器（Q32：无设备，只编译）：`EditorTouchInstrumentedTest`
    （13 例，拖动/滚轮/滚动条/夹取）、`EditorTabSwitchInstrumentedTest`
    （4 例，`scrollOffsets`/`restoreScroll`）、`SoftWrapInstrumentedTest`
    （软换行下 `maxScrollXPixels == 0` 与纵向滚动）、
    `EditorMouseInstrumentedTest`（滚轮路径）、
    `EditorRenderingInstrumentedTest`（滑块绘制）。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体改写（只允许新文件、
  字段与 lambda 接线、调用点改名、13 个函数体与 `onSizeChanged`
  写入的删除、1 行委派）。
- 性能：不新增基准。`scrollContentTo` 在每一帧 fling 与每个 MOVE 上执行，
  搬移不得引入每帧分配或新增 FFI；设备可用时可记录一次
  “拖动 100 帧 + fling 一帧”的耗时写进交接记录，但不作验收项。

## 待确认/已确认

- [x] **Q-T79-1 `computeScroll` 的归属与返回值形式**：
  - `override` 留在视图，主体 2 行
    `if (!scroll.advanceFling()) return` +
    `if (scroll.flingFinished) showPendingSelectionMenu() else
    postInvalidateOnAnimation()`；控制器提供
    `advanceFling(): Boolean`（有帧才 `scrollContentTo`）与
    `val flingFinished: Boolean`。与 T-0078 的 `moveCaretTo` 同理：
    视图保留最短胶水，菜单归属 T-0081。

- [x] **Q-T79-2 `handleScrollBarTouch` 的入参形状**：
  - 直接收 `MotionEvent`（`android.view.MotionEvent`，不是
    `View`），KDoc 声明只读 `actionMasked`/`x`/`y`。理由：T-0082 会把
    `onTouchEvent` 搬进指针控制器，同一事件对象要在两个控制器间传递，
    拆成标量会让指针控制器多一层解包，且 `MotionEvent` 的生命周期
    与 `onTouchEvent` 完全一致。

- [x] **Q-T79-3 `onSizeChanged` 的写入收口（T-0076 审查欠账）**：
  - 宽度分支的四处写入进 `EditorLayoutController.applyViewSize(
    rows, widthChanged)`；`EditorScrollController.onViewSizeChanged(
    heightPx, widthChanged)` 依次做 `visibleRowsFor(heightPx)` →
    `applyViewSize(...)` → `updateGutterWidth()` → `refreshViewport()`；
    视图的 `override` 只留 `super` + 1 行 + `requestWrapColumnsIfNeeded()`。
    显式传 `heightPx` 而不是读 `host.heightPx`：`onSizeChanged` 的实参
    就是新高度，保持与今天 `visibleRowsFor(height)` 同一个来源。

- [x] **Q-T79-4 渲染器滑块回调的接线与字段顺序**：
  - `scroll` 字段在 `layoutController` 之后、`renderer` 之前声明，
    渲染器的两个 lambda 改为 `{ scroll.verticalThumb() }`/
    `{ scroll.horizontalThumb() }`。lambda 只在 `draw` 时读，不存在
    构造期回调；顺序只是让人读得出来源。

- [x] **Q-T79-5 公开入口与测试钩子的处置**：
  - `refreshViewport()`、`restoreScroll`、`scrollOffsets` 留 1 行
    委派，6 个测试钩子签名不变；`MainScreen`/`MainViewModel`/测试零改动，
    归 T-0085 统一收尾。

- [x] **Q-T79-6 是否新增 JVM 测试**：
  - **不新增**（延续 T-0076/T-0077/T-0078）。理由：控制器是
    `EditorScrollGeometry`/`EditorScrollBar` 的胶水，纯逻辑已由 19 个
    JVM 用例覆盖；`scrollContentTo`/`restoreScroll` 的行为只在事件级
    可见，假 host 测试会重复仪器测试的断言。假 host 单测并入
    `backlog.md` §4.8 的“测试欠账”。

- [x] **Q-T79-7 `textAreaWidthPx`/`computeLayoutWindowPx`/
  `relayoutIfWindowChanged`/`ensureVisibleLinesLaidOut` 的归属**：
  - 背景：`backlog.md` §4.8 的 T-0079 行与 T-0076 审查记录字面要求
    “从 `EditorLayoutController` 抽出”这四个函数；本任务单按推荐方案
    **不抽**，需要人类确认，否则就是与既有记录矛盾。
  - 推荐：留在 `EditorLayoutController`。理由：（a）四项都是“排版窗口
    测量 + 重排版”，不写 `scrollX/scrollY`（`relayoutIfWindowChanged`
    只读它们），是布局职责；（b）调用方不只有滚动——`setSoftWrap`
    （`EditorView.kt:2615`，T-0084）用 `textAreaWidthPx`，T-0080 的边缘
    自动滚动要直接 `loadViewport` + `ensureVisibleLinesLaidOut`，抽走会
    让后续任务同时依赖两个控制器；（c）`EditorLayoutController.
    loadViewport` 自身就在窗口内重排版，抽走会立刻形成布局控制器到滚动
    控制器的反向依赖。
  - 备选：按字面抽进 `EditorScrollController`，由它转发给视图与 T-0080/
    T-0084；代价是布局控制器加一个回调，且 `textAreaWidthPx` 的读取方
    （`setSoftWrap`）要跨控制器调用。

## 验收标准

- [x] **V1** 新增 `editor/EditorScrollController.kt`：`internal class`，
  构造签名与范围 §2 一致；KDoc 含“单位/线程/状态所有权/边界”四项，
  并写明允许的间接 FFI；`rg -n 'import android.view.View'` 在该文件为空，
  `rg -n 'EditorView'` 只命中 KDoc 与 `EditorViewHost`/`EditorViewportSnapshot`
  之类类型名。（实测：`import android.view.View` 无结果；`EditorView` 仅命中
  `[EditorViewHost]`×2 与参数 `host: EditorViewHost`）
- [x] **V2** 上表 13 个函数在 `EditorView.kt` 中不再有实现体：
  逐个 `rg -n 'private fun <名字>'` 均无结果（实测 13/13 为 0）；
  `restoreScroll` 只剩 1 行委派；`rg -n 'layout\.layoutCache =|
  layout\.layoutWindowPx =|layout\.maxLineWidth =|layout\.visibleRows ='
  EditorView.kt` 无结果。
  - 事实修正：该模式的字面全量检查不可能在本任务成立——
    `onDocumentOpened`（`EditorView.kt:2139-2140`）与 `invalidateAll`
    （`2470-2471`）仍会写 `layout.maxLineWidth`/`layout.layoutWindowPx`，
    两者明确归 T-0084（本任务“不包含”第 7 条）。实际判据改为：
    `onSizeChanged` 内无写入（已改为 `scroll.onViewSizeChanged(...)`），
    `rg` 的 4 处残余均为 T-0084 的两个函数。
  - `rg -n 'layout\.layoutCache =|layout\.visibleRows ='` 实测无结果。
- [x] **V3** 指标（实测）：`EditorView.kt` **2497** 行（≤ 2500）；
  `private fun` = **63**；`override fun` = **28**、`override val` = **19**、
  `ForTest` = **32**（与基线 `7dd8935` 相同）；
  `EditorScrollController.kt` **362** 行（预期 280–340，超出约 22 行：
  V1 要求的四段类 KDoc（约 41 行）加 §4 未列出的 5 个成员——
  见“实现记录”）。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、`scroll`
  字段块、2 个渲染器 lambda、`computeScroll`/`onSizeChanged`/
  `restoreScroll`/`scrollOffsets`/`refreshViewport` 的 1–2 行委派、
  调用点改名、13 个函数体（含 KDoc 与两个 region 注释）删除、
  `EditorLayoutController.applyViewSize` 与 `onSizeChanged` 搬运块；
  不存在条件/顺序/注释改写。
  - 已逐 hunk 核对（见“实现记录”）。超出字面清单的只有
    `EditorRenderer.kt` 的一行 KDoc 事实修正（原文写“滚动几何仍在视图
    （T-0079）”，本任务后已不成立）与新增成员的 KDoc。
- [x] **V5** `git diff --stat` 在上述路径为空：`app/src/test`、
  `app/src/androidTest`、`app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`。（实测：空）
- [x] **V6** `./gradlew --offline :app:ktlintCheck :app:assembleDebug
  :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部
  `BUILD SUCCESSFUL`，命令与结果摘要写入“交接记录”。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0 errors、
  0 skipped（T-0078 基线），且 `EditorScrollGeometryTest`、
  `EditorScrollBarTest`、`EditorLineLayoutCacheTest`、
  `TabWidthParityTest` 均在报告中且通过。（实测：535 / 0 / 0 / 0；
  四类分别为 14 / 5 / 10 / 1 例，全绿）
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorScrollController (T-0079)`；在
  `refactor/t79-editor-scroll` 上；无 `CHANGELOG.md` 改动。
- [x] **V9** “不改行为”八条逐条核对并记录：软换行归零、半屏 overscroll、
  早退、写入与刷新顺序、`refreshViewport` 的锚点与四项顺序、
  滚动条命中与`forceFinished`、`restoreScroll` 的两条分支、
  无帧时不重绘不弹菜单。（核对结论见“实现记录” §3）
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的 960–975（`computeScroll`）、1063–1259（两个
   region）、1955–2000（`onSizeChanged` 与 `refreshViewport` 入口）、
   2110–2160（`refreshViewport` 与测试钩子）、2500–2530
   （`scrollOffsets`/`restoreScroll`），确认接收者替换表；读
   `EditorLayoutController.kt` 的 `visibleRowsFor`/`ensureCacheCapacity`。
2. 在 `EditorLayoutController` 加 `applyViewSize(rows, widthChanged)`，
   把 `onSizeChanged` 的四行写入逐字搬入；编译。
3. 新建 `EditorScrollController.kt`：先搬 `contentHeight`/
   `maxScrollX`/`maxScrollY`/`clampScrollOffsets`/
   `revealCaretHorizontally`，再搬 `scrollContentBy`/`scrollContentTo`/
   `refreshViewport`/`restoreScroll`/`onViewSizeChanged`，最后搬
   滚动条四个函数与 `advanceFling`；编译。
4. `EditorView` 接上 `scroll` 字段、2 个 lambda、5 处 1–2 行委派，
   删除 13 个函数体与 `onSizeChanged` 的写入；编译。
5. `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
6. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
7. 更新本任务单、`backlog.md` §4.8 的 T-0079 行，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  实测：`adb devices` 输出 “List of devices attached” 后为空。

## 实现记录（2026-12-13）

### 1. §4 对外方法清单之外的 5 个成员

任务单 §4 写“其余为 `private fun`”，但完成搬运后以下五个函数仍必须被
搬运范围之外的现存调用点读到，否则只能改语句/加转发层（V4 禁止）：

| 成员 | 调用点 | 归属后续任务 |
|---|---|---|
| `maxScrollX()` / `maxScrollY()` | `gestureDetector.onFling` 的 `scroller.fling` 上界、测试钩子 `maxScrollXPixels`/`maxScrollYPixels` | T-0082 / T-0085 |
| `contentHeight()` | `refreshSelectionVisual` | T-0080 |
| `clampScrollOffsets()` | `refreshSelectionVisual`；另外是 `EditorLayoutController` 构造参数的 `clampScrollOffsets` 回调（`{ scroll.clampScrollOffsets() }`） | T-0080（回调） |
| `revealCaretHorizontally()` | `refreshSelectionVisual` | T-0080 |

这五个在 T-0080/T-0082 搬完后可以重新收为 `private`。这也是
`EditorScrollController.kt` 到 362 行（预期 280–340）的另一部分原因；
剩余差异是 V1 要求的类 KDoc（单位/线程/状态所有权/边界）。

### 2. `onSizeChanged` 收口

- `EditorLayoutController.applyViewSize(rows, widthChanged)` 搬入原宽度分支
  的四处写入与 `ensureCacheCapacity` 分支，注释（宽度/IME 语义）随之
  搬入。
- `EditorScrollController.onViewSizeChanged(heightPx, widthChanged)` 依次：
  `visibleRowsFor(heightPx)` → `applyViewSize` → `updateGutterWidth` →
  `refreshViewport`，与今天四步同序。
- 视图的 `override` 只剩 `super` + 1 行 + `requestWrapColumnsIfNeeded()`。
- `layoutController` 的 `clampScrollOffsets` 回调改为
  `{ scroll.clampScrollOffsets() }`；`scroll` 字段必须显式标注类型
  （`private val scroll: EditorScrollController`），否则 Kotlin 对
  “字段初始化器互相引用”报递归类型推断错误。lambda 只在调用时取
  `scroll`，构造期不会访问。

### 3. 不改行为清单（V9）

1. 软换行归零：`maxScrollX()` 仍 `if (layout.softWrapEnabled) 0f`，
   `clampScrollOffsets()` 仍先把 `scrollX` 归零。
2. 半屏 overscroll：`overscrollPx = host.heightPx / 2f`，`lineCount`/
   `lineHeight` 入参不变。
3. 早退：`scrollContentTo` 仍是 `width/height <= 0` 与“两个夹取后偏移都
   没变”两道 `return`。
4. 顺序：写入偏移 → `relayoutIfWindowChanged` →
   `ensureVisibleLinesLaidOut` → `refreshLineLabels` → `invalidate`。
5. `refreshViewport`：锚点仍是 `firstVisibleRow()`；`followCaret` 时
   `scrollYToRevealRow` → `clamp` → `revealCaretHorizontally` → `clamp`，
   `false` 时四项全跳过；末尾 `ensureVisibleLinesLaidOut` + `invalidate`。
6. 滚动条：`scrollBarThickness`/`scrollBarTouchWidth` 命中区、点轨道把
   拇指中心移到手指、按下时 `forceFinished(true)`。
7. `restoreScroll`：`width/height <= 0` 时只写偏移直接返回；否则
   `loadViewport` → `clamp` → `ensureVisibleLinesLaidOut` →
   `refreshLineLabels` → `invalidate`。
8. 惯性：`advanceFling()` 返回 false 时视图直接 `return`，既不重绘也不
   弹菜单；有帧且 `flingFinished` 时 `showPendingSelectionMenu()`，否则
   `postInvalidateOnAnimation()`——与原 `computeScroll` 等价。

### 4. 超出清单的一行 KDoc

`EditorRenderer.kt` 类 KDoc 原写“两个 thumb lambda 读的滚动几何仍在视图
（T-0079）”，本任务后不再成立，改为“from the scroll controller”。只改
这一句，不动代码（conventions §8 要求不留与代码矛盾的说明）。

## 交接记录

- 日期：2026-12-13
- 分支与提交：`refactor/t79-editor-scroll`（本条提交）；提交作者
  `--author 'deepseek-v4p1-flash-1017'`
- 已完成：Q-T79-1…Q-T79-7 按推荐方案落地；`EditorScrollController`
  新增（362 行）；`EditorLayoutController.applyViewSize`；13 个函数从
  `EditorView` 删除；视图接线（字段、2 个 lambda、`computeScroll`、
  `onSizeChanged`、5 处入口委派、测试钩子）；任务单与 `backlog.md` §4.8
  更新。
- 指标（实测）：`EditorView.kt` **2497** 行、`private fun` **63**、
  `override fun` **28**、`override val` **19**、`ForTest` **32**；
  `EditorScrollController.kt` **362** 行；`EditorLayoutController.kt` 498 行。
- 测试结果（实际运行）：
  - `./gradlew --offline :app:ktlintCheck` → `BUILD SUCCESSFUL in 23s`
  - `./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
    :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL in 39s`；
    `testDebugUnitTest` 报告 54 个 XML / **535 用例 / 0 failures /
    0 errors / 0 skipped**；`EditorScrollGeometryTest` 14、
    `EditorScrollBarTest` 5、`EditorLineLayoutCacheTest` 10、
    `TabWidthParityTest` 1，全绿。
  - 仪器测试：`adb devices` 无设备，按 Q32 只编译，不声称通过。
- 未完成：review；仪器测试（`EditorTouchInstrumentedTest` 等）在设备可用
  时补跑。
- 下一步建议：审查时重点看 §“实现记录” 1 的 5 个成员可见性、
  `applyViewSize` 的搬运、以及 `scroll` 字段的初始化顺序（
  `layoutController` 的回调 → `scroll`）。

## 交接记录（起草）

- 日期：2026-12-13（起草）
- 分支与提交：`refactor/t79-editor-scroll`
- 已完成：任务单起草；`backlog.md` §4.8 的 T-0079 行补充任务单与分支
- 未完成：Q-T79-1…Q-T79-7 确认；实现与验证
- 测试结果：未运行
- 下一步建议：由实现 agent 按“计划”执行。
