# 任务：设置页 UI 与设置分层接线

- **ID**：T-0049
- **里程碑**：M2（`roadmap.md` §M2“设置页”，验收 M2-A2 / M2-A3）
- **类型**：feat
- **状态**：Review
- **负责人**：deepseek-v4p1-flash-1017 <high>
- **分支**：`feat/m2-t49-settings-page`（任务单原始草稿分支 `docs/m2-t49-settings-page-task`）
- **依赖**：T-0048（Reviewed：`platform/settings` + `state/SettingsRepository`，键与默认值已定）、T-0064（Reviewed：`tab_width`/`soft_tabs` 行为、`requestTabWidth()` 与全局基线读取）、**ADR-0008**（Accepted：默认 → 全局 → 工作区（M3 预留）→ 会话；修订后会话层按 `tabId` 隔离）、ADR-0005 §3（切换标签时应用视图设置的时序）、ADR-0007（Tab 语义）、Q26/Q27/Q28/Q32；反向被 T-0050（主题）、T-0066（会话层按标签隔离）依赖
- **涉及模块**：`ui`（设置页、`MoreMenu`/`MainScreen` 入口、`strings.xml` × 2）、`state`（合并纯函数、按 `tabId` 的会话覆盖、`MainViewModel` 接线）、`platform/settings`（**只经 `SettingsRepository`，不改存储格式**）、测试、文档；**不改 Rust / FFI**
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

M2-A2 要求“所有设置（字号、字体、行号、软换行、Tab、主题）重启后保留”，M2-A3 要求主要页面通过 Compose UI 测试，其中就包括设置页。当前状态：

- `MoreMenu → Settings` 只是一个空实现：`ui/MoreMenu.kt:188-193` 的条目 `onClick` 仅收起菜单，`MORE_MENU_SETTINGS_TAG` 已有但没有任何页面可去。
- 设置的运行时状态仍是**一份会话内对象**：`MainViewModel._editorViewSettings`（`MainViewModel.kt:180-181`），由 `EditorMenu`（T-0021）修改，进程重启回到默认值。
- T-0048 已交付持久化层（8 个键、默认值、夹取、损坏回退），T-0064 已把 `tab_width`/`soft_tabs` 作为**只读全局基线**接进编辑器（`observeTabSettings()`，`MainViewModel.kt:351-367`），但字号、行号、软换行仍无任何持久化消费者。
- ADR-0008 已定：设置页**只读写全局层**，`EditorMenu` 只改内存、不写 DataStore；有效值 `merge(默认, 全局, 当前标签覆盖)`；M2 不实现工作区层。

因此本任务要交付三块：**合并基础设施**（纯函数 + 按 `tabId` 的会话覆盖容器）、**设置页 UI**（绑定全局层、可写）、**入口与接线**（`MoreMenu → Settings`、返回、旋转）。`EditorMenu` 的 per-tab 交互与标签切换/新建/恢复/关闭的应用时序与验收归 T-0066；本任务不得把会话覆盖实现成全局共享。

相关目标：G1（Compose 原生 UI）、G5（agent 可独立验证的分层与小任务）。

## 现状与约束（2026-12-10 对照 `4ffdc1d` 核对，实现前必读）

### 1. 入口、页面与依赖

- `ui/MoreMenu.kt:188-193`：`menu_settings` 条目的 `onClick` 只 `showMenu = false`；`MoreMenuButton` 的签名（`MoreMenu.kt:51-63`）没有 `onSettings` 回调，需要新增。
- `ui/MainScreen.kt:261-307`：唯一的 `TopAppBar`，`actions` 里是 `EditorMenuButton` + `MoreMenuButton`；`MainScreen` 没有页面级导航参数。
- `MainActivity.kt:53-58`：`setContent { MaterialTheme { Surface { MainScreen(...) } } }`，没有导航宿主。
- `gradle/libs.versions.toml` / `app/build.gradle.kts` **没有** `navigation-compose`；`androidx.compose.ui.test.junit4` 已在 androidTest 接入（`app/build.gradle.kts:127-128`）。
- `ui/README.md` 明确“`MainScreen.kt` 是唯一页面”，新增页面必须同步该文档与 testTag 约定。

### 2. 设置状态（合并的落点与风险）

