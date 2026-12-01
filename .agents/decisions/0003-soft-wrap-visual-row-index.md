# ADR-0003：软换行的视觉行索引由 Rust 维护，Kotlin 负责折行与像素几何

- **状态**：Accepted
- **日期**：2026-12-01 10:02
- **决策人**：HBcao
- **相关任务**：T-0034（软换行）；Q-T34-1..6；T-0021（字号/行号设置通道）；backlog Q7

## 背景

M1 的编辑器目前把**一个逻辑行当作一个视觉行**：

- `EditorScrollGeometry.maxScrollY` 用 `lineCount * lineHeight` 算总高，`firstLineFor` 用 `floor(scrollY / lineHeight)` 找首行，`lineForContentY` 用同一个公式做点击命中；`EditorView.lineTop(lineIndex) = paddingTop + lineIndex * lineHeight`。
- `LineLayoutBuilder.layout` 只量到布局窗口为止，超出部分置 `truncated = true`；长行靠 `scrollX` 与 512 px 分档窗口横向查看（T-0014 / T-0015）。
- `viewport(firstLine, maxLines)`（`core/crates/rcode-ffi/src/editor.rs`）一次只返回 ±1 屏的**逻辑行**，Kotlin 不能为了总高去测量整篇 10 MB 文本。
- 选区几何（`EditorSelectionGeometry`）、手柄（`SelectionHandleGeometry`）、滚动条、拖拽自动滚动、光标 reveal 都建立在“行号 × 行高”上。

软换行要把这个模型拆成两套坐标：

- **逻辑行坐标**：文本、UTF-8 字节、光标/选区的权威偏移、撤销/重做、IME、`version`、`dirty`。这些**不变**，仍由 Rust 持有。
- **视觉行坐标**：绘制、点击、选区高亮、手柄、滚动、滚动条、行号对齐。视觉行是 `(逻辑行, 段)` 的展开，一个逻辑行可以占 0 个（不存在）到很多个视觉行；空行占 1 个视觉行。

真正的难点不是折行本身，而是**文档级视觉行总数**：总高、滚动条长度、“能滚到最后一个视觉行”、以及滚动条拖动后的定位都需要它；但 10 MB 文本不能在 UI 线程同步测量，编辑后（包括 `undo`、`replaceRange`、IME 改到光标以外的行）又必须增量更新。Q-T34-2 已确认方向：Rust 侧维护每行显示列数与视觉行数，Kotlin 按列数折行并换算像素。本 ADR 把这个方向固定为可实现的契约。

### 术语与单位

| 名称 | 定义 |
|---|---|
| 显示列（column） | 等宽字体下的显示单元，不是字节、不是 UTF-16、不是 Unicode scalar |
| 视觉行（visual row） | 文档内从 0 开始、自上而下的显示行；总数至少为 1（空文档） |
| 段（segment） | 一个逻辑行内从 0 开始的折行段；段 `i` 对应视觉行 `visual_row_of_line(line) + i` |
| 段区间 | 原始行文本（未展开 tab）中的 UTF-16 半开区间 `[startUtf16, endUtf16)` |

## 约束

1. **文本权威在 Rust**（`architecture.md` §3.1）：折行是视图状态，不得改变 `version`、撤销栈、`dirty`，也不得把折行结果写回缓冲区。
2. **Kotlin 不缓存全文**：文档级索引不能靠 Kotlin 一次性拉取所有行来建立。
3. **`onDraw` 不分配、不调 FFI**；只绘制 viewport ±1 屏（`architecture.md` §3.3）。
4. **UI 线程 4 ms 预算**（§3.4）；编辑、滚动、开关切换都不能做全文同步测量。
5. **10 MB 下满足 A2**：`viewport` 调用次数不随总行数增长，滚动不得引入明显掉帧。
6. **设置通道已存在**：`EditorViewSettings`（`state/EditorViewSettings.kt`）经 `applySettings` 推给 `EditorView`；字号、行号槽、`textOriginX()` 由 T-0021 提供。软换行默认关闭（Q7）。
7. **关闭软换行时与现状逐像素一致**：旧路径（`truncated` + `scrollX` 分档）保留，不被新折行代码替换。

