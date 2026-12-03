# 任务：Kotlin / Python / Rust grammar 与扩展名映射

- **ID**：T-0018
- **里程碑**：M1（G3；A10 的“每种语言一份快照”部分）
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017 <high>（2026-12-02 领取）
- **分支**：`feat/m1-t18-grammars`（基于 `main` 的 `7a572c8`；任务单起草于 `docs/m1-t18-grammars`）
- **涉及模块**：`core/crates/rcode-syntax`（`src/language.rs`、`src/capture.rs`、`src/engine.rs`、`queries/`、`tests/`、`benches/`）、`core/Cargo.toml`、`core/Cargo.lock`、`THIRD_PARTY_NOTICES.md`、`architecture.md` §3.3.1、`tasks/backlog.md`、本任务单
- **相关 skill**：rust-core、testing-qa

## 背景

`roadmap.md` M1 要求“基础语法高亮（tree-sitter：至少 Kotlin、Rust、JSON、Markdown、Python）”，Q11 把 M1 语言集固定为这五种；A10 要求**每种语言**的 `insta` 快照稳定。

T-0017 已交付框架与 JSON/Markdown 两种语言（`core/crates/rcode-syntax`，binding `SyntaxEngine::highlight(Language, &str)`，span 为 UTF-8 字节 + 18 类 `Category`，capture 审计表在 `src/capture.rs`），并把三件事留给本任务：

1. 追加 Kotlin / Python / Rust 三个 grammar 与它们的 vendored query；
2. 扩展 capture → `Category` 审计表（各 grammar 的 capture 词汇不同，ADR-0004 §3/§8 要求新增语言必须重新审计）；
3. 文件名/扩展名 → `Language` 的映射（T-0017 只接受显式 `Language`）。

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

- 扩展名表：Kotlin `.kt`/`.kts`；Python `.py`/`.pyi`/`.pyw`；Rust `.rs`；`Json` .json；`Markdown` `.md`/`.markdown`
- 无扩展名、未知扩展名、以 `.` 结尾等一律返回 `None`（M1 不做 shebang/内容嗅探）。
- 映射是纯函数、O(扩展名长度)，不读文件内容、不接触 FFI；Kotlin 只把 SAF 的显示名传进来（T-0020 接线）。

#### C. grammar 与 queries

- 接入三个 grammar（crates.io 依赖 + `Cargo.lock` pin），与 `tree-sitter`/`tree-sitter-highlight` 0.27.x 同一版本线兼容。
- 每个语言 vendor 一份 `queries/<language>/highlights.scm`（`include_str!` 嵌入），文件头写来源仓库、版本/commit、许可证与“不要手改”的说明（沿用 T-0017 的格式）。
- 不引入 `injections.scm`、`locals.scm`（Q-T18-4）；Markdown 的内嵌代码高亮仍属 backlog。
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
- 记录每个新 grammar 的 `parser.o`/`scanner.o` 大小与累计增量；若单语言 grammar 对象超过 Q-T18-6 的上限，停下来向人类报告，不擅自删语言。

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

