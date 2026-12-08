# ADR-0004：语法高亮采用 tree-sitter + 自研 Query 遍历，grammar 以 crate 引入、query 随仓库 vendor

- **状态**：Accepted（2026-12-02 T-0019 修订：方案 C 成为生产增量路径，`tree-sitter-highlight` 降为测试 oracle；修订与 D1–D5 已于 2026-12-02 获人类批准）
- **日期**：2026-12-02 10:14；修订 2026-12-02（T-0019，人类批准 D1–D5）
- **决策人**：HBcao
- **相关任务**：T-0017（框架 + JSON/Markdown 首批 grammar）、T-0018（Kotlin/Python/Rust）、T-0019（增量解析）、T-0020（接入渲染）、T-0025（10 MB 基准）；backlog Q11、Q13、Q-T17-1..8

## 背景

M1 要求“能正确显示语法高亮”（`goals.md` G3、`roadmap.md` M1 范围），验收 **A10** 为“每种语言的快照（`insta`）稳定；增量重解析结果与全量解析结果一致”，语言集由 **Q11** 固定为 Kotlin、Rust、JSON、Markdown、Python。

现状与既有约束：

- `core/` 目前只有 `rcode-buffer`、`rcode-fs`、`rcode-ffi`，没有语法高亮；Kotlin 侧的 `EditorView` 只负责绘制 `EditorLine.text`。
- `architecture.md` §2 已把“语法高亮计算”划给 Rust（“计算密集”），§3 把 `syntax/` 描述为“tree-sitter 增量解析、高亮 span 生成”，§5 依赖表写着“语法高亮 | `tree-sitter` + 各语言 grammar | 增量解析”，并注明“需 ADR 确认”。本 ADR 就是那次确认。
- **Q13** 已确认 M1 预计引入 `tree-sitter` 及各 grammar，但按 `conventions.md` §6，实际 crate 仍要逐项回答许可证/维护/体积/替代方案/FFI 复杂度并获批。
- **T-0017** 只交付框架与 JSON/Markdown；Kotlin/Python/Rust 与扩展名映射属 T-0018，增量编辑属 T-0019，FFI 与渲染属 T-0020。

### 需要决定的点

1. 高亮框架（tree-sitter 生态 vs TextMate/Shiki 生态）。
2. grammar 与 query 文件的交付方式（依赖 crates.io crate、vendor `parser.c`、还是构建期生成）。
3. 输出契约（span 单位、类别集合、失败语义）。
4. 本次是否冻结增量 API、是否导出 FFI。
5. Markdown 代码块内嵌语言（injections）是否进 M1。

### 约束

1. **所有权**（`architecture.md` §2、§3.1）：文本与高亮计算在 Rust；Kotlin 只画。Kotlin 不得为了高亮缓存全文或重写 parser。
2. **偏移单位**：Rust 内部一律 UTF-8 字节；跨 FFI 的文本偏移也是字节（`rcode-buffer`/`rcode-fs` 已如此）。打开上限 64 MiB（Q-T12-3），故 `u32` 足够，无需 `u64`。
3. **库代码不 panic**：workspace 已 `deny` `unwrap_used`/`expect_used`/`panic`，并对本仓库代码 `forbid(unsafe_code)`；依赖内部的 `unsafe` 不在此列。
4. **同步 FFI ≤ 4 ms**（`skills/rust-core`）：10 MB 文本的解析不能每次都放在同步入口；分片/异步/只按视口计算由 T-0020 依据实测决定。
5. **构建可复现**：Android 侧只有 `cargo-ndk` + `cc`；构建期不得依赖 node 或 tree-sitter CLI 做代码生成（Termux/CI 都要能重跑）。
6. **依赖政策**：`conventions.md` §6 五项清单；LICENSE 只进 `THIRD_PARTY_NOTICES.md`，不进 APK。
7. **不引入 Kotlin 侧高亮依赖**：不得在 Kotlin/JVM 重实现高亮（违反 G3 与 §2）。

## 备选方案

