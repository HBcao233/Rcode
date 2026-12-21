# rcode-workspace

职责：为 SAF 工作区目录树提供**无文件系统访问**的忽略匹配、确定性排序与防御性上限。
它不读取 URI、不遍历目录、不接触 UniFFI；`rcode-ffi` 把 `WorkspaceClassifier`
原样导出给 Kotlin，Kotlin 负责按目录查询 SAF 并把忽略文件的原始字节交进来。

## 为什么不用 `ignore::WalkBuilder`

Android 的 SAF 目录树只有 `content://` URI 与 provider 的 `document_id`，没有真实路径，
也不能用 `std::fs` 访问共享存储。`WalkBuilder` 依赖真实路径遍历，因此在 SAF 路径上禁用；
本 crate 只使用 `ignore::gitignore::GitignoreBuilder`，由调用方维护目录作用域栈：

```
push_scope("", root_ignore_sources)
classify(root_entries)
  push_scope("src", src_ignore_sources)
  classify(src_entries)
  pop_scope()
pop_scope()
```

`push_scope` 的相对目录必须正好扩展当前栈顶一层组件；`classify` 返回当前目录的全部
有效条目（被忽略的条目保留并带 `ignored = true`）。

## API 要点

- `IgnoreSource { name, contents }`：`name` 为 `.gitignore`、`.ignore` 或
  `.git/info/exclude`；`contents` 为原始字节。同名目录内 `.ignore` 优先于
  `.gitignore`，其它来源最低；更深目录的作用域整体覆盖更浅目录。
- `TreeEntry { name, document_id, kind, size_bytes, last_modified_millis }`：
  `document_id` 只透传，供 Kotlin 拼子目录 URI。
- `ClassifiedEntry { entry, ignored, relative_path }`：`relative_path` 相对工作区根、
  使用 `/` 分隔。
- 排序：目录在前，然后按名称的简单 Unicode 小写比较，再按原始名称字节序与
  `document_id` 兜底，与系统 locale 无关。
- 忽略语义：嵌套 `.gitignore`/`.ignore`、根 `.git/info/exclude`、否定规则、目录规则
  （只对目录生效）、`/` 锚定、`**`、父目录继承；父目录被排除时子项不能被更深规则重新
  包含。已知偏差：不处理嵌套仓库边界，不做 `core.ignoreCase`（始终大小写敏感），
  不支持 Android 上不可得的全局 gitignore。`.git` 目录按普通目录返回，是否遍历由
  Kotlin 决定（本项目的枚举会话不进入它）。

## 防御性上限

| 限制 | 值 | 行为 |
|---|---|---|
| 忽略文件大小 | 512 KiB | 视为不存在并记日志 |
| 忽略文件解析 | 非法 UTF-8、NUL、超长行、非法 glob | 整个来源视为不存在并记日志 |
| 单个名称 | 4 KiB | 忽略来源跳过；非法/超长条目名跳过并记日志 |
| 作用域栈深度 | 64 | 返回 `ScopeTooDeep` 错误 |

单目录 20 000 条、整树 200 000 条与深度 32 的用户侧上限由 Kotlin 的
`WorkspaceEnumerationSession` 执行。

## 依赖

新增依赖只有 `ignore = "0.4"`（当前锁定 0.4.25），按 `conventions.md` §6：

1. 许可证：`MIT OR Unlicense`，兼容本项目 `MIT OR Apache-2.0`。
2. 维护状态：ripgrep 官方维护，最近 12 个月持续发布。
3. 体积影响：带来 `globset`、`bstr`、`walkdir`、`same-file`、`crossbeam-*` 等纯 Rust
   依赖（`WalkBuilder` 相关代码不会被调用）；不增加 Android 依赖、权限或 Java/Kotlin
   体积。
4. 替代方案：在 Kotlin 重写 gitignore 匹配器会失去与 ripgrep 的语义一致性；使用
   `WalkBuilder` 需要真实路径，与 SAF 模型冲突；只使用 `gitignore` 匹配模块是唯一同时
   满足语义与边界的选择。
5. FFI/线程复杂度：只经 `rcode-ffi` 新增一个同步对象，调用为 Kotlin→Rust 单向、
   每次以单目录条目数为界，不引入回调、全局注册表或新线程。

## 测试与基准

- `cargo test -p rcode-workspace`：单元测试覆盖作用域校验、优先级、否定、目录规则、
  父目录排除、上限、排序与畸形输入；`tests/oracle.rs` 用真实临时目录与
  `ignore::Walk` 逐条对拍；`tests/check_ignore_fixture.rs` 回放由
  `git check-ignore --no-index` 导出的 fixture。
- `cargo bench -p rcode-workspace`：`classify_100k_entries`（单个 10 万条目录的忽略匹配
  与排序）与 `push_classify_pop_5x20k`（5 个 20 000 条目录作用域栈）。实测结果记录在
  任务单交接记录中。
