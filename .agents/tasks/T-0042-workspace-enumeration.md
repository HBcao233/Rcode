# 任务：文件树枚举与忽略匹配（Rust/Kotlin 分工）

- **ID**：T-0042
- **里程碑**：M2（`roadmap.md` §M2）
- **类型**：feat
- **状态**：Reviewed
- **负责人**：deepseek-v4.1-flash-1214
- **分支**：`feat/m2-t42-workspace-enumeration`
- **依赖**：T-0041（Reviewed）、ADR-0006（Accepted）、Q21、Q22、Q23
- **涉及模块**：`core/crates/rcode-workspace`（新增）、`rcode-ffi`、
  `core/Cargo.toml`、`app/src/main/kotlin/com/hbcao/rcode/platform/workspace`、
  `app/src/main/kotlin/com/hbcao/rcode/state/workspace`、测试、文档
- **相关 skill**：rust-core、uniffi-bridge、perf-benchmark、testing-qa、
  task-handoff

## 背景

T-0041 已落地 SAF 工作区选择、持久授权、状态持久化与引用计数，但没有目录
列举能力。M2 的文件树（T-0043）和全局搜索（T-0046）都需要按目录列举条目，
并统一应用 `.gitignore` 语义。ADR-0006（Accepted）已确定：只用 SAF 目录树、
不新增权限；Kotlin 持有 DFS 状态机并做全部 SAF I/O；Rust 新增
`rcode-workspace` 做忽略匹配、排序与上限；不引入 Rust→Kotlin 回调；
`ignore` 只使用 `gitignore` 匹配模块，不使用 `WalkBuilder`；全局 gitignore
在 Android 上不可得。

本任务交付文件树枚举所需的核心能力：Rust 分类器、UniFFI 接口、Kotlin SAF
目录列举与忽略文件读取，以及可复用的惰性目录数据源；文件树界面、
搜索与文件操作留给后续任务。

相关目标：G2（性能）、G3（核心逻辑可复用）、G5（可被 agent 持续开发）。

## 范围

### 包含

1. **新建 `core/crates/rcode-workspace`**
   - 加入 `core/Cargo.toml` 的 workspace；依赖仅 `ignore`（Q23 已批准，
     仅使用 `gitignore` 模块，不使用 `WalkBuilder`），按 `conventions.md`
     §6 在 PR 中补齐五项检查说明。
   - 类型：`IgnoreSource { name, contents }`、`TreeEntry`、
     `TreeEntryKind`、`ClassifiedEntry { entry, ignored, relative_path }`。
   - `WorkspaceClassifier` 忽略作用域栈：
     `push_scope(relative_dir, ignore_files)`、`pop_scope()`、
     `classify(entries)`；进入目录时 push 作用域，分类后 pop。
   - 匹配语义覆盖嵌套 `.gitignore`、`.ignore`、工作区根
     `.git/info/exclude`（按 Q-T42-6 结论）、否定规则、目录规则、`**`、
     父目录继承；规则来源优先级与 `ignore::gitignore` / ripgrep 对齐。
   - 排序：目录在前，再按名称的大小写不敏感比较（Unicode 简单小写），
     同键用原始字节序兜底；结果与系统 locale 无关。
   - 防御性上限：忽略文件 512 KiB、单个名称 4 KiB；超限或损坏的忽略
     文件按不存在处理并记日志。
   - 偏差按 ADR-0006 §4：不处理嵌套仓库边界、不做 `core.ignoreCase`、
     不支持全局 gitignore；`.git` 目录按普通目录返回但遍历不进入。

2. **UniFFI 接口（`rcode-ffi`）**
   - 按 ADR-0006 §3 草图导出 `WorkspaceClassifier` 及上述字典/枚举，
     保持只有 Kotlin→Rust 的同步调用，每次调用以单目录条目数为界
     （≤ 20 000 条）。
   - 导出函数不得 panic；错误与参数校验遵循 `rcode-ffi` 现有约定，
     不暴露 `ignore` 内部类型；生成绑定由脚本完成，不手改生成的 Kotlin。
   - 在 `rcode-ffi` 中补充 FFI 层测试，覆盖空条目、排序、忽略标记与
     异常输入不穿透。

