# ui — Compose 界面层（M1 / T-0038）

职责：把 `state/` 的 `StateFlow` 投影成 Compose 界面。这里不做文本 I/O、语法解析或
Rust 调用；编辑器本体是 `editor/EditorView`（自定义 `View`），由 `AndroidView` 包裹。

| 文件 | 职责 |
|---|---|
| `MainScreen.kt` | 唯一页面：`TopAppBar` + 标签栏 + 编辑器 + 底栏；打开/保存/崩溃日志对话框、脏标签三选对话框、200 MiB 软提示与“管理标签” sheet。 |
| `TabStrip.kt` | 44 dp 高的横向可滚动标签栏（T-0038）：脏点、活动指示、关闭按钮、尾部 `+`、`testTag` 与无障碍语义。 |
| `ActionBarFeedback.kt` / `ActionBarHoldRepeat.kt` | 底栏按钮的视觉反馈与长按重复（T-0028/T-0032/T-0033）。 |
| `theme/` | `EditorColors`、`SyntaxColors`、`ActionBarColors`；颜色只从这里取，页面里不硬编码。 |

## 约定

- 用户可见文案一律来自 `res/values/strings.xml` 与 `values-zh-rCN/strings.xml`，界面里不写字面量。
- 状态单向流动：`MainViewModel` → `StateFlow` → Composable；点击回调只调 ViewModel 的
  `request*` 方法，不在 Composable 里改标签集合。
- 标签栏交互在 `closeRequest != null || saveRequest != null` 时冻结（`tabStripEnabled`），
  保证“先保存再关闭”的目标标签始终是活动标签（ADR-0005 §2）。
- `Compose UI` 测试用的 `testTag` 常量集中在 `MainScreen.kt` / `TabStrip.kt` 底部，
  `tab_<tabId>`、`tab_close_<tabId>`、`tab_dirty_<tabId>`、`tab_new`、`tab_strip`、
  `tabs_manage_list`、`manage_tab_<tabId>`、`manage_close_<tabId>`。
