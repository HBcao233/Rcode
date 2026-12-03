# 任务：实体键盘点亮底栏按钮与底栏方向键长按连续移动

- **ID**：T-0033
- **里程碑**：M1
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017 (2026-11-30 领取)
- **分支**：`feat/m1-t33-keyboard-bar-buttons`（基于 `docs/t33-keyboard-bar-buttons`；任务单与 Q 确认保留在该分支历史中）
- **依赖**：T-0028（底栏按钮、Ctrl/Shift 开关、`onOtherButton`）、T-0029（`handleHardwareKey` 分派、`EditorKeyCommands`、`onHardwareModifiersChanged`）、T-0032（`PressTint` 与 150 ms 最短按下反馈）、T-0015 / T-0016 / T-0031（光标与选区语义）
- **涉及模块**：editor（`EditorView.handleHardwareKey`）、state（`MainViewModel`、新增物理按键激活状态）、ui（`MainScreen.kt` 的 `ActionItem` / `ActionBarButton`、`ActionBarFeedback.kt` 或新文件）
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

用户提出：实体键盘按下 Tab、方向键、括号键时，底栏对应按钮应在视觉上显示激活；底栏方向键要能“按住连续移动光标”。现在底栏只有 Ctrl / Shift 会在物理键按住时点亮（T-0029 K12），其余按钮只有触摸反馈（T-0032）；底栏方向键是一次点击移动一步，按住不会重复。

目标相关：G1（原生交互）、G5（可独立完成并验证的小任务）。

## 现状核对（实现前必读）

**输入本身已经能工作**，不要重复实现；本任务的缺口只有“视觉点亮”和“底栏长按重复”。

| 能力 | 现状 | 本任务 |
|---|---|---|
| 物理 `TAB` 插入 4 个空格 | 已实现（T-0029，`EditorKeyCommands.TAB_TEXT`，Q-T29-2） | 只补点亮 |
| 物理方向键移动光标；`Shift+方向键` 扩展选区 | 已实现（`performEditorKey` / `EditorKeyCommand.Move*`） | 只补点亮 |
| 物理括号键 `( ) [ ] { }` 插入 | 已实现（可打印字符走 `unicodeChar` → `commitText`） | 只补点亮 |
| 物理 Ctrl / Shift 按住时底栏点亮 | 已实现（`reportHardwareModifiers` → `HardwareModifiersState`） | 不改 |
| 物理 Tab / 方向键 / 括号键点亮底栏 | **缺失** | 新增 |
| 按住物理方向键重复移动 | 已实现（`event.repeatCount`，Q-T29-4） | 不改 |
| 底栏方向键按住连续移动 | **缺失**：`ActionBarButton` 用 `clickable`，只在抬手触发一次 `onClick` | 新增 |
| 底栏按钮按下高亮（含抬手后 150 ms） | 已实现（`PressTint`，T-0032） | 复用 |

约束：

