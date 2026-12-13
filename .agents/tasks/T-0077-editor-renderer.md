# 任务：渲染器 `EditorRenderer`（重构 4/12）

- **ID**：T-0077
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed（独立会话审查通过，2026-12-13）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t77-editor-renderer`（实现分支；本任务单提交在
  `docs/m2-t77-editor-renderer-task`）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorRenderer.kt`、改 `EditorView.kt`）
- **相关 skill**：editor-rendering、perf-benchmark、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）
已完成并审查。当前实测（`4402487`）：`EditorView.kt` **3011 行**、
`private fun` **87**、`override fun` **22** + `override val` **6**（合计
28 个 override）、`internal fun …ForTest` **32**；`EditorLayoutController.kt`
475 行。绘制代码仍全在视图类里。

本任务把整条绘制链路搬进 `EditorRenderer`：`onDraw`(2836–2915)、
`drawLineNumbers`(2917)、`drawHandles`(2939)、`syntaxPaintFor`(2963)、
`drawScrollBars`(1231)、`applyHighlightedVersion`(2975)，连同注释共约
200 行。这是 T-0076 之后的第二个控制器，也是唯一一条“每帧都可能执行”
的路径：`onDraw` 的零 FFI 性质由 `EditorRenderingInstrumentedTest` 与
`SyntaxHighlightInstrumentedTest` 计数断言，搬迁时必须逐字保持。

`backlog.md` §4.8 的 T-0077 行原列 `createSyntaxPaints` 与
`ComposingUnderline`。**事实修正**：前者已随 `EditorPaintState` 在 T-0074
落在 `EditorViewState.kt:148`，后者已在 `EditorViewTypes.kt:8`，都不在
`EditorView.kt`；本任务不再搬这两项，`backlog.md` 的该行随本任务单一并
修正。

- 上游：T-0076 已把 viewport 取窗、行/段排版、`rowTop`/`firstVisibleRow`/
  `textOriginX`/`textAreaWidthPx` 收敛为控制器方法。渲染器**只读**它，
  不写 `scrollX`/`scrollY`（滚动归 T-0079）。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；不新增
  依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数只接收 `EditorViewHost` 与状态持有者，
  **不接收** `View`/`EditorView`；平台对象经 host 取得。

## 范围

### 包含

1. 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorRenderer.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：文本、选区、光标、组合下划线是 content 坐标（已 `translate`
     过 `-scrollX`/`-scrollY`）；gutter、手柄、滚动条是屏幕坐标（在
     `canvas.restore()` 之后绘制，T-0035 / Q-T35-1 / Q-T35-2）。
   - **线程**：只在主线程调用；`Canvas` 只在 `draw` 调用期间有效，不得
     缓存；`host.session` 的 FFI 只允许出现在 `applyHighlightedVersion`。
   - **状态所有权**：`EditorPaintState`/`EditorLayoutState`/
     `EditorSelectionInteractionState` 由 `EditorView` 创建并注入，渲染器
     只读写、不 new、不替换；`layout.drawnRunCount` 由渲染器写。
   - **边界**：本文件不得 import `android.view.View` 或引用 `EditorView`；
     `draw` 内零 FFI、不新建集合/对象（`Thumb` 除外，见 V9 的既有分配）。

2. 推荐的构造签名（Q-T77-1 / Q-T77-2 / Q-T77-5 决定，先按此实现）：

   ```kotlin
   internal class EditorRenderer(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val selection: EditorSelectionInteractionState,
       private val geometry: EditorLayoutController,
       private val verticalThumb: () -> EditorScrollBar.Thumb?,
       private val horizontalThumb: () -> EditorScrollBar.Thumb?,
   )
   ```

   对外只有两个方法：`fun draw(canvas: Canvas)` 与
   `fun applyHighlightedVersion(version: Long)`。`EditorView` 侧：

   ```kotlin
   override fun onDraw(canvas: Canvas) {
       super.onDraw(canvas)
       renderer.draw(canvas)
   }

   fun applyHighlightedVersion(v: Long) = renderer.applyHighlightedVersion(v)
   ```

