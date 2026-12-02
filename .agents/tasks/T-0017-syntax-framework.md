# 任务：高亮框架与 JSON/Markdown 首批 grammar

- **ID**：T-0017
- **里程碑**：M1（G3；A10 的框架与首批 grammar 部分）
- **类型**：feat
- **状态**：待确认
- **负责人**：未领取
- **分支**：实现分支建议 `feat/m1-t17-syntax-framework`（本任务单起草于 `docs/m1-t17-syntax-framework`）
- **涉及模块**：`core/crates/rcode-syntax`（新建）、`core/Cargo.toml`、`core/Cargo.lock`、`core/crates/rcode-syntax/{README.md,src,queries,benches,tests}`、`THIRD_PARTY_NOTICES.md`（新建）、`.agents/decisions/0004-syntax-highlighting.md`（新建，Proposed）、`architecture.md` §3/§5、`roadmap.md`、本任务单、`tasks/backlog.md`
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

| # | 问题 | 待填 |
|---|---|---|
| 1 | 许可证是否兼容（MIT/Apache-2.0/BSD 优先） | `tree-sitter` / `tree-sitter-highlight` / 两个 grammar / 两个 queries 的实际 license 与来源 |
| 2 | 最近 12 个月是否有维护 | 逐个 crate 的仓库活跃度与最近 release 日期 |
| 3 | 包体积与 NDK 体积影响 | grammar 预生成 `parser.c` 的编译产物大小；无新增 Kotlin 依赖 |
| 4 | 是否有替代方案，为什么选它 | `lumis`/TextMate（Q-T17-1）逐条对比；`tree-sitter` 裸用 query 的取舍 |
| 5 | 是否增加 FFI 边界或线程复杂度 | 本任务不新增 FFI；`SyntaxEngine` 需 `Send + Sync`（T-0020 在 `Dispatchers.Default` 调用），解析状态不外泄 |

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
  - 推荐：**tree-sitter + `tree-sitter-highlight`**。理由：A10 要求“增量重解析 == 全量解析”，这是 tree-sitter 的模型；query capture 天然是字节范围，满足 span 契约；grammar 是 C，`cc` 直接参与 cargo-ndk 交叉编译，不引入正则 C 库/运行时 JSON；官方生态许可证简单。
  - 备选：`lumis`（Shiki/TextMate 移植）。优点是与 VS Code 语法/主题保真；缺点是行级状态机、无编辑感知增量、需要 Oniguruma 正则引擎与 `.tmLanguage.json`，A10 判定要重写，且在 Android/Termux 交叉编译下构建代价未验证。
  - 影响：选 `lumis` 需先改 Q11/Q13 与 A10 文案，并重写本任务单。
- [x] **Q-T17-2 grammar 交付方式**（人类已确认 2026-12-02）
  - 推荐：crates.io 上的 grammar crate（版本 pin 在 `Cargo.lock`）+ 仓库内 vendor 查询文件（`.scm` 与节点名强绑定，必须跟 grammar 版本一起 pin）。
  - 备选：vendor 预生成的 `parser.c` 并在 `build.rs` 里 `cc` 编译（少一层 crate 版本耦合，但仓库变大、升级要手工重生成）；构建期 `grammar.js` 生成（不推荐：需要 node + tree-sitter CLI）。
- [x] **Q-T17-3 Markdown 内嵌代码高亮（injections）是否进 M1**（人类已确认 2026-12-02：不进）
  - 推荐：**不进**。T-0017 只高亮 Markdown 自身标记；injections 需要语言注册表与 `injections.scm`，价值有限、风险偏大，留 T-0018 之后或 backlog。
  - 备选：M1 就做（需要把 JSON 也注册进 Markdown 的注入语言表，并处理 `tree-sitter-markdown` 的 block/inline 双子 grammar）。
- [ ] **Q-T17-4 高亮类别（`Category`）集合**
  - 推荐（18 类，冻结为 API，新增类别视为兼容变更）：`Keyword, String, Number, Comment, Constant, Function, Type, Variable, Property, Operator, Punctuation, Tag, Attribute, MarkupHeading, MarkupLink, MarkupCode, MarkupEmphasis, Other`。
  - 备选：只保留 6 类粗粒度（keyword/string/number/comment/type/other），把 Markdown 细节并入 `Other`。
  - 说明：类别是 Rust→Kotlin 的唯一语义（颜色留在 Kotlin）；capture 名 → 类别的映射表写在 `rcode-syntax` 内，不放 query 里。
