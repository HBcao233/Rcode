# 任务：Kotlin / Python / Rust grammar 与扩展名映射

- **ID**：T-0018
- **里程碑**：M1（G3；A10 的“每种语言一份快照”部分）
- **类型**：feat
- **状态**：待确认
- **负责人**：未领取
- **分支**：建议 `feat/m1-t18-grammars`（本任务单起草于 `docs/m1-t18-grammars`）
- **涉及模块**：`core/crates/rcode-syntax`（`src/language.rs`、`src/capture.rs`、`src/engine.rs`、`queries/`、`tests/`、`benches/`）、`core/Cargo.toml`、`core/Cargo.lock`、`THIRD_PARTY_NOTICES.md`、`architecture.md` §3.3.1、`tasks/backlog.md`、本任务单
- **相关 skill**：rust-core、testing-qa

## 背景

`roadmap.md` M1 要求“基础语法高亮（tree-sitter：至少 Kotlin、Rust、JSON、Markdown、Python）”，Q11 把 M1 语言集固定为这五种；A10 要求**每种语言**的 `insta` 快照稳定。

T-0017 已交付框架与 JSON/Markdown 两种语言（`core/crates/rcode-syntax`，binding `SyntaxEngine::highlight(Language, &str)`，span 为 UTF-8 字节 + 18 类 `Category`，capture 审计表在 `src/capture.rs`），并把三件事留给本任务：

1. 追加 Kotlin / Python / Rust 三个 grammar 与它们的 vendored query；
2. 扩展 capture → `Category` 审计表（各 grammar 的 capture 词汇不同，ADR-0004 §3/§8 要求新增语言必须重新审计）；
3. 文件名/扩展名 → `Language` 的映射（T-0017 只接受显式 `Language`）。

已知风险（ADR-0004 §风险）：Kotlin grammar **只有第三方来源**，维护与许可证风险未消；按 `conventions.md` §6，本任务引入的每个 crate 仍要逐项回答许可证/维护/体积/替代方案/FFI 复杂度并获人类批准。若 Kotlin grammar 无法通过审批，框架必须允许“某语言不注册”（T-0017 的 `Language` 已按语言分别持有配置，可只加两种语言并记录缺口）。

## 范围

### 包含

#### A. 依赖与选型审批（前置）

- 按 `conventions.md` §6 逐项填写下表（领取时用 `cargo info`/仓库主页核实版本、许可证、最近 release），并随 PR 请求人类批准；批准前不写依赖相关代码。
- Kotlin grammar 单独说明来源（官方无 Kotlin grammar）、维护者、最近 12 个月活跃度与替代方案；若选用 fork，记录分叉原因与上游差异。
- 若某个 grammar crate 不自带 `highlights.scm`，query 从 nvim-treesitter（Apache-2.0）等上游 vendor，并记录来源仓库/commit/许可证；许可证组合写进 `THIRD_PARTY_NOTICES.md`。

#### B. `Language` 与扩展名映射

- `Language` 增加 `Kotlin`、`Python`、`Rust`（保持 `Copy`/`Eq`/`Hash`、`as_str()` 小写名）。
- 新增纯函数映射（名称与签名以 Q-T18-3 的结论为准，推荐）：

  ```rust
  /// Map a file name or path to a language by its extension.
  /// Case-insensitive; uses the last extension; no content sniffing.
  pub fn from_path(path: &str) -> Option<Language>
  ```

- 扩展名表：Kotlin `.kt`/`.kts`；Python `.py`/`.pyi`/`.pyw`；Rust `.rs`（`Json`/`Markdown` 是否也进这张表见 Q-T18-4）。
- 无扩展名、未知扩展名、以 `.` 结尾等一律返回 `None`（M1 不做 shebang/内容嗅探）。
- 映射是纯函数、O(扩展名长度)，不读文件内容、不接触 FFI；Kotlin 只把 SAF 的显示名传进来（T-0020 接线）。

#### C. grammar 与 queries

- 接入三个 grammar（crates.io 依赖 + `Cargo.lock` pin），与 `tree-sitter`/`tree-sitter-highlight` 0.27.x 同一版本线兼容。
- 每个语言 vendor 一份 `queries/<language>/highlights.scm`（`include_str!` 嵌入），文件头写来源仓库、版本/commit、许可证与“不要手改”的说明（沿用 T-0017 的格式）。
- 不引入 `injections.scm`、`locals.scm`（Q-T18-5）；Markdown 的内嵌代码高亮仍属 backlog。
- 不修改 `scripts/build-core.sh`、Gradle、CI 分级；不把 `rcode-syntax` 放进 `jniLibs`（T-0020 才接线）。

