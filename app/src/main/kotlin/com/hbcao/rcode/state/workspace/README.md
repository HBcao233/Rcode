# state/workspace — 工作区枚举会话与文件树状态

职责：把 `platform/workspace` 的 SAF 目录列举、忽略源读取与 Rust 分类器组合成
可复用的惰性目录数据源；文件树控制器在其上维护懒加载、展开/折叠、缓存、取消与
UI 行投影，不持久化条目列举结果。

## 组件

| 文件 | 职责 |
|---|---|
| `WorkspaceEnumerationSession.kt` | `listRoot` / `listChild` / `listDirectory` 按需列举一个目录：在注入的 IO 调度器上查询 SAF、读取 `.gitignore`/`.ignore`/根 `.git/info/exclude`，把根到当前目录的作用域重放到 `WorkspaceClassifierApi`（push→classify→pop）；守卫单目录 20 000、总量 200 000、深度 32；单个目录失败只影响该子树，保留截断/深度标记，`.git` 返回但不进入；支持取消与 `close()`。实现 `WorkspaceTreeSource`。 |
| `WorkspaceTreeSource.kt` | 控制器依赖的窄接口（`listRoot` / `listChild` / `close`）；生产实现是 `WorkspaceEnumerationSession`，JVM 测试注入假会话。 |
| `FileTreeState.kt` | 不可变 UI 状态：`FileTreeState` 与 `FileTreeRow`（ENTRY / LOADING / ERROR / TRUNCATED / DEPTH_LIMITED），含根展开、展开路径、根加载/错误、忽略过滤开关与当前文档 URI；`MAX_CACHED_TREE_ENTRIES = 50_000`。 |
| `FileTreeController.kt` | 持有当前工作区的 `WorkspaceTreeSource`：首次打开抽屉才列根目录、根与子目录展开/折叠（折叠取消在途并记住已展开子树，再展开时重载当前目录并自动恢复、刷新原展开子目录）、按需列子目录；内存目录缓存上限 50 000 条（优先裁剪未展开/最旧目录）；展开路径集合持久化到 `WorkspaceStore`；工作区切换/不可用/刷新/`close()` 取消在途任务、丢弃过期结果并关闭旧会话；刷新重建会话并重载根与当前展开目录；忽略过滤仅会话内有效。持有单条内存剪贴板与操作进行中标记，提供变更后的按目录失效/重载（`invalidateAfterCreate` / `invalidateAfterRename` / `invalidateAfterMove` / `invalidateAfterDelete`）与子树展开路径裁剪；行模型带 `parentDocumentId`，状态带 `rootDocumentId`。 |
| `FileTreeNames.kt` | `WorkspaceClipboardEntry`（树 URI、文档 ID、父文档 ID、相对路径、名称、类型、复制/剪切）与纯函数名称校验/生成：trim、非空、拒绝 `/` `\` `:` `.` `..`、≤255 字符且 ≤4 KiB UTF-8、重名检测（大小写敏感）与粘贴重名 ` (1)`/` (2)` 后缀。 |

## 边界

- 每次调用只列一个目录；不缓存/持久化条目列举结果，只由 `FileTreeController` 保留内存缓存，
  搜索（T-0046）不共享此缓存。
- 所有目录查询只在 `WorkspaceTreeSource` 的 IO 调度器上执行；控制器方法不在 UI 线程调用 SAF。
- 总条目预算按目录替换计数：重复列举或刷新同一目录不会重复消耗 200 000 预算。
- 展开路径集合通过 `WorkspaceStore.readExpandedPaths` / `saveExpandedPaths` 持久化到
  `rcode_workspace.preferences_pb` 的可选集合键 `workspace_expanded_paths`，仅属于当前树 URI；
  切换工作区清空，缺失/类型错误/损坏回退空集合；`"隐藏被忽略项"` 开关不持久化。
- `close()` 与在途列举串行化，分类器不会在仍有调用进行时被销毁。
- 剪贴板只存在内存、单条目，不写系统剪贴板也不持久化；工作区切换、关闭、控制器
  `close()` 与清理时清空。
- 文件操作串行化由 `MainViewModel` 的文件操作任务协调：同一时刻只允许一个新建/重命名/
  删除/粘贴；工作区切换、关闭文件夹或 ViewModel 销毁时取消在途任务并丢弃过期结果。
- 变更成功后只重载受影响目录（源/目标父目录与已加载祖先），保留其他目录缓存；删除、
  重命名或移动文件夹时裁掉旧子树缓存与展开路径并持久化到 `workspace_expanded_paths`，
  目标文件夹不自动展开。已加载目录重载失败沿用目录错误行与重试。
- 不实现 UI、搜索、工作区授权/持久化（分别属于 T-0043/T-0046/T-0041）；文件操作的
  SAF 调用与降级在 `platform/workspace/WorkspaceFileOperations`。
