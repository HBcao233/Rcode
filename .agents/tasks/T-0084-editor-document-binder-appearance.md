# 任务：文档绑定与外观设置控制器（重构 11/12）

- **ID**：T-0084
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Pending
- **负责人**：（未领取）
- **分支**：`refactor/t84-editor-binder-appearance`（实现分支）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorDocumentBinder.kt`、`EditorAppearance.kt`；改
  `EditorView.kt`、`EditorViewHost.kt`）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074…T-0083 已完成：字段分组、`EditorViewHost` 接缝、布局、渲染、
命中测试、滚动、选区、剪贴板、指针输入、键盘与 IME 已各自成为控制器。
本任务是 §4.8 的第十一步，也是最后两个控制器。

当前 `main`（`28f7a26`）实测：`EditorView.kt` **1110** 行、
`private fun` **3**（`openSoftKeyboard`、`isRowDrawn`、
`requestWrapColumnsIfNeeded`）、`override fun` **23**、
`override val` **20**、`internal fun …ForTest` **32**。

视图里剩下两块互相咬合的代码：

- 文档绑定：`onDocumentOpened`、`showDocument`、`rebindSession`、
  `applyInstalledVisualState`、组合提交三方法、`scrollOffsets`、
  `restoreScroll`，以及支撑它们的 `boundSession`、`documentId` 两个
  字段。
- 外观与应用设置：`applySettings` 及其 9 个细化方法、`invalidateAll`、
  底栏 Shift 开关 `setShiftSelecting`。

两块不能分开推进的原因见 Q-T84-6：`onDocumentOpened` 复位的正是外观
方法拥有的每个缓存（布局缓存、行号标签、折行列、Tab 宽度、
`scrollX/Y`），二者必须共用同一张“复位集合”。

- 上游：T-0083 的 `EditorKeyInputController`（不缓存
  `host.inputHandler`，本任务换绑后自动读到新 handler）；T-0080 的
  `EditorSelectionController`（读 `sel.shiftSelecting`/
  `shiftAnchorByte`）；T-0079 的 `EditorScrollController`
  （`refreshViewport`、`restoreScroll`、`scrollOffsets`）；T-0076 的
  `EditorLayoutController`（`updateGutterWidth`、
  `textAreaWidthPx`、`firstVisibleRow`）。
- 下游：T-0085 收尾（test hook 归位、`applyHighlightedVersion` 委派、
  `EditorView.kt` ≤ 300 行、模块 README），完成后解除 T-0073 阻塞。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；单分支单提交。
- 控制器约定（T-0075 起）：构造函数接收 `EditorViewHost`、状态持有者
  与先构造的控制器，**不接收** `View`/`EditorView`；KDoc 写明
  “单位/线程/状态所有权/边界”四项。

## 范围

### 包含

1. 新增 `editor/EditorDocumentBinder.kt`（`internal class`），接收
   `host`、`paint`、`layout`、`sel`、`pointer`、`input`、`scroll`、
   `selection`、`clipboard` 与初始 `session`。搬移下列成员（逐字搬，
   只改接收者）：

   | 成员 | 行号 | 归属 |
   |---|---|---|
   | `boundSession`（字段） | 86 | binder |
   | `documentId`（字段） | 282 | binder |
   | `onDocumentOpened` | 739 | binder |
   | `showDocument` | 792 | binder |
   | `rebindSession`（override） | 811 | binder |
   | `applyInstalledVisualState`（override） | 843 | binder |
   | `isComposing`（override） | 858 | binder |
   | `commitComposition`（override） | 866 | binder |
   | `abandonComposition`（override） | 879 | binder |
   | `scrollOffsets`（override） | 887 | binder |
   | `restoreScroll` | 895 | binder |

   行号以 `main`（`28f7a26`）为准；实现前重测。

2. 新增 `editor/EditorAppearance.kt`（`internal class`），接收
   `host`、`paint`、`layout`、`sel`、`geometry`、`scroll`。搬移：

   | 成员 | 行号 | 说明 |
   |---|---|---|
   | `setShiftSelecting` | 488 | 底栏 Shift 开关，见 Q-T84-3 |
   | `applySettings` | 911 | 应用顺序不变 |
   | `setSoftTabs` | 928 | |
   | `setTabWidth` | 940 | |
   | `setSoftWrap` | 955 | |
   | `requestWrapColumnsIfNeeded` | 980 | 由 private 改 `fun` |
   | `setInstalledWrapColumns` | 997 | |
   | `setTextSizeSp` | 1016 | 需要 `sp` 换算，见 Q-T84-2 |
   | `setLineNumbersVisible` | 1040 | |
   | `setColors` | 1058 | 需要设置背景色，见 Q-T84-2 |
   | `invalidateAll` | 1080 | |

3. 按 Q-T84-2 给 `EditorViewHost` 增加平台成员：`restartInput()`、
   `setHostBackgroundColor(color: Int)`、`spToPx(value: Float)`；
   同步更新该接口的 Units / Lifetime KDoc，并在 `EditorView` 里用现有
   `View` 原语与 `sp` 扩展实现。

4. 视图侧：
   - `session` 改为 `documentBinder.session`（`override val`）；
     `layoutController` 的 `documentId` lambda 改为
     `{ documentBinder.documentId }`；删除两个字段。
   - 11 个绑定成员改为 1–3 行委派（含 `EditorViewport` 的 5 个
     `override`）；`setInputSuppressed`、`refreshViewport`、
     `firstVisibleLine`、`scrollXPixels`、`scrollYPixels` 不加不改。
   - 11 个外观成员改为 1–3 行委派；`onSizeChanged` 末尾改调
     `appearance.requestWrapColumnsIfNeeded()`（Q-T84-4）。
   - 删除 `requestWrapColumnsIfNeeded` 的 private 实现与
     `// region tab hand-over (T-0038)` 标记（外观块无 region 标记）。

