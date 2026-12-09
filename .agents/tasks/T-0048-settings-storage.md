# 任务：设置存储（DataStore）

- **ID**：T-0048
- **里程碑**：M2
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017 <high>
- **分支**：`feat/m2-t48-settings-storage`（领取于 `4a9f9f2`；任务单原在 `docs/m2-t48-settings-storage-task`）
- **依赖**：`backlog.md` Q26（DataStore Preferences，键清单在任务单定）、Q23（依赖审批已通过）、Q7/Q8/Q27/Q28（默认值来源）
- **涉及模块**：`platform/settings`（新）、`state`（`SettingsRepository` + 持久化模型）、`gradle/libs.versions.toml`、`app/build.gradle.kts`、测试；**不改 UI、不改 Rust**
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

M2 的验收项 M2-A2 是“所有设置（字号、字体、行号、软换行、Tab、主题）重启后保留”，但当前所有设置都是**会话内状态**：

- `state/EditorViewSettings` 是 `@Immutable` 数据类，由 `MainViewModel._editorViewSettings` 持有（`MainViewModel.kt:170`），进程重启即回到默认值（注释里明确写了 “a process restart falls back to the defaults”）。
- 可调项只有字号（`A−`/`A+`，8–32 sp，默认 14）、行号（默认开）、软换行（默认关，`Q7`）三项，入口是 `EditorMenu`；字体、Tab 宽度/软硬 Tab、主题**都没有键也没有 UI**。
- 自动保存间隔现在是 `DraftAutosaveController` 的两个常量：`DRAFT_DEBOUNCE_MS = 1_500`、`DRAFT_MAX_INTERVAL_MS = 15_000`（`DraftAutosaveController.kt:275/278`），`MainViewModel` 构造控制器时不传参数；**M2 不提供该设置**（Q-T48-2），保持常量。
- Tab 行为目前硬编码：底栏 Tab 键插入 `TAB_INSERT_TEXT = "    "`（`MainScreen.kt:768`），行布局把 Tab 固定展开为 4 个空格（Q-T14-3），没有“Tab 宽度”或“软/硬 Tab”概念。
- `libs.versions.toml` 中没有 DataStore；`architecture.md` §3.6 只有一行“设置：DataStore。”，尚无实现说明。

Q26 已定用 `androidx.datastore:datastore-preferences`，但“键清单与默认值在 T-0048 任务单再行讨论”。本任务只交付**存储层**（键、默认值、夹取、Flow、损坏回退），不做设置页、不做主题应用、不把设置接进编辑器——那些属 T-0049/T-0050。M2-A2 的“重启后保留”完整验收在 T-0049；本任务提供其存储层测试。

## 现状与约束（实现前必读，已核对）

- **不要重写夹取规则**：字号的范围与取整已在 `EditorViewSettings.normalizeTextSize()`（8..32，四舍五入，NaN → 默认）。持久化层复用它，避免两套边界。
- **字号默认值有分歧**：`EditorViewSettings.DEFAULT_TEXT_SIZE_SP = 14`，但 `EditorViewSettings()` 的 `lineNumbers` 默认是 `true`（`0337fb6` 改过默认）；旧注释“默认关”已过时。以代码为准：`lineNumbers` 默认 `true`、`softWrap` 默认 `false`。
- **线程**：所有 DataStore 读写必须异步（`Flow` / `suspend`）。禁止 `runBlocking`、禁止在主线程 `first()`。草稿/快照的既有模式是“接口 + 实现 + `MainActivity` 注入 + JVM 用假实现”，本任务沿用该模式，便于 JVM 测试。
- **单实例约束**：同一个 DataStore 文件在同一进程只能创建一次实例（重复创建抛 `IllegalStateException`）。用 `Context` 扩展属性（`by preferencesDataStore(...)`）或单例 provider 保证唯一，并让 T-0041 后续复用同一个实例而不是第二个文件。
- **损坏语义**：文件损坏时 DataStore 抛 `IOException`/`CorruptionException`，必须 `catch` 后回退默认值并记一条日志；不得崩溃、不得阻塞首屏（与 `FileSessionSnapshotStore` “损坏返回 null”的策略一致）。
- **依赖接入**：`gradle/libs.versions.toml` 加版本与 library，`app/build.gradle.kts` `implementation(libs.androidx.datastore.preferences)`；按 `conventions.md` §6 在 PR 中逐项回答五项清单。无 native 代码，不影响 NDK/APK 的 ABI 体积。
- **无 Rust、无权限、无 FFI**：本任务不触及 `core/`、不新增 Android 权限、不改 `AndroidManifest.xml`。
- **不要吞掉 T-0049 的范围**：不新建设置页、不改 `EditorMenu`、不改 `MainScreen`、不改 `MainViewModel` 的构造。
- **M2-A2 归属**：本任务只保证“存储层能跨进程读回同样的值”；“改设置 → 杀进程 → 重开”的完整手动用例由 T-0049 执行，M2-A2 在 T-0049 判定。
- **无设备**：`adb devices` 为空（Q32）。仪器测试只做到编译通过；持久化断言优先放进 JVM（见 Q-T48-5）。