3. 搬入以下函数（行号为 `4402487` 的当前值，实现时以最新文件为准）：

   | 函数 | 行号 | 说明 |
   |---|---|---|
   | `drawScrollBars` | 1231 | 屏幕坐标；两个 thumb 经构造 lambda 取 |
   | `onDraw` | 2836–2915 | 拆成 `draw`，`super.onDraw` 留在视图 |
   | `drawLineNumbers` | 2917 | 屏幕坐标；`paddingLeft` → `host.paddingLeftPx` |
   | `drawHandles` | 2939 | `isFocused`/`width` 换成 host 成员 |
   | `syntaxPaintFor` | 2963 | 只索引 `paint.syntaxPaints` |
   | `applyHighlightedVersion` | 2975 | 唯一的 FFI：一次 `session.viewport` |

   方法体逐字搬移（只改接收者与 `host.`/`geometry.` 前缀），不重排语句、
   不改条件、不改注释。`onDraw` 内的 `width`/`height`/`paddingLeft`/
   `paddingRight`/`paddingTop`/`paddingBottom` 分别换成
   `host.widthPx`/`heightPx`/`paddingLeftPx`/`paddingRightPx`/
   `paddingTopPx`/`paddingBottomPx`；`layoutController` 换成 `geometry`；
   `sel` 换成 `selection`；`invalidate()` 换成 `host.invalidate()`。

4. 构造顺序：`renderer` 字段声明在 `layoutController` 之后（依赖它），
   两个 lambda 为 `{ verticalScrollBarThumb() }`、`{ horizontalScrollBarThumb() }`；
   `this` 只在方法调用时被读，构造期不回调（与 Q-T76-4 同一条约束）。

5. 保持 `drawnRunCount` 语义：每次 `draw` 开头清 0；只对
   `topRow..topRow+visibleRows+1`（左闭右开）内的行计数；无 run 计 1，
   否则计 `runs.size`。test hook `drawnRunCountForTest()` 不动。

6. `syntaxPaints` 的重建（`EditorView.kt:2771`、`2816`，在 `setColors` /
   `setTextSizeSp` 内）属于外观，仍留 `EditorView`，随 T-0084 搬；渲染器
   只读 `paint.syntaxPaints`。

7. 本任务单与 `backlog.md` §4.8 的 T-0077 行（去掉两项已搬出的代码，
   补任务单文件名与分支）。

### 不包含

- 不搬滚动：`verticalScrollBarThumb`(1122)、`horizontalScrollBarThumb`
  (1130)、`scrollContentBy/To`、`maxScrollX/Y`、`contentHeight`、
  `clampScrollOffsets`、`revealCaretHorizontally`、`computeScroll`、
  `restoreScroll`、`beginScrollBarDrag`、`dragScrollBarTo`、
  `handleScrollBarTouch`（T-0079）。
- 不搬 `isRowDrawn`(2310)：只被两个 test hook 使用；它与 `draw` 的窗口
  公式重复是既有状态（Q-T77-3）。
- 不搬命中测试（T-0078）、选区（T-0080）、剪贴板与浮动菜单（T-0081）、
  指针（T-0082）、键盘与 IME（T-0083）、文档绑定与外观（T-0084）。
- 不改行为：绘制顺序与两段 `save`/`clipRect`/`restore` 配对、run 的
  `runX = textOrigin + xOffsets[run.startDisplay.coerceIn(...)]`、行号只画
  `segment == 0`、`SelectionHandleGeometry.drawnCenterX(...) - scrollX`、
  `applyHighlightedVersion` 的三个早退条件，全部逐字保持。
- 不改 `EditorViewHost.kt`、`EditorViewport.kt`、`EditorViewState.kt`、
  `EditorViewConstants.kt`、`EditorLayoutController.kt`、`EditorViewTypes.kt`。
- 不改 `MainScreen`/`MainViewModel`/`state/`/`platform/`/`ui/`：`MainScreen`
  第 478 行仍调用 `view.applyHighlightedVersion(...)`，签名不变。
- 不改测试文件、不新增测试文件（Q-T77-4）。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、
  不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：仪器
  `EditorRenderingInstrumentedTest`（A1 首帧测量、200 个相邻视口 draw、
  边界夹取、缓存不误失效）、`SyntaxHighlightInstrumentedTest`（draw 期间
  0 次 FFI、run 位置与颜色）；按 Q32 只编译、不执行。
