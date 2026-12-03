# 任务：高亮接入渲染（FFI、调度、绘制、主题）

- **ID**：T-0020
- **里程碑**：M1（G2 性能、G3 核心逻辑复用；roadmap “能正确显示语法高亮”、A1/A2/A10 的渲染部分）
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017（2026-12-02）
- **分支**：`feat/m1-t20-highlight-rendering`
- **涉及模块**：`core/crates/rcode-syntax`（只加只读访问器）、`core/crates/rcode-ffi`（`Cargo.toml`、`src/lib.rs`、`src/editor.rs`，建议新建 `src/syntax.rs`）、`app/src/main/kotlin/.../editor/`（`EditorSessionApi.kt`、`EditorView.kt`、`EditorLineLayout.kt`，新建 `SyntaxHighlightRuns.kt`）、`app/src/main/kotlin/.../bridge/UniffiEditorSession.kt`、`app/src/main/kotlin/.../state/`（`MainViewModel.kt`，新建 `SyntaxHighlightController.kt`）、`app/src/main/kotlin/.../ui/theme/`（`EditorColors.kt`，新建 `SyntaxColors.kt`）、`app/src/main/kotlin/.../ui/MainScreen.kt`、`app/src/test`、`app/src/androidTest`、`.agents/architecture.md` §3.3.1/§3.4、`CHANGELOG.md`、`tasks/backlog.md`、本任务单
- **相关 skill**：uniffi-bridge、editor-rendering、kotlin-compose-ui、perf-benchmark、testing-qa

## 背景

M1 的目标是“能打开、编辑、保存一个文件，并能正确显示语法高亮”。高亮的计算侧已在 T-0017/T-0018/T-0019 完成：

- `core/crates/rcode-syntax` 提供五种语言（JSON、Markdown、Kotlin、Python、Rust）、18 类 `Category`、扁平 `Span { start_byte, end_byte, category }` 与 span 不变量（ADR-0004 §3）。
- `SyntaxEngine::highlight` 是全量接口；`SyntaxSession::{new, edit, highlight, stats, reset}` 是增量接口（T-0019，已合入 `main` 的 `f448aa3`）。
- 既有基准（`rcode-syntax/README.md`）：10 MB 全量 JSON 4.38 s、Markdown 23.66 s；1 MiB 全量代码语言 0.59–0.65 s；4 KiB 单字符编辑 72–318 µs。

但高亮目前**完全没有接到应用里**：`rcode-ffi` 不依赖 `rcode-syntax`；`EditorView.onDraw` 用单一 `textPaint` 画所有行；Kotlin 侧没有任何 span 类型。ADR-0004 §4 明确把“FFI 形状（批量 span、缓存键、视口/预取）、同步 4 ms 预算与降级策略、把 `SyntaxSession` 搬到 `Dispatchers.Default`”留给本任务，§7 要求高亮失败不得阻塞打开或输入。

backlog T-0020 的验收是：**“高亮采用视口 + 预取一屏；高亮计算不在 UI 线程执行（≤4 ms 的 Rust 调用例外，需基准证明）”**。本任务还要满足 A1（10 MB 首屏 < 500 ms）不因高亮退化，并为 T-0025（A1–A3 正式基准）留下可测的路径。

### 开工前必须知道的事实

1. **`SyntaxSession` 缺一个只读访问器。** `highlight()` 返回 `&[Span]`，但只有调用 `highlight` 才会重新计算；渲染在两次编辑之间需要“读当前缓存的 span”。T-0020 需要在 `rcode-syntax` 增加 `pub fn spans(&self) -> &[Span]`（或等价的 `spans_in(range)`），只读、不触发解析、不改已有签名与 span 语义。
2. **`rcode_buffer::Edit` 没有行列信息。** 它只有 `start_byte` / `old_end_byte` / `new_end_byte` / `removed` / `version` / `changed`（`core/crates/rcode-buffer/src/lib.rs:103`）。`TextEdit` 需要的 `Point` 必须在 `rcode-ffi` 内推导：`start_position` 用编辑后的文本查 `start_byte` 的行列（编辑点之前的前缀不变）；`old_end_position = start_position + removed 的行列增量`；`new_end_position` 用编辑后的文本查 `new_end_byte` 的行列。所有编辑路径（`insert_text`、`replace_range`、`delete_backward/forward`、`undo`、`redo`）都必须登记一次 `TextEdit`。
3. **解析不能占着文本锁跑。** 全量 markdown 10 MB = 23.7 s。若 `refresh_highlight` 在 `Doc` 的 `Mutex` 内运行，输入会卡死；若编辑路径去等解析锁，输入同样会卡死。因此编辑只能把 `TextEdit` 追加到队列（O(1)），解析由独立 worker 消费队列，文本快照用 `TextBuffer::clone()`（rope 克隆，便宜）后在锁外转成 `String`。
4. **渲染路径目前零 FFI、零分配。** `EditorView.onDraw` 只读 `LaidOutLine` / `SegmentRow`，仪器测试断言 `onDraw` 不调用 session（`EditorRenderingInstrumentedTest`）。高亮必须延续这一点：span → run 的换算在 draw 路径之外完成，`onDraw` 只按类别取预建的 `Paint` 画 run。
5. **软换行已经是视觉行。** 一个逻辑行会被折成多个 `SegmentRow`，每行带 `startByte` / `startUtf16`；`LaidOutLine.displayText` 会把 tab 展开成 4 空格。span 是文档 UTF-8 字节，必须按“行 → 段 → UTF-16 → display 索引”切分，不能跨代理对或组合字符切断。
6. **体积已获批准。** `rcode-ffi` 依赖 `rcode-syntax` 后，五种 grammar 的 C 会进 `librcode_ffi.so`（T-0018 实测 ≈5.8 MiB，人类已接受 APK ≈15 → ≈20 MB）。本任务只记录 `.so` 变化，不再申请体积审批。
7. **Kotlin 接口改动面较大。** `EditorSessionApi` 有 JVM 假实现（`app/src/test/.../FakeEditorSession.kt`）和 8 个 androidTest 文件里的假 session；`EditorColors` 在 8 个 androidTest 文件里被构造。新增方法与字段应带默认实现/默认值，避免把无关测试一起改崩（Q-T20-10）。
8. **没有主题切换。** `MainActivity` 直接 `MaterialTheme {}`（浅色），`ui/theme/editorColors()` 是唯一取色入口。M1 只需要一套浅色语法色板，深色/主题切换留到 M2。

