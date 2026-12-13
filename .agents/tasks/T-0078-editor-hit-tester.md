# 任务：命中测试 `EditorHitTester`（重构 5/12）

- **ID**：T-0078
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed（2026-12-13 实现完成，待独立会话审查）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t78-editor-hit-tester`（实现分支；本任务单提交在
  `main`）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorHitTester.kt`、改 `EditorView.kt`）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）
与 T-0077（渲染器）已完成并合并到 `main`（`6cb44fd`）。当前实测：
`EditorView.kt` **2843 行**、`private fun` **83**、`override fun` **22** +
`override val` **19**、`internal fun …ForTest` **32**；
`EditorLayoutController.kt` **475 行**。

本任务搬第五个控制器：屏幕坐标 → UTF-8 字节偏移的整条命中链。要搬的
是 7 个函数约 106 行，第 8 个 `moveCaretTo` 只留 1 行胶水（Q-T78-1）：

| 函数 | 行号 | 说明 |
|---|---|---|
| `byteOffsetAt` | 1270–1284 | 公开入口；`null` = 该点没有字符 |
| `byteAtRow` | 1292–1310 | 未装载行按需取一次窗口 |
| `byteInRow` | 1313–1320 | 已装载行的字节换算 |
| `layoutForTap` | 1339–1348 | Q-T15-4 长行加宽测量 |
| `byteForDrag` | 1570–1578 | 拖动入口；W2 只接纳已装载行 |
| `rowForDrag` | 1581–1592 | 手柄拖动按被抓手柄所在行 |
| `rowUnderFinger` | 1595–1598 | 屏幕 y → 行；末行以下算末行 |
| `moveCaretTo` | 1256–1261 | 只改 1 行调用（见 Q-T78-1） |

这条链是六条输入路径的共同入口：`byteOffsetAt` 有 4 个调用点
（T-0015 点击 1260、T-0030 左键 888 与右键 916、T-0031 选词 1473），
`byteForDrag` 有 1 个（T-0031 拖动 1541）。本任务只把这些调用改成
`hitTester.xxx(...)`，调用点周围的选区/指针逻辑随 T-0080/T-0082 搬。

- 上游：T-0076 已把 `textOriginX`/`rowCount`/`rowAt`/`layoutAt`/
  `sliceForLine`/`segmentsFrom`/`segmentLayout` 收敛为控制器查询；本任务
  只读它们，不写 `layout`（滚动归 T-0079）。
- 下游：T-0080（选区）依赖本任务——`placeCaretOrExtend`、`selectWordAt`、
  `applyDragTo` 之后改调 `hitTester`，不再自带坐标换算。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；不新增
  依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数只接收 `EditorViewHost`、状态持有者与
  `EditorLayoutController`，**不接收** `View`/`EditorView`。

与渲染器不同，命中链**允许** FFI：`byteAtRow` 对未装载行调一次
`session.lineAtVisualRow(row)`，`sliceForLine` 在窗口外回退一次
`session.viewport`。两者都是今天的行为（丢一次调用会让点击静默失效），
搬移时不得改成“未装载就返回 `null`”。

## 范围

### 包含

1. 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorHitTester.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：入参 `x`/`y` 是**屏幕**坐标（未减 `scrollX`/`scrollY`，
     也未减 `paddingTop`）；返回的是 UTF-8 字节偏移（文档坐标），
     内部换算出的 UTF-16 下标不越过函数边界。
   - **线程**：只在主线程调用；`host.session` 的 FFI 是同步的，见下方
     “边界”。
   - **状态所有权**：`EditorPaintState`/`EditorLayoutState`/
     `EditorSelectionInteractionState`/`EditorLayoutController` 由
     `EditorView` 创建并注入，测试器只读、不 new、不替换；`session` 每次
     经 `host.session` 读取，不缓存。
   - **边界**：不得 import `android.view.View` 或引用 `EditorView`；
     唯一的 FFI 是 `byteAtRow` 的 `lineAtVisualRow` 与
     `sliceForLine` 回退的 `viewport`，二者都只在“点到了未装载行”时发生，
     点击已装载行时零 FFI。

