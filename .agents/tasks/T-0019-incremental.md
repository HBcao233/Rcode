# 任务：增量解析、增量高亮与一致性测试

- **ID**：T-0019
- **里程碑**：M1（G3；A10 的“增量重解析结果与全量解析结果一致”部分）
- **类型**：feat
- **状态**：Reviewed by HBcao（2026-12-02 批准 ADR-0004 修订与 D1–D5）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`feat/m1-t19-incremental`
- **涉及模块**：`core/crates/rcode-syntax`（`src/engine.rs`、`src/session.rs`（新建）、`src/lib.rs`、`src/error.rs`、`src/span.rs`、`tests/`、`benches/`）、`core/crates/rcode-syntax/README.md`、`.agents/decisions/0004-syntax-highlighting.md`（若选方案 A 需修订）、`architecture.md` §3.3.1、`tasks/backlog.md`、本任务单
- **相关 skill**：rust-core、testing-qa、perf-benchmark

## 背景

`roadmap.md` M1 的验收 **A10** 有两半：每种语言的 `insta` 快照稳定（T-0017/T-0018 已交付），以及**“增量重解析结果与全量解析结果一致”**。`architecture.md` §3.3 把 `syntax/` 定义为“tree-sitter 增量解析、高亮 span 生成”。backlog T-0019 的验收是“增量结果与全量解析一致（proptest）；编辑后仅重算受影响范围（可用计数器断言）”。

T-0017 交付了不可变的 `SyntaxEngine`：`highlight(&self, language, text)` 每次全量 parse + 全量 query，调用之间不保存任何状态。T-0018 补齐五种语言（`Language::ALL`）与 `from_path`。ADR-0004 §4 明确规定“不在 T-0017 冻结增量接口（`SyntaxSession`/`Tree::edit` 的 FFI 形状属 T-0019）”，§8 把“增量 == 全量”和“只重算受影响范围”的测试契约留给本任务。

### 开工前必须知道的三件事

1. **`tree-sitter-highlight` 不会复用增量树。** `Highlighter::highlight` 固定以 `ranges = [Range { 0..usize::MAX }]` 构造 `HighlightIterLayer`，内部调用 `parser.parse_with_options(…, None, …)`，即 **`old_tree = None`、每次都重新 parse 全文**；公开 API 也没有“传入旧树/限定范围”的参数（`tree-sitter-highlight` 0.27.2 `src/highlight.rs`，`HighlightIterLayer::new`）。因此“维护一棵增量树”与“继续用 `Highlighter` 出 span”是两条互不相通的路径。
2. **ADR-0004 §3 把“自研 `Query`/`QueryCursor` 遍历”列为方案 C（回退）**，并写明“若 T-0017 发现 `tree-sitter-highlight` 的类别模型与输出形状不合适，**先提交 ADR 修订**再切换”。本任务若采用方案 A（见 Q-T19-1）就得先走这次修订。
3. **Markdown 是双子 grammar**：block tree 出结构 span，`inline`/`pipe_table_cell` 节点再逐个用 inline grammar 高亮（`engine.rs::inline_ranges`/`merge`）。增量必须同时处理两棵树，否则会出现“树更新了、span 还是旧的”这类只在 Markdown 上出现的偏差。

### 现状约束

- 文本由 `rcode-buffer` 持有，`rcode-syntax` 只接收 `&str`；本任务**不**复制、不缓存全量文本（64 MiB 上限下复制一份代价太大）。
- span 契约不变：UTF-8 字节、半开区间、字符边界、严格升序不重叠（ADR-0004 §3）。
- `tree_sitter::Tree` 是 `Send` 但**不是 `Sync`**；session 因此是“每个文档一个、可在任务间移动”的对象。
- span 偏移是 `u32`（打开上限 64 MiB，Q-T12-3）。
- 库代码禁止 `unwrap()`/`expect()`/`panic!`；新错误走 `thiserror` 的 `SyntaxError`。

## 范围

### 包含

#### A. 决策与 ADR（前置）

- 回答本任务单的 Q-T19-1..9，由人类确认。
- 若 Q-T19-1 选方案 A（自研 `QueryCursor` 路径）：**先**修订 `decisions/0004-syntax-highlighting.md`（§3 方案 C 从“回退”改为“增量路径”、§4 API、§8 测试），状态变更需人类批准（`workflow.md` §4），再写代码。
- 若需要新增依赖（预计不需要）：按 `conventions.md` §6 填清单并请求批准。