## 范围

### 包含

1. **依赖接入**
   - `gradle/libs.versions.toml`：新增 `datastore` 版本与 `androidx-datastore-preferences` library；`app/build.gradle.kts` 加 `implementation`。
   - 版本取实现时的最新 stable，并与 AGP 8.13.2 / Kotlin 2.2.21 / `compileSdk 36` / `minSdk 24` 兼容；实际版本号写进交接记录。
   - 按 `conventions.md` §6 在任务单/PR 回答：许可证（AndroidX，Apache-2.0）、维护状态、体积影响、替代方案（SharedPreferences/Room/自定义文件）、FFI 与线程复杂度（无 FFI）。

2. **DataStore 实例（`platform/settings`）**
   - 单文件 `rcode_settings.preferences_pb`，通过一个 `Context` 扩展属性或 `SettingsDataStore` provider 暴露 `DataStore<Preferences>`，保证进程内唯一。
   - 该 provider 对 T-0041 可见，但工作区状态使用**独立文件**（Q-T48-1），不共享该文件；本任务不定义任何工作区键。
   - 损坏/IO 异常时提供统一的 `catch` + 回退默认值入口，并记录日志（`rcode-*` 既有 tag 风格）。

3. **键集合与默认值（Q26 的“键清单”由本任务正式确定）**

   | key | 类型 | 默认 | 夹取 / 合法值 | 来源 |
   |---|---|---|---|---|
   | `text_size_sp` | Int | 14 | 8..32，复用 `EditorViewSettings.normalizeTextSize` | Q8 / `A−`/`A+` |
   | `line_numbers` | Boolean | `true` | — | 当前代码默认 |
   | `soft_wrap` | Boolean | `false` | — | Q7 |
   | `font_family` | String | `"monospace"` | 仅接受 `"monospace"`，未知回退默认 | Q27（M2 不打包字体） |
   | `tab_width` | Int | 4 | 1..8（中文“制表符宽度”） | 行为见 T-0064 |
   | `soft_tabs` | Boolean | `true` | — | 与当前“Tab 插入 4 空格”一致；行为见 T-0064 |
   | `theme_mode` | String | `"system"` | `system` / `light` / `dark`，未知回退 `system` | Q28 |
   | `settings_version` | Int | 1 | — | 未来迁移预留 |

   - 键名常量集中在 `platform/settings`，仓库层不得散落字符串字面量。
   - 越界值夹取、未知枚举回退、类型不匹配（例如把 Int 键写成 String）都回退默认值，不崩溃。

4. **持久化模型与仓库（`state/`）**
   - `PersistedSettings`（名称可调，避免与 `EditorViewSettings` 混淆）：`@Immutable` 数据类，字段与上表一一对应，含 `withTextSize` 等纯函数夹取；JVM 可测，不依赖 Android。
   - `SettingsRepository` 接口：`val settings: Flow<PersistedSettings>`；`suspend fun setTextSizeSp(...)`、`setLineNumbers(...)`、`setSoftWrap(...)`、`setFontFamily(...)`、`setTabWidth(...)`、`setSoftTabs(...)`、`setThemeMode(...)`（命名可调，但每个键一个定向写入口，避免 UI 传整个对象）。
   - DataStore 实现：读取用 `data.map { ... }`（逐键回退默认值），写入用 `dataStore.edit { }`（每键独立事务，单键更新不覆盖其它键）；`settings` Flow 不得因单次写入失败而终止（`catch` 后 `emit(defaults)`，下一次写入/读取恢复）。
   - `MainActivity` **不**在 presentation 层做 IO：本任务只在构造函数层面准备好 provider（若 Lint 需要引用，可在 T-0049 接线时再注入，见“不包含”）。

