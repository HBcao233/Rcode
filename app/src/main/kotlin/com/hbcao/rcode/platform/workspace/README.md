# platform/workspace — 工作区（SAF 目录树）

职责：选择并持久化唯一的当前工作区，管理目录树的前缀授权、根目录校验与旧树授权
的引用计数。本模块只做 Android SAF 平台与持久化，不负责文件树枚举（后续任务）
或任何文本处理。

## 边界

- 只使用 `ACTION_OPEN_DOCUMENT_TREE` 与 `DocumentsContract`，不声明存储权限，不使用
  `java.io.File` 访问用户目录，不引入 `androidx.documentfile`。
- `WorkspaceKey(treeUri)` 表示可列举的目录树；`DocumentKey(uri)` 表示一个文档。两者是
  独立类型，不可隐式转换；`documentPath()` 的显示路径永远不用于 I/O。
- 树内文档继承树根的前缀授权：`TreePermissions` 只对树根调用
  `takePersistableUriPermission` / `releasePersistableUriPermission`，绝不逐文档取或
  释放授权。`DocumentIo.open/adopt` 的 `GrantSource.Tree(treeUri)` 据此跳过单文档授权。
- 只保留一个当前工作区；旧树授权按打开标签的前缀引用保留，最后一个引用关闭时释放。

## 组件

| 文件 | 职责 |
|---|---|
| `WorkspaceModel.kt` | `WorkspaceKey` / `WorkspaceState` / `WorkspaceFailure` / `RootCheck`；`WorkspaceKey.containsDocument`、`treeKeyOf(DocumentKey)` 与 `grantSourceFor(DocumentKey)` 纯函数。 |
| `TreePermissions.kt` | 树根的持久授权：`READ\|WRITE → READ` 回退、在 `persistedUriPermissions` 中校验（`TreeGrant`）、检查（`check`）与按平台列出的精确 flags 释放。 |
| `WorkspaceRootProbe.kt` | 一次 `DocumentsContract` 子目录查询确认根可列举且 provider 受支持，不枚举子项；根显示名推断纯函数。 |
| `WorkspaceStore.kt` | 独立 DataStore 文件 `filesDir/datastore/rcode_workspace.preferences_pb` 与扁平键；`WorkspaceStore` 接口 + `DataStoreWorkspaceStore`；损坏、缺键、类型错误、未知版本都回退“无工作区”。 |
| `WorkspaceGrantRefs.kt` | 跟踪当前与保留的树授权以及打开文档的前缀引用；无引用立即释放、按树 URI 最长前缀匹配、上限 4 条时只清理最旧未引用者，全部仍被引用时保留并记日志。 |
| `WorkspaceRecoveryPolicy.kt` | 纯函数启动恢复决策：授权缺失或根不可用进入“不可用（需重新授权）”，不摧毁已存储工作区；可验证的只读授权降级 `canWrite`。 |

## 持久化键

| key | 类型 | 说明 |
|---|---|---|
| `workspace_tree_uri` | String | 树根 URI，非空 |
| `workspace_display_name` | String | 显示名，非空 |
| `workspace_can_write` | Boolean | 经校验的写权限 |
| `workspace_added_at_millis` | Long | 加入时间，`>= 0` |
| `workspace_version` | Int | 当前为 `1`；未知版本回退“无工作区” |

工作区状态不写入 `rcode_settings.preferences_pb` 或 `SessionSnapshot`，也不改变
`tabId`、`DocumentKey`、草稿或标签恢复语义。

## 降级与提示

- 启动时树授权完全缺失、根目录不存在或 provider 不支持目录列举：工作区保持已存储
  名称并进入 `Unavailable`，界面显示常驻提示与“重新选择文件夹”，不清空标签或草稿；
  可验证的只读授权降级为可用的只读工作区（`canWrite=false`）。
- 切换工作区先完成新树的授权与根校验并成功持久化，再原子替换内存状态；失败不破坏
  旧工作区，并释放新树刚取到的临时授权。
- 树内文档失去写权限时 `DocumentIo` 返回 `canWrite = false`，保存沿用只读/另存为降级。
