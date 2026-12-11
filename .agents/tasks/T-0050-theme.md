# 任务：主题（浅色/深色 + 跟随系统）

- **ID**：T-0050
- **里程碑**：M2（`roadmap.md` §M2“主题”，验收 M2-A2）
- **类型**：feat
- **状态**：Review（实现完成；V2 对比度例外待人类确认，设备项阻塞 Q32）
- **负责人**：deepseek-v4p1-flash-1017 <high>
- **分支**：`feat/m2-t50-theme`（已创建，尚无提交）
- **依赖**：T-0048（Reviewed：`theme_mode` 键已存在，默认 `system`）、T-0049（Done：设置页、`SettingsRoute`、`persistedSettings` Flow、`SettingsMerge` 已含 `themeMode`）、Q28（浅/深两套手写色板 + 跟随系统；不做 VS Code 主题导入）、ADR-0008（主题遵守默认 → 全局 → 会话分层）、T-0020（“对比度待人类确认”遗留）、T-0031 / T-0035（选区、光标、手柄、行号槽在深色下的可见性）；反向被后续“自定义颜色/主题导入”（未排期，需新 ADR）依赖
- **涉及模块**：`ui/theme`（两套色板 + 主题解析 + Material 配色）、`ui`（`MainActivity`、`MainScreen`、`SettingsScreen`、`SettingsRoute`、`strings.xml` × 2）、`state`（`MainViewModel` 新增主题写入）、`editor`（`EditorView` 颜色更新入口）、`res`（平台主题 `values/`、`values-night/`、`AndroidManifest.xml` 的 `android:theme`）、测试、文档；**不改 Rust / FFI / 存储格式**
- **相关 skill**：kotlin-compose-ui、editor-rendering、testing-qa

## 背景

M2-A2 要求“所有设置（字号、字体、行号、软换行、Tab、主题）重启后保留”，`roadmap.md` §M2 的“主题（浅色/深色，至少 2 套）”至今没有交付。当前状态：

- 只有**一套浅色**：`SyntaxColors` 的 18 个类目 + `EditorColors` + `ActionBarColors` 全部写死浅色值（`ui/theme/*.kt`），`ui/MainScreen.kt:836` 的 `editorColors()` 从 `MaterialTheme.colorScheme` 推导背景/文字/光标/选区，语法色板固定浅色。
- `MainActivity.kt:65` 直接 `MaterialTheme { … }`，无深浅判定；`AndroidManifest.xml:8` 的 `android:theme="@android:style/Theme.Material.Light.NoActionBar"` 把**启动窗口**也固定成浅色，深色系统下冷启动会闪白。
- `theme_mode` 存储键已由 T-0048 交付（`system` / `light` / `dark`，未知值回退 `system`），T-0049 的 `SettingsMerge` 已把它纳入合并，但**没有消费方**：没有任何代码读取它、没有选择控件、`MainViewModel` 也没有 `setGlobalThemeMode`。
- 设置首页的“主题”行是**禁用占位**（`SettingsScreen.kt:90-93`，Q-T49-3 明确主题项与生效一起在 T-0050 交付），文案 `settings_theme_summary` 仍写着“应用主题、对比度和自定义颜色”。
- `EditorView` 的 `colors` 是**构造参数**（`EditorView.kt:70`），且 `syntaxPaints` 只在构造与字号变化时重建（`:3593`），背景色只在构造时 `setBackgroundColor`（`:447`）——换主题必须新增显式更新入口，否则只能重建视图（会丢视口/IME 状态）。
- 遗留样式：T-0020 交接记录了“对比度待人类确认”；`ActionBarColors` 的 KDoc 明确写着 `SelectedAction`/`DirtyDot` 是浅色值，“M2 的 theme work 应把它变成 scheme token”。

相关目标：G1（原生体验）、G5（可被 agent 持续开发的小任务）。

## 现状与约束（2026-12-11 对照 `df46282` 核对，实现前必读）

### 1. 主题相关文件与入口