1. **方案 A：`tree-sitter` + `tree-sitter-highlight`**（推荐）
   - 优点：
     - A10 的“增量重解析 == 全量解析”就是 tree-sitter 的模型（`Tree::edit` + 增量 `parse`），T-0019 有现成的正确性判据。
     - query capture 天然是节点字节范围，满足“span 不跨 UTF-8 字符边界”，无需把行文本重新映射回字节。
     - grammar 是 C（预生成 `parser.c`），由 `cc` 在 `cargo-ndk` 下编译，与现有 `core/` 构建链一致；不需要正则引擎、不需要运行时解析 grammar JSON。
     - 官方 grammar 维护活跃、许可证简单（预计 MIT），`tree-sitter-highlight` 已在编辑器/文档工具中广泛使用。
     - Markdown 的 fenced code 内嵌高亮有现成机制（injections），可以在 M1 之后按需打开。
   - 缺点：
     - 每个语言都会让 `.so` 增加一份 parser 表（需实测，登记到 T-0017 交接记录）。
     - grammar crate 版本与 query 节点名强绑定，升级必须同步。
     - `tree-sitter-markdown` 是 block/inline 双子 grammar，接入比 JSON 复杂。
     - 10 MB 全文解析可能超过 4 ms 同步预算，需要 T-0020 设计视口/分片策略。
     - Kotlin grammar 只有第三方来源，T-0018 需要单独做 §6 审批。

2. **方案 B：`lumis`（Shiki/TextMate 的 Rust 移植）**
   - 优点：`.tmLanguage.json` 生态大，语法与 VS Code/Shiki 主题保真；现成 grammar 资产多。
   - 缺点：
     - TextMate 是**行级状态机**，没有编辑感知的增量 API；A10 的“增量 == 全量”判定要么放弃，要么自己造一套增量行状态缓存，T-0019 的验收要重写。
     - 依赖 Oniguruma 正则引擎与运行时 `.tmLanguage.json`；在 Termux/`cargo-ndk` 下的构建代价（bindgen/libclang、交叉编译）未验证，正则语义与 fidelity 还需逐语言核对。
     - 输出是逐行 scope 区间，映射回字节范围与“多行构造不切断字符”的契约要额外实现一层。
     - 各 `.tmLanguage.json` 许可证来源分散，逐语言审许可证比 tree-sitter 生态重；Q11 的问法已经按 tree-sitter grammar 起草。
   - 定位：记录为备选，不采用。若将来 M2 需要主题保真（VS Code 主题导入），再以新 ADR 评估，不在本 ADR 内预留。

3. **方案 C：只用 `tree-sitter` + 自己的 `Query`/`QueryCursor` 遍历**（T-0019 起成为生产路径）
   - 优点：少一层运行时依赖；capture 优先级、`#match?` 谓词、注入处理全部自己控制，FFI 输出可以直接是扁平 span；**唯一能复用增量树**——“只重算受影响范围”必须能对 `QueryCursor::set_byte_range` 限定范围，而 `tree-sitter-highlight` 的公开迭代器固定 `old_tree = None`、无范围参数（T-0019 开工前核实：0.27.2 `HighlightIterLayer::new` 每次都全量 parse）。
   - 代价：要复刻 `tree-sitter-highlight` 的单层语义（同一节点“最后一个 capture 生效”、嵌套高亮取最内层、`Source` 事件的 span 切分），否则快照会变。T-0019 用 `proptest` + 既有快照把新旧实现逐 span 对拍。
   - 定位：T-0019 起为**生产路径**。T-0017 曾把它标为“回退”，是因为当时不下沉增量接口；T-0019 需要真正的增量高亮后，方案 A 的 `tree-sitter-highlight` 无法满足 A10 的“只重算受影响范围”，因此按原定规则**先修订本 ADR 再切换**。`tree-sitter-highlight` 保留为 **dev-dependency**，只作 `incremental == full == oracle` 的测试 oracle（不进入 APK 运行时）。

