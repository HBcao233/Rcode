# 任务：高亮框架与 JSON/Markdown 首批 grammar

- **ID**：T-0017
- **里程碑**：M1（G3；A10 的框架与首批 grammar 部分）
- **类型**：feat
- **状态**：Review
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`feat/m1-t17-syntax-framework`（任务单起草于 `docs/m1-t17-syntax-framework`）
- **涉及模块**：`core/crates/rcode-syntax`（新建）、`core/Cargo.toml`、`core/Cargo.lock`、`core/crates/rcode-syntax/{README.md,src,queries,benches,tests}`、`THIRD_PARTY_NOTICES.md`（新建）、`.agents/decisions/0004-syntax-highlighting.md`（新建，Proposed）、`architecture.md` §3/§5、本任务单、`tasks/backlog.md`
- **相关 skill**：rust-core、testing-qa、perf-benchmark

## 背景

`goals.md` G3 要求“文本缓冲、搜索、语法高亮、LSP 等放在 Rust 核心库中”，G2 要求大文件下滚动与启动性能不被拖垮；`roadmap.md` M1 范围包含“基础语法高亮（tree-sitter：至少 Kotlin、Rust、JSON、Markdown、Python）”，验收 **A10** 为“每种语言的快照（`insta`）稳定；增量重解析结果与全量解析结果一致”。

现状：`core/` 只有 `rcode-buffer`、`rcode-fs`、`rcode-ffi`，没有语法高亮；`architecture.md` §2 已经把 `syntax/` 划给 Rust（“tree-sitter 增量解析、高亮 span 生成”），§5 依赖表写着“语法高亮 | `tree-sitter` + 各语言 grammar | 增量解析（需 ADR 确认）”。

前置决策：

- **Q11 已确认**语言集为 Kotlin、Rust、JSON、Markdown、Python，并要求确认各 tree-sitter grammar 许可证（预计 MIT）。
- **Q13 已确认**预计新增 `tree-sitter` 及各 grammar，但按 `conventions.md` §6，实际引入的每个 crate 仍要逐项回答许可证/维护/体积/替代方案/FFI 复杂度，并在 PR 中获批。
- 因此本任务的前置产物是 **ADR-0004（高亮框架与 grammar/query 选型）**，Accepted 需人类批准（`workflow.md` §4）。

本任务只交付“框架 + JSON/Markdown 两种语言 + 可验证的 span 输出”。Kotlin/Python/Rust grammar 与扩展名映射属 T-0018；增量编辑与一致性测试属 T-0019；渲染与 FFI 属 T-0020。

## 范围

### 包含

#### A. 选型与审批（前置，必须先完成）

- 起草 `decisions/0004-syntax-highlighting.md`，状态 **Proposed**，记录：
  - 框架：**tree-sitter + `tree-sitter-highlight`**（推荐，见 Q-T17-1）与备选 `lumis`（Shiki/TextMate）的对比；
  - grammar 交付方式（Q-T17-2）、Markdown injections 取舍（Q-T17-3）、类别枚举（Q-T17-4）、API 形状与是否本次导出 FFI（Q-T17-5/6）；
  - 与 A10、T-0019、T-0020 的衔接；风险（grammar 版本与 query 绑定、Kotlin grammar 第三方来源、.so 体积）。
- 按 `conventions.md` §6 填好“依赖检查清单”（见本任务单同名小节），随 PR 提交并请求人类批准；批准前不写依赖相关代码。

#### B. `core/crates/rcode-syntax` 骨架与 API