- [ ] **Q-T17-5 本任务是否导出 FFI**
  - 推荐：**不导出**。交付纯 Rust crate + 基准；FFI 形状（批量 span 传输、缓存键）随 T-0020 一起设计，避免两次冻结。
  - 备选：现在就在 `rcode-ffi` 暴露 `highlight()`，T-0020 直接用（省一步，但 FFI 形状可能随渲染需求返工）。
- [ ] **Q-T17-6 API 形状：纯全量函数 vs 常驻 `SyntaxSession`**
  - 推荐：交付 `SyntaxEngine::highlight(language, text)` 纯全量接口（内部复用 `Parser`），增量会话 `SyntaxSession` 留给 T-0019。
  - 备选：本任务就设计带 `Parser`/`Tree`/`edit` 的常驻会话（T-0019 更省事，但把尚未验证的增量接口提前冻结）。
- [ ] **Q-T17-7 10 MB 全量高亮可能超过 4 ms 同步 FFI 预算**
  - 推荐：本任务只记录基准数据，把“分片/异步/只高亮视口”留给 T-0020 按实测决定（`rust-core` skill 规定同步入口 ≤ 4 ms）。
  - 备选：本任务直接给出分片 API（增加范围，且没有渲染侧数据支撑）。
- [ ] **Q-T17-8 范围文档冲突（需人类决定）**
  - `roadmap.md` §1.2 依赖图写的是 `syntax(框架+Rust/JSON)`，而 `tasks/backlog.md` 的 T-0017 写“JSON、Markdown 先跑通”、T-0018 才补 Kotlin/Python/Rust。
  - 推荐：以 backlog 为准（JSON + Markdown；Markdown 用来验证非代码语言与多行结构），并顺手把依赖图改成 `syntax(框架+JSON/Markdown)`。
  - 备选：以 roadmap 为准（Rust + JSON），Markdown 移到 T-0018。

## 验收标准

- [ ] **V1** `rcode-syntax` 能对 JSON fixture 返回稳定的 span 集合：`insta` 快照提交、`cargo test` 通过，快照覆盖字符串/数字/`true`/`false`/`null`/标点。
- [ ] **V2** `rcode-syntax` 能对 Markdown fixture 返回稳定的 span 集合：快照覆盖标题、列表标记、强调、链接、行内代码、代码块（块内按普通文本，见 Q-T17-3）。
- [ ] **V3** span 不变量由 `proptest` 覆盖任意 UTF-8 文本：`0 <= start < end <= len`、边界都在字符边界上、按 start 严格递增且互不重叠、无 panic。
- [ ] **V4** 边界输入不 panic 且语义明确：空文本→空 `Vec`；纯空白→空或仅标点 span；非法 JSON→照常返回 span（`ERROR` 节点不产生 API 错误）；`text.len()` 附近不越界。
- [ ] **V5** 同一输入连续调用两次结果完全一致（无隐藏状态），`SyntaxEngine` 实现 `Send + Sync`（或 ADR 中明确线程模型）。
- [ ] **V6** 公开 API 均有 `///` 文档并写明偏移单位（UTF-8 字节）；`cargo clippy --workspace --all-targets -- -D warnings` 通过，库代码无 `unwrap`/`expect`/`panic!`。
- [ ] **V7** 10 MB JSON 与 10 MB Markdown 的“全量 parse + highlight”基准数据记录在交接记录（release 构建、注明机器），供 T-0025 使用；不设通过门槛。
- [ ] **V8** `CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax` 成功；grammar 编译产物大小已记录（APK 增量留 T-0020 测）。
- [ ] **V9** 依赖检查清单（§6）五项逐条填写，并获人类批准；`Cargo.lock` 已提交；`./gradlew :app:assembleDebug` 仍通过。
- [ ] **V10** `THIRD_PARTY_NOTICES.md` 列出每个 crate/grammar/query 的版本、许可证与来源；`rcode-syntax/README.md` 已写（职责、API 表、偏移单位、不变量、命令）。
- [x] **V11** ADR-0004 已提交（Proposed，`.agents/decisions/0004-syntax-highlighting.md`），内容与本任务单的选型一致；Accepted 由人类批准后更新状态。
- [ ] **V12** 未新增 Kotlin/Android 依赖、未改 Manifest/签名/包名、未改 Gradle/CI 分级；`git diff` 只包含本任务列出的文件。
- [ ] **V13** capture 覆盖审计：`queries/{json,markdown}/*.scm` 中的每个 capture 名在映射表里都有显式条目（含“故意不高亮”的排除项），审计表写进 crate README，未映射项在交接记录里给出理由；不得只靠 `Other` 兜底。
- [ ] **V14** DoD（`conventions.md` §7）本机可完成部分：`cargo fmt --check`、`cargo clippy`、`cargo test --workspace`、快照评审、基准、交叉编译均执行并贴结果；`architecture.md`/`roadmap.md`/`backlog.md`/任务单已更新。