5. **测试**
   - JVM（`app/src/test/`）：
     - `PersistedSettingsTest`：默认值、字号夹取/取整/NaN、`tab_width` 夹取、未知主题/字体回退、非法值不崩溃。
     - `SettingsRepositoryTest`：用临时目录 +（若可行，见 Q-T48-5）`PreferenceDataStoreFactory` 建真实 DataStore：
       - 写入 → 重新创建仓库读同一文件 → 值一致（跨“进程”持久化）；
       - 缺文件/缺键 → 默认值；
       - 损坏文件 → 默认值 + 一次日志，不抛异常；
       - 快速连续写同一键 → 最后一次生效（事务不丢写）；
       - 单键写入不影响其它键。
   - 仪器（`app/src/androidTest/`，编译必须通过）：若 JVM 无法承载真实 DataStore，则 `SettingsPersistenceInstrumentedTest` 用应用 `Context` 的 DataStore 做一次写入→重建→读回；有设备再跑。
   - 手测：本任务无 UI 可手测；“改设置 → 杀进程 → 重开”归 T-0049。无设备时只记阻塞项（本条不产生新的手测项）。
   - 基准：不涉及（启动只多一次异步 Flow 首值，不进热路径）。

6. **文档**
   - `architecture.md` §3.6：把“设置：DataStore。”展开为“文件位置、键由 `platform/settings` 定义、损坏回退默认、单实例；工作区状态使用独立文件（T-0041）”。
   - 新增 `platform/settings/README.md`：职责、文件位置、键表、损坏语义、注入方式。
   - `CHANGELOG.md`：本任务无用户可见行为，**不加**条目（在交接记录里写明理由）。
   - `backlog.md`：T-0048 条目指向本任务单；T-0049 的“把 M1 会话内设置改为读存储”补一句“存储层由 T-0048 提供”。

### 不包含