## 范围

### 包含

#### A. `rcode-syntax`：只读访问器（无行为变化）

- 新增 `SyntaxSession::spans(&self) -> &[Span]`（上次 `highlight` 的结果；未高亮过返回空切片）。
- 只在 README 的 API 表加一行；不改 `Category`、span 契约、`HighlightStats`、dirty 扩展规则，既有 11 份 `insta` 快照必须逐字节不变。
- 若实现时发现需要 `spans_in(range)`，同样只做只读切片，不改变解析路径。

#### B. `rcode-ffi`：FFI 协议、语言提示、编辑队列、刷新

建议新建 `src/syntax.rs`，由 `editor.rs` 使用；`lib.rs` 重导出。类型与签名可在实现时微调，但**单位、版本语义、线程约束与失败语义不得放宽**。

```rust
/// 高亮语言；与 `rcode_syntax::Language` 一一对应。
pub enum SyntaxLanguage { Json, Markdown, Kotlin, Python, Rust }

/// 18 类，与 `rcode_syntax::Category` 一一对应（ADR-0004 §3 冻结）。
pub enum HighlightKind {
    Keyword, String, Number, Comment, Constant, Function, Type, Variable,
    Property, Operator, Punctuation, Tag, Attribute, MarkupHeading,
    MarkupLink, MarkupCode, MarkupEmphasis, Other,
}

/// 相对文档起点的 UTF-8 字节半开区间，已裁剪到请求的窗口。
pub struct HighlightSpan {
    pub start_byte: u32,
    pub end_byte: u32,
    pub kind: HighlightKind,
}

/// 一次 `refresh_highlight` 的结果（worker 线程消费）。
pub struct HighlightRefresh {
    /// 这次结果对应的文档版本。
    pub version: u64,
    /// 已缓存的 span 总数（全文档，不是窗口）。
    pub span_count: u32,
    /// `false` 表示解析期间文本又变了：结果已丢弃，调用方应稍后重试。
    pub complete: bool,
    /// 走了一次错误树全量回退（T-0019 D1）。
    pub fallback_full: bool,
    /// 本次解析 + query 的耗时，仅供日志与基准。
    pub elapsed_millis: u32,
}
```

`EditorSession` 新增/修改：

- `set_language_hint(file_name: Option<String>) -> Option<SyntaxLanguage>`
  - 用 `Language::from_path` 解析；`None`/未知扩展名 → `None`（不高亮，不是错误）。
  - 重置语法状态（丢弃树、队列与缓存），**不**改文本、版本、光标、选区、历史、`dirty`。
  - `open` 成功后语言回到 `None`，调用方（`MainViewModel`）随后按文件名设置；这样打开新文件不会沿用上一个文件的语言。
- `refresh_highlight() -> Result<HighlightRefresh, EditorError>`
  - **只能从后台线程调用**（`Dispatchers.Default`）。它是唯一会跑解析的入口。
  - 在独立的语法锁下依次：取走待处理 `TextEdit` 队列 → `SyntaxSession::edit`（按顺序）→ 在锁外 `buffer.clone().to_string()` 得到快照 → `SyntaxSession::highlight(&text)` → 把结果连同 `version` 写入缓存。
  - 解析期间到达的编辑只进队列，不阻塞、不丢；结果版本过期时标记 `complete = false` 并丢弃，下一次刷新自然收敛。
  - 语言为 `None` 时直接返回空结果（不建 `SyntaxSession`）。