5. 两个新控制器的 KDoc 必须写明四项：
   - **单位**：像素偏移、字号（sp，`applySettings` 入参为 Int 的
     sp 值）、折行列数、Tab 列宽各自沿用原口径；本任务不引入新的
     单位换算，`spToPx` 是唯一的平台换算入口。
   - **线程**：只在主线程；FFI 只经 `host.session`/`host.inputHandler`
     同步调用；`onDocumentOpened` 里的 `System.nanoTime()` 只用于
     首帧计时。
   - **状态所有权**：binder 是 `boundSession`、`documentId` 与
     `EditorInputState.inputHandler` 的**唯一**写者；appearance 写
     `EditorPaintState`（字号、行高、语法 Paint、gutter、配色、背景）
     与 `EditorLayoutState`（Tab/折行/列宽/`scrollX/Y`/布局缓存）及
     `sel.shiftSelecting`/`shiftAnchorByte`；两者都不 new 状态、
     不替换持有者、不缓存 `host.session`。
   - **边界**：允许 import `com.hbcao.rcode.state.EditorViewSettings`
     与 `com.hbcao.rcode.ui.theme.EditorColors`；不得 import
     `android.view.View`、`InputMethodManager`，不得引用
     `EditorView`；平台能力只经 `EditorViewHost` 与注入的控制器。

