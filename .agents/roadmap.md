# 路线图

每个里程碑（M）都有明确的验收标准。Agent 不得跳过未完成的里程碑去做后续功能，除非 ADR 中记录了例外。

## 当前状态

> 当前里程碑：**M1 核心编辑器**（T-0020 高亮接入渲染实现完成，待审查；T-0019 增量高亮已在 `main`）

---

## M0 项目奠基

目标：搭建可编译、可测试、可被 agent 安全修改的空骨架。

任务：
- [x] Gradle 工程（Kotlin DSL，Compose，最低 API 24，见 backlog Q3）
- [x] Rust workspace（`core/`），包含 `cargo test` 通过的空库
- [x] cargo-ndk + Gradle 任务，生成 `arm64-v8a` 的 `.so`（见 backlog Q4，暂不含 `x86_64`）
- [x] UniFFI 生成 Kotlin 绑定，有一个 `ping()` 函数端到端可调用
- [x] CI：Rust fmt/clippy/test，Kotlin lint/unit test，assembleDebug

验收：
- `./gradlew assembleDebug` 成功
- `cargo test --workspace` 成功
- 应用启动后界面显示 Rust 返回的版本号
- CI 绿灯

---

## M1 核心编辑器（约 4–6 周，人力估算）

目标：能打开、编辑、保存一个文件，并能正确显示语法高亮。

### 1.1 范围

包含（功能来自原路线图，未增减）：
- 文件选择（Storage Access Framework）
- 打开/保存文本文件（UTF-8，自动检测 BOM 和换行符 LF/CRLF）
- 文本缓冲区（Rust，rope 结构），支持撤销/重做
- 自定义绘制编辑器视图（仅绘制可见行）
- 基础语法高亮（tree-sitter：至少 Kotlin、Rust、JSON、Markdown、Python）
- 软换行开关、行号、字号调整
- 自动保存草稿（崩溃恢复）

不包含（留给后续里程碑，避免 M1 膨胀）：
- 多标签、文件树、文件夹级搜索、主题切换、设置页（M2）
- LSP、诊断、补全（M3）
- 非 UTF-8 编码的读写（见 backlog 待确认 Q1）

### 1.2 实施顺序（依赖图）

M1 分两段推进。第一段（M1.0 最小编辑器纵切）是进入 M1 后的第一步：启动即进入编辑界面，可用输入法输入文本，但暂不涉及文件读写。

**M1.0 最小编辑器纵切（第一步，必须先完成）**：
- 启动应用直接进入编辑界面，内容为内存中的 `untitled.txt`（无文件选择）
- 输入：软键盘英文输入、中文输入法（拼音等）组合输入、删除、回车、方向键
- 只需保证进程存活期间内容正确；未保存、进程被杀的数据丢失由 M1 后续任务（草稿）处理
- 不包含：撤销重做、语法高亮、SAF、保存、rope（使用临时实现，T-0007 替换）

```
[M1.0]  启动即编辑 untitled.txt ── 输入法（InputConnection）── 最小 Canvas 渲染
                  │
[Rust 层]                         [FFI]              [Android 层]
buffer ──► undo/redo ──┐
  │                    ├──► 编辑会话 FFI ──► 文件打开(SAF) ──► 可见行渲染 ──► 光标/选区 ──► IME
codec(BOM/换行) ───────┘        │   │                 │                              │
                                │   └──► 原子保存 ────┘                              │
                                │                                                   │
syntax(框架+JSON/Markdown) ─► 其余语言 ─┴──────────────► 高亮接入渲染                  │
                                                                                    │
草稿保存 ──► 草稿恢复（进程被杀验证）                            软换行/行号/字号 ◄─┘
                                                     端到端 UI 测试 ◄── 保存 + 输入
                                                     性能验收（10 MB）◄── 渲染 + 高亮
```

任务编号与状态见 `tasks/backlog.md` 的 “Ready（M1）” 与 “Backlog（M1）”。

### 1.3 验收标准（细化后，可测量）