- `ui/theme/SyntaxColors.kt`：18 个类目 + `fallback` + `other`（默认等于 `fallback`），`colorFor(kind)` 对 `HighlightKind` **穷举**，新增类目会编译失败。
- `ui/theme/EditorColors.kt`：`background` / `text` / `caret` / `composingUnderline` / `selection`（已含 alpha，24%–32%）/ `lineNumber` / `syntax`。
- `ui/theme/ActionBarColors.kt`：`selected`（写死 `#4386F1`）、`disabled`（`onSurface` 38%）、`dirtyDot`（写死 `#FFB300`），由 `actionBarColors()` 从 `MaterialTheme` 解析。
- `ui/MainScreen.kt`：`:157` `val editorColors = editorColors()`；`:426` 传给 `EditorView(...)` 构造；`:455` `update` 里 `view.applySettings(editorViewSettings)`；`:836` `editorColors()` 从 scheme 推导；`:1171` 脏点用 `actionBarColors().dirtyDot`。
- `ui/BottomActionBar.kt`：`:105` 背景 `surfaceContainerLowest`；`:81` 按钮选中色来自 `ActionBarColors.selected`。
- `MainActivity.kt:65`：`MaterialTheme {}`；`SettingsRoute` 的覆盖层 `Surface` 在其内部，主题变化会一并生效。
- `state/PersistedSettings.kt:105-123`：`ThemeMode`（`SYSTEM`/`LIGHT`/`DARK`，`wireValue`，`fromWire` 回退 `DEFAULT = SYSTEM`）。
- `state/SettingsRepository.kt:44`：`setThemeMode(mode)` 已存在；`platform/settings/README.md:41` 的“消费任务”列已写 T-0050。
- `state/MainViewModel.kt:221` `persistedSettings: StateFlow<PersistedSettings>` 已公开；`:916-953` 是其余五个 `setGlobal*`，**没有** 主题写入。

### 2. 设置页与导航

- `SettingsRoute.kt` 只有 `settings` / `settings/editor` 两个路由，`NavHost` 在 `MainActivity` 的覆盖层里；主题页应加 `settings/theme` 并复用 `SettingsScaffold` / `SettingsNavigationRow` / 分组标题 / `BackHandler`。
- `SettingsHomeScreen` 的“主题”行目前是 `SettingsPlaceholderRow`（不可点）。改成 `SettingsNavigationRow` 后必须同步 `settings_theme_summary` 文案（现在承诺了没有交付的“对比度和自定义颜色”）。
- `ui/README.md` 登记 testTag 约定与页面清单，新增页面/常量必须同步。

### 3. 编辑器颜色的应用路径（本任务的核心风险）

- `EditorView.colors` 是 `private val`，只在构造时读取：背景（`:447`）、文字/行号/光标/输入法下划线/选区/手柄（`:111-150` 的 paints）、滚动条（`:190`）、18 个语法 paint（`:3593`）。
- 唯一的重建钩子是 `createSyntaxPaints()`，目前由字号变化触发；`invalidateAll()`（`:3372`）只清布局缓存。
- 因此必须新增 `setColors(EditorColors)`：值未变直接返回；变了则重建 text/caret/handle/selection/syntax paints、重设背景色、`invalidateAll()`。**不得**重建 `EditorView`（`attachEditorViewport` 的视口恢复不覆盖 IME 组合态，重建会打断输入并丢滚动位置）。
- `MainScreen` 的 `editorColors()` 是 `@Composable`，颜色应来自新的主题层（CompositionLocal 或参数），并在 `AndroidView.update` 中对比后调用 `view.setColors(...)`——`update` 在 `applySettings` 之前/之后都可，但不要每帧调用（data class 相等判断即可）。

### 4. 设备与测试设施

- `adb devices` 为空（Q32）：仪器测试只保证 `:app:compileDebugAndroidTestKotlin` 通过；M2-A2 的主题项手测与深色截图**记阻塞，不得声称通过**。
- 可复用模式：`SettingsPageInstrumentedTest`（T-0049，testTag + 资源字符串，与设备语言无关）；`EditorSettingsInstrumentedTest`（构造 `EditorColors` 直接断言绘制行为）；纯 JVM 测试可覆盖色板完整性与对比度计算。

## 范围

### 包含

1. **两套手写色板（纯逻辑，JVM 可测）**
   - 新增 `ui/theme/ThemePalettes.kt`（或 `ThemeScheme.kt`）：`LightEditorColors` / `DarkEditorColors`，各自包含完整的 `EditorColors`（背景、正文、光标、输入法下划线、选区 alpha、行号、`SyntaxColors` 18 类 + `fallback`/`other`）与 `ActionBarColors`（`selected`、`disabled`、`dirtyDot`）。
   - 深色下 `selection` 仍按 Q-T31-3 的 24%–32% alpha 从主色推导；`caret`/手柄、`composingUnderline`、`lineNumber`、滚动条、脏点在深色背景上必须可辨（数值由实现给定并在任务交接记录中列出）。
   - `ActionBarColors` 去掉写死浅色常量：`selected`/`dirtyDot` 改为按主题取值（KDoc 里的 M2 待办在此关闭）。
   - `SyntaxColors` 的 `DEFAULT_FALLBACK` 只保留为浅色默认；深色色板必须显式传自己的 `fallback` 并等于 `EditorColors.text`。