- `MainViewModel.kt:581-618`：`decreaseTextSize` / `increaseTextSize` / `setTextSizeSp` / `setLineNumbersVisible` / `setSoftWrap` 全部只 `update` `_editorViewSettings`。
- `EditorViewSettings` **混合**了持久键（`textSizeSp`、`lineNumbers`、`softWrap`、`tabWidth`、`softTabs`）与运行时字段（`wrapColumns`、`wrapBuilding`、`installedTabWidth`）。合并只能覆盖持久子集，运行时字段必须保留，否则会破坏 T-0034/T-0064 的折行与安装时序。
- `MainViewModel.observeTabSettings()`（`:351-367`）只 `map { it.tabWidth to it.softTabs }`；T-0049 需要把全键接入，但不许改变“编辑器从不写回”的性质。
- `requestTabWidth()`（`:670-703`）的 KDoc 明确要求 T-0049 在会话覆盖改变 `tabWidth` 后调用它，否则新宽度只影响 Tab 键插入、不影响已有 `\t` 的渲染。
- 软换行开启必须由 `EditorView` 报告显示列宽后走 `requestWrapColumns()`（T-0034 / ADR-0003 §5）；设置页不得绕过这条路径直接改 Rust 索引。
- `MainViewModelTabSettingsTest` 断言 T-0064 的路径 `FakeSettingsRepository.writeCalls == 0`；本任务只能在设置页路径增加写入。

### 3. 存储层与键

- `state/SettingsRepository`（每个键一个 setter）+ `state/PersistedSettings`（默认值、夹取、枚举回退）已交付；`platform/settings/README.md` 的“消费任务”列已把 `text_size_sp` / `line_numbers` / `soft_wrap` / `font_family` 记为 T-0049、`theme_mode` 记为 T-0050。
- **没有** `show_line_endings`、`smart_home` 键；也没有状态栏/行尾标记的显示位置（`ui/README.md` 列出的页面只有编辑区、标签栏、顶栏、底栏）。
- `SettingsDataStore` 是进程内单实例；生产注入已在 `MainActivity.kt:101`，本任务不需要新的 provider。

### 4. 设备与测试设施

- `adb devices` 为空（Q32）：仪器测试只保证 `:app:compileDebugAndroidTestKotlin` 通过；M2-A2 手测与 M2-A3 设置页用例的设备执行记阻塞，**不得声称通过**。
- 换行符显示与智能 HOME 已移出到 **T-0067**（2026-12-10）：本任务不新增 `show_line_endings` / `smart_home` 键，不新建状态栏或行尾标记。
- 可复用模式：`EditorSettingsMenuTest` / `MoreMenuInstrumentedTest`（testTag 驱动、与设备语言无关）；`MainViewModelTabSettingsTest`（假 `SettingsRepository` + 计数写入）。

## 范围

### 包含

1. **合并基础设施（纯逻辑，JVM 可测）**
   - 新增纯函数（建议 `state/SettingsMerge.kt`）：`effective = merge(defaults, global, tabOverrides)`，输入 `PersistedSettings` 与覆盖值，输出可直接投影到 `EditorViewSettings` 的持久子集；缺失/非法值按 T-0048 规则回退。
   - 新增按 `tabId` 的会话覆盖容器（建议 `state/TabSettingsOverrides.kt`）：按标签、按键读写与清除持久子集；关闭标签时可释放；**只存内存**，不写 DataStore、草稿或会话快照。
   - `MainViewModel` 把 `settingsRepository.settings` 的全键作为全局层，投影到活动标签的 `_editorViewSettings`（保留 `wrapColumns`/`wrapBuilding`/`installedTabWidth`）；`tabWidth` 变化后调用 `requestTabWidth()`；`softWrap` 变化走既有 `setSoftWrap()`/`requestWrapColumns()` 路径。
   - **边界（ADR-0008 §1/§3）**：本任务只保证“全局 → 活动标签”与“活动标签的会话覆盖”正确合并。标签切换/新建/恢复/关闭时的 per-tab 应用时序与验收全部归 **T-0066**；本任务不得把覆盖实现成所有标签共享的一份，也不得提前实现 T-0066 的切换语义。

2. **设置页 UI（建议 `ui/SettingsScreen.kt` 或 `ui/settings/`）**
   - 入口：`MoreMenu → Settings` 打开设置页；返回键/关闭按钮回到编辑器，回到编辑器时焦点与视口不被重置。
   - 页面状态在旋转后保持（`rememberSaveable`；页面级状态放 ViewModel 或 Activity 均可，按 Q-T49-1 结论）。
   - **绑定全局层**（ADR-0008 §2）：显示与编辑 `SettingsRepository.settings` 的**全局值**，绝不显示或写回会话覆盖值。
   - 控件：
     - 字号：8..32 sp，默认 14，复用 `EditorViewSettings.normalizeTextSize`；滑杆/步进形态见 Q-T49-6。
     - 行号开关（默认开）。
     - 软换行开关（默认关）。
     - Tab 宽度 1..8（默认 4）+“空格制表符”开关（默认开），行为由 T-0064 已实现，页面只写键。
     - 字体与主题见 Q-T49-2 / Q-T49-3。
   - 写入策略：每个控件调用 `SettingsRepository` 的对应 setter，在 `viewModelScope` 内异步执行；滑杆只在 `onValueChangeFinished`（或步进点击）提交，避免拖动时每帧一个 DataStore 事务；写入失败记日志、UI 以 Flow 当前值为准，不崩溃、不乐观地停在失败值。
   - “当前标签有临时修改”提示（ADR-0008 §2）：对活动标签存在覆盖的键显示一行提示文案；本任务**不提供清除入口**（清除与验收归 T-0066）。
   - 用户可见文案全部进 `values/strings.xml` 与 `values-zh-rCN/strings.xml`；控件 `testTag` 常量集中在新页面文件底部，并登记到 `ui/README.md`。

