# 任务：行号槽固定在屏幕左侧（横向滚动时行号不跟着内容走）

- **ID**：T-0035
- **里程碑**：M1
- **类型**：fix
- **状态**：In Progress
- **负责人**：deepseek-v4p1-flash-1017 <high>（领取：2026-12-01 13:30）
- **分支**：`fix/m1-t35-line-number-gutter`（基于 `main` @ `c3f1e9c`）
- **依赖**：T-0021（行号槽、`textOriginX()`、`EditorViewSettings.lineNumbers`）、T-0034（软换行与视觉行，共用同一条绘制路径）；backlog T-0035 条目
- **涉及模块**：editor（`onDraw` 绘制顺序与裁剪、行号绘制坐标、手柄钳制）、`app/src/test`、`app/src/androidTest`、`CHANGELOG.md`
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0021 的验收写明“行号槽不参与文本命中、**不随横向滚动移动**”，但真机反馈：**关闭软换行时手指左滑，行号跟着内容一起往左滑出屏幕，行号就看不见了**。这是 T-0021 未达成的验收项，不是 T-0034 引入的新问题（T-0034 只是把软换行打开时 `scrollX` 固定为 0，掩盖了它）。

目标相关：G1（原生交互：行号是阅读时的固定参考，滚动时不能漂移）。

## 现状与约束（实现前必读）

根因在 `EditorView.onDraw`（`app/src/main/kotlin/com/hbcao/rcode/editor/EditorView.kt`）：

- `onDraw` 先 `canvas.drawColor(colors.background)`，然后 `canvas.save(); canvas.translate(-scrollX, -scrollY)`，之后的所有绘制（选区高亮、**行号**、文本行、组合下划线、光标、水滴手柄）都在**内容坐标系**里进行，最后 `canvas.restore()`，再在屏幕坐标里画滚动条。
- `drawLineNumbers()` 用 `x = paddingLeft + gutterWidth - gutterPaddingEnd`（内容坐标）画行号。因为它在 `translate` 之内，屏幕位置变成了 `x - scrollX`：`scrollX > 0` 时行号整体左移，越过视图左缘后彻底不可见。这是本次要修的行为。
- **同一个 `translate` 还让内容能画进行号槽**：文本行从 `textOriginX() = paddingLeft + gutterWidth` 起画，`scrollX > 0` 时行号槽区域里会出现滚进来的文本；行号先画、文本后画，所以滚进来的文本会**盖在行号上**。真机上“行号移动”和“行号被文本糊住”是同一个根因的两个表现。
- 文本区几何已经统一走 `textOriginX()` / `textAreaWidthPx()`：命中判定（`Q-T21-2`：`x < textOriginX()` 直接返回 `null`）、`maxScrollX`、光标 reveal 的左右边界、水平滚动条的起止都用它。也就是说**布局与命中已经认为“行号槽不滚动”，只有绘制没跟上**。
- 滚动条已经是对的：`drawScrollBars()` 在 `restore()` 之后绘制，水平滚动条以 `textOriginX()` 为起点，不进入行号槽。可以照这个模式处理行号。
- 水滴手柄在 `restore()` 之前绘制，钳制用 `SelectionHandleGeometry.clampCenterX`（左边界 `scrollX + halfSize`，即**视图**左缘）。行号槽可见时视图左缘落在槽内，因此一旦给文本区加裁剪，贴左缘的 START 手柄会被裁掉一半。这是本次必须一并决定的点（Q-T35-2）。
- 软换行开启时 `maxScrollX() = 0`、`scrollX = 0`（Q-T34-4），因此该组合下“行号漂移”不可见，但裁剪与坐标改动必须对它保持零行为变化。
- `onDraw` 的硬性约束不变（architecture §3.3、U10）：不分配对象、不调 FFI、只画 viewport ±1 屏；加 `save/restore + clipRect` 是常数开销。
- 现有测试盲点：`EditorSettingsInstrumentedTest.gutterStaysFixedWhileScrollingHorizontally` 断言的是 `scrollXPixels > 0`、`textOriginXPixels()` 不变、`lineNumberLabelForTest(0) == "1"`，**全是布局/字符串断言，没有验证像素画在哪里**，所以 bug 逃过了 T-0021 的测试。本任务必须补上“画在哪里”的测试（Q-T35-4）。

## 范围

### 包含