- 设置页 UI、`Settings` 图标入口、字号滑杆、开关布局（T-0049）。
- `EditorViewSettings` / `MainViewModel` / `EditorMenu` / `MainScreen` 的运行时接线，以及“改动即时生效”的验收（T-0049）。
- 主题应用（`MaterialTheme`、浅/深色板、跟随系统）（T-0050）。
- Tab 行为的实现：Tab 宽度渲染（`LineLayoutBuilder` / Rust `wrap` 列模型）、软/硬 Tab 插入语义（当前 `TAB_INSERT_TEXT` 与 Q-T14-3 固定 4 空格）。键已入库，行为属 T-0064。
- 工作区状态键与 `DataStoreWorkspaceStore`（属 T-0041，见 Q-T48-1）。
- 字体文件打包与字体选择（Q27：M2 只有 `monospace`）。
- 加密、多进程共享 DataStore、iCloud/云备份、SharedPreferences 迁移（M1 没有持久化的设置，无数据可迁）。
- 换行符显示设置（T-0049 范围）与智能 HOME（T-0049 范围）。
- 修改 `DraftAutosaveController` 的默认常量（默认行为不变）。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest` —— 新增 `PersistedSettingsTest`、`SettingsRepositoryTest`；既有 441 个用例不回归。
- **仪器（编译必须通过）**：`./gradlew :app:compileDebugAndroidTestKotlin`；有设备时 `./gradlew :app:connectedDebugAndroidTest`。
- **静态检查**：`./gradlew :app:ktlintCheck`、`./gradlew :app:assembleDebug`。
- **不涉及**：`cargo fmt/clippy/test`（无 Rust 改动）、Benchmark、手测（无 UI）。

涉及文件（预估）：
`gradle/libs.versions.toml`、`app/build.gradle.kts`、
`platform/settings/SettingsDataStore.kt`、`platform/settings/PreferenceKeys.kt`、（可选）`platform/settings/DataStoreSettingsStore.kt`、
`state/PersistedSettings.kt`、`state/SettingsRepository.kt`、
`architecture.md`、`platform/settings/README.md`、`backlog.md`、
测试 `test/kotlin/com/hbcao/rcode/state/PersistedSettingsTest.kt`、`SettingsRepositoryTest.kt`、`androidTest/.../SettingsPersistenceInstrumentedTest.kt`。

## 待确认/已确认

- [x] **Q-T48-0 任务边界**：按 `backlog.md` §4.5 T-0048：只做 `platform/settings` + `state/SettingsRepository` + JVM 单测；UI 与运行时接线归 T-0049。
- [x] **Q-T48-0b 依赖已批准**：Q23 已批准 `androidx.datastore:datastore-preferences`；仍需在 PR 里按 §6 逐项回答（本任务单已预答，见“包含 1”）。
- [x] **Q-T48-1 DataStore 文件与复用范围**：
  - 设置独占一个文件 `rcode_settings.preferences_pb`，工作区另开 `rcode_workspace.preferences_pb`，**工作区键不在本任务定义**；隔离彻底，防止后续设置导出包含工作区信息。
- [x] **Q-T48-2 自动保存间隔的接线边界**：
  - 不做自动保存间隔设置，保持常量。
- [x] **Q-T48-3 Tab 键是否现在入库（范围风险）**：
  - [x] 推荐：先存 `tab_width`（默认 4，1..8，中文“制表符宽度”）与 `soft_tabs`（默认 `true`,中文“空格制表符”），标注“键已入库、行为由后续任务实现”。理由：M2-A2 的验收清单包含 Tab，键必须先有；而渲染宽度涉及 Kotlin 行布局 + Rust 列模型两份实现，插入语义涉及 `TAB_INSERT_TEXT` 与 `EditorKeyCommands`，都不属于存储层。
  - [ ] 备选：本任务不存 Tab 键，等行为任务落地时再加；M2-A2 的 Tab 项随之推迟。
  - [x] **已裁决**：Tab 行为单开 **T-0064「Tab 宽度与软/硬 Tab」**（`backlog.md` §4.5，T-0048 之后、T-0049 之前），本任务只负责键与读写；T-0049 的 Tab 控件消费 T-0064 的行为。
- [x] **Q-T48-4 字体键**：
  - 存 `font_family`，默认 `"monospace"`，M2 只接受该值，未知值回退默认（Q27）；为将来打包字体预留键但**不做**字体加载。
- [x] **Q-T48-5 持久化测试的落点**：
  - [x] 推荐：先尝试 JVM 用 `PreferenceDataStoreFactory.create(scope, produceFile = { tmp })` 建真实 DataStore 测试（`datastore-preferences` 传递依赖的 `datastore-preferences-core` 在 JVM 可用）；同时保留 `PersistedSettings` 的纯模型单测。若 JVM 跑不通（需要 `Context` 或缺失 core 产物），把持久化断言降为仪器测试（编译通过、设备执行记阻塞），并在交接记录写明原因与结论。
  - [ ] 备选：从开始就只做纯模型 JVM + 仪器持久化测试；无设备期间“跨进程读回”无自动化证据，M2-A2 只能靠 T-0049 手测。
- [x] **Q-T48-6 迁移/版本键**：
  - 写 `settings_version = 1`，**不**批量写默认值（读取时逐键回退默认值即可）；未来格式变化按版本号迁移，旧/缺键一律回退。
- [x] **Q-T48-7 主题键格式**：
  - 字符串枚举 `system` / `light` / `dark`，默认 `system`，未知回退 `system`（Q28：跟随系统为默认）。

## 验收标准

- [x] **V1 依赖接入**：`libs.versions.toml` 与 `app/build.gradle.kts` 只新增 `androidx.datastore:datastore-preferences`（无其它新依赖）；§6 五项清单已在任务单/PR 回答；`./gradlew :app:assembleDebug` 通过；版本号记录在交接记录。
- [x] **V2 键与默认值**：上表每个键的默认值、夹取范围、枚举回退都有单测覆盖；越界字号、`tab_width=0/9`、未知主题/字体、类型不匹配的存储值都回退默认且不崩溃。
- [x] **V3 跨进程持久化（存储层）**：写入一组非默认值 → 销毁仓库/重新创建（同一文件、新 scope）→ 读回完全一致；缺文件/缺键 → 默认值；损坏文件 → 默认值 + 一条日志，不抛异常（JVM 或仪器，按 Q-T48-5 结论）。
- [x] **V4 事务与线程**：每个 setter 独立 `edit` 事务，单键写入不影响其它键；无 `runBlocking`、无主线程读写；`settings` Flow 在损坏/IO 失败后仍可继续被收集。
- [x] **V5 单实例**：同一进程只创建一个 DataStore 实例（provider 单例）；重复初始化不抛 `IllegalStateException`（有单测或在代码上以属性委托保证）。
- [x] **V6 范围克制**：本任务没有改 `EditorViewSettings` 行为、`MainViewModel`、`EditorMenu`、`MainScreen`、`DraftAutosaveController`；`git diff --stat` 与“涉及文件”一致；既有测试全绿。
- [x] **V7 文档与检查**：`architecture.md` §3.6、`platform/settings/README.md`、`backlog.md` 已更新；`./gradlew :app:ktlintCheck`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:compileDebugAndroidTestKotlin` 通过，命令与结果摘要贴进交接记录；`CHANGELOG.md` 未改动并注明理由。
- [x] **V8 完成定义**：按 `conventions.md` §7 逐项自检；无 UI 改动，不涉及模拟器手测；无 Rust 改动，不涉及 `cargo`。