6. 行为不变量（实现时逐条保持，V9 核对）：
   1. `onDocumentOpened` 的复位顺序：软换行计时戳 → 结束组合 → 关
      菜单 → 停边缘自动滚动 → 结束 fling → 清拖拽/选区/手柄 → 复位
      14 个布局字段 → 清布局缓存 → 清行号标签 → 清滚轮余量与鼠标
      按键 → Shift 锚点归零 → `refreshViewport(followCaret = false)`
      → 两个偏移非零时才 `restoreScroll` → 最后 `restartInput`。
   2. `showDocument`：id 相同是 no-op；否则先写 id 再
      `onDocumentOpened()`（默认 0f/0f）。
   3. `rebindSession`：session 与 document 都相同是 no-op；session
      相同而 document 变只做 `onDocumentOpened(scrollX, scrollY)`；
      否则组合中先 `finishComposingText`，换 `boundSession` 与
      `EditorInputHandler(newSession)`，再走 `onDocumentOpened`。
   4. `applyInstalledVisualState` 只记录（列数、折行开关、请求列数、
      关折行时 `scrollX = 0`、Tab 宽度归一化），不刷新、不调用
      session。
   5. `commitComposition` 在无组合时直接返回，否则结束组合 + 清
      组合下划线 + `refreshViewport()`。
   6. `abandonComposition` 在无组合时直接返回，否则丢弃 + 清下划线
      + `invalidate()`。
   7. `applySettings` 的应用顺序固定为字号 → 行号 →
      `setInstalledWrapColumns` → `setSoftWrap` → `setSoftTabs` →
      `setTabWidth` → 归一化 `requestedTabWidth`；每一步都幂等，
      不改文档/版本/撤销栈。
   8. `setSoftWrap` 在 `enabled == softWrapRequested` 时只补一次
      请求；关闭时清 `wrapColumns`/`requestedWrapColumns`/`scrollX`
      并回调 `onWrapColumnsRequested(0)`。
   9. `requestWrapColumnsIfNeeded`：未请求、`advance <= 0`、列数等于
      `wrapColumns` 或 `requestedWrapColumns` 时都不回调。
   10. `setInstalledWrapColumns` 先取锚点行，再改列数与 `scrollY`，
      最后 `invalidateAll()`。
   11. `setTextSizeSp` 先取锚点行，再改字号/行高/语法 Paint/gutter
      宽度，最后 `invalidateAll()` + `requestWrapColumnsIfNeeded()`。
   12. `setLineNumbersVisible` 隐藏时清行号标签；`setTabWidth` 只在
      值真正变化时 `invalidateAll()`。
   13. `setColors` 对相同色板 no-op；只改 Paint 与背景并
      `invalidate()`，不碰 session/版本/选区/滚动。
   14. `invalidateAll` 的顺序：清缓存 → `laidOutRows` 置空 →
      `layoutWindowPx = 0` → `maxLineWidth = 0` → 刷新视口。
   15. `setShiftSelecting`：值未变直接返回；开启时锚点优先取缓存
      光标，缓存缺失才一次 FFI `session.cursor()`。

7. 本任务单与 `backlog.md` 的 T-0084 行：补任务单文件名、实现分支、
   Q 结论与事实修正。

### 不包含

- 不搬 `applyHighlightedVersion`（T-0077 备注：`MainScreen.kt:478`
  调用，签名不变，留 T-0085）、32 个 test hook（T-0085）、
  `firstVisibleLine`/`scrollXPixels`/`scrollYPixels`、
  `isRowDrawn`、`openSoftKeyboard`、`onDraw`、`onSizeChanged`、
  `refreshViewport`、`setInputSuppressed`。
- 不改 `ui/`、`state/`、`platform/`、`app/src/test`、
  `app/src/androidTest`；不新增测试文件（延续 T-0076…T-0083；假
  host 单测仍见 §4.8“测试欠账”）。
- 不改 `EditorViewport.kt`、`EditorInputConnection.kt`、
  `EditorInputHandler.kt`、`EditorSelectionController.kt`、
  `EditorScrollController.kt`、`EditorClipboardController.kt`、
  `EditorKeyInputController.kt`、`EditorLayoutController.kt` 的逻辑。
- 不改 ADR、不改 `CHANGELOG.md`（无用户可见变化）；不修 T-0073；
  不动 Rust/FFI；不新增依赖。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：全套 ≥ **535** 例（T-0083 基线）；重点
    `EditorViewSettingsTest`、`TabWidthParityTest`、`SoftWrapTest`。
  - 仪器（Q32：无设备，只编译）：
    `EditorTabSwitchInstrumentedTest`、
    `EditorSettingsInstrumentedTest`、
    `DocumentSessionsInstrumentedTest`、
    `EditorDocumentOpenInstrumentedTest`、
    `EditorRenderingInstrumentedTest`、`SoftWrapInstrumentedTest`。
- 人工核对：`git diff -w` 逐 hunk 确认没有函数体改写（只允许新文件、
  字段与委派、接收者替换、`EditorViewHost` 新成员、成员与 region
  删除）。
- 性能：不新增基准；本任务没有新增分配、FFI 或跨线程。

## 待确认/已确认

- [ ] **Q-T84-1 `boundSession` 与 `documentId` 的归属**：
  - 背景：今天是视图字段（`boundSession` 86 行、`documentId`
    282 行），`EditorViewHost.session` 是只读视图，
    `EditorLayoutController` 通过 lambda 读取 `documentId`。
  - 推荐：两个字段搬进 `EditorDocumentBinder`（构造参数给初始
    session），视图 `session` 改为 `documentBinder.session`，布局
    控制器的 lambda 改为 `{ documentBinder.documentId }`，删除视图
    字段。前向引用安全：这些读取都发生在方法运行时。KDoc 的
    Lifetime 段改为“唯一写路径是 binder 的 `rebindSession`”。
  - 备选：字段留在视图，binder 经新 host setter 写入 → 把只读接缝
    变成读写，不推荐。