1. **行号改用屏幕坐标绘制**：按 Q-T35-1 选定方案，让行号的屏幕 x 与 `scrollX` 无关（纵向仍随 `scrollY`），横向滚动（拖拽、fling/惯性、鼠标滚轮、`scrollContentForTest`）过程中行号始终停在行号槽里。
2. **文本区裁剪**：文本行、选区高亮、IME 组合下划线、光标在水滴/竖线处都不再绘制到 `textOriginX()` 左侧（Q-T35-2 定裁剪口径）。滚进来的内容被裁掉后，行号槽里只剩行号本身。
3. **手柄与行号槽共存**：按 Q-T35-2 的结论决定手柄左边界（推荐：行号槽可见时钳制到文本区左缘，手柄不被裁剪、不压在行号上），并保持触摸与绘制用同一个中心（T-0031 的既有约定）。
4. **测试**：能复现“行号随横向滚动移动”的失败测试（仪器测试，像素断言优先），修复后转绿；JVM 纯函数测试覆盖新的钳制/裁剪参数。
5. **文档**：`CHANGELOG.md` 的 Fixed 增加一条；任务单填写验证记录；若 T-0021 的验收描述与实现有出入，在任务单中记录（不改 `.agents/` 的目标/范围）。

### 不包含

- 行号槽背景色、右侧分隔线、行号高亮当前行（M2 主题）。
- 软换行、行号语义、字号、`EditorViewSettings` 通道（T-0021/T-0034 已完成，本任务只改绘制几何）。
- 纵向滚动时行号的任何行为变化（保持现状）。
- 未命名文档标题、底栏、滚动条外观等无关样式。
- 重写 `onDraw` 的整体结构、引入图层/离屏位图缓存（除非 Q-T35-1 的备选方案被选中且确有必要，需说明理由）。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）：
  - `SelectionHandleGeometry.clampCenterX` 增加左边界参数后的用例：无行号槽（左边界 0，既有行为逐值不变）、行号槽可见（贴文本区左缘）、`max < min` 的退化情形。
  - 若 Q-T35-2 引入裁剪矩形纯函数（如 `EditorContentClip`）：行号槽关闭时左边界等于 `paddingLeft`（与修复前一致）、行号槽可见时等于 `textOriginX()`、`width` 小于 `textOriginX()` 的退化情形。
- **仪器测试**（`./gradlew :app:connectedDebugAndroidTest`，有设备时）：
  - `gutterStaysFixedWhileScrollingHorizontally` 扩写：开行号、超长行，`draw` 到 `Bitmap`，记录 `[0, textOriginX)` 区域像素；`scrollContentForTest(300f, 0f)` 后重画，**该区域像素必须逐字节一致**（当前实现会失败，作为回归测试）。
  - 文本不越界：同上滚动前后，断言行号槽区域内没有出现与背景/行号颜色不同的像素（即没有文本、选区、光标漏进去）；选区跨过行首时同样成立。
  - 手柄：行号槽可见 + 选区起点在第 1 列 + 已 `scrollX > 0`，断言 START 手柄的绘制矩形完全落在 `textOriginX()` 右侧，且 `handleAt` 能在该位置命中（触摸与绘制同中心）。
  - 回归：行号关闭时同一行长文本横向滚动的像素与修复前一致（裁剪左边界此时为 0）；软换行开启时现有 `SoftWrapInstrumentedTest` 全绿。
- **手动验证（真机，至少一款中端机）**：开行号 + 关闭软换行，左滑/惯性/鼠标滚轮横向滚动、拖动水平滚动条，确认行号不移动、不被文本覆盖；再打开软换行、关闭行号各验一次；10 MB 文件滚动一次确认不卡顿。
- **基准（如涉及热路径）**：`onDraw` 新增一次 `save/restore + clipRect`，用现有仪器测试的 `drawNanos`（`EditorRenderingInstrumentedTest`）对比修复前后，确认没有可测量的退化（A2 不变的粗检；正式数据仍归 T-0025）。

## 待确认/已确认

- [x] **Q-T35-1 行号绘制坐标系与顺序**
  - 行号在 `canvas.restore()` **之后**用屏幕坐标绘制（`x` 与 `scrollX` 无关，`y = rowTop(row) + baselineOffset - scrollY`），与滚动条同一层次，保证任何情况下都不被内容覆盖；内容仍在 `translate` 内、由裁剪兜底。

- [x] **Q-T35-2 裁剪范围与手柄左边界**
  - 只裁文本、不裁手柄（手柄可覆盖行号槽）。横向裁剪左边界 = `textOriginX()`（行号槽关闭时退化为 `paddingLeft`，与修复前一致），右边界与纵向裁剪保持现状（只由视图与画布负责）
  - `SelectionHandleGeometry.clampCenterX` 增加左边界参数，行号槽可见时手柄贴文本区左缘钳制，绘制与命中同源。