2. **主题解析与 Compose 主题**
   - 纯函数（如 `resolveDarkTheme(mode: ThemeMode, systemInDarkTheme: Boolean): Boolean`）：`SYSTEM` 跟随系统，`LIGHT`/`DARK` 强制；JVM 单测覆盖三种取值与未知回退。
   - 新增 `RcodeTheme(darkTheme: Boolean, content)`：`MaterialTheme(colorScheme = if (dark) darkColorScheme(…) else lightColorScheme(…))`（手写 scheme，不用 dynamic color/Q28），并通过 `CompositionLocal`（如 `LocalEditorColors`、`LocalActionBarColors`）暴露色板。
   - `MainActivity` 用 `collectAsStateWithLifecycle` 订阅 `viewModel.persistedSettings` 的 `themeMode` 与 `isSystemInDarkTheme()`，替换裸 `MaterialTheme`；系统深浅变化（配置变更）即时重组，编辑器不重建。
   - `MainScreen` / `BottomActionBar` / `SelectionMenu` 的背景与选中色全部改从色板取；`ui/theme` 仍是唯一颜色来源，页面里不新增硬编码色值。

3. **编辑器颜色更新**
   - `EditorView` 新增 `setColors(EditorColors)`（幂等、重建 paints、重设背景、`invalidateAll()`，不触发 Rust 调用、不改文档/选区/视口）。
   - `MainScreen` 的 `AndroidView.update` 中调用；`editorColors()` 从 `LocalEditorColors` 读取，不再在页面内从 scheme 推导。
   - 换主题不重算语法高亮：span 与 `highlightVersion` 不变，只重绘。

4. **设置页主题页**
   - 设置首页“主题”行改为可点击导航 → `settings/theme`；主题页三选一（跟随系统 / 浅色 / 深色），复用 T-0049 的行样式与 `testTag` 约定；选择即写 `SettingsRepository.setThemeMode`（新增 `MainViewModel.setGlobalThemeMode`，只写这一个键）。
   - 单选状态显示**全局层**值（ADR-0008 §2），不读会话覆盖；`EditorMenu` **不**增加主题项。
   - 中英文案：`settings_theme_summary` 改成只描述实际交付的能力；主题页标题/三个选项/说明进 `strings.xml` × 2。

5. **系统栏与启动窗口**
   - 新增 `res/values/themes.xml`（`RcodeTheme`，继承 `android:style/Theme.Material.Light.NoActionBar`）与 `res/values-night/themes.xml`（继承 `android:style/Theme.Material.NoActionBar`），`AndroidManifest.xml` 的 `android:theme` 改指 `@style/RcodeTheme`，让冷启动窗口背景跟随系统深浅（不改权限/包名/签名）。
   - 运行时的“浅色/深色”覆盖：用 `WindowInsetsControllerCompat`（activity 已带，无需新依赖）在主题变化时设置状态栏/导航栏图标明暗；`targetSdk 36` 已强制 edge-to-edge，不要再用已废弃且无效的 `window.statusBarColor` 改色，背景由 Compose `Surface` 提供。

6. **文档**
   - `ui/README.md`：主题层（色板、`LocalEditorColors`、`setColors`）、新页面与 testTag。
   - `platform/settings/README.md`：`theme_mode` 的消费方从“T-0050”更新为“已接线”。
   - `architecture.md` §3.6 / UI 一段：主题解析与颜色注入路径（Compose → `EditorView.setColors`）。
   - `CHANGELOG.md`：用户可见（新增浅色/深色/跟随系统）。
   - `backlog.md`：T-0050 状态与任务单链接；如拆分 Markdown 字体属性，登记新任务。

### 不包含

- **Markdown 粗体/斜体/删除线/下划线**：已拆出到 **T-0072**（2026-12-11 裁决，`backlog.md` §4.5）。`MarkupEmphasis` 目前把粗体与斜体合并（ADR-0004 §4 已记录的粒度损失），要做字体属性必须扩展 FFI span 的形状（每 span 带 style 位或拆类目）+ 改 Rust 与快照 + 修订 ADR-0004。
- VS Code/TextMate 主题导入、自定义配色编辑、对比度调节开关、Material You dynamic color（Q28：M2 不做）。
- 每个标签不同的主题（主题是全局层，ADR-0008；会话覆盖 `tabOverrides` 不含 `themeMode`）。
- 工作区主题（M3 的 `.rcode/settings.toml`）、按语言/文件类型的配色。
- 字体打包与字体选择（Q27：M2 只有 `monospace`）。
- Rust / FFI / `core/` 的任何改动；存储键、默认值或 DataStore 文件格式的改动。
- 新增依赖（`WindowInsetsControllerCompat` 来自已有的 activity/androidx core）。

## 测试方案