| # | 问题 | 结论 |
|---|---|---|
| 1 | 许可证是否兼容 | 全部 MIT：`tree-sitter-python` 0.25.0、`tree-sitter-rust` 0.24.2、`tree-sitter-kotlin-ng` 1.1.0（`cargo info` 与 crates.io 核实）。query：python/rust 来自各自 crate（MIT）；Kotlin 由本仓库自写（MIT OR Apache-2.0）。已记入 `THIRD_PARTY_NOTICES.md` |
| 2 | 最近 12 个月是否有维护 | `tree-sitter-rust` 0.24.2 发布于 2026-03-27、仓库最后提交 2026-03-27（✓）；`tree-sitter-python` 0.25.0 发布于 2025-09-11、仓库最后提交 2025-09-15（⚠ 距 2026-12-02 约 14.5 个月，官方 grammar，已冻结、无待修 bug）；`tree-sitter-kotlin-ng` 1.1.0 发布于 2025-01-09、仓库最后提交 2025-01-16（⚠ 约 22 个月无提交）。两个 ⚠ 已写入交接记录，**等待人类确认**（Kotlin 无官方 grammar，fwcd 0.3.8 与 tree-sitter 0.27 不兼容） |
| 3 | 包体积与 NDK 体积影响 | arm64-v8a release 对象：python 457 KB + 6.3 KB，rust 1.12 MB + 6.2 KB，kotlin-ng 3.34 MB + 10 KB；新增合计 ≈4.9 MiB，超出原 Q-T18-6 的 1.5 MB 上限，**人类已裁决接受**（见 Q-T18-6）。无 Kotlin/Android 依赖 |
| 4 | 是否有替代方案 | Python/Rust 用官方 grammar crate（无更优选择）；Kotlin：fwcd `tree-sitter-kotlin` 0.3.8 依赖 `tree-sitter <0.23`，会与 0.27.2 产生两个不兼容的 `Language` 类型，不可用；`tree-sitter-grammars/tree-sitter-kotlin`（crate 名 `tree-sitter-kotlin-ng`）依赖 `tree-sitter-language 0.1`，兼容。另：该 crate 不带 query，nvim-treesitter/Helix 的 Kotlin query 针对旧 grammar 节点名，编译不过，故 query 自写 |
| 5 | 是否增加 FFI 边界或线程复杂度 | 不增加：本任务不导出 FFI；`SyntaxEngine` 仍不可变、`Send + Sync`，每调用自建 `Highlighter`/`Parser` |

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
- [x] **Q-T18-1 Kotlin grammar 来源**（已获人类批准：改用 `tree-sitter-kotlin-ng`）
  - 初次选定 `tree-sitter-kotlin`（fwcd）0.3.8：其实依赖 `tree-sitter >= 0.21, < 0.23`，与本仓库 pin 的 0.27.2 产生两份不兼容的 `tree-sitter`，**技术上接不进来**。
  - 人类裁决（2026-12-02）：改用 `tree-sitter-kotlin-ng 1.1.0`（tree-sitter-grammars/tree-sitter-kotlin，MIT，依赖 `tree-sitter-language 0.1`，兼容）。
  - 连带影响：该 crate 不带 `queries/`，nvim-treesitter/Helix 的 Kotlin query 针对旧 grammar 节点名（`simple_identifier`）编译不过，故 **Kotlin query 由本仓库自写**（Q-T18-2 的 vendor 回退不适用）。
- [x] **Q-T18-2 query 来源**：Python/Rust 用 grammar crate 自带的 `queries/highlights.scm`（MIT）；Kotlin 自写（原因见 Q-T18-1）。
- [x] **Q-T18-3 扩展名映射位置**
  - Rust 纯函数 `rcode_syntax::from_path(&str) -> Option<Language>`，JVM 可测、Kotlin 只传显示名（不违反 §3.1 所有权）。
- [x] **Q-T18-4 locals/injections**：
  - 都不进 M1（与 T-0017 一致，`HighlightConfiguration` 的 injection/locals query 传空串），避免 Kotlin/Python 的局部变量跟踪把范围拉大。
- [x] **Q-T18-5 未知扩展名**
  - 返回 `None`，不猜、不嗅探；M1 不高亮但可正常编辑。