- [x] **Q-T35-3 行号槽视觉（背景/分隔线）**
  - 本任务不加。裁剪后行号槽显示的是 `colors.background`，与现状一致；样式留 M2 主题任务。

- [x] **Q-T35-4 回归测试形态**
  - 仪器测试以 `Bitmap` 像素断言为主（“行号槽区域在横向滚动前后逐字节一致”），配合现有内部钩子；不新增只为测试而存在的绘制坐标钩子。

## 验收标准

- [ ] **V1 行号固定**：行号槽可见、软换行关闭时，任何横向滚动（拖拽、fling、鼠标滚轮、滚动条、`scrollContentForTest`）后行号的屏幕 x 不变，不会滑出视图；`scrollX == maxScrollX` 时仍可见。
- [ ] **V2 内容不越界**：文本、选区高亮、IME 组合下划线、光标不绘制到行号槽内；横向滚动任意位置，行号槽区域像素只由背景与行号构成。
- [ ] **V3 手柄可达**：行号槽可见时，贴文本区左缘的选区起点手柄完整可见、可抓取、可拖动；触摸命中中心与绘制中心一致。
- [ ] **V4 无回归**：行号槽关闭时布局、命中、横向滚动范围与像素与修复前一致；软换行开启时行为不变（`scrollX` 恒为 0）；纵向滚动、行号随行号位宽变化、`refreshLineLabels` 时机不变。
- [ ] **V5 性能**：`onDraw` 仍不分配对象、不调 FFI，新增开销为一次 `save/restore + clipRect`；10 MB 文件滚动不出现新的掉帧（仪器 `drawNanos` 对比）。
- [x] **V6 完成定义**：`./gradlew :app:ktlintCheck`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；有设备时 `connectedDebugAndroidTest` 全绿（含本任务新增用例）；`CHANGELOG.md` 已更新；任务单附实际命令与结果。
  - 已完成 JVM 侧三项 + 仪器用例编译；无设备，`connectedDebugAndroidTest` 待人类（见“验证记录”）。

## 计划

1. 先写能复现的失败测试：仪器测试“横向滚动前后行号槽像素一致”，在现有实现上确认失败并记录输出。
2. 按 Q-T35-1 改 `onDraw`：行号移出 `translate`（屏幕坐标），内容按 Q-T35-2 裁剪。
3. 按 Q-T35-2 调整 `SelectionHandleGeometry.clampCenterX` 的左边界并补 JVM 用例，确认绘制与命中同源。
4. 补仪器测试：文本/选区/光标不越界、手柄贴文本区左缘可抓取、行号关闭与软换行开启的回归用例。
5. 真机验证横向滚动（左滑/惯性/滚轮/滚动条）+ 10 MB 滚动，记录 `drawNanos` 对比。
6. 更新 `CHANGELOG.md` 与本任务单验证记录；请审查 agent 对照 DoD 复核。

### 落地细节（实现时确定）

- `onDraw`：外层 `save/translate` 只包内容；内层 `save + clipRect(scrollX + textOriginX(), scrollY, scrollX + width, scrollY + height)`
  包选区、文本、组合下划线、光标；`restore` 后先画行号（屏幕坐标），再画手柄
  （改为屏幕坐标 `x - scrollX` / `y - scrollY`），最后画滚动条。行号压在手柄下面的原因：
  Q-T35-2 允许手柄覆盖行号槽，手柄必须先于行号可见。
- `SelectionHandleGeometry`：`clampCenterX` / `drawnCenterX` / `handleAt` 增加 `leftLimitX`（屏幕 x，
  默认 0）；`min = scrollX + leftLimitX + halfSize`，退化分支返回 `scrollX + (leftLimitX + viewWidth) / 2f`
  （`leftLimitX = 0` 时与修复前逐值相同）。
- `EditorView` 传 `leftLimitX = textOriginX()`（行号槽关闭时等于 `paddingLeft`，本仓库未设置 padding，故为 0）。
- 不引入新的绘制坐标钩子（Q-T35-4）：仪器测试用 `Bitmap` 像素断言 + 既有 `handleScreenXForTest`。

## 阻塞

- 当前环境 `adb devices` 为空（无真机/模拟器）：`connectedDebugAndroidTest` 与真机手动用例需人类执行；实现与 JVM 检查已完成（见“验证记录”）。

## 验证记录

环境：Termux / Linux，`adb devices` 为空（无真机、无模拟器），因此 `connectedDebugAndroidTest`
与真机手动用例本轮无法执行。