- **JVM**（`./gradlew :app:testDebugUnitTest`）
  - `ThemePalettesTest`：浅/深两套色板对 `HighlightKind.entries` 全部有定义（遍历 `colorFor`，断言不等于 `fallback` 之外的占位、且与浅色值不同）；`syntax.fallback == editor.text`；`selection` alpha 落在 24%–32%；`ActionBarColors` 三字段非透明。
  - `ThemeContrastTest`：按 WCAG 相对亮度公式计算 `text`/每个语法类目对 `background` 的对比度，正文类目 ≥ 4.5:1、非文本（行号、选区、脏点、手柄）≥ 3:1；不满足的类目必须出现在任务单“交接记录”的例外清单里（Q-T50-6）。
  - `ThemeResolutionTest`：`resolveDarkTheme` 对 `SYSTEM`/`LIGHT`/`DARK` × 系统深浅四组输入；未知 wire 值回退 `system`（复用 `PersistedSettingsTest` 已有断言）。
  - `MainViewModelThemeTest`：`setGlobalThemeMode` 只调用 `setThemeMode`，不写其它键、不产生会话覆盖；`persistedSettings` 的 `themeMode` 变化能被观察到（假仓库 + Flow）。
  - 既有 508 例不回归。
- **仪器（编译必须通过；有设备再执行）**
  - `ThemeInstrumentedTest`：`MoreMenu → Settings → Theme` 打开；选“深色”后编辑器背景/正文/语法色切换（用 `EditorView` 暴露的只读快照或截图断言不可行时，用 testTag + `MaterialTheme` 断言）；旋转后仍在主题页且选择保持；切回“跟随系统”。
  - 复用 `SettingsPageInstrumentedTest` 的入口模式；既有 Compose 测试编译不回归。
- **手动（真机，Q32 恢复后）**
  - M2-A2 主题项：设置页选“深色” → 杀进程 → 重启仍是深色；选“跟随系统”后切换系统深浅，应用即时跟随。
  - 深色下复测 M1 手选用例：选区、水滴手柄、光标、行号槽、脏点、滚动条、查找/替换高亮、IME 组合下划线均可见。
  - 深色系统冷启动不闪白；状态栏/导航栏图标明暗正确。
- **静态检查**：`./gradlew :app:ktlintCheck :app:assembleDebug :app:compileDebugAndroidTestKotlin`。
- **不涉及**：`cargo fmt/clippy/test`、Criterion/Macrobenchmark（无 Rust、无热路径；颜色变化只重绘可见行）。

涉及文件（预估）：
`ui/theme/ThemePalettes.kt`（新）、`ui/theme/Theme.kt`（新，`RcodeTheme` + CompositionLocal）、`ui/theme/EditorColors.kt`、`ui/theme/SyntaxColors.kt`、`ui/theme/ActionBarColors.kt`、
`MainActivity.kt`、`ui/MainScreen.kt`、`ui/BottomActionBar.kt`（如选中色）、`editor/EditorView.kt`（`setColors`）、
`ui/SettingsScreen.kt`、`ui/SettingsRoute.kt`、`state/MainViewModel.kt`、
`res/values/strings.xml`、`res/values-zh-rCN/strings.xml`、`res/values/themes.xml`（新）、`res/values-night/themes.xml`（新）、`AndroidManifest.xml`（仅 `android:theme`）、
测试 `test/.../ui/theme/ThemePalettesTest.kt`、`ThemeContrastTest.kt`、`ThemeResolutionTest.kt`、`MainViewModelThemeTest.kt`、`androidTest/.../ThemeInstrumentedTest.kt`、
`ui/README.md`、`platform/settings/README.md`、`.agents/architecture.md`、`CHANGELOG.md`、`.agents/tasks/backlog.md`。

## 待确认/已确认

- [x] **Q-T50-0 主题键与分层**：`theme_mode` 已在 T-0048 交付（默认 `system`），ADR-0008 规定主题属全局层、设置页是唯一写入入口；本任务不新增键、不改默认值。
- [x] **Q-T50-1 Markdown 字体属性是否在本任务**（2026-12-11 人类裁决）
  - [x] **已裁决：拆出 T-0072**（`backlog.md` §4.5），T-0050 不含任何字体属性/FFI 改动。理由：`MarkupEmphasis` 同时覆盖粗体与斜体（ADR-0004 §4），要做样式必须新增 FFI span 字段（style 位）或拆两类目，牵动 `rcode-syntax` 查询映射、`rcode-ffi` 契约、Kotlin `HighlightKind`、快照与 ADR-0004 修订；与“两套色板 + 主题接线”是两套验收，合并会让 T-0050 远超 `conventions.md` §1 的约 400 行。Q28 的“进 M2”由 T-0072 在 T-0050 之后承接。
  - [ ] 备选（未采纳）：全部放进 T-0050。
- [x] **Q-T50-2 主题页形态与入口**
  - 设置首页“主题”行改为可点导航，打开 `settings/theme`，页面内三个单选项（跟随系统 / 浅色 / 深色）**；同时把 `settings_theme_summary` 从“应用主题、对比度和自定义颜色”改为只描述深浅与跟随系统（“自定义颜色/对比度”留作 M3 的禁用占位行）。
- [x] **Q-T50-3 深色配色来源**（阻塞 Ready）
  - 手写深色色板，`MaterialTheme` 用 `darkColorScheme(...)` 手写覆盖（Q28），不引入 dynamic color**；语法色在深背景上重新取值（不直接复用浅色），保证 18 类可区分。
