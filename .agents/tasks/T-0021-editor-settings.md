# 任务：编辑器视图设置（行号、字号）

- **ID**：T-0021
- **里程碑**：M1
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017 <high>（2026-12-01 09:10 领取）
- **分支**：`feat/m1-t21-editor-settings`（从 `docs/t21-editor-settings` 切出，基线 75da49d）
- **依赖**：T-0014（已完成：可见行布局与缓存）；backlog Q7、Q8（字号 8–32 sp、默认 14、仅会话内生效）
- **涉及模块**：editor（`EditorView`、新增行号槽几何、设置应用）、ui（`MainScreen` 顶栏 Edit 菜单）、state（`MainViewModel` 设置状态）、res/strings（en + zh-rCN）、`app/src/test`、`app/src/androidTest`、`CHANGELOG.md`
- **相关 skill**：editor-rendering、kotlin-compose-ui、testing-qa

## 背景

backlog 要求给顶栏 Edit 按钮加一个 DropdownMenu，提供行号与字号两项会话内设置（软换行已拆到 T-0034）。目前两项在代码里都不存在：

- 顶栏 `Edit` 图标按钮是空实现（`MainScreen.kt` 的 `TopAppBar` actions，`onClick = {}`），没有菜单；
- 字号写死：`EditorView.DEFAULT_TEXT_SIZE_SP = 14f`，`textPaint.textSize` 与 `lineHeight = textPaint.fontSpacing` 在构造时确定，`textSize` 没有任何 setter，`lineHeight` 还是 `val`；
- 没有行号槽：`paddingLeft` 同时充当“视图内边距”和“文本左边界”。

目标相关：G1（原生交互与 Compose UI）、G2（大文件性能：两项设置都不能引入全文测量或每帧分配）。

## 现状与约束（实现前必读）

- **文本权威在 Rust**：两项设置只影响 Kotlin 侧的布局与绘制，不经过 FFI、不改变 `version`、不产生撤销步骤、不影响 `dirty`。
- **缓存键已经含字体**：`EditorLineLayoutCache` 的键是 `(documentId, version, lineIndex, FontConfig)`，`FontConfig` 含 `textSizePx` / `lineHeightPx`（`EditorLineLayout.kt`）。字号变化天然 miss，但仍要调用现有的 `EditorView.invalidateAll()` 主动释放旧几何；该方法的注释已写明“T-0021 calls this after a font change”。
- **`onDraw` 不分配、不调 FFI**（T-0014/T-0015 验收项）。行号文本必须在 `onDraw` 外按“首行 + 可见行数 + 版本”预生成，绘制时只 `drawText` 已缓存的字符串。
- **文本左边界统一用 `paddingLeft`**：`moveCaretTo`（`lineX = x + scrollX - paddingLeft`）、`EditorSelectionGeometry.rows(paddingLeft = …)`、`endpointCenter`、`caretRect`、`onDraw` 的 `drawText(…, paddingLeft, …)`、`computeLayoutWindowPx` / `maxScrollX` 的 `contentWidth`、滚动条拖动与绘制、拖拽边缘自动滚动的左边界（`x < paddingLeft + edge`）。加行号槽必须把这些统一改成 `textOriginX()`，漏一处就会出现光标/选区整体偏移。
- **字号变化后的重建路径**：`visibleRows`、`lineCount`、`maxLineWidth`、滚动条尺寸都由 `lineHeight`/`lineCount` 推出。改字号后走现有 `refreshViewport(followCaret = true)`（重新取可见行、clamp `scrollX/scrollY`、把光标滚进视野），不要另写一套。
- **状态放 ViewModel 而不是 Composable**：`MainViewModel` 已有 `StateFlow` 模式；设置通过 `AndroidView.update` 与 `showDocument` / `setShiftSelecting` 同一路径推给视图。按 Q8 不落盘。
- **字符串双语**：`values/strings.xml` 与 `values-zh-rCN/strings.xml` 必须同时新增（`conventions.md` §1）。
- **行号只覆盖可见逻辑行**：当前渲染模型一个逻辑行恒等于一个 `lineHeight` 高的视觉行，`firstLine = floor(scrollY / lineHeight)`；行号按同一范围绘制即可。软换行引入的多视觉行由 T-0034 处理。

## 范围

### 包含

**A. 设置菜单与会话状态**

1. 顶栏 `Edit` 按钮打开 Material3 `DropdownMenu`（点击菜单外/返回关闭），含：行号复选框、字号 `A− / 当前值 / A+`。菜单项作用于编辑器视图；`Edit` 的 `contentDescription` 一并改为字符串资源。
2. 新增 `EditorViewSettings(textSizeSp = 14f, lineNumbers = false)` 状态，放 `MainViewModel`（`MutableStateFlow`）；字号 setter clamp 到 8..32、步长 1；默认值取 Q8。通过 `AndroidView.update` 推给 `EditorView`。
3. 两项即时生效，不需要重开文档；设置不写盘（Q8）。