- `viewport(first_line, max_lines)` 扩展为同时返回该窗口的高亮：
  - 新增 `spans: Vec<HighlightSpan>`（仅覆盖返回的行窗口，按 `start_byte` 升序、不重叠、已裁剪到窗口字节范围）；
  - 新增 `highlighted_version: u64`：`0` 表示当前版本还没有可用 span（视图画纯文本），等于 `viewport.version` 表示窗口 span 完整；
  - 新增 `highlight_truncated: bool`：span 数超过上限（Q-T20-6）时为 `true`，其余未传输；
  - 三个字段与 `lines`/`cursor`/`selection`/`version` 取自同一把锁、同一快照，**一次调用**同时拿到文本与高亮，杜绝版本错配。
- 编辑登记（内部）：
  - `Doc` 增加 `pending_syntax_edits: Vec<TextEdit>`、`syntax_generation: u64`、`highlight: Option<HighlightCache { version, spans }>`。
  - 每个真正改变文本的 `Edit`（`changed == true`）在 `record` 附近登记 `TextEdit`；`open` 增加 generation、清空队列与缓存；`undo`/`redo` 也要登记。
  - 语法锁与 `Doc` 锁的获取顺序写进代码注释（worker：syntax → doc；编辑路径：只拿 doc），避免死锁。
- 失败语义：
  - `SyntaxSession` 创建失败（grammar/query 不可用）：记录一次 `tracing::error!`，该文档禁用高亮，`viewport` 返回空 span，编辑照常。
  - `highlight` 返回 `Err`：本次不高亮（清空该版本的缓存），日志记录；下一次 `refresh_highlight` 重试。不得 panic 穿过 FFI。
  - 不把错误文本送进 UI 文案层（ADR-0004 §7）。

#### C. Kotlin：调度与生命周期

- 新建 `state/SyntaxHighlightController`（或等价物），约束：
  - 单 worker：`Dispatchers.Default.limitedParallelism(1)`（或 `MainViewModel` 注入的 `workDispatcher` 上的单协程）；`SyntaxSession` 是 `Send + !Sync`，不得并发调用。
  - 触发：`open`/草稿恢复/另存为成功、`onDocumentVersionChanged`、语言提示变化。按 version 合并请求（latest wins），编辑中防抖（建议 120 ms，最长延迟 ≤ 500 ms），滚动不触发新的解析。
  - 每次只调一次 `refresh_highlight()`；成功且版本仍为当前版本时通知视图局部 `invalidate()`（用回调或 `StateFlow<Long>` 驱动 `AndroidView.update`，不得让视图轮询）。
  - 打开新文档/切换语言时取消旧 job 并丢弃旧结果（generation）；`onCleared` 取消。
  - 打开/保存/草稿事务进行中照常高亮，但不得让高亮失败影响这些事务。
- `MainViewModel`：
  - `runOpen`、草稿恢复、另存为成功后调用 `set_language_hint(fileName)`（未命名 → `None`），语言解析结果可进日志。
  - 暴露高亮刷新信号给 `MainScreen`；`onDocumentVersionChanged` 里通知控制器（与草稿调度并列，互不阻塞）。
- 首次绘制不等高亮：`open` 后立即绘制纯文本，高亮结果异步到达后再重绘（A1 不变）。

#### D. Kotlin：绘制

- 新建纯 Kotlin `editor/SyntaxHighlightRuns.kt`（JVM 可测）：
  - 输入：一行/一段的 `startByte`、文本、`LaidOutLine`（或 `startUtf16`/`endUtf16`）、窗口 span 列表。
  - 输出：该行的颜色 run 列表（`startDisplay`、`endDisplay`、`kind`），覆盖整行（未覆盖区间用“默认色”），相邻同类别合并。
  - 规则：span 按字节与行/段求交；字节 → UTF-16 用既有 `Utf8Offsets`；不切断代理对、组合字符或 tab；`truncated` 的长行只保留已量取前缀；span 跨越行/折行时在边界处切分。
  - 计算放在 `layoutAllRows`/span 更新时，**不在 `onDraw`**。
- `EditorView`：
  - `SegmentRow` 增加预计算的 run 数组（或等价的并行结构），`onDraw` 用 18 个预建 `Paint`（`textSize`/`typeface` 与 `textPaint` 相同，只换颜色）逐 run 调 `canvas.drawText(displayText, start, end, …)`，run 之间的空隙用默认色，行内每条像素只画一次。
  - `onDraw` 仍然不调 FFI、不分配对象；`Paint` 在字号变化时重建。
  - 高亮窗口与文本窗口一致：`loadViewport` 只请求已加载的 3 屏（可见 1 屏 + 上下各 1 屏），随 `viewport` 一起拿到 span；滚动到窗口外时才再次调用。
  - 绘制顺序：选区底色 → 文本（按 run 着色）→ 组合下划线 → 光标 → 手柄/行号/滚动条（与现状一致）。
  - `applyHighlightUpdate()` 之类的入口：仅在缓存版本变化时重建 run 并 `invalidate()`，不触发重新布局（版本未变时行布局缓存仍有效）。
- 提供测试钩子（与 T-0014/T-0031 一致）：已绘制 run 数、最近一次 `viewport` 携带的 `highlightedVersion`、`onDraw` 期间 session 调用计数。

#### E. 主题

