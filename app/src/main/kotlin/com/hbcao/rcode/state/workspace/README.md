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
| `FileTreeController.kt` | 持有当前工作区的 `WorkspaceTreeSource`：首次打开抽屉才列根目录、根与子目录展开/折叠（折叠清空展开并取消在途）、按需列子目录；内存目录缓存上限 50 000 条（优先裁剪未展开/最旧目录）；展开路径集合持久化到 `WorkspaceStore`；工作区切换/不可用/刷新/`close()` 取消在途任务、丢弃过期结果并关闭旧会话；刷新重建会话并重载根与当前展开目录；忽略过滤仅会话内有效。 |

## 边界

- 每次调用只列一个目录；不缓存/持久化条目列举结果，只由 `FileTreeController` 保留内存缓存，
  搜索（T-0046）不共享此缓存。
- 所有目录查询只在 `WorkspaceTreeSource` 的 IO 调度器上执行；控制器方法不在 UI 线程调用 SAF。
- 总条目预算按目录替换计数：重复列举或刷新同一目录不会重复消耗 200 000 预算。
- 展开路径集合通过 `WorkspaceStore.readExpandedPaths` / `saveExpandedPaths` 持久化到
  `rcode_workspace.preferences_pb` 的可选集合键 `workspace_expanded_paths`，仅属于当前树 URI；
  切换工作区清空，缺失/类型错误/损坏回退空集合；`"隐藏被忽略项"` 开关不持久化。
- `close()` 与在途列举串行化，分类器不会在仍有调用进行时被销毁。
- 不实现 UI、搜索、文件操作或工作区授权/持久化（分别属于 T-0043/T-0046/
  T-0063/T-0041）。