- 新建 crate（`edition` / `license` / `lints` 继承 workspace；`thiserror` 走 workspace 依赖；**不接触 UniFFI、不依赖 Android API**）。
- 对外语义（签名细节以所选 crate 版本为准，语义固定）：

  ```rust
  pub enum Language { Json, Markdown }            // T-0018 追加 Kotlin/Python/Rust
  pub enum Category { /* 见 Q-T17-4 的推荐集合 */ }
  pub struct Span { pub start_byte: u32, pub end_byte: u32, pub category: Category }
  pub struct SyntaxEngine { /* 每个 Language 一份 Parser/HighlightConfiguration */ }
  impl SyntaxEngine {
      pub fn new() -> Result<Self, SyntaxError>;
      /// 全量解析 `text` 并返回按 `start_byte` 升序、互不重叠的 span。
      pub fn highlight(&self, language: Language, text: &str) -> Result<Vec<Span>, SyntaxError>;
  }
  pub enum SyntaxError { /* QueryConfig / ParseFailed，带可诊断信息 */ }
  ```

- 偏移单位固定为 **UTF-8 字节、相对 `text` 起点**；`u32` 足够（打开上限 64 MiB，Q-T12-3）；与 `rcode-buffer`/`rcode-fs` 的字节约定一致，文档注释按 `conventions.md` §3 写明单位。
- 不变量：`start_byte < end_byte <= text.len()`；任一边界都是 UTF-8 字符边界；结果按 start 严格递增且不重叠；空文本返回空 `Vec`；任何输入都不 panic（workspace 已 `deny` `unwrap_used`/`expect_used`/`panic`）。
- 解析失败（JSON 语法错误）**不是** API 失败：tree-sitter 会产出 `ERROR` 节点，照常返回 span；只有 query 配置/内部状态错误才返回 `SyntaxError`。

#### C. grammar 与 queries

- 只接两种语言：**JSON**（官方 `tree-sitter/tree-sitter-json`）与 **Markdown**（官方 `tree-sitter/tree-sitter-markdown`，注意其 block/inline 双子 grammar 的用法需在 ADR 中写明）。
- grammar 以 crates.io 依赖引入并 pin 版本，与 `tree-sitter` / `tree-sitter-highlight` 的版本线对齐（以实际 `Cargo.lock` 解析结果为准）。
- **不**在构建期从 `grammar.js` 生成 parser（会引入 node + tree-sitter CLI）；使用 crate 里预生成的 `parser.c`。
- 把查询文件 vendor 到 `core/crates/rcode-syntax/queries/{json,markdown}/`（至少 `highlights.scm`；Markdown 的 `injections.scm` 视 Q-T17-3），用 `include_str!` 嵌入；记录每个 query 的来源仓库、commit/版本与许可证。
- 新增 `THIRD_PARTY_NOTICES.md`（仓库根）：逐项列出 crate/grammar/query 的名称、版本、许可证、来源链接；`rcode-syntax/README.md` 链接到它。
- 语言选择：本任务只接受显式 `Language` 参数；文件名/扩展名映射留 T-0018。

#### D. 测试

- `insta` 快照：`tests/fixtures/` 下的 JSON 与 Markdown 样例（含 CJK/emoji、转义、多行结构、Markdown 标题/列表/强调/链接/行内代码/代码块），快照提交在 `tests/snapshots/`。
- 不变量属性测试（`tests/prop_spans.rs`，`proptest`）：任意 UTF-8 文本（含 CJK、emoji、组合字符）下，span 合法（见 B 的不变量）、不 panic、同样输入两次结果一致。
- 单元测试：空文本、纯空白、单字符、非法 JSON、超大单行、`text.len()` 边界。
- 回归 seeds 放 `core/tests/regressions/` 并提交（与现有 crate 一致）。
- capture 覆盖审计：对照 vendor 的 queries 列出所有 capture 名与映射，写进 crate README（ADR-0004 §8、验收 V13）。
- 覆盖率目标留给 T-0026，但本任务必须让 `syntax` 核心路径全部有测试。

#### E. 基准（Criterion）

- `benches/highlight.rs`：10 MB JSON 与 10 MB Markdown（内存中按固定种子生成，不提交大 fixture）的“全量 parse + highlight”耗时；另加 4 KiB 小文件冷/热路径。
- 结果（release、参考机型或本机）写进交接记录，供 T-0025/A2/A3 校准；本任务**不设硬门槛**、不改 `goals.md`。