4. **方案 D：Kotlin 侧高亮库（如 JVM 语法高亮库）**：违反 G3 与 §2（计算密集逻辑不放 Kotlin），且无法复用 T-0019 的增量测试；排除。

## 决定（方案 A + C 组合，已批准；2026-12-02 修订）

采用 **`tree-sitter` grammar + `rcode-syntax` 自研的单层 Query 遍历**：Rust 持有 parser、query 与增量树，对外只暴露“文本 → 字节 span 列表”，Kotlin 只按类别取颜色绘制。`tree-sitter-highlight` 从 T-0019 起只作为 **dev-dependency 测试 oracle**，不再进入运行时路径。选择理由：它给出 A10 的增量判据（`Tree::edit` + 增量 parse + `QueryCursor::set_byte_range`），同时保持 T-0017 的快照/类别/捕获审计契约不变；`tree-sitter-highlight` 没有任何带旧树的公开入口，继续用它只能每次全量 parse，无法满足“编辑后只重算受影响范围”。

以下小节是约束性内容；具体函数签名、crate 版本与 query 内容可在实现时调整，但单位、类别语义、失败语义与所有权不得放宽。

### 1. 框架与版本

- 依赖 `tree-sitter`（运行时）与 `tree-sitter-highlight`（**dev-dependency，仅测试 oracle**）；两者取**同一版本线**并在 `Cargo.lock` 中 pin；实际版本号在 T-0017 领取时按 `conventions.md` §6 确定并记录在任务单/PR。
- grammar crate 与 `tree-sitter` 的兼容版本（`LANGUAGE` 常量类型随版本变化）由 `Cargo.lock` 解析结果保证；升级任一项都需要重新走 §6。
- 不使用 `tree-sitter` 的 `wasm`、`std` 之外的可选 feature，除非 §6 另有批准。

### 2. grammar 与 query 交付

- JSON、Markdown 两个 grammar 以 crates.io 依赖引入，**不** vendor 预生成的 `parser.c`，**不**在构建期从 `grammar.js` 生成（避免 node/tree-sitter CLI）。
- query 文件 vendor 到 `core/crates/rcode-syntax/queries/<language>/`，至少 `highlights.scm`，用 `include_str!` 嵌入。理由：query 里的节点名与 grammar 版本强绑定，vendor 后升级是显式 diff，而不是隐式漂移。
- 每个 grammar 与 query 记录来源仓库、版本/commit 与许可证到仓库根的 `THIRD_PARTY_NOTICES.md`；`rcode-syntax/README.md` 链接过去。
- `tree-sitter-markdown` 的 block/inline 双子 grammar 用法（是否两份 `HighlightConfiguration`、如何拼接 span）在 T-0017 的实现中固定下来并写进 crate README；本 ADR 不预设实现细节。
- 语言选择：T-0017 只接受显式 `Language` 参数（`Json`、`Markdown`）；扩展名 → 语言的映射属 T-0018。

### 3. 输出契约

```rust
pub struct Span { pub start_byte: u32, pub end_byte: u32, pub category: Category }
```

- 单位：**UTF-8 字节，相对 `text` 起点**，半开区间 `[start_byte, end_byte)`；与 `EditorCursorState`/`EditorLine.startByte` 一致。
- 不变量（由测试锁定）：
  - `0 <= start_byte < end_byte <= text.len()`；
  - 两个边界都落在 UTF-8 字符边界上（tree-sitter 节点保证，测试兜底）；
  - 按 `start_byte` 严格升序且互不重叠；
  - 空文本返回空 `Vec`；任何输入都不 panic（把 `Parser::parse` 的 `Option` 映射为 `SyntaxError`，不 `unwrap`）。
- 解析失败不是 API 失败：JSON 语法错误由 tree-sitter 产出 `ERROR`/缺失节点，照常返回可用的 span；只有 query 配置失败、内部状态错误才返回 `SyntaxError`。
- 类别只在 Rust 定义，作为唯一跨边界语义；capture 名 → `Category` 的映射表写在 `rcode-syntax` 内（不放 query），未知 capture 归 `Other`。
- 类别集合（18 类，冻结为 API；新增类别视为兼容变更，改名/删除不兼容）：
  `Keyword, String, Number, Comment, Constant, Function, Type, Variable, Property, Operator, Punctuation, Tag, Attribute, MarkupHeading, MarkupLink, MarkupCode, MarkupEmphasis, Other`