#### B. `SyntaxSession`（增量解析）

新增 `src/session.rs`，语义固定（签名细节可在实现时微调）：

```rust
/// 一次已经作用到调用方文本上的编辑；偏移单位是 UTF-8 字节。
pub struct TextEdit {
    pub start_byte: u32,
    pub old_end_byte: u32,      // 旧文本中的结束位置
    pub new_end_byte: u32,      // 新文本中的结束位置
    pub start_position: Point,  // tree_sitter::Point：(row, 行内 UTF-8 字节列)
    pub old_end_position: Point,
    pub new_end_position: Point,
}

/// 上一次 highlight 的实际工作量，供“只重算受影响范围”断言使用。
pub struct HighlightStats {
    pub reparsed_bytes: u64,    // changed_ranges 并集覆盖的字节数
    pub queried_bytes: u64,     // 实际送入 query 的字节数
    pub rehighlighted_ranges: u32,
    pub reused_spans: u32,
}

pub struct SyntaxSession { /* language, 增量树, span 缓存, dirty 区间, 统计 */ }
impl SyntaxSession {
    pub fn new(language: Language) -> Result<Self, SyntaxError>;
    /// 应用一次编辑到树（调用方已改完文本）。不做任何解析。
    pub fn edit(&mut self, edit: TextEdit) -> Result<(), SyntaxError>;
    /// 增量 parse +（按 Q-T19-1 的结论）增量高亮；返回当前全部 span。
    pub fn highlight(&mut self, text: &str) -> Result<&[Span], SyntaxError>;
    pub fn stats(&self) -> HighlightStats;
    /// 丢弃树与缓存，回到“下一次 highlight 走全量”的状态。
    pub fn reset(&mut self);
}
```

- `SyntaxEngine::highlight` 全量接口**保留**（首帧、降级路径、oracle），`SyntaxSession` 是新增的第二条路径。
- 错误：新增 `SyntaxError::InvalidEdit { .. }`（越界、`start > old_end`、`new_end > text.len()` 等）与（若需要）`SyntaxError::NotInitialized`；越界编辑必须返回 `Err` 而不是 panic。
- 文档注释写清单位（字节/行/列）与调用顺序：`buffer 应用编辑 → session.edit(edit) → session.highlight(new_text)`。

#### C. 受影响范围与 dirty 计算

- 用 `Tree::changed_ranges(&old_tree)` 得到本次编辑后树差异的字节区间；与编辑本身的 `start..new_end` 取并集。
- dirty 区间**扩展到安全边界**：向外扩到包含它的顶层节点（`source_file` 的直接子节点）与所在行边界；Markdown 额外扩到包含它的 `section`/`fenced_code_block` 边界。理由：跨行字符串/块注释/Python 缩进/围栏代码块的语义依赖上下文，只按字节切会得到与全量不同的结果。
- 未变区间的 span 直接从缓存复用；变区间重新生成后与缓存拼接，保持“严格升序、不重叠”的契约。
- 聚合相邻/重叠 dirty 区间，避免编辑一次产生 N 段零碎工作。

#### D. 增量高亮路径（按 Q-T19-1 的结论）

- **方案 A（推荐）**：`rcode-syntax` 改为自研 `QueryCursor` 遍历（`Query` + capture→`Category` 表替代 `HighlightConfiguration`），在 dirty 区间上调用 `QueryCursor::set_byte_range`；`tree-sitter-highlight` 降级为 **dev-dependency**，作为测试 oracle（`incremental == full == oracle`）。
- **方案 C（备选）**：自研 walker 只做全树查询（不限制范围），先拿到“不重复 parse”的收益，把范围限制留给 T-0020 的视口窗口；此时 `queried_bytes` 恒等于全文，验收 V4 相应放宽并在交接记录说明。
- 无论哪个方案：**不得**改变 `Category` 语义、span 契约、capture 审计表；Markdown 的 `merge` 规则保持不变。

#### E. Markdown 双子 grammar