#### F. Android 交叉编译与体积

- `cargo ndk -t arm64-v8a -- build -p rcode-syntax` 成功（`ANDROID_NDK_HOME` 沿用 `scripts/build-core.sh` 的探测逻辑，Termux 下需 `CARGO_NDK_ON_ANDROID=1`）。
- 记录 grammar 编译产物大小（如 `target/aarch64-linux-android/*/build/tree-sitter-*/out/parser.o`）作为 APK 增量估算；真实 APK 增量在 T-0020 接线后测。不要求本任务修改 `scripts/build-core.sh` 或 Gradle。

#### G. 文档

- `core/crates/rcode-syntax/README.md`（`conventions.md` §8）：职责、公开 API 表、偏移单位、不变量、grammar/query 版本来源、测试与基准命令、明确“不接触 UniFFI/Android”。
- `architecture.md`：§5 依赖表改为引用 ADR-0004；§3 增补语法高亮小节（span 契约、类别、失败语义、与 T-0019/T-0020 的分工）。
- `roadmap.md`：在“变更规则”记录本任务单起草与 ADR-0004 前置；`tasks/backlog.md`：T-0017 条目补任务单链接与状态。
- 本任务单与交接记录。

### 不包含

- Kotlin / Python / Rust grammar，文件名/扩展名 → 语言映射（T-0018）。
- 增量编辑 API（`Tree::edit` + 增量 `parse`）、增量与全量一致性属性测试、受影响范围计数器（T-0019）。
- UniFFI/`rcode-ffi` 导出、Kotlin 渲染与主题配色、视口+预取一屏（T-0020）。
- Markdown 代码块内嵌语言高亮（injections，见 Q-T17-3）。
- 性能硬门槛、A1–A3 数值校准（T-0025）、覆盖率门禁（T-0026）。
- 修改 `scripts/build-core.sh`、Gradle、CI 分级；如确需在 CI 增加交叉编译检查，只在 PR 中说明并**只增不减**现有检查。
- 新增 Android/Kotlin 依赖、改 Manifest/权限/签名/包名。

## 依赖检查清单（`conventions.md` §6，PR 中逐项回答）

| # | 问题 | 结论（2026-12-02 解析的实际版本） |
|---|---|---|
| 1 | 许可证是否兼容（MIT/Apache-2.0/BSD 优先） | 全部兼容：`tree-sitter` 0.27.2 MIT、`tree-sitter-highlight` 0.27.2 MIT、`tree-sitter-json` 0.24.8 MIT、`tree-sitter-md` 0.5.4 MIT、`tree-sitter-language` 0.1.9 MIT。两个 Markdown query 文件来自 `tree-sitter-md`（MIT crate），文本源自 nvim-treesitter（Apache-2.0）；两者都记进 `THIRD_PARTY_NOTICES.md`。 |
| 2 | 最近 12 个月是否有维护 | 有。四个 crate 均为 crates.io 当前最新版本（`cargo search` 解析于 2026-12-02）：`tree-sitter`/`tree-sitter-highlight` 0.27.2、`tree-sitter-json` 0.24.8、`tree-sitter-md` 0.5.4；上游仓库（tree-sitter、tree-sitter-json、tree-sitter-grammars）持续发版。 |
| 3 | 包体积与 NDK 体积影响 | 无新增 Kotlin 依赖、无 JVM 字节码。arm64-v8a release 编译产物：tree-sitter 核心 `lib.o` 381 KB（所有语言共用）、JSON `parser.o` 12.5 KB、Markdown block 404+28.5 KB、inline 409+4.4 KB，即 JSON ≈13 KB、Markdown ≈846 KB 的 grammar 对象；真实 `.so` 增量在 T-0020 接线后测（本任务不改 `jniLibs`）。 |
| 4 | 是否有替代方案，为什么选它 | ADR-0004 §备选方案：方案 B `lumis`（TextMate/Shiki）没有增量模型，会让 A10 “增量 == 全量” 无法验收，且引入 Oniguruma/运行时 `.tmLanguage.json`；方案 C（裸 `tree-sitter` query）是 A 的回退，需要自己重写 capture 优先级/谓词/局部变量；方案 D（Kotlin 侧库）违反 G3。选 A 的核心理由：唯一同时满足 A10 增量判据、字节 span 契约与现有 `cc`/`cargo-ndk` 构建链。 |
| 5 | 是否增加 FFI 边界或线程复杂度 | 不增加：本任务不导出 UniFFI（T-0020 设计 FFI）。`SyntaxEngine` 不可变、`Send + Sync`（`engine_is_send_and_sync` 断言），调用间无隐藏状态；每次 `highlight` 自建 `Highlighter`/`Parser`，不需要锁，也不外泄解析状态。 |