## 备选方案

1. **方案 A：Rust 维护文档级视觉行索引，Kotlin 按列数折行并换算像素**（Q-T34-2 已确认方向）
   - 优点：总高、滚动条、最后一行可达性与 viewport 解耦；编辑后只重算受影响行，索引增量更新；Kotlin 不拉全文，像素测量仍由 `Paint` 在本地完成；FFI 只增加只读查询和小字段。
   - 缺点：列模型、grapheme 边界与折行规则要在 Rust 和 Kotlin 各实现一次，必须靠规范与一致性测试锁定；Rust 侧需要 Unicode 宽度/分段能力（新增依赖，需 §6 审批）；两侧 Unicode 数据版本可能漂移。

2. **方案 B：Kotlin 侧建立视觉行索引**
   - 优点：不新增 Rust 依赖、不改 FFI；折行实现只有一份。
   - 缺点：建立索引必须按 `viewport` 分块拉取整个文档（10 MB 文本短暂进入 Java 堆，违反 §3.1 的精神并带来 GC 压力）；编辑后 Kotlin 拿不到 Rust 的 `Edit` 范围，无法只失效受影响行，只能整篇重扫或新增“返回编辑范围”的 FFI；索引与文本版本之间还要自己维护一致性。大文件下不可接受。

3. **方案 C：Rust 计算折行断点并把段区间直接返回给 Kotlin**
   - 优点：断行/列模型/grapheme 只实现一次，索引与屏幕几何不可能漂移；Kotlin 只做像素换算。
   - 缺点：FFI 协议要按“视觉行”取行并返回段数组，`viewport` 需要重写；长行会产生较大的段数组，需要额外的窗口化协议；与 Q-T34-2 已确认的“Kotlin 按列数折行”分工不同，需要人类重新确认。
   - 定位：作为方案 A 的**回退方案**。若一致性测试证明两侧无法稳定对齐，重新提交审批后改用 C，不直接切换。

4. **方案 D：不建文档级索引，按已加载行估算总高**
   - 缺点：滚动条不准、无法可靠滚到最后一个视觉行、滚动条拖动会跳；不满足 V5。排除。

## 决定（方案 A，待批准）

选择方案 A：**Rust 持有每行显示列数、每行视觉行数与文档级累计索引；Kotlin 持有 `columnsPerRow` 与像素几何，按同一套列模型折行可见行**。理由是这是唯一同时满足“10 MB 不全文测量”和“Kotlin 不缓存全文”的所有权划分；方案 B 在大文件下不成立，方案 C 作为一致性失败时的回退。

以下小节是方案的约束性内容，T-0034 的实现必须遵守；具体函数命名可在实现时调整，但单位、失效规则、复杂度上界不得放宽。

### 1. 显示列模型（两侧必须完全一致）

- `tab` 展开为 **4 列**（与 `LaidOutLine.TAB_SIZE` 一致，Q-T14-3）；不是 tab stop，续行不缩进（Q-T34-1）。
- East Asian Width 为 `W`（Wide）或 `F`（Fullwidth）的 scalar 计 **2 列**；`A`（Ambiguous）、`H`、`Na`、`N` 计 1 列。
- 组合字符（`Mn`、`Me`）与零宽格式字符（`Cf`，含 ZWJ、ZWNJ、变体选择符）计 **0 列**；控制字符（`Cc`）计 0 列。
- 其它 scalar 计 1 列。
- **grapheme cluster 是断行的原子单位**：不得在 cluster 内断开（不切断代理对、不切断 ZWJ 序列、不切断组合序列）。cluster 的列数是其成员 scalar 列数之和。
- 已知限制：ZWJ emoji 序列、肤色修饰符按“每个 emoji scalar 2 列”会高估列数（例如家庭 emoji 算 6 列而实际约 2 列），表现为**提前折行**，不破坏索引一致性。M1 接受该限制；若真机 spike 显示观感不可接受，另开任务按 cluster 级宽度修正，本 ADR 的所有权不变。
- 实现来源：Rust 侧用 `unicode-width`（EAW）与 `unicode-segmentation`（grapheme）或等价的自有表；Kotlin 侧用平台自带的 `android.icu`（API 24 起，`UCharacter` / `BreakIterator`），不新增 Kotlin 依赖。两侧 Unicode 数据版本可能不同，靠第 10 节的共享 fixture 锁定。新增 Rust 依赖按 `conventions.md` §6 逐项审批，本 ADR 不预先批准。

