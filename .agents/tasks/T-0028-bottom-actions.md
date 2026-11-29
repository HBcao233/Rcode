# 任务：底部快捷按钮（修饰键状态、Save 脏点）

- **ID**：T-0028
- **里程碑**：M1
- **类型**：feat
- **状态**：Review（代码与 JVM 检查完成；真机仪器测试与手动验证待人类）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`feat/m1-t28-bottom-actions`（基于 `docs/t28-bottom-actions` = `main` + 任务单两提交）
- **依赖**：T-0013（保存流程）、T-0031（选区与 `updateSelection`）；不依赖 T-0029 / T-0030
- **涉及模块**：ui（`MainScreen.kt`、`ui/theme/`）、state（`MainViewModel`）、editor（`EditorView` 修饰键与点击选区）、res/strings
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

底部两行快捷栏（`BottomActionBar`）已经有 8 + 8 个按钮，但只有 Save 接了线：`provideRow1Items(onSave = viewModel::saveDocument)`，其余 `onClick = {}`；CTRL / SHFT 只是固定文字，没有激活状态，也没有任何语义；Save 没有脏标记（脏状态目前只体现为标题里的 `* ` 前缀）；Search 与 MoreHoriz 尚未接线。

本任务把这些按钮变成“有状态、可验证”的控件，为 T-0029（实体键盘快捷键）和 T-0030（鼠标）打好状态基础，同时为 M1 补齐移动端最常用的保存入口提示。

目标相关：G1（原生交互）、G5（可被 agent 独立完成并可验证的小任务）。

## 现状与约束（实现前必读）

- **状态单向流动**：`MainScreen` 通过 `collectAsStateWithLifecycle()` 收集 `state` / `documentState` / `saveRequest` / `saveOutcome` / `dirty`；底部栏只接收不可变状态与回调，不直接读 `EditorSessionApi`（`kotlin-compose-ui` skill）。
- **现有按钮清单**：row1 = `CTRL`、Tab、`SHFT`、Undo、Redo、Search、Save、MoreHoriz；row2 = ←、→、↑、↓、`{`、`}`、`[`、`]`。id 为 `row1_0..7` / `row2_0..7`，每行 8 个，`fillParentMaxWidth(1f / 8f)`、高 36 dp。
- **保存已有链路**：`viewModel.saveDocument()` 已处理未命名文档走 SAF 另存为、只读文档、`isSaving` 抑制重复保存、失败提示（T-0013）。脏状态来自 `MainViewModel.dirty`（`session.version() != lastSavedVersion`）。本任务不改保存语义，只加状态与视觉。
- **选区/光标权威在 Rust**（T-0016/T-0031）：Shift+点击的选区必须通过 `EditorView` → `session.setSelection(anchor, tap)` 完成，Kotlin 不自行改文本；选区变化后走既有 `notifySelectionChanged()`（内部调用 `InputConnection.updateSelection`），不得另写一套。
- **`EditorView` 已具备**：`refreshViewport()`（public，供外部在 undo/redo 后刷新）、`session.setSelection`/`moveCursor`、`ACTION_DOWN` 的手柄/滚动条优先级、`onSaveRequested` 回调。修饰键的“输入即取消”需要新的入口（见 Q-T28-7）。
- **文案**：面向用户的字符串必须在 `strings.xml`（`values/` 英文 + `values-zh-rCN/` 中文）；现有底部栏的 `"Tab"`/`"Search"`/`"More"` 等 contentDescription 是硬编码，本任务涉及的按钮一并迁移。
- **颜色**：选中/按下色取 `ui/theme/ActionBarColors.kt` 的固定亮蓝色 `#1E88E5`（用户反馈主题 `primary` 偏暗，2026-11-29 覆盖原“取 `MaterialTheme.colorScheme.primary`”的决定；禁用色与未选中色仍来自主题）。当前 `MaterialTheme {}` 只有默认浅色方案（深色主题/动态色属 M2），脏点取固定的暖色。
- **Ctrl 的真正功能不在本任务**：`Ctrl+S` / `Ctrl+Z` 等由 T-0029 实现，本任务只做激活/取消的视觉与状态。