- [x] **Q-T50-4 状态栏/启动窗口方案**
  - 新增 `values/themes.xml` + `values-night/themes.xml` 的平台主题并改 `AndroidManifest.xml` 的 `android:theme`（仅主题属性，不涉及权限/包名/签名）；运行时用 `WindowInsetsControllerCompat` 调状态栏/导航栏图标明暗。** 不新增依赖，不改 insets 布局。
- [x] **Q-T50-5 是否新增 ADR**
  - 不新增。Q28 已定“两套手写色板 + 跟随系统”，ADR-0008 已定分层，本任务只是实现；色值属设计细节，记录在 `ui/theme` 的 KDoc 与交接记录。
- [x] **Q-T50-6 对比度目标与 T-0020 遗留关闭**
  - WCAG AA——正文与 18 类语法色对背景 ≥ 4.5:1，非文本元素（行号、选区、脏点、手柄、滚动条）≥ 3:1**；无法达标的类目（可能是个别语义色，如 `comment`/`punctuation`）列入例外清单并在任务单写明理由，由人类一次性确认，从而关闭 T-0020 的“对比度待人类确认”。
- [x] **Q-T50-7 无设备时的验收口径**：JVM 全绿 + 仪器测试编译通过 + `:app:assembleDebug` 通过；M2-A2 主题项手测、深色截图与系统栏验证记阻塞（Q32），不声称通过（与 T-0048/T-0049/T-0062 一致）。
- [x] **Q-T50-8 不新增依赖**：色板、主题解析、`RcodeTheme`、`WindowInsetsControllerCompat` 全部来自现有 Compose + activity/androidx core；`gradle/libs.versions.toml` 不应有改动。

## 验收标准

- [x] **V1 色板完整性**：浅/深两套 `EditorColors` + `SyntaxColors`（18 类 + fallback/other）+ `ActionBarColors` 全部有明确取值；JVM 测试遍历 `HighlightKind.entries` 断言无缺项，`syntax.fallback == editor.text`，`selection` alpha 在 24%–32%。
- [ ] **V2 对比度**：`ThemeContrastTest` 按 WCAG 计算并通过；例外项（若有）在任务单交接记录中列明并经人类确认（Q-T50-6），T-0020 的“对比度待人类确认”在此关闭。
  - 测试已通过；唯一例外 `selection`（浅 1.49:1、深 1.98:1，Q-T31-3 固定 24%–32% alpha）已列在交接记录，待人类确认后勾选并关闭 T-0020 遗留。
- [x] **V3 三种模式解析**：`SYSTEM` 跟随系统、`LIGHT`/`DARK` 强制；系统深浅切换（`uiMode` 配置变更）时组合立即更新且不重建 `EditorView`（光标、滚动、IME 组合态不变）。
  - `ThemeResolutionTest` 覆盖 3 模式 × 系统深浅；`RcodeTheme` 的 `LocalEditorColors` 变化走重组 + `setColors`，不重建视图；设备复测记阻塞（Q32）。
- [x] **V4 即时生效且零副作用**：切换主题后编辑器背景、正文、18 类语法色、选区、光标/手柄、输入法下划线、行号槽、滚动条、脏点、底栏选中色、顶栏/设置页配色一次更新；**不**调用 Rust、**不**改变文档字节/`version`/`dirty`/撤销栈/选区/视口，**不**触发高亮重算。
  - `setColors` 只改 Paint/背景并 `invalidate()`（不调 `invalidateAll()`，故不触发 `viewport` FFI）；`ThemeInstrumentedTest.selectingDarkRepaintsTheEditorWithoutRebuildingIt` 断言同一个 `EditorView` 实例换色（设备执行记阻塞）。
- [ ] **V5 持久化**：主题选择写全局层并重启保留（M2-A2 主题项）；`EditorMenu` 无主题项、不写 DataStore；无设备执行记阻塞（Q32），存储层由 T-0048 测试与 `MainViewModelThemeTest` 保证。
  - `setGlobalThemeMode` 只写 `themeMode` 一个键，JVM 测试覆盖；重启保留与设备复测记阻塞。
- [x] **V6 设置页与导航**：`MoreMenu → Settings → Theme` 可打开、可返回、旋转保持；单选显示全局值；`settings_theme_summary` 不再承诺未交付的能力；文案全部来自 `strings.xml`（英文 + 简体中文），testTag 登记在 `ui/README.md`。
  - 设备用例（旋转/返回）已写入 `ThemeInstrumentedTest`，执行记阻塞。
- [x] **V7 系统栏与启动窗口**：深色系统下冷启动窗口背景为深色（不闪白）；状态栏/导航栏图标明暗与有效主题一致（设备验证记阻塞，代码路径与 `:app:assembleDebug` 必须通过）。
  - `values/themes.xml` / `values-night/themes.xml` + manifest `@style/RcodeTheme` + `WindowInsetsControllerCompat`；`assembleDebug` 通过，真机观感记阻塞。