2. 推荐的构造签名（Q-T78-2 / Q-T78-3 决定，先按此实现）：

   ```kotlin
   internal class EditorHitTester(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val selection: EditorSelectionInteractionState,
       private val geometry: EditorLayoutController,
   )
   ```

   对外只有三个方法：`fun byteOffsetAt(x: Float, y: Float): Int?`、
   `fun byteAtRow(row: Int, x: Float): Int?`、
   `fun byteForDrag(x: Float, y: Float): Int?`。`byteInRow`/
   `layoutForTap`/`rowForDrag`/`rowUnderFinger` 是 `private fun`。

3. 搬入的 7 个函数按范围表逐字搬移，只改接收者：`width` →
   `host.widthPx`、`height` → `host.heightPx`、`paddingTop` →
   `host.paddingTopPx`、`session` → `host.session`、`layoutController` →
   `geometry`、`sel` → `selection`。`paint`/`layout` 的字段名不变；不重排
   语句、不改条件、不改注释；`MAX_LINE_LAYOUT_WINDOW_PX` 继续引用常量，
   不复制数值。

4. `EditorView` 侧：
   - 新增 `hitTester` 字段，声明在 `layoutController` 与 `renderer` 之后
     （依赖前者）；构造参数为 `(this, paint, layout, sel, layoutController)`。
   - 5 处调用点改名：`byteOffsetAt` 的 4 处（888、916、1260、1473）与
     `byteForDrag` 的 1 处（1541）。
   - `moveCaretTo` 的主体缩成 1 行
     `placeCaretOrExtend(hitTester.byteOffsetAt(x, y) ?: return)`
     （Q-T78-1），签名、KDoc 与 `moveCaretForTest` 的 2 行包装不变。
   - 删除范围表中的 7 个函数体（含 KDoc）；`// region tap-to-caret` 只剩
     `moveCaretTo`、`placeCaretOrExtend`、`notifySelectionChanged`、
     `selectionUtf16`。

5. 本任务单与 `backlog.md` §4.8 的 T-0078 行（补任务单文件名、分支、
   `moveCaretTo` 的事实修正）。

### 不包含

- 不搬 `placeCaretOrExtend`(1322–1333)、`notifySelectionChanged`(1351)、
  `selectionUtf16`(1359–1378)：选区与 IME 语义（T-0080/T-0083）。
- 不搬选区（`selectWordAt` 1459、`handleLongPress`、`handleDoubleTap`、
  `applyDragTo` 1534、手柄命中、边缘自动滚动）、剪贴板与浮动菜单
  （T-0081）、指针与鼠标路径（T-0082）、键盘与 IME（T-0083）、文档绑定
  与外观（T-0084）。
- 不改 `EditorHitTest.kt`（`byteOffsetFor` 仍由测试器调用）、
  `EditorScrollGeometry`、`SelectionHandleGeometry`、
  `EditorLayoutController`、`EditorViewHost`、`EditorViewState`、
  `EditorViewConstants`、`EditorViewport`、`EditorRenderer`。
- 不改测试文件、不新增测试文件（Q-T78-4）。
- 不改行为，逐字保持：
  - Q-T21-2：`x < textOriginX` 时 `byteOffsetAt` 返回 `null`，gutter 上
    的点击永远不命中文本。
  - C3：末行以下（含 y 超过 `rowCount * lineHeight`）算文档末尾
    （`Int.MAX_VALUE`），不是 `null`。
  - 未装载行按需解析：`byteAtRow` 先试 `geometry.rowAt(row)`，未命中时
    折行开走 `lineAtVisualRow` + `segmentsFrom` + `segmentLayout`，折行关
    走 `sliceForLine` + `layoutForTap`。不得改成静默丢弃。
  - Q-T15-4：`layoutForTap` 只在缓存布局被截断且 `lineX > cached.width`
    时重测一次，窗口为 `maxOf(layoutWindowPx, lineX + lineHeight)`
    夹取到 `lineHeight.coerceAtLeast(1f)..MAX_LINE_LAYOUT_WINDOW_PX`，
    结果不入 `layoutCache`。
  - W2：`selection.selectionDrag == DRAG_LONG_PRESS` 且
    `geometry.rowAt(row) == null` 时 `byteForDrag` 返回 `null`
    （长按拖动不滚动）。
  - 手柄拖动：`rowForDrag` 用
    `SelectionHandleGeometry.lineForHandleDrag(grabLine, grabContentY,
    y + scrollY - paddingTop, lineHeight, rowCount)` 从被抓手柄所在行
    起步，不跳到下一行；其余拖动走 `rowUnderFinger`。
  - 字节换算：`byte = line.startByte + utf8Length(text.substring(0, utf16))`，
    CJK/emoji 不落在字符内部。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、
  不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`EditorHitTestTest`（5 例）、`LaidOutLineHitTest`（9 例）；
    覆盖 `EditorHitTest.byteOffsetFor` 与 `LaidOutLine.textIndexForX`。
  - 仪器（Q32：无设备，只编译）：`EditorTouchInstrumentedTest`（13 例，
    含 gutter 点击与末行以下点击）、`EditorSelectionInstrumentedTest`
    （29 例，选词与拖动）、`SoftWrapInstrumentedTest`（8 例，折行行内
    命中）、`EditorMouseInstrumentedTest`（20 例，左键/右键都走
    `byteOffsetAt`）、`EditorSettingsInstrumentedTest`（gutter 隐藏/显示
    后的命中）。
