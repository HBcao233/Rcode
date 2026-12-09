# state/session — 多标签会话层（T-0037）

职责：在 Kotlin 侧管理“每个标签一个 Rust `EditorSession`”，不搬运文本，不引入 Rust
文档注册表（ADR-0005 方案 A）。

| 类型 | 职责 |
|---|---|
| `EditorSessionFactory` | 为一个新标签创建 `EditorSessionApi`；生产返回 `UniffiEditorSession`，JVM 测试返回假 session。 |
| `DocumentSession` | 一个标签：稳定 `tabId`（也是草稿主键）、`documentId`、Rust 会话、可空 `DocumentKey`、`displayName`、`lastSavedVersion`、`format`、`viewState`、每标签互斥量与草稿控制器。 |
| `DocumentSessionHost` | 有序标签集合、活动标签、`tabs: StateFlow<List<TabUiState>>`、`tabId`/`documentId` 分配、启动时按快照 `restoreTabs`、`DocumentIo` URI 引用计数。 |
| `SessionSnapshotWriter` | 合并写入会话快照：同一时刻最多一个写协程，新快照替换未写的 pending；`flushNow` 供 `Activity.onStop`。 |
| `HistoryBudgetController` | 全局 128 MiB 撤销预算：后台标签按最后编辑时间由旧到新裁到 0，最后才裁活动标签；组合输入/保存中的标签跳过。 |
| `MemoryPressureController` | 所有标签 `byteLength` 之和的 200 MiB / 180 MiB 迟滞软提示；不阻断打开。 |

## 身份语义（ADR-0005 §1）

- `tabId`：创建时分配，标签生命周期内不变、不复用；同时是草稿主键（T-0039 持久化）。
- 名字与 URI 正交：`displayName` 是标签名字（默认 `untitled.txt`）；`DocumentKey` 只表示已持久化的 SAF URI，`null` = 尚未落盘，不得用文件名冒充。
- 复用条件 `isReusableBlank`：默认名 + 无 URI + 空缓冲 + 无未保存修改；用户命名过的标签（如 `a.txt`）即使无 URI 也不复用。
- `unloaded`：启动时由快照恢复的标签为 `true`，正文尚未装载；首次激活时由 `MainViewModel` 读取草稿或文件后清除。
- `TabViewState.caretByte` 是 UTF-8 字节偏移，随快照持久化；只在 `open` 成功后用 `setSelection` 恢复。
- `documentId`：仅在安装新的 `EditorSession` 时分配，进程内单调递增、不持久化；
  保存、另存为、同一文件重载不变；复用原始空白标签加载文件时改变，用于
  `EditorView.rebindSession` 重置视口与行布局缓存。
- 文件标签按 `DocumentKey.uri` 去重。

## 生命周期

打开同一 URI 激活已有标签；活动标签是原始空白未命名标签时，读取并在**新会话**
`open` 成功后才 `replaceSession`（失败自然回滚），新会话会关闭旧会话；否则末尾
追加新标签。关闭标签先通过 `SyntaxHighlightController.onDocumentClosed` 取消高亮，
worker 退出后 `release_highlight(false)` 并关闭会话；最后一个标签关闭后自动创建空
未命名标签。

线程：这些方法在主线程调用；`open`/`encode`/保存/草稿写盘/历史计量与裁剪在后台
调度器执行。会话级互斥量串行化同一标签的 `open`/保存/关闭/裁剪。