- [x] **V8 UI 测试**：新增 `ThemeInstrumentedTest` 且 `:app:compileDebugAndroidTestKotlin` 通过；既有 Compose 测试编译不回归；设备执行记阻塞。
- [x] **V9 范围与检查**：`git diff --stat main...HEAD` 不含 `core/`、`gradle/libs.versions.toml`；`AndroidManifest.xml` 只改 `android:theme`；未改 T-0048 的键/默认值/存储格式；未包含 Q-T50-1 判定为“拆分”的 Markdown 字体属性；`ktlintCheck`、`testDebugUnitTest`、`assembleDebug`、`compileDebugAndroidTestKotlin` 全部通过，命令与结果贴进交接记录。
- [x] **V10 完成定义**：按 `conventions.md` §7 逐项自检；无 Rust，不涉及 `cargo`；文档（`ui/README.md`、`platform/settings/README.md`、`architecture.md`、`CHANGELOG.md`、`backlog.md`）已更新。

## 计划

（草案见下；2026-12-11 由 deepseek-v4p1-flash-1017 <high> 领取后按此执行，实际偏差见交接记录）

1. 纯逻辑：新增 `ui/theme/ThemePalettes.kt` + `resolveDarkTheme`；先写 `ThemePalettesTest` / `ThemeContrastTest` / `ThemeResolutionTest` 红测。
2. Compose 主题：新增 `ui/theme/Theme.kt`（`RcodeTheme` + `LocalEditorColors` / `LocalActionBarColors`），`MainActivity` 接 `persistedSettings.themeMode` + `isSystemInDarkTheme()`。
3. 编辑器：新增 `EditorView.setColors()`（paints/背景/invalidate，幂等）；`MainScreen.update` 调用；`editorColors()`/`actionBarColors()` 改从 CompositionLocal 取。
4. 设置页：`MainViewModel.setGlobalThemeMode` + 主题写入测试（落在 `MainViewModelSettingsTest`，复用其 fake）；`settings/theme` 路由与主题页；首页“主题”行改为导航；中英文案与 testTag。
5. 系统栏与启动窗口：`values/themes.xml`、`values-night/themes.xml`、manifest `android:theme`、`WindowInsetsControllerCompat` 图标明暗。
6. 仪器测试 `ThemeInstrumentedTest`（编译通过，设备执行记阻塞）。
7. 文档与 DoD：`ui/README.md`、`platform/settings/README.md`、`architecture.md`、`CHANGELOG.md`、`backlog.md`；跑 `ktlintCheck`、`testDebugUnitTest`、`assembleDebug`、`compileDebugAndroidTestKotlin`。

## 阻塞
- **无真机/模拟器（Q32）**：M2-A2 主题项手测、深色截图、系统栏/冷启动验证无法完成；只能保证 JVM 测试全绿、仪器测试编译通过与 `assembleDebug` 通过。
- 未发现其它技术阻塞：无 Rust/FFI/权限改动，无新增依赖。

## 交接记录

- 日期：2026-12-11 12:32（起草）
- 分支：`feat/m2-t50-theme`
- 已完成：核对 `ui/theme` 三个色板与 `SyntaxColors` 的 18 类穷举、`MainScreen.editorColors()` 与 `EditorView` 构造/`syntaxPaints`/背景设置路径、`MainActivity` 的裸 `MaterialTheme`、manifest 的固定浅色主题、`PersistedSettings.ThemeMode` 与 `SettingsRepository.setThemeMode`、`MainViewModel.persistedSettings` 与缺失的主题写入、`SettingsRoute` 路由与主题占位行、`platform/settings/README.md` 的消费任务列、Q28/Q32、ADR-0004 §4 的 Markdown 粒度损失、T-0020 的对比度遗留、`adb devices` 为空。
- 未完成：-
- 测试结果：-
- 下一步建议：
  1. 实现 agent 按“计划”顺序做，先让 `ThemePalettesTest` 红测再写色板；`EditorView.setColors()` 的幂等与“不触发 Rust”要有测试或明确断言。
  2. 有设备后补 M2-A2 主题项手测、深色截图与系统栏/冷启动验证，再关闭 V5/V7/V8 的设备阻塞项。

### 领取

- 日期：2026-12-11（接手）
- 负责人：deepseek-v4p1-flash-1017 <high>
- 分支：`feat/m2-t50-theme`（已存在，领取时无提交、工作区干净）
- 状态：Ready → In Progress；`backlog.md` 同步。
- 说明：Q-T50-0 – Q-T50-8 均已裁决，无待确认项；按“计划”1–7 执行。

### 实现（2026-12-11）

- 负责人：deepseek-v4p1-flash-1017 <high>
- 分支：`feat/m2-t50-theme`
- 状态：In Progress → Review。