#### D. capture 审计

- 把三个 grammar 的 capture 名并入 `src/capture.rs` 的 `MAPPED` 并集（或按语言拆表但审计测试必须覆盖每个 query 的每个 capture）；无法归类的进 `Other` 前必须给出理由，且不得只靠 `Other` 兜底（ADR-0004 §8、T-0017 V13 的同一规则）。
- 更新 `rcode-syntax/README.md` 的 capture 审计表，新增“语言 → 扩展名”与“语言 → grammar 版本/来源”两节。

#### E. 测试

- 每语言一份 `tests/fixtures/sample.{kt,py,rs}`，覆盖至少：关键字、字符串（含转义与 CJK）、数字、注释（行/块）、类型、函数定义与调用、变量/属性、运算符、标点；并各含本语言特有语法：
  - Kotlin：`fun`/`val`/`var`、`class`/`data class`、`when`、字符串模板 `"$name"`、注解 `@Deprecated`；
  - Python：`def`/`class`、装饰器 `@decorator`、f-string、`self`、类型注解；
  - Rust：`fn`/`let`/`match`、生命周期 `'a`、宏 `println!`、`#[derive(...)]`、`impl for`。
- `insta` 快照进 `tests/snapshots/`，人工过目后接受。
- 扩展名映射单元测试：大小写（`Main.KT`）、多点文件名（`a.test.py`）、`.kts`/`.pyi`、无扩展名、未知扩展名、仅扩展名的隐藏文件（`.py`）、空字符串与路径（`/a/b/c.rs`）。
- `proptest`：把现有 `prop_spans.rs` 的 3 个用例扩展为覆盖全部 `Language`（可用 `Language::ALL` 或本地数组），不变量与确定性仍是断言重点；1000 例/语言。
- 单元测试：未知语言的 `highlight`（如果 Q-T18-1 的结论允许缺语言注册，要有对应的错误/降级路径测试）。
- capture 审计测试扩展到三个新 query（`every_query_capture_is_audited` 自动覆盖 `SyntaxEngine` 内所有配置）。
- 回归 seeds 仍写 `core/tests/regressions/prop_syntax.txt`。

#### F. 基准

- `benches/highlight.rs` 增加三语言的 4 KiB 与 1 MiB 数据（生成方式与现有 JSON/Markdown 一致，固定种子、不提交大 fixture）；**不**为三语言各跑 10 MB（耗时过长，10 MB 的结论已由 JSON/Markdown 代表）。
- 结果（release、注明机器）写进交接记录与 crate README；不设通过门槛，供 T-0020/T-0025 参考。

#### G. Android 交叉编译与体积

- `CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax`（debug 与 `--release`）成功。
- 记录每个新 grammar 的 `parser.o`/`scanner.o` 大小与累计增量；若单语言 grammar 对象超过 Q-T18-7 的上限，停下来向人类报告，不擅自删语言。

#### H. 文档

- `rcode-syntax/README.md`：语言表（grammar 版本/来源/许可证）、扩展名表、capture 审计表增补、基准与体积数据、`from_path` 语义。
- `architecture.md` §3.3.1：补一句“语言由扩展名映射（`Language::from_path`），未知扩展名→不高亮”。
- `THIRD_PARTY_NOTICES.md`：新增 crate/grammar/query 行。
- `roadmap.md` 变更规则、`tasks/backlog.md` T-0018 条目、本任务单交接记录。

### 不包含

- 增量解析、`SyntaxSession`、增量一致性测试与受影响范围计数器（T-0019）。
- UniFFI 导出、FFI 批量 span 协议、Kotlin 渲染/主题、视口与预取（T-0020）。
- Markdown 内嵌代码高亮（injections）与 `locals.scm` 语义。
- 内容嗅探、shebang 识别、无扩展名文件的自动识别（M2 再评估）。
- 10 MB 全语言基准、A1–A3 校准（T-0025）、覆盖率门禁（T-0026）。
- 新增 Kotlin/Android 依赖、改 Manifest/权限/签名/包名、改 Gradle/CI 分级。

## 依赖检查清单（`conventions.md` §6，领取时逐项填）