- **单一按键入口**：`EditorView.handleHardwareKey`（`onKeyDown` / `onKeyUp` / IME 转发的 `handleImeKeyEvent` 都走它）先用 `EditorKeyCommands.commandFor` 得到命令，未命中再走 `performEditorKey`，最后才交还平台。新的点亮上报必须加在这条路径上，不能在 `onKeyDown` 里另写一份映射。
- **命令式映射**：`EditorKeyCommand` 已能区分 `InsertText`（含 `TAB_TEXT` 与单个可打印字符）、`MoveHorizontal` / `MoveVertical`、`GoToLineEdge` 等。点亮映射建议按**命令/插入文本**推导，而不是按 `keyCode`（非 US 布局、AltGr 下 keyCode 与字符不对应）。
- **修饰键通道是独立的**：`EditorView` 目前只有 `onHardwareModifiersChanged(ctrl, shift)`（`reportedCtrl` / `reportedShift` 去抖，`resetHardwareModifiers` 在失焦/隐藏时清零）。非修饰键的点亮需要新的回调与新的状态对象，不能塞进 `HardwareModifiersState`（语义不同，且 Ctrl/Shift 没有“抬手后 150 ms”尾巴）。
- **着色优先级**：`ActionBarButton` 现在按 `enabled` → `item.active || tinted` → `LocalContentColor.current` 取色；`item.active` 只由 Ctrl/Shift 的 `ActionBarState`/`HardwareModifiersState` 设置。新点亮可以作为“第二个 active 来源”并入 `item.active`，也可以新增字段；不要改变 `PressTint` 的结构（T-0032 明确要求保留“原始交互流 + 纯逻辑计时”）。
- **按钮标识是字符串**：`ActionItem.id` 为 `row1_0..7` / `row2_0..7`，同时充当 `testTag`（`BottomActionBarInstrumentedTest` 用 `row1_0` = CTRL、`row1_1` = Tab、`row2_0` = ← 等定位）。硬件映射需要稳定标识，直接比字符串字面量会在两个文件里各留一份重复清单（见 Q-T33-6）。
- **点击语义**：底栏 row2 每个 `onClick` 先调 `onOtherButton()`（释放 Ctrl/Shift，Q-T28-2）再执行动作；`onClick` 在**抬手**时触发。长按重复改动手势检测时必须保住这两点，以及禁用态、`testTag`、TalkBack 的 `contentDescription` 与 `role`。
- **光标动作入口**：底栏方向键走 `EditorView.moveCaretHorizontalBarAction` / `moveCaretVerticalBarAction`（先折叠选区再移动，然后 `finishBarAction`）。重复移动应复用它们，每次一步；不要新增 FFI，也不要读全文（architecture §3.1）。
- **底栏是 `LazyRow`**：每行 8 个按钮各占 `1/8` 宽度，正好铺满，没有滚动余量；但长按后手指滑出按钮区域必须停止重复（等价 `PressInteraction.Cancel`）。
- 本任务不新增依赖、不改 FFI、不新增用户可见字符串（点亮没有文案）。

## 范围

### 包含

1. **物理键 → 底栏按钮点亮**，只在按键被编辑器消费（返回 `true`）时点亮：

   | 物理输入 | 底栏按钮 |
   |---|---|
   | `TAB`（`InsertText("    ")`） | row1 Tab |
   | `← / → / ↑ / ↓`（含 `Shift+方向键`、按住重复） | row2 `← → ↑ ↓` |
   | `{ } [ ]`（`InsertText` 的文本匹配，含 `Shift+[` 等布局差异） | row2 `{` `}` `[` `]` |
   | `(` `)` 及其它与底栏无关的键 | 不点亮（Q-T33-2） |
   | 字母、数字、符号、Enter、退格、`HOME/END`、`Ctrl+S/Z/...` | 不点亮（本任务不做） |

2. **点亮时长**（Q-T33-3）：按住期间保持点亮；抬起后至少继续点亮 150 ms（复用 `ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS`），避免快速敲击看不到反馈。连续按下不同键时以**当前键**为准，不叠加两个按钮。
3. **状态清理**：按键抬起、`resetHardwareModifiers` 同类时机（编辑器失焦 / 窗口不可见 / 文档切换）后不得残留点亮；IME 组合输入中触发的键同样遵守。
4. **底栏方向键长按连续移动**（Q-T33-4、Q-T33-5）：按住 4 个方向键中的任意一个，超过起始延迟后按固定间隔重复“移动一格”；抬手立即停止。轻点仍是一次移动（行为与现在一致）。手指滑出按钮或手势被取消时停止。
5. **可测的纯逻辑**：点亮映射（命令 → 按钮 id）与长按节拍（起始延迟、间隔、抬手抑制）抽成不依赖 Android 的纯 Kotlin 类，配 JVM 单测（沿用 `ActionBarFeedback.kt` 的拆分方式）。
6. **按钮标识**（Q-T33-6）：如果采纳推荐方案，把 `ActionItem.id` 从字符串字面量改为 `enum class`，`testTag` 文本保持 `row1_*` / `row2_*` 不变，仪器测试不受影响。
7. **文档**：`CHANGELOG.md` 记录用户可见变化；任务单交接与验证记录。

### 不包含