- **出处（不是 tree-sitter 规定的）**：`tree-sitter` 只定义语法树——节点类型由每个 grammar 的 `grammar.js`/`node-types.json` 决定；query 里的 capture 名（`@keyword`、`@markup.heading` …）是 grammar/query 作者的**约定**，官方 highlight 文档给过一套参考词汇（约 30 多个，含 `function.method`、`punctuation.delimiter`、`type.builtin` 等）；`tree-sitter-highlight` 只对注入（`@injection.*`）、locals（`@local.*`）和下划线（`_`）前缀的辅助 capture 有硬性语义，其余名字对库而言只是字符串。上面 18 个 `Category` 是**本项目**的枚举，属于我们冻结的 API，不是上游类型。
- **裁剪原则**：一个可跨 FFI 传递的整数枚举；覆盖 M1 五种语言的主要区分（关键词/字符串/数字/注释/类型/函数/变量/标点 + Markdown 的 `MarkupXxx`）；未知或暂不区分的 capture 归 `Other`。已知粒度损失（M1 接受，但必须在快照里可见）：Markdown 的粗体与斜体都映射到 `MarkupEmphasis`；列表标记、引用块标记等映射到 `Punctuation`，其余 Markdown 细节归 `Other`。
- 映射表是各 grammar capture 名字的**并集**（不同 grammar 用词不同），新增语言时必须重新审计，见第 8 节的 capture 覆盖审计。
- 颜色、字体属性、主题全部留在 Kotlin（T-0020）；`rcode-syntax` 不感知主题。

### 4. API 形状与线程

- 保留纯全量接口：`SyntaxEngine::highlight(&self, language, text) -> Result<Vec<Span>, SyntaxError>`；`SyntaxEngine::new()` 负责编译 query，失败即可诊断。全量接口是首帧、降级路径与测试 oracle，不因增量而删除。
- T-0019 冻结**文档级增量接口**（FFI 形状仍属 T-0020）：

  ```rust
  pub struct TextEdit { start_byte, old_end_byte, new_end_byte, start_position, old_end_position, new_end_position }
  pub struct HighlightStats { reparsed_bytes, queried_bytes, rehighlighted_ranges, reused_spans }
  pub struct SyntaxSession { /* language, 增量树, span 缓存, dirty 区间, 统计 */ }
  impl SyntaxSession {
      pub fn new(language) -> Result<Self, SyntaxError>;
      pub fn with_engine(engine: Arc<SyntaxEngine>, language) -> Self;
      pub fn edit(&mut self, edit: TextEdit) -> Result<(), SyntaxError>;
      pub fn highlight(&mut self, text: &str) -> Result<&[Span], SyntaxError>;
      pub fn stats(&self) -> HighlightStats;
      pub fn reset(&mut self);
  }
  ```

  调用顺序固定：`buffer 应用编辑 → session.edit → session.highlight(新文本)`。偏移是 UTF-8 字节，位置是 `tree_sitter::Point`（行 + 行内字节列）；`rcode-syntax` 公开重导出 `Point`（D4 已批准）。`edit` 不做解析；多次 `edit` 可合并 dirty。会话内部持 `Arc<SyntaxEngine>`，FFI 对象不必再维护 engine 生命周期（Q-T19-2 选推荐项）。

  **实现补充（T-0037，ADR-0005 §4，不改变本节决策）**：`SyntaxEngine` 由 `rcode_syntax::shared_engine()` 在进程内惰性构建并由所有文档共享（构造失败结果也缓存）；每个 `SyntaxSession` 只是持有一个 `Arc`，增量树仍按文档独立。`SyntaxEngine::highlight_cancellable` 与 `SyntaxSession::highlight_cancellable` 在 tree-sitter 的 parse/query progress callback 中检查取消，取消返回 `SyntaxError::Cancelled` 且不安装部分结果。