- JVM：`testDebugUnitTest` 基线 535 用例（T-0076 V7）不变、全绿；本任务
  不改任何 JVM 逻辑。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体改写（只允许新文件、
  `onDraw`/`applyHighlightedVersion` 替换、函数体删除、字段与两个 lambda、
  注释逐字搬移）。
- 基准：不新增。设备可用时把 `EditorRenderingInstrumentedTest` 的
  `A1 first frame: draw=…ms` 抄进交接记录；无设备时记 Q32，不声称通过。

## 待确认/已确认

- [x] **Q-T77-1 滚动条 thumb 的传递方式**：
  - `EditorView` 注入两个 lambda
    （`verticalThumb` / `horizontalThumb`），`drawScrollBars` 留在渲染器。
    理由：thumb 是滚动几何（依赖 `contentHeight`/`maxScroll*`/`scrollX/Y`），
    归 T-0079；渲染器只消费结果，语句顺序与今天一致，是“无行为变化”
    最省证据的做法。
- [x] **Q-T77-2 `applyHighlightedVersion` 的归属与公共入口**：
  - 方法体进渲染器，`EditorView` 保留 1 行委派（公共 API，
    `MainScreen.kt:478` 调用，签名不变）。T-0084 的清单里没有它，因此在
    T-0084 之后这个委派仍会存在；本任务在 KDoc 中写明，`backlog.md`
    §4.8 的 T-0084 行在实现时补一句“`applyHighlightedVersion` 的公共
    委派留在视图，归 T-0085 收尾”。
- [x] **Q-T77-3 `isRowDrawn` 与绘制窗口公式**：
  - 留在 `EditorView` 原样（只服务 `visibleTextAt` 与
    `visibleRowTextAt` 两个 test hook，T-0085 随 test hook 归位）。
- [x] **Q-T77-4 是否新增 JVM 测试**：
  - **不新增**。理由：`draw` 需要 `android.graphics.Canvas`，项目没有
    Robolectric（`app/build.gradle.kts` 无该依赖，新增属依赖审批）；
    `applyHighlightedVersion` 的版本门控与 run 重建已由
    `SyntaxHighlightInstrumentedTest` 事件级覆盖；假 host JVM 测试按
    T-0076 审查建议留给 T-0085 或单独 `chore`。
- [x] **Q-T77-5 渲染器如何取几何**：
  - 直接注入 `EditorLayoutController`，只允许调用
    `firstVisibleRow`/`rowTop`/`textOriginX`/`textAreaWidthPx` 这类只读查询；
    禁止调用 `updateVisibleRows`/`loadViewport`/`relayoutIfWindowChanged`/
    `ensureVisibleLinesLaidOut` 等会改状态或走 FFI 的成员。

## 验收标准

- [x] **V1** 新增 `editor/EditorRenderer.kt`：`internal class`，构造签名与
  范围 §2 一致；KDoc 含“单位/线程/状态所有权/边界”四项；`rg -n
  'import android.view.View' EditorRenderer.kt` 为空，
  `rg -n 'EditorView' EditorRenderer.kt` 只命中 KDoc 与
  `EditorViewHost`/`EditorViewportSnapshot` 之类类型名。
  - 审查实测：`internal class`；构造参数与 §2 逐字一致
    （`host`/`paint`/`layout`/`selection`/`geometry`/`verticalThumb`/`horizontalThumb`），
    无序言对象、无顶层函数；`rg 'android.view.View'` 无命中；`EditorView` 字面只在
    KDoc 的 `[EditorViewHost]` 与构造参数类型 `EditorViewHost` 出现（2 处）。KDoc 的
    “单位/线程/状态所有权/边界”四段齐全。
- [x] **V2** 范围 §3 表中的函数在 `EditorView.kt` 中不再有实现体：对
  `drawLineNumbers`、`drawHandles`、`syntaxPaintFor`、`drawScrollBars`
  逐个跑 `rg -n 'private fun <名字>' app/src/main/kotlin`，均无结果；
  `onDraw` 只剩 `super.onDraw` + `renderer.draw`，
  `applyHighlightedVersion` 只剩 1 行委派。
  - 审查实测：四个名字在 `EditorView.kt` 内均无命中；`onDraw` 2 行、
    `applyHighlightedVersion` 1 行（`MainScreen.kt:478` 的调用点签名未变，已核对）。