**已完成的步骤（对应“计划”）**

1. `ui/theme/ThemePalettes.kt`（新）：`LightEditorColors` / `DarkEditorColors` / `LightActionBarColors` / `DarkActionBarColors` + 纯函数 `resolveDarkTheme(mode, systemInDarkTheme)`。
2. `ui/theme/Theme.kt`（新）：`RcodeTheme(darkTheme)` 手写 `lightColorScheme` / `darkColorScheme`，`LocalEditorColors` / `LocalActionBarColors`；`MainActivity` 订阅 `persistedSettings.themeMode` + `isSystemInDarkTheme()`，`SideEffect` 里用 `WindowInsetsControllerCompat` 调状态栏/导航栏图标明暗。
3. `EditorView.setColors(EditorColors)`：幂等；更新 text/gutter/caret/composing/selection/handle/scrollbar Paint、重建 `syntaxPaints`、重设背景并 `invalidate()`；不调 session、不改版本/选区/视口/高亮。`MainScreen.update` 调用；`editorColors()` 改为 `LocalEditorColors.current`。
4. `actionBarColors()` 改为读 `LocalActionBarColors`；`BottomActionBar` 背景改用 `ActionBarColors.background`；`ActionBarColors` 去掉写死的浅色常量。
5. `MainViewModel.setGlobalThemeMode`（只写 `themeMode`）；`SettingsRoute` 新增 `settings/theme`；`ThemeSettingsScreen` 三选一 + “自定义颜色”禁用占位；首页主题行改为导航；中英文案与 testTag。
6. `res/values/themes.xml` + `res/values-night/themes.xml`；`AndroidManifest.xml` 的 `android:theme` 改为 `@style/RcodeTheme`。
7. 测试：`ThemePalettesTest`、`ThemeContrastTest`、`ThemeResolutionTest`；主题写入用例加在 `MainViewModelSettingsTest`（复用其 fake）；`ThemeInstrumentedTest`（设备执行阻塞）；`SettingsBaseline` 增加 `themeMode` 重置与 `isSelected`。
8. 文档：`ui/README.md`、`platform/settings/README.md`、`architecture.md` §3.6、`CHANGELOG.md`、`backlog.md`。

**与草案的偏差（均有意）**

- `setColors` 用 `invalidate()` 而不是 `invalidateAll()`：颜色不影响字体度量/行布局，`invalidateAll()` 会经 `refreshViewport()` 触发一次 `viewport` FFI 调用，与 V4“不调用 Rust”冲突。
- `EditorColors` 新增 `scrollbar`（含 alpha），删除 `EditorView.SCROLLBAR_ALPHA`（96 → 128 = 50%）：色板成为滚条颜色的唯一来源，也才能被 `ThemeContrastTest` 检查。
- `ActionBarColors` 新增 `background`：底栏背景不再从 `MaterialTheme` 推导，两套色板各自给出。
- 主题写入测试放在 `MainViewModelSettingsTest`（复用其中带写入计数的 `FakeSettingsRepository` 与 `newViewModel`），不另建 `MainViewModelThemeTest`，避免复制测试替身。
- 浅色板变更了 4 个值以过 WCAG 门禁：`comment` `#757575`→`#5F6368`（4.0→5.26），`punctuation` `#546E7A`→`#455A64`（4.4→6.30），`number` `#EF6C00`→`#A05200`（2.9→4.94），`dirtyDot` `#FFB300`→`#B26A00`（1.8→4.24）。

**色值（WCAG 相对亮度对比度，实测）**

浅色（背景 `#F3EDF7`）：text 14.85、keyword 8.17、string 6.85、number 4.94、comment 5.26、constant 6.06、function 7.51、type 8.55、variable 11.45、property 9.85、operator 6.39、punctuation 6.30、tag 5.72、attribute 10.32、markupHeading 7.51、markupLink 6.44、markupCode 11.45、markupEmphasis 8.10；lineNumber 8.13、caret/composing 5.60、scrollbar 3.19；底栏（`#FFFFFF`）dirtyDot 4.24、selected 3.55。

深色（背景 `#211F26`）：text 12.62、keyword 8.36、string 9.91、number 11.02、comment 7.44、constant 7.30、function 9.31、type 8.74、variable 10.37、property 7.31、operator 10.52、punctuation 8.55、tag 7.57、attribute 6.82、markupHeading 9.31、markupLink 9.88、markupCode 12.34、markupEmphasis 8.89；lineNumber 9.56、caret/composing 9.56、scrollbar 4.20；底栏（`#0F0D13`）dirtyDot 10.66、selected 7.92。

**对比度例外清单（Q-T50-6，待人类确认）**