3. **`EditorMenu` 的兼容处理**
   - 现有会话交互行为不变（仍只改内存、不写 DataStore）；只把它的写入落到“活动标签的覆盖”而不是一份共享对象，供 T-0066 接管切换语义（Q-T49-5）。
   - 不改 `EditorMenu` 的版面，不新增 Tab 的 `EditorMenu` 项；`EditorMenu` 的 per-tab 交互与验收写入 **T-0066**。

4. **文档**
   - `ui/README.md`：新页面、入口、testTag 约定。
   - `platform/settings/README.md`：设置页是唯一全局写入入口，`EditorMenu` 不写。
   - `architecture.md` §3.6：补充“设置页经 `SettingsRepository` 写全局层，运行时合并见 ADR-0008”。
   - `CHANGELOG.md`：用户可见（新增设置页；设置跨重启保留）。
   - `.agents/tasks/backlog.md`：T-0049 状态/链接；T-0066 的边界说明。

### 不包含

- 主题的**应用**与主题选择控件（T-0050：浅/深色板、跟随系统、`MaterialTheme` 驱动）。本任务不显示“改了没效果”的主题项（Q-T49-3）。
- 字体打包与字体选择（Q27：M2 只有 `monospace`）。
- `EditorMenu` 的 per-tab 会话 UI、标签切换/新建/恢复/关闭时的设置应用时序与验收（T-0066）。
- 换行符显示（LF/CRLF，T-0009 遗留）与智能 HOME（T-0029 Q-T29-3 遗留）：已移出到 **T-0067**（backlog §4.5）；本任务只负责设置页自身的开关。
- 工作区设置层（M3 的 `.rcode/settings.toml`）、`.editorconfig`、按语言的设置、设置导入/导出/云同步。
- 自动保存间隔设置（Q-T48-2：保持 `DraftAutosaveController` 常量）。
- 新增依赖（尤其 `navigation-compose`，需 `workflow.md` §4 审批）、修改 `AndroidManifest.xml`/权限/包名/签名。
- 修改 DataStore 的既有键、默认值或文件格式（新增键属 T-0067）。
- Rust、FFI、`core/` 的任何改动。

## 测试方案

- **JVM**（`./gradlew :app:testDebugUnitTest`）
  - `SettingsMergeTest`：默认/全局/覆盖的优先级；只取持久子集并保留 `wrapColumns`/`wrapBuilding`/`installedTabWidth`；空覆盖等于全局；越界字号、`tabWidth=0/9`、未知枚举回退（复用 `PersistedSettings`）；纯函数无 Android 依赖。
  - `MainViewModelSettingsTest`（假 `SettingsRepository` + 假 session）：
    - 设置页状态等于**全局值**，即使活动标签对该键有覆盖；
    - 设置页写入只调用对应 setter（`setTextSizeSp` / `setLineNumbers` / `setSoftWrap` / `setTabWidth` / `setSoftTabs`），不写其它键；
    - 无覆盖的键随全局 Flow 更新，有覆盖的键保持不变；
    - `tabWidth` 变化触发一次 `requestTabWidth`（幂等、不重复安装）；`softWrap` 变化走既有列宽路径（关闭时 `requestWrapColumns(0)`）；
    - `EditorMenu` 路径的 `writeCalls` 不增加（延续 T-0064 断言）；
    - 覆盖只存内存：不接触草稿/快照（用假实现断言无调用）。
  - 既有 458 例不回归。
- **仪器（编译必须通过；有设备再执行）**
  - `SettingsPageInstrumentedTest`（`createAndroidComposeRule<MainActivity>`）：`MoreMenu → Settings` 打开；改字号/行号/软换行/Tab 宽度；返回编辑器；旋转后仍在设置页且值保持；“当前标签有临时修改”提示出现；断言全部走 testTag + 资源字符串，不依赖设备语言。
  - `SettingsPersistenceInstrumentedTest`（T-0048 已有）继续编译。