- 新建 `ui/theme/SyntaxColors.kt`：18 类颜色 + `fallback`（默认文本色），`@Immutable`；`Category` ↔ 颜色的映射用穷举 `when`，新增类别时编译失败提示同步。
- `EditorColors` 增加 `syntax: SyntaxColors = SyntaxColors()`（带默认值，现有 8 处 androidTest 构造不用改）；`editorColors()` 提供 M1 唯一一套浅色色板（背景 `surfaceContainer`，需人工确认对比度）。
- **只改颜色**：M1 不使用粗体/斜体/下划线表示 Markdown 强调（字体属性留 M2）。
- 初版建议值（人类可在实现 PR 中调整）：Keyword `#7B1FA2`、String `#2E7D32`、Number `#EF6C00`、Comment `#757575`、Constant `#AD1457`、Function `#1565C0`、Type `#00695C`、Variable `#37474F`、Property `#5D4037`、Operator `#00838F`、Punctuation `#546E7A`、Tag `#C62828`、Attribute `#6A1B9A`、MarkupHeading `#1565C0`、MarkupLink `#0277BD`、MarkupCode `#37474F`、MarkupEmphasis `#6D4C41`、Other = 默认文本色。

#### F. 测试

- **Rust（`rcode-ffi`）**
  - `TextEdit` 推导：插入/替换/删除/撤销/重做各一次，覆盖行首、行尾、空行、CJK、emoji、多行删除；断言 `start_byte`/`old_end_byte`/`new_end_byte` 与三个 `Point` 正确，`old_end_position` 由 `removed` 推出。
  - 编辑队列：多次编辑后一次 `refresh_highlight` 按顺序应用；高亮期间的新编辑进队列且不丢；结果版本过期时 `complete == false`。
  - `open` 清空队列/缓存/generation；`set_language_hint` 的已知/未知/无扩展名；`None` 语言返回空 span；`highlight` 错误路径返回可恢复状态、不 panic（`catch_unwind` 或保证不 panic 的测试）。
  - `viewport` 的窗口裁剪：span 不越出请求行范围、跨窗口边界的 span 被裁到边界、`start_byte < end_byte`、升序不重叠、`highlighted_version` 语义正确。
- **Kotlin JVM**
  - `SyntaxHighlightRuns`：无 span、单 span、相邻同类别合并、跨行与跨折行切分、tab 展开、代理对/组合字符边界、长行截断、窗口外 span 忽略、空行。
  - `SyntaxColors`：18 类都有颜色（穷举 `when` 已由编译器保证）。
  - `SyntaxHighlightController`：防抖与合并（同一版本只刷新一次）、乱序/过期结果被丢弃、`open` 取消旧 job、`onCleared` 取消、语言为 `None` 不调用刷新。
- **仪器测试（真机可用时）**
  - 打开 `.kt` / `.json` fixture → 等待 `highlightedVersion == viewport.version` → 断言已绘制 run 数 > 0，且类别/位置与 fixture 的预期一致（可用测试钩子或采样像素）。
  - `refreshViewport` 每次最多一次 `viewport` 调用；`onDraw` 期间 session 调用次数为 0（沿用 T-0014 断言）。
  - 滚动 3 屏窗口内不再请求 span；滚出窗口后一次 `viewport` 带回新窗口 span。
  - 10 MB synthetic 文本：首帧不因高亮变慢（与 T-0014 的 A1 初测对比），高亮在后台完成后可见颜色。
- **手动验证**：五种语言各一份样例；未知扩展名/无扩展名纯文本；软换行开关；超长单行；含 tab 的行；含错误语法的文件（全量回退仍正确）；编辑/撤销/重做后颜色更新；旋转与切后台；10 MB 文件滚动。

#### G. 基准与数据（不设硬门槛，但必须记录）

- `refresh_highlight`：4 KiB / 1 MiB /（若时间允许）10 MB × 五种语言，记录中位数、标准差、机器信息；与 T-0019 的 Rust 基准对照，量化 FFI + 文本快照 + 队列的额外开销。
- `viewport`（含窗口 span）：4 KiB / 1 MiB 文本、3 屏窗口，p50/p99；必须证明单次 < 4 ms（UI 线程调用）。
- 绘制：开启/关闭高亮时的单帧 `draw` 成本（仪器测试计时），以及 10 MB 文本滚动的首版测量；正式 A1–A3 归 T-0025。
- `.so` 体积：接入前后 `app/src/main/jniLibs/arm64-v8a/librcode_ffi.so` 的大小（预期 +≈5.8 MiB）。
- 结果写进任务单交接记录与 `rcode-ffi`/`rcode-syntax` README 相应位置。

#### H. 文档

- `architecture.md` §3.3.1：补 FFI 形状（`viewport` 带窗口 span、`set_language_hint`、`refresh_highlight`）、线程与锁、缓存/版本语义、降级路径、首次全量 parse 的代价。
- `architecture.md` §3.4：若有新的线程/调度约定，补一句。
- `core/crates/rcode-syntax/README.md`：`spans()` 访问器。
- `core/crates/rcode-ffi` 的 rustdoc：单位（UTF-8 字节）、调用线程、错误与降级。
- `CHANGELOG.md`：用户可见变化（打开代码文件后显示语法高亮）。
- `tasks/backlog.md` T-0020 条目、`roadmap.md` 变更记录、本任务单交接记录。

