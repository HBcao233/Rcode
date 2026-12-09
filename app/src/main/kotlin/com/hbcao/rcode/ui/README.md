# ui — Compose 界面层（M1 / T-0038）

职责：把 `state/` 的 `StateFlow` 投影成 Compose 界面。这里不做文本 I/O、语法解析或
Rust 调用；编辑器本体是 `editor/EditorView`（自定义 `View`），由 `AndroidView` 包裹。

| 文件 | 职责 |
|---|---|
| `MainScreen.kt` | 唯一页面：`TopAppBar` + 标签栏 + 编辑器 + 底栏；打开/保存/崩溃日志对话框、脏标签三选对话框、200 MiB 软提示与“管理标签” sheet。 |
| `TabStrip.kt` | 44 dp 高的横向可滚动标签栏（T-0038）：脏点、活动指示、关闭按钮、尾部 `+`、`testTag` 与无障碍语义。 |
| `MoreMenu.kt` | 右上角“更多选项”菜单（T-0062）：创建新文件（命名对话框）、保存、另存为、打开、关闭文件、退出；未接线项只收起菜单。文案全部来自资源文件。 |
| `ActionBarFeedback.kt` / `ActionBarHoldRepeat.kt` | 底栏按钮的视觉反馈与长按重复（T-0028/T-0032/T-0033）。 |
| `theme/` | `EditorColors`、`SyntaxColors`、`ActionBarColors`；颜色只从这里取，页面里不硬编码。 |

## 约定

- 用户可见文案一律来自 `res/values/strings.xml` 与 `values-zh-rCN/strings.xml`，界面里不写字面量。
- 状态单向流动：`MainViewModel` → `StateFlow` → Composable；点击回调只调 ViewModel 的
  `request*` 方法，不在 Composable 里改标签集合。
- 标签栏交互在 `closeRequest != null || saveRequest != null` 时冻结（`tabStripEnabled`），
  保证“先保存再关闭”的目标标签始终是活动标签（ADR-0005 §2）。
- `Compose UI` 测试用的 `testTag` 常量集中在 `MainScreen.kt` / `TabStrip.kt` / `MoreMenu.kt` 底部，
  `tab_<tabId>`、`tab_close_<tabId>`、`tab_dirty_<tabId>`、`tab_new`、`tab_strip`、
  `tabs_manage_list`、`manage_tab_<tabId>`、`manage_close_<tabId>`、
  `more_menu_button`、`more_menu_<item>`、`more_menu_new_file_dialog` / `_input` /
  `_confirm` / `_cancel`（T-0062）。
- 命名新建（T-0062）只设置标签名，不创建 SAF 文档：`documentKey` 保持 `null`，保存仍走
  M1 的另存为流程；名称在 `MainViewModel.newTab` 里 trim 并夹取到快照/草稿的 4 KiB 上限。