- block tree 参与增量编辑；inline 树按 `inline`/`pipe_table_cell` 范围缓存（`BTreeMap<Range<u32>, Tree>` 或有序 `Vec`）。
- 编辑后重算 block 树的 inline 范围；与缓存范围不一致或与 dirty 相交的块重新 parse，其余复用；span 同样按块缓存。
- 围栏代码块内容仍不做 inline 高亮（Q-T17-3 / Q-T18-4：无 injections、无 locals）。

#### F. 测试

- **A10 属性测试**：随机编辑序列（插入/删除/替换、含 CJK/emoji/换行/引号/围栏），每一步断言：
  - 增量 `highlight` 的结果 == 新建 session 全量 `highlight` 的结果（逐 span 相等）；
  - 若选方案 A，再与 `tree-sitter-highlight` 的 oracle 结果相等；
  - `tree.root_node().to_sexp()` == 全量 parse 的 s-expression（树级一致性）；
  - span 契约（T-0017 V3 的不变量）仍然成立，且不 panic。
  - 规模：五种语言各 ≥500 例、每例 1–8 次编辑；失败种子写 `core/tests/regressions/prop_syntax.txt`。
- **定向用例**：编辑在文件头/尾/空文件/单行文件；删除整行；在字符串、块注释、Markdown 围栏边界内外各插一个字；连续多次编辑不调用 `highlight`（应只合并 dirty）；`edit` 越界返回 `Err`；编辑后文本长度与 `new_end_byte` 不符返回 `Err`。
- **快照不变**：既有 7 份 `insta` 快照必须逐字节不变（JSON/Markdown/Kotlin/Python/Rust）。这是“增量路径没有改变全量输出”的回归证据。
- **计数器断言（V4）**：≥100 行的文档里改 1 个字符，`queried_bytes`/`rehighlighted_ranges` 必须远小于全文（给出具体上限，见 Q-T19-6），且未变区域的 span 指针/内容完全复用。
- **现有测试全绿**：`cargo test --workspace`，含 T-0017/T-0018 的全部用例。

#### G. 基准

- `benches/highlight.rs` 增加“增量单字符编辑”：4 KiB 与 1 MiB × 五种语言，测 `edit + highlight` 的单次成本；与现有全量基准对比记加速比。
- 结论（release、注明机器、样本数）写进 crate README 与交接记录；不设硬门槛，但若 1 MiB 的增量成本 > 全量的 1/5，需在交接记录说明原因。

#### H. 文档

- `rcode-syntax/README.md`：`SyntaxSession` 的 API 与调用顺序、dirty 扩展规则、`HighlightStats` 含义、Markdown 增量策略、增量 vs 全量基准表。
- `architecture.md` §3.3.1：补一句“session 持有增量树，编辑后只重解析 dirty 区间；全量接口保留为首帧/降级路径”。
- 若选方案 A：`decisions/0004` 的 §3/§4/§8 相应修订（含“`tree-sitter-highlight` 仅在 dev-dependency 中作为 oracle”）。
- `tasks/backlog.md` T-0019 条目、`roadmap.md` 当前状态、本任务单交接记录。
- 若新增依赖：`THIRD_PARTY_NOTICES.md`（预计无新增；若把 `tree-sitter-highlight` 改成 dev-dependency，需要更新其“仅开发期”归类）。

### 不包含

- UniFFI 导出、FFI 批量 span 协议、Kotlin 侧的缓存/重绘、视口与预取、主题（T-0020）。
- `injections.scm`、`locals.scm`、局部变量跟踪、Markdown 内嵌代码高亮（M2 再评估）。
- 全文高亮的分片/异步调度策略：本任务只给出“单次调用要做多少工作”的能力与数据，调度归 T-0020。
- 10 MB × 五语言的完整基准、A1–A3 校准（T-0025）、覆盖率门禁（T-0026）。
- 文本存储/编解码（`rcode-buffer`/`rcode-fs`）、撤销重做、搜索。
- 新增 Kotlin/Android 依赖、改 Manifest/权限/签名/包名、改 Gradle/CI 分级。

## 依赖与前置