- JVM：`testDebugUnitTest` 基线 535 用例（T-0077 审查）不变、全绿；本任务
  不改任何 JVM 逻辑。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体改写（只允许新文件、
  `hitTester` 字段块、5 处调用点改名、7 个函数体删除、`moveCaretTo`
  缩成 1 行）。
- 基准：不新增。命中路径不在 `onDraw` 上；设备可用时可顺手记录一次
  “点击到光标移动”的耗时写进交接记录，但不作验收项。

## 待确认/已确认

- [x] **Q-T78-1 `moveCaretTo` 的归属**：
  - 方法体留在 `EditorView`，主体缩成 1 行
    `placeCaretOrExtend(hitTester.byteOffsetAt(x, y) ?: return)`。理由：
    `placeCaretOrExtend` 是选区动作（`moveCursor`/`setSelection` →
    `refreshViewport` → 选区菜单），归 T-0080；把它搬进命中测试器就要
    注入 `(Int) -> Unit` 回调，等于提前固化 T-0080 的调用顺序。
    `backlog.md` §4.8 的 T-0078 行原列 `moveCaretTo`，随本任务单修正为
    “视图保留 1 行胶水”。

- [x] **Q-T78-2 测试器如何取几何**：
  - 直接注入 `EditorLayoutController`（同 Q-T77-5），只允许调用
    `textOriginX`/`rowCount`/`rowAt`/`layoutAt`/`sliceForLine`/
    `segmentsFrom`/`segmentLayout` 这类只读查询；禁止
    `loadViewport`/`updateVisibleRows`/`relayoutIfWindowChanged`/
    `ensureVisibleLinesLaidOut`。注意 `sliceForLine` 在窗口外会回退一次
    `session.viewport`，这条 FFI 是既有行为，不得去掉。

- [x] **Q-T78-3 `byteForDrag`/`rowForDrag` 是否搬**：
  - 搬入，构造参数接收 `EditorSelectionInteractionState`，只读
    `selectionDrag`/`dragOriginLine`/`dragGrabContentY` 三个字段（与渲染器
    读 `EditorPaintState` 同性质）。理由：它们与点击共用 `byteAtRow` 与
    `rowUnderFinger`，拆开会让 T-0080 再搬一次；`backlog.md` 已列。

- [x] **Q-T78-4 是否新增 JVM 测试**：
  - **不新增**。理由：测试器依赖 `EditorLayoutController` →
    `EditorPaintState.textPaint`（`Paint`），JVM 单测没有 Robolectric 就
    建不出字体度量；纯数学部分（`EditorHitTest.byteOffsetFor`、
    `LaidOutLine.textIndexForX`、`EditorScrollGeometry.lineForContentY`、
    `SelectionHandleGeometry.lineForHandleDrag`）已被现有 14 个 JVM 用例
    覆盖。假 host + 假 `LineMeasurer` 的用例并入 §4.8 的“测试欠账”。