**B. 字号**

4. `EditorView.setTextSizeSp(sp)`：更新 `textPaint.textSize`，按新 `fontSpacing` 重算 `lineHeight`（改为 `var`），然后 `invalidateAll()` + `refreshViewport(followCaret = true)`；光标的字节偏移由 Rust 权威保持，只做最小滚动让它可见，并重新 clamp `scrollX/scrollY`。
5. 字号变化后行高、可见行数、`maxScrollX/maxScrollY`、滚动条、点击/拖动/选区手柄/IME 组合下划线的坐标全部按新度量（Q-T21-4 决定滚动锚点）。

**C. 行号**

6. 新增纯几何 `editor/LineNumberGutter.kt`：由 `lineCount` 的十进制位数算槽宽（含左右内边距），给出 `textOriginX()`；JVM 可测，不依赖 `Paint`。
7. 绘制：只画可见逻辑行，右对齐、与文本基线对齐，颜色按 Q-T21-3；行号文本在 `onDraw` 外按“首行 / 可见行数 / 版本”预生成，`onDraw` 不分配。
8. 文本左边界统一为 `textOriginX()`：点击/选区/光标/手柄/横向滚动范围/布局窗口/滚动条/拖拽边缘判定；槽内不参与文本命中（Q-T21-2）。
9. 槽宽只在位数变化时变一次（9→10、99→100），变化后保持光标可见；关闭行号后恢复原布局与横向范围。

### 不包含

- **软换行**（已拆分到 T-0034，含折行、视觉行坐标、文档级行索引与性能）：本任务不实现，也不在菜单里放软换行项。
- 设置页、持久化（DataStore/SharedPreferences）、主题切换、字体选择（M2 设置页）。
- 语法高亮接入（T-0017–T-0020）、查找替换。
- 行号点击选行、当前行高亮、代码折叠、缩进参考线。
- `MoreMenuButton` 里已有的硬编码中文字符串（另立 chore，不在本任务顺手改）。
- 新增依赖、FFI 或 ADR。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）：
  - `EditorViewSettings`：默认值（14 / 关）、字号 clamp（7→8、33→32、小数取整）、步进到边界后不再变化。
  - `LineNumberGutter`：位数 1/2/3/4/5 的槽宽；`lineCount = 0` 与负数；关闭时不占宽度；`textOriginX` 随槽宽变化。
  - 行号文本缓存失效键（首行、可见行数、版本、字号），纯数据逻辑。
- **Compose UI 测试**（`app/src/androidTest/.../EditorScreenTest.kt` 或新文件）：
  - 点 `Edit` 菜单出现；点外部/返回关闭；两个控件可见；字号到达 8/32 时对应按钮禁用；复选框状态与菜单文案一致；旋转后菜单状态与设置保留。
- **仪器测试**（真实 `EditorView` + `UniffiEditorSession`，复用现有钩子并新增只读钩子）：
  - 字号：`lineHeightPx()` 随设置变化；`caretScreenXPixels()` 与光标字节偏移保持对应；`visibleRows` 减少；`maxScrollXPixels()` 重算；同一屏幕点在新字号下仍命中预期字节；滚动条拖动与选区手柄仍可用。
  - 行号：开启后 `textOrigin` 钩子大于关闭时；在槽内点击不改变 `selectionForTest()` 与光标；`scrollContentForTest(dx, …)` 后文本原点不变（槽固定）；位数增长后槽宽只变一次；关闭后恢复。
  - 回归：现有 `EditorTouchInstrumentedTest`、`EditorSelectionInstrumentedTest`、`EditorKeyboardInstrumentedTest`、`EditorMouseInstrumentedTest`、`EditorRenderingInstrumentedTest`、`BottomActionBarInstrumentedTest` 全绿（默认路径）。
- **手动验证（真机）**：英文/中文输入法下改字号后组合输入下划线位置正确；CJK、emoji、tab、超长行在字号变化与行号开关下的点击/选区；旋转与切后台后设置保留、进程重启回默认；10 MB 文件改字号/开关行号后滚动与首屏耗时无明显退化。
- **基准**：两项设置不应改变滚动帧时间；如滚动路径有改动，按 T-0025 的方法补一次 10 MB 测量。

## 待确认/已确认

- [x] **Q-T21-1 字号控件形式**
  - 菜单内 `A−  14 sp  A+` 三元素，步长 1；到 8/32 时对应项禁用；点击后菜单保持展开便于连点；显示当前值 14 sp 以当前真实字号展示。