| 依赖 | 状态 | 说明 |
|---|---|---|
| T-0017（框架 + JSON/Markdown） | Reviewed | `SyntaxEngine`、`Span`、`Category`、capture 审计 |
| T-0018（Kotlin/Python/Rust + `from_path`） | Reviewed | 需要 `Language::ALL` 与五种语言的 query |
| ADR-0004（Accepted） | 若 Q-T19-1 = 方案 A 需修订 | §3 方案 C 的定位、§4 API、§8 测试 |
| Q-T18-6（体积已接受） | 已裁决 | 本任务不新增 grammar，体积不应明显变化；仍要记录 `.so` 变化 |
| `conventions.md` §6 | 预计不需要新依赖 | 若把 `tree-sitter-highlight` 降为 dev-dependency，属依赖关系变化，需在 PR 说明 |

## 测试方案

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cargo test -p rcode-syntax                    # 含 T-0017/T-0018 既有用例
cargo insta test -p rcode-syntax --review     # 快照必须无变化
cargo bench -p rcode-syntax                   # 含新增的增量基准
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax
cd .. && ./gradlew :app:assembleDebug         # 回归，证明未破坏现有构建
```

- 单元测试 / 属性测试 / 快照：见范围 F。
- 手动验证：无（本任务没有 UI）。
- 基准：见范围 G，只记录不判定；结论进 README 与交接记录。

## 待确认/已确认

- [x] **A10 / ADR-0004 §8**：增量结果必须与全量一致；span 语义、18 类 `Category`、capture 审计表不因增量而改变（已确认）。
- [x] **不导出 FFI**：session 的 FFI 形状属 T-0020（ADR-0004 §4，已确认）。
- [x] **Q-T19-1 高亮路径**（关键，可能触发 ADR 修订）
  - [x] **推荐 A：自研 `QueryCursor` 增量路径。** `SyntaxEngine` 持 `Query` + capture→`Category` 表；session 在 dirty 区间用 `QueryCursor::set_byte_range` 生成 span，未变区间复用缓存。`tree-sitter-highlight` 变为 dev-dependency，仅作 oracle。优点：唯一能真正复用增量树、真正满足“只重算受影响范围”；测试有双重 oracle。代价：需要重写 capture 优先级/重叠处理（`HighlightIter` 的语义），需修订 ADR-0004。
  - [ ] **备选 C：自研 walker 只做全树查询。** 保正确性、去重复 parse，但 `queried_bytes` 仍是全文，V4 只能证明“span 复用”，真正的范围限制留给 T-0020。
- [x] **Q-T19-2 session 的对象所有权**
  - [x] 推荐：`SyntaxSession` 内部持 `Arc<SyntaxEngine>`（T-0020 的 FFI 对象要自带全部依赖，`&'a` 生命周期过不去）。
  - [ ] 备选：`SyntaxSession::highlight(&self, engine: &SyntaxEngine, text)`，session 只存树；更省一次 Arc，但 FFI 侧仍需外层持有 engine。
- [x] **Q-T19-3 Markdown inline 缓存粒度** — **实现按 D3 偏离推荐项，已批准**
  - [x] 推荐：block 树增量 + 每个 `inline`/`pipe_table_cell` 一棵缓存树，编辑只重算与 dirty 相交的块。
  - [x] 实际：block 树增量 + 每块缓存 **span**（不缓存 inline 树），块失效时重新 parse+query 该块；验收 V5 与基准不变（D3，2026-12-02 人类批准）。
  - [ ] 备选：block 增量，inline 每次全量重算（实现简单，但 Markdown 4 KiB 实测 10.2 ms 里 inline 占大头，收益有限）。
- [x] **Q-T19-4 `TextEdit` 的位置信息从哪来**
  - 调用方（`rcode-buffer`）传 `start_position`/`old_end_position`/`new_end_position`（行 + 行内字节列）；buffer 已有行索引，不需要 syntax 额外保存旧文本。
  - 理由：如果 session 缓存上一次文本自行计算，会多存一份 64 MiB 上限的文本。
- [x] **Q-T19-5 dirty 区间的向外扩展** — **实现按 D2 偏离推荐项，已批准**
  - 原推荐：扩到包含它的顶层节点 + 行边界；Markdown 扩到 `section`/`fenced_code_block`。
  - 实际：`changed_ranges ∪ 编辑区间` → 整行 → 两侧 1 字节 → 迭代扩到新查到 capture 的完整范围。理由：JSON 的顶层子节点是整个数组，按顶层扩会让 1 字节编辑变成全文（V4 在 JSON 上必失败）。D2，2026-12-02 人类批准。
  - 理由（保留）：只按 `changed_ranges` 不外扩会出现与全量不一致；属性测试证明现行规则安全。