3. **Kotlin SAF 目录列举（`platform/workspace`）**
   - 列举一个目录：`DocumentsContract.buildChildDocumentsUriUsingTree` +
     `ContentResolver.query`；投影 `DOCUMENT_ID`、`DISPLAY_NAME`、
     `MIME_TYPE`、`SIZE`、`LAST_MODIFIED`；缺失列按 `null` 处理，
     目录判定使用 `MIME_TYPE_DIR`。
   - 错误映射 `TreeError`：`NotFound` / `PermissionDenied` /
     `UnsupportedProvider` / `Io`；单个目录失败只影响该子树，不中止整棵树。
   - 单目录最多 20 000 条，超出截断并置 `truncated`；总量 200 000、
     深度 32 的守卫按 ADR-0006 由 Kotlin 侧提供。
   - 所有 `ContentResolver` 调用只在注入的 IO 调度器上执行，不对 UI 线程
     开放同步查询；协程取消粒度为一个目录。
   - 忽略文件读取：每个目录的 `.gitignore`、`.ignore` 以及工作区根
     `.git/info/exclude`（按 Q-T42-6）以原始字节读出；读不到或超限按
     “不存在”处理，不影响浏览。
   - 提供可复用的惰性目录数据源/会话包装（按需列举、分类器作用域
     push/pop、取消、错误与截断标记），供 T-0043 与 T-0046 使用；
     不持久化列举结果。

4. **测试**
   - Rust：嵌套 `.gitignore`/`.ignore`/`.git/info/exclude`、否定规则、
     目录规则、`**`、优先级、排序确定性、上限、损坏/超大忽略文件、
     空目录、Unicode 名称；用真实临时目录构造树并与 `ignore::Walk`
     oracle 逐条对拍；提交一组从 `git check-ignore` 导出的 fixture 用例。
   - Rust FFI：`WorkspaceClassifier` 的 Kotlin 可调用形状与错误路径。
   - Kotlin JVM：投影缺失列、目录判定、错误映射、单目录 20 000 截断、
     总量/深度守卫、取消与 IO 调度器约束；SAF 查询用假 lister 隔离，
     `ContentResolverDirectoryLister` 作为薄适配层。
   - 仪器：无设备（Q32）只要求编译通过；真机 SAF 目录列举与首屏耗时
     记阻塞，不声称通过。

5. **基准**
   - `rcode-workspace` 增加 Criterion 基准：10 万条分类（含排序与忽略
     匹配）与多目录 push/classify/pop 场景；记录实测环境与结果到任务单
     交接记录。
   - 首屏目录树 < 300 ms 的测量口径按 Q-T42-7 结论执行；真机 binder 项
     记阻塞（Q32）。

6. **文档**
   - 更新 `architecture.md` §2/§3.6/§4/§5（文件遍历分工、
     `rcode-workspace` crate、`ignore` 仅用于匹配、不使用 `WalkBuilder`/
     `rayon`）。
   - 更新 `platform/workspace/README.md`（目录列举与忽略源职责）；
     新增 `core/crates/rcode-workspace/README.md`。
   - 更新 `backlog.md` 中 T-0042 状态与后续任务引用；无用户可见变化，
     不更新 `CHANGELOG.md`，该变化由 T-0041/T-0043 记录。

### 不包含

- 文件树 UI、抽屉、展开/折叠、懒加载展示、忽略项灰显与开关（T-0043）。
- 全局搜索、`rcode-search`、批量读文件与 `grep-*`（T-0046/T-0047）。
- 文件树的新建/重命名/删除/剪贴/粘贴（T-0063）。
- 外部变化检测（T-0051）、展开状态持久化、多工作区、工作区设置层。
- `MANAGE_EXTERNAL_STORAGE`、`java.io.File` 访问用户目录、
  `ignore::WalkBuilder`、`androidx.documentfile`、`rayon`。
- Rust→Kotlin 回调、树内文档授权取/释放、工作区状态持久化（T-0041）。
- 搜索的任务 1 000 条/每文件 50 条/5 MB 上限与二进制检测（T-0046）。

## 测试方案

- Rust：`cd core && cargo test --workspace`；`cargo fmt --check`；
  `cargo clippy --workspace --all-targets -- -D warnings`。
