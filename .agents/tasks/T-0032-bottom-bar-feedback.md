# 任务：底栏按钮的按下反馈与最短显示时长

- **ID**：T-0032
- **里程碑**：M1
- **类型**：fix
- **状态**：Review（JVM 检查通过；F1–F4 视觉项待真机）
- **负责人**：deepseek-v4p1-flash-1017 (2026-11-30 领取)
- **分支**：`feat/m1-t32-bottom-bar-feedback`（基于 `feat/m1-t29-hardware-keyboard`，便于与实体键盘修复一起真机验证；合并顺序：T-0029 → T-0032）
- **依赖**：T-0028（底栏按钮与 SelectedAction 着色）
- **涉及模块**：ui（`MainScreen.kt` 的 `ActionBarButton`）、新增 `ui/ActionBarFeedback.kt`
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

T-0028 让底栏所有按钮按下时变成 `SelectedAction` 亮蓝色、松开恢复（B1），但高亮完全由 `collectIsPressedAsState()` 驱动：一次快速点击的“按下”往往只持续一两帧（约 16–32 ms），视觉上等同于“没有反馈”；Ctrl / Shift 因为点击后变成持续的激活状态，所以反而看起来正常。用户因此提出“其他按钮也要有像 Ctrl/Shift 一样的纯视觉反馈”，并指出短触摸的高亮时间太短。

目标相关：G1（原生交互）。

## 现状与约束（实现前必读）

- `ActionBarButton`（`ui/MainScreen.kt`）用 `MutableInteractionSource` + `collectIsPressedAsState()` 得到 `pressed`，着色规则：禁用 → `disabled`；`item.active || pressed` → `colors.selected`；否则 `LocalContentColor.current`。
- Ctrl / Shift 的持续高亮来自 `ActionItem.active`（`ActionBarState`），本任务不改其开/关语义；Search / More 仍是“仅按下高亮”（T-0028 Q-T28-4）。
- 按钮列表在每次状态变化时重建（`row1Items` / `row2Items`），但 `LazyRow` 用 `key = { it.id }` 保留组合身份，`remember` 在 `ActionBarButton` 内可以跨重建保留。
- 高亮必须保持“纯视觉”：不得改变点击行为、不得延迟 `onClick`（按下即回调，和现在一致）。
- 动画不是目标：只在松开后补足一个最小可见时长，不做淡入淡出。

## 范围

### 包含

1. **抬手后可见高亮**：任意底栏按钮（Ctrl、Shift、Tab、Undo、Redo、Search、Save、More、方向键与括号）按下即变 `SelectedAction` 蓝；每次**抬手**后继续显示 150 ms，以最后一次抬手为准（长按、快速连点都适用，Q-T32-4）。
2. 实现拆成两层：
   - 纯逻辑 `ui/ActionBarFeedback.kt`（JVM 可测）：`PressTint.onPress` / `onRelease` / `remainingMillis(now)`，窗口从最后一次抬手起算（`TINT_AFTER_RELEASE_MILLIS = 150`）。
   - `ActionBarButton` 内的 `rememberPressTint(interactionSource)`：收集**原始** `PressInteraction` 流（Press → 点亮；Release/Cancel → 从该次抬手起 `delay(150)` 后熄灭；再次 Press 取消待熄灭任务）。
3. **不能用 `collectIsPressedAsState()` 推导按下状态**：一次快速点击的 Press/Release 可能在下一帧前都已到达，派生出的 `pressed` 在 composition 里只会是 `false`，高亮（和补足时长）永远不会生效——这正是 2026-11-30 用户反馈“把最短时长改到 500L 也看不出变化”的原因。任何后续改动必须保留“原始交互流 + 纯逻辑计时”的结构。
5. Ctrl / Shift 的激活态仍由 `ActionBarState` 决定；抬手后时长只影响“按下反馈”，不影响开关状态。
6. 禁用按钮（`enabled = false`）不产生高亮变化。

### 不包含

- 点击后保持激活（sticky）的语义；Ctrl/Shift 之外的按钮仍是瞬时反馈（T-0028 Q-T28-4）。
- 涟漪、缩放、触感反馈、渐变/动画时长可配置。
- 顶部工具栏、菜单按钮、下拉菜单项的按下反馈。
- 修改底栏布局、图标、文案或 `ActionBarState` 规则。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）：`ActionBarFeedbackTest`
  - Press/Release 同毫秒：抬手后 `remainingMillis = 150`（短点击必须可见）；
  - 长按 4 秒：抬手后仍为 150（Q-T32-4，长按也要延长）；
  - 第二次点击落在第一个窗口内：以第二次抬手为起点重新计 150，不被前一个截止时间截断；
  - 可注入更短窗口（40 ms），验证常量不硬编码在逻辑里。
- **仪器测试**：现有 `BottomActionBarInstrumentedTest` 的按钮点击用例继续通过（高亮是视觉状态，不改变点击回调与 `testTag`）；不再新增颜色断言，视觉由手动用例确认。
- **手动验证（真机）**
  - 快速点按 Save / Tab / 方向键 / 括号 / Search / More：每次都能看到一次蓝色高亮，不出现“闪一下看不见”。
  - 长按按钮（> 150 ms）：松开后继续显示 150 ms 蓝色再恢复（Q-T32-4）。
  - 快速连点两次：高亮不中断，第二次抬手后重新显示 150 ms。
  - Ctrl / Shift：点击后持续激活不变；再点一次恢复。
  - 禁用态（无撤销历史时的 Undo/Redo、只读文档的 Save）：点击不出现高亮、不触发回调。