- [x] **Q-T19-6 “只重算”的度量与上限**
  - `HighlightStats { reparsed_bytes, queried_bytes, rehighlighted_ranges, reused_spans }`；测试断言“≥100 行文档改 1 字符时 `queried_bytes` ≤ dirty 扩展后的字节数 ×1.5，且 `reused_spans` > 0、未变区间 span 逐字节相同”。上限按最短原文计算，不写死字节数。
  - 理由：如果只断言 `queried_bytes < 全文字节数 / 2`，可能在长文档上假通过。
- [x] **Q-T19-7 线程与并发**
  - `SyntaxSession: Send + !Sync`，一个文档一个 session，由调用方串行使用（T-0020 在 `Dispatchers.Default` 上按文档串行）。
  - 理由：内部加 `Mutex` 允许并发调用——会与 T-0020 的调度重复。
- [x] **Q-T19-8 增量基准的规模与门槛**
  - 4 KiB 与 1 MiB × 五语言，只记录；若 1 MiB 增量成本 > 全量的 1/5 就在交接记录里解释。
  - 理由：加硬门槛首次实现就被门槛卡住的概率高，M2 再定。
- [x] **Q-T19-9 全量 API 去留**
  - 保留 `SyntaxEngine::highlight`（首帧、T-0020 降级、属性测试 oracle）。

### 实现后的人类裁决（2026-12-02，全部同意）

- **D1**：语法错误的文档回退全量（正确性优先，M2 再优化）。
- **D2**：dirty 扩展采用“整行 + 两侧 1 字节 + 迭代扩到 capture 全范围”，替代 Q-T19-5 的“顶层节点”。
- **D3**：Markdown inline 缓存 span，不缓存 inline 树，替代 Q-T19-3 的推荐项。
- **D4**：冻结公共 API 变动：删 `SyntaxError::Highlight`；加 `InvalidEdit`/`LengthMismatch`、`with_engine`、重导出 `Point`。
- **D5**：批准 ADR-0004 修订的状态行与标题。

## 验收标准

- [x] **V1** `SyntaxSession::{new, edit, highlight, stats, reset}` 实现并有 `///` 文档（单位、调用顺序、错误语义）；越界/不一致编辑返回 `Err`，不 panic。
- [x] **V2** 树级一致性：随机编辑序列后，增量树的 `to_sexp()` 与全量 parse 完全相等（五种语言各 ≥500 例 × 1–8 次编辑）。
- [x] **V3** A10 span 一致性：增量 `highlight` 与新建 session 的全量 `highlight` 逐 span 相等；若选方案 A，两者再与 `tree-sitter-highlight` oracle 相等。
- [x] **V4** 只重算受影响范围：`HighlightStats` 满足 Q-T19-6 的断言（方案 C 下按交接记录说明的放宽版本），且未变区间 span 复用。
- [x] **V5** Markdown：block + inline 增量与全量一致，覆盖围栏块内容、跨块编辑、inline 范围增减；围栏内容仍不被 inline 高亮。
- [x] **V6** 既有 **11** 份 `insta` 快照（T-0017 原文写 7 份，T-0018 追加后共 11 份）**逐字节不变**；`every_query_capture_is_audited` 仍覆盖全部 query。
- [x] **V7** 回归 seeds 写 `core/tests/regressions/prop_syntax_session.txt` 并提交（`prop_syntax.txt` 由 `prop_spans.rs` 使用）；`cargo fmt`/`clippy -D warnings`/`cargo test --workspace` 全绿。
- [x] **V8** 增量基准（4 KiB、1 MiB × 五语言）记录在 README 与交接记录，注明机器；加速比有结论。
- [x] **V9** `cargo ndk`（debug + release）成功；grammar 对象体积与 T-0018 逐字节相等；`tree-sitter-highlight` 移出运行时后 `librcode_syntax.rlib` 489 KB。
- [x] **V10** 未导出 FFI、未改 Kotlin/Gradle/CI/Manifest/签名/包名，`git diff` 只包含本任务列出的文件。
- [x] **V11** ADR-0004 的修订已获人类批准并落地（2026-12-02，D5）。
- [x] **V12** DoD（`conventions.md` §7）本机可完成部分全部执行并贴结果；backlog/roadmap/任务单已更新。