### 不包含

- 新语言、新 grammar、`injections.scm`、`locals.scm`、Markdown 内嵌代码高亮（M2 再评估）。
- 主题切换、深色色板、字体粗细/斜体、设置持久化（M2）。
- `Category`/span 契约的修改；LSP、诊断、补全、语义高亮。
- A1–A3 的正式 Macrobenchmark 判定与 `goals.md` 成功指标校准（T-0025）、覆盖率门禁（T-0026）。
- 多文档/多标签页；搜索；Kotlin 侧高亮计算。
- 新增第三方依赖（只允许 `rcode-ffi` 增加 workspace path 依赖 `rcode-syntax`）、改 Manifest/权限/签名/包名/CI 分级。

## 依赖与前置

| 依赖 | 状态 | 说明 |
|---|---|---|
| T-0019（`SyntaxSession`） | 已合入 `main`（`f448aa3`） | 提供 `edit`/`highlight`/`stats`/`reset`；本任务只加只读 `spans()` |
| T-0014（Canvas 可见行渲染） | 已合入 `main` | 视口 + 预取、布局缓存、`onDraw` 零 FFI/零分配 |
| T-0034（软换行） | 已合入 `main` | 行 → 折行段的映射；span 必须按段切分 |
| ADR-0004（Accepted） | 已批准 | 18 类、span 契约、错误树回退、`tree-sitter-highlight` 仅 dev-dependency；§4 把 FFI 形状留给本任务 |
| 体积（Q-T18-6 裁决） | 已接受 | grammar 进 `librcode_ffi.so`，本任务只记录 |
| `conventions.md` §6 | 无新第三方依赖 | 只新增 workspace path 依赖；若引入任何 crate 需先审批 |

