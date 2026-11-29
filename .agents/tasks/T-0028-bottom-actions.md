# 任务：底部快捷按钮（修饰键状态、Save 脏点）

- **ID**：T-0028
- **里程碑**：M1
- **类型**：feat
- **状态**：待确认（任务单初稿；确认下方 Q-T28-1..Q-T28-9 后改为 Ready）
- **负责人**：未领取
- **分支**：起草 `docs/t28-bottom-actions`；实现建议从 `main` 切 `feat/m1-t28-bottom-actions`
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
- **`EditorView` 已具备**：`refreshViewport()`（public，供外部在 undo/redo 后刷新）、`session.setSelection`/`moveCursor`、`ACTION_DOWN` 的手柄/滚动条优先级、`onSaveRequested` 回调。修饰键的“输入即取消”需要新的入口（见 Q-T28-8）。
- **文案**：面向用户的字符串必须在 `strings.xml`（`values/` 英文 + `values-zh-rCN/` 中文）；现有底部栏的 `"Tab"`/`"Search"`/`"More"` 等 contentDescription 是硬编码，本任务涉及的按钮一并迁移。
- **颜色**：从主题取 `MaterialTheme.colorScheme.primary`；当前 `MaterialTheme {}` 只有默认浅色方案（深色主题/动态色属 M2），脏点先取一个固定的暖色。
- **Ctrl 的真正功能不在本任务**：`Ctrl+S` / `Ctrl+Z` 等由 T-0029 实现，本任务只做激活/取消的视觉与状态。

## 范围

### 包含

1. **按钮选中态**：点击后按钮的图标/文字颜色变为 `colorScheme.primary`；Ctrl、Shift、Search、MoreHoriz 都是切换（toggle）语义，再次点击恢复默认色。
2. **Ctrl 修饰键**：
   - 点一次进入激活态（primary）。
   - 再点一次、点击任意其它底部栏按钮、或编辑器收到键盘/IME 输入时，自动取消激活。
   - 不实现任何组合键功能（留给 T-0029）。
3. **Shift 修饰键**：
   - 点一次进入激活态（等价于实体键盘按住 Shift），再点一次取消。
   - 激活期间点击编辑区：选中“当前光标 → 点击位置”的文本（方向任意、可跨行），显示高亮与两端手柄，并同步 `updateSelection`。
   - 激活期间可继续点击，按 Q-T28-4 的锚点规则继续扩展/收缩选区。
4. **Save 脏点**：
   - `dirty == true` 时在 Save 图标右上角显示一个小圆点，颜色为偏暖的金黄/橘黄（具体值见 Q-T28-6）。
   - 保存成功后自动消失；不改变按钮本身的点击区域与高度。
   - 点击 Save 仍走 `viewModel.saveDocument()`（未命名文档走 SAF 另存为）。
5. **Search / MoreHoriz**：只做点击变 primary 的开关态；不打开搜索面板、不弹菜单（M2）。
6. **enable 状态**：
   - Save：保存进行中（`saveRequest is SaveRequest.Saving`）禁用；按 Q-T28-7 决定非脏时是否禁用。
   - 若按 Q-T28-1 接入 Undo/Redo：用 `session.canUndo()` / `canRedo()` 控制禁用态，并在执行后 `EditorView.refreshViewport()`。
   - 禁用态使用主题的禁用颜色（如 `onSurface` 38% 透明度），且不可点击。
7. **文案与无障碍**：本任务涉及的按钮文案、contentDescription 进 `strings.xml`（英文 + 简体中文），触控目标不小于现状。

### 不包含

- Ctrl+S / Ctrl+Z / Ctrl+Shift+Z / Ctrl+Y 等实际快捷键行为（T-0029）。
- 鼠标左键/右键/滚轮（T-0030）。
- Search 的查找面板、MoreHoriz 的菜单内容（M2）。
- 顶部工具栏（`Menu`/`Edit`/`MoreMenuButton`）与标题脏标记的改动。
- 底部栏改版：换图标、增删按钮、改成可配置、横屏布局。
- 深色主题 / 动态取色；深色接入时再校准脏点与禁用色。
- 软键盘（IME）自身的按键、组合输入逻辑。
- Tab / 方向键 / `{ } [ ]` 的真实编辑功能（按 Q-T28-1 决定是否顺带接线，默认不做）。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）
  - 把 Ctrl/Shift/Search/More 的状态机抽成不依赖 Android 的纯类（例如 `ActionBarState` 或 `EditorModifierState`），覆盖：激活、再次点击取消、点击其它按钮取消、输入取消、禁用时不响应。
  - `MainViewModelTest`：若新增 `canUndo` / `canRedo` / 按钮状态流，覆盖编辑、撤销、保存后的取值；`dirty` 与脏点的派生关系。
  - 若 Shift+点击的锚点/范围换算能抽成纯函数（复用 `EditorHitTest` / `EditorSelectionGeometry`），补单测。