## 范围

### 包含

1. **按钮选中态**：点击后按钮的图标/文字颜色变为亮蓝色 `#1E88E5`（见 `ActionBarColors.selected`）；Ctrl、Shift 都是切换（toggle）语义，再次点击恢复默认色。**所有按钮**按下期间都变同款亮蓝色，松开恢复，并且去掉默认的点击背景（涟漪）效果（2026-11-29 用户反馈）。
2. Undo/Redo（session 已有 `canUndo`/`canRedo`），并加禁用态
3. Tab：目前固定输入 4 个空格，而不是 \t。M2 添加设置
4. 方向键：移动光标，若有选区则先取消选区再移动光标
5. 括号`{ } [ ]`：在当前光标处输入对应括号，若有选区则替换选区文本为对应括号
6. **Ctrl 修饰键**：
   - 点一次进入激活态（primary）。
   - 再点一次、点击任意其它底部栏按钮、或编辑器收到键盘/IME 输入时，自动取消激活。
   - 不实现任何组合键功能（留给 T-0029）。
7. **Shift 修饰键**：
   - 点一次进入激活态（等价于实体键盘按住 Shift），再点一次取消。
   - 激活期间点击编辑区：选中“当前光标 → 点击位置”的文本（方向任意、可跨行），显示高亮与两端手柄，并同步 `updateSelection`。
   - 激活期间可继续点击，按 Q-T28-3 的锚点规则继续扩展/收缩选区。
8. **Save 脏点**：
   - `dirty == true` 时在 Save 图标右上角显示一个小圆点，颜色为偏暖的金黄/橘黄（具体值见 Q-T28-5）。
   - 保存成功后自动消失；不改变按钮本身的点击区域与高度。
   - 点击 Save 仍走 `viewModel.saveDocument()`（未命名文档走 SAF 另存为）。
   - title 顺便统一为同款圆点，删除 R.strings.editor_title_modified_prefix
9. **Search / MoreHoriz**：与其他按钮一样按下变亮蓝色、松开恢复；不打开搜索面板、不弹菜单（M2）。
10. **enable 状态**：
   - Save：保存进行中（`saveRequest is SaveRequest.Saving`）禁用；按 Q-T28-6 决定非脏时是否禁用。
   - Undo/Redo：用 `session.canUndo()` / `canRedo()` 控制禁用态，并在执行后 `EditorView.refreshViewport()`。
   - 禁用态使用主题的禁用颜色（如 `onSurface` 38% 透明度），且不可点击。
11. **文案与无障碍**：本任务涉及的按钮文案、contentDescription 进 `strings.xml`（英文 + 简体中文），触控目标不小于现状。

### 不包含

- Ctrl+S / Ctrl+Z / Ctrl+Shift+Z / Ctrl+Y 等实际快捷键行为（T-0029）。
- 鼠标左键/右键/滚轮（T-0030）。
- Search 的查找面板、MoreHoriz 的菜单内容（M2）。
- 顶部工具栏（`Menu`/`Edit`/`MoreMenuButton`）的改动。
- 底部栏改版：换图标、增删按钮、改成可配置、横屏布局。
- 深色主题 / 动态取色；深色接入时再校准脏点与禁用色。
- 软键盘（IME）自身的按键、组合输入逻辑。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）
  - 把 Ctrl/Shift/Search/More 的状态机抽成不依赖 Android 的纯类（例如 `ActionBarState` 或 `EditorModifierState`），覆盖：激活、再次点击取消、点击其它按钮取消、输入取消、禁用时不响应。
  - `MainViewModelTest`：若新增 `canUndo` / `canRedo` / 按钮状态流，覆盖编辑、撤销、保存后的取值；`dirty` 与脏点的派生关系。
  - 若 Shift+点击的锚点/范围换算能抽成纯函数（复用 `EditorHitTest` / `EditorSelectionGeometry`），补单测。