### 2. 折行规则

对一行文本，给定 `columnsPerRow >= 1`：

1. 从行首按 grapheme cluster 贪心填充；累计列数超过 `columnsPerRow` 时准备断行。
2. 断行前在当前段内**回退最多 8 个码点**，找最近一个空白（Unicode `White_Space`）或标点（General_Category `P*`）cluster，在其**之后**断开；空白/标点留在前一段末尾。
3. 找不到回退点则**硬断**：在当前 cluster 之前断开，不允许 cluster 跨段。
4. 空行恒为 1 段；行尾恰好等于 `columnsPerRow` 时不产生空的尾段。
5. 单个 cluster 本身宽于 `columnsPerRow` 时独占一段并允许溢出（不拆分 cluster），列为已知限制。

`columnsPerRow` 由 Kotlin 计算；只在文本区宽度或字体度量变化时重算，不每帧计算：

```
columnAdvancePx = textPaint.measureText("0")           // 等宽字体，取一个代表字符
columnsPerRow   = floor(textAreaWidthPx / columnAdvancePx).coerceAtLeast(1)
```

`textAreaWidthPx = width - textOriginX() - paddingRight`，其中 `textOriginX()` 已包含行号槽（T-0021）。像素 x 仍用每码点的实际 advance 累加（现有 `LineLayoutBuilder` 的做法），不按“列 × advance”硬算；spike 要核对 CJK/emoji/tab 的实际 advance 与列模型是否一致，若段宽系统性超出文本区，优先调整 `columnsPerRow` 的安全余量，而不是改索引所有权。

### 3. 索引所有权与结构

- **纯函数**：`rcode-buffer` 新增 `wrap` 模块（不新增 crate），提供 `display_columns(&str) -> u32`、`wrap_line(&str, columns_per_row) -> Vec<SegmentRange>` 等无状态函数；Rust 单元测试与 Kotlin 共享 fixture 都针对这一套语义。`SegmentRange` 在 Rust 内部可用 UTF-8 字节范围；对外（FFI / checkpoint）统一换成行内 UTF-16 偏移，与 Kotlin 的 `String` 下标一致。
- **有状态索引**：`rcode-ffi::Doc` 在 `TextBuffer` / `History` 旁持有 `VisualIndex`，与文本同一把锁；`columns_per_row` 是视图状态，不改变 `version`、不进入撤销栈。
- **结构**：分块数组，块大小 `B = 512` 行。每块保存本块各行的 `display_columns: u32`、`rows: u32`、块内累计视觉行数，以及块级 `rows_before`；文档总行数为最后一块的 `rows_before + rows`。块表分裂/合并时只移动块引用。
- **超长行 checkpoint**：单行视觉行数超过 `CHECKPOINT_ROWS = 64` 时，按每 64 段记录 `(segment, utf16_offset)`。Kotlin 从目标段之前的最近 checkpoint 开始折行，保证滚到该行深处的代价有上界，而不是从头扫到目标段（否则 10 MB 单行文件会出现随滚动深度增长的二次开销）。
- **索引不变量**：`sum(rows) == visual_row_count`；`line_at_visual_row(visual_row_of_line(l)).line == l`；增量更新后的索引必须与整篇重建的结果逐项相等（proptest）。

### 4. 增量更新

索引在所有会改变文本的入口之后更新，禁止绕过：