- [x] **Q-T18-6 体积上限**
  - 原计划：新增 grammar 的 release 对象合计 ≤ 1.5 MB（当时 JSON ≈13 KB、Markdown ≈846 KB）；超过则先报告，由人类决定取舍。
  - **实测**（arm64-v8a release）：Kotlin 3.34 MiB + Rust 1.12 MiB + Python 0.46 MiB ≈ **4.92 MiB**；连同 T-0017 的 Markdown 0.83 MiB、JSON 0.01 MiB，五种语言合计 ≈5.8 MiB。体积几乎全部是 tree-sitter 的 `.rodata` 解析表：Kotlin grammar 有 11,432 个 LALR 状态（Rust 3,825、Python 2,786），其中 4,175 个“大状态”，每个占 `SYMBOL_COUNT × 2` 字节（4175 × 289 × 2 = 2,413,150 B，与实测完全一致）。
  - **裁决（2026-12-02，HBcao）**：**接受实际体积**，原 1.5 MB 上限作废，不再作为门禁。理由：APK 从 ≈15 MB 增至 ≈20 MB 在可接受范围（Acode normal ≈40 MB、Acode F-Droid ≈24 MB）；native 库在 APK 中不压缩存储，增量基本 1:1。若将来需要缩减，走 M2 的语言包/按需加载方案（新 ADR）。
- [x] **Q-T18-7 基准规模**
  - 4 KiB + 1 MiB × 三语言（不跑 10 MB × 5 语言）

## 验收标准

- [x] **V1** Kotlin fixture 的 `insta` 快照稳定，覆盖 `fun`/`val`/`var`、字符串模板、注解、类型、函数名、注释、运算符与标点；`cargo test` 通过。
- [x] **V2** Python fixture 的 `insta` 快照稳定，覆盖 `def`/`class`、装饰器、f-string、`self`、类型注解、注释、运算符与标点。
- [x] **V3** Rust fixture 的 `insta` 快照稳定，覆盖 `fn`/`let`/`match`、生命周期、宏、`#[derive]`、类型、函数名、注释、运算符与标点。
- [x] **V4** 扩展名映射：大小写不敏感、取最后一个扩展名、`.kt`/`.kts`/`.py`/`.pyi`/`.pyw`/`.rs`/`.json`/`.md`/`.markdown`全部有单测；无扩展名/未知扩展名/空串/仅扩展名的隐藏文件（`.py`、`.kts`）返回 `None`，不 panic。
- [x] **V5** `proptest` 的不变量与确定性断言覆盖全部已注册语言：每语言一个 1000 例属性 + 一个 1000 例任意 UTF-8 属性（内部遍历 5 语言），即每语言 ≥2000 例；span 仍满足 T-0017 的契约。
- [x] **V6** capture 审计：三个新 query（共 76 个 capture 名）全部在 `src/capture.rs` 的 `MAPPED`/`NOT_HIGHLIGHTED` 里有显式条目；`every_query_capture_is_audited` 自动覆盖 `SyntaxEngine` 内全部 6 份 `Compiled`；审计表写入 crate README。`Other` 兜底在五个 query 里未被触发；私有 `_class`/`_function`/`_import` 与 `spell`/`embedded`/`none` 列为“故意不高亮”。
- [x] **V7** 未引入 injections/locals；JSON/Markdown 快照**未变**（capture 表只做增量，旧条目未改），新的 Kotlin/Python/Rust 快照共 7 份。
- [x] **V8** 基准数据（4 KiB 与 1 MiB × 三语言 + 旧的 10 MB/4 KiB JSON/Markdown）记录在交接记录与 README，注明机器（WIKO GAR-AN60）；不设门槛。
- [x] **V9** `cargo ndk`（debug + release）成功；每个新 grammar 的对象大小与累计增量已记录；**超出原 Q-T18-6 上限（≈4.9 MiB vs 1.5 MB）已报告，人类裁决接受（2026-12-02）**。
- [x] **V10** §6 清单五项逐条填写；人类已批准网络、三个 crate 与 Kotlin 改用 `tree-sitter-kotlin-ng`；`Cargo.lock` 已更新待提交；`./gradlew :app:assembleDebug` 通过（见交接记录）。
- [x] **V11** `THIRD_PARTY_NOTICES.md` 与 crate README 更新完毕；`architecture.md` §3.3.1 提到扩展名映射。
- [x] **V12** 未导出 FFI、未改 Gradle/CI/Manifest/签名/包名，`git diff` 只包含本任务列出的文件。
- [x] **V13** DoD（`conventions.md` §7）本机可完成部分全部执行并贴结果（见交接记录）；backlog/roadmap/任务单已更新。