| # | 问题 | 待填 |
|---|---|---|
| 1 | 许可证是否兼容 | `tree-sitter-python`、`tree-sitter-rust`（预计官方 MIT）、Kotlin grammar（第三方，需核实）及各自 query 的来源许可证 |
| 2 | 最近 12 个月是否有维护 | 逐个 crate 的最近 release 与仓库活跃度；Kotlin grammar 需重点说明 |
| 3 | 包体积与 NDK 体积影响 | 每个 grammar 的 `parser.o`/`scanner.o` 大小与累计；无 Kotlin 依赖 |
| 4 | 是否有替代方案 | Python/Rust 是否用官方 crate；Kotlin 用哪个 crate/fork（Q-T18-1）；是否接受“Kotlin 不注册” |
| 5 | 是否增加 FFI 边界或线程复杂度 | 不增加：本任务不导出 FFI；`SyntaxEngine` 仍不可变、`Send + Sync` |

## 测试方案

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cargo test -p rcode-syntax
cargo insta test -p rcode-syntax --review
cargo bench -p rcode-syntax
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax
cd .. && ./gradlew :app:assembleDebug
```

- 单元测试 / 快照 / 属性测试：见范围 E。
- 手动验证：无（本任务没有 UI）；`./gradlew :app:assembleDebug` 只作回归，证明未破坏现有构建。
- 基准：见范围 F，只记录不判定。

## 待确认/已确认

- [x] **Q11 / Q13 范围**：M1 语言集为 Kotlin、Rust、JSON、Markdown、Python；grammar 与 tree-sitter 一起按 §6 审批（已确认范围，具体 crate 仍需逐项批准）。
- [x] **ADR-0004 §2/§3/§8**：grammar 用 crates.io + query vendor；span 语义与 18 类 `Category` 不变；新增语言必须重做 capture 审计（已 Accepted）。
- [ ] **Q-T18-1 Kotlin grammar 来源**（需人类批准）
  - 推荐：`tree-sitter-kotlin`（fwcd/tree-sitter-kotlin，MIT，第三方；需核实最近维护与 crate 版本）——使用面广（Zed 等）。
  - 备选：`tree-sitter-kotlin-ng` 等活跃 fork；或 M1 先不注册 Kotlin，把缺口记入 backlog，等官方 grammar。
- [ ] **Q-T18-2 query 来源**：优先用 grammar crate 自带的 `queries/highlights.scm`；若 Kotlin crate 不带 query，从 nvim-treesitter（Apache-2.0）vendor，并按 T-0017 的方式记录来源与许可证。
- [ ] **Q-T18-3 扩展名映射位置**
  - 推荐：Rust 纯函数 `rcode_syntax::from_path(&str) -> Option<Language>`，JVM 可测、Kotlin 只传显示名（不违反 §3.1 所有权）。
  - 备选：Kotlin `platform/` 内映射——会在 Kotlin 重复一份语言表，且 T-0020 的 FFI 仍要传 `Language`。
- [ ] **Q-T18-4 扩展名表范围**：`.kt`/`.kts`/`.py`/`.pyi`/`.pyw`/`.rs`；是否也把 `.json`/`.md`/`.markdown` 加进同一张表（推荐加，T-0020 直接可用；T-0017 不负责映射因此无需回改）。
- [ ] **Q-T18-5 locals/injections**：推荐都不进 M1（与 T-0017 一致，`HighlightConfiguration` 的 injection/locals query 传空串），避免 Kotlin/Python 的局部变量跟踪把范围拉大。
- [ ] **Q-T18-6 未知扩展名**：返回 `None`，不猜、不嗅探；M1 不高亮但可正常编辑。
- [ ] **Q-T18-7 体积上限**：建议新增 grammar 的 release 对象合计 ≤ 1.5 MB（当前 JSON ≈13 KB、Markdown ≈846 KB）；超过则先报告，由人类决定取舍。
- [ ] **Q-T18-8 基准规模**：4 KiB + 1 MiB × 三语言（不跑 10 MB × 5 语言），可接受吗？

## 验收标准

- [ ] **V1** Kotlin fixture 的 `insta` 快照稳定，覆盖 `fun`/`val`/`var`、字符串模板、注解、类型、函数名、注释、运算符与标点；`cargo test` 通过。
- [ ] **V2** Python fixture 的 `insta` 快照稳定，覆盖 `def`/`class`、装饰器、f-string、`self`、类型注解、注释、运算符与标点。
- [ ] **V3** Rust fixture 的 `insta` 快照稳定，覆盖 `fn`/`let`/`match`、生命周期、宏、`#[derive]`、类型、函数名、注释、运算符与标点。
- [ ] **V4** 扩展名映射：大小写不敏感、取最后一个扩展名、`.kt`/`.kts`/`.py`/`.pyi`/`.pyw`/`.rs`（以及 Q-T18-4 决定纳入的其它扩展名）全部有单测；无扩展名/未知扩展名/空串返回 `None`，不 panic。
- [ ] **V5** `proptest` 的不变量与确定性断言覆盖全部已注册语言（每语言 ≥1000 例），span 仍满足 T-0017 的契约。
- [ ] **V6** capture 审计：三个新 query 中出现的每个 capture 名在映射表里都有显式条目（含“故意不高亮”的排除项），审计表写入 crate README；未映射项在交接记录给出理由。
- [ ] **V7** 未引入 injections/locals；Markdown 与 JSON 的快照**不发生非预期变化**（若因映射表调整而变化，必须在交接记录逐条解释）。
- [ ] **V8** 基准数据（4 KiB 与 1 MiB × 三语言）记录在交接记录与 README，注明机器；不设门槛。
- [ ] **V9** `cargo ndk`（debug + release）成功；每个新 grammar 的对象大小与累计增量已记录；未超 Q-T18-7 上限（或已报告）。
- [ ] **V10** §6 清单五项逐条填写并获人类批准；`Cargo.lock` 提交；`./gradlew :app:assembleDebug` 仍通过。
- [ ] **V11** `THIRD_PARTY_NOTICES.md` 与 crate README 更新完毕；`architecture.md` §3.3.1 提到扩展名映射。
- [ ] **V12** 未导出 FFI、未改 Gradle/CI/Manifest/签名/包名，`git diff` 只包含本任务列出的文件。
- [ ] **V13** DoD（`conventions.md` §7）本机可完成部分全部执行并贴结果；backlog/roadmap/任务单已更新。

