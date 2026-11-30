# 任务：实体鼠标输入（左键选区、右键菜单、滚轮滚动）

- **ID**：T-0030
- **里程碑**：M1
- **类型**：feat
- **状态**：Review（自动化检查通过；真机 U1–U8 手动验证待做）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`feat/m1-t30-mouse-input`（从 `docs/t30-mouse-input` 切出，含任务单提交 `92313c3`）
- **依赖**：T-0015（视口与触摸滚动）、T-0016（选区 FFI）、T-0031（选区 UI 与浮动菜单）、T-0028（Shift 锚点语义可参考）；与 T-0029（实体键盘）、T-0033（底栏点亮）无依赖
- **涉及模块**：editor（`EditorView` 的鼠标分流与新 `onGenericMotionEvent`、新增 `editor/MouseInput.kt`、`SelectionMenu` 的按点定位/空选区）
- **相关 skill**：editor-rendering、testing-qa

## 背景

鼠标（USB / 蓝牙 / DeX / Chromebook）接到 Android 上时，Rcode 目前对左键、右键和滚轮都没有处理：`EditorView` 只实现 `onTouchEvent`，没有 `onGenericMotionEvent`；右键事件会落进 `GestureDetector` 被当成一次普通点击（移动光标并弹输入法）；滚轮事件在 `onTouchEvent` 里根本收不到。backlog 要求：鼠标接入时左键选区，右键显示 context 菜单，滚轮上下滚动，Shift+滚轮左右滚动。

目标相关：G1（原生交互）。

## 现状与约束（实现前必读）

- **编辑器是自定义 `View`**（ADR-0002）：鼠标必须走 `onTouchEvent` / `onGenericMotionEvent`，不要引入 Compose pointer input，也不要改成 `BasicTextField`。
- **现有触摸优先级**（`onTouchEvent`，T-0015 / T-0031）：滚动条拖动 → `handleAt()` 手柄拖动 → `selectionDrag` 跟踪 → `GestureDetector`（单击 / 双击选词 / 长按选词 / 拖动滚动 / 惯性）。鼠标分支必须在这条链之前分流，触摸源保持原样。
- **滚轮不进 `onTouchEvent`**：`ACTION_SCROLL` 只出现在 `onGenericMotionEvent`（`AXIS_VSCROLL` / `AXIS_HSCROLL`），现在没有任何实现。
- **右键的表现因设备而异**：`MotionEvent.getButtonState()` 含 `BUTTON_SECONDARY`；部分设备对非主键发 `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE`（`getActionButton()`），也有设备直接发 `ACTION_DOWN` + `buttonState`。两条都要处理（Q-T30-1），真机确认 DeX / 蓝牙鼠标实际走哪条。右键绝不能触发 `onSingleTapUp`（会移动光标、`requestFocus()`、`showKeyboard()`）。
- **可复用的光标/选区入口**：单击走 `moveCaretTo(x, y)`（按行 + 字符边界命中，最终调用 Rust `moveCursor`）；扩展走 `session.setSelection(anchor, focus)`。拖动选区已有锚点模型：`selectionDrag`（`DRAG_NONE` / `DRAG_LONG_PRESS` / 手柄）、`dragFixedByte`、`trackSelectionDrag(x, y)`、`finishSelectionDrag()`，以及边缘自动滚动（`dragAutoScrollX/Y`、`startEdgeAutoScroll` / `stopEdgeAutoScroll`）。鼠标拖动应复用它们，不要另写选区算法。
- **选区权威在 Rust**（T-0016）：Kotlin 只用 `setSelection` / `moveCursor`；选区变化不改版本号；`selectedText` 有 1 MiB 上限，鼠标路径只在菜单/IME 通知时使用。
- **浮动菜单**：`editor/SelectionMenu.kt`（`PopupWindow` + Compose）现在由 `showSelectionMenu()` 按**选区包围盒**定位，选区为空时直接不显示；放置算法在 `editor/SelectionMenuGeometry.kt`。右键要求“在指针处显示”且可能无选区，因此需要给菜单加“按点定位 + Copy/Cut 可禁用”的入口（Q-T30-5）；不要换成系统 `PopupMenu`（样式与 T-0031 不一致）。
- **滚动入口**：私有 `scrollContentBy(dx, dy)` → `scrollContentTo`（clamp 到 `maxScrollX()` / `maxScrollY()`，必要时重载布局窗口）。惯性 `OverScroller` 只服务触摸 fling；滚轮应直接调用 `scrollContentBy` 并 `postInvalidateOnAnimation()`（或沿用内部 invalidation），**不要**启动 fling。
- **焦点/输入法**：`onSingleTapUp` 会 `requestFocus()` + `showKeyboard()`；鼠标单击是否弹软键盘见 Q-T30-2。
- **悬停**：`ACTION_HOVER_MOVE` 不处理（本轮不做指针形状/悬停重绘，逐帧 invalidate 会浪费）。
- **测试钩子已有**：`scrollContentForTest`、`maxScrollXPixels()`、`maxScrollYPixels()`、`lineHeightPx()`、`caretScreenXPixels()`、`selectionForTest()`、`selectionRowCountForTest()`；**没有**“当前滚动偏移”钩子，滚轮用例需要补一个只读钩子。
- 不新增依赖、不改 FFI、不新增用户可见字符串（菜单复用现有 Copy/Cut/Paste 文案与 `contentDescription`）。