- 编辑（`insert` / `delete` / `replace` / `replace_range` 等）：用返回的 `Edit` 求受影响行范围。取 `start_byte` 与 `new_end_byte` 对应行，并**前后各多算一行**以覆盖换行插入/删除造成的行合并；只重算这些行的列数与视觉行数，再更新所在块及其后各块的 `rows_before`。复杂度 `O(B + n/B + 被编辑文本 + 受影响行文本)`，不随总行数线性增长（`n/B` 是块数，512 行一块，10 MB / 30 万行约 586）。
- `undo` / `redo`：回放仍在同一把锁内完成，Doc 用回放结果走同一更新路径。
- `open` / `reset`：整体重建。`open` 本来就在 Rust 工作线程解码 10 MB（§3.2），重建并入同一后台步骤，不额外阻塞 UI。
- 选区、光标、`version` 查询：不触碰索引。
- **软换行关闭时**（`columns_per_row = 0`）：每行 `rows = 1`，跳过所有 Unicode 扫描，编辑路径与现状同阶。默认关闭（Q7），因此未开启的用户不承担任何新开销。

### 5. `columnsPerRow` 变化时的重建

以下事件会改变 `columnsPerRow`：视图宽度、字号/字体、行号槽宽度（逻辑行位数跨 9/99/…）、软换行开关。处理规则：

1. Kotlin 在 `Dispatchers.Default` 调用 `setWrapColumns(newColumns)`；调用方禁用软换行复选框并显示“正在计算”状态（Q-T34-6），不阻塞输入。
2. Rust 在**不持有文档锁**的情况下，对文本快照做 `O(document)` 的全量重建；持锁时间只覆盖取快照与安装结果，两段各须小于 4 ms（由 perf 验证）。取快照不得在锁内复制全文。
3. 安装前校验 `version`：未变则原子替换索引；已变（期间有人输入）则丢弃结果并重试。重试有上限（例如 3 次），超过后用 `complete == false` 返回，由调用方在空闲时再次触发；不得在后台无限自旋。重试期间旧索引仍然有效，编辑继续按旧 `columns_per_row` 增量更新；软换行布局保持上一次的 `columnsPerRow`，开关保持禁用，直到安装成功。
4. 安装成功后 Kotlin 重新取行、`invalidateAll()`、clamp 两个滚动偏移并 reveal 光标。锚点规则：**软换行开关**用光标所在视觉行（Q-T34-6）；**宽度 / 字号 / 行号槽变化**沿用 T-0021 的“首可见行”语义，记录顶部视觉行对应的 `(逻辑行, 段首字节)`，重建后映射回视觉行并设置 `scrollY`，避免内容整体跳动。
5. 行号槽位数变化只会在会话内发生 `O(log10 n)` 次；即使触发一次全量重建，也走同一路径，不在 UI 线程同步执行。
6. 触发点不能在 `AndroidView.update` / `applySettings` 的 UI 线程上同步调用：由 `MainViewModel` 的协程（或视图注入的 `CoroutineScope`）在 `Dispatchers.Default` 执行，完成后再回主线程应用设置。复选框在等待期间禁用（Q-T34-6）。
7. Kotlin 同时保留 `activeColumnsPerRow`（与已安装的 Rust 索引一致）与 `pendingColumnsPerRow`：布局、`visual_rows` 校验和滚动计算只用 active；安装成功后原子切换。等待期间文本区宽度可能已经变化，允许短暂的右侧空白或轻微溢出，但不做半成品折行，否则 Kotlin 的段数会与 Rust 的 `visual_rows` 不一致。

### 6. FFI 契约（`rcode-ffi` / `bridge`）

单位约定：行、段、列为 `u32` 无符号计数；文本偏移一律 UTF-8 字节；段内下标用 UTF-16（与 `EditorLine.text` / IME 一致）。

新增或扩展（名称可调整，语义固定）：

