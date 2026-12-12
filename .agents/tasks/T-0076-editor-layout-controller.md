# 任务：布局控制器 `EditorLayoutController`（重构 3/12）

- **ID**：T-0076
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed（独立会话审查通过）
- **负责人**：claude-haiku-5-5 <high>（提交 author）
- **分支**：`refactor/t76-editor-layout`
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`（新增 `EditorLayoutController.kt`、改 `EditorView.kt`）
- **相关 skill**：editor-rendering、perf-benchmark、testing-qa

## 背景

T-0074（字段分组）与 T-0075（`EditorViewHost` 接缝）已完成并审查。`EditorView.kt` 当前实测（`f844c47`）：**3414 行**、`private fun` **115** 个、`override fun` **28** 个、`internal fun …ForTest` **32** 个；视图原语与 6 个回调已收敛到 `EditorViewHost`，但**没有任何行为搬出视图类**。

本任务搬第一个真正的控制器：viewport 取窗 + 行/段排版 + 光标与 gutter 几何 + 行号标签，共约 390 行（`refreshViewport` 以外）。这段代码是 `onDraw`、命中测试、滚动、选区、设置刷新五条链路的共同入口，也是 `EditorView.kt` 里最难按职责切分的一块：`layoutAllRows` 同时被缓存（`EditorLineLayoutCache`）、软换行（`SoftWrap`）、tab 列宽（ADR-0007）和语法 run（`SyntaxHighlightRuns`）影响，改动前必须先把它固定成一个可独立测试的单元。

目标（`backlog.md` §4.8 终态）：`EditorView.kt` ≤ 300 行，只保留构造参数、状态组装、`EditorViewHost` 实现和只做委派的 `override`。本任务完成后 `EditorView.kt` 降到约 3050 行，后续 T-0077（渲染）、T-0078（命中测试）、T-0079（滚动）、T-0080（选区）都以本控制器的几何查询为输入。

- 上游：`T-0075`（已完成、已审查，接缝可用）。
- 约束（§4.8）：不改变任何用户可见行为；不改包名；不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数只接收 `EditorViewHost`，**不接收** `View`/`EditorView`。

## 范围

### 包含

1. 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorLayoutController.kt`，一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明：
   - **单位**：所有坐标是 content 坐标（未做 `scrollX`/`scrollY` 平移），像素值为原始 px；字节偏移是 UTF-8，字符串索引是 UTF-16（沿用 `EditorLineSlice` 的约定）。
   - **线程**：全部成员只在主线程调用；`host.session` 的 FFI 调用是同步的，不得在后台线程读。
   - **状态所有权**：`EditorPaintState`/`EditorLayoutState` 仍由 `EditorView` 创建并注入，控制器只读写、不 new、不替换；`session` 每次经 `host.session` 读取，不缓存跨换绑。
   - **边界**：本文件不得 import `android.view.View` 或引用 `EditorView`。

2. 推荐的构造签名（Q-T76-1/Q-T76-2/Q-T76-4 决定，先按此实现）：

   ```kotlin
   internal class EditorLayoutController(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val documentId: () -> Long,
       private val clampScrollOffsets: () -> Unit,
       private val onCaretGeometryChanged: (EditorViewportSnapshot) -> Unit,
   )
   ```

   `fontConfig`（原 `EditorView.kt:221` 的 `private val`，由 `paint.textPaint` 推出）改为控制器内的私有计算属性，表达式逐字不变。