- `selection`：浅 1.49:1、深 1.98:1。原因：Q-T31-3 规定选区为 primary 的 24%–32% alpha（本实现 28%），要达到 3:1 就必须接近不透明，会盖住被选中的文字；编辑器仍有可见的选区（>1.4:1）且文字对比度不变。`ThemeContrastTest` 把这一项固定为例外，其它任何类目低于阈值都会失败。
- `disabled`（`ActionBarColors.disabled`，38% `onSurface`）不参与检查：WCAG 明确豁免禁用控件。
- 确认此项后，T-0020 的“对比度待人类确认”可关闭（V2 勾选）。

**测试结果（实际运行）**

- `./gradlew --offline :app:testDebugUnitTest`：BUILD SUCCESSFUL；debug JVM 536 tests、0 failures（新增 14：色板 6、对比度 2、解析 4、主题写入 2）。
- `./gradlew --offline :app:ktlintCheck`：BUILD SUCCESSFUL（首次报 `ThemeContrastTest` 少一个空行，已修）。
- `./gradlew --offline :app:assembleDebug`：BUILD SUCCESSFUL。
- `./gradlew --offline :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL。
- `connectedDebugAndroidTest`：未运行（无设备，Q32）。
- 未涉及 Rust，未跑 `cargo fmt/clippy/test`。

**遗留**

- V2/V5/V7/V8 的设备项：M2-A2 主题项重启保留、深色截图、状态栏/冷启动观感、`ThemeInstrumentedTest` 真机执行，均记阻塞（Q32）。
- 下一步建议：人类确认 `selection` 例外（或给出期望值）→ 勾选 V2 并关闭 T-0020 遗留；有设备时跑一次 `ThemeInstrumentedTest` 与 M1 深色手选用例，再合并到 `main`。

### 审查反馈修复（2026-12-11，第二轮）

- 基线：`df9c476 feat(ui): modify dark theme colors; improve settings ui`（HBcao）把设置页拆到 `ui/settings/`、换成 One-Dark 风格深色板，并加了 `ActionBarColors.text`。该提交使 `ThemePalettesTest` / `ThemeContrastTest` 3 例失败（`syntax.fallback != text`、`string` 写成 7 位十六进制 `0xFF98C79` 导致 alpha=0x0F、`comment` 2.32:1、`variable` 4.38:1）。
- 修复：`fallback = text = #ABB2BF`；`string = #98C379`；`punctuation = #949DA8`（不与 fallback 重复）；`comment = #8F98A3`（4.79:1）；`variable`/`property = #E67E86`（5.13:1）。深色背景保持 `#282C34`。
- 缺陷 1“深色设置冷启动先闪浅色”：根因是 `theme_mode` 只能异步从 DataStore 读到，第一帧用 `SYSTEM` 默认值，平台窗口背景也只跟随系统。新增 `platform/settings/ThemeLaunchHint`（`filesDir/theme_mode.txt`，设置 Flow 异步镜像）+ `MainViewModel(initialThemeMode, themeLaunchHint)` + `MainActivity` 在 `setContent` 前同步 `read()` 并 `setTheme(RcodeTheme_Light/Dark)`；`values(-night)/themes.xml` 增加显式 Light/Dark 样式。提示文件仅是提示，缺失/损坏回退 `system`，不改变 DataStore 键或格式。
- 缺陷 2“深色下 Snackbar 仍是浅色”：M3 默认用 `inverseSurface`（深色主题下是浅色）。`MainScreen` 的 `SnackbarHost` 改为显式传 `surfaceContainerHighest` / `onSurface` / `primary`。
- 同步：`ui/README.md`（新目录结构、主题提示、Snackbar 约定）、`platform/settings/README.md`（提示文件）、本记录；`SettingsPageInstrumentedTest` / `ThemeInstrumentedTest` 的 testTag import 改为 `ui.settings.*`。
- 新增测试：`ThemeLaunchHintTest`（缺失/损坏回退、写入读回、无残留临时文件）、`MainViewModelSettingsTest` 的“提示种子”与“Flow 回写提示”两例；`ThemeContrastTest` 纳入 `ActionBarColors.text`。
- 测试结果（实际运行，第二轮）：`./gradlew --offline :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL；debug JVM **541 tests、0 failures**（新增 5：提示 3 + ViewModel 2）。
- 深色对比度（新背景 `#282C34`）：text/fallback 6.57、keyword 4.75、string 6.94、number/constant 5.68、comment 4.79、function 5.92、type 8.10、variable/property 5.13、operator 5.91、punctuation 5.10、tag 6.51、attribute 8.03、markupHeading 8.00、markupLink 8.49、markupCode 10.60、markupEmphasis 7.64；lineNumber 3.71、caret 4.33、scrollbar 3.92；`selection` 1.51（仍为例外）；底栏 `#23272A`：text 13.81、selected 4.24、dirtyDot 10.80。
- 设备项仍阻塞：真机验证要重点看“深色设置 + 系统浅色”的冷启动是否不再闪白、Snackbar 是否随主题变深。