- 实体鼠标（T-0030）、滚轮、右键菜单。
- `TAB` 的缩进语义、自动缩进、软/硬 Tab 设置（Q-T29-2 已定 4 空格；设置属 M2）。
- 其它物理键的点亮（字母、数字、`Enter`、退格、`HOME/END`、`Ctrl+*` 快捷键）；Ctrl / Shift 的点亮与开关语义（T-0028 / Q-T29-5）。
- 底栏新增 `(` `)` 按钮，或调整底栏布局、图标、文案、颜色值。
- 触感反馈、涟漪、点亮/长按参数的设置项、可配置的重复速度。
- 底栏 Undo / Redo / Save / Search / More 的长按行为（只做方向键，Q-T33-4）。
- 新增 FFI、依赖或 ADR（纯 UI 行为改动，不是架构决策）。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）
  - `EditorKeyCommand` → 按钮标识的映射：`InsertText(TAB_TEXT)` → Tab；`MoveHorizontal(-1/1)` / `MoveVertical(-1/1)`（`extend` 两种取值）→ 对应箭头；`InsertText("{")` / `"}"` / `"["` / `"]"` → 对应括号；字母、`"("`、`MoveHorizontal(5)`（未来批量移动）等 → `null`。
  - 点亮时长：`onKeyDown` 后处于点亮；`onKeyUp` 后 150 ms 内仍点亮、之后熄灭；连续按两个键时旧按钮立刻熄灭、只有当前键点亮（`MainViewModelTest`，用虚拟时间推进）。
  - 长按参数：`HoldRepeat.delayForStep(0)` = 400 ms、其后 60 ms，且可注入其它值（`ActionBarHoldRepeatTest`）。循环本身与指针事件绑定（Compose 的受限协程），由仪器测试覆盖。
  - `ActionItem.id` 枚举化后 `testTag` 文本与 `row1_*` / `row2_*` 一致（防止仪器测试定位失效）。
- **仪器测试**（Compose UI Test / `dispatchKeyEvent`）
  - 扩展 `EditorKeyboardInstrumentedTest`：`TAB`、方向键（含 `Shift+方向键`）、`[` `]` `{` `}` 各按一次 → `EditorView` 上报的 id 序列为该按钮 + `null`；不点亮的键（字母、数字、`Enter`、`Del`、`Ctrl+Z`、`HOME`、`Ctrl+[`）始终不上报。
  - 扩展 `BottomActionBarInstrumentedTest`：轻点 `→` 只移动一格（且 200 ms 后不再移动）；`performTouchInput { down(center) }` + 真实按住 + `up()`，断言持续移动、抬手后停止且不补一步。
- **手动验证（真机）**
  - 蓝牙/USB 键盘：按 Tab / 方向键 / `[` `]` `{` `}`，底栏对应按钮点亮，松开约 150 ms 后恢复；Ctrl/Shift 行为不变。
  - 快速连打两个不同键（如 `[` 后立刻 `→`）：只有后一个点亮，无残留。
  - 按住底栏 ← / → / ↑ / ↓：光标平滑连续移动，经过行尾/文档首尾正确停住；抬手即停；手指滑出按钮即停。
  - 10 MB 文件上按住底栏 ↑/↓：不卡顿、内存不增长（复用 T-0025 的夹具）。
  - TalkBack：方向键按钮仍可点按一次移动，`contentDescription` 与 `role` 不变。

## 待确认/已确认

- [x] **Q-T33-1 范围核对：本任务是否只补“点亮 + 底栏长按重复”？**
  - 是。Tab / 方向键 / 括号键的**输入**在 T-0029 已实现（见“现状核对”表），本任务不重复实现。

- [x] **Q-T33-2 括号键映射**
  - 物理 `[` `]`（含 `Shift` 得到 `{` `}`）点亮底栏 `[` `]` `{` `}` 四个按钮；`(` `)` 没有对应按钮，不点亮，也不新增按钮。

- [x] **Q-T33-3 点亮时长**
  - 按住期间长亮 + 抬手后至少 150 ms（复用 `ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS`，与 T-0032 的触摸反馈一致）。

- [x] **Q-T33-4 底栏长按参数与范围**
  - 只对 4 个方向键生效；按下后 **400 ms** 开始重复，之后每 **60 ms** 移动一步（≈16 步/秒，与物理方向键自动重复的观感接近）。

- [x] **Q-T33-5 长按后的抬手**
  - 一旦进入重复阶段，抬手**不再**追加一次移动（避免“松手多走一格”）。轻点（未到 400 ms）仍与现在一样在抬手时移动一次。

- [x] **Q-T33-6 实现形态**
  - `ActionItem.id` 改为 `enum class`（`testTag` 文本保持 `row1_*` / `row2_*`）；长按骨架用**单个** `pointerInput` 手势（`awaitFirstDown` → 起始延迟 → 循环 `delay` → 抬手/取消停止），并显式声明 `semantics { role = Role.Button; onClick { ... } }` 以保留 `performClick()` 与 TalkBack。不保留并行的 `clickable`，避免两套手势双触发。