- `SyntaxSession` **`Send + !Sync`**（`tree_sitter::Tree` 非 `Sync`）：一个文档一个 session，由调用方在 `Dispatchers.Default` 上按文档串行使用；不加内部锁（Q-T19-7）。`SyntaxEngine` 必须 `Send + Sync`，内无跨调用可变状态。
- 编辑校验：越界/`start > old_end`/`new_end > text.len()` 返回 `SyntaxError::InvalidEdit`；`highlight` 的文本长度与编辑累计长度不符返回 `SyntaxError::LengthMismatch`；不得 panic。
- 错误枚举：tsh 退出运行时后删除 `SyntaxError::Highlight`（其 `source` 是 `tree_sitter_highlight::Error`），新增 `InvalidEdit`/`LengthMismatch`；`with_engine` 与 `Point` 重导出同一批次冻结（D4 已批准）。
- 10 MB 全量 parse + highlight 的耗时由 Criterion 基准记录；是否分片、只高亮视口、或转成异步接口，由 **T-0020** 按数据决定，本 ADR 不预设。

### 5. Markdown 内嵌代码（injections）

M1 **不启用** injections：Markdown 只高亮自身标记（标题、列表、强调、链接、行内代码、代码块围栏），代码块内部按普通文本。理由：injections 需要语言注册表、`injections.scm` 与 block/inline 拼接，收益不抵 M1 风险。若将来要做，新增任务并在 T-0018 之后评估，不改变本 ADR 的所有权划分。

### 6. 构建、体积与 CI

- grammar 的 C 由 `cc` 在 `cargo-ndk` 下编译（arm64-v8a）；T-0017 记录 `cargo ndk -t arm64-v8a -- build -p rcode-syntax` 的结果与每个 grammar 的编译产物大小，作为 APK 增量估算；真实 APK 增量在 T-0020 接线后测。
- T-0017 不修改 `scripts/build-core.sh`、不改 Gradle、不把 `rcode-syntax` 放进 `jniLibs`（`rcode-ffi` 尚未依赖它）。
- 不在 CI 里降低现有检查；若后续要加交叉编译步骤，只增不减。

### 7. 失败与降级

- `SyntaxEngine::new()` 失败（query 配置错误、grammar 不兼容）是启动期可诊断错误，返回 `SyntaxError` 并记录日志，不 panic。
- `highlight` 返回 `Err` 时 T-0020 的降级策略是“本次不高亮、照常编辑/绘制”，不得让高亮失败阻塞打开或输入。
- 日志用 `tracing`（`rcode-*-` 现有约定），不把错误信息送到 UI 文案层。

### 8. 测试契约（T-0017 交付，T-0019 扩展）

- `insta` 快照：JSON、Markdown 各一份 fixture 至少，快照进仓库；新增/变更快照必须人工过目后再 `--accept`。
- **capture 覆盖审计**：`queries/{json,markdown}/*.scm` 里出现的每个 capture 名都要在 `rcode-syntax` 的映射表里有显式条目（包括 `@none`/`@spell`/`@_helper` 这类“故意不高亮”的显式排除），不能只靠 `Other` 兜底。审计结果（capture 名 → `Category`）写进 crate README 的表格，本次未映射的项必须在 T-0017 交接记录里列出理由；新增语言（T-0018）重复同一审计。
- `proptest`：任意 UTF-8 文本（含 CJK、emoji、组合字符）满足第 3 节全部不变量；同输入两次结果一致。
- 回归 seeds 放 `core/tests/regressions/` 并提交。
- **T-0019 增量契约**（不修改 span 语义）：
  - 增量 `highlight` 与全量 `SyntaxEngine::highlight` 逐 span 相等；
  - 增量树的 `root_node().to_sexp()` 与同一文本的全新 parse 相等；
  - `tree-sitter-highlight` 作为 dev-dependency oracle，与自研 Query 遍历在全量与固定文本上逐 span 相等；
  - 随机编辑序列后同一不变量成立（五种语言各 ≥ 500 例，每例 1–8 次编辑，含 CJK/emoji/换行/围栏；另有 300 例跑在快照 fixture 上）；
  - “只重算受影响范围”：`HighlightStats` 断言 + 未变区间 span 逐字节相等（Q-T19-6）；
  - 既有 `insta` 快照逐字节不变（证明增量路径没有改变全量输出）。