## 计划

（2026-12-09 由实现 agent 领取后确认）

1. **依赖与 §6 清单**：`gradle/libs.versions.toml` + `app/build.gradle.kts`；先跑 `:app:assembleDebug` 确认版本兼容。
2. **纯模型先行（红）**：`state/PersistedSettings.kt` + `PersistedSettingsTest`（默认值/夹取/回退），复用 `EditorViewSettings.normalizeTextSize`。
3. **键与 provider**：`platform/settings/PreferenceKeys.kt`、`platform/settings/SettingsDataStore.kt`（单实例、损坏回退）。
4. **仓库接口与 DataStore 实现**：`state/SettingsRepository.kt` + `platform/settings/DataStoreSettingsRepository.kt`；`SettingsRepositoryTest`（临时文件、损坏、缺键、单键写、连续写、Flow 不终止）。
5. **跑 V3/V4/V5**：确认 JVM 是否能承载真实 DataStore；不行则移动持久化断言到仪器并记录结论。
6. **文档**：`architecture.md` §3.6、`platform/settings/README.md`、`backlog.md`（T-0048/T-0049 链接与状态）、`CHANGELOG.md`（不加条目并注明理由）。
7. **DoD**：四条 Gradle 命令 + `git diff` 自检范围。

## 阻塞

- **无真机/模拟器（Q32）**：Q-T48-5 的结论是 **JVM 可以承载真实 DataStore**，跨实例持久化、损坏回退与类型回退全部在 JVM 验证通过；仅 `SettingsPersistenceInstrumentedTest`（真实 `Context` + provider 单例）只做到 `:app:compileDebugAndroidTestKotlin` 通过，设备执行记阻塞，不阻塞 M2-A2 的存储层结论。
- 未发现其它技术阻塞（无权限、无 Rust、无 FFI；依赖已在 Q23 批准）。
- 已解决的仓库级阻塞：main 上由 `3034895` 引入的 ktlint 违规（icons ×3 + `MoreMenu.kt`）已按人类批准在单独 chore 提交中修复（backlog T-0065），否则 V7 无法全绿。

## 交接记录

- 日期：2026-12-09 17:05（起草）
- 分支：`docs/m2-t48-settings-storage-task`（本任务单 + `backlog.md` 链接）
- 已完成：核对 `EditorViewSettings`（默认值/夹取）、`MainViewModel` 的设置入口、`EditorMenu`、`DraftAutosaveController` 的 1 500/15 000 常量、`MainScreen` 的 `TAB_INSERT_TEXT`、`libs.versions.toml`（无 DataStore）、`architecture.md` §3.6（仅一行“设置：DataStore”）、Q23/Q26/Q27/Q28 与 `conventions.md` §6/§7
- 未完成：未领取；未改任何代码、未加依赖
- 测试结果：未运行（只有文档改动）
- 下一步建议：
  1. 由实现 agent 领取并创建 `feat/m2-t48-settings-storage`；
  2. 实现顺序保持“依赖 → 纯模型 → 仓库 → 持久化测试 → 文档”，避免在无设备期间依赖仪器测试作为唯一证据。

