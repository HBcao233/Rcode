# ui — Compose 界面层

职责：把 `state/` 的 `StateFlow` 投影成 Compose 界面。这里不做文本 I/O、语法解析或
Rust 调用；编辑器本体是 `editor/EditorView`（自定义 `View`），由 `AndroidView` 包裹。

| 文件 | 职责 |
|---|---|
| `MainScreen.kt` | 主页面：`ModalNavigationDrawer` 包裹 `TopAppBar` + 标签栏 + 编辑器 + 底栏；打开/保存/崩溃日志对话框、脏标签三选对话框、200 MiB 软提示与“管理标签” sheet；顶部菜单按钮打开文件树抽屉，返回键/遮罩/点击文件关闭，边缘手势禁用。 |
| `WorkspaceDrawer.kt` / `sidebar/WorkspaceTab.kt` | 工作区文件树抽屉：头部显示名称、只读徽标与原因、刷新/取消与“隐藏被忽略项”开关；无工作区提示与“打开文件夹”、不可用原因与重选入口；目录/文件/根目录行的长按菜单（复制/剪切/粘贴/创建新文件/创建新文件夹/重命名/删除/关闭文件夹）、懒加载占位行、单目录错误与重试、截断/深度提示、忽略项灰显、当前文件高亮与无障碍语义；操作结果/失败提示显示在抽屉内。 |
| `TabStrip.kt` | 44 dp 高的横向可滚动标签栏：脏点、活动指示、关闭按钮、尾部 `+`、`testTag` 与无障碍语义。 |
| `MoreMenu.kt` | 右上角“更多选项”菜单：创建新文件（命名对话框）、保存、另存为、打开、关闭文件、`Settings`（打开设置覆盖层）、退出；未接线项只收起菜单。文案全部来自资源文件。 |
| `settings/SettingsHomeScreen.kt` / `EditorSettingsScreen.kt` / `ThemeSettingsScreen.kt` | 设置页内容：首页分组与预留禁用行、编辑器设置页（字号/行号/软换行/Tab 宽度/空格制表符）、主题页（跟随系统/浅色/深色三选一）；只绑定全局层，显示“当前标签有临时修改”提示。 |
| `settings/SettingsRow.kt` | 设置页共用行控件（导航/占位/开关/步进/单选）与全部 `settings_*` testTag 常量。 |
| `settings/SettingsRoute.kt` | 设置覆盖层与 `navigation-compose` 路由：`settings` / `settings/editor` / `settings/theme` 三页，编辑器始终留在 composition 下层；`Back` 在首页关闭覆盖层，在子页返回首页。 |
| `ActionBarFeedback.kt` / `ActionBarHoldRepeat.kt` | 底栏按钮的视觉反馈与长按重复。 |
| `NameInputDialog.kt` | 通用单字段名称输入弹窗组件（圆角 Surface、标题、自动聚焦 `OutlinedTextField`、内联错误、等宽取消/确认按钮）；标签“新建文件”与工作区新建文件/新建文件夹/重命名共用该视觉样式，testTag 与文案由调用方传入。 |
| `theme/` | `EditorColors`（含浅/深色板与 `LocalEditorColors`）、`SyntaxColors`、`ActionBarColors`（含色板与 `LocalActionBarColors`）、`Theme`（`RcodeTheme`、`resolveDarkTheme`、`colorScheme`）；颜色只从这里取，页面里不硬编码。 |

## 约定

- 用户可见文案一律来自 `res/values/strings.xml` 与 `values-zh-rCN/strings.xml`，界面里不写字面量。
- 状态单向流动：`MainViewModel` → `StateFlow` → Composable；点击回调只调 ViewModel 的
  `request*` 方法，不在 Composable 里改标签集合。
- 标签栏交互在 `closeRequest != null || saveRequest != null` 时冻结（`tabStripEnabled`），
  保证“先保存再关闭”的目标标签始终是活动标签。
- 文件树抽屉：`MainScreen` 用 `ModalNavigationDrawer(gesturesEnabled = false)` 包裹编辑器，
  打开/关闭不移动或重建 `EditorView`；抽屉滚动位置用 hoisted `LazyListState` 跨开关保持。
  抽屉内只做展示与事件转发（`MainViewModel.onFileTreeDrawerOpened` / `toggleFileTreeDirectory` /
  `retryFileTreeDirectory` / `refreshFileTree` / `cancelFileTreeRefresh` / `setHideIgnoredFiles` /
  `openTreeDocument` / `copyTreeEntry` / `cutTreeEntry` / `pasteTreeEntry` /
  `createTreeEntry` / `renameTreeEntry` / `deleteTreeEntry` / `closeWorkspaceFolder`），工作区
  选择失败与文件操作提示只在抽屉内显示，不再有常驻 `WorkspaceBanner`。点击文件调用
  `openTreeDocument(documentId, relativePath)` 后关闭抽屉；当前文件高亮由
  `FileTreeState.rows.isActive` 按文档 URI 精确匹配提供。
- 文件树长按菜单：文件行为“复制/剪切/重命名/删除”，文件夹行为“粘贴/复制/剪切/
  创建新文件/创建新文件夹/重命名/删除”，根目录行为“创建新文件/创建新文件夹/粘贴/
  关闭文件夹”。粘贴仅在剪贴板非空时可用；只读工作区禁用新建/重命名/删除/粘贴/剪切，
  保留复制，根目录“关闭文件夹”仍可用；操作进行中禁用重复触发。