- **手动（真机，Q32 恢复后）**
  - M2-A2：设置页改字号/行号/软换行/Tab → 杀进程 → 重启仍生效。
  - `EditorMenu` 改字号 → 杀进程 → 回到全局值，且 DataStore 未被写入（可用日志或 `adb` 检查文件 mtime）。
  - 软换行开启/关闭、Tab 宽度 1/8、字号 8/32 边界下编辑区几何正确；多标签场景留给 T-0066。
- **静态检查**：`./gradlew :app:ktlintCheck`、`./gradlew :app:assembleDebug`。
- **不涉及**：`cargo fmt/clippy/test`（无 Rust 改动）、Criterion/Macrobenchmark（无热路径；启动只多一次异步 Flow 首值）。

涉及文件（预估）：
`state/SettingsMerge.kt`（新）、`state/TabSettingsOverrides.kt`（新）、`state/MainViewModel.kt`、
`ui/SettingsScreen.kt`（新）、`ui/MainScreen.kt`、`ui/MoreMenu.kt`、`MainActivity.kt`（仅当页面状态放 Activity）、
`res/values/strings.xml`、`res/values-zh-rCN/strings.xml`、
测试 `test/.../state/SettingsMergeTest.kt`、`MainViewModelSettingsTest.kt`、`androidTest/.../SettingsPageInstrumentedTest.kt`、
`ui/README.md`、`platform/settings/README.md`、`.agents/architecture.md`、`CHANGELOG.md`、`.agents/tasks/backlog.md`。

## 待确认/已确认

- [x] **Q-T49-0 任务边界**：按 `backlog.md` §4.5 T-0049 与 ADR-0008 §2：设置页只读写全局层；`EditorMenu` 保持会话层、只改内存；合并基础设施在 T-0049，per-tab 切换时序与验收在 T-0066。
- [x] **Q-T49-1 设置页的导航形态**
  - 引入 `navigation-compose`。
- [x] **Q-T49-2 字体控件**
  - 显示一个**只读**行（值 `monospace` + 说明“M2 仅支持系统等宽字体”），不提供选择器，避免出现无效果的交互。
- [x] **Q-T49-3 主题控件的归属**
  - T-0049 **不做**主题项，主题选择器与生效一起在 T-0050 交付（避免“选了没反应”）。
- [x] **Q-T49-4 换行符显示与智能 HOME 是否留在本任务**（2026-12-10 人类裁决）
  - [x] **已裁决：移出到 T-0067**。T-0049 不含 `show_line_endings` / `smart_home` 键，也不建状态栏/行尾标记；T-0067 在 `backlog.md` §4.5（T-0066 之后）承接键、行为与展示位（EOL 的写入格式切换仍归 T-0054）。
- [x] **Q-T49-5 会话覆盖实现到哪一步**
  - [x] 推荐：本任务实现纯 `merge` + 按 `tabId` 的覆盖容器 + **活动标签**路由；`EditorMenu` 在活动标签上的行为与现状等价；切换/新建/恢复/关闭标签的应用与验收全部 T-0066（ADR-0008 §3 要求 T-0049 提供合并基础设施，但不要求切换时序）。
  - [ ] 备选：本任务完全不碰 `EditorMenu`，继续一份全局共享的内存状态；T-0066 再一次性改造。代价：T-0049 的 `merge` 只被设置页路径使用，合并基础设施缺少真实消费者，T-0066 的改动面变大。
- [x] **Q-T49-6 控件形态**
  - 字号用 左右步进按钮 + 值文案（`%1$d sp`，复用现有字符串，与 EditorMenu 中的字号控件一致）；Tab 宽度用 1..8 的步进或分段按钮 + “空格制表符” `Switch`。