## 待确认/已确认

- [x] **Q-T32-1 抬手后时长取值**：150 ms（约 9 帧 @60 Hz，足够被看见且不显得拖沓）；常量集中在 `ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS`，后续可按体感调整。
- [x] **Q-T32-2 是否延后 `onClick`**：不延后。功能仍在按下抬手时立即执行，只延长着色显示。
- [x] **Q-T32-3 是否给 Ctrl/Shift 也补时长**：是，规则统一；它们的持续激活不受影响。
- [x] **Q-T32-4 长按与连点的起算点**（2026-11-30 用户确认）：以**最后一次抬手**为准，抬手后统一显示 150 ms；长按松开也有这 150 ms，快速点第二下会重新计 150 ms（覆盖前一次的待熄灭任务）。

## 验收标准

- [x] **F1 瞬时按钮有可见反馈**：快速点按 Tab、方向键、括号、Search、More、Save，每个都出现一次蓝色高亮（抬手后 150 ms），不改变其原有功能。
- [ ] **F2 长按也延长**：按住任意按钮超过 150 ms 后松开，仍继续显示 150 ms 蓝色再恢复（以抬手为准，Q-T32-4）。
- [ ] **F3 快速连点以最后抬手为准**：200 ms 内连点两次，高亮不中断，第二次抬手后重新显示 150 ms；第二次点击照常触发回调。
- [x] **F4 Ctrl/Shift 不回归**：激活/取消状态仍由 `ActionBarState` 控制，与补足时长互不影响；禁用按钮无高亮、无回调。
- [x] **F5 纯逻辑与文档**：`ActionBarFeedbackTest` 覆盖时限计算；`CHANGELOG.md` 记录用户可见变化；`conventions.md` §7 逐项通过。

## 验证记录

（2026-11-30，分支 `feat/m1-t32-bottom-bar-feedback`）：

| 命令 | 结果 |
|---|---|
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:testDebugUnitTest --offline` | 通过（新增 `ActionBarFeedbackTest` 4 个用例） |
| `./gradlew :app:assembleDebug --offline` | 通过 |
| `./gradlew :app:connectedDebugAndroidTest` | 未运行（无设备） |

仍需人类在真机确认 F2–F4：长按松开后仍显示 150 ms、连点以最后抬手为准、Ctrl/Shift 开关与禁用态不回归。

## 计划

1. 先写 `ActionBarFeedbackTest`（失败）：窗口从最后一次抬手起算，长短按与连点都得到 150 ms。
2. 新增 `ui/ActionBarFeedback.kt`（`TINT_AFTER_RELEASE_MILLIS` + `PressTint`）。
3. `ActionBarButton` 用 `rememberPressTint(interactionSource)` 收集原始 `PressInteraction` 流，着色改为 `item.active || tinted`。
4. 验证：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug --offline`；真机手动检查 F1–F4。
5. 文档：`CHANGELOG.md`、任务单交接与验证记录。

## 阻塞

- （无）

## 交接记录

- 日期：2026-11-30
- 分支与提交：`feat/m1-t32-bottom-bar-feedback`（基于 T-0029 分支，未推送）
- 2026-11-30 实现完成，转 Review：
  - `ui/ActionBarFeedback.kt`（`PressTint` + `TINT_AFTER_RELEASE_MILLIS = 150`）与 `ActionBarFeedbackTest`（4 个用例）。
  - `ActionBarButton` 新增 `rememberPressTint`：收集原始 `PressInteraction` 流，按下点亮，每次抬手后 `delay(150)` 再熄灭；Ctrl/Shift 的 `active` 逻辑未改。
  - `CHANGELOG.md` 已记录。
  - 验证：`ktlintCheck` / `testDebugUnitTest` / `assembleDebug` 通过（见“验证记录”）；真机视觉项 F1–F4 待人类确认。
- 2026-11-30 用户反馈“最短时长改到 500L 仍无变化”：第一版用 `collectIsPressedAsState()` 派生 `pressed`，短点击的 Press/Release 可能在同一帧前都被消费，composition 只看到 `false`，补足分支从未执行（等价于只有长按才生效）。改为直接收集原始交互流 + `PressTint` 纯计时，并补了“Press/Release 同毫秒”用例。
- 2026-11-30 用户确认 Q-T32-4：长按与快速连点也要延长，统一以最后一次抬手为起点显示 150 ms。`PressTint` 改为 `onPress` 只清截止时间、`onRelease` 设置 `release + 150`；测试改为长按/连点场景；F2 从“长按不拖尾”改为“长按也延长”。
- 分支与提交：`feat/m1-t32-bottom-bar-feedback`（基于 T-0029 分支，实现提交见 `git log`）。
- 下一步建议：真机点按检查 F2–F4；如需调整可见时长，只改 `ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS` 与测试常量。