## 范围

### 包含

1. **鼠标识别与分流**：`event.source == InputDevice.SOURCE_MOUSE`（或 `toolType == TOOL_TYPE_MOUSE`）进入鼠标分支；其它 source 走现有触摸路径，行为与现在完全一致。
2. **左键**：
   - 单击：`moveCaretTo(x, y)` 定位光标；焦点/软键盘按 Q-T30-2。
   - 按下并拖动：以按下点的字节偏移为锚点，拖动时用 `setSelection` 扩展选区（复用 `selectionDrag = DRAG_LONG_PRESS` 的锚点模型），并启用现有边缘自动滚动；拖动期间**不**滚动视口。
   - `Shift + 左键单击`：从当前光标端扩展（有选区时保留远端锚点，Q-T30-3）。
   - 松开：结束拖动，更新选区高亮/手柄与 IME 选区通知；**不**自动弹菜单（Q-T30-4）。
3. **右键**：在指针处定位并显示浮动 Copy/Cut/Paste 菜单——点在非空选区内时保留选区；否则先移动光标并折叠选区。无选区时菜单仍显示，Copy/Cut 禁用、Paste 可用（Q-T30-5）。右键不聚焦、不弹软键盘。
4. **滚轮**：在 `onGenericMotionEvent` 处理 `ACTION_SCROLL`：
   - `AXIS_VSCROLL` → 垂直滚动；`AXIS_HSCROLL` → 水平滚动；
   - `Shift + AXIS_VSCROLL` → 水平滚动（Q-T30-7）；
   - 步长按 Q-T30-6，累积小数轴值，边界由 `scrollContentTo` clamp；不启动惯性。
5. **纯逻辑拆分**：鼠标按键分类与滚轮轴值 → 滚动增量放进 `editor/MouseInput.kt`（不引用 `MotionEvent`，Android 侧只做提取），配 JVM 单测；`EditorView` 只负责分发与调用现有光标/选区/滚动方法。
6. **测试钩子**：补一个只读的 `scrollOffsetsForTest()`（`scrollX to scrollY`）供滚轮仪器测试断言。
7. **文档**：`CHANGELOG.md` 记录用户可见变化；任务单验证记录与交接。

### 不包含