- [x] **V3** 指标：`EditorView.kt` ≤ **2870** 行（预期 2810–2860）；
  `private fun` = **83**（±1）；`override fun` = **22**；
  `override val` = **19**（与基线 `4402487` 相同；任务单原写“6”只数了对外
  回调，属旧口径，2026-12-13 审查修正）；`ForTest` = **32**；
  `EditorRenderer.kt` 约 230–270 行。实测值写入交接记录。
  - 审查实测（基线 `4402487` → `1bc66e6`）：行数 3011 → **2843**；
    `private fun` 87 → **83**（正好搬走 4 个）；`override fun` 22 → **22**；
    `override val` 19 → **19**；`ForTest` 32 → **32**；`EditorRenderer.kt` **255** 行。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、
  `onDraw`/`applyHighlightedVersion` 的替换、函数体删除、`renderer` 字段
  块与两个 lambda、注释逐字搬移；不存在条件/顺序/注释改写；
  `EditorViewState.kt`、`EditorViewHost.kt`、`EditorViewport.kt`、
  `EditorViewConstants.kt`、`EditorLayoutController.kt`、
  `EditorViewTypes.kt` 零改动。
  - 审查实测：`EditorView.kt` 的**全部新增行**只有 `renderer` 字段块（15 行，
    含 KDoc）、`renderer.draw(canvas)`、1 行委派；删除块为原函数体；
    仅 `clipRect`（`EditorRenderer.kt:73` 附近）与 `drawnCenterX`（`:176` 附近）
    两条因加 `host.` 前缀超 140 列而折行，语义不变。六份状态/接缝/端口/常量/
    布局控制器/类型文件零改动。字段初始化顺序合规：`paint`/`layout`/`sel`
    （92–95）先于 `layoutController`（115）、`renderer`（133）。
  - 审查例外（2026-12-13，按审查建议修改）：KDoc 的两处悬空链接
    （`[scrollY]`、`[refreshLineLabels]`）改为反引号，状态所有权段补写
    `applyHighlightedVersion` 的写入项。只动注释，不动代码。
- [x] **V5** `git diff --stat` 在上述五处为空：`app/src/test`、
  `app/src/androidTest`、`app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`。
  - 审查实测：`git diff --stat main...HEAD` 在上述路径为空。
- [x] **V6** `./gradlew --offline :app:ktlintCheck :app:assembleDebug
  :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部
  `BUILD SUCCESSFUL`，命令与结果摘要写入“交接记录”。
  - 审查实测（重跑，非仅 UP-TO-DATE）：
    `./gradlew --offline :app:ktlintCheck :app:assembleDebug
    :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` →
    `BUILD SUCCESSFUL in 3m 23s`（54 tasks）。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0 errors、
  0 skipped（T-0076 基线），且 `EditorLineLayoutCacheTest`、
  `LineNumberLabelsTest`、`SoftWrapTest`、`TabWidthParityTest`、
  `SyntaxHighlightRunsTest` 均在报告中且通过。
  - 审查实测：**535** tests / **0** failures / **0** errors / **0** skipped；
    五份指定报告均在 `app/build/test-results/testDebugUnitTest/` 且通过。
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorRenderer (T-0077)`；在
  `refactor/t77-editor-renderer` 上；无 `CHANGELOG.md` 改动。
  - 审查实测：代码提交 `1bc66e6 refactor(editor): extract the EditorRenderer (T-0077)`，
    其上为 2 个文档提交（`2659543` 起草、`a0c4115` 确认）；`CHANGELOG.md` 未改动。
    相对 `main` 共 3 个提交，代码改动本身仍是单个提交。