## 验收标准

- [x] **H1 Tab 点亮**：物理 `TAB` 按下时底栏 Tab 显示 `SelectedAction` 色，抬起约 150 ms 后恢复；插入 4 个空格的既有行为不变。（自动断言上报 id 与 150 ms 消失；颜色观感待真机）
- [x] **H2 方向键点亮**：四个物理方向键（含 `Shift+方向键` 与按住重复）分别点亮对应箭头按钮；`Shift+方向键` 的选区扩展不受影响。
- [x] **H3 括号键点亮**：`[` `]` `{` `}` 按 Q-T33-2 点亮对应按钮；`(` `)` 与其它未定义键不点亮任何按钮。
- [x] **H4 不误点亮**：字母、数字、`Enter`、退格、`HOME/END`、`Ctrl+S/Z/C/V/X/A/Y` 不点亮；`Alt+Tab`、音量键仍交还系统。
- [x] **H5 无残留**：快速连打两个不同键只有后一个点亮；`ACTION_UP`、编辑器失焦、窗口不可见后点亮状态为空。（失焦/不可见走 `resetHardwareModifiers`，真机待确认）
- [x] **H6 底栏轻点不回归**：轻点每个底栏按钮仍只执行一次（Tab 插 4 空格、括号插入字符、撤销/重做/保存不变），且仍释放 Ctrl/Shift；`PressTint` 的 150 ms 高亮仍在。
- [x] **H7 底栏方向键长按连续移动**：按住 ← / → / ↑ / ↓ 在 400 ms 后按 60 ms 间隔连续移动，抬手立即停止且不追加一步；第一格移动前若有选区先折叠（沿用 `moveCaret*BarAction`）；到文档/行边界后不再产生越界变化（移动为 no-op）。（仪器用例已写，待真机跑）
- [x] **H8 长按边界**：手指滑出按钮或手势取消时停止重复；未到起始延迟就抬手只移动一次；禁用态按钮不点亮、不移动。（滑出/取消逻辑在 `awaitPressEnd`，无自动化用例，待真机）
- [x] **H9 性能与无全文读取**：长按重复只用到光标移动 FFI（计数 session 无 `text()`），10 MB 文件下按住上下键不出现可感知卡顿。（实现只调 `moveCaret*BarAction` → `moveCursor*`，无 `text()`/`viewport`；10 MB 真机待确认）
- [x] **H10 文档与 DoD**：`CHANGELOG.md` 更新；`conventions.md` §7 逐项通过并附实际命令与结果；真机手动项按 T-0029 / T-0032 先例记录“待人类确认”。

## 验证记录

实现完成后实际运行的命令（2026-11-30，分支 `feat/m1-t33-keyboard-bar-buttons`）：