- **仪器测试**（`./gradlew :app:connectedDebugAndroidTest`）
  - Shift 激活 → 点击编辑区 → `session.selection()` 等于“原光标..点击位置”，且 `updateSelection` 报告同一范围。
  - Shift 反向点击、跨行点击、连续两次点击的范围符合 Q-T28-4。
  - Ctrl 激活后经 `commitText` 输入一个字符 → Ctrl 退出激活。
  - Enable：保存中 Save 不可点；非脏时 Save（按 Q-T28-7）不可点。
  - Compose 测试用 `testTag` 定位按钮，避免依赖文案。
- **手动验证（真机）**
  - 逐项点按：Ctrl、Shift、Search、More、Save，确认颜色与开关行为。
  - 中英文输入法下各输入一次，确认 Ctrl 自动取消、键盘不因点按修饰键而收起。
  - 编辑 → 脏点出现 → 保存 → 消失；保存失败（只读/取消 SAF）后仍为脏。
  - 旋转/切后台后按钮状态按 Q 的结论重置，不出现“Ctrl 卡死”。
- **基准**：不做正式基准；确认点按修饰键不触发 `viewport` 调用、`dirty` 变化不导致编辑器重新布局（可在仪器测试里用计数 session 断言）。

## 待确认

- [ ] **Q-T28-1 其余按钮是否本任务接线**（Tab、Undo、Redo、方向键、`{ } [ ]`）
  - 推荐：只顺带接 Undo/Redo（session 已有 `canUndo`/`canRedo`，成本低、用户价值高），并加禁用态；Tab / 方向键 / 括号保持“只变色”，功能留给 T-0029/T-0030。
  - 备选：严格按 backlog 只接 Ctrl / Shift / Save / Search / More，其余按钮本轮不动（也不变色）。
- [ ] **Q-T28-2 Ctrl 与 Shift 能否同时激活**
  - 推荐：独立 toggle，可同时激活（为 T-0029 的 Ctrl+Shift 组合留路）。
  - 备选：互斥，激活一个自动取消另一个。
- [ ] **Q-T28-3 Shift 选区后是否自动取消激活**
  - 推荐：保持激活，直到再次点 Shift 或点其它底部按钮（符合“相当于按住”）。
  - 备选：一次点击完成选区后立即取消。
- [ ] **Q-T28-4 Shift 选区的锚点**
  - 推荐：激活 Shift 时记下当时的光标位置作为锚点，激活期间的每次点击都从该锚点扩展/收缩（实体键盘语义）。
  - 备选：每次点击都以“点击前一刻的光标”为锚点（连续点击会不断换锚点）。
- [ ] **Q-T28-5 Search / MoreHoriz 的开关态**
  - 推荐：与 Ctrl/Shift 一致，点一次常亮（primary），再点恢复；M2 接真实功能时再改为“按下即开面板”。
  - 备选：仅按下时高亮，松开恢复（纯视觉反馈）。
- [ ] **Q-T28-6 脏点颜色与几何**
  - 推荐：`#FFB300`（Amber 600，暖金黄），直径 6 dp 圆点，贴在图标右上角内侧 1 dp；不使用动画。
  - 备选：`#FF9800`（Orange 500）或取主题 `tertiary`。
- [ ] **Q-T28-7 Save 在非脏状态的行为**
  - 推荐：禁用（视觉与语义一致：没有可保存的改动）。
  - 备选：保持可点，点击后走一次空保存或什么都不做。
- [ ] **Q-T28-8 “编辑器输入取消 Ctrl”的感知方式**
  - 推荐：由 `EditorView` 在 `commitText` / `setComposingText` / 实体按键处理里回调 `onEditorInteraction()`，`MainScreen` 收到后清除 Ctrl；Shift 不受文本输入影响。
  - 备选：把 Ctrl 状态直接放进 `EditorView`（`setCtrlActive`），由 View 自己清除并通过回调同步回 Compose。
- [ ] **Q-T28-9 “updateSelection + enable 状态”的确切含义**
  - 推荐：指“Shift+点击改变选区后要调用 `updateSelection`；底部按钮要有正确的 enable 状态”，即本任务单的 S2 与 V2/E1，不新增别的解释。
  - 备选：另指选区非空时某些按钮要换图标/启用（例如出现 Copy/Cut），需要在实现前补充说明（当前不在范围内）。

## 验收标准