- [x] **V9** 行为不变点逐条核对并记录：绘制顺序（背景 → 选区 → 文本 run →
  组合下划线 → 光标 → gutter → 手柄 → 滚动条）、两段 `save`/`clipRect`/
  `restore` 配对与 T-0035 裁剪、`drawnRunCount` 计数规则、run 的
  `coerceIn(0, xOffsets.lastIndex)`、行号只画 `segment == 0` 且 y 减
  `scrollY`、手柄 `drawnCenterX(...) - scrollX`、thumbs 的
  `left`/`top` 公式、`applyHighlightedVersion` 的三个早退条件与末尾
  `invalidate()`。另记录既有分配：`EditorScrollBar.thumb` 每帧为每个可见
  滚动条各 new 一个 `Thumb`（本任务不新增、也不修；`onDraw` KDoc 的
  “零分配”只对布局/文本路径成立，实现时在渲染器 KDoc 中写明）。
  - 审查实测：逐项比对 `git diff -w` 后成立——绘制顺序（背景 → 选区 → run/
    默认 Paint → 组合下划线 → 光标 → 两次 `restore` → gutter → 手柄 → 滚动条）、
    外层 `save`+`translate` 与内层 `save`+`clipRect` 配对、`drawnRunCount` 的
    `topRow..topRow+visibleRows+1` 左闭右开与 `+1`/`+runs.size`、
    `xOffsets[run.startDisplay.coerceIn(0, lastIndex)]`、行号 `segment == 0` 且
    `-scrollY`、`drawnCenterX(...) - scrollX`、竖/横 thumb 的 `left`/`top` 公式、
    `applyHighlightedVersion` 的三个早退条件 + 末尾 `invalidate()`。`draw` 内无
    `host.session` 读取（零 FFI），除既有 `Thumb` 外无新增分配。
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空（起草时
  2026-12-12 21:19 已确认），仪器测试未执行、只编译通过，不声称通过。
  - 审查实测：`adb devices` → `List of devices attached`（空列表，2026-12-13 复核），
    `connectedDebugAndroidTest` 未执行；`compileDebugAndroidTestKotlin` 通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的 1072–1270（滚动条）与 2820–3011（绘制）两段、
   `EditorViewState.kt` 的 `EditorPaintState`、`EditorViewHost.kt`，确认
   接收者替换表。
2. 新建 `EditorRenderer.kt`：先搬 `syntaxPaintFor` + `drawLineNumbers` +
   `drawHandles`，再接上 `draw` 的骨架（背景/translate/clip/选区/run/
   光标/gutter/手柄/滚动条），编译通过。
3. 接上 `drawScrollBars` 与两个 thumb lambda，`EditorView.onDraw` 换成
   2 行；编译。