---

### 2026-12-09 实现交接（deepseek-v4p1-flash-1017 <high>）

- 分支：`feat/m2-t48-settings-storage`；领取提交 `4a9f9f2`（docs，任务单/backlog 领取）
- 实现提交：`458864a feat(settings): persist editor settings with DataStore`；chore：`4c075ef chore(ktlint): format generated icons and fix import order`；本任务单随后提交
- 依赖版本：`androidx.datastore:datastore-preferences:1.1.7`（stable；运行时拉起 `datastore-core`/`datastore-preferences-core` 1.1.7）
- 实际文件：
  - `app/src/main/kotlin/com/hbcao/rcode/platform/settings/{PreferenceKeys.kt, SettingsDataStore.kt, DataStoreSettingsRepository.kt, README.md}`
  - `app/src/main/kotlin/com/hbcao/rcode/state/{PersistedSettings.kt, SettingsRepository.kt}`
  - `app/src/test/kotlin/com/hbcao/rcode/{state/PersistedSettingsTest.kt, platform/settings/SettingsRepositoryTest.kt}`
  - `app/src/androidTest/kotlin/com/hbcao/rcode/platform/settings/SettingsPersistenceInstrumentedTest.kt`
  - `gradle/libs.versions.toml`、`app/build.gradle.kts`、`.agents/architecture.md`、`.agents/tasks/backlog.md`、本任务单
  - 额外的 chore 提交（T-0065）：`icons/File.kt`、`icons/Folder.kt`、`icons/FolderFilled.kt`、`ui/MoreMenu.kt` 仅格式化，未改逻辑
- §6 依赖五项清单：
  1. 许可证：AndroidX，Apache-2.0，与项目兼容
  2. 维护：AndroidX 官方组件，2025 年仍有发布（1.1.7），12 个月内有维护
  3. 体积：APK 增加 DataStore AAR 的类 + 每 ABI 约 7.1 KiB 的 `libdatastore_shared_counter.so`（arm64 APK 实测 7 112 B）；不影响 Rust/`librcode_ffi.so`，ABI 过滤仍只有 `arm64-v8a`
  4. 替代方案：SharedPreferences（同步、无 Flow、易损坏且无事务）、Room（为一个 8 键配置引入数据库与 KSP 过重）、手写文件（重复实现原子写与损坏恢复）；选 DataStore 因为 Q26 要求、官方推荐、原生 `Flow`
  5. FFI/线程：无 FFI 边界；所有 I/O 在 DataStore 的 IO 协程上，`Flow`/`suspend` 暴露，无 `runBlocking`
- Q-T48-5 结论：**JVM 可承载真实 `PreferenceDataStoreFactory`**（`datastore-preferences-core` 在 JVM 可用）；`SettingsRepositoryTest` 用 `TemporaryFolder` + 两个独立 scope 的 DataStore 实例完成“跨进程读回”；仪器测试只编译通过（无设备）
- 测试结果（实际运行）：
  - `./gradlew :app:ktlintCheck` → BUILD SUCCESSFUL（本任务文件 + T-0065 修复后）
  - `./gradlew :app:testDebugUnitTest` → BUILD SUCCESSFUL；45 个测试类、**458 tests，0 failures，0 errors**；新增 `PersistedSettingsTest`（8）与 `SettingsRepositoryTest`（9）
  - `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL，`app/build/outputs/apk/debug/app-debug.apk`
  - `./gradlew :app:compileDebugAndroidTestKotlin` → BUILD SUCCESSFUL（未执行 `connectedDebugAndroidTest`：`adb devices` 为空，记阻塞）
  - `cargo` 未运行：本任务没有改 `core/`
- 范围自检：`git diff --stat` 除本任务文件与 T-0065 的 4 个纯格式化文件外，无 `EditorViewSettings` 行为、`MainViewModel`、`EditorMenu`、`MainScreen`、`DraftAutosaveController` 改动；`CHANGELOG.md` 未改（无用户可见行为，设置尚未接线）
- 遗留：无。T-0049 可直接用 `DataStoreSettingsRepository(SettingsDataStore.get(context, ::log), ::log)` 接线；工作区（T-0041）须使用独立文件，不得复用该 provider。