- **仪器测试**（`./gradlew :app:connectedDebugAndroidTest`）
  - Shift 激活 → 点击编辑区 → `session.selection()` 等于“原光标..点击位置”，且 `updateSelection` 报告同一范围。
  - Shift 反向点击、跨行点击、连续两次点击的范围符合 Q-T28-3。
  - Ctrl 激活后经 `commitText` 输入一个字符 → Ctrl 退出激活。
  - Enable：保存中 Save 不可点；非脏时 Save（按 Q-T28-6）不可点。
  - Compose 测试用 `testTag` 定位按钮，避免依赖文案。
- **手动验证（真机）**
  - 逐项点按：Ctrl、Shift、Search、More、Save，确认颜色与开关行为。
  - 中英文输入法下各输入一次，确认 Ctrl 自动取消、键盘不因点按修饰键而收起。
  - 编辑 → 脏点出现 → 保存 → 消失；保存失败（只读/取消 SAF）后仍为脏。
  - 旋转/切后台后按钮状态按 Q 的结论重置，不出现“Ctrl 卡死”。
- **基准**：不做正式基准；确认点按修饰键不触发 `viewport` 调用、`dirty` 变化不导致编辑器重新布局（可在仪器测试里用计数 session 断言）。

## 待确认

- [x] **Q-T28-1 Ctrl 与 Shift 能否同时激活**
  - 独立 toggle，可同时激活（为 T-0029 的 Ctrl+Shift 组合留路）。
- [x] **Q-T28-2 Shift 选区后是否自动取消激活**
  - 保持激活，直到再次点 Shift 或点其它底部按钮（符合“相当于按住”）。
- [x] **Q-T28-3 Shift 选区的锚点**
  - 激活 Shift 时记下当时的光标位置作为锚点，激活期间的每次点击都从该锚点扩展/收缩（实体键盘语义）。
- [x] **Q-T28-4 Search / MoreHoriz 的开关态**
  - 仅按下时高亮，松开恢复（纯视觉反馈），M2 接真实功能时再改为“按下即开面板”。2026-11-29 用户反馈后扩展到**所有**底栏按钮：按下即亮蓝、松开恢复，并去掉涟漪背景。
- [x] **Q-T28-5 脏点颜色与几何**
  - `#FFB300`（Amber 600，暖金黄），直径 6 dp 圆点，画在图标右上角**外侧**（水平、垂直各偏移 3 dp，与图标不重叠）；标题的同款圆点在文件名**前面**；不使用动画。（2026-11-29 按用户反馈修正：原“内侧 1 dp、标题在名字后”改为当前几何）
- [x] **Q-T28-6 Save 在非脏状态的行为**
  - 非脏状态保持可点，点击后走一次保存；只在只读模式时禁用按钮。
- [x] **Q-T28-7 “编辑器输入取消 Ctrl”的感知方式**
  - 由 `EditorView` 在 `commitText` / `setComposingText` / 实体按键处理里回调 `onEditorInteraction()`，`MainScreen` 收到后清除 Ctrl；Shift 不受文本输入影响。
- [x] **Q-T28-8 “updateSelection + enable 状态”的确切含义**
  - 指“Shift+点击改变选区后要调用 `updateSelection`；底部按钮要有正确的 enable 状态”，即本任务单的 S2 与 V2/E1，不新增别的解释。

## 验收标准