| 项 | 语义 |
|---|---|
| `EditorLine.display_columns: u32` | 该逻辑行的显示列数；软换行关闭时为 0（不计算） |
| `EditorLine.visual_rows: u32` | 该逻辑行的视觉行数，至少 1；关闭软换行时恒为 1 |
| `EditorLine.wrap_checkpoints: Vec<WrapCheckpoint>` | 仅长行非空，`WrapCheckpoint { segment: u32, utf16_offset: u32 }`，按 segment 升序 |
| `EditorViewport.visual_row_count: u32` | 与 `lines` / `cursor` / `version` 同一快照的文档总视觉行数 |
| `EditorViewport.first_visual_row: u32` | `lines[0]`（即 `first_line`）第 0 段的全局视觉行号 |
| `set_wrap_columns(columns_per_row: u32) -> WrapUpdateResult` | `0` = 关闭；其余 = 每段列数。返回值 `{ installed_columns_per_row, version, complete }`：`complete == false` 表示重建因版本漂移未安装，调用方应在空闲时用同一值重试。视图状态：不改变 `version`、选区、撤销栈或 `dirty`；幂等；可能触发第 5 节的后台重建 |
| `visual_row_of_line(line: u32) -> u32` | 该逻辑行第 0 段的全局视觉行号；夹取到文档范围 |
| `line_at_visual_row(row: u32) -> VisualRowLocation` | `{ version, line, segment }`，夹取到 `0..visual_row_count-1`；调用方发现 `version` 已变时以最新快照为准 |

- `viewport(first_line, max_lines)` 仍是**唯一取行入口**；不新增逐行接口。软换行开启时，Kotlin 用 `line_at_visual_row(topRow)` 和 `line_at_visual_row(min(topRow + 3 × visibleRows, total - 1))` 求逻辑行范围，再一次 `viewport` 取回（行数不超过 3 × 可见视觉行数，远低于 10000 上限）。
- 不把折行结果写入 `EditorLine.text`；`text` 始终是原始逻辑行，不含终止符。
- `bridge/UniffiEditorSession` 只做 record ↔ data class 映射；`EditorSessionApi` 的默认实现（测试 fake）保持 `columns_per_row = 0` 的旧行为。

### 7. Kotlin 折行与坐标映射

- **纯逻辑**：新增 `editor/SoftWrap.kt`（或等价）实现第 1、2 节规则，输入行文本、`columnsPerRow`、可注入的宽度/grapheme 提供者，输出 `VisualSegment(startUtf16, endUtf16, startColumn)`。生产实现用 `android.icu`；JVM 单测用固定宽度的假实现，不依赖 `android.graphics`。
- **布局**：`LaidOutLine` 拆出 `VisualLineLayout`（一段一份）：`lineIndex`、`segmentIndex`、`startUtf16`、`endUtf16`、展开 tab 后的 `displayText`、逐 UTF-16 边界的 `xOffsets`、`width`。缓存键为 `(documentId, version, fontConfig, lineIndex, segmentIndex)`；`columnsPerRow` 与现有的 `maxWidthPx` 一样不进键，变化时由 `invalidateAll()` 整库失效。容量按“可见视觉行数 × 3”计算。软换行关闭时保留现有 `LaidOutLine` 单段路径，保证逐像素一致。
- **长行起点**：渲染目标段前，先用 `wrap_checkpoints` 中 `segment <= 目标段` 的最近一项作为起点，最多再走 63 段；没有 checkpoint 的正常行从段 0 开始，成本与现有布局窗口同阶。
- **映射契约**（双向换算只能走这些入口，`EditorView` 不得另写一套字符映射）：

  | 从 | 到 | 入口 |
  |---|---|---|
  | 全局视觉行 `row` | `(line, segment)` | Rust `line_at_visual_row` |
  | `(line, segment)` | `row` | `visual_row_of_line(line) + segment` |
  | `segment` | 行内 UTF-16 区间 | Kotlin `SoftWrap` 的 `VisualSegment`（`[startUtf16, endUtf16)`） |
  | 行内 UTF-16 | 文档 UTF-8 字节 | `line.startByte` + `Utf8Offsets`（现有） |
  | 段内 x | 段内 UTF-16 | 段布局的 `textIndexForX`（复用 `LaidOutLine` 的中点规则） |
  | UTF-8 字节 | `(line, segment, x)` | 现有字节→行/UTF-16 换算 + `SoftWrap` 段查找 |