- [ ] **Q-T84-2 需要新增的 `EditorViewHost` 成员**：
  - 背景：`onDocumentOpened` 末尾
    `InputMethodManager.restartInput(this)`；`setColors` 的
    `setBackgroundColor`；`setTextSizeSp` 用 `View.sp`
    （`TypedValue.applyDimension`）。控制器不能碰 `View`。
  - 推荐：加三个成员——`fun restartInput()`、
    `fun setHostBackgroundColor(color: Int)`、
    `fun spToPx(value: Float): Float`（视图用现有 `sp(value)` 实现，
    数值与今天逐位相同），并把 Units 段改成“`density` 与
    `spToPx` 是仅有的两个换算”。
  - 备选：`sp` 走纯函数 `sp(value, scaledDensity)` + host 新增
    `val scaledDensity`（与 Q-T76-3 的 `dp` 对称）。成员总数相同但
    多一个可读字段，不推荐。

- [ ] **Q-T84-3 `setShiftSelecting` 放哪个控制器**：
  - 背景：它由 `MainScreen` 的 `AndroidView.update` 调用，写
    `sel.shiftSelecting`/`shiftAnchorByte`，读侧在
    `EditorSelectionController`。
  - 推荐：放进 `EditorAppearance`（与其它“应用设置”同形），KDoc
    写明“只写这两个字段，读侧归选区控制器”。
  - 备选：放进 `EditorSelectionController`（读写同处，但要改
    T-0080 已验收文件，且它不再是纯粹的输入控制器）。

- [ ] **Q-T84-4 `requestWrapColumnsIfNeeded` 的调用点**：
  - 背景：今天由 `setSoftWrap`、`setTextSizeSp` 与
    `onSizeChanged`（视图）三处调用。
  - 推荐：在 `EditorAppearance` 内改为 `fun`
    （`internal class` 内等价 internal），视图 `onSizeChanged`
    末尾调 `appearance.requestWrapColumnsIfNeeded()`；不保留 private
    包装（会多一层无意义委派）。
  - 备选：视图保留 private 同名包装转调控制器。

- [ ] **Q-T84-5 两个控制器的依赖与声明顺序**：
  - 背景：binder 需要 `paint`/`layout`/`sel`/`pointer`/`input`/
    `scroll`/`selection`/`clipboard`；appearance 需要
    `paint`/`layout`/`sel`/`geometry`/`scroll` 与
    `host.onWrapColumnsRequested`。
  - 推荐：两者都声明在 `pointerController` 之后（最后两个字段），
    appearance 在前、binder 在后；binder 不依赖 appearance（
    `onDocumentOpened` 直接复位状态字段，不调 appearance 方法）。
    控制器只在方法运行时读 `host.session`，构造期不读。
  - 备选：appearance 提前到 `keyInput` 之前——没有必要。

- [ ] **Q-T84-6 约 370 行搬移是否拆成两个任务**：
  - 背景：`conventions.md` §1 建议单个任务 ≤ 约 400 行有效改动。
  - 推荐：**不拆分**。两块的“复位集合”必须一致：
    `onDocumentOpened` 复位布局缓存、行号标签、折行列、Tab 宽度与
    `scrollX/Y`，正是 appearance 的私有状态；拆开会让同一张清单跨
    两个任务维护。预计视图净减约 370 行、新文件合计约 420 行。
  - 备选：11a（binder）/ 11b（appearance），两个分支两个提交。

- [ ] **Q-T84-7 “不改行为”的核对口径**：
  - 背景：搬移 20 个入口，包含 `EditorViewport` 的 5 个 `override`
    与 `MainScreen` 直接调用的 5 个公开方法，任何签名或可见性变化
    都会破坏已有仪器测试。
  - 推荐：沿用 T-0083——`git diff -w` 只允许“新文件 + 字段/委派 +
    接收者替换 + host 成员新增 + 成员删除”，全部公开签名与可见性
    不变，V9 的 15 条行为不变量逐条核对并写入实现记录。
  - 备选：顺便补假 host 单测（§4.8 测试欠账），本任务不做。

## 验收标准