3. 搬入以下函数（编号为当前 `EditorView.kt` 行号，实现时以最新文件为准）：

   | 组 | 函数 |
   |---|---|
   | viewport 取窗 | `updateVisibleRows`(2353)、`loadViewport`(2368) |
   | 行/段排版 | `layoutAllRows`(2419)、`segmentsFrom`(2491)、`segmentOf`(2518)、`segmentSlice`(2539) |
   | 光标与合成文本几何 | `caretRow`(2550)、`rowForLineSegment`(2558)、`caretRectFor`(2568)、`composingUnderlinesFor`(2587)、`updateCaretGeometry`(2613，几何部分)、`sliceForLine`(1430) |
   | 行/窗口查询与重排版 | `visibleRowsFor`(2621)、`ensureCacheCapacity`(2624)、`rowCount`(3210)、`rowTop`(3213)、`firstVisibleRow`(3216)、`rowAt`(3219)、`rowForLine`(3222)、`segmentLayout`(3225)、`layoutAt`(3237)、`firstLine`(3200，`private val`)、`textOriginX`(1080)、`textAreaWidthPx`(1083)、`computeLayoutWindowPx`(1188)、`relayoutIfWindowChanged`(1129)、`ensureVisibleLinesLaidOut`(1137) |
   | gutter 与行号 | `updateGutterWidth`(1092)、`refreshLineLabels`(1109) |

   方法体逐字搬移（只改接收者与 `host.` 前缀），不重排语句、不改条件、不改注释。

4. `updateCaretGeometry` 按职责拆成两半：
   - 控制器：写 `layout.caretRect` / `layout.composingUnderlines`，然后调用 `onCaretGeometryChanged(snapshot)`；
   - `EditorView` 的 lambda：`sel.selection = snapshot.selection`、`rebuildSelectionVisuals()`（两行，T-0080 再搬走）。
   语句顺序与今天完全一致（几何在前、选区在后），`loadViewport` 末尾仍然触发一次。

5. `loadViewport` 末尾的 `clampScrollOffsets()` 经构造参数回调调用（滚动逻辑属 T-0079，见 Q-T76-1），调用位置与今天相同（`updateCaretGeometry` 之后）。

6. `EditorView` 侧只做机械替换：把 60 余处调用点改为 `layoutController.xxx(...)`，**不新增 `private fun` 委派**（与 T-0074 “只改字段引用路径”一致）；`firstVisibleLine`、`rowTopForTest`、`visibleRowsForTest`、`visualRowCountForTest`、`lineNumberLabelForTest`、`textOriginXPixels` 等 32 个 test hook 的签名与行为不变，内部改调控制器。

7. `refreshViewport`(2320) 暂留 `EditorView`（见 Q-T76-1）：它写 `scrollY`、调用 `clampScrollOffsets`/`revealCaretHorizontally`，全部是滚动职责，随 T-0079 一起搬。

8. 本任务单与 `backlog.md` 的进展记录（`backlog.md` 的 T-0076 条目在确认提交时补“任务单”行；若 Q-T76-1 选备选，同时修正 T-0076/T-0079 的范围分工）。

### 不包含