- [x] **Q-T78-5 是否顺手抽 `oneLineViewport`**：
  - **不做**。T-0076 审查建议把 `sliceForLine` 的四行
    `?: return host.session…` 抽成私有 `oneLineViewport(lineIndex)`，供
    T-0078/T-0079 复用；本任务是纯搬移，不改 `EditorLayoutController.kt`
    （改它会给“零行为变化”的证据多加一个文件）。如实现在测试器里重复
    出现两次以上一次性窗口查询，另开 `chore`。

## 验收标准

- [x] **V1** 新增 `editor/EditorHitTester.kt`：`internal class`，构造签名与
  范围 §2 一致；KDoc 含“单位/线程/状态所有权/边界”四项，并写明允许的
  两处 FFI；`rg -n 'import android.view.View' EditorHitTester.kt` 为空，
  `rg -n 'EditorView' EditorHitTester.kt` 只命中 KDoc 与
  `EditorViewHost`/`EditorViewportSnapshot` 之类类型名。
- [x] **V2** 范围表中的函数在 `EditorView.kt` 中不再有实现体：
  对 `byteOffsetAt`、`byteAtRow`、`byteInRow`、`layoutForTap`、
  `byteForDrag`、`rowForDrag`、`rowUnderFinger` 逐个跑
  `rg -n 'private fun <名字>'`（作用文件：
  `app/src/main/kotlin/com/hbcao/rcode/editor/EditorView.kt`），
  均无结果；`moveCaretTo` 只剩签名 + 1 行调用。
- [x] **V3** 指标：`EditorView.kt` ≤ **2760** 行（预期 2725–2750）；
  `private fun` = **76**（±1，由 83 减去 7）；`override fun` = **22**、
  `override val` = **19**、`ForTest` = **32**（与基线 `6cb44fd` 相同）；
  `EditorHitTester.kt` 约 150–200 行。实测值写入交接记录。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、`hitTester`
  字段块、5 处调用点改名、7 个函数体（含 KDoc）删除、`moveCaretTo`
  主体缩成 1 行；不存在条件/顺序/注释改写；“不包含”里列出的文件零改动。
- [x] **V5** `git diff --stat` 在上述五处为空：`app/src/test`、
  `app/src/androidTest`、`app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`。
- [x] **V6** `./gradlew --offline :app:ktlintCheck :app:assembleDebug
  :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部
  `BUILD SUCCESSFUL`，命令与结果摘要写入“交接记录”。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0 errors、
  0 skipped（T-0077 基线），且 `EditorHitTestTest`、`LaidOutLineHitTest`
  均在报告中且通过。
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorHitTester (T-0078)`；在
  `refactor/t78-editor-hit-tester` 上；无 `CHANGELOG.md` 改动。
- [x] **V9** “不改行为”七条逐条核对并记录：gutter 不命中、末行以下算
  文档末尾、未装载行的一次性窗口查询、Q-T15-4 的加宽窗口公式与“不缓存”、
  W2 的长按拖动限制、手柄拖动的起始行、UTF-8 字节换算。
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的 1247–1380（tap-to-caret）与 1561–1598（拖动
   映射）两段、`EditorLayoutController.kt` 的相关查询、
   `EditorViewState.kt` 的 `EditorSelectionInteractionState`，确认接收者
   替换表。
2. 新建 `EditorHitTester.kt`：先搬 `rowUnderFinger`/`rowForDrag`/
   `byteInRow`/`byteAtRow`，再搬 `layoutForTap`/`byteOffsetAt`/
   `byteForDrag`；编译通过。
3. `EditorView` 接上 `hitTester` 字段，5 处调用点改名，
   `moveCaretTo` 缩成 1 行，删除 7 个函数体；编译。