- **错误树的回退**：tree-sitter 的错误恢复**不**保证增量 parse 与全量 parse 得到同一棵树（“used subtrees” 会改变 recovery 路径；T-0019 属性测试已复现），因此 `SyntaxSession::highlight` 在增量树 `has_error()` 时**改用全量高亮**（丢弃旧树/缓存）。这样“增量 == 全量”对任何输入都成立；代价是存在语法错误的文档每次全量，必须在 README 与交接记录中说明（D1，2026-12-02 人类批准）。
- **dirty 扩展规则（D2，已批准）**：实现不按“包含它的顶层节点”扩展（JSON 的顶层子节点就是整个数组，会使 1 字节编辑退化为全文），而是：`changed_ranges ∪ 编辑区间` → 扩到整行 → 两侧各 1 字节 → 再用 `QueryCursor::set_byte_range` 查到的 capture 完整范围迭代扩充至稳定。属性测试与 V4 计数器断言是这个规则的证据。
- **Markdown inline 缓存（D3，已批准）**：每个 `inline`/`pipe_table_cell` 缓存的是 **span**（不是 inline 树）；块失效时重新 parse+query 该块，其余块平移复用。验收 V5 与基准不变。

## 后果

- **正面**：
  - A10 有明确的实现路径与判据；T-0019 不必重新发明增量模型。
  - span 是纯字节区间 + 类别，T-0020 的 FFI 协议可以做成批量数组（无嵌套、无字符串），易于做视口/预取。
  - 构建链不新增 node、正则引擎或运行时 JSON；grammar 只是 C。
  - 许可证与来源集中登记，评审可逐项核对。
  - T-0019 退出 `tree-sitter-highlight` 运行时依赖后，全量路径也略快（代码语言 2–4%，Markdown ≈21%）；4 KiB 单字符编辑比全量快 18–35×（README 基准表）。
- **负面 / 风险**：
  - `.so` 体积随语言数增长：T-0018 实测五种 grammar 对象合计 ≈5.8 MiB（arm64-v8a release；Kotlin 3.34 MiB、Rust 1.12 MiB、Markdown 0.83 MiB、Python 0.46 MiB、JSON 0.01 MiB），其中 T-0018 新增三种 ≈4.92 MiB。体积几乎全是 tree-sitter 的 `.rodata` 解析表：Kotlin grammar 有 11,432 个 LALR 状态、其中 4,175 个“大状态”（每个 `SYMBOL_COUNT × 2` 字节 = 578 B），单这一项就是 2.41 MB。**2026-12-02 人类裁决接受该体积**（原 Q-T18-6 的 1.5 MB 上限作废）：APK 由 ≈15 MB 增至 ≈20 MB 仍可接受，native 库不压缩存储所以增量基本 1:1；若要缩减，按语言拆包/按需加载是 M2 的新 ADR。
  - grammar 与 query 必须同步升级；漂移会表现为快照变化或 capture 缺失。
  - Kotlin grammar 只有第三方来源（T-0018），维护与许可证风险未消；T-0017 的框架必须允许“某语言不注册”。
  - 10 MB 全量高亮可能超 4 ms 同步预算；视口/分片策略推迟到 T-0020，存在返工可能（本 ADR 已明确不提前冻结增量/FFI 接口以降低返工面）。
  - `tree-sitter-markdown` 双子 grammar 的接入复杂，可能比 JSON 多花一天量级的时间。
  - 类别集合若后来发现不足，新增类别需要同时改 Rust 与 Kotlin 映射；本 ADR 用 18 类预留了 Markdown 与常见代码语言的粒度。
  - T-0019 的自研遍历必须持续对拍 `tree-sitter-highlight` 的语义（“同节点最后一个 capture 生效”、嵌套取最内层）；oracle 测试与旧快照是防止漂移的两道闸。
  - 语法错误的文档无法增量（回退全量）；M2 若需要“边写边高亮不卡”，要把回退范围缩小到 dirty 或者另开 ADR。