## 测试方案

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cargo test -p rcode-syntax
# 快照：先跑测试看 diff，人工过目后接受
cargo insta test -p rcode-syntax --review
cargo bench -p rcode-syntax
# Android 交叉编译（不改 Gradle/jniLibs）
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax
```

- 单元测试 + `insta` 快照 + `proptest` 不变量：见范围 D。
- 手动验证：无（本任务没有 UI）；`./gradlew :app:assembleDebug` 必须仍然通过（回归，证明未破坏现有构建）。
- 基准：见范围 E；只记录，不判定通过/失败。

## 待确认/已确认

- [x] **Q11 语言集与 license 预期**：M1 五种语言，grammar 预计 MIT（已确认）。
- [x] **Q13 依赖范围**：预期引入 `tree-sitter` 及各 grammar（已确认范围；具体 crate 仍需 §6 逐项审批）。
- [x] **Q-T17-1 高亮框架**（人类已确认 2026-12-02）
  - **tree-sitter + `tree-sitter-highlight`**。理由：A10 要求“增量重解析 == 全量解析”，这是 tree-sitter 的模型；query capture 天然是字节范围，满足 span 契约；grammar 是 C，`cc` 直接参与 cargo-ndk 交叉编译，不引入正则 C 库/运行时 JSON；官方生态许可证简单。
- [x] **Q-T17-2 grammar 交付方式**（人类已确认 2026-12-02）
  - crates.io 上的 grammar crate（版本 pin 在 `Cargo.lock`）+ 仓库内 vendor 查询文件（`.scm` 与节点名强绑定，必须跟 grammar 版本一起 pin）。
- [x] **Q-T17-3 Markdown 内嵌代码高亮（injections）是否进 M1**（人类已确认 2026-12-02：不进）
  - **不进**。T-0017 只高亮 Markdown 自身标记；injections 需要语言注册表与 `injections.scm`，价值有限、风险偏大，留 T-0018 之后或 backlog。
- [x] **Q-T17-4 高亮类别（`Category`）集合**
  - 18 类，冻结为 API，新增类别视为兼容变更：`Keyword, String, Number, Comment, Constant, Function, Type, Variable, Property, Operator, Punctuation, Tag, Attribute, MarkupHeading, MarkupLink, MarkupCode, MarkupEmphasis, Other`。
- [x] **Q-T17-5 本任务是否导出 FFI**
  - **不导出**。交付纯 Rust crate + 基准；FFI 形状（批量 span 传输、缓存键）随 T-0020 一起设计，避免两次冻结。
- [x] **Q-T17-6 API 形状：纯全量函数 vs 常驻 `SyntaxSession`**
  - 交付 `SyntaxEngine::highlight(language, text)` 纯全量接口（内部复用 `Parser`），增量会话 `SyntaxSession` 留给 T-0019。
- [x] **Q-T17-7 10 MB 全量高亮可能超过 4 ms 同步 FFI 预算**
  - 本任务只记录基准数据，把“分片/异步/只高亮视口”留给 T-0020 按实测决定（`rust-core` skill 规定同步入口 ≤ 4 ms）。
- [x] **Q-T17-8 范围冲突（2026-12-02 人类确认）**
  - 以 backlog 的“JSON + Markdown 先跑通”为准；`roadmap.md` §1.2 依赖图的 `syntax(框架+Rust/JSON)` 已改为 `syntax(框架+JSON/Markdown)`。

## 验收标准

- [x] **V1** `rcode-syntax` 能对 JSON fixture 返回稳定的 span 集合：`insta` 快照提交、`cargo test` 通过，快照覆盖字符串/数字/`true`/`false`/`null`/标点。
- [x] **V2** `rcode-syntax` 能对 Markdown fixture 返回稳定的 span 集合：快照覆盖标题、列表标记、强调、链接、行内代码、代码块（块内按普通文本，见 Q-T17-3）。
- [x] **V3** span 不变量由 `proptest` 覆盖任意 UTF-8 文本：`0 <= start < end <= len`、边界都在字符边界上、按 start 严格递增且互不重叠、无 panic。
- [x] **V4** 边界输入不 panic 且语义明确：空文本→空 `Vec`；纯空白→空或仅标点 span；非法 JSON→照常返回 span（`ERROR` 节点不产生 API 错误）；`text.len()` 附近不越界。
- [x] **V5** 同一输入连续调用两次结果完全一致（无隐藏状态），`SyntaxEngine` 实现 `Send + Sync`（或 ADR 中明确线程模型）。
- [x] **V6** 公开 API 均有 `///` 文档并写明偏移单位（UTF-8 字节）；`cargo clippy --workspace --all-targets -- -D warnings` 通过，库代码无 `unwrap`/`expect`/`panic!`。
- [x] **V7** 10 MB JSON 与 10 MB Markdown 的“全量 parse + highlight”基准数据记录在交接记录（release 构建、注明机器），供 T-0025 使用；不设通过门槛。
- [x] **V8** `CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax` 成功；grammar 编译产物大小已记录（APK 增量留 T-0020 测）。
- [x] **V9** 依赖检查清单（§6）五项逐条填写，并获人类批准；`Cargo.lock` 已提交；`./gradlew :app:assembleDebug` 仍通过。（§6 范围已于 ADR-0004 批准，实际 pin 的版本见上表，供审查确认。）
- [x] **V10** `THIRD_PARTY_NOTICES.md` 列出每个 crate/grammar/query 的版本、许可证与来源；`rcode-syntax/README.md` 已写（职责、API 表、偏移单位、不变量、命令）。
- [x] **V11** ADR-0004 已提交（Proposed，`.agents/decisions/0004-syntax-highlighting.md`），内容与本任务单的选型一致；Accepted 由人类批准后更新状态。（ADR-0004 现为 Accepted。）
- [x] **V12** 未新增 Kotlin/Android 依赖、未改 Manifest/签名/包名、未改 Gradle/CI 分级；`git diff` 只包含本任务列出的文件。
- [x] **V13** capture 覆盖审计：`queries/{json,markdown}/*.scm` 中的每个 capture 名在映射表里都有显式条目（含“故意不高亮”的排除项），审计表写进 crate README，未映射项在交接记录里给出理由；不得只靠 `Other` 兜底。
- [x] **V14** DoD（`conventions.md` §7）本机可完成部分：`cargo fmt --check`、`cargo clippy`、`cargo test --workspace`、快照评审、基准、交叉编译均执行并贴结果；`architecture.md`/`backlog.md`/任务单已更新。