- [x] **Q-T49-7 页面布局**
  - 分组小标题 + 分类多页，搜索按钮预留
  - 小标题1: 核心设置
    - 应用设置: 应用行为与快捷工具（预留）
    - 编辑器设置: 字体、Tab 和编辑器显示
  - 小标题2: 自定义
    - 主题: 应用主题、对比度和自定义颜色（为 T-0050 预留）
  - 小标题3: 关于 Rcode
    - 关于: Version x.x.x（预留）
  - 小标题4: 维护
    - 备份 & 恢复: 导出或恢复设置（预留）
    - 编辑 settings.toml: 直接编辑设置文件（预留）
    - 恢复默认设置: 将 Rcode 重置为默认设置
  - 本任务主要做 编辑器设置页，其他 UI 为之后预留
  - 编辑器设置页布局
  - 小标题1: 文本与布局
    - 字体: 选择编辑器字体
    - 字号: 设置编辑器字体大小
    - 行高: 调整行间距
    - 行末自动换行（软换行）: 在编辑器中自动换行长行
  - 小标题2: 编辑
    - 空格制表符（soft_tab）: 使用空格代替 Tab 字符
    - 制表符宽度: 设置 Tab 等效空格数
    - 保存时自动格式化: 保存文件时自动格式化代码 （预留 UI，格式化后续实现）
  - 小标题3: 指示线与标记
    - 显示行号: 在边栏显示行号
    - 相对行号: 显示相对行号（预留）
    - 突出显示空格符: 显示可见的空白字符和换行标记（预留）
    - 缩进指示线: 显示缩进指示线（预留）
    - 彩虹括号: 按嵌套深度为括号着色（预留）
- [x] **Q-T49-8 无设备时的验收口径**
  - JVM 全绿 + 仪器测试编译通过 + `:app:assembleDebug` 通过；M2-A2 手测与 M2-A3 设置页用例的设备执行记阻塞，不声称通过（与 T-0048/T-0062/T-0064 一致）。
- [x] **Q-T49-9 不新增依赖**：页面与合并逻辑只用现有 Compose + `SettingsRepository` + Kotlin 标准库；`navigation-compose` 只有在 Q-T49-1 明确批准后才引入。

## 验收标准

- [x] **V1 合并与分层**：`merge(defaults, global, tabOverrides)` 有 JVM 单测覆盖优先级、持久子集、运行时字段保留与非法值回退；会话覆盖只存内存，不写 DataStore/草稿/快照。
- [x] **V2 设置页绑定全局层**：页面显示的是全局值；活动标签有覆盖时页面仍显示全局值并给出“当前标签有临时修改”提示；页面写入只调用对应 setter，一次操作只改一个键。
- [x] **V3 `EditorMenu` 不写全局**：`EditorMenu` 的修改只影响当前标签的内存状态，`SettingsRepository` 的 setter 调用次数为 0（假仓库断言 + ADR-0008 §2）。
- [ ] **V4 全局值跨进程保留**：M2-A2 手测（设置页改全局值 → 杀进程 → 重开）**无设备，记阻塞**（Q32）；存储层由 T-0048 的 JVM 持久化测试与 T-0049 的 Flow 接线保证。
- [x] **V5 控件行为正确**：字号 8/14/32、行号、软换行、Tab 宽度 1/4/8、空格制表符的全局值与活动标签有效值一致；`tabWidth` 变化后已有 `\t` 的显示宽度复用 T-0064 的 `requestTabWidth()` 路径；切换设置不改变文档字节/`version`/撤销栈/`dirty` 由 `MainViewModelSettingsTest` 与 T-0064 既有用例覆盖。
- [x] **V6 入口与页面生命周期**：`MoreMenu → Settings` 覆盖层、系统返回/关闭、旋转保持页面与值均已实现，`SettingsPageInstrumentedTest` 覆盖；覆盖期间 `MainViewModel.setEditorInputSuppressed(true)` 让下层 `EditorView` 放弃焦点并屏蔽硬件键/IME（见交接记录“审查修复”）；**设备执行记阻塞**（Q32）。编辑器始终留在 composition 下层，不重建 `AndroidView`。
- [x] **V7 文案、无障碍与命名**：所有可见文案来自 `strings.xml`（英文 + 简体中文），无硬编码字符串；控件有 `testTag` 与语义（开关整行 `toggleable`，字号值可读出）；testTag 常量登记在 `ui/README.md`。
- [x] **V8 UI 测试**：`SettingsPageInstrumentedTest` 已新增且 `:app:compileDebugAndroidTestKotlin` 通过；**有设备时执行记阻塞**；既有 Compose 测试编译不回归。
- [x] **V9 范围与检查**：`git diff --stat main...HEAD` 不含 `core/`、`AndroidManifest.xml`（原先夹带的 `rcode-ffi::ping` 契约变更已拆到 `feat/ffi-ping-version-display`，见交接记录）；`gradle/libs.versions.toml` 的改动是 Q-T49-1 已批准并的人类批准新增依赖 `navigation-compose`；未改 T-0048 的既有键/默认值；`ktlintCheck`、`testDebugUnitTest`、`assembleDebug`、`compileDebugAndroidTestKotlin` 全部通过，命令与结果见交接记录；`CHANGELOG.md` 已更新。
- [x] **V10 完成定义**：按 `conventions.md` §7 逐项自检；无 Rust 改动，不涉及 `cargo`；**无设备，未做 UI 实机验证/截图**（Q32），已用 JVM 测试、仪器测试编译与 `assembleDebug` 代替并明确标注。