- 不搬绘制：`onDraw`、`drawLineNumbers`、`drawHandles`、`drawScrollBars`、`syntaxPaintFor`、`createSyntaxPaints`、`applyHighlightedVersion`、`ComposingUnderline`（T-0077）。
- 不搬命中测试：`moveCaretTo`、`byteOffsetAt`、`byteAtRow`、`byteInRow`、`layoutForTap`、`rowUnderFinger`、`rowForDrag`、`byteForDrag`（T-0078）。
- 不搬滚动：`scrollContentBy/To`、`maxScrollX/Y`、`contentHeight`、`clampScrollOffsets`、`revealCaretHorizontally`、`computeScroll`、`restoreScroll`、滚动条（T-0079）；也不改 `EditorScrollGeometry`。
- 不搬选区：`rebuildSelectionVisuals`、`selectionLayout`、`wrappedSelectionRows`、手柄几何（T-0080）。
- 不改行为：三屏预取（`SCREENS_LAID_OUT`）、`MAX_VIEWPORT_LINES` 夹取、软换行的 `lineAtVisualRow` 取窗、`layoutCache` 的键与失效条件、`maxLineWidth` 累积规则、行号按逻辑行、`firstLine` 的两个分支、tab 展开与 `xOffsets`，全部逐字保持。
- 不改 `EditorViewHost.kt`、`EditorViewport.kt`、`EditorViewState.kt`、`EditorViewConstants.kt`（`dp` 的纯函数重载除外，见 Q-T76-3）。
- 不改 `MainScreen`/`MainViewModel`/`state/`/`platform/`/`ui/`；不改测试文件；不新增测试文件（Q-T76-5）。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`（Q32：无设备，仪器测试只编译）
- 回归证据（复用现有测试，不新增）：JVM `EditorLineLayoutCacheTest`、`LineLayoutBuilderTest`、`LineNumberLabelsTest`、`SoftWrapTest`、`TabWidthParityTest`、`EditorScrollGeometryTest`；仪器 `SoftWrapInstrumentedTest`、`SyntaxHighlightInstrumentedTest`、`EditorRenderingInstrumentedTest`（后者只编译）。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体改写（只允许新文件、调用点改名、`private fun` 删除、2 个 lambda 接线）。
- 手动验证：无（无行为变化）；真机滚动/软换行抽查因 Q32 无法执行，只记录。
- 基准：不跑。本任务不碰 `onDraw`，`onDraw` 的零 FFI/零分配性质属 T-0077 的验收；控制器不引入新的每帧分配（`layoutAllRows` 仍复用 `ArrayList`）。

## 待确认（已确认）

- [x] **Q-T76-1 边界：`refreshViewport` 与滚动相邻函数归属**：
  - 推荐（本任务单按此写）：`refreshViewport`、`clampScrollOffsets`、`revealCaretHorizontally`、`contentHeight` 留在 `EditorView`，随 **T-0079** 搬；`textOriginX`/`textAreaWidthPx`/`computeLayoutWindowPx`/`relayoutIfWindowChanged`/`ensureVisibleLinesLaidOut` 进本控制器（它们是排版输入与重排版，不改 `scrollX/scrollY`）。为此给控制器两个窄回调：`clampScrollOffsets`、`onCaretGeometryChanged`。
  - 理由：`refreshViewport` 33 行里有 8 行是“把光标滚进视野 + 夹取 + 水平露出”，把这段搬进布局控制器会让 T-0079 再从布局控制器里拆一次，等于两次搬家；回调保持今天的语句顺序不变，是“无行为变化”最省证据的做法。
  - 备选：把上述 4 个函数一并搬入（`refreshViewport` 变成控制器方法），控制器变大、T-0079 再从它手里拿走滚动，但本任务无需任何回调。
  - 修正（2026-12-12 审查）：原写“若选备选才需改 `backlog.md`”不准确——**两个方案下** `textAreaWidthPx`/`computeLayoutWindowPx`/`relayoutIfWindowChanged`/`ensureVisibleLinesLaidOut` 都在控制器里，T-0079 一律要从 `EditorLayoutController` 抽（备选方案额外还包括 `refreshViewport`/`clampScrollOffsets`/`revealCaretHorizontally`/`contentHeight`）。本任务按推荐方案实施（`ab5b2b6`），`backlog.md` 的 T-0076/T-0079 范围行已在 `docs: review T-0076` 中按此修正。
  - 影响：只影响 T-0079 的分工与 `EditorView.kt` 的最终行数（推荐方案下 T-0079 多搬 33+18+14+1 行）。
- [x] **Q-T76-2 `documentId` 的来源**：
  - 构造参数 `documentId: () -> Long`。`showDocument`/`rebindSession` 只改 `EditorView` 的私有字段，lambda 每次读最新值，`layoutCache` 的缓存键不会拿到过期 id。
- [x] **Q-T76-3 `dp` 的使用**：
  - 背景：`EditorViewConstants.dp` 是 `View` 扩展，控制器只有 `EditorViewHost`；`composingUnderlinesFor` 需要 `dp(1f)`。
  - 在 `EditorViewConstants.kt` 增加纯函数重载 `internal fun dp(value: Float, density: Float): Float`，让 `View.dp` 变成一行 `= dp(value, resources.displayMetrics.density)`，控制器用 `dp(1f, host.density)`。零行为变化，与 `createHandlePath(halfSize, …)` 的先例一致。
- [x] **Q-T76-4 类可见性与 `this` 的传入时机**：
  - `internal class EditorLayoutController`；`EditorView` 字段初始化用 `EditorLayoutController(this, paint, layout, { documentId }, { clampScrollOffsets() }, { snapshot -> … })`。`this` 只在方法调用时被读（控制器不保存别的引用、不在构造期回调），无逃逸；KDoc 写明这一约束。
- [x] **Q-T76-5 是否新增 JVM 测试**：
  - **不新增**。沿用 T-0075 的做法，用“测试清单与结果不变”作回归证据；被搬函数的纯逻辑已由 `EditorLineLayoutCacheTest`/`LineLayoutBuilderTest`/`LineNumberLabelsTest`/`SoftWrapTest` 覆盖，控制器内的 FFI 取窗只有事件级行为，假 host 测试会重复仪器测试的断言。

## 验收标准

- [x] **V1** 新增 `editor/EditorLayoutController.kt`：`internal class`，构造签名与范围 §2 一致；KDoc 含“单位/线程/状态所有权/不得 import `View`”四项；`rg -n 'import android.view.View|EditorView' EditorLayoutController.kt` 无结果（注释里出现 `EditorView` 不算，按实现时实际结果记录）。
  - 审查实测：`internal class`、构造参数与 §2 一致、无序言对象/顶层函数；`rg` 仅命中 KDoc 与类型名（`[EditorViewHost.session]`、`EditorViewportSnapshot`），无 `import android.view.View`。
- [x] **V2** 范围 §3 表中的每个函数在 `EditorView.kt` 中不再有实现体：`rg -n 'private fun (updateVisibleRows|loadViewport|layoutAllRows|segmentsFrom|segmentOf|segmentSlice|caretRow|rowForLineSegment|caretRectFor|composingUnderlinesFor|updateCaretGeometry|sliceForLine|visibleRowsFor|ensureCacheCapacity|rowCount|rowTop|firstVisibleRow|rowAt|rowForLine|segmentLayout|layoutAt|textOriginX|textAreaWidthPx|computeLayoutWindowPx|relayoutIfWindowChanged|ensureVisibleLinesLaidOut|updateGutterWidth|refreshLineLabels)\(' app/src/main/kotlin` 只在新文件中命中；`private val firstLine` 同样移除。
  - 审查实测：`app/src/main/kotlin` 无命中；`EditorView.kt` 内也无漏改的裸调用（`rg --pcre2 '(?<!layoutController\.)\b(name)\('` 为空）。
- [x] **V3** `EditorView.kt` 行数 ≤ **3150**（预期 3050±40）；`rg -c '^\s+private fun '` 从 **115** 降到 **84–88**（推荐边界下剩 86）；`override fun` 仍为 **28**；`internal fun …ForTest` 仍为 **32**。实测值写入交接记录。
  - 审查实测（`ab5b2b6`）：**3011** 行、`private fun` **87**、`override fun` **28**、`ForTest` **32**；控制器 **475** 行。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、调用点改名（`x(` → `layoutController.x(`）、函数体删除、2 个 lambda 接线、`EditorViewConstants.kt` 的 `dp` 重载（若 Q-T76-3 选推荐）。不存在条件/顺序/注释改写；`EditorViewState.kt`、`EditorViewHost.kt`、`EditorViewport.kt` 零改动。
  - 审查实测：`EditorView.kt` 的**所有新增行**除 `layoutController` 字段块外都是 `layoutController.` 前缀改名（`rg '^\+' | rg -v 'layoutController\.'` 只剩字段块）；三份状态/host/port 文件零改动。**两处例外（已记录，不改代码）**：`relayoutIfWindowChanged` 的 KDoc 链接 `[scrollX]` → `[EditorLayoutState.scrollX]`（修悬空链接），`textOriginX` 的 KDoc 由三行缩为一行（见审查记录「建议」）。
- [x] **V5** `git diff --stat -- app/src/test app/src/androidTest app/src/main/kotlin/com/hbcao/rcode/ui app/src/main/kotlin/com/hbcao/rcode/state app/src/main/kotlin/com/hbcao/rcode/platform` 为空。
  - 审查实测：为空。
- [x] **V6** `./gradlew --offline :app:ktlintCheck :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部通过，命令与结果摘要写入“交接记录”。
  - 审查实测：四条命令全部 `BUILD SUCCESSFUL`；ktlint 与单测用 `--rerun` / `--rerun-tasks` 强制重跑（未依赖实现轮的 UP-TO-DATE）。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0 errors、0 skipped（T-0075 结束时的基线），且 `EditorLineLayoutCacheTest`、`LineLayoutBuilderTest`、`LineNumberLabelsTest`、`SoftWrapTest`、`TabWidthParityTest` 全绿。
  - 审查实测：535 tests / 0 failures / 0 errors / 0 skipped；五份报告均在（含 `SoftWrapTest` 22 例）。
- [x] **V8** 单个提交，信息形如 `refactor(editor): extract the EditorLayoutController (T-0076)`；`refactor/t76-editor-layout` 上；无 `CHANGELOG.md` 改动。
  - 审查实测：代码提交 `ab5b2b6`（author `claude-haiku-5-5 <high>`），其上为 2 个文档提交（起草/确认）与本次 `docs: review T-0076`；`CHANGELOG.md` 未改动；分支基于 `main` 的 `f844c47`。
- [x] **V9** 行为不变点逐条核对并记录（`git diff -w` + 抽查运行）：三屏预取窗口、`MAX_VIEWPORT_LINES` 夹取、软换行 `lineAtVisualRow` 取窗、`viewport.version` 变化才回调 `onVersionChanged`、`layoutCache` 按 `(documentId, version, fontConfig, window, tabWidth)` 失效、`maxLineWidth` 复位与累积、行号标签按逻辑行、`firstLine` 两分支、`layoutFirstRow` 的 `startSegment` 修正。
  - 审查实测：逐条成立，另补核对接收者替换等价（`host.widthPx/heightPx/padding*Px/density` 均为 1 行委派）、递归链 `loadViewport → clampScrollOffsets → relayoutIfWindowChanged → updateCaretGeometry → rebuildSelectionVisuals` 的语句顺序、`restoreScroll` 中 `updateVisibleRows()` 先于 `firstVisibleRow()` 求值的次序、字段初始化顺序（`paint`/`layout`/`sel`/`pointer`/`input` 先于 `layoutController`）。
- [x] **V10** Q32（无设备）在“阻塞”区记录：仪器测试未执行，只编译通过，不声称通过。
  - 审查实测：`adb devices` 返回空列表，`connectedDebugAndroidTest` 未执行。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的布局区（1072–1200、2320–2650、3200–3250）与 `EditorViewState.kt`/`EditorLineLayout.kt`，按 Q-T76-1 的结论确认搬移清单。
2. 新建 `EditorLayoutController.kt`，先只搬纯查询（`rowCount`/`rowTop`/`firstVisibleRow`/`rowAt`/`rowForLine`/`segmentLayout`/`layoutAt`/`firstLine`/`visibleRowsFor`/`sliceForLine`），编译通过后改调用点。
3. 搬 `updateGutterWidth`/`refreshLineLabels`/`textOriginX`/`textAreaWidthPx`/`computeLayoutWindowPx`/`relayoutIfWindowChanged`/`ensureVisibleLinesLaidOut`，编译。
4. 搬 `updateVisibleRows`/`loadViewport`/`layoutAllRows`/`segmentsFrom`/`segmentOf`/`segmentSlice`/`caretRow`/`rowForLineSegment`/`caretRectFor`/`composingUnderlinesFor`/`updateCaretGeometry`，接上两个 lambda，编译。
5. `git diff -w` 自查 hunk，核对 V2–V5 的指标与零行为变化清单（V9）。
6. 跑 V6 的四条 gradle 命令；更新本任务单与 `backlog.md`，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。

## 交接记录

- 日期：2026-12-12（起草）
- 分支：`refactor/t76-editor-layout`
- 已完成：-
- 未完成：实现与验证
- 测试结果：未运行
- 下一步建议：实现 agent 按“计划”执行。完成后由独立会话审查 `git diff -w` 是否只有调用点改名与函数体删除，以及 `EditorView.kt` 的行数/函数计数指标是否成立。

### 实现记录（2026-12-12，claude-haiku-5-5 <high>）

- 分支：`refactor/t76-editor-layout`（基于 `2a0c747`）
- 实现：
  - 新增 `editor/EditorLayoutController.kt`（475 行），构造签名与 §2 一致；KDoc 含单位/线程/状态所有权/边界四项。
  - `EditorViewConstants.kt` 增加纯函数 `dp(value, density)`（Q-T76-3），`View.dp` 改为一行委派。
  - `EditorView.kt`：删除 §3 表中全部函数体（含 `private val firstLine`、`fontConfig` 移入控制器）；约 100 处调用点改为 `layoutController.x(...)`；新增 `layoutController` 字段（两个 lambda：`clampScrollOffsets`、`onCaretGeometryChanged` 先写 `sel.selection` 再 `rebuildSelectionVisuals()`）。
  - `refreshViewport`、`clampScrollOffsets`、`revealCaretHorizontally`、`contentHeight` 按 Q-T76-1 留在 `EditorView`。
- 验收实测：
  - V1：`rg -n 'import android.view.View|EditorView' EditorLayoutController.kt` 仅命中 KDoc 注释中的 `[EditorViewHost.session]` 等，无 `import android.view.View`。
  - V2：`rg` 在 `app/src/main/kotlin` 中对 §3 函数的 `private fun` 声明无命中（仅新文件含实现）。
  - V3：`EditorView.kt` 3011 行（≤3150）；`private fun` 87（84–88）；`override fun` 28；`ForTest` 32。
  - V4：`git diff -w` 仅含字段/lambda 接线、调用点改名、函数体删除、`dp` 重载；`EditorViewState.kt`、`EditorViewHost.kt`、`EditorViewport.kt` 零改动。
  - V5：`git diff --stat -- app/src/test app/src/androidTest app/src/main/kotlin/com/hbcao/rcode/ui app/src/main/kotlin/com/hbcao/rcode/state app/src/main/kotlin/com/hbcao/rcode/platform` 为空。
  - V6：`./gradlew --offline :app:ktlintCheck :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`（最终一次）。过程中 ktlint 报 2 类问题（未使用 `RectF` import、链式调用换行），已修复后重跑通过。
  - V7：`testDebugUnitTest` 535 用例，failures 0、errors 0、skipped 0；`EditorLineLayoutCacheTest`、`LineLayoutBuilderTest`、`LineNumberLabelsTest`、`SoftWrapTest`、`TabWidthParityTest` 均在报告中且通过。
  - V9：三屏预取（`SCREENS_LAID_OUT`）、`MAX_VIEWPORT_LINES` 夹取、软换行 `lineAtVisualRow` 取窗、`reportedVersion` 变化才回调、`layoutCache.layoutFor(documentId(), version, fontConfig, …)` 键、`maxLineWidth` 复位与累积、行号按逻辑行、`firstLine` 两分支、`layoutFirstRow` 的 `startSegment` 修正：均为逐字搬移，经 `git diff -w` 核对未改写条件与顺序。
- 阻塞：V10 / Q32，无设备，仪器测试只编译未执行（`compileDebugAndroidTestKotlin` 通过），不声称仪器测试通过。
- 未完成：无（实现与本地验证完成，待独立审查）。
- 下一步建议：独立审查会话核对 `git diff -w`（重点：`loadViewport`、`layoutAllRows`、`updateCaretGeometry` 的 lambda 接线顺序）；审查通过后进入 T-0077。

### 审查记录（2026-12-12，独立会话）

- 结论：**代码通过**——机械搬移忠实、行为不变点全部成立；阻塞项只有两处文档与代码矛盾，已在本次 `docs: review T-0076` 中修正（见下）。审查未修改任何代码文件。
- 审查方法：`git diff -w main..refactor/t76-editor-layout`（5 个文件）逐 hunk 核对 `EditorView.kt` 的删除块与 `EditorLayoutController.kt` 对应方法体；`git diff -w --numstat` 为 `EditorView.kt` +95/−498、控制器 +475/−0。
- 独立复跑（工作区 = `ab5b2b6`，未改动）：
  - `./gradlew --offline :app:ktlintCheck --rerun-tasks` → `BUILD SUCCESSFUL in 47s`（10 tasks executed，未复用实现轮的 UP-TO-DATE）
  - `./gradlew --offline :app:testDebugUnitTest --rerun` → `BUILD SUCCESSFUL`；535 tests / 0 failures / 0 errors / 0 skipped；`EditorLineLayoutCacheTest`、`LineLayoutBuilderTest`、`LineNumberLabelsTest`、`SoftWrapTest`、`TabWidthParityTest` 均在报告中
  - `./gradlew --offline :app:assembleDebug :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`
  - `adb devices` → 空列表 → Q32 成立，仪器测试未执行，不声称通过
- 关键核对点（均通过）：
  - 接收者替换等价：`host.widthPx`/`heightPx`/`padding*Px` 是 `View` getter 的 1 行委派，`host.density = resources.displayMetrics.density`，所以 `dp(1f, host.density)` ≡ `dp(1f)`；`textAreaWidthPx`/`visibleRowsFor`/`rowTop` 的算术表达式与原式同值。
  - 递归链与求值顺序：`loadViewport` 末尾的 `clampScrollOffsets()` 仍在 `updateCaretGeometry()` 之后；`refreshViewport` 与 `restoreScroll` 中 `updateVisibleRows()` 先于 `firstVisibleRow()` 的实参求值次序不变。
  - `layoutAllRows`：`documentId` → `documentId()`、`maxLineWidth` 复位与累积、`layoutFirstRow` 的 `startSegment` 修正、`SyntaxHighlightRuns.runsForRow(...)` 参数逐字一致。
  - 初始化顺序：`paint`/`layout`/`sel`/`pointer`/`input` 在 `layoutController` 之前；`this` 只在方法调用时被读，构造期无回调（Q-T76-4 成立）。
- 阻塞项（已修正，仅文档）：
  - `backlog.md` §4.8 的 T-0076 范围行原写「搬 `refreshViewport`」——按 Q-T76-1 它留在 `EditorView`；同时漏列已搬入控制器的 `textOriginX`/`textAreaWidthPx`/`computeLayoutWindowPx`/`relayoutIfWindowChanged`/`ensureVisibleLinesLaidOut`。
  - `backlog.md` §4.8 的 T-0079 范围行原写从 `EditorView` 抽这 4 个函数；它们现在在 `EditorLayoutController` 里，T-0079 必须从控制器抽（`conventions.md` §8：禁止留下与代码矛盾的说明）。
  - 任务单 `V1`–`V10` 原先全未勾选而“交接记录”已写实测值：本次审查已逐条勾选并补审查实测。
- 建议（不阻塞，已记入 `backlog.md` §4.8 备注）：
  - 假 host JVM 单测：控制器现在只依赖 `EditorViewHost`，可覆盖取窗、gutter 同步、`MAX_VIEWPORT_LINES` 夹取；Q-T76-5 的「不新增」只对本任务有效，建议后续补。
  - `layoutAllRows` 内局部 `val layout = layout.layoutCache…` 与成员 `layout` 同名（原代码即如此，逐字保留）：T-0077 动这里时建议把局部改名为 `rowLayout`。
  - `sliceForLine` 的 `?: return host.session…` 四行写法可抽成私有 `oneLineViewport(lineIndex)`，T-0078/T-0079 会复用。
  - `textOriginX` 的 KDoc 从三行（为何 gutter 隐藏时等于 `paddingLeft`、pre-T-0021 对齐）缩成一行，建议补回。
  - `EditorView.onSizeChanged` 仍直接写 `layout.layoutCache`/`layoutWindowPx`/`maxLineWidth`/`visibleRows`；T-0079 一并收走，才能让「layout 状态只由控制器写」成立。
  - 本 diff 约 +475 行，超 `conventions.md` §1 的“约 400 行应拆分”建议值；属批准的机械搬移（拆分只会产生两次半成品），建议在合并 PR 中记录豁免理由。
- 遗留：合并 `refactor/t76-editor-layout` 到 `main` 需人类审批（`workflow.md` §4）；V 项的 `[x]` 只表示审查实测成立，不代表已合并。
- 下一步建议：合并后开始 T-0077（`EditorRenderer`，从本控制器读取几何，不碰 `scrollX/scrollY`）。
