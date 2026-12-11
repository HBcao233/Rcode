# ui — Compose 界面层（M1 / T-0038 / T-0049 / T-0050）

职责：把 `state/` 的 `StateFlow` 投影成 Compose 界面。这里不做文本 I/O、语法解析或
Rust 调用；编辑器本体是 `editor/EditorView`（自定义 `View`），由 `AndroidView` 包裹。

| 文件 | 职责 |
|---|---|
| `MainScreen.kt` | 主页面：`TopAppBar` + 标签栏 + 编辑器 + 底栏；打开/保存/崩溃日志对话框、脏标签三选对话框、200 MiB 软提示与“管理标签” sheet。 |
| `TabStrip.kt` | 44 dp 高的横向可滚动标签栏（T-0038）：脏点、活动指示、关闭按钮、尾部 `+`、`testTag` 与无障碍语义。 |
| `MoreMenu.kt` | 右上角“更多选项”菜单（T-0062）：创建新文件（命名对话框）、保存、另存为、打开、关闭文件、`Settings`（T-0049 打开设置覆盖层）、退出；未接线项只收起菜单。文案全部来自资源文件。 |
| `settings/SettingsHomeScreen.kt` / `EditorSettingsScreen.kt` / `ThemeSettingsScreen.kt` | 设置页内容（T-0049/T-0050）：首页分组与预留禁用行、编辑器设置页（字号/行号/软换行/Tab 宽度/空格制表符）、主题页（跟随系统/浅色/深色三选一）；只绑定全局层，显示“当前标签有临时修改”提示。 |
| `settings/SettingsRow.kt` | 设置页共用行控件（导航/占位/开关/步进/单选）与全部 `settings_*` testTag 常量。 |
| `settings/SettingsRoute.kt` | 设置覆盖层与 `navigation-compose` 路由（T-0049/T-0050）：`settings` / `settings/editor` / `settings/theme` 三页，编辑器始终留在 composition 下层；`Back` 在首页关闭覆盖层，在子页返回首页。 |
| `ActionBarFeedback.kt` / `ActionBarHoldRepeat.kt` | 底栏按钮的视觉反馈与长按重复（T-0028/T-0032/T-0033）。 |
| `theme/` | `EditorColors`（含浅/深色板与 `LocalEditorColors`）、`SyntaxColors`、`ActionBarColors`（含色板与 `LocalActionBarColors`）、`Theme`（`RcodeTheme`、`resolveDarkTheme`、`colorScheme`）；颜色只从这里取，页面里不硬编码。 |

## 约定

- 用户可见文案一律来自 `res/values/strings.xml` 与 `values-zh-rCN/strings.xml`，界面里不写字面量。
- 状态单向流动：`MainViewModel` → `StateFlow` → Composable；点击回调只调 ViewModel 的
  `request*` 方法，不在 Composable 里改标签集合。
- 标签栏交互在 `closeRequest != null || saveRequest != null` 时冻结（`tabStripEnabled`），
  保证“先保存再关闭”的目标标签始终是活动标签（ADR-0005 §2）。
- 设置页（T-0049）`MainActivity` 用 `Box` 把 `SettingsRoute` 叠在 `MainScreen` 之上：
  不要改成用 `NavHost` 替换编辑器，否则 `AndroidView` 会离开 composition 并丢失滚动/焦点。
  设置页外层还必须有**不透明 `Surface` 背景**：`NavHost` 的页面切换是透明度渐隐，`Surface`
  的 alpha 会直接混到下面的编辑器上，没有背景就会在切换时看到编辑器。
  覆盖层打开期间必须调 `MainViewModel.setEditorInputSuppressed(true)`（`DisposableEffect`，
  关闭时 `false`）：编辑器虽在下层但仍会持焦点，硬件键盘/IME 会改到隐藏的文档；
  `EditorView.setInputSuppressed` 释放时只恢复焦点、不弹键盘（Q-T15-3）。
  设置页只读写 `SettingsRepository` 的全局层；`EditorMenu` 的会话覆盖只存内存（ADR-0008）。
- 主题（T-0050）：`MainActivity` 订阅 `persistedSettings.themeMode` + `isSystemInDarkTheme()`，用
  `RcodeTheme(darkTheme)` 一次性切换 Material scheme 与两套 `EditorColors`/`ActionBarColors`；
  `MainScreen` 从 `LocalEditorColors` 取值并在 `AndroidView.update` 调 `EditorView.setColors`。
  换主题**不得**重建 `EditorView`（会丢视口与 IME 组合态），`setColors` 只改 Paint/背景并
  `invalidate()`：不调 session、不改文档版本/选区/滚动、不重算高亮。新增颜色只能加到
  `theme/EditorColors.kt` / `theme/ActionBarColors.kt` 的浅/深两份，并在
  `ThemePalettesTest` / `ThemeContrastTest` 中过门禁。
- 冷启动（T-0050）：`theme_mode` 是异步的 DataStore 值，第一帧前由
  `platform/settings/ThemeLaunchHint`（`filesDir/theme_mode.txt`）同步提供，`MainActivity`
  据此 `setTheme(RcodeTheme_Light/Dark)` 并作为 `MainViewModel.initialThemeMode`；设置 Flow
  到达后用真值覆盖并回写该文件。它只是提示，不是事实源，损坏时回退 `system`。
- Snackbar（T-0050）：不要用 Material 默认的 `inverseSurface`（深色主题下是浅色）；
  `MainScreen` 显式传 `surfaceContainerHighest` / `onSurface`，动作色用 `primary`。
- `Compose UI` 测试用的 `testTag` 常量集中在 `MainScreen.kt` / `TabStrip.kt` / `MoreMenu.kt` / `settings/SettingsRow.kt` 底部，
  `tab_<tabId>`、`tab_close_<tabId>`、`tab_dirty_<tabId>`、`tab_new`、`tab_strip`、
  `tabs_manage_list`、`manage_tab_<tabId>`、`manage_close_<tabId>`、
  `more_menu_button`、`more_menu_<item>`、`more_menu_new_file_dialog` / `_input` /
  `_confirm` / `_cancel`（T-0062）。
- 设置页（T-0049）的 testTag：`settings_root`、`settings_back`、`settings_home_editor`、
  `settings_temporary_overrides`、`settings_font_row` / `_decrease` / `_value` / `_increase`、
  `settings_soft_wrap`、`settings_soft_tabs`、`settings_tab_width_decrease` / `_value` / `_increase`、
  `settings_line_numbers`、`settings_rainbow_brackets`。开关的 `testTag` 在整行（`toggleable`）上，断言用默认合并树。
- 主题页（T-0050）的 testTag：`settings_home_theme`、`settings_theme_system` / `_light` / `_dark`
  （整行 `selectable`，语义 `Selected`）、`settings_theme_custom`（禁用占位）。
- 命名新建（T-0062）只设置标签名，不创建 SAF 文档：`documentKey` 保持 `null`，保存仍走
  M1 的另存为流程；名称在 `MainViewModel.newTab` 里 trim 并夹取到快照/草稿的 4 KiB 上限。