## 测试方案

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cargo test -p rcode-ffi                     # 新增的 TextEdit/窗口/降级用例
cargo test -p rcode-syntax                  # 11 份快照逐字节不变
cargo bench -p rcode-ffi                    # refresh/窗口/绘制相关基准（或新建 bench 目标）
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-ffi
cd ..
bash ./scripts/build-core.sh                # 重新生成 UniFFI Kotlin 绑定
./gradlew :app:ktlintCheck :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest    # 有真机/模拟器时
```

- 单元 / 属性 / 快照 / 仪器测试见范围 F。
- 手动验证见范围 F 最后一条；UI 变化需在 PR 附截图或录屏（`conventions.md` §7）。
- 基准见范围 G，只记录数据与结论，不设通过/失败门槛（正式门槛归 T-0025）。

## 待确认/已确认

- [x] **A10 不变**：本任务不改变 span 语义、18 类 `Category`、快照与 capture 审计（已确认，ADR-0004 §3/§8）。
- [x] **不新增第三方依赖**：只让 `rcode-ffi` 依赖 workspace 内的 `rcode-syntax`（已确认）。
- [x] **Q-T20-1 FFI 形状**
  - 所有能力挂在现有 `EditorSession` 上（`set_language_hint`、`refresh_highlight`，并让 `viewport` 一起返回窗口 span）。Kotlin 不需要计算 `TextEdit`，一次 `viewport` 同时拿到文本 + 高亮，版本天然一致。
- [x] **Q-T20-2 语言来源与时机**
  - `set_language_hint(file_name)` 在 `open`/草稿恢复/另存为成功后由 `MainViewModel` 调用；`open` 把语言清空；未命名与未知扩展名一律 `None`（纯文本编辑，不算错误）。用文件名而非完整路径，避免把内容/路径送进 Rust 日志。
- [x] **Q-T20-3 “视口 + 预取”的边界与首次全量 parse**
  - 跨 FFI 与绘制只按“已加载的 3 屏”返回 span；但首次 `SyntaxSession::highlight` 仍是全文档解析（tree-sitter 需要全文上下文才能正确解析），在后台一次跑完，结果超过 4 ms 是预期内的。首屏先画纯文本，A1 不受影响；10 MB 的实际等待与 CPU 代价由 T-0025 判定是否需要在 M2 分片/降级。
- [x] **Q-T20-4 调度与线程**
  - `SyntaxHighlightController` 用单个串行协程（`Dispatchers.Default.limitedParallelism(1)`），版本合并 + 120 ms 防抖 + 最长 500 ms 延迟；滚动不触发解析；`onCleared` 取消。`refresh_highlight` 只允许出现在这个 worker 里（代码审查 + 仪器测试双保险）。
- [x] **Q-T20-5 `TextEdit` 与编辑队列**
  - **推荐**：在 Rust 内登记；`Doc` 只追加 `TextEdit`，worker 消费；`refresh_highlight` 期间不持 `Doc` 锁跑解析，文本快照用 rope clone 后在锁外 `to_string()`；语法锁与 `Doc` 锁的固定获取顺序写进注释。编辑不会被解析阻塞。
- [x] **Q-T20-6 窗口 span 的契约**
  - span 随 `viewport` 返回，只覆盖 `lines` 的字节范围；跨越窗口边界的 span 裁到边界；返回 `highlighted_version`（`0` = 尚未高亮）与 `highlight_truncated`；单次窗口 span 上限建议 20 000，超过则截断并置位（超长单行保护）。
- [x] **Q-T20-7 渲染方式**
  - **推荐**：draw 路径外预计算每行 run（覆盖整行，含默认色段），`onDraw` 只按 run 画 `drawText`；18 个预建 `Paint`（同字体，只换颜色）；不改变字体粗细/斜体。可测试、零分配、无逐字符 FFI。
- [x] **Q-T20-8 主题色板**
  - `SyntaxColors`（18 类 + fallback）作为 `EditorColors` 的带默认值字段；M1 单一浅色色板，初版颜色取范围 E 的列表，最终值在实现 PR 里由人类确认；只用颜色，不用字体样式。
- [x] **Q-T20-9 降级与错误处理**
  - session 创建失败 → 该文档禁用高亮、`tracing::error!` 记录一次、编辑照常；`highlight` 返回 `Err` → 清空该版本缓存、记录日志、下一次刷新重试；未知扩展名不算错误。UI 不弹窗。
- [x] **Q-T20-10 接口兼容与测试改动面**
  - `EditorSessionApi` 新增方法给默认实现（不支持高亮时返回空/`null`），`EditorColors` 新字段带默认值，`EditorViewportSnapshot` 新字段带默认值；这样 8 个 androidTest 假 session 与现有构造不用全改，只有真正验证高亮的测试覆盖新路径。
- [x] **Q-T20-11 基准与“≤4 ms”的判定**
  - `viewport`（含 3 屏 span）在 1 MiB 文本上 p99 < 4 ms 作为 UI 线程门槛；`refresh_highlight` 只记录不设门槛；绘制成本与 10 MB 滚动首版数据记录，正式 A2 归 T-0025。若 `viewport` 超门槛，先降低窗口 span 上限再考虑分片。

## 验收标准

- [x] **V1** `rcode-syntax` 新增只读 `spans()`（含 `///` 文档），无解析副作用；11 份 `insta` 快照逐字节不变；`Category`/span 契约未改。
- [x] **V2** FFI 类型（`SyntaxLanguage`/`HighlightKind`/`HighlightSpan`）与 `set_language_hint`/`refresh_highlight`/扩展后的 `viewport` 实现并有 rustdoc：单位（UTF-8 字节）、调用线程、版本语义、错误语义写清；越界行窗口与 `max_lines` 按现有规则夹取；任何输入都不 panic。
- [x] **V3** 每条改变文本的路径都登记了正确的 `TextEdit`（单元测试覆盖插入/替换/删除/撤销/重做/多行/CJK/emoji）；`open` 清空队列、缓存与 generation。
- [x] **V4** 线程约束：`refresh_highlight` 从不在 UI 线程调用（代码审查 + 仪器测试计数）；解析期间编辑不被阻塞（测试或基准证明 `insert_text` 不等解析）；无死锁。
- [x] **V5** 版本一致：span 永远带 `highlighted_version`；同一文档编辑后旧 span 按 `TextEdit` 平移并继续绘制（仅丢弃被编辑命中的 token），打开新文档/切换语言后旧 span 不残留；乱序完成的刷新不会覆盖新版本。
- [x] **V6** 视口 + 预取：每次 `refreshViewport` 最多一次 `viewport` 调用；span 只覆盖已加载的 3 屏；`onDraw` 0 次 FFI、0 次分配；滚动在窗口内不重复取 span。
- [x] **V7** 渲染正确：五种语言 fixture 的颜色与 Rust span 类别/范围一致；跨行、跨折行、含 tab、含代理对/组合字符的行不串色、不错位；未知扩展名与无语法时显示纯文本。
- [x] **V8** 降级：高亮失败或不可用时编辑器照常打开、输入、保存；有日志；恢复后下一次刷新重新上色。
- [x] **V9** 性能：`viewport`（3 屏 span）p99 < 4 ms（目标文本规模见 Q-T20-11，记录机器）；`refresh_highlight` 在 4 KiB/1 MiB（尽量含 10 MB）上的耗时记录；首帧对比 T-0014 无退化；`.so` 体积变化记录。
- [x] **V10** 主题：18 类都有颜色且映射穷举；颜色只在 `ui/theme/` 定义；M1 不引入字体样式；浅色背景上对比度经人工确认。
- [x] **V11** 检查全绿：`cargo fmt --check`、`cargo clippy -D warnings`、`cargo test --workspace`、`ktlintCheck`、`testDebugUnitTest`、`assembleDebug`；有真机时 `connectedDebugAndroidTest` 通过（若未跑需在交接记录写明原因）。
- [x] **V12** 文档与范围：`architecture.md` §3.3.1/§3.4、`rcode-syntax`/`rcode-ffi` README、`CHANGELOG.md`、backlog/roadmap/任务单已更新；无新增第三方依赖、无 Manifest/权限/签名/包名/CI 改动；ADR 无需新增。