## 计划

1. 纯合并层：新增 `state/SettingsOverrides.kt`（不可变覆盖值 + 按键清除）与 `state/SettingsMerge.kt`（`merge(defaults, global, overrides)`、投影到 `EditorViewSettings` 且保留运行时字段）；先写 `SettingsMergeTest` 红测。
2. 会话覆盖容器：`state/TabSettingsOverrides.kt`（按 `tabId` 的 `StateFlow`，只存内存，关闭标签可释放）+ JVM 单测。
3. `MainViewModel` 接线：全键全局 `Flow` → 活动标签合并 → `_editorViewSettings`；设置页写入只调用对应 setter；`tabWidth` 变化走 `requestTabWidth()`、软换行关闭走 `requestWrapColumns(0)`；新增 `MainViewModelSettingsTest` 并保住 T-0064 的 `writeCalls == 0` 断言。
4. 设置页 UI：入口（`MoreMenu → Settings`）、返回、旋转保持；按 Q-T49-7 的分组与编辑器设置页（仅列出的持久键可交互，其余为预留禁用行）；`strings.xml` × 2、testTag。
5. 仪器测试 `SettingsPageInstrumentedTest`（编译通过，设备执行记阻塞）。
6. 文档：`ui/README.md`、`platform/settings/README.md`、`architecture.md` §3.6、`CHANGELOG.md`、`backlog.md`。
7. DoD：`ktlintCheck`、`testDebugUnitTest`、`assembleDebug`、`compileDebugAndroidTestKotlin`，更新交接记录。

## 阻塞

- **无真机/模拟器（Q32）**：M2-A2 手测与 `SettingsPageInstrumentedTest` 的设备执行无法完成；只能保证 JVM 测试全绿与仪器测试编译通过。不阻塞 JVM 与 UI 代码的评审，但 M2-A2 在设备上验证前不能判定完成。
- **新增依赖需在 PR/审查中复核**：`androidx.navigation:navigation-compose:2.9.8`（Q-T49-1 已确认、人类在本轮对话批准联网添加）。`conventions.md` §6 检查：Apache-2.0（与项目兼容）；AndroidX Navigation 持续维护；只增加 JVM/Android 库，无 NDK 体积；替代方案是手写页面状态 + `BackHandler`（实现更少，但 Q-T49-1 选择标准导航栈）；不增加 FFI/线程复杂度。
- 未发现其它技术阻塞：无 Rust/FFI/权限改动；换行符显示与智能 HOME 已移出到 T-0067。

## 交接记录

- 日期：2026-12-10 09:50（起草，规划 agent）
- 分支：`docs/m2-t49-settings-page-task`
- 已完成：核对 `MoreMenu` 的 Settings 占位实现与 `MoreMenuButton` 签名、`MainScreen` 顶栏与单页面结构、`MainActivity` 无导航宿主、`libs.versions.toml` 无 `navigation-compose`、`MainViewModel` 的设置入口与 `observeTabSettings`/`requestTabWidth`/`requestWrapColumns`、`EditorViewSettings` 的持久/运行时字段划分、T-0048 的键表与 README 消费任务列、T-0064 的全局基线测试（`writeCalls == 0`）、ADR-0008 的分层与验收口径、Q27/Q28/Q32 与既有仪器测试模式。
- 未完成：未领取；未改任何代码、未新增依赖。
- 测试结果：未运行（只有文档改动）。
- 下一步建议：
  1. 实现 agent 创建 `feat/m2-t49-settings-page`，按“包含”顺序实现，先写 `SettingsMergeTest` 再接线。
  2. 实现完成并通过 JVM/编译检查后，再开始 T-0066（会话层按标签隔离）；T-0066 不得重复实现本任务的 `merge`。
  3. T-0067（换行符显示与智能 HOME）需先新增存储键，排在 T-0049 之后。