## 计划

（实现 agent 在领取后补充/细化，3–7 步；前置是 A 节的选型与审批）

1. **选型与审批**：写 ADR-0004（Proposed）+ §6 清单，提交人类批准 Q-T17-1/2/3/4/8。
2. **crate 骨架**：`rcode-syntax` + `Span`/`Category`/`SyntaxError` + 空实现，先写失败测试（快照 + 不变量）。
3. **JSON 跑通**：接入 `tree-sitter-json` + `highlights.scm`，固化 capture→`Category` 映射，接受快照。
4. **Markdown 跑通**：接入 `tree-sitter-markdown`（block/inline 双子 grammar 的用法写进 ADR），接受快照。
5. **健壮性**：`proptest` 不变量、边界输入、回归 seeds；clippy/fmt 清零。
6. **基准与交叉编译**：Criterion 10 MB 数据、`cargo ndk` 编译、记录数据与体积。
7. **文档与收尾**：`THIRD_PARTY_NOTICES.md`、crate README、`architecture.md` §3/§5、roadmap、backlog、任务单交接记录；跑完 DoD 命令并贴结果。

## 阻塞

- 待人类回答 Q-T17-4（18 类 `Category` 冻结）、Q-T17-5/6（不导出 FFI / 不冻结增量接口）、Q-T17-8（范围冲突）并批准 §6 依赖清单；ADR-0004 的 Q-T17-1/2/3 已于 2026-12-02 批准，但整体仍为 Proposed。全部确认后把本条状态改为 Ready 并开始实现。
- 依赖 Q11/Q13 已确认的“范围”，不等于具体 crate 已批准；`tree-sitter` 与 grammar 的实际版本仍需按 §6 审批。

## 交接记录

- 日期：2026-12-02
- 分支与提交：`docs/m1-t17-syntax-framework`；`5fdb640 docs(tasks): draft T-0017 syntax framework`（本任务单）；ADR-0004 见同分支后续提交
- 已完成：按 backlog T-0017 起草任务单；明确 tree-sitter 选型与备选对比、grammar/query 交付方式、类别与 API 形状、测试/基准/交叉编译验收；把 roadmap 依赖图与 backlog 的范围冲突记为 Q-T17-8。同分支起草 `.agents/decisions/0004-syntax-highlighting.md`（Proposed）：记录方案 A/B/C/D 对比、grammar/query 交付、span 与 18 类 `Category` 契约、不导出 FFI/不冻结增量、injections 不进 M1、构建/体积与失败降级，并列出转 Accepted 的前置清单。补充：ADR §3 注明节点类型/capture 名/`Category` 的各自出处（`Category` 是项目枚举，不是上游类型）与 18 类的裁剪原则/已知粒度损失；ADR §8 新增 capture 覆盖审计；本任务单新增 V13（capture 审计）。
- 未完成：人类确认（Q-T17-4/5/6/8、`conventions.md` §6 清单、ADR-0004 转 Accepted）、实现与测试均未开始。
- 测试结果：本任务为文档起草，未运行测试（仅做只读调研：`core/` 现状、`architecture.md` §2/§5、`roadmap.md` M1/A10、`backlog.md` Q11/Q13、`scripts/build-core.sh`、ADR-0001..0003 的写法）。
- 下一步建议：人类按 ADR-0004 的“待确认”清单逐项确认并指定要 pin 的 crate 版本；随后领取任务，先填 §6 清单，再从 JSON 快照测试开始。