- [ ] **V1** 新增 `editor/EditorDocumentBinder.kt` 与
  `editor/EditorAppearance.kt`：`internal class`，构造签名与范围 §1/§2
  一致，KDoc 含“单位/线程/状态所有权/边界”四项；
  `rg -n 'import android.view.View'`、
  `rg -n 'InputMethodManager'`、`rg -P 'EditorView(?!Host)'` 在
  两个新文件中无命中。
- [ ] **V2** 视图的 `private fun` 由 **3** 减到 **2**
  （`isRowDrawn`、`openSoftKeyboard`）；
  `rg -n 'requestWrapColumnsIfNeeded|onDocumentOpened|rebindSession|
  applySettings|invalidateAll|setShiftSelecting'` 在 `EditorView.kt`
  只命中一行委派。
- [ ] **V3** 指标（实测写入交接记录）：基线 `B` = **1110** 行；任务后
  `EditorView.kt` ≤ **800** 行（预计 720–760）；`override fun` **23**、
  `override val` **20**、`ForTest` **32** 与基线相同；两个新文件
  合计约 **380–460** 行。
- [ ] **V4** `git diff -w -- app/src/main/kotlin` 只含：两个新文件、
  字段与委派、接收者替换、`EditorViewHost` 三个新成员与 KDoc、
  成员与一个 region 删除；不存在条件/顺序/注释改写。
- [ ] **V5** `git diff --stat` 中 `app/src/test`、`app/src/androidTest`、
  `ui/`、`state/`、`platform/` 为空；`EditorViewport.kt`、
  `EditorInputConnection.kt`、`EditorInputHandler.kt`、
  `EditorSelectionController.kt`、`EditorScrollController.kt`、
  `EditorClipboardController.kt`、`EditorKeyInputController.kt`、
  `EditorLayoutController.kt` 无改动。
- [ ] **V6** 下列命令全部 `BUILD SUCCESSFUL`，命令与结果摘要写入
  “交接记录”：`--offline :app:ktlintCheck`、`assembleDebug`、
  `testDebugUnitTest`、`compileDebugAndroidTestKotlin`。
- [ ] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0
  errors、0 skipped；`EditorViewSettingsTest`、`TabWidthParityTest`、
  `SoftWrapTest` 在报告中且通过。
- [ ] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorDocumentBinder and
  EditorAppearance (T-0084)`；在
  `refactor/t84-editor-binder-appearance` 上；无 `CHANGELOG.md` 改动。
- [ ] **V9** 范围 §6 的 15 条行为不变量逐条核对，结论写入“实现记录”。
- [ ] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

1. 重测 `EditorView.kt` 行数、`private fun`、`override`、`ForTest`
   与各成员行号，把基线 `B` 写进任务单。
2. 读 `EditorView.kt` 的 480–500、720–1090 与
   `EditorViewHost`/`EditorLayoutState`/`EditorPaintState`，落实
   接收者替换表与 KDoc 的四段内容。
3. 按 Q-T84-2 先加 `EditorViewHost` 三个成员与 `EditorView` 的
   实现，编译一次确认接缝可用。
4. 新建 `EditorAppearance.kt`：先搬 `invalidateAll`、
   `requestWrapColumnsIfNeeded`，再搬 `applySettings` 一链，最后
   `setShiftSelecting`；KDoc 一次写全。
5. 新建 `EditorDocumentBinder.kt`：搬两个字段与 11 个成员（按
   `onDocumentOpened` → `showDocument` → `rebindSession` →
   组合提交 → 偏移的顺序）。
6. 视图接两个字段与 22 个委派，删除字段、`requestWrapColumnsIfNeeded`
   与 region 标记；`git diff -w` 自查 V2–V5、V9。
7. 跑 V6 的四条 gradle 命令；无设备时记 Q32；更新本任务单与
   `backlog.md`，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行，只要求
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
- Q-T84-1…Q-T84-7 待人类确认；确认前不实现。
- 上游 T-0083 的代码已在 `main`（`28f7a26`），仅待独立审查，未阻塞
  本任务起草。

## 交接记录

- 日期：2026-12-13 18:28
- 分支与提交：无（起草，未创建实现分支）
- 已完成：起草任务单；更新 `backlog.md` 的 T-0084 条目
- 未完成：Q-T84-1…Q-T84-7 待确认；实现、测试与提交
- 测试结果：未运行（起草阶段）
- 下一步建议：人类回答 Q-T84-1…Q-T84-7 后置为 Ready，按“计划”
  第 1 步重测基线