4. `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
5. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
6. 更新本任务单、`backlog.md` §4.8 的 T-0078 行，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  （2026-12-13 复核：`adb devices` 只输出表头、无设备）

## 交接记录

- 实现：2026-12-13，`deepseek-v4p1-flash-1017`，分支
  `refactor/t78-editor-hit-tester`（基于 `main` 的 `503e253`，即
  `6cb44fd` + 本任务单确认提交）
- 已完成：`editor/EditorHitTester.kt`（167 行，`internal class`，无伴生
  对象、无顶层函数）；`EditorView.kt` 接入 `hitTester` 字段、5 处调用点
  改名、`moveCaretTo` 缩成 1 行、7 个函数体（含 KDoc）删除；
  Q-T78-1…Q-T78-5 全部按推荐方案落地（`moveCaretTo` 留视图；注入
  `EditorLayoutController`；`byteForDrag`/`rowForDrag` 一并搬入；未新增
  测试；未抽 `oneLineViewport`）
- 未完成：独立会话审查；`roadmap.md`/`backlog.md` 的“已合并”勾选需在人类
  审批合并后由审查会话完成
- 实测指标（基线 `6cb44fd`）：`EditorView.kt` 2843 → **2741** 行；
  `private fun` 83 → **76**；`override fun` **22**（类级，匿名对象内 6 个
  不计）、`override val` **19**、`internal fun …ForTest` **32** 均不变；
  `EditorHitTester.kt` **167** 行；`EditorLayoutController.kt` 475 行未改
- 测试结果：
  - `./gradlew --offline :app:ktlintCheck :app:assembleDebug` →
    `BUILD SUCCESSFUL in 40s`（47 tasks，`compileDebugKotlin` 与
    `runKtlintCheckOverMainSourceSet` 实际执行）
  - `./gradlew --offline :app:testDebugUnitTest
    :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL in 17s`
  - `app/build/test-results/testDebugUnitTest/*.xml` 汇总：
    **535 tests, 0 failures, 0 errors, 0 skipped**（与 T-0077 基线一致）；
    `EditorHitTestTest`（5 例）、`LaidOutLineHitTest`（9 例）均在报告中
    且通过
  - 仪器测试：未执行（Q32，`adb devices` 无设备），仅
    `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过
- V9 零行为变化逐条核对（每条都已对照 `git diff -w` 与搬移后的
  `EditorHitTester.kt` 逐字确认）：
  1. gutter 不命中：`if (x < geometry.textOriginX()) return null` 未变
     （Q-T21-2）。
  2. 末行以下算文档末尾：`byteOffsetAt` 的
     `contentY > rowCount() * lineHeight → Int.MAX_VALUE`（C3）未变；
     `rowUnderFinger` 的 `return last` 未变。
  3. 未装载行的一次性窗口查询：折行开走
     `lineAtVisualRow` + `segmentsFrom` + `segmentLayout`，折行关走
     `sliceForLine` + `layoutForTap`；两处 `?: return null` 保留（丢一次
     调用会让点击静默失效）。
  4. Q-T15-4：`layoutForTap` 的 `!cached.truncated || lineX <=
     cached.width` 条件、`maxOf(layoutWindowPx, lineX + lineHeight)` 与
     `coerceIn(lineHeight.coerceAtLeast(1f), MAX_LINE_LAYOUT_WINDOW_PX)`
     未变，结果仍不入 `layoutCache`；常量仍引用
     `EditorViewConstants.kt`，未复制数值。
  5. W2：`selection.selectionDrag == DRAG_LONG_PRESS &&
     geometry.rowAt(row) == null → null` 未变。
  6. 手柄拖动起始行：`rowForDrag` 仍以 `selection.dragOriginLine` /
     `dragGrabContentY` 调 `SelectionHandleGeometry.lineForHandleDrag`，
     其余拖动走 `rowUnderFinger`（未变）。
  7. UTF-8 字节换算：`startByte + Utf8Offsets.utf8Length(substring(0,
     utf16))` 的四处写法与 `coerceIn(0, length)` 掩码未变。
- 接收者替换核对：`width`/`height` → `host.widthPx`/`host.heightPx`，
  `paddingTop` → `host.paddingTopPx`，`session` → `host.session`，
  `layoutController` → `geometry`，`sel` → `selection`；`paint`/`layout`
  字段名不变，语句顺序、条件与注释未改写。
- 下一步建议：审查会话重点看（a）`EditorHitTester.kt` 的 7 个函数体是否
  与 `6cb44fd` 的 `EditorView.kt` 逐字一致（除接收者），（b）两处 FFI
  是否仍只在未装载行发生，（c）`hitTester` 字段的构造顺序在
  `layoutController`/`renderer` 之后、且构造期不读 `this` 的成员。
  合并（需人类审批）后由审查会话勾选 `backlog.md` §4.8 的 T-0078 行。
