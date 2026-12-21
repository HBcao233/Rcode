# state/workspace — 工作区枚举会话

职责：把 `platform/workspace` 的 SAF 目录列举、忽略源读取与 Rust 分类器组合成
可复用的惰性目录数据源；只维护会话内的忽略源与枚举计数，不持久化或缓存目录条目。

## 组件

| 文件 | 职责 |
|---|---|
| `WorkspaceEnumerationSession.kt` | `listRoot` / `listChild` / `listDirectory` 按需列举一个目录：在注入的 IO 调度器上查询 SAF、读取 `.gitignore`/`.ignore`/根 `.git/info/exclude`，把根到当前目录的作用域重放到 `WorkspaceClassifierApi`（push→classify→pop）；守卫单目录 20 000、总量 200 000、深度 32；单个目录失败只影响该子树，保留截断/深度标记，`.git` 返回但不进入；支持取消与 `close()`。 |

## 边界

- 每次调用只列一个目录；不缓存/持久化条目列举结果，由调用方（T-0043/T-0046）
  决定保留什么。
- 总条目预算按目录替换计数：重复列举或刷新同一目录不会重复消耗 200 000 预算。
- `close()` 与在途列举串行化，分类器不会在仍有调用进行时被销毁。
- 不实现 UI、搜索、文件操作或工作区授权/持久化（分别属于 T-0043/T-0046/
  T-0063/T-0041）。