| 编号 | 验收项 | 判定方法 |
|---|---|---|
| A0 | M1.0：冷启动后直接显示 `untitled.txt` 编辑界面，无需任何操作 | 手动用例 + Compose UI 测试 |
| A0.1 | M1.0：英文软键盘输入、删除、回车、方向键，显示与预期一致 | 手动用例（真机）+ 仪器测试（如可行） |
| A0.2 | M1.0：中文输入法（拼音）组合输入时显示组合文本（下划线），选词提交后内容正确，取消组合不残留 | 手动用例（真机，至少一款系统输入法） |
| A0.3 | M1.0：屏幕旋转、切后台再回来，内容与光标位置保持 | 手动用例 |
| A1 | 10 MB UTF-8 文本，从用户选定文件到首屏文本绘制完成 < 500 ms | Macrobenchmark，或 tracing span 计时；中端机，测试文件构成见 backlog 待确认 Q10 |
| A2 | 10 MB 文件滚动时 > 16 ms 的帧 < 5% | Frame timing（Macrobenchmark） |
| A3 | 打开 1 个 10 MB 文件后空闲内存 < 150 MB | Android Studio Profiler |
| A4 | 缓冲区属性测试：随机编辑序列后，与 `String` 参考实现的文本、行数、行内容、字符/字节转换完全一致 | `proptest`，每次 CI 至少 1000 个用例 |
| A5 | 撤销/重做：对任意编辑序列，全部 undo 后回到初始文本；全部 redo 后回到最终文本；新编辑清空 redo 栈 | `proptest` + 单元测试 |
| A6 | 保存往返一致：未编辑的 UTF-8 / UTF-8 BOM / LF / CRLF 样本，打开后保存，字节与原文件完全一致（LF/CRLF混合文件例外） | 样本 fixture 测试（Rust）+ 仪器测试（Kotlin） |
| A7 | 编辑后保存：内容与缓冲区一致；保存失败时原文件内容不变 | 仪器测试（注入失败） |
| A8 | 草稿：编辑后进程被杀（`adb shell am force-stop` 或等效手段），重新打开应用**自动以 dirty 状态恢复最新草稿（无恢复对话框）**，恢复内容与杀前一致；恢复后可保存或丢弃 | 手动用例 + 仪器测试 |
| A9 | 草稿写入中途失败，不破坏上一份有效草稿 | 单元测试（模拟写入失败） |
| A10 | 高亮：每种语言的快照（`insta`）稳定；增量重解析结果与全量解析结果一致 | `insta` 快照 + `proptest` |
| A11 | 编辑、撤销、保存、高亮在 M1 结束时，Rust 核心覆盖率 ≥ 80%（buffer / codec / syntax） | `./scripts/coverage.sh`（`cargo llvm-cov` 行覆盖率，CI `coverage` job 硬门禁；工具引入见 backlog Q12，落地任务 T-0026） |
| A12 | 关键用户流程 Compose UI 测试通过：打开文件 → 输入 → 撤销 → 保存 → 重新打开核对内容 | Compose UI Test（仪器测试） |

### 1.4 M1 完成的条件

- A1–A12 全部通过，结果记录到 `docs/` 或任务单交接记录中（附实际命令和数值）
- 成功指标表（`goals.md` §5）的数值用 M1 实测数据校准并更新
- 所有 M1 任务在 `backlog.md` 中归档到 “已完成”

---

## M2 日常可用

功能：
- 多标签页
- 文件树（打开文件夹，忽略 `.gitignore` 规则）
- 当前文件查找/替换（支持正则）
- 全局搜索（Rust，grep-regex + ignore，结果流式返回）
- 主题（浅色/深色，至少 2 套）
- 设置页（字体、字号、缩放、自动保存间隔）
- 外部文件变化检测

验收：
- 在 10 万文件的目录中，全局搜索首条结果 < 1 s
- 所有设置在重启后保留
- 主要页面通过 Compose UI 测试

---

## M3 代码智能

功能：
- LSP 客户端（Rust，lsp-types + tokio），支持一种语言服务器起步
- 诊断（错误/警告下划线）
- 补全（基础）
- 跳转定义、悬停信息

注意：Android 上运行本地语言服务器的可行性需要先做 ADR（见 `decisions/`）。

验收：
- 至少一种语言的诊断与补全端到端可用
- LSP 崩溃不影响编辑器主进程

---

## M4 工具（按需）

- Git 基础：状态、diff、提交（仅本地）
- 内置终端（评估 `alacritty_terminal` 或 `vte`）

---

## M5 远程（待定）

- SSH/SFTP（russh）
- 插件机制评估（建议优先考虑 WASM，需单独 ADR）

---

## 变更规则