- 日期：2026-12-10（实现，deepseek-v4p1-flash-1017 <high>）
- 分支：`feat/m2-t49-settings-page`；提交 `6355795`（领取）、`1353388`（合并/覆盖/接线）、`4538667`（设置页内容与文案）、`3a395f2`（`navigation-compose` 覆盖层与仪器测试），后续文档提交见分支 HEAD。
- 已完成：
  - `state/SettingsOverrides.kt`（每标签可空覆盖 + 按键清除）、`state/SettingsMerge.kt`（`merge(defaults, global, overrides)` + `applyTo` 保留 `wrapColumns`/`wrapBuilding`/`installedTabWidth`）、`state/TabSettingsOverrides.kt`（按 `tabId` 的 `StateFlow`，只存内存，关闭标签释放）。
  - `MainViewModel`：收集全键全局 `Flow` 到 `persistedSettings`；`combine(global, overrides, activeTabId)` 合并活动标签并 `distinctUntilChanged`；`tabWidth` 变化调 `requestTabWidth()`，软换行关闭调 `requestWrapColumns(0)`；`EditorMenu` 的 `decrease/increase/setTextSizeSp/setLineNumbers/setSoftWrap` 只写当前标签覆盖；新增 `setGlobal*` 五个设置页写入（逐键 setter、失败只记日志、不乐观更新）；`closeTab` 释放覆盖。
  - 设置页：`SettingsHomeScreen` + `EditorSettingsScreen`（Q-T49-7 分组；可交互键：字号 8..32、行号、软换行、Tab 宽度 1..8、空格制表符；其余为禁用预留行；`monospace` 只读；临时覆盖提示），中英文案与 testTag，`MoreMenu → Settings` 入口。
  - 导航：`SettingsRoute.kt` 用 `navigation-compose:2.9.8` 的 `NavHost` 承载 `settings` / `settings/editor`，在 `MainActivity` 中以 `Box` 覆盖在 `MainScreen` 之上，编辑器不离开 composition；`BackHandler` 在首页关闭覆盖层、子页返回首页；`rememberSaveable` 保持页面状态。
  - 2026-12-10 复查反馈：`NavHost` 默认 700 ms 渐隐改为 150/300 ms（人类后续调到 300 ms）；给 `NavHost` 补 `Modifier.fillMaxSize()`，保证目标页拿到有界高度（否则 `verticalScroll` 视口等于内容高度，设置页无法滚动）；触控穿透拦截改为页面背后的一块全屏 `Box`（只在页面自身没有 pointer input 的位置命中），不再干扰滚动/行点击；新增 `theEditorSettingsPageScrollsToTheLastGroup` 回归用例（编译通过，设备执行记阻塞）。
  - 2026-12-10 第二次复查：设置页切换时能看到底下编辑器。原因是 `NavHost` 对目标页做 alpha 渐隐，页面 Surface 半透明时直接与下层 `MainScreen` 混合。在 `MainActivity` 的覆盖层外包一层不透明 `Surface(fillMaxSize)` 作为背景后，渐隐只会在主题 surface 色上发生，不再透出编辑器；并同步修复人类提交 `f74cc53` 重命名 `settings_*` 字符串后遗留的 `EditorSettingsMenuTest` / `SettingsPageInstrumentedTest` 编译引用。
  - 文档：`ui/README.md`、`platform/settings/README.md`、`architecture.md` §3.6、`CHANGELOG.md`、`backlog.md`（T-0049 状态、T-0066 边界、T-0068 新 chore）。
- 测试结果（本机，2026-12-10）：
  - `./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`（63 tasks，约 42 s；其中 `buildCore` 为 UP-TO-DATE，未改 Rust）。
  - `:app:testDebugUnitTest` → **503 个 testcase，0 failures / 0 errors**（新增 `SettingsMergeTest`、`TabSettingsOverridesTest`、`MainViewModelSettingsTest`；既有 T-0064 的 `writeCalls == 0` 断言仍通过）。
  - `:app:compileDebugAndroidTestKotlin` → 通过（`SettingsPageInstrumentedTest` 6 个用例仅编译，未在设备执行，Q32）。
  - `git diff --stat main...HEAD`：18 文件，+1885/−49；不含 `core/`、`AndroidManifest.xml`；`libs.versions.toml` 仅新增 Q-T49-1 批准的 `navigation-compose`。改动量超过 `conventions.md` §1 的约 400 行建议，原因是本任务同时包含合并层、两个页面、状态接线、文案与三组测试，且已按任务单批准的范围执行；未做无关重构。
- 未完成/阻塞：
  - V4 M2-A2 手测、V6/V8 的 `SettingsPageInstrumentedTest` 设备执行、V10 的 UI 实机截图：**无设备（Q32），记阻塞，不声称通过**。
  - 真机复测时重点：`MoreMenu → Settings` 打开/返回、旋转后仍停在编辑器设置页、字号/行号/软换行/Tab 立即生效、杀进程后全局值保留且 `EditorMenu` 临时值回到全局。