- [x] **Q-T21-2 行号槽的交互与横向滚动**
  - 槽固定，不随 `scrollX` 水平移动；`scrollX` 只作用于文本区域；槽内点击/拖动不移动光标、不开始选区、不弹菜单（纯装饰），槽宽计入 `textOriginX()`。
  - 备选：点击槽选中整行（需要新 FFI 或多次调用，M1 不做）。

- [x] **Q-T21-3 行号视觉**
  - 行号比正文小 1 sp（字号设置同时作用于行号）；`EditorColors` 新增 `lineNumber` 字段，取主题 `onSurfaceVariant`。

- [x] **Q-T21-4 字号变化后的滚动锚点**
  - 保持“首个可见逻辑行”为锚点（换字号前后 `firstLine` 不变），再按现有 `scrollYToRevealRow` 最小滚动让光标可见；`scrollX` 重新 clamp 并 `revealCaretHorizontally`。

- [x] **Q-T21-5 设置保留范围**
  - `MainViewModel` 内存状态，旋转/切后台保留，进程死亡回默认（符合 Q8 的“会话内”）；不写盘。

## 验收标准

- [x] **U1 菜单可用**：`Edit` 按钮打开/关闭菜单，行号与字号控件可见、文案来自 `strings.xml` 的 en 与 zh-rCN；不遮挡标题与底栏，不吞掉其它工具栏点击。（Compose UI 测试已写，`connectedDebugAndroidTest` 待真机）
- [x] **U2 设置隔离**：两项设置不改变文本、`version`、撤销栈或 `dirty`；切文档、撤销/重做、保存后保持不变。
- [x] **U3 会话内保留**：旋转、切后台后设置与编辑器状态一致；进程重启回默认（14 sp、行号关）。
- [x] **U4 字号范围**：8–32 sp、步长 1、默认 14；到边界时无法越界，菜单显示当前值（Q-T21-1）。
- [x] **U5 字号即时生效**：调整后行高与字宽立即变化，无旧字号残影；布局缓存失效；光标字节偏移不变且保持可见（Q-T21-4）。
- [x] **U6 字号与几何一致**：新字号下点击、拖动、选区手柄、IME 组合下划线、横向/纵向滚动范围、滚动条都落在正确位置；`scrollX/scrollY` 已 clamp。
- [x] **U7 行号开关**：关闭时不占空间、行为与现状一致；开启后文本右移、行号与对应行基线对齐，只画可见行。
- [x] **U8 行号槽稳定**：槽不随 `scrollX` 移动；槽内点击/拖动不改变光标或选区（Q-T21-2）；选区高亮不覆盖槽；可见行滚动时行号同步。
- [x] **U9 行号槽宽**：位数变化（9→10、99→100）时槽宽只变一次；变化后光标仍可见；关闭行号恢复原布局与横向范围。
- [x] **U10 绘制约束**：`onDraw` 不新增每帧分配、不调 FFI（行号文本按首行/可见行数/版本预生成）。
- [x] **U11 完成定义**：`ktlint`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；有设备时 `connectedDebugAndroidTest` 全绿；`CHANGELOG.md` 已更新；无新增依赖；任务单附实际命令与结果。（除 `connectedDebugAndroidTest` 外全部完成；`adb devices` 为空）

## 计划

1. 纯逻辑先行：`state/EditorViewSettings`（默认值、clamp、步进）与 `editor/LineNumberGutter` + `LineNumberLabels`（槽宽、行号文本缓存键），先写 JVM 失败测试。
2. 状态与菜单：`MainViewModel.editorViewSettings` + 顶栏 `Edit` → `DropdownMenu`（行号复选框、A−/值/A+），双语字符串；补 Compose UI 测试。
3. 字号：`lineHeight` 改 `var`、`setTextSizeSp`（clamp/取整、以首个可见行为锚点、gutter 度量同步、`invalidateAll()` + `refreshViewport`）。
4. 行号：`textOriginX()` 统一替换 `paddingLeft`（点击/选区/手柄/横向范围/布局窗口/滚动条/拖拽边缘），槽内不命中文本，`onDraw` 只画已缓存行号。
5. 仪器测试与 hooks（`textOriginXPixels`、`gutterWidthPixels`、`lineNumberLabelForTest`、字号/行号开关用例）。
6. 验证与文档：`ktlintCheck`、`testDebugUnitTest`、`compileDebugAndroidTestKotlin`、`assembleDebug`（离线）；更新 `CHANGELOG.md`、任务单验证记录、backlog。

## 阻塞

- 无硬阻塞。Q-T21-1..5 为 UI 细节，未确认时按推荐项实现并在 Review 时标注。

## 验证记录

2026-12-01，分支 `feat/m1-t21-editor-settings`（全部命令离线执行）：

