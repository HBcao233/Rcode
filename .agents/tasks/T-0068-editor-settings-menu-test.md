# 任务：修复 `EditorSettingsMenuTest` 对行号默认值的过时断言

- **ID**：T-0068
- **里程碑**：M2
- **类型**：chore（测试修复）
- **状态**：Review（设备执行阻塞，见“阻塞”）
- **负责人**：deepseek-v4p1-flash-1017 <high>
- **分支**：`chore/t68-editor-settings-menu-test`
- **涉及模块**：`app/src/androidTest`（`EditorSettingsMenuTest`）、`app/src/test`（`PersistedSettingsTest`）、`state/EditorViewSettings` 的注释
- **相关 skill**：testing-qa、kotlin-compose-ui

## 背景

`0337fb6` 把 `EditorViewSettings.lineNumbers` 与 `PersistedSettings.DEFAULT_LINE_NUMBERS` 的默认值改为 `true`，但 `EditorSettingsMenuTest` 仍假设默认关闭：

- `lineNumbersCheckboxFollowsTheSetting` 初始断言 `assertIsOff()`，第一次点击后断言 `assertIsOn()`；
- `settingsSurviveARecreation` 点击一次后断言 `assertIsOn()`。

无设备（Q32）时仪器测试只编译不执行，所以一直未暴露。T-0049 把设置页接线到 `EditorMenu` 之后，菜单显示的是“全局（DataStore）+ 会话”的合并值，行号默认仍为 `true`；有设备时这两条用例会失败。另外 `EditorViewSettings` 的 KDoc 仍写着 “default off”，与代码矛盾。

## 范围

### 包含

- `EditorSettingsMenuTest`：把行号断言改为默认 `true` 的语义（开 → 点一次关 → 再点开）；`settingsSurviveARecreation` 改为切换成关后断言重创仍为关。
- `EditorSettingsMenuTest`：在 `@Before` 把全局 DataStore 重置为默认值，并等待 DataStore flow 把默认值送到菜单后再从基线开始断言。原因：T-0049 起菜单的基线包含持久层，而 `SettingsPageInstrumentedTest` 在自己的 `@Before` 重置、跑完却留下非默认值；单跑本类时会被上一轮数据影响（字号同理）。这不改产品行为，只让测试可重复。
- `PersistedSettingsTest`：断言 `PersistedSettings().lineNumbers` 与 `EditorViewSettings().lineNumbers` 一致，防止两层默认值再次漂移。
- `EditorViewSettings` 的 KDoc：`lineNumbers` 由 “default off” 改为 “default on”。
- 本任务单与 `backlog.md` 状态。

### 不包含

- 不改任何默认值、产品行为、菜单/设置页 UI。
- 不改 `SettingsPageInstrumentedTest`（其重置逻辑已存在；本任务只让本类不依赖它）。
- 不处理其它仪器测试类可能存在的同类顺序依赖（如需，另开 chore）。
- 无 `CHANGELOG.md` 条目：用户可见行为未变。

## 测试方案

- 有设备时：`connectedDebugAndroidTest` 跑 `EditorSettingsMenuTest` 全部 6 条，以及整套仪器测试。
- 无设备（Q32）：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 必须通过；`connectedDebugAndroidTest` 记阻塞。

## 验收标准

- [x] `EditorSettingsMenuTest` 不再断言行号默认关闭；改成默认开、点击切换后断言与实际设置一致。
- [x] 本类的基线不依赖上一个测试类留下的 DataStore 值（`@Before` 重置 + 等待默认值生效）。
- [x] `PersistedSettings.DEFAULT_LINE_NUMBERS` 与 `EditorViewSettings()` 默认值一致，并有 JVM 断言守护。
- [x] `ktlintCheck`、`testDebugUnitTest`、`compileDebugAndroidTestKotlin` 通过（命令与结果见交接记录）。
- [ ] 有设备时 `EditorSettingsMenuTest` 全部通过（Q32：当前无设备，阻塞）。

## 计划

1. 核对默认值来源：`PersistedSettings.DEFAULT_LINE_NUMBERS == true`、`EditorViewSettings.lineNumbers == true`。
2. 改 `EditorSettingsMenuTest` 的两处行号断言与注释。
3. 加 `@Before` 全局重置与等待默认值的 helper，消除 T-0049 引入的基线顺序依赖。
4. 在 `PersistedSettingsTest` 加两层默认值一致的断言；修正 `EditorViewSettings` 的过时 KDoc。
5. 运行 ktlint、JVM 单测、仪器测试编译；更新任务单与 `backlog.md`。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行，`EditorSettingsMenuTest` 的真机通过性未验证。已按既有约定只要求编译通过。

## 交接记录

- 日期：2026-12-11
- 分支与提交：`chore/t68-editor-settings-menu-test`（实现、测试与文档均在该分支的最新提交中）
- 已完成：
  - `EditorSettingsMenuTest`：行号断言改为默认开；`settingsSurviveARecreation` 改为断言切换后的“关”在重创后保留；新增 `@Before` 重置全局设置、`waitForDefaultSettings()` / `textOf()` / `checkboxState()`。
  - `PersistedSettingsTest.defaultsMatchTheCurrentEditorBehaviour`：新增 `assertEquals(EditorViewSettings().lineNumbers, PersistedSettings().lineNumbers)`。
  - `EditorViewSettings` KDoc：`lineNumbers` 标注默认开，并说明 `PersistedSettings.DEFAULT_LINE_NUMBERS` 跟随该值。
- 测试结果（实际运行）：
  - `./gradlew --offline test :app:ktlintCheck :app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL；debug 与 release 各 JVM 522 tests、0 failures、0 errors。
  - `connectedDebugAndroidTest`：未运行（无设备，Q32）。
- 未完成：真机执行 `EditorSettingsMenuTest`。
- 下一步建议：审查后在有设备时跑一次 `connectedDebugAndroidTest`（至少 `EditorSettingsMenuTest`），确认后合并并把本任务与 `backlog.md` 标为 Done。