- 新建/重命名对话框用 `AlertDialog` + `OutlinedTextField`，名称输入与目标保存在
  `rememberSaveable` 中，旋转不丢；校验错误内联显示（空、非法字符、保留名、过长、重名）。
  删除始终先弹确认框，文件夹确认文案说明会删除其中内容；取消不执行任何操作或关闭标签。
- 设置页`MainActivity` 用 `Box` 把 `SettingsRoute` 叠在 `MainScreen` 之上：
  不要改成用 `NavHost` 替换编辑器，否则 `AndroidView` 会离开 composition 并丢失滚动/焦点。
  设置页外层还必须有**不透明 `Surface` 背景**：`NavHost` 的页面切换是透明度渐隐，`Surface`
  的 alpha 会直接混到下面的编辑器上，没有背景就会在切换时看到编辑器。
  覆盖层打开期间必须调 `MainViewModel.setEditorInputSuppressed(true)`（`DisposableEffect`，
  关闭时 `false`）：编辑器虽在下层但仍会持焦点，硬件键盘/IME 会改到隐藏的文档；
  `EditorView.setInputSuppressed` 释放时只恢复焦点、不弹键盘。
  设置页只读写 `SettingsRepository` 的全局层；`EditorMenu` 的会话覆盖只存内存。
- 主题：`MainActivity` 订阅 `persistedSettings.themeMode` + `isSystemInDarkTheme()`，用
  `RcodeTheme(darkTheme)` 一次性切换 Material scheme 与两套 `EditorColors`/`ActionBarColors`；
  `MainScreen` 从 `LocalEditorColors` 取值并在 `AndroidView.update` 调 `EditorView.setColors`。
  换主题**不得**重建 `EditorView`（会丢视口与 IME 组合态），`setColors` 只改 Paint/背景并
  `invalidate()`：不调 session、不改文档版本/选区/滚动、不重算高亮。新增颜色只能加到
  `theme/EditorColors.kt` / `theme/ActionBarColors.kt` 的浅/深两份，并在
  `ThemePalettesTest` / `ThemeContrastTest` 中过门禁。
- 冷启动：`theme_mode` 是异步的 DataStore 值，第一帧前由
  `platform/settings/ThemeLaunchHint`（`filesDir/theme_mode.txt`）同步提供，`MainActivity`
  据此 `setTheme(RcodeTheme_Light/Dark)` 并作为 `MainViewModel.initialThemeMode`；设置 Flow
  到达后用真值覆盖并回写该文件。它只是提示，不是事实源，损坏时回退 `system`。
- Snackbar：不要用 Material 默认的 `inverseSurface`（深色主题下是浅色）；
  `MainScreen` 显式传 `surfaceContainerHighest` / `onSurface`，动作色用 `primary`。
- `Compose UI` 测试用的 `testTag` 常量集中在 `MainScreen.kt` / `TabStrip.kt` / `MoreMenu.kt` / `settings/SettingsRow.kt` 底部，
  `tab_<tabId>`、`tab_close_<tabId>`、`tab_dirty_<tabId>`、`tab_new`、`tab_strip`、
  `tabs_manage_list`、`manage_tab_<tabId>`、`manage_close_<tabId>`、
  `more_menu_button`、`more_menu_<item>`、`more_menu_new_file_dialog` / `_input` /
  `_confirm` / `_cancel`。
- 设置页的 testTag：`settings_root`、`settings_back`、`settings_home_editor`、
  `settings_temporary_overrides`、`settings_font_row` / `_decrease` / `_value` / `_increase`、
  `settings_soft_wrap`、`settings_soft_tabs`、`settings_tab_width_decrease` / `_value` / `_increase`、
  `settings_line_numbers`、`settings_rainbow_brackets`。开关的 `testTag` 在整行（`toggleable`）上，断言用默认合并树。
- 主题页的 testTag：`settings_home_theme`、`settings_theme_system` / `_light` / `_dark`
  （整行 `selectable`，语义 `Selected`）、`settings_theme_custom`（禁用占位）。
- 命名新建只设置标签名，不创建 SAF 文档：`documentKey` 保持 `null`，保存仍走
  M1 的另存为流程；名称在 `MainViewModel.newTab` 里 trim 并夹取到快照/草稿的 4 KiB 上限。
- 文件树抽屉的 testTag 在 `WorkspaceDrawer.kt` 底部，`MainScreen.kt` 提供入口
  `workspace_drawer_open`：`workspace_drawer`、`workspace_drawer_title`、
  `workspace_drawer_failure`、`workspace_drawer_refresh`、`workspace_drawer_cancel_refresh`、
  `workspace_hide_ignored`、`workspace_open_folder`、`workspace_drawer_list`、
  `workspace_read_only`、`workspace_reselect`、`tree_row_<path>`、`tree_loading_<path>`、
  `tree_error_<path>`、`tree_retry_<path>`、`tree_hint_truncated_<path>`、
  `tree_hint_depth_<path>`、`workspace_operation_notice`、
  `tree_menu_<path|root>_<action>`（action 为 `copy`/`cut`/`paste`/`create_file`/
  `create_folder`/`rename`/`delete`/`close_folder`）。
  文件树对话框的 testTag：`workspace_name_dialog` / `_input` / `_error` / `_confirm` /
  `_cancel`、`workspace_delete_dialog` / `_confirm` / `_cancel`。