## 计划

（实现 agent 领取后细化，3–7 步；前置是 A 节的 §6 审批）

1. **依赖审批**：填 §6 清单，确认 Kotlin grammar 来源，提交人类批准 Q-T18-1..8。
2. **映射先行（无依赖）**：`Language::{Kotlin, Python, Rust}` + `from_path` + 单测（先写失败测试）。
3. **Python / Rust 跑通**：接 grammar + vendor query + capture 映射 + 快照。
4. **Kotlin 跑通**：同上；若 query/grammar 有问题，按 Q-T18-1 的备选处理并记录。
5. **健壮性**：扩展 `prop_spans` 到全语言、capture 审计、回归 seeds、clippy/fmt。
6. **基准与交叉编译**：三语言 4 KiB/1 MiB 基准、`cargo ndk` 与体积记录。
7. **文档与收尾**：README、`THIRD_PARTY_NOTICES.md`、`architecture.md`、backlog/roadmap、任务单交接记录，跑完 DoD 并贴结果。

## 阻塞

- 依赖 T-0017 合入（T-0017 已于 2026-12-02 由 HBcao 审查通过，分支 `feat/m1-t17-syntax-framework`，尚未合入 `main`）。
- Kotlin grammar 未定且未获 §6 批准（Q-T18-1/Q-T18-2）；`tree-sitter-python`/`tree-sitter-rust` 的具体版本也需在领取时按 §6 记录。
- Q-T18-3..8 待人类确认后才能把状态改为 Ready。
- 说明：本任务单起草时**未联网**核实 crates.io 版本与许可证（没有当次网络授权），上述 crate 名称/许可证为候选，领取时以 `cargo info` 与仓库主页为准。

## 交接记录

- 日期：2026-12-02
- 分支与提交：`docs/m1-t18-grammars`（基于 `feat/m1-t17-syntax-framework` 的 `99d6684 task: review T-0017`，因为 T-0017 的 roadmap/backlog 条目尚未合入 `main`）；提交 `docs(tasks): draft T-0018 grammar task`
- 已完成：按 backlog T-0018 起草任务单：明确三语言的 grammar 来源与 §6 审批前置、`from_path` 扩展名映射的设计与测试、capture 审计扩展、快照/属性/基准/交叉编译/体积验收，并记下 Kotlin grammar 的第三方风险与“可只注册两种语言”的退路。
- 未完成：§6 清单未填（未联网核实版本/许可证）；未写任何代码与测试。
- 测试结果：本任务为文档起草，未运行测试。
- 下一步建议：人类回答 Q-T18-1..8 并批准 Kotlin grammar 的 §6 清单；T-0017 合入后把本分支 rebase 到 `main`，再把状态改为 Ready 开始实现。
