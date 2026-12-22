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
| `WorkspaceTree.kt` | 目录列举域类型与上限：`TreeEntry`/`TreeEntryKind`/`IgnoreSource`/`ClassifiedTreeEntry`/`DirectoryListing`/`WorkspaceDirectory`/`DirectoryListResult`/`TreeError`；单目录 20 000、总量 200 000、深度 32、忽略文件 512 KiB、名称 4 KiB 常量。 |
| `TreeDocumentUri.kt` | `treeDocumentKey(WorkspaceKey, documentId)`：用 `DocumentsContract.buildDocumentUriUsingTree` 生成树内文档 URI，保留树前缀以便 `GrantSource.Tree` 推导；不使用显示路径。 |
| `WorkspaceClassifierApi.kt` | Rust 分类器的窄边界（`pushScope`/`popScope`/`classify`）；生产实现是 `bridge/UniffiWorkspaceClassifier`，测试用假实现。 |
| `DirectoryLister.kt` | `DirectoryLister`/`WorkspaceDocumentReader` 接口、`ContentResolverDirectoryLister` 薄适配层、`ContentResolverWorkspaceDocumentReader`；投影映射、缺失列处理、目录判定、20 000 截断、`TreeError` 映射，全部在注入的 IO 调度器上执行。 |
| `WorkspaceIgnoreLoader.kt` | 从已列举条目读取每目录 `.gitignore`/`.ignore`，在工作区根经 `.git`→`.git/info` 定位并读取 `.git/info/exclude`；读不到或超限按不存在处理。 |
| `WorkspaceFileOperations.kt` | `WorkspaceFileOperations` 文件变更接口与 `ContentResolverWorkspaceFileOperations`：`DocumentsContract` 创建/重命名/删除/移动、流式复制与 `entryNames`；`WorkspaceOperationError` 类型化错误、provider 能力降级（复制+删除、递归删除）、复制/递归删除取消与半成品清理。 |

## 持久化键

| key | 类型 | 说明 |
|---|---|---|
| `workspace_tree_uri` | String | 树根 URI，非空 |
| `workspace_display_name` | String | 显示名，非空 |
| `workspace_can_write` | Boolean | 经校验的写权限 |
| `workspace_added_at_millis` | Long | 加入时间，`>= 0` |
| `workspace_version` | Int | 当前为 `1`；未知版本回退“无工作区” |
| `workspace_expanded_paths` | Set<String> | 可选：当前树 URI 下展开的目录相对路径集合；缺失或类型错误回退空集合，不改变 `workspace_version=1`；切换树 URI 或 `clear()` 时移除 |

工作区状态不写入 `rcode_settings.preferences_pb` 或 `SessionSnapshot`，也不改变
`tabId`、`DocumentKey`、草稿或标签恢复语义。

## 降级与提示

- 启动时树授权完全缺失、根目录不存在或 provider 不支持目录列举：工作区保持已存储
  名称并进入 `Unavailable`，文件树抽屉内显示原因与“重新选择文件夹”，不清空标签或草稿；
  可验证的只读授权降级为可用的只读工作区（`canWrite=false`）。
- 展开路径集合与工作区记录同文件但不参与 `workspace_version` 校验；`save(WorkspaceState)`
  在树 URI 变化时删除该键，`saveExpandedPaths(emptySet())` 也删除该键，旧集合不会泄漏到新树。
- 切换工作区先完成新树的授权与根校验并成功持久化，再原子替换内存状态；失败不破坏
  旧工作区，并释放新树刚取到的临时授权。
- 树内文档失去写权限时 `DocumentIo` 返回 `canWrite = false`，保存沿用只读/另存为降级。

## 文件操作与降级

- 所有变更只走 `DocumentsContract` / `ContentResolver`，文档 URI 由树 URI 与 provider
  `documentId` 用 `buildDocumentUriUsingTree` 拼出；不使用 `java.io.File`、显示路径或
  `documentPath()` 做 I/O。全部调用在注入的 IO 调度器执行，复制和递归遍历按块检查协程
  取消。
- 新建文件使用 `text/plain`，新建文件夹使用 `DocumentsContract.Document.MIME_TYPE_DIR`。
  `renameDocument` / `moveDocument` 返回 `null` 或抛 `UnsupportedOperationException` /
  `IllegalArgumentException` 时降级为“复制副本 + 删除原文件”：文件流式复制，文件夹递归
  复制后删除原目录；删除原条目失败时保留副本并映射为错误提示。
- 删除文件夹先尝试 `deleteDocument`；非空被拒或 provider 不支持时递归列出子项逐个删除，
  再删目录。递归复制/删除受树深度（默认 32）与总条目上限（默认 200 000）约束；取消或
  失败时尽力删除已创建的目标半成品，原始条目保持不变。
- `createDocument`/`renameDocument`/`moveDocument` 的 `null`/`false` 与
  `FileNotFoundException`、`SecurityException`、`IllegalArgumentException`/
  `UnsupportedOperationException`、其它 IO 失败分别映射为
  `WorkspaceOperationError.NotFound` / `PermissionDenied` / `UnsupportedProvider` / `Io`，
  不上抛平台异常。
- `entryNames` 返回目标目录的当前显示名集合，供状态层粘贴重名后缀与名称校验使用。

## 目录列举与忽略源

- 列举一个目录只用一次 `DocumentsContract.buildChildDocumentsUriUsingTree` +
  `ContentResolver.query`，投影 `DOCUMENT_ID`、`DISPLAY_NAME`、`MIME_TYPE`、`SIZE`、
  `LAST_MODIFIED`；缺失列按 `null` 处理，缺 `DISPLAY_NAME` 回退到 `document_id` 最后一段，
  缺 `MIME_TYPE` 按文件处理，`MIME_TYPE_DIR` 判定为目录。游标读完立即关闭。
- 单目录最多 20 000 条（超出保留前 20 000 条并置 `truncated`）；总量 200 000 与深度 32
  由 `state/workspace/WorkspaceEnumerationSession` 守卫。错误映射到 `TreeError`
  （`NotFound`/`PermissionDenied`/`UnsupportedProvider`/`Io`），单个目录失败只影响该子树。
- 所有 `ContentResolver` 调用只在注入的 IO 调度器上执行，协程取消粒度为目录；
  `WorkspaceEnumerationSession` 也在注入的 IO 调度器上完成列举、忽略读取与分类。
- 忽略源每目录读取 `.gitignore`、`.ignore`，根目录额外读取 `.git/info/exclude`；原始字节
  交给 Rust 分类器匹配，不在 Kotlin 解析规则。忽略文件缺失、不可读或超过 512 KiB 按
  “不存在”处理，不影响浏览。
- `state/workspace/WorkspaceEnumerationSession` 是按需、可复用的惰性数据源：每次列举
  一个目录（或通过 `listChild` 展开父目录的子目录），重放根到当前目录的分类器作用域栈
  并在结束后全部 pop，返回分类排序后的条目与截断/深度标记；不缓存或持久化条目列举结果。
  `.git` 作为普通条目返回，但会话不进入 `.git`。根 `document_id` 由调用方用
  `DocumentsContract.getTreeDocumentId` 取得（与 `WorkspaceRootProbe` 一致）。