| 命令 | 结果 | 说明 |
|---|---|---|
| `./gradlew :app:ktlintCheck` | BUILD SUCCESSFUL | main / test / androidTest 三套源集 |
| `./gradlew :app:testDebugUnitTest` | BUILD SUCCESSFUL | 298 个用例，0 失败；`SelectionHandleGeometryTest` 19 个（新增 5 个） |
| `./gradlew :app:compileDebugAndroidTestKotlin` | BUILD SUCCESSFUL | 新增仪器测试已编译 |
| `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL | 调试 APK 可打包 |
| `./gradlew :app:connectedDebugAndroidTest` | 未执行 | `adb devices` 为空，需人类在真机执行 |

新增/改写的自动化用例：

- JVM `SelectionHandleGeometryTest`（5 个新用例）：`leftLimitX = 0` 与修复前逐值一致；行号槽
  可见时 `START` 手柄贴文本区左缘（`scrollX = 100`, `leftLimitX = 40` → 中心 146）；文本区比手柄
  还窄的退化情形返回 `scrollX + (leftLimitX + viewWidth) / 2`；`drawnCenterX` 与 `handleAt` 用
  同一个 `leftLimitX`。
- 仪器 `EditorSettingsInstrumentedTest`：
  - `gutterPixelsStayIdenticalWhileScrollingHorizontally`（V1）：`[0, gutterWidth)` 在
    `scrollContentForTest(300f, 0f)` 前后逐像素一致；修复前行号画在 `translate` 内，滚动后整段
    变化（会失败）。
  - `scrolledContentNeverPaintsIntoTheGutter`（V2）：文本红、光标蓝、选区绿，光标故意滚到行号槽
    中部，断言行号槽区域所有像素 `r == g == b`（只允许白底与灰行号）；修复前红/蓝/绿像素会出现在
    槽内。
  - 既有 `gutterStaysFixedWhileScrollingHorizontally` 保留为布局层回归。
- 仪器 `EditorSelectionInstrumentedTest`：
  - `startHandleStaysRightOfTheGutterAfterScrollingRight`（V3）：行号槽开启 + 选区起点在第 1 列 +
    `scrollX = 400`，`handleScreenXForTest(START) >= textOriginXPixels()`，并在该点 `ACTION_DOWN`
    必须进入手柄拖拽（绘制与命中同源）。

`onDraw` 开销（V5，代码层自检）：新增一次 `save/restore + clipRect`，参数全是已有 
`Float`/`scalar` 计算，没有分配对象、没有 FFI 调用；`drawHandles` 只是把 `-scrollX/-scrollY` 从外层
`translate` 移进每个手柄的 `translate`，路径仍只平移。`drawNanos` 的修复前后对比仍需真机执行。

待人类在真机补充：`connectedDebugAndroidTest` 全红绿结果、横向滚动（左滑/惯性/鼠标滚轮/滚动条）
手动用例、软换行开启与行号关闭的回归、 10 MB 文件滚动。

## 交接记录

- 日期：2026-12-01 13:40
- 分支与提交：`fix/m1-t35-line-number-gutter`，基于 `main` @ `c3f1e9c`；
  `ee37ef7` fix(editor) 实现与测试、`064b0d1` docs(task) 任务单与 backlog。
- 已完成：
  - 实现（Q-T35-1）：`EditorView.onDraw` 把内容包在 `save + clipRect(scrollX + textOriginX(), scrollY, scrollX + width, scrollY + height)` 内；行号在 `restore` 后用屏幕坐标绘制（`x` 与 `scrollX` 无关，`y` 减 `scrollY`）；手柄改为屏幕坐标，且在行号之后绘制（允许覆盖行号槽）。
  - 实现（Q-T35-2）：`SelectionHandleGeometry.clampCenterX` / `drawnCenterX` / `handleAt` 增加可选
    `leftLimitX`（默认 0），`EditorView` 传 `textOriginX()`；绘制与命中同源。
  - 测试：JVM 5 个新用例、仪器 3 个新用例（见上）。
  - 文档：`CHANGELOG.md` Fixed 加一条；任务单、backlog 状态更新。
- 未完成 / 阻塞：无设备，`connectedDebugAndroidTest` 与真机手动用例未跑；V1–V3 的仪器断言与 V5 的
  `drawNanos` 对比待人类补测。
- 测试结果：见“验证记录”表。
- 下一步建议：人类在真机执行 `./gradlew :app:connectedDebugAndroidTest`（重点看
  `EditorSettingsInstrumentedTest.gutterPixelsStayIdenticalWhileScrollingHorizontally`、
  `scrolledContentNeverPaintsIntoTheGutter`、`EditorSelectionInstrumentedTest.startHandleStaysRightOfTheGutterAfterScrollingRight`），
  并手动验证左滑/惯性/滚轮/滚动条；通过后将状态改为 Review 交审查 agent。