- 发现（不在本任务修复，已登记）：`EditorSettingsMenuTest` 仍假设行号默认关闭，与 `0337fb6` 起的默认 `true` 矛盾；已建 **T-0068**（只改测试断言）。
- 下一步建议：
  1. 审查 `MainViewModel` 的合并/写路径与覆盖层结构；如认可，将任务单状态从 Review 推进到 Done 并合入 `main`。
  2. T-0066 直接复用 `SettingsMerge` / `TabSettingsOverrides`，补齐切换/新建/恢复/关闭标签的时序、UI 与验收；不要重复实现合并。
  3. 有设备后执行 `SettingsPageInstrumentedTest` 与 M2-A2 手测，再关闭 V4/V6/V8/V10 的阻塞项。
  4. T-0068 在 T-0066 之前或同时修复，避免设备测试被过时断言干扰。

- 日期：2026-12-10 14:10（第二次审查与修复，deepseek-v4p1-flash-1017 <high>）
- 分支：`feat/m2-t49-settings-page`
- P1（范围）：人类提交 `14d77c9`（`MoreMenu`/About 的版本展示 + `rcode-ffi::ping` 改为返回裸版本号）已整条移到新分支 **`feat/ffi-ping-version-display`**（基于 `5b4d6dd`），本分支重置到 `5b4d6dd`，因此 `main...HEAD` 重新不含 `core/`。待 T-0049 合入 `main` 后由人类手动合入该分支；合入时注意它与 `MoreMenu.kt` / `SettingsScreen.kt` 有交叉，且必须同步 `CorePingInstrumentedTest`（仍断言 `"rcode-core 0.1.0"`）、`CoreBridge.kt` 与 `rcode-ffi/src/lib.rs:39` 的 KDoc，并补 `cargo` 检查。
- 本轮修复（按审查意见）：
  - **P2 覆盖层焦点**：新增 `EditorViewport.setInputSuppressed()`（默认空实现）与 `MainViewModel.setEditorInputSuppressed()`；`SettingsRoute` 用 `DisposableEffect` 在打开时抑制、在关闭时释放。`EditorView` 抑制时 `clearFocus()`、屏蔽 `handleHardwareKey` 与 `showKeyboard()`，`onAttachedToWindow` 的 `post{ requestFocus(); showKeyboard() }` 也加守卫（旋转后不会把焦点/IME 抢回覆盖层）。释放时先 `requestFocus()` 再落标志，`onFocusChanged` 不会弹键盘（Q-T15-3）；`attachEditorViewport` 会用 VM 里的标志重新抑制新建的视图。
  - **`A±` 基准**：`decrease/increaseTextSize` 的基准由异步合并值改为 `persistedSettings`，与合并输入同源。
  - **步进丢步**：新增 `stepGlobalTextSizeSp()` / `stepGlobalTabWidth()`（页面改调步进），`MainViewModel` 用 `pendingTextSizeSp` / `pendingTabWidth` 记录未回显的写入；全局 `Flow` 回显后清空，写入失败时按值清除。页面仍只显示 Flow 值（不做乐观展示）。
  - **重复安装**：`requestWrapColumns` / `requestTabWidth` 增加按 `tabId`+值的 in-flight 去重（`pendingWrapRequest` / `pendingTabWidthRequest`），合并与编辑器视图在同一帧的重复请求不再启动第二次 Rust 重建；失败/完成后清除，重试路径仍可重新登记。
  - **全局 Flow 终止**：`observeSettings` 改成 `while` 循环重新收集，并在收集结束后隔 1 s 重读，避免 T-0048 的 `catch` 发一次默认值后流程结束导致设置页永久冻结。
  - **测试**：`MainViewModelSettingsTest` 新增 5 例（Edit 菜单基于全局值、字号/Tab 宽度连点累加、写入失败后 pending 复位、设置页不产生会话覆盖），假仓库改为记录写入值并可模拟失败；`TabSettingsOverridesTest` 的 “emits every change” 改为真实收集 `StateFlow` 并断言 4 次快照（原先只读了一次 `.value`）。
  - **文档**：`SettingsMerge.merge` 的 `defaults` 参数 KDoc 改为“全局层未发出时整体作为基线”；`ui/README.md`、`architecture.md` §3.6、`CHANGELOG.md` 补充覆盖层输入抑制与步进行为。
- 测试结果（本机，2026-12-10）：
  - `./gradlew --offline :app:testDebugUnitTest :app:ktlintCheck` → 成功；`:app:testDebugUnitTest` **508 个 testcase，0 failures / 0 errors**（503 + 新增 5）。
  - `./gradlew --offline :app:ktlintCheck :app:assembleDebug :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`（58 tasks）。
  - `git diff --stat main...HEAD` 已不含 `core/`；设备用例仍为**仅编译**（Q32）。
- 仍阻塞：V4 / V6 的实机验证（含新增的焦点抑制：硬件键盘、IME、旋转）仍需设备；`SettingsPageInstrumentedTest` 未加焦点断言（无法在无设备环境验证）。