## 计划

实现 agent（2026-12-02 领取）按以下 7 步执行；Q-T19-1..9 已由人类确认（推荐 A）。

1. ~~**ADR-0004 修订**~~：已把 §3 方案 C 改写为“增量路径”、更新 §4 API（`SyntaxSession`/`TextEdit`/`HighlightStats`）、§8 测试（oracle 用 dev-dependency + 错误树回退 + D2/D3 规则）；状态行与标题已于 2026-12-02 获人类批准（V11/D5）。
2. ~~**全量路径换引擎**~~：`engine.rs` 改为 `Query` + `QueryCursor::captures` 自研遍历（复刻 capture 优先级/嵌套语义），`tree-sitter-highlight` 降为 dev-dependency；11 份 `insta` 快照逐字节不变，另加 oracle 对拍。
3. ~~**session 骨架 + 增量 parse**~~：`TextEdit`/`SyntaxSession`/`SyntaxError::{InvalidEdit, LengthMismatch}`；`edit` 校验越界并 `Tree::edit`，`highlight` 用 `Parser::parse(text, Some(&tree))`。
4. ~~**捕获缓存与 dirty 拼接**~~：缓存“每个节点的胜出 capture”；dirty = 编辑 + `changed_ranges`，扩到整行 + 两侧 1 字节，再迭代扩到新查到的 capture 的完整范围；dirty 内 `QueryCursor::set_byte_range` 重查，区间外平移缓存，合并后走同一事件算法。修正了 `Tree::changed_ranges` 参数顺序（Rust 绑定直接透传 `(old, new)`）。
5. ~~**Markdown**~~：block 走同一捕获缓存；inline 按 `inline`/`pipe_table_cell` 缓存 span，只重算与 dirty 相交的块；`merge` 规则不变。
6. ~~**测试与统计**~~：`HighlightStats`；五语言 × 500 例随机编辑 + 五语言 × 300 例 fixture 编辑（树 == 全量、span == 全量、契约、不 panic）；oracle 300 例；定向用例、Markdown、V4 计数器断言、回归 seeds。发现 tree-sitter 错误恢复不保证增量/全量同树 → 增加 `has_error()` 全量回退。
7. ~~**基准与收尾**~~：4 KiB/1 MiB × 五语言单字符编辑基准、`cargo ndk`（debug/release）、README/architecture/ADR/THIRD_PARTY/backlog/roadmap/交接记录。

## 阻塞

- 无阻塞项；**Q-T19-1 选择 A 会新增一次 ADR-0004 修订审批**。

## 交接记录

- 日期：2026-12-02 16:10（起草）
- 分支与提交：`docs/m1-t19-incremental`（基于 `main`）
- 已完成：按 backlog T-0019 起草任务单：核实 `tree-sitter-highlight` 0.27.2 内部全量 parse（`old_tree: None`、无范围参数），据此把“增量高亮路径”拆成 A/C 两个可执行方案并标出方案 A 的 ADR 前置；明确 session API、`TextEdit` 的 position 来源、dirty 扩展、Markdown 双子 grammar 的块级缓存、`HighlightStats` 计数器与五种语言的属性测试/基准/交叉编译验收。
- 未完成：未写代码、未写测试、未跑基准。
- 测试结果：本任务为文档起草，未运行测试。
- 下一步建议：领取后按计划第 2 步先写“增量树 == 全量树”的失败测试，再决定是否先落 ADR 修订。