- [ ] **C1 Ctrl 视觉开关**：点击 Ctrl → 文字/图标变 `primary`；再点一次恢复默认色。
- [ ] **C2 Ctrl 自动取消**：Ctrl 激活时点击任意其它底部栏按钮、或在编辑器里输入（IME 提交/组合、实体键）→ Ctrl 恢复默认色且状态为未激活。
- [ ] **S1 Shift 开关**：点击 Shift → 变 `primary`；再点一次恢复；激活期间保持。
- [ ] **S2 Shift+点击正向选区**：光标在 A，Shift 激活后点击 B（B 在 A 之后、同一行）→ 光标/选区等于 Rust 返回的 A..B，高亮与两端手柄出现，`updateSelection` 的 start/end 与之一致。
- [ ] **S3 Shift+点击反向与跨行**：B 在 A 之前或在不同行 → 选区仍为 A..B（归一化），可继续点击扩展/收缩；行为符合 Q-T28-3 的锚点结论。
- [ ] **B1 底部按钮反馈**：Ctrl、Shift 激活时保持亮蓝色 `#1E88E5`（`ActionBarColors.selected`）；**所有**按钮按下期间也变亮蓝色，松开恢复；不再有默认的点击背景（涟漪）。
- [ ] **B2 Search / More 无副作用**：点击只改变颜色，不打开面板/菜单、不改变文档、不收键盘。
- [ ] **V1 Save 脏点**：编辑（`dirty == true`）后 Save 图标右上角出现暖色圆点；保存成功后消失；按钮尺寸/点击区域不变。
- [ ] **V2 Save 接线与禁用**：点击 Save 走 `saveDocument()`；未命名文档弹 SAF 另存为；`saveRequest is Saving` 时不可点击；保存失败后仍为脏且圆点仍在；非脏行为符合 Q-T28-6。
- [ ] **E1 Undo/Redo**：`canUndo()` / `canRedo()` 为 false 时禁用且不可点；执行后视图立即刷新、版本与脏状态正确。
- [ ] **X1 文案与无障碍**：本任务涉及的按钮文案、contentDescription 全部来自 `strings.xml`（英文 + 中文），触控目标不小于 36 dp 高、1/8 宽；TalkBack 能读到正确名称与禁用状态。
- [ ] **R 回归**：T-0013 保存/另存为、T-0015 点击定位/拖动/fling/滚动条、T-0031 长按选词/手柄拖动/浮动菜单、`Ctrl+S` 与撤销/重做均不受影响；点按修饰键不收起软键盘、不改变光标。
- [ ] **P 性能**：点按修饰键与脏点变化不触发 `viewport` / FFI 调用（计数 session 断言），`onDraw` 无新增分配。
- [ ] **D 文档与 DoD**：`architecture.md` 若新增状态归属（如 `ActionBarState` 的持有者）则同步更新；`CHANGELOG.md` 记录用户可见变化；`conventions.md` §7 逐项通过并提供实际命令结果与真机截图。

## 验证记录

实现完成后的实际命令（2026-11-29，分支 `feat/m1-t28-bottom-actions`）：