- 悬停效果（I-beam 指针形状、悬停高亮、提示气泡）、`onHoverEvent` 处理。
- 中键、侧键、滚轮按下、拖放（drag & drop）、双击选词/三击选行（双击仍只走触摸路径）。
- `Ctrl+滚轮` 缩放、平滑/惯性滚轮、触控板捏合手势、`Shift` 以外的滚轮修饰组合。
- 鼠标在底栏、菜单、标题栏、SAF 选择器中的行为。
- 选区菜单的样式、布局、文案与放置算法大改（只加“按点定位 + 可禁用 Copy/Cut”的最小入口）。
- 物理 Shift 与底栏 Shift 开关的统一；鼠标事件里的 Shift 只影响本次点击。
- 新增依赖、FFI 或 ADR（不改变分层，仍是自定义 View 内部行为）。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`），`app/src/test/.../editor/MouseInputTest.kt`：
  - 按键分类（纯数据类）：`BUTTON_PRIMARY` → 左；`BUTTON_SECONDARY` → 右；无按键 → 无；`ACTION_BUTTON_PRESS` 的 `actionButton` 与 `ACTION_DOWN` 的 `buttonState` 两种来源结论一致；中键/侧键 → 无（交还平台）。
  - 滚轮映射：`AXIS_VSCROLL = -1 / +1` 的上下方向；垂直每格 3 行、水平每格 48 dp；`Shift+垂直` 转水平；原生 `AXIS_HSCROLL` 同向生效；小数轴值累积（0.5 + 0.5 = 一格）；同一事件里 V/H 同时有效；`axisValue = 0` 不产生增量；用户设置字号变化后按当前 `lineHeight` 计算（不缓存像素值）。
- **仪器测试**（`app/src/androidTest/.../EditorMouseInstrumentedTest.kt`，真实 `EditorView` + `UniffiEditorSession`；`MotionEvent.obtain(...)` 设 `source = SOURCE_MOUSE` 后直接 `dispatchTouchEvent` / `dispatchGenericMotionEvent`）：
  - 左键单击：光标落在点击处；单击不产生编辑（version 不变）。
  - 左键拖动：`selectionForTest()` 的起止与按下/松开点一致；`selectionRowCountForTest()` > 0；拖动到视口底部时 `scrollY`（新钩子）增加，`scrollX` 不因拖动改变。
  - `Shift+左键单击`：从原光标端扩展到点击处；反向点击可收缩。
  - 右键（`ACTION_DOWN`+`BUTTON_SECONDARY` 与 `ACTION_BUTTON_PRESS` 两个变体）：点在选区内时选区不变；点在选区外时选区折叠到该点；菜单显示（新增 `isSelectionMenuShowingForTest()` 或等价断言）；不弹输入法（`isFocused`/`showKeyboard` 不被调用，可用 spy 包裹）。
  - 滚轮：垂直一格后 `scrollY` 增加 `3 * lineHeightPx()`；`Shift+垂直` 只改变 `scrollX`；`AXIS_HSCROLL` 同向；到文档首/尾 clamp 且不越界；滚轮不移动光标、version 不变、不产生撤销步骤。
  - 触摸回归：现有 `EditorScrollInstrumentedTest`、`EditorSelectionInstrumentedTest`、`EditorKeyboardInstrumentedTest`、`BottomActionBarInstrumentedTest` 全绿（`SOURCE_TOUCHSCREEN` 路径未变）。
- **手动验证（真机 / DeX，USB 与蓝牙鼠标各一次）**：
  - 左键单击/拖动/`Shift+单击`；拖动到边缘自动滚动；拖动时选区手柄与 IME 通知正常。
  - 右键在选区上、空白处、最后一行之外：菜单位置不挡指针、不越出视口；Copy/Cut 禁用规则与 `粘贴` 可用性正确；Copy 后剪贴板内容正确。
  - 滚轮上下、`Shift+滚轮` 左右、触控板水平轴；快速连续滚动流畅；首尾停住。
  - 鼠标与触摸混用：拔掉鼠标后触摸/键盘行为不变；悬停不触发重绘/不产生日志噪声。
- **基准**：不新增 Criterion 基准。滚轮是 O(1) 滚动 + 既有视口加载；如触摸滚动已有计数 session 断言，可加一条“滚轮不调用 `text()`”。

## 待确认/已确认

- [x] **Q-T30-1 右键识别方式**
  - 同时处理 `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE`（`getActionButton() == BUTTON_SECONDARY`）与 `ACTION_DOWN` / `ACTION_UP` 且 `buttonState & BUTTON_SECONDARY != 0`；真机确认 DeX 与蓝牙鼠标实际走哪条。

- [x] **Q-T30-2 鼠标左键是否弹软键盘**
  - 保持现状（左键单击照常 `requestFocus()` + `showKeyboard()`），M1 不区分输入设备；DeX/Chromebook 的观感真机再定，若要改需记录“最后一次输入源”。

- [x] **Q-T30-3 左键拖动与 `Shift+单击` 的锚点**
  - 拖动以**按下点**的字节偏移为锚点；`Shift+单击` 从**当前光标端**扩展（无选区时锚点=光标，有选区时保留远端），与 T-0028 的触摸 Shift 规则一致但不共享状态。

- [x] **Q-T30-4 鼠标拖动松手是否弹 Copy/Cut/Paste 菜单**
  - 不弹。右键负责菜单；触摸手柄拖动后的现有行为保持不变（给 `finishSelectionDrag` 增加“是否显示菜单”的参数，或鼠标路径松手后 `dismissSelectionMenu()`）。

- [x] **Q-T30-5 右键菜单的定位与空选区**
  - 给 `SelectionMenu` 增加“按点定位”入口（不改现有包围盒入口）；右键先按 Q-T30-3 的命中规则定位，菜单始终显示，空选区时 Copy/Cut 禁用、Paste 可用。
  - **2026-11-30 真机反馈后修订**：菜单在点击位置**上方**（底边 = `pointY - margin`），上方不够才放下方；横向**中点对齐 `pointX`**（`x = pointX - width/2`，仅夹紧到视图内边距）。

- [x] **Q-T30-6 滚轮步长与方向**
  - 垂直每格 **3 行**（`3 * lineHeight`），水平每格 **48 dp**；累积小数轴值（触控板/高精度滚轮）；字号变化后按当前 `lineHeight` 重新计算。
  - **2026-11-30 真机反馈后修订**：轴值表示滚轮运动方向而非内容偏移，实现取反（与 Compose `calculateMouseWheelScroll` 一致）：滚轮向下（`AXIS_VSCROLL` 负值）内容向下，水平轴负值向右。

- [x] **Q-T30-7 水平滚动来源**
  - `Shift + AXIS_VSCROLL` → 水平（backlog 明确要求），同时原生 `AXIS_HSCROLL`（触控板 / 倾斜滚轮）也生效；同一事件两者都有时以 H 轴为准，Shift 不再二次换算。

## 验收标准

- [ ] **U1 左键单击**：光标落在点击处的字符边界（含行尾、末行之后、空行）；不产生编辑、不改变 version。
- [ ] **U2 左键拖动选区**：按下点与松开点成为选区两端；拖动期间视口不滚动；拖动到视口上下边缘时自动滚动并继续扩展；高亮与两端手柄同步。
- [ ] **U3 `Shift+左键`**：从当前光标端扩展到点击处；反向点击收缩；已有选区时锚点保持在远端。
- [ ] **U4 右键菜单**：在选区上/空白处/末行之后右键都能显示菜单且位置靠近指针、不越出视口；空选区时 Copy/Cut 禁用、Paste 可用；选中文本后 Copy 内容正确。
- [ ] **U5 右键不误触**：右键不移动光标（点在选区内时）、不折叠选区、不聚焦、不弹软键盘、不触发单击/双击/拖动滚动。
- [ ] **U6 滚轮垂直滚动**：每格 3 行，方向正确；到文档首/尾 clamp；不移动光标、不产生编辑或撤销步骤。
- [ ] **U7 水平滚动**：`Shift+垂直` 与原生 `AXIS_HSCROLL` 都只改变 `scrollX`；长行文件可左右滚动，边界 clamp。
- [ ] **U8 触摸/键盘回归**：触摸点击、拖动滚动、惯性、长按/双击选词、手柄拖动、实体键盘与底栏行为与现在一致（现有仪器测试全绿）。
- [ ] **U9 性能与 DoD**：滚轮/拖动不产生全文读取（计数 session 断言无 `text()`）；无新增依赖/FFI/字符串；`CHANGELOG.md` 更新，`conventions.md` §7 逐项通过并附实际命令与真机结果。

## 验证记录

实现完成后实际运行的命令（2026-11-30，分支 `feat/m1-t30-mouse-input`）：

| 命令 | 结果 |
|---|---|
| `./gradlew --offline :app:testDebugUnitTest --rerun-tasks` | 通过（240 个；新增 `MouseInputTest` 19 个、`SelectionMenuGeometryTest` +6 个按点定位） |
| `./gradlew --offline :app:ktlintMainSourceSetCheck :app:ktlintAndroidTestSourceSetCheck :app:ktlintTestSourceSetCheck --rerun-tasks` | 通过 |
| `./gradlew --offline :app:compileDebugAndroidTestKotlin` | 通过（新增 `EditorMouseInstrumentedTest` 20 个用例已编译） |
| `./gradlew --offline :app:assembleDebug` | 通过 |
| `./gradlew :app:connectedDebugAndroidTest` | **未运行**：`adb devices` 为空，本次会话无设备可取 |

实现要点：

- `editor/MouseInput.kt`（新增）：`isMouse`（`SOURCE_MOUSE` / `TOOL_TYPE_MOUSE`）、`buttonFor`（`actionButton` 与 `buttonState` 两源，右键优先，中键/侧键归 `NONE`）、`Wheel`（每格 3 行 / 48 dp，Shift 转水平，H 轴优先且不二次换算，小数轴值累积，每事件读当前 `lineHeight`）。纯 Kotlin，无 `android.view` 依赖。
- `EditorView.onTouchEvent`：鼠标在触摸链之前分流；`handleMouseEvent` 处理左键（`beginMousePress`：焦点 + 软键盘按 Q-T30-2、按下点为锚、`Shift` 用 `selectionAnchorForExtension()`）、右键（`showContextMenuAt`：选区内保留、区外折叠、不聚焦/不弹输入法）、释放（`mouseButton` 记住按下的键，鼠标拖动结束不弹菜单，Q-T30-4）。
- `DRAG_MOUSE`：复用 `selectionDrag` 锚点模型与边缘自动滚动（`updateEdgeAutoScroll` 只排除 `DRAG_LONG_PRESS`），拖动本身不滚视口。
- `EditorView.onGenericMotionEvent`：`ACTION_SCROLL` → `MouseInput.Wheel` → `scrollContentBy` + `postInvalidateOnAnimation`，不启动惯性、不碰光标/版本/撤销。
- `moveCaretTo` 抽出 `byteOffsetAt(x, y)`，点击/右键/拖动共用同一点击→字节映射。
- `SelectionMenu`：新增 `copyEnabled` / `cutEnabled`（空选区时禁用，Paste 保留）；`SelectionMenuGeometry.placementForPoint` 提供“靠近指针、下方优先、越界翻转/夹紧”的放置。
- 测试钩子：`scrollOffsetsForTest()`、`keyboardShowCountForTest()`（项目无 mock 库，用于 U5 “右键不弹键盘”）。

新增/修改的自动化测试：

- `app/src/test/.../editor/MouseInputTest.kt`：按键分类两源一致、中/侧键归平台、常量与平台值对齐、滚轮方向/步长/Shift/水平轴优先/小数累积/字号变化/`reset`。
- `app/src/test/.../editor/SelectionMenuGeometryTest.kt`：按点放置（右下、底部翻转、左右/下内边距夹紧）。
- `app/src/androidTest/.../EditorMouseInstrumentedTest.kt`：左键单击/行尾/末行之后/空行、左键拖动选区、拖动不滚视口与边缘自动滚动、`Shift+单击` 扩展与收缩、右键两个事件变体、右键不聚焦/不弹键盘/不滚/不编辑、滚轮一/多格与上下界、小数累积、`Shift+滚轮`、原生 H 轴、滚轮与拖动均不读全文（计数 session）。

仍需人类完成（无设备）：

- `./gradlew :app:connectedDebugAndroidTest` 全量（含现有触摸/选区/键盘回归）。
- 真机 / DeX，USB 与蓝牙鼠标各一次：U1–U8；尤其 Q-T30-1 实际走 `ACTION_BUTTON_PRESS` 还是 `ACTION_DOWN`+`buttonState`，以及 `SOURCE_MOUSE` 是否能接上 DeX/Chromebook 触控板（若走 `SOURCE_MOUSE_RELATIVE`，还需扩大 `MouseInput.isMouse`）。
- 真机确认 `EditorMouseInstrumentedTest` 中边缘自动滚动用例（依赖下一帧）不会在慢设备上抖动。

## 计划

1. 先写 JVM 失败测试：`MouseInput` 的按键分类与滚轮映射（含 Shift、水平轴、小数累积）。
2. 新增 `editor/MouseInput.kt` 纯逻辑；`EditorView` 增加鼠标分流、`onGenericMotionEvent`、左键/右键/滚轮处理（复用 `moveCaretTo`、`selectionDrag`、`scrollContentBy`）。
3. `SelectionMenu` 增加按点定位与 Copy/Cut 可禁用入口；`finishSelectionDrag` 增加是否显示菜单的参数。
4. 补 `scrollOffsetsForTest()` / `isSelectionMenuShowingForTest()` 测试钩子，写 `EditorMouseInstrumentedTest`（含两种右键事件变体）。
5. 验证：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug --offline`；有设备时 `connectedDebugAndroidTest`。
6. 真机（USB + 蓝牙鼠标 / DeX）手动验证 U1–U8，更新 `CHANGELOG.md` 与任务单验证记录。