## 计划

1. ~~**选型与审批**~~：ADR-0004 已 Accepted；§6 清单已逐项填写（见上表）。
2. ~~**crate 骨架**~~：`core/crates/rcode-syntax`，`Span`/`Category`/`Language`/`SyntaxError`/`SyntaxEngine`，先写单元测试与 `proptest`。
3. ~~**JSON 跑通**~~：`tree-sitter-json` 0.24.8 + vendor `queries/json/highlights.scm`，capture → `Category`，`insta` 快照。
4. ~~**Markdown 跑通**~~：`tree-sitter-md` 0.5.4 block + inline 两个 `HighlightConfiguration`，block 树提供 inline 节点范围、逐节点用 inline grammar 高亮，block span 优先合并。
5. ~~**健壮性**~~：`proptest` 不变量（3 × 1000 例）、边界输入、`clippy`/`fmt` 清零。
6. ~~**基准与交叉编译**~~：Criterion 10 MB + 4 KiB、`cargo ndk` release 交叉编译、记录对象体积。
7. ~~**文档与收尾**~~：`THIRD_PARTY_NOTICES.md`、crate README（含 capture 审计表与实测数据）、`architecture.md` §3.3.1/§5、roadmap/backlog、本任务单交接记录。

## 阻塞

（无。原阻塞的 Q-T17-4/5/6/8 与 §6 依赖清单已由人类在 ADR-0004 中确认，ADR 已 Accepted。）