- [ ] **C1 Ctrl 视觉开关**：点击 Ctrl → 文字/图标变 `primary`；再点一次恢复默认色。
- [ ] **C2 Ctrl 自动取消**：Ctrl 激活时点击任意其它底部栏按钮、或在编辑器里输入（IME 提交/组合、实体键）→ Ctrl 恢复默认色且状态为未激活。
- [ ] **S1 Shift 开关**：点击 Shift → 变 `primary`；再点一次恢复；激活期间保持。
- [ ] **S2 Shift+点击正向选区**：光标在 A，Shift 激活后点击 B（B 在 A 之后、同一行）→ 光标/选区等于 Rust 返回的 A..B，高亮与两端手柄出现，`updateSelection` 的 start/end 与之一致。
- [ ] **S3 Shift+点击反向与跨行**：B 在 A 之前或在不同行 → 选区仍为 A..B（归一化），可继续点击扩展/收缩；行为符合 Q-T28-4 的锚点结论。
- [ ] **B1 四个切换按钮**：Ctrl、Shift、Search、MoreHoriz 的选中色均为主题 `primary`，未选中时与其它按钮一致。
- [ ] **B2 Search / More 无副作用**：点击只改变颜色，不打开面板/菜单、不改变文档、不收键盘。
- [ ] **V1 Save 脏点**：编辑（`dirty == true`）后 Save 图标右上角出现暖色圆点；保存成功后消失；按钮尺寸/点击区域不变。
- [ ] **V2 Save 接线与禁用**：点击 Save 走 `saveDocument()`；未命名文档弹 SAF 另存为；`saveRequest is Saving` 时不可点击；保存失败后仍为脏且圆点仍在；非脏行为符合 Q-T28-7。
- [ ] **E1 Undo/Redo（若 Q-T28-1 选择接线）**：`canUndo()` / `canRedo()` 为 false 时禁用且不可点；执行后视图立即刷新、版本与脏状态正确。
- [ ] **X1 文案与无障碍**：本任务涉及的按钮文案、contentDescription 全部来自 `strings.xml`（英文 + 中文），触控目标不小于 36 dp 高、1/8 宽；TalkBack 能读到正确名称与禁用状态。
- [ ] **R 回归**：T-0013 保存/另存为、T-0015 点击定位/拖动/fling/滚动条、T-0031 长按选词/手柄拖动/浮动菜单、`Ctrl+S` 与撤销/重做均不受影响；点按修饰键不收起软键盘、不改变光标。
- [ ] **P 性能**：点按修饰键与脏点变化不触发 `viewport` / FFI 调用（计数 session 断言），`onDraw` 无新增分配。
- [ ] **D 文档与 DoD**：`architecture.md` 若新增状态归属（如 `ActionBarState` 的持有者）则同步更新；`CHANGELOG.md` 记录用户可见变化；`conventions.md` §7 逐项通过并提供实际命令结果与真机截图。

## 计划

（实现 agent 领取后填写，3–7 步；下面为建议顺序。）

1. 纯逻辑：抽 `ActionBarState` / `EditorModifierState`（Ctrl、Shift、Search、More 的激活与取消规则）+ JVM 测试先行。
2. `MainViewModel`：按 Q-T28-1 暴露 `canUndo` / `canRedo`（若接线）与所需状态流；补 JVM 测试。
3. `MainScreen`：`provideRow1Items` / `provideRow2Items` 改为接收状态与回调；按钮颜色、禁用态、Search/More 开关、`testTag`。
4. Save 脏点：用 `Box` + 小圆点叠加在图标上，配色按 Q-T28-6；不改变布局尺寸。
5. `EditorView`：新增 Shift 激活标志与锚点（`setShiftSelecting` / 回调），在 `onSingleTapUp` 里按选区语义调用 `session.setSelection(anchor, tap)` 并 `notifySelectionChanged()`；输入时回调取消 Ctrl（Q-T28-8）。
6. 字符串：`strings.xml`（中英）新增按钮名称与 contentDescription；替换硬编码。
7. 仪器测试 + 手动验证；更新任务单、`CHANGELOG.md`、`architecture.md`（如有新状态归属）。

## 阻塞

- 等待人类确认 Q-T28-1..Q-T28-9；未确认前不进入实现。

## 交接记录

- 日期：2026-11-29 15:50
- 分支与提交：`docs/t28-bottom-actions`（本任务单初稿）
- 已完成：按 `backlog.md` 的 T-0028 条目拆出背景、现状约束、范围、测试方案与验收标准，并列出 9 个待确认问题。
- 未完成：Q-T28-1..Q-T28-9 未确认；实现未开始。
- 测试结果：仅文档变更，未运行代码检查（`cargo`/`gradlew` 无改动）。
- 下一步建议：人类确认 Q 后把状态改为 Ready；实现 agent 按“计划”1–7 领取，先补全计划里的具体文件与测试用例名。