- 日期：2026-12-02 20:05（实现完成，交接审查）
- 分支与提交：`feat/m1-t19-incremental`（基于 `main` 的 `341b51e`）：`a2f2cdf` 领取、`84e9b54` 实现、`74e8453` 文档、`791ce6e` 错误恢复修复。
- 已完成：
  - 生产路径：`src/engine.rs` 改为自研单层 `QueryCursor` 遍历（同节点“最后一个 capture 生效” + 嵌套取最内层 + `Source` 切分），`tree-sitter-highlight` 降为 dev-dependency（oracle）；全量接口保留。
  - `src/session.rs`：`TextEdit`/`HighlightStats`/`SyntaxSession`（`new`、`with_engine`、`edit`、`highlight`、`stats`、`reset`）；缓存每个节点的胜出 capture，dirty = 编辑 + `changed_ranges`，扩到整行/±1 字节并迭代扩到新查到的 capture 全范围；Markdown block 共用缓存，inline 按块缓存 span。
  - 关键修正：Rust 绑定的 `Tree::changed_ranges(&self, other)` 直接透传 C 的 `(old_tree, new_tree)`，必须写成 `old_tree.changed_ranges(&new_tree)`；写反时永远返回空集合。
  - 关键约束：tree-sitter 错误恢复不保证增量 parse 与全量 parse 同树（属性测试已复现），因此增量树 `has_error()` 时 session 改为全量高亮；代价写在 README/ADR。
  - 测试：`src/engine/tests.rs`（旧单元 + oracle 300 例×5 语言）、`src/session/tests.rs`（五语言 500 例随机编辑 + 五语言 300 例 fixture 编辑，树/span/契约）、`tests/session.rs`（公开 API：单字节编辑复用、连续编辑合并、校验、Markdown 围栏、reset）。
  - 文档：`rcode-syntax/README.md`、ADR-0004（§1/§3/§4/§8/后果）、`architecture.md` §3.3.1/§5、`THIRD_PARTY_NOTICES.md`（tsh 仅开发期）、`core/tests/regressions/README.md`、backlog/roadmap。
- 未完成：`cargo insta test` 未跑（本机未安装 `cargo-insta`，改用 `cargo test` 验证 11 份快照不变）。
- 测试结果（实际命令）：
  - `cd core && cargo fmt --all -- --check` → 通过。
  - `cargo clippy --workspace --all-targets -- -D warnings` → 通过。
  - `cargo test --workspace` → 全部通过（rcode-syntax：39 单元 + 3+2+2+7+2+2+8+2 集成，含 11 份 insta 快照逐字节不变；buffer/fs/ffi 均绿），总耗时 47 s。
  - `CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax`（debug/release）→ 两次成功；grammar 对象与 T-0018 逐字节相同（核心 381,072 B；JSON 12,552；Markdown 404,032+409,152；Python 468,088；Rust 1,172,992；Kotlin 3,498,576），`librcode_syntax.rlib` 489,326 B（tsh 已不在运行时）。
  - `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL（2 m 58 s）。
- 基准（WIKO GAR-AN60，aarch64，8 核，Termux；`cargo bench -p rcode-syntax -- '4kb|1mb'` 与 `'10mb'`，release，10 样本）：全量 JSON 10 MB 4.38 s、Markdown 10 MB 23.66 s；1 MiB 全量 JSON 433 ms / Markdown 2.34 s / Kotlin 616 ms / Python 588 ms / Rust 651 ms；增量单字符 1 MiB JSON 26.3 ms、Markdown 308 ms、Kotlin 28.5 ms、Python 28.5 ms、Rust 54.6 ms；4 KiB 增量 71.5–318 µs（全量的 1/18–1/35）。完整表在 `rcode-syntax/README.md`。1 MiB Markdown 增量是全量的 13%（< 1/5，无需额外解释；主因是列表项所在 section 的 inline 块重算）。
- 已知限制：语法错误文档每次全量（正确性优先，M2 可优化）；Markdown 1 MiB 增量比代码语言慢一个量级（inline 块重算）；本机未安装 cargo-insta。
- 下一步建议：审查 diff（重点 `src/engine.rs` 的捕获遍历与 `src/session.rs` 的 dirty/缓存逻辑）；批准 ADR-0004 修订状态后把任务改为 Done。

- 日期：2026-12-02 19:04（人类批准 D1–D5）
- 裁决：D1 错误树回退全量、D2 dirty 扩展规则、D3 Markdown inline 缓存 span、D4 公共 API 变动、D5 ADR 修订状态行，**全部同意**；ADR-0004 状态改为 Accepted（含修订与批准日期）。
- 测试结果：本次仅改文档，未重跑代码；代码提交的测试结果见上一条。