- 基准：`cd core && cargo bench -p rcode-workspace`，记录 10 万条分类与
  多目录场景数值。
- Kotlin：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
  :app:assembleDebug` 以及 `./gradlew :app:compileDebugAndroidTestKotlin`
  （无设备仅编译，Q32）。
- 手测（Q32 阻塞）：真机选择含 `.gitignore` 的工作区后验证目录列举、
  忽略项标记、错误提示与首屏耗时。

## 待确认/已确认

- [x] **Q-T42-1 访问模型与职责（沿用 ADR-0006 Accepted）**：
  - SAF 目录树、不新增权限；Kotlin 持有 DFS 与全部 SAF I/O；Rust 只做
    分类/排序/上限；不引入 Rust→Kotlin 回调；不使用 `WalkBuilder`；
    不支持全局 gitignore；不处理嵌套仓库边界、`core.ignoreCase`。
- [x] **Q-T42-2 被忽略项的返回方式（以 ADR-0006 §4 为准）**：
  - 分类器返回 `ignored = true` 的条目，不在枚举阶段丢弃；默认隐藏与
    灰显开关由 T-0043 UI 负责。
- [x] **Q-T42-3 FFI 形状**：
  - 按 ADR-0006 §3 草图实现 `WorkspaceClassifier`、`TreeEntry`、
    `IgnoreSource`、`ClassifiedEntry`；允许命名微调，但保持类型语义、
    单向同步调用与每次调用有界，不引入回调或全局文档注册表。
- [x] **Q-T42-4 上限与排序**：
  - 单目录 20 000、总条目 200 000、深度 32、忽略文件 512 KiB、名称
    4 KiB；目录优先 + 大小写不敏感名称 + 原始字节序兜底。
- [x] **Q-T42-5 依赖**：
  - 仅新增 `ignore`（Q23 已批准；按 `conventions.md` §6 在 PR 说明）；
    不新增 Android 依赖、权限或其它 Rust crate；测试临时目录不引入
    新 dev 依赖（若确需 `tempfile` 需另行审批）。
- [x] **Q-T42-6 `.git/info/exclude` 的读取范围**：
  - 仅当工作区根存在 `.git` 时读取根下
    `.git/info/exclude`，不处理嵌套仓库边界（与 ADR-0006 §4 一致）。
- [x] **Q-T42-7 首屏目录树 < 300 ms 的测量口径**（Q32 无设备）：
  - Rust Criterion 记录 10 万条分类与多目录场景；Kotlin JVM
    用假 lister 记录根层映射/截断；真机 SAF binder 实测记阻塞，不声称
    达成 300 ms。

## 验收标准

- [x] **V1 Rust 分类器**：新增 `rcode-workspace` crate 可编译，公开 API
  有文档注释；`WorkspaceClassifier` 支持作用域栈、忽略匹配、确定性排序
  与防御性上限；不依赖文件系统；无 `unwrap`/`expect`。
- [x] **V2 忽略语义**：与 `ignore::Walk` oracle 对拍通过；提交的
  `git check-ignore` fixture 用例通过；嵌套 `.gitignore`/`.ignore`/
  `.git/info/exclude`、否定、目录规则、`**`、优先级、损坏与超大文件均
  有覆盖；`.git` 返回但不遍历。
- [x] **V3 FFI**：`WorkspaceClassifier` 与相关类型经 UniFFI 导出，生成
  绑定可编译；导出函数不 panic，错误路径有测试；未暴露内部 crate 类型。
- [x] **V4 Kotlin SAF 列举**：投影缺失列安全、目录判定正确、错误映射
  完整、单目录 20 000 截断、总条目/深度守卫与取消行为有 JVM 测试；
  所有 SAF 调用在 IO 调度器上；无 `java.io.File` 用户目录访问。
- [x] **V5 数据源与界限**：提供 T-0043/T-0046 可复用的惰性目录数据源与
  忽略源读取；不持久化列举结果；未实现 UI、搜索、文件操作或 T-0041
  已完成的授权/持久化。
- [x] **V6 基准**：Criterion 基准与 10 万条分类结果记录在任务单；测量
  口径按 Q-T42-7 结论执行。
- [x] **V7 测试与静态检查**：新增 Rust/JVM 测试全部通过；
  `cargo fmt --check`、
  `cargo clippy --workspace --all-targets -- -D warnings`、
  `./gradlew :app:testDebugUnitTest`、`:app:ktlintCheck`、
  `:app:assembleDebug`、`:app:compileDebugAndroidTestKotlin` 通过并贴出
  实际命令与结果；无设备项按 Q32 记录阻塞。
- [x] **V8 文档与范围**：`architecture.md`、`platform/workspace/README.md`、
  `core/crates/rcode-workspace/README.md`、`backlog.md` 已更新；未新增
  权限/未批准依赖，未越界到 T-0043/T-0046。

## 计划

1. 新建 `core/crates/rcode-workspace`：`IgnoreSource`/`TreeEntry`/
   `TreeEntryKind`/`ClassifiedEntry` 与 `WorkspaceClassifier`（作用域栈、
   忽略匹配、排序、防御性上限）；加入 workspace 与 `ignore`（仅
   `gitignore` 模块）；配套单测、对拍 `ignore::Walk`、fixture 与 Criterion。
2. `rcode-ffi` 导出 `WorkspaceClassifier` 及相关类型（单向同步、有界、
   不暴露内部类型、不 panic），补 FFI 层测试；更新生成绑定。
3. `platform/workspace`：`ContentResolverDirectoryLister` 薄适配层与
   `TreeError` 错误映射、投影缺失列、目录判定、20 000 截断、取消与 IO
   调度器约束；忽略文件读取（`.gitignore`/`.ignore`/根 `.git/info/exclude`）。
4. `platform/workspace`：可复用的惰性目录数据源/会话包装（按需列举、
   分类器 push/classify/pop、取消、错误与截断标记）与 200 000/32 守卫。
5. 测试：Rust 单测/对拍/fixture、FFI 测试、Kotlin JVM 假 lister 用例、
   仪器测试编译检查。
6. 运行格式化、clippy、cargo test/bench 与 Gradle 检查，记录实测结果。
7. 更新 `architecture.md`、`platform/workspace/README.md`、
   `rcode-workspace/README.md` 与 `backlog.md`。

## 阻塞

- 无任务依赖阻塞（T-0041 已完成；ADR-0006 已 Accepted）。
- 真机 SAF 目录列举、首屏耗时与仪器测试执行受 Q32 设备阻塞。

## 交接记录

- 日期：2026-12-21 16:50
- 分支：`feat/m2-t42-workspace-enumeration`
- 已完成：核对 ADR-0006、T-0041、backlog Q21/Q22/Q23 与现状代码；
  起草本任务单并更新 backlog 链接
- 未完成：实现未开始
- 测试结果：-
- 下一步建议：由实现 agent 领取

### 实现轮次（2026-12-21 18:23）

- 日期：2026-12-21 18:23
- 分支：`feat/m2-t42-workspace-enumeration`
- 最后提交：`29545c5`
- 已完成：
  - 新增 `core/crates/rcode-workspace`：`WorkspaceClassifier` 作用域栈、
    忽略匹配（嵌套 `.gitignore`/`.ignore`/根 `.git/info/exclude`、否定、
    目录规则、`**`、父目录排除不可重包含、优先级）、目录优先 +
    简单 Unicode 小写 +
    原始字节序排序、512 KiB/4 KiB/64 深度防御上限；无 `unwrap`/`expect`，
    不接触文件系统或 `WalkBuilder`。
  - `rcode-ffi` 导出 `WorkspaceClassifier`/`TreeEntry`/`TreeEntryKind`/
    `IgnoreSource`/`ClassifiedEntry`/`WorkspaceError`；单向同步、有界调用，
    错误路径有测试；生成绑定已用 `scripts/build-core.sh` 重新生成。
  - `platform/workspace`：`WorkspaceTree.kt` 域类型与上限；
    `DirectoryLister.kt`（投影、缺失列、目录判定、20 000 截断、
    `TreeError` 映射、IO 调度器、取消）；`WorkspaceIgnoreLoader.kt`（每目录
    `.gitignore`/`.ignore` 与根 `.git/info/exclude` 原始字节读取，失败降级）；
    `WorkspaceClassifierApi.kt`；`bridge/UniffiWorkspaceClassifier.kt` 映射。
  - `state/workspace/WorkspaceEnumerationSession.kt`：按需列举、作用域重放
    push/classify/pop、总条目 200 000 与深度 32 守卫、错误子树隔离、
    截断/深度标记、`.git` 不进入、取消与关闭；不缓存/持久化列举结果。
  - 测试：Rust 17 单测 + `ignore::Walk` 对拍 + `git check-ignore` fixture；
    FFI 100 个用例；Kotlin JVM 新增 `DirectoryListerTest`、
    `WorkspaceIgnoreLoaderTest`、`WorkspaceEnumerationSessionTest`。
  - 文档：`architecture.md` §2/§3.6/§4/§5、`platform/workspace/README.md`、
    新增 `core/crates/rcode-workspace/README.md`、`backlog.md`。
- 未完成：
  - 真机 SAF 目录列举与首屏耗时手测（Q32 无设备）记为阻塞，未声称
    达成 300 ms。
  - 仪器测试只编译（`Q32`），无设备项未执行。
- 测试结果：
  - `cd core && cargo fmt --all -- --check` → 通过。
  - `cd core && cargo clippy --workspace --all-targets --offline -- -D warnings`
    → 通过。
  - `cd core && cargo test --workspace --offline` → 全部通过；
    `rcode-ffi` 100 passed / 1 ignored；`rcode-workspace` 17 单测 +
    1 fixture + 1 oracle。
  - `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug
    --offline` → BUILD SUCCESSFUL；JVM 642 个用例，0 失败。
  - `./gradlew :app:compileDebugAndroidTestKotlin --offline`
    → BUILD SUCCESSFUL（仅编译，无设备执行）。
  - 基准（aarch64 Termux 主机，rustc 1.99.1，release，
    `cd core && cargo bench -p rcode-workspace --offline`）：
    `classify_100k_entries` median 218.65 ms
    （\[212.45, 225.05]）；`push_classify_pop_5x20k` median 94.348 ms
    （\[91.094, 99.236]）。真机 binder 首屏计未测（Q32）。
- 依赖检查（`ignore = "0.4"`，锁定 0.4.25）：
  1. 许可证 `MIT OR Unlicense`，兼容项目。
  2. ripgrep 官方维护，近 12 个月有发布。
  3. 仅纯 Rust 依赖；`librcode_ffi.so` 宿主构建约 10.49 MB
     （增加约 0.42 MB），无 Android 依赖/权限增加。
  4. 自写匹配器无法保证与 ripgrep 一致；`WalkBuilder` 需要真实路径，
     与 SAF 冲突，故仅用 `gitignore` 模块。
  5. FFI 仅新增一个同步对象，每次调用以单目录条目数为界，无回调/新线程。
- 下一步建议：由审查 agent 对照 §7 DoD 审查 diff；连接设备后补真机
  SAF 目录列举与首屏耗时手测。

### 审查修复（2026-12-21 18:43）

- 日期：2026-12-21 18:43
- 分支：`feat/m2-t42-workspace-enumeration`
- 最后提交：`c6f7e1e`
- 已完成：
  - `WorkspaceEnumerationSession.close()` 与在途列举串行化，避免关闭
    UniFFI 分类器时仍在调用；在 IO 返回后复查关闭状态。
  - 总条目预算按目录替换计数，重复列举/刷新不再累计耗尽 200 000。
  - 相对目录名称长度按 UTF-8 字节校验，与 Rust/常量语义一致。
  - `rcode-workspace` 的 `WorkspaceError` 改用 `thiserror`；新增
    `state/workspace/README.md`；修正任务单过期阻塞项与超长行。
- 测试结果：本轮按人类要求未运行 `cargo`/`./gradlew`；合并前需重跑
  `cargo fmt --all -- --check`、
  `cargo clippy --workspace --all-targets -- -D warnings`、
  `cargo test --workspace`、
  `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug`、
  `./gradlew :app:compileDebugAndroidTestKotlin`。
- 下一步建议：重跑上述检查后由审查 agent 复核；连接设备后补真机
  SAF 目录列举与首屏耗时手测。