| 命令 | 结果 |
|---|---|
| `./gradlew :app:testDebugUnitTest --offline` | 通过（新增 `ActionBarStateTest` 8 个用例；`MainViewModelTest` 新增 5 个用例） |
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:assembleDebug --offline` | 通过 |
| `./gradlew :app:compileDebugAndroidTestKotlin --offline` | 通过（新增仪器测试已编译） |
| `./gradlew :app:connectedDebugAndroidTest` | **未运行**：本环境 `adb devices` 为空 |

新增/修改的自动化测试：

- `app/src/test/kotlin/com/hbcao/rcode/state/ActionBarStateTest.kt`：Ctrl/Shift 独立切换、其它按钮释放两者、编辑器输入只释放 Ctrl、不可变语义。
- `MainViewModelTest`：状态流发布、按钮取消、输入取消、`canUndo`/`canRedo` 随版本回调变化、打开清空历史。
- `EditorSelectionInstrumentedTest`：Shift 正/反向、同一锚点连续点击、跨行、关闭 Shift 后点击收缩选区；`commitText` / `setComposingText` / 实体键触发 `onEditorInteraction`。
- `BottomActionBarInstrumentedTest`：按钮 `testTag` 定位；Ctrl/Shift 状态；Undo/Redo 禁用态；脏点出现与保存后消失；只读文档 Save 禁用；Tab 插入 4 空格；修饰键点击不产生 `viewport`/`cursor` 调用（计数 session）。

仍需人类在真机上完成：S2 的 `updateSelection` 实机核对、C1/B1/V1 的颜色与脏点视觉、X1 的 TalkBack 朗读、R 的回归与“不收起键盘”、P 的 `onDraw` 分配检查，以及 `connectedDebugAndroidTest` 全量通过。

## 计划

1. 纯逻辑（先写失败测试）：`state/ActionBarState.kt` 放 Ctrl / Shift 的切换与取消规则（其它按钮按下清两个修饰键，编辑器输入只清 Ctrl），配套 `ActionBarStateTest`。
2. `MainViewModel`：新增 `actionBarState` / `editHistoryState`（`canUndo`/`canRedo`）状态流、`toggleCtrl` / `toggleShift` / `onActionBarButtonPressed` / `onEditorInteraction`，版本变化与打开后重算历史；补 `MainViewModelTest`。
3. `EditorView`：Shift 锚点与点击选区（`setShiftSelecting` + `moveCaretTo` 分支）、底栏动作 `undo` / `redo` / 移动光标 / 插入文本、输入回调 `onEditorInteraction`（Q-T28-7）；补仪器测试钩子。
4. `MainScreen`：`ActionItem` 带启用态 / 选中态 / 按下态 / 脏点；按钮取 `primary`、禁用色与 `testTag`；标题改同款圆点；Save 禁用规则（V2）。
5. 字符串：中英 `strings.xml` 新增底栏名称与 contentDescription，删除 `editor_title_modified_prefix`。
6. 测试与验证：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug`；仪器测试（S2/S3/C2/E1/V1/V2）在设备可用时运行，否则记录为待真机。
7. 文档：任务单交接、`CHANGELOG.md`、`architecture.md` §3.1 状态归属。

## 阻塞

- 无

## 交接记录

- 日期：2026-11-29
- 分支与提交：`feat/m1-t28-bottom-actions`，基于 `docs/t28-bottom-actions`（= `main` + 任务单两提交）；实现提交另见 `git log`
- 已完成：计划 1–7。核心实现：
  - `state/ActionBarState.kt` + `state/EditHistoryState.kt`（纯不可变状态）；
  - `MainViewModel` 新增 `actionBarState` / `editHistoryState` 与 4 个事件方法，版本变化与打开后重算历史；
  - `EditorView` 新增 `setShiftSelecting`、底栏动作 `undoBarAction` / `redoBarAction` / `moveCaret*BarAction` / `insertTextBarAction`、`onEditorInteraction` 回调（Q-T28-7），Shift 锚点取缓存 viewport 快照（P）；
  - `MainScreen` 重建 `ActionItem` 渲染：`primary` 选中色、38% 禁用色、Search/More 按下态、Save 脏点与标题脏点、`testTag`、中英字符串；
  - `ui/theme/ActionBarColors.kt` 提供 `primary`/禁用色/#FFB300；
  - `CHANGELOG.md`、`architecture.md` §3.1 已更新。
- 未完成：真机仪器测试与手动验证（无设备）。
- 测试结果：见“验证记录”，JVM 单测/ktlint/assembleDebug/androidTest 编译全部通过。
- 下一步建议：人类在真机执行 `./gradlew :app:connectedDebugAndroidTest`，逐项勾选验收标准；若颜色/脏点/键盘行为不符再回退到 In Progress。
- 2026-11-29 用户反馈修正：Save 脏点改到图标右上角外侧（不与图标重叠）；标题脏点改到文件名前面。`connectedDebugAndroidTest` 仍需真机。
- 2026-11-29 用户反馈：主题 `primary` 偏暗，底栏选中色改为 `ui/theme/ActionBarColors.kt` 中的亮蓝色 `#1E88E5`；编辑器光标/选区仍用主题 primary，如要统一需在 M2 主题任务里改 `colorScheme`。
- 2026-11-29 用户反馈：所有 `ActionItem` 按下都变 `SelectedAction` 蓝色，并去掉默认点击背景；实现改为 `Box` + `Modifier.clickable(indication = null)`，`momentary` 字段删除。