## 计划

（2026-12-02 领取时细化；第 1 步是 A 节的 §6 审批，未获批前不写依赖相关代码）

1. **依赖审批**：填 §6 清单，确认 Kotlin grammar 来源，提交人类批准 Q-T18-1..8。—— 完成（获批网络 + 三 crate；Kotlin 经裁决改用 kotlin-ng）。
2. **映射先行（无依赖）**：`Language::{Kotlin, Python, Rust}` + `from_path` + 单测（先写失败测试）。—— 完成（`src/language.rs`）。
3. **Python / Rust 跑通**：接 grammar + vendor query + capture 映射 + 快照。—— 完成（Rust query 两处已说明的 deviation）。
4. **Kotlin 跑通**：同上；若 query/grammar 有问题，按 Q-T18-1 的备选处理并记录。—— 完成（改为 kotlin-ng + 自写 query）。
5. **健壮性**：扩展 `prop_spans` 到全语言、capture 审计、回归 seeds、clippy/fmt。—— 完成。
6. **基准与交叉编译**：三语言 4 KiB/1 MiB 基准、`cargo ndk` 与体积记录。—— 完成（体积超预算，已报告）。
7. **文档与收尾**：README、`THIRD_PARTY_NOTICES.md`、`architecture.md`、backlog/roadmap、任务单交接记录，跑完 DoD 并贴结果。—— 完成（V9 已裁决接受）。

## 阻塞

- 已解除（领取时）：未联网核实版本/许可证；本任务已获网络批准并用 `cargo info`/crates.io/GitHub 核实。
- **已解除（裁决）**：新增 grammar 的 release 对象合计 ≈4.92 MiB，超出原 Q-T18-6 的 1.5 MB 上限；2026-12-02 HBcao 裁决**接受**，上限作废（详细理由见 Q-T18-6）。未删任何语言。

## 交接记录

- 日期：2026-12-02 15:40（体积裁决记录）
- 分支与提交：`feat/m1-t18-grammars`
- 变更：纯文档。Q-T18-6 改为“接受实际体积（≈4.92 MiB）”，同步 crate README、`ADR-0004` 后果段、`backlog.md`、`roadmap.md`。本节取代 15:20 交接记录中的“V9/Q-T18-6 待裁决”“体积阻塞合入”与“下一步建议 1”。无代码变更，未重跑测试（代码与 `f0b5736` 一致）。
- 下一步：T-0018 可合入 `main`；真正的 `.so`/APK 增量在 T-0020 接线后复测。

- 日期：2026-12-02 15:20（实现完成，提交审查）
- 分支与最后提交：`feat/m1-t18-grammars`，`7fcf732 feat(syntax): add Kotlin, Python and Rust grammars`（基于 `main` 的 `7a572c8`）
- 验收标准：V1–V13 全部完成，但 **V9/Q-T18-6 的体积上限被超过，未获人类裁决前不得合入**（见下）。

**改动的文件**