- **需要跟进的任务**：
  - **T-0017**：按本 ADR 实现框架 + JSON/Markdown；填 `conventions.md` §6 清单；记录基准与体积；写 `THIRD_PARTY_NOTICES.md` 与 crate README；更新 `architecture.md` §3/§5。
  - **T-0018**：追加 Kotlin/Python/Rust grammar 与扩展名映射；对 Kotlin grammar 单独做 §6 审批。
  - **T-0019**：增量 API（`Tree::edit` + 增量 `parse` + `QueryCursor::set_byte_range`）与一致性测试；已按 Q-T19-1 选方案 A/C 组合并修订本 ADR。
  - **T-0020**：FFI 形状（批量 span、缓存键、视口/预取）、同步 4 ms 预算与降级策略；据基准决定分片/异步；把 `SyntaxSession` 按文档搬到 `Dispatchers.Default`。
  - **T-0025**：用 T-0017 的基准数据校准 A1–A3。
  - **backlog**：Markdown injections（代码块内嵌高亮）在 T-0018 之后重新评估。

## 待人类确认（Proposed 转 Accepted 的前置）

- [x] **Q-T17-1**：框架选 tree-sitter（方案 A）而不是 `lumis`（方案 B）。
- [x] **Q-T17-2**：grammar 以 crates.io crate 引入 + query vendor（不 vendor `parser.c`、不构建期生成）。
- [x] **Q-T17-3 / 本 ADR §5**：M1 不做 Markdown injections。
- [x] **Q-T17-4 / 本 ADR §3**：18 类 `Category` 冻结为 API。
- [x] **Q-T17-5/6 / 本 ADR §4**：T-0017 不导出 FFI、不冻结增量接口。
- [x] **Q-T17-8**：以 backlog 的“JSON + Markdown 先跑通”为准，并把 `roadmap.md` §1.2 的 `syntax(框架+Rust/JSON)` 改为 `syntax(框架+JSON/Markdown)`。
- [x] **§6 依赖清单**：`tree-sitter`、`tree-sitter-highlight`、`tree-sitter-json`、`tree-sitter-markdown` 逐项通过（许可证、近 12 个月维护、体积、替代方案、FFI/线程影响），并记录要 pin 的版本。
- [x] 以上全部确认后，本 ADR 状态改为 **Accepted**，T-0017 才能从“待确认”改为“Ready”。
- [x] **Q-T19-1**（2026-12-02）：T-0019 选“方案 A/C 组合”（自研 `QueryCursor` 增量路径，`tree-sitter-highlight` 降为 dev-dependency oracle），已确认；据此修订 §1/§3/§4/§8 与“后果”。
- [x] **Q-T19-2/3/5/6/7**：session 持 `Arc<SyntaxEngine>`；Markdown inline 按块缓存；dirty 向外扩（行 + 整节点）；`HighlightStats` 四个计数器；`Send + !Sync`。均已按推荐项确认。
- [x] **D1–D5（2026-12-02，T-0019 实现后的人类裁决，全部同意）**：
  - D1：语法错误的文档回退全量（正确性优先，M2 再优化）。
  - D2：dirty 扩展改为“整行 + 两侧 1 字节 + 迭代扩到 capture 全范围”，替代 Q-T19-5 的“顶层节点”。
  - D3：Markdown inline 缓存 span，不缓存 inline 树，替代 Q-T19-3 的推荐项。
  - D4：冻结公共 API 变动：删 `SyntaxError::Highlight`、加 `InvalidEdit`/`LengthMismatch`、加 `with_engine`、重导出 `Point`。
  - D5：批准本 ADR 修订的状态行与标题。