- **坐标**：
  - `lineTop(row) = paddingTop + row * lineHeight`；`firstVisibleRow = floor(scrollY / lineHeight)`。
  - 点击：屏幕 y → 视觉行 → `(line, segment)`；`x + scrollX - textOriginX()` → 段内 `textIndexForX`；超出段宽落在段尾，超出内容区落在文档末尾。
  - 光标：UTF-8 字节 → 行内 UTF-16（`Utf8Offsets`）→ 段；落在段边界时**画在下一段的段首**（行尾除外），与常见编辑器一致。
  - 选区：把现有 `EditorSelectionGeometry.rows` 扩展为逐段矩形；两端手柄定位到正确段；段边界处不产生缝隙。高亮不进入行号槽。
  - 上下移动（Q-T34-3）：按视觉行 ±1，保持行内绝对 x；目标段用 `textIndexForX(x - 目标段段首 x)` 求段内 UTF-16，再换算成字节调用 `moveCursor`。目标行不在已加载窗口时调用一次 `viewport(line, 1)` 并布局目标段；目标段比 x 窄时落在段尾。HOME/END 仍按逻辑行（T-0029 的 `line_edge_offset`），Ctrl+Home/End 仍是文档首尾。
  - IME：`getTextBefore/AfterCursor`、`setSelection`、`updateSelection` 的字节/UTF-16 语义不变；组合下划线按段裁剪，逐段绘制；光标 reveal 用视觉行。
  - 行号：只在段 0 绘制逻辑行号，续行留白（Q-T34-5）；槽宽仍按逻辑行十进制位数，与视觉行无关。
  - 横向：软换行开启时 `maxScrollX = 0`、`scrollX = 0`、横向滚动条隐藏（Q-T34-4）；布局不再使用 512 px 分档窗口，直接以文本区宽度为折行宽度。
- **开关**：`EditorViewSettings` 增加 `softWrap: Boolean = false`（Q7）；菜单复选框复用 T-0021 的通道。开启时按第 5 节建索引，以光标视觉行为锚点并保持可见；关闭时 `setWrapColumns(0)`、`scrollX` 归零后按旧规则 clamp、`invalidateAll()`，回到旧路径。

### 8. 失效矩阵

| 触发 | Rust 索引 | Kotlin 布局 | 滚动 |
|---|---|---|---|
| 编辑 / 撤销 / 重做 | 只更新受影响行（±1 行）与块累计 | 版本变化自然 miss，旧条目按 LRU 淘汰 | 只 clamp，不主动跳；输入/移动后按现有规则 reveal 光标 |
| `open` / 文档重置 | 整体重建（与解码同一后台步骤） | `onDocumentOpened()` 现有路径 + `invalidateAll()` | 重置视口 |
| 视图宽度 / 字号 / 字体变化 | 若 `columnsPerRow` 变化，走第 5 节后台重建；否则不动 | `invalidateAll()` | 以顶部视觉行的 `(逻辑行, 段首字节)` 为锚点，clamp，reveal 光标 |
| 行号开关 / 位数变化 | 同上（文本区宽度变化） | `invalidateAll()` | 同上 |
| 软换行开关 | `0 ↔ N`；走第 5 节 | `invalidateAll()` | 开：`scrollX = 0`，以光标视觉行为锚点；关：恢复旧路径并 clamp `scrollX`，reveal 光标 |
| 选区 / 光标移动 | 不动 | 只重算选区几何 | 需要时 reveal |

### 9. 复杂度与内存上界

| 操作 | 上界 |
|---|---|
| 单次编辑（软换行开） | `O(B + n/B + 被编辑文本 + 受影响行文本)`，`B = 512`；**不扫描全文** |
| 单次编辑（软换行关） | 索引 `O(1)`，无 Unicode 扫描 |
| `viewport` | `O(返回行文本)`，与文档总行数无关 |
| `visual_row_of_line` / `line_at_visual_row` | `O(log(n/B) + B)` |
| 全量重建（宽度/字号/开关/打开） | `O(document bytes)`；宽度/字号/开关在 Rust 工作线程、不持锁；`open` 与 `reset` 同锁完成，但仍在后台线程；每次变化一次，不是每帧 |
| 绘制 / 布局新视觉行 | `O(可见视觉行 + 每行从 checkpoint 起最多 64 段)`；与总行数无关 |
| 内存 | 每逻辑行约 8 字节（columns + rows）+ 块开销；长行每 64 段一个 checkpoint。30 万行约 2.5 MB |