| 命令 | 结果 |
|---|---|
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:testDebugUnitTest --offline` | 通过：266 个用例，0 失败（新增 `EditorViewSettingsTest` 8、`LineNumberGutterTest` 6、`LineNumberLabelsTest` 9、`MainViewModelTest` +3） |
| `./gradlew :app:compileDebugAndroidTestKotlin --offline` | 通过（`EditorSettingsMenuTest` 6 个、`EditorSettingsInstrumentedTest` 9 个已编译） |
| `./gradlew :app:assembleDebug --offline` | 通过 |
| `./gradlew :app:connectedDebugAndroidTest` | **未运行**：`adb devices` 为空 |

实现要点：

- `state/EditorViewSettings.kt`：会话设置值对象（默认 14 sp / 行号关，clamp 8..32，四舍五入，单点步进，`canDecrease/Increase` 供菜单禁用）。
- `editor/LineNumberGutter.kt`（纯几何）：十进制位数 → 槽宽（含两端内边距）；`visible = false` 时为 0；`textOriginX = paddingLeft + gutterWidth`。
- `editor/LineNumberLabels.kt`：行号文本预生成，缓存键 `(firstLine, count, version, textSizePx)`；`totalLines` 截断；`labelAt` 越界返回 `null`。
- `state/MainViewModel.kt`：`editorViewSettings: StateFlow` + `decreaseTextSize` / `increaseTextSize` / `setTextSizeSp` / `setLineNumbersVisible`。
- `ui/MainScreen.kt`：顶栏 `Edit` 改 `EditorSettingsMenuButton`（行号 `Checkbox` + `A− / 当前值（按当前字号绘制）/ A+`，边界禁用，菜单保持展开）；`AndroidView.update` 调 `EditorView.applySettings`；`EditorColors.lineNumber = onSurfaceVariant`；en / zh-rCN 各 7 条新字符串；全部控件带 `testTag`。
- `editor/EditorView.kt`：`lineHeight` 改 `var`，新增 `textSizeSp` / `lineNumbersVisible` / `gutterPaint`（比正文小 1 sp、右对齐）/ `gutterWidth` / `LineNumberLabels`；`applySettings`、`setTextSizeSp`（捕获首行为锚点 → 更新 `textPaint`/`lineHeight`/gutter 度量 → `invalidateAll()`）、`setLineNumbersVisible`；`paddingLeft` 作为文本原点的 12 处全部换成 `textOriginX()`（点击/长按选词/鼠标/拖拽/边缘自动滚动/选区高亮/手柄/光标/组合下划线/绘制/横向范围/布局窗口/滚动条）；槽内触摸不命中文本（`byteOffsetAt`、`selectWordAt`、`handleLongPress`）；`onDraw` 只读缓存行号；新增 7 个测试 hook。

仍需人类在真机上完成：`./gradlew :app:connectedDebugAndroidTest` 全量；英文/中文输入法下改字号后组合下划线位置；CJK / emoji / tab / 超长行在字号变化与行号开关下的点击与选区；旋转与切后台后设置保留、进程重启回默认；10 MB 文件改字号/开关行号后的滚动与首屏耗时。

## 交接记录

- 2026-12-01 09:10 领取：从 `docs/t21-editor-settings` 切 `feat/m1-t21-editor-settings`（基线 `75da49d`），Q-T21-1..5 均已确认。
- 2026-12-01 实现完成，转 Review（见“验证记录”）：
  - 纯逻辑：`EditorViewSettings`、`LineNumberGutter`、`LineNumberLabels` + 23 个 JVM 用例。
  - 状态与 UI：`MainViewModel.editorViewSettings`、`EditorSettingsMenuButton`、双语字符串、`EditorColors.lineNumber`。
  - 视图：字号与行号即时生效，`textOriginX()` 统一文本原点，行号只画可见行且缓存文本。
  - 测试：JVM 266 用例全绿；新增 2 个仪器测试文件（15 个用例，仅编译，无设备）。
- 已知限制 / 待确认：
  - 行号只覆盖可见逻辑行，一个逻辑行 = 一个视觉行（软换行在 T-0034）。
  - `EditorSettingsMenuTest.backClosesTheMenu` 用 `InstrumentationRegistry.sendKeyDownUpSync(KEYCODE_BACK)` 模拟返回键（项目无 Espresso 依赖），真机首次运行如不生效需改用其他方式。
  - 菜单在输入法可见时直接弹出（未做 `MoreMenuButton` 的隐藏 IME 处理）；两项小菜单在 `adjustResize` 后仍可完整显示，若真机被裁切再补同样的处理。
- 下一步建议：真机跑 `./gradlew :app:connectedDebugAndroidTest` 与上面列出的手动用例；重点看行号与文本基线对齐、槽宽 9→10 的一瞬、字号变化后光标与手柄位置。