## 交接记录

- 日期：2026-12-02（实现）
- 分支与提交：`feat/m1-t17-syntax-framework`（基于 `main` `cbf56fd`）；实现提交见本分支 HEAD（`feat(syntax): add the tree-sitter highlight framework` 与文档提交）
- 已完成：
  - 新建 `core/crates/rcode-syntax`（workspace member；`Cargo.lock` 已更新并提交）：`Language`、18 类 `Category`、`Span`、`SyntaxError`、`SyntaxEngine`（全量 `highlight`、不可变、`Send + Sync`）。
  - JSON：`tree-sitter-json` 0.24.8 + vendor `queries/json/highlights.scm`；Markdown：`tree-sitter-md` 0.5.4 的 block/inline 两套 `HighlightConfiguration`，block 树提供 `inline`/`pipe_table_cell` 范围，逐节点用 inline grammar 高亮，`merge` 让 block span 优先。
  - 测试：单元测试（空文本/纯空白/单字符/非法 JSON/确定性/围栏内容/合并/capture 审计/Send+Sync）、5 份 `insta` 快照（JSON 样例、非法 JSON、JSONC 注释、Markdown 样例、围栏代码）、`proptest` 3 × 1000 例。
  - 文档：`THIRD_PARTY_NOTICES.md`（新）、`rcode-syntax/README.md`（API/契约/版本/capture 审计表/实测数据/体积）、`architecture.md` §3.3.1/§5、roadmap/backlog/本任务单。
- 与上游的差异（必须在审查时确认）：
  1. **JSON query 模式顺序**：`(pair key: …) @string.special.key` 移到 `(string) @string` 之后。`tree-sitter-highlight` 对同一节点保留最后一个 capture，upstream 顺序会让所有 key 变成普通字符串；已写进 query 文件头与 crate README。
  2. **crates.io 包名**：ADR/任务单中的 `tree-sitter-markdown` 实际发布名为 **`tree-sitter-md`**（官方 tree-sitter-grammars 仓库）。
  3. **围栏代码内容**：`@none` 不产生 span，但外层 `(fenced_code_block) @text.literal` 会把整块（含内容）涂成 `MarkupCode`；block 优先保证内容不被当 Markdown 重解析（V2 按“块内不高亮语言”理解）。
  4. **`SyntaxError` 多一个 `TextTooLarge`**：`len > u32::MAX` 时返回错误而不是截断（打开上限 64 MiB 时不会触发）。
  5. **未使用 `tree-sitter-md` 的 `parser` feature**：握手用 `Parser` + `LANGUAGE`/`INLINE_LANGUAGE`，依赖面更小。