- `core/Cargo.toml`、`core/crates/rcode-syntax/Cargo.toml`、`core/Cargo.lock`：新增 `tree-sitter-python 0.25.0`、`tree-sitter-rust 0.24.2`、`tree-sitter-kotlin-ng 1.1.0`（均 MIT，依赖 `tree-sitter-language 0.1`，与 `tree-sitter 0.27.2` 共用同一个 `Language` 类型）。
- `core/crates/rcode-syntax/src/language.rs`：`Language::{Kotlin, Python, Rust}`、`Language::ALL`、`Language::from_path` + 单元测试。
- `core/crates/rcode-syntax/src/engine.rs`：三个新 `Compiled`、单 grammar 通用 `highlight_single`、测试改为遍历 `Language::ALL`、审计覆盖 6 份 `Compiled`。
- `core/crates/rcode-syntax/src/capture.rs`：`MAPPED` 从 15 条扩到 52 条，`NOT_HIGHLIGHTED` 新增 `spell`/`embedded`/`_class`/`_function`/`_import`。
- `queries/python/highlights.scm`、`queries/rust/highlights.scm`：从 crate 原样 vendor（Rust 有两处已说明的 deviation）；`queries/kotlin/highlights.scm`：自写。
- `tests/fixtures/sample.{kt,py,rs}`、`tests/{kotlin,python,rust}_snapshots.rs`、6 份新 `.snap`、`tests/prop_spans.rs`、`benches/highlight.rs`。
- 文档：`rcode-syntax/README.md`、`THIRD_PARTY_NOTICES.md`、`architecture.md` §3.3.1/§5、`roadmap.md`、`backlog.md`。

**Kotlin 方案的变更（Q-T18-1）**

- fwcd `tree-sitter-kotlin` 0.3.8 依赖 `tree-sitter >= 0.21, < 0.23`，与 0.27.2 冲突（会链出两份不兼容的 `tree-sitter`），技术上不可用。
- 按人类指示改用 `tree-sitter-kotlin-ng 1.1.0`；它不带 `queries/`，且 nvim-treesitter/Helix 的 Kotlin query 针对旧 grammar 的 `simple_identifier` 等节点名，`Query::new` 直接报 `NodeType` 错误，所以 Kotlin query 由本仓库自写（MIT OR Apache-2.0）。这是对 Q-T18-2 “vendor 上游 query”的偏离，已写入 crate README 与 `THIRD_PARTY_NOTICES.md`。
- 自写 query 只用 `#match?`/`#eq?`/`#any-of?`；`#lua-match?` 未被使用（tree-sitter-highlight 会忽略未知谓词，导致所有标识符被涂成 constant）。

**验证（实际运行）**

```
core$ cargo fmt --all -- --check                            -> OK
core$ cargo clippy --workspace --all-targets -- -D warnings -> Finished，无 warning
core$ cargo test --workspace                                -> 全部 ok（rcode-syntax lib 21 + prop_spans 7 + 6 个 snapshot/integration 各 2–3 + doctests 2）
Rcode$ ./gradlew :app:assembleDebug                         -> BUILD SUCCESSFUL in 3m
core$ CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax         -> Finished dev
core$ CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax -> Finished release
```

快照已逐份人工过目（Kotlin/Python/Rust 各 2 份；既有 JSON/Markdown 5 份未变）。JSON/Markdown 快照未发生任何变化（V7）。

**基准（release，WIKO GAR-AN60，aarch64，8 核，Termux，2026-12-02，10 样本均值）**

| 用例 | 时间 | 吞吐 |
|---|---|---|
| `json_10mb` | 4.49 s | 2.23 MiB/s |
| `markdown_10mb` | 30.14 s | 332 KiB/s |
| `json_1mb` | 443 ms | 2.26 MiB/s |
| `markdown_1mb` | 2.99 s | 335 KiB/s |
| `kotlin_1mb` | 646 ms | 1.55 MiB/s |
| `python_1mb` | 597 ms | 1.67 MiB/s |
| `rust_1mb` | 676 ms | 1.48 MiB/s |
| `json_4kb` | 1.62 ms | 2.41 MiB/s |
| `markdown_4kb` | 11.89 ms | 336 KiB/s |
| `kotlin_4kb` | 2.50 ms | 1.56 MiB/s |
| `python_4kb` | 2.29 ms | 1.70 MiB/s |
| `rust_4kb` | 2.63 ms | 1.49 MiB/s |