已知边界：单行超长（例如 10 MB 压缩成一行的文件）依然需要在该行内做折行；checkpoint 保证“滚到深处”不从头扫描，但编辑该行中段会重算该行剩余部分（`O(行剩余文本)`）。这是列索引方案的固有代价，基准要覆盖“长行密集区”；若 A2 不达标，再评估方案 C 或对单行加行内分块索引，不在本 ADR 内放宽指标。

### 10. 一致性与验收前置

- **共享 fixture**：新增 `core/tests/fixtures/soft-wrap/`，每个用例包含原始文本、`columnsPerRow`、期望的段列边界/视觉行数；Rust 测试与 Kotlin 仪器测试读取同一份文件。覆盖：空行、单字符、恰好等于宽度、CJK、emoji/代理对、ZWJ emoji、combining、tab、连续空白、超长无空白 token（硬断）、8 码点回退上限。
- **Rust**：`wrap` 纯函数单测 + 索引 proptest（随机编辑序列后增量索引 == 整篇重建；`line_at ∘ row_of` 一致；`sum(rows) == total`）。
- **Kotlin JVM**：`SoftWrap` 用假宽度/grapheme 实现测断行、段映射、滚动/命中纯函数。
- **仪器测试**：同一 fixture 下 Kotlin 的段数/段边界与 Rust `visual_rows`/checkpoint 一致；长行 checkpoint 起点正确。
- **真机 spike（批准前置）**：等宽字体下 CJK、emoji、tab 的 `Paint` advance 与列模型一致性；结果记录到 T-0034 交接记录。若差异导致段宽系统性溢出，先调整 `columnsPerRow` 安全余量；若两侧折行仍无法稳定一致，提交方案 C 的新 ADR，不在实现里私改所有权。
- **依赖审批**：`unicode-width`、`unicode-segmentation`（或替代实现）按 `conventions.md` §6 在 T-0034 的 PR 中回答许可证、维护状态、体积、替代方案与 FFI/线程影响，由人类逐项批准。Kotlin 侧只用平台 `android.icu`，不新增依赖。

## 后果

- **正面**：
  - 总高、滚动条、最后一行可达性由 Rust 的 `O(1)` 总行数支撑，viewport 不需要随文档规模扩大。
  - 编辑、撤销、IME 只更新受影响行；默认关闭时不增加任何编辑开销。
  - Kotlin 仍然不持有全文，像素测量留在 `Paint` 侧；旧的无折行路径完整保留。
  - 所有权与 `architecture.md` §3.1/§3.2 一致：Rust 算核心索引，Kotlin 画。
- **负面 / 风险**：
  - 列模型与折行规则在 Rust 与 Kotlin 各有一份实现，Unicode 数据版本可能漂移；靠共享 fixture + 仪器测试 + spike 控制，失败时回退方案 C。
  - 新增两个 Rust 依赖，需 §6 审批；若被拒，需要手写 EAW/grapheme 表或改用方案 C。
  - ZWJ emoji / 肤色修饰符会高估列数、提前折行（M1 已知限制）。
  - 宽度/字号/开关切换触发一次全文重算；虽然不持锁、不在 UI 线程，但大文件下会有可感知的等待（复选框禁用的理由，Q-T34-6）。
  - 行号位数变化会改变文本区宽度，进而触发重算；会话内次数很少，但实现必须按第 5 节合并处理，避免连续触发。
  - `EditorView` 的几何、命中、选区、手柄、滚动、行号全部要换成视觉行；改动面大，V1–V9 必须逐项验收。
  - 长单行编辑中段仍是 `O(行剩余文本)`，基准要单独标注。
- **需要跟进的任务**：
  - T-0034 按本 ADR 实现；实现顺序与验收见任务单。
  - `architecture.md` §3.3 增加一条指向本 ADR 的折行/视觉行说明；`core/crates/rcode-buffer/README.md` 补充 `wrap` 模块的公开语义与单位。
  - 依赖审批（`unicode-width`、`unicode-segmentation`）在 T-0034 的 PR 中完成。
  - 若回退方案 C，新增或修订 ADR 后再实现，不得直接改所有权。
  - `CHANGELOG.md` 记录用户可见行为（软换行开关、默认关闭）。