## 阻塞

- 无

## 交接记录

- 日期：2026-11-30 13:54
- 分支与提交：任务单在 `docs/t30-mouse-input`（仅文档，未实现）
- 已完成：现状调研（触摸/选区/菜单/滚动链路、鼠标事件入口缺口）、范围与验收标准草案
- 未完成：全部实现与验证
- 测试结果：不适用（未改动代码）
- 下一步建议：再从 `docs/t30-mouse-input` 切 `feat/m1-t30-mouse-input` 领取。

- 2026-11-30 14:12 领取：从 `docs/t30-mouse-input`（`92313c3`）切 `feat/m1-t30-mouse-input`，负责人 deepseek-v4p1-flash-1017。
- 2026-11-30 实现完成，转 Review：
  - 新增 `editor/MouseInput.kt`（纯逻辑）+ `EditorView` 鼠标分流 / `onGenericMotionEvent` / `DRAG_MOUSE` / `byteOffsetAt`；`SelectionMenu` 可禁用 Copy/Cut，`SelectionMenuGeometry.placementForPoint` 按点定位。
  - 验证：见“验证记录”（ktlint / 240 个 JVM 单测 / `compileDebugAndroidTestKotlin` / `assembleDebug` 均通过）。
- 未完成：`connectedDebugAndroidTest` 与真机 U1–U8（`adb devices` 为空），U1–U9 复选框均未勾选。
- 已知限制 / 待真机确认：
  - 鼠标事件只认 `SOURCE_MOUSE` 或 `TOOL_TYPE_MOUSE`；DeX/Chromebook 触控板若只报 `SOURCE_MOUSE_RELATIVE`，需在 `MouseInput.isMouse` 中补一条（属 Q-T30-1 真机确认范围）。
  - 鼠标不接管选区手柄/滚动条（任务范围明确排除）；鼠标左键单击按 Q-T30-2 仍会弹软键盘。
  - 同一右键若设备同时发 `ACTION_DOWN(buttonState)` 与 `ACTION_BUTTON_PRESS`，菜单会重算两次（无害）。
- 下一步建议：真机跑 `connectedDebugAndroidTest` 与手动用例后勾选 U1–U9，再合并到 `main`。

- 2026-11-30 14:40 真机反馈后的两个修复（网络中断后继续，同一负责人）：
  - `b99478b` 滚轮方向取反：`AXIS_VSCROLL` / `AXIS_HSCROLL` 是滚轮运动方向而非内容偏移，`MouseInput.Wheel` 统一取反；滚轮向下内容向下，`Shift+滚轮向下` 向右，触控板水平轴同语义。单测与仪器用例同步改轴值。
  - `SelectionMenuGeometry.placementForPoint` 改为“上方优先 + 横向中点对齐点击处”，上方不够才翻到下方，仍夹紧在视图内边距内；U4 的放置断言待真机复核。
  - 其余待办不变（`connectedDebugAndroidTest`、U1–U8 真机用例）。