- 测试结果（全部本机实际运行，2026-12-02，WIKO GAR-AN60 / aarch64 / Termux）：
  - `cd core && cargo fmt --all -- --check`：通过（无输出）。
  - `cargo clippy --workspace --all-targets -- -D warnings`：`Finished dev profile`，0 warning。
  - `cargo test --workspace`：全部通过（`rcode-syntax` 单元 13、JSON 快照 3、Markdown 快照 2、`prop_spans` 4；`rcode-ffi`/`rcode-buffer`/`rcode-fs` 既有测试不受影响）。
  - `cargo bench -p rcode-syntax`（release，10 samples 中位数）：`json_10mb` 4.63 s（2.16 MiB/s）、`markdown_10mb` 30.27 s（338 KiB/s）、`json_4kb` 1.70 ms、`markdown_4kb` 12.03 ms。同一会话的分量测量：4 KiB JSON 裸 parse 0.95 ms、4 KiB Markdown block parse 2.52 ms、4 KiB 全文 inline parse 10.2 ms；三个量都与全文高亮一样近似线性。
  - 交叉编译：`CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax` 与加 `--release` 都成功；release 对象：tree-sitter core 381 KB、JSON 12.5 KB、Markdown block 404 KB + 28.5 KB、inline 409 KB + 4.4 KB。
  - `./gradlew :app:assembleDebug`：`BUILD SUCCESSFUL`（38 tasks，`rcode-ffi` 未依赖 `rcode-syntax`，`jniLibs` 不变）。
  - `./gradlew test ktlintCheck`：`BUILD SUCCESSFUL`（59 tasks；JVM 单测与 ktlint 均通过，本次只改 Rust）。
- 未完成 / 留给后续：增量解析与一致性（T-0019）、FFI 与视口渲染（T-0020）、Kotlin/Python/Rust grammar 与扩展名映射（T-0018）、覆盖率门禁（T-0026）。本任务**未**把 `rcode-syntax` 接入 `jniLibs` 或 Kotlin。
- 过程遗留：为实现组件测量临时在 `benches/highlight.rs` 加过 `TEMP/parse` 基准组，跑完后已删除（文件当前只含交付基准）；另在 `$TMPDIR/highlight.rs.bak` 留了一个用 `cp` 复制的备份（违反“禁止 shell 写文件”的流程约束，待人类决定是否删除）。
- 下一步建议：审查快照与 capture 映射（尤其 JSON key 的顺序调整），确认 pin 的四个 crate 版本；合并后由 T-0018 追加语言，T-0020 按本任务实测决定视口/分片策略。

### 2026-12-02（任务单起草）

- 日期：2026-12-02
- 分支与提交：`docs/m1-t17-syntax-framework`；`5fdb640 docs(tasks): draft T-0017 syntax framework`（本任务单）；ADR-0004 见同分支后续提交
- 已完成：按 backlog T-0017 起草任务单；明确 tree-sitter 选型与备选对比、grammar/query 交付方式、类别与 API 形状、测试/基准/交叉编译验收。同分支起草 `.agents/decisions/0004-syntax-highlighting.md`（Proposed）：记录方案 A/B/C/D 对比、grammar/query 交付、span 与 18 类 `Category` 契约、不导出 FFI/不冻结增量、injections 不进 M1、构建/体积与失败降级，并列出转 Accepted 的前置清单。补充：ADR §3 注明节点类型/capture 名/`Category` 的各自出处（`Category` 是项目枚举，不是上游类型）与 18 类的裁剪原则/已知粒度损失；ADR §8 新增 capture 覆盖审计；本任务单新增 V13（capture 审计）。
- 未完成：实现与测试均未开始。
- 测试结果：本任务为文档起草，未运行测试（仅做只读调研：`core/` 现状、`architecture.md` §2/§5、`backlog.md` Q11/Q13、`scripts/build-core.sh`、ADR-0001..0003 的写法）。
- 下一步建议：领取任务，先填 §6 清单，再从 JSON 快照测试开始。