代码语言 4 KiB 在 2.3–2.6 ms，刚好在 4 ms 同步预算内；1 MiB 即 0.6–0.7 s，10 MB Markdown 30 s，再次证明 T-0020 必须做视口/增量。

**arm64-v8a release 对象体积（`cargo ndk` 产物）**

| grammar | parser.o | scanner.o |
|---|---|---|
| `tree-sitter-python` | 468,088 B | 6,480 B |
| `tree-sitter-rust` | 1,172,992 B | 6,336 B |
| `tree-sitter-kotlin-ng` | 3,498,576 B | 10,192 B |

新增合计 ≈4.92 MiB（在 JSON 13 KB + Markdown 846 KB 之外），**超出 Q-T18-6 的 1.5 MB 预算 3 倍以上**。Kotlin 单独 3.34 MiB。任务单要求“不擅自删语言，先报告”，故已停止并报告。可选方向：接受（记录风险）、按语言拆包/按需加载（需新 ADR，M2）、或只订 Python+Rust（仍 ≈1.61 MiB，仍超预算）。

**§6 清单第 2 项（维护）风险**

- `tree-sitter-python` 最后一次提交 2025-09-15（距 2026-12-02 约 14.5 个月）；官方 grammar，已长期稳定。
- `tree-sitter-kotlin-ng` 最后一次提交 2025-01-16（约 22 个月）。Kotlin 无官方 grammar，唯一替代（fwcd 0.3.8）与 tree-sitter 0.27 不兼容。两项均需人类明确接受。

**未完成 / 遗留**

- Q-T18-6 体积裁决（阻塞合入）。
- 未跑 Android 真机（本任务无 UI）。
- 真正 `.so` 增量属 T-0020（`rcode-syntax` 尚未进 `jniLibs`）。

**下一步建议**

1. 人类裁决体积：若接受，把 Q-T18-6 改成实际预算并写入 ADR-0004 后果段；若拆包，新开任务/ADR 并把 Kotlin grammar 标为可选。
2. 审查重点：`src/language.rs` 的 `from_path` 边界（隐藏文件返回 `None`）、`queries/kotlin/highlights.scm` 的自写规则、Rust query 的两处 deviation、`capture.rs` 的映射表。
3. 合入后 T-0019 可直接在 `Language::ALL` 上做增量一致性测试。

---

### 历史交接（领取）

- 日期：2026-12-02 12:05（领取）
- 分支与提交：`feat/m1-t18-grammars`，基于 `main` 的 `7a572c8`
- 已完成：阅读 `.agents/README.md`、`workflow.md`、`conventions.md`、`ADR-0004`、任务单、`rcode-syntax` 全部源码/测试/基准；任务单置为 In Progress，backlog 同步。
- 未完成：§6 依赖清单未填（需联网核实 crate 版本/许可证，等待人类批准网络与新增依赖）；未写代码。
- 测试结果：本次仅领取文档变更，未运行测试（领取前基线为 T-0017 的 `main`）。
- 下一步建议：获得批准后填 §6 清单并提交审批；随后按计划第 2 步先写 `from_path` 失败测试。

---

### 历史交接（起草）

- 日期：2026-12-02 11:40
- 分支与提交：`docs/m1-t18-grammars`（基于 `feat/m1-t17-syntax-framework` 的 `99d6684 task: review T-0017`，因为 T-0017 的 roadmap/backlog 条目尚未合入 `main`）；提交 `docs(tasks): draft T-0018 grammar task`
- 已完成：按 backlog T-0018 起草任务单：明确三语言的 grammar 来源与 §6 审批前置、`from_path` 扩展名映射的设计与测试、capture 审计扩展、快照/属性/基准/交叉编译/体积验收，并记下 Kotlin grammar 的第三方风险与“可只注册两种语言”的退路。
- 未完成：§6 清单未填（未联网核实版本/许可证）；未写任何代码与测试。
- 测试结果：本任务为文档起草，未运行测试。
- 下一步建议：领取任务开始实现。