| 命令 | 结果 |
|---|---|
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:testDebugUnitTest --offline` | 通过（223 个；新增 `EditorBarHighlightTest` 6 个、`ActionBarHoldRepeatTest` 3 个、`MainViewModelTest` +2 个） |
| `./gradlew :app:compileDebugAndroidTestKotlin --offline` | 通过（新增 2 个键盘点亮用例、1 个轻点用例、1 个按住用例已编译） |
| `./gradlew :app:assembleDebug --offline` | 通过 |
| `./gradlew :app:connectedDebugAndroidTest` | **未运行**：`adb devices` 为空 |

实现要点：

- `state/ActionBarItemId.kt`：16 个按钮的枚举 + 稳定 `testTag`；`ActionItem.id` 随之枚举化。
- `state/ActionBarTiming.kt`：`ACTION_BAR_TINT_MILLIS = 150`，`ui/ActionBarFeedback.kt` 改为引用它（单一来源）。
- `editor/EditorKeyCommands.kt`：`barItemFor(command)` / `barItemForKeyCode(keyCode)` 映射；`EditorView` 新增 `onHardwareActionChanged`，按下上报、抬起/失焦/卸载清零。
- `state/MainViewModel.hardwareAction`：新键立即替换旧键；抬手后 150 ms 再熄灭（`viewModelScope` + `delay`）。
- `ui/ActionBarButton`：按 Q-T33-6 改为单个 `pointerInput` 手势（`awaitFirstDown` → `withTimeoutOrNull` 等待 → 重复 → 抬手/取消停止），自己发 `PressInteraction` 以保持 T-0032 的高亮，`semantics { role; onClick }` 保留 TalkBack 与 `performClick()`；Q-T33-5 由 `HoldOutcome.stepped` 实现。
- `ui/ActionBarHoldRepeat.kt`：`PressEnd` / `HoldOutcome` / `HoldRepeat.delayForStep`（400 ms / 60 ms 参数集中于此）。

新增/修改的自动化测试：

- `app/src/test/.../editor/EditorBarHighlightTest.kt`：Tab / 括号 / 箭头 / `Shift+方向键` 映射，未映射键为 `null`，`testTag` 与旧的 `row*_*` 一致。
- `app/src/test/.../ui/ActionBarHoldRepeatTest.kt`：Q-T33-4 参数与 `delayForStep` 序列、可注入自定义时长。
- `app/src/test/.../state/MainViewModelTest.kt`：新键替换待熄灭的旧键、抬手后 150 ms 熄灭（虚拟时间）。
- `app/src/androidTest/.../EditorKeyboardInstrumentedTest.kt`：映射键上报 id + 释放上报 `null`；未映射键不上报。
- `app/src/androidTest/.../BottomActionBarInstrumentedTest.kt`：`→` 轻点只走一格；按住后连续移动、抬手停止（真实等待 400 ms）。

仍需人类在真机上完成：`./gradlew :app:connectedDebugAndroidTest` 全量；H1–H3 的颜色观感、H5 的失焦/切后台、H7/H8 的滑出取消与边界停住、H9 的 10 MB 文件观感。

## 计划

1. 先补 JVM 失败测试：命令 → 按钮 id 映射、点亮时长、长按节拍（新纯逻辑类）。
2. `state/` 新增物理按键激活状态（类似 `HardwareModifiersState`，但只有一个 id + 计时），`MainViewModel` 提供 `onHardwareActionChanged` 与计时清零。
3. `EditorView.handleHardwareKey` 在命令执行成功时上报按钮 id，`onKeyUp` 上报释放；`resetHardwareModifiers` 同类时机一并清零。
4. `ActionItem.id` 枚举化（`testTag` 文本不变），`MainScreen` 把物理激活并入现有着色；底栏方向键换成单手势 `pointerInput` + 纯节拍逻辑，保留 `semantics.onClick`。
5. 扩展仪器测试（`EditorKeyboardInstrumentedTest`、`BottomActionBarInstrumentedTest`），跑 `./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug --offline`。
6. 真机手动验证 H1–H9，更新 `CHANGELOG.md`、任务单交接与验证记录。

## 阻塞

- 无

## 交接记录

- 日期：2026-11-30 12:36
- 分支与提交：任务单在 `docs/t33-keyboard-bar-buttons`（仅文档，未实现）
- 已完成：现状核对（Tab / 方向键 / 括号键输入已由 T-0029 完成）、缺口分析、范围与验收标准草案
- 未完成：全部实现与验证
- 测试结果：不适用（未改动代码）
- 下一步建议：切 `feat/m1-t33-keyboard-bar-buttons` 领取。

- 2026-11-30 13:00 领取：人类确认 Q-T33-1..Q-T33-6（均按推荐方案），从 `docs/t33-keyboard-bar-buttons` 切 `feat/m1-t33-keyboard-bar-buttons`。
- 2026-11-30 实现完成，转 Review（实现提交 `d992acc`）：
  - 键盘点亮：`ActionBarItemId` 枚举、`EditorKeyCommands.barItemFor` / `barItemForKeyCode`、`EditorView.onHardwareActionChanged`（按下上报、抬起/失焦/卸载清零）、`MainViewModel.hardwareAction`（抬手后 150 ms 熄灭，新键立即替换旧键）。
  - 底栏长按：`ActionBarButton` 改为单 `pointerInput` 手势 + 自绘 `PressInteraction`（保留 T-0032 高亮）+ `semantics`（`role` / `onClick` / 禁用态），`HoldRepeat.delayForStep` 提供 400 ms / 60 ms；Q-T33-5 由 `HoldOutcome.stepped` 实现。
  - 验证：见“验证记录”；`connectedDebugAndroidTest` 未跑（无设备）。
- 已知限制：两键同时按住且都映射到底栏时只点亮后按下的那个（单 id 状态）；`(` `)` 不点亮（Q-T33-2）。
- 下一步建议：真机跑 `./gradlew :app:connectedDebugAndroidTest` 并手动检查 H1–H9，重点看长按的滑出取消与 TalkBack 单击。