- 修改里程碑范围需新增 ADR，并在本文件记录变更原因和日期。
- 功能完成后勾选对应复选框，并在 `tasks/backlog.md` 归档。
- 细化验收标准（不改变范围）可直接修改本文件，并在“当前状态”记录日期。
- 2026-11-24：细化 M1 的范围边界、实施顺序与验收标准 A1–A12；范围本身未变。
- 2026-12-02：起草 T-0022（草稿自动保存）任务单，细化存储格式、触发策略与 A9 测试方案；M1 范围未变。
- 2026-12-02：T-0022 实现完成（`platform/draft` + `state/DraftAutosaveController` + ViewModel/Activity 接线），JVM 测试与构建通过；M1 范围未变。
- 2026-12-02：T-0022 由 HBcao 审查通过；起草 T-0023（草稿恢复流程）任务单，待确认 6 个决策；M1 范围未变。
- 2026-12-02：按人类决定细化 A8：启动时直接以 dirty 状态自动恢复**最新**一份草稿，不弹恢复对话框；多草稿/多标签页与文件变化检测留到 M2。M1 范围未变。
- 2026-11-24：在 M1 前端新增“M1.0 最小编辑器纵切”（启动即编辑 untitled.txt + 输入法），作为 M1 第一步。M1 范围未变，仅调整顺序；IME 实现方案为 (a)（自定义 View + AndroidView），记录于 ADR-0002。
- 2026-12-02：起草 T-0017（高亮框架与 JSON/Markdown 首批 grammar）任务单，明确 tree-sitter 选型/备选、grammar 与 query 交付方式、类别与 API 契约，并记 ADR-0004 与 §6 依赖审批为前置；发现 §1.2 依赖图与 backlog 的 T-0017 语言顺序不一致，记为 Q-T17-8 待人类决定。M1 范围未变。
- 2026-12-02：按 Q-T17-8 的人类决定把 §1.2 依赖图的 `syntax(框架)` 改为 `syntax(框架+JSON/Markdown)`，语言顺序以 backlog 为准。M1 范围未变。
- 2026-12-02：T-0017 实现完成（`core/crates/rcode-syntax`：tree-sitter 0.27.2 + tree-sitter-highlight 0.27.2 + tree-sitter-json 0.24.8 + tree-sitter-md 0.5.4；JSON/Markdown span 输出、快照/属性测试、Criterion 基准、arm64-v8a 交叉编译；未接 FFI/jniLibs），同日由 HBcao 审查通过，待合入 `main`。M1 范围未变。
- 2026-12-02：起草 T-0018（Kotlin/Python/Rust grammar 与扩展名映射）任务单，明确 `Language::from_path`、query vendor、capture 审计扩展与体积上限，并把 Kotlin grammar 的第三方来源与 §6 审批列为前置（Q-T18-1..8）。M1 范围未变。
- 2026-12-02：T-0019 实现完成（`SyntaxSession` 增量树 + 捕获缓存、自研单层 `QueryCursor` 遍历、`tree-sitter-highlight` 降为 dev-dependency oracle、错误树全量回退；11 份 `insta` 快照逐字节不变，五语言增量==全量属性测试、oracle 对拍、4 KiB/1 MiB 增量基准与 `cargo ndk` 均通过）；同日人类批准 D1–D5 与 ADR-0004 修订，**待人类合入 `main`**。M1 范围未变。
- 2026-12-02：起草 T-0020（高亮接入渲染）任务单：确定 `viewport` 携带窗口 span、`set_language_hint`、Rust 内 `TextEdit` 队列与 `Dispatchers.Default` 单 worker 的候选方案，明确首次全量 parse（10 MB JSON 4.38 s / Markdown 23.66 s）与 4 ms 同步预算的取舍、18 类主题色板与降级路径；Q-T20-1..11 待人类确认。M1 范围未变。
- 2026-12-03：T-0020 实现完成（`SyntaxSession::spans`、`rcode-ffi` 的 `SyntaxLanguage`/`HighlightKind`/`HighlightSpan`/`HighlightRefresh`、`TextEdit` 队列与独立语法锁、`viewport` 窗口 span、`SyntaxHighlightController` 单 worker 防抖调度、run 预计算与 18 类浅色色板、降级路径），Rust/Kotlin 检查与基准通过，**待审查**；`connectedDebugAndroidTest` 与手动五语言验证因无真机未运行。M1 范围未变。
- 2026-12-03：起草 T-0026（Rust 覆盖率门禁）任务单：确定用 `cargo-llvm-cov` 统计 buffer（`rcode-buffer`）/ codec（`rcode-fs`）/ syntax（`rcode-syntax`）的行覆盖率、排除测试代码、独立 coverage job 与报告 artifact 的候选方案；基线数值待安装工具后测量，Q-T26-1..8 待人类确认。M1 范围未变。
- 2026-12-03：T-0026 落地 A11：新增 `scripts/coverage.sh`（`cargo llvm-cov` 行覆盖率，排除测试代码，`MIN_LINES` 默认 80）与独立 `coverage` CI job（硬门禁 + `rust-coverage` artifact）；A11 从“工具待引入”变为可执行检查。M1 范围未变。