4. 搬 `applyHighlightedVersion`，`EditorView` 留 1 行委派；编译。
5. `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
6. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
7. 更新本任务单、`backlog.md` §4.8 的 T-0077 行，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。

## 交接记录

- 日期：2026-12-12 21:19（起草）
- 分支：`docs/m2-t77-editor-renderer-task`（基于 `4402487`）
- 已完成：任务单起草；`backlog.md` §4.8 的 T-0077 行事实修正
- 未完成：实现与验证
- 测试结果：未运行
- 下一步建议：实现 agent 在
  `refactor/t77-editor-renderer` 上按“计划”执行；完成后由独立会话审查
  `git diff -w` 是否只有调用点替换与函数体删除，以及 V3 的行数与函数
  计数是否成立。

### 实现记录（2026-12-13，deepseek-v4p1-flash-1017 <high>）

- 分支：`refactor/t77-editor-renderer`（基于 `a0c4115`，即在本任务单确认提交之上；
  `main` 尚未合并这两条 docs 提交，故实现分支直接基于 docs 分支 HEAD，最终分支
  只多出本次 1 个提交）
- 实现：
  - 新增 `editor/EditorRenderer.kt`（255 行）。`internal class`，构造签名为
    `(host, paint, layout, selection, geometry, verticalThumb, horizontalThumb)`；
    对外 `draw(Canvas)` 与 `applyHighlightedVersion(Long)`。KDoc 含单位/线程/
    状态所有权/边界四项，并写明 `Thumb` 是既有每帧分配。
  - `EditorView.kt`：`renderer` 字段声明在 `layoutController` 之后，两个 lambda 为
    `{ verticalScrollBarThumb() }` / `{ horizontalScrollBarThumb() }`；
    `onDraw` 只剩 `super.onDraw` + `renderer.draw(canvas)`；
    `applyHighlightedVersion` 只剩 1 行委派；删除 `drawScrollBars`、
    `drawLineNumbers`、`drawHandles`、`syntaxPaintFor` 及 `onDraw` 方法体；
    移除已不再使用的 `import android.graphics.Paint`。
  - 接收者替换：`width`/`height`/`padding*` → `host.*Px`，`layoutController` →
    `geometry`，`sel` → `selection`，`isFocused` → `host.focused`，
    `session` → `host.session`，`invalidate()` → `host.invalidate()`；
    条件、语句顺序、注释逐字保留；仅
    `clipRect` 与 `drawnCenterX` 两行因 `host.` 前缀超 140 列而按 ktlint
    要求折行（纯格式，语义不变）。
- 验证实测：
  - V1：`rg -n 'import android.view.View' EditorRenderer.kt` 无命中；
    `rg -n 'EditorView' EditorRenderer.kt` 仅 2 处（KDoc 的 `[EditorViewHost]`、
    构造参数类型 `EditorViewHost`）。
  - V2：`rg -n 'private fun (drawLineNumbers|drawHandles|syntaxPaintFor|drawScrollBars)'
    EditorView.kt` 无命中；`onDraw` 2 行、`applyHighlightedVersion` 1 行。
    注：全 `app/src/main/kotlin` 范围会命中 `EditorRenderer.kt`（这四个函数按要求
    以 `private fun` 搬入新文件），故验证范围限定在 `EditorView.kt`。
  - V3：`EditorView.kt` **2843** 行（≤2870）；`private fun` **83**；
    `^    override fun` **22**、`^    override val` **19**（与基线 `4402487`
    完全相同；任务单原文“6”是按 6 个对外回调计的旧口径）；`ForTest` **32**；
    `EditorRenderer.kt` **255** 行。
  - V4：`git diff -w -- app/src/main/kotlin` 只有：`Paint` import 删除、
    `renderer` 字段块 + 两个 lambda、`drawScrollBars`/绘制函数/`onDraw` 体删除、
    `onDraw`/`applyHighlightedVersion` 替换。`EditorViewState.kt`、
    `EditorViewHost.kt`、`EditorViewport.kt`、`EditorViewConstants.kt`、
    `EditorLayoutController.kt`、`EditorViewTypes.kt` 零改动（`git status` 仅
    `EditorView.kt` 修改 + 新文件）。
  - V5：`git diff --stat -- app/src/test app/src/androidTest
    app/src/main/kotlin/com/hbcao/rcode/ui app/src/main/kotlin/com/hbcao/rcode/state
    app/src/main/kotlin/com/hbcao/rcode/platform` 为空。
  - V6：`./gradlew --offline :app:ktlintCheck :app:assembleDebug
    :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` →
    `BUILD SUCCESSFUL in 1m 51s`（54 tasks，9 executed）。首次 ktlint 报
    `EditorRenderer.kt` 两处超 140 列（`clipRect`、`drawnCenterX`），折行后
    `:app:ktlintCheck` → `BUILD SUCCESSFUL in 22s`，再跑上面四条 → 全绿。
  - V7：`testDebugUnitTest` **535** tests / **0** failures / **0** errors /
    **0** skipped；`EditorLineLayoutCacheTest`、`LineNumberLabelsTest`、
    `SoftWrapTest`、`TabWidthParityTest`、`SyntaxHighlightRunsTest` 均在
    `app/build/test-results/testDebugUnitTest/` 且通过。
  - V9（逐项核对，均成立）：
    1. 绘制顺序：背景 → 选区 → 文本 run（无 run 时单次默认 Paint）→ 组合下划线 →
       光标 → `restore` → gutter → 手柄 → 滚动条，与原文一致。
    2. 两段 `save`/`clipRect`/`restore` 配对：外层 `save`+`translate`、内层
       `save`+`clipRect`，两次 `restore` 后画覆盖层（T-0035），一致。
    3. `drawnRunCount`：每帧开头清 0；`topRow..topRow+visibleRows+1` 左闭右开；
       无 run `+1`，否则 `+runs.size`，一致。
    4. run 的 `xOffsets[run.startDisplay.coerceIn(0, xOffsets.lastIndex)]`，一致。
    5. 行号只画 `segment == 0`，y = `rowTop + baselineOffset - scrollY`，x =
       `paddingLeft + gutterWidth - gutterPaddingEnd`，一致。
    6. 手柄 `drawnCenterX(center.x, kind, scrollX, width, halfSize) - scrollX`，一致。
    7. thumbs：竖条 `left = width - paddingRight - inset - thickness`、
       `top = paddingTop + thumb.start`；横条 `top = height - paddingBottom -
       inset - thickness`、`left = textOriginX() + thumb.start`，一致。
    8. `applyHighlightedVersion` 三个早退条件（`<= 0`、已应用、`!= laidOutVersion`）
       与末尾 `invalidate()` 一致；唯一 FFI 仍是单次 `session.viewport(...)`。
    9. 既有分配：`Thumb` 每帧每个可见滚动条各 new 一次，未新增也未修；已写入
       渲染器 KDoc 的 Boundaries 段。
- 阻塞：V10 / Q32——无设备，`connectedDebugAndroidTest` 未执行；
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
- 未完成：无（实现与本地验证完成，待独立审查与合并）。
- 下一步建议：独立审查会话核对 `git diff -w` 的删除块与 `EditorRenderer.kt`
  对应方法体，重点：`draw` 的 clipRect 折行、`drawHandles` 的 `drawnCenterX`
  折行、`applyHighlightedVersion` 的早期返回；审查通过后合并到 `main`（需人类
  审批）并进入 T-0078。

### 审查记录（2026-12-13，独立会话 deepseek-v4p1-flash-1017 <high>）

- 结论：**通过，无阻塞项**。代码是一次纯搬移：`EditorView.kt` 删除的函数体与
  `EditorRenderer.kt` 对应方法体逐行等价。
- 审查范围：`git diff main...HEAD`（4 文件：本任务单、`backlog.md`、
  `EditorRenderer.kt`、`EditorView.kt`），并独立复跑 V1–V10 的验证命令。
- 关键结论：

  | 项 | 结果 |
  |---|---|
  | `EditorView.kt` 新增行 | 只有 `renderer` 字段块（15 行）、`renderer.draw(canvas)`、1 行委派 |
  | 删除的函数体 | `drawScrollBars`、`drawLineNumbers`、`drawHandles`、`syntaxPaintFor`、`onDraw` 体、`applyHighlightedVersion` 体，逐行与渲染器对应方法体等价 |
  | 差异 | 仅接收者替换 + 2 处 ktlint 折行（`clipRect`、`drawnCenterX`） |
  | 指标 | 2843 行 / 83 `private fun` / 22 `override fun` / 19 `override val` / 32 `ForTest` / 渲染器 255 行 |
  | 构建 | ktlintCheck + assembleDebug + testDebugUnitTest + compileDebugAndroidTestKotlin → `BUILD SUCCESSFUL in 3m 23s`（本次重跑） |
  | 单测 | 535 tests / 0 failures / 0 errors / 0 skipped |
  | 设备 | `adb devices` 为空，仪器测试未执行（Q32） |

- 审查后修改（`docs: review T-0077`）：
  1. 任务单 V3 的 `override val` 由 **6** 改为 **19**（与基线一致，原值是旧口径）。
  2. `EditorRenderer.kt` KDoc 的两处悬空链接 `[scrollY]`、`[refreshLineLabels]`
     改为反引号（不用 `EditorView.xxx` 形式，以维持“不引用视图类”的边界）。
  3. `EditorRenderer.kt` 的“状态所有权”段补写 `applyHighlightedVersion` 实际写入的
     `viewportSnapshot` / `laidOutSlices` / `appliedHighlightVersion` 与 run 数组。
  4. `backlog.md` §4.8 的 T-0077 行改为与其他已完成任务一致的
     “任务单：… - Reviewed”口径，并把渲染器的假 host JVM 单测欠账并入 §4.8
     的“测试欠账”条目。
- 遗留（不阻塞合并）：
  - Q32 无设备，仪器测试只编译未执行；设备可用后应补跑
    `EditorRenderingInstrumentedTest`、`SyntaxHighlightInstrumentedTest`，
    并把 `A1 first frame: draw=…ms` 抄进本任务单。
  - 渲染器与布局控制器的假 host JVM 测试按 Q-T77-4 / T-0076 审查结论推迟，
    已并入 §4.8 欠账。
- 下一步：合并到 `main`（需人类审批）后进入 T-0078。