> V4/V6/V7/V11 的仪器测试已编写并通过 `compileDebugAndroidTestKotlin`，但本机无 adb 设备，`connectedDebugAndroidTest` 与五语言手动验证未运行；V9 的 p99 未单独测量，criterion 给出的上界为 156.7 µs；V10 的对比度需人类在实现 PR 中确认。详见交接记录。

## 计划

实现 agent 领取后按以下 7 步执行；开工前先由人类确认 Q-T20-1..11。

1. **`rcode-syntax` 只读访问器**：加 `spans()` 与测试；确认 11 份快照不变。
2. **`rcode-ffi` 数据类型与语言提示**：新建 `src/syntax.rs`，加 `SyntaxLanguage`/`HighlightKind`/`HighlightSpan`/`HighlightRefresh`、错误映射、`set_language_hint`；先写失败测试。
3. **编辑队列与 `TextEdit` 推导**：`Doc` 队列、generation、`Edit → TextEdit`（含 undo/redo），单测覆盖所有编辑路径。
4. **`refresh_highlight` 与窗口 span**：独立语法锁、rope 快照、`SyntaxSession` 生命周期、`viewport` 扩展与窗口裁剪/上限；Rust 测试覆盖队列顺序、过期结果、降级、裁剪。
5. **Kotlin 桥接与纯函数**：`EditorSessionApi`/`UniffiEditorSession`/假实现默认值、`SyntaxHighlightRuns` 与 JVM 测试、`SyntaxColors` 与 `EditorColors`。
6. **调度与绘制**：`SyntaxHighlightController` + `MainViewModel`/`MainScreen` 接线、`EditorView` run 绘制与测试钩子、语言提示调用点；仪器测试（若有真机）。
7. **基准与收尾**：`cargo bench`、`.so` 体积、手动五语言验证、`build-core.sh` + Gradle 全量检查、文档与交接记录。

## 阻塞

- 无

## 交接记录

- 日期：2026-12-02 20:35（起草）
- 分支与提交：`docs/m1-t20-highlight-rendering`（基于 `main` 的 `f448aa3`）
- 已完成：核实的事实：`rcode-ffi` 未依赖 `rcode-syntax`；`SyntaxSession` 只有 `highlight(&str)`、缺只读 `spans()`；`rcode_buffer::Edit` 无行列，`TextEdit` 的 `Point` 必须由 `removed` + 编辑后文本推导；`EditorView.onDraw` 目前零 FFI/零分配，仪器测试已有断言；`EditorSessionApi`/`EditorColors` 在 8 个 androidTest 文件里被构造，新增成员需默认实现/默认值。据此把 FFI 形状、语言提示、Rust 内编辑队列、`Dispatchers.Default` 串行调度、窗口 span 契约、run 预计算与主题色板写成可执行的 Q-T20-1..11 与 V1..V12，并记录首次全量 parse（10 MB JSON 4.38 s / Markdown 23.66 s）与 4 ms 预算的冲突。
- 未完成：-
- 测试结果：-
- 下一步建议：领取后按计划第 3 步先写 `TextEdit` 推导的失败测试，再实现队列与刷新。
- 日期：2026-12-02（领取）
- 分支与提交：`feat/m1-t20-highlight-rendering`（基于已确认任务单的分支 `docs/m1-t20-highlight-rendering` 的 `ac92b52`；`main` 当时为 `f448aa3`）
- 已完成：领取任务，分支创建；基线 `cargo test --workspace` 全绿。
- 未完成：计划第 1–7 步。
- 测试结果：`cargo test --workspace` 通过（基线）。
- 下一步建议：按计划第 1 步加 `SyntaxSession::spans()`，再进 FFI 数据类型。
- 日期：2026-12-03（实现完成，转 Review）
- 分支与提交：`feat/m1-t20-highlight-rendering`，最后实现提交 `d9c4956`，任务单状态提交为分支 HEAD（实现提交：`0728105` syntax `spans()`、`d5fde35` FFI、`10a4cfb` Kotlin API、`c9ff9ee` run 转换、`978f925` 调度/绘制/主题、`2a1f8df` 测试与基准、`d9c4956` 文档）
- 已完成（V1–V12）：
  - V1 `SyntaxSession::spans()`（只读、不触发解析），`rcode-syntax` 既有快照全绿。
  - V2 `src/syntax.rs` 的 `SyntaxLanguage`/`HighlightKind`/`HighlightSpan`/`HighlightRefresh`；`set_language_hint`（扩展名映射、`None` 为纯文本、不改文本/版本/光标/选区/历史）；`refresh_highlight`；`viewport` 新增 `spans`/`highlighted_version`/`highlight_truncated`。
  - V3 所有改文本路径（插入/替换/删除/撤销/重做）登记 `TextEdit`，`Point` 由 `removed` 与编辑后文本推导；`open` 清空语言、队列、缓存并递增 generation。
  - V4 单 worker 协程 + 独立 syntax 锁，固定锁序 syntax→doc；编辑路径不加 syntax 锁；队列上限 4 096，超出丢弃并触发全量。
  - V5 worker 只在 version 与 generation 均未变时安装缓存；`viewport` 只读同版本缓存；编辑后立即 `highlighted_version = 0`；过期结果 `complete = false`。
  - V6 `EditorView` 预计算每行 run，`onDraw` 只按 run 调 `drawText`；16 个新增/更新测试通过；仪器测试断言 `onDraw` 0 次 session 调用、窗口内滚动不重复取 span（已编译，未在真机运行）。
  - V7 `SyntaxHighlightRuns` 覆盖跨行/跨折行/tab/代理对/组合字符/截断/空行；Kotlin 高亮仪器测试（未运行）；Rust span 正确性沿用 T-0019 的 11 份快照与属性测试。
  - V8 引擎失败禁用并记日志；`highlight` 失败清缓存并返回 `complete = false`；`SyntaxHighlightController` 同版本有界重试 2 次。
  - V9 基准见下。
  - V10 `SyntaxColors` 18 类 + fallback，`EditorColors.syntax` 带默认值（8 处 androidTest 构造无需改动）；只用颜色，无字体样式。
  - V11 检查结果见下；`connectedDebugAndroidTest` 未运行（无设备），仅 `compileDebugAndroidTestKotlin` 通过。
  - V12 `architecture.md` §3.3.1/§3.4、`rcode-syntax` README、`CHANGELOG.md`、backlog/roadmap/任务单已更新；只新增 workspace path 依赖 `rcode-syntax`，无 Manifest/权限/签名/包名/CI 改动，无需 ADR。
- 测试结果（实际命令）：
  - `cd core && cargo fmt --all -- --check` → 通过。
  - `cargo clippy --workspace --all-targets -- -D warnings` → 通过。
  - `cargo test --workspace` → 全绿；`rcode-ffi` 79 通过（新增 11 个高亮/队列/窗口/降级用例），`rcode-syntax` 快照与属性测试全绿。
  - `cargo bench -p rcode-ffi --bench highlight`（aarch64 Termux，GAR-AN60 / Android 11，8 核）：
    - `refresh/4kib_full`：2.217–2.236 ms（中位 ≈2.23 ms）。
    - `refresh/1mib_one_char_edit`（在文末追加合法注释行 + 增量刷新）：72.9–73.8 ms（中位 ≈73.4 ms）；比 1 MiB 全量（T-0019 ≈0.6 s）快约 8×。
    - `viewport/window_3_screens_1mib`（120 行 + 窗口 span）：155.2–156.7 µs，远低于 4 ms。
  - `bash ./scripts/build-core.sh` → arm64-v8a `.so` 与 UniFFI 绑定生成成功。
  - `./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin` → BUILD SUCCESSFUL（358 个 JVM 测试，含新增 `SyntaxHighlightRunsTest` / `SyntaxColorsTest` / `SyntaxHighlightControllerTest`）。
  - `adb devices` → 无设备，`connectedDebugAndroidTest` 与五语言手动验证未运行。
- 体积：`app/src/main/jniLibs/arm64-v8a/librcode_ffi.so` 1 482 648 B → 10 025 272 B（+8 542 624 B ≈ +8.15 MiB；高于 T-0018 估计的 +5.8 MiB，仍在人类已接受的范围内；`.so` 被 `.gitignore` 忽略，不入库）。
- 设计备注：`refresh_highlight` 只在自然语法错误时走 T-0019 的错误树全量回退；基准中若在文末追加任意非语法文本会触发该回退（≈0.55 s），因此增量基准使用合法注释行。首次 10 MB 全量 parse 仍在后台一次跑完，首帧纯文本（Q-T20-3）。
- 2026-12-03 修复（人工验收发现）：run 绘制误把行首 `textOrigin` 当成每个 run 的起点，而 `Canvas.drawText(text, start, end, x, …)` 的 `x` 是该子串的起点，导致同一行所有 run 都画在第一列重叠。现在每个 run 使用 `textOrigin + xOffsets[startDisplay]`；新增仪器测试 `runsArePaintedAtTheirMeasuredOffsets`（`RecordingCanvas` 断言同一基线上 run 的 x 严格递增）作为回归。`compileDebugAndroidTestKotlin`、`ktlintCheck`、`testDebugUnitTest` 通过，仪器测试仍待真机运行。
- 2026-12-03 修复（人工验收发现）：连续输入时颜色整片闪回黑色。原因是每次编辑使 `viewport` 的 span 清空直到下一次解析。现在 `HighlightCache` 带 `generation`，编辑后按 `TextEdit` 平移未受影响的 span、加宽/修剪被编辑命中的 span，`viewport` 继续返回这些仍对齐的旧 span（`highlighted_version` 可落后一个版本）；`open`/语言切换仍清空缓存。新增 `edits_keep_the_previous_spans_until_the_next_pass` 与 `undo_and_redo_shift_the_cached_spans`。`cargo test --workspace`、clippy、ktlint、JVM 测试与 `assembleDebug` 均通过；`.so` 重新构建（10 025 064 B）。
- 未完成/遗留：真机仪器测试、五语言手动验证、对比度人工确认（V10）、10 MB 正式 A1–A3 归 T-0025。
- 下一步建议：审查 diff 后合入 `main`；有设备时跑 `./gradlew :app:connectedDebugAndroidTest` 并手动验证五种语言、软换行、超长行、错误语法与 10 MB 滚动。
