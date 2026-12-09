# ADR-0007：Tab 宽度可配置，软/硬 Tab 由全局设置决定

- **状态**：Proposed（待人类批准为 Accepted）
- **日期**：2026-12-09 19:24
- **决策人**：HBcao
- **相关任务**：T-0064（本 ADR 与实现）、T-0048（`tab_width` / `soft_tabs` 键与默认值）、T-0049（设置页 UI 与重启保留验收）；backlog §4.5 T-0064；ADR-0003（被部分取代，原文不修改）、ADR-0005 §3（标签切换与视图状态）、ADR-0008（设置分层：默认 → 全局 → 工作区 → 会话）

## 背景

M2-A2 要求包括 Tab 在内的设置“重启后保留”。T-0048 已经把两个键落到 DataStore：

| 键 | 类型 | 默认 | 范围 |
|---|---|---|---|
| `tab_width` | Int | 4 | 1..8 |
| `soft_tabs` | Boolean | `true` | — |

但当前代码仍把 Tab 宽度与插入文本硬编码为 4 个空格：

- `core/crates/rcode-buffer/src/wrap.rs:25` 的 `TAB_COLUMNS = 4`（视觉索引/折行）；
- `app/editor/SoftWrap.kt:212` 的 Kotlin 列模型镜像；
- `app/editor/EditorLineLayout.kt:144/150` 的 `TAB_SIZE` / `TAB_SPACES`（绘制、`xOffsets`、光标/选区/命中）；
- `app/editor/SyntaxHighlightRuns.kt:85`（span → 显示索引的 tab 展开）；
- `app/ui/MainScreen.kt:768` 与 `app/editor/EditorKeyCommands.kt:125`（底栏与硬件 Tab 的插入语义）。

`tab = 4` 原本是 ADR-0003 §1 的决策（“不是 tab stop，续行不缩进”）。把宽度改成可配置会同时影响 Rust 折行索引、Kotlin 布局与高亮、布局缓存失效、插入语义，以及切换标签时各会话的视觉索引状态，属于架构级变更。

人类负责人已指定：**新增本 ADR，ADR-0003 原文不修改**。因此本 ADR 只取代 ADR-0003 §1 中“`tab` 展开为固定 4 列”这一条，其余列模型、折行规则与索引所有权继续有效。

## 备选方案

1. **方案 A：保持固定 4 列**
   - 优点：零改动，列模型最简单。
   - 缺点：T-0048 的 `tab_width` / `soft_tabs` 成为死键，M2-A2 的 Tab 项无法闭环；用户不能按语言/习惯调整缩进宽度。

2. **方案 B：原地修订 ADR-0003 §1**
   - 优点：列模型规则集中在一份文档，阅读路径短。
   - 缺点：ADR-0003 是早期里程碑的已接受决策；按人类负责人 2026-12-09 的决定，历史 ADR 保持原样，不修改正文与状态。

3. **方案 C：新增 ADR-0007，取代 ADR-0003 §1 的 `tab = 4` 条款**
   - 优点：保留历史记录；可配置 Tab 的语义、FFI 契约、缓存与多标签规则集中在一处；与 ADR-0005 §3 的视图状态规则对齐。
   - 缺点：列模型规则分散在两份 ADR，阅读时必须先看到本 ADR 的取代声明。

4. **方案 D：改成 tab stop（按当前列对齐到下一个制表位）**
   - 优点：部分编辑器的习惯行为。
   - 缺点：会改变折行、命中、`xOffsets`、跨语言一致性与共享 fixture 的含义，工作量与回归面显著变大；M2 没有产品需求。

5. **方案 E：按文件类型/语言设置不同 Tab 宽度**
   - 优点：更贴近 IDE。
   - 缺点：需要 settings 键从全局值改为 per-language，并与 `.editorconfig` 等机制竞争；超出 M2 范围。

**决定采用方案 C。** 方案 A 不满足 M2-A2；方案 B 被人类负责人否决；方案 D/E 超出 M2 范围。

## 决定

### 1. 语义

- `tab_width` 是**全局显示设置**，取值 1..8，默认 4；越界值在存储层与 FFI 入口都夹取。
- `\t` 展开为**固定 `tab_width` 列**，不是 tab stop：同一行第 1 列和第 100 列的 tab 都占相同列数；续行不缩进。
- `soft_tabs` 是全局插入设置，默认 `true`。`true` 时 Tab 键插入 `tab_width` 个空格；`false` 时插入一个 `\t`。
- 两者都是视图/输入设置：不改变文本、`version`、光标、选区、撤销栈或 `dirty`，也不进入草稿/会话快照格式。

### 2. 与 ADR-0003 的关系

- 本 ADR **只取代 ADR-0003 §1 中“`tab` 展开为 4 列”这一条**。ADR-0003 的其余内容继续有效，包括：EAW W/F 计 2 列、组合/格式/控制字符计 0 列、grapheme cluster 为断行原子单位、折行回退规则、Rust 持有视觉行索引、Kotlin 持有像素几何与 `columnsPerRow`。
- 按人类负责人 2026-12-09 的决定，**ADR-0003 文件保持原样**（状态仍为 Accepted，正文不改）。阅读 ADR-0003 §1 时以本 ADR 为准；实现、测试与代码注释引用 tab 宽度时引用本 ADR。
- ADR-0003 §10 的“Rust/Kotlin 共享 fixture”仍是目标；本 ADR 不改变 fixture 语义，只要求 tab 宽度成为 fixture 的输入维度。

### 3. 存储与消费边界

- 键、默认值、夹取与损坏回退由 T-0048 的 `platform/settings` + `SettingsRepository` 提供；本 ADR 不改存储层。
- 键属于**全局层**；`EditorMenu` 的临时修改属于会话层，不得写入 DataStore。优先级与合并规则见 ADR-0008。
- 行为（列模型、布局、高亮、插入、会话同步）由 T-0064 实现。
- 设置页控件、文案与“改值 → 杀进程 → 重开”的手测由 T-0049 完成；M2-A2 的 Tab 项在 T-0049 判定。
- 不新增依赖。

### 4. Rust/Kotlin 列模型契约

- `rcode-buffer` 的 `char_columns` / `display_columns` / `wrap_line` / `wrap_line_metrics` / `VisualIndex` 接受 tab 宽度（默认 4，入口夹取到 1..8）。`VisualIndex` 在重建与增量编辑时都使用当前宽度；checkpoint 与 `visual_row_of_line` / `line_at_visual_row` 语义不变。
- Kotlin 的 `SoftWrap`、`LineLayoutBuilder` / `LaidOutLine`、`SyntaxHighlightRuns` 用同一宽度展开 tab；`displayText`、`xOffsets`、光标 x、命中、选区几何与高亮 run 必须以该宽度为准。
- 两侧默认值与夹取规则只保留一套定义，避免 Rust 4 列、Kotlin 6 列之类的漂移。

### 5. FFI 契约

- 新增 `set_tab_width(tab_width: u32)`，对齐 `set_wrap_columns` 的契约：
  - 输入夹取到 1..8；返回实际安装的宽度与文本 `version`；
  - 软换行开启时在后台重建视觉索引，文本在重建期间变化则 `complete == false`，由调用方空闲时用同一值重试；
  - 软换行关闭时视觉索引不扫描文本，调用只记录宽度并立即成功（O(1)）；
  - 幂等；不改变 `version`、光标、选区、撤销栈或 `dirty`；
  - **不得在 UI 线程调用**。
- `set_wrap_columns` 重建索引时使用 `Doc` 当前保存的 tab 宽度。

### 6. 标签与会话

- 按 ADR-0005 §3：全局视图设置变化只立即应用到活动标签；后台标签在下次激活时应用，并在显示前等待安装完成，避免同时重建多个 10 MB 文档的索引。
- T-0064 必须保证激活路径会把活动会话的 Tab 宽度同步到 Rust 索引（软换行开启时重建）后再呈现几何；新建、恢复与切换标签都走同一路径。现有实现只对活动会话调用 `setWrapColumns`，激活路径存在同类缺口，由 T-0064 一并验证/修复。
- 不按标签保存不同的 Tab 宽度。

### 7. 布局缓存与失效

- 沿用 ADR-0003 §7：tab 宽度变化时整库 `invalidateAll()`，走与字体/字号变化相同的重建路径；缓存键不必新增字段。
- 若实现选择把宽度放进缓存键，必须保证同一 `documentId` / `version` 下不同宽度不串用；**不得**只依赖键而漏掉 Rust 视觉索引的重建。

### 8. 边界

- 不做自动缩进、`Shift+Tab` 反缩进、按语言/文件类型规则、`.editorconfig`、Tab 可视化（箭头/点）或行尾空白显示。
- 默认行为不变：宽度 4、插入空格；不迁移 M1 数据（M1 没有持久化 Tab 设置）。
- 不做 tab stop；若将来产品需要，另立 ADR 并重新评估折行、命中与 fixture。

## 后果

- **正面**：
  - `tab_width` / `soft_tabs` 从死键变成可用行为，M2-A2 的 Tab 项可以闭环；
  - 默认值保持现状，老用户升级后看不到行为变化；
  - 列模型、FFI、缓存与多标签规则集中在本 ADR，且与 ADR-0005 §3 的视图设置模式一致。
- **负面 / 风险**：
  - 列模型规则分散在 ADR-0003 与本 ADR；若读者只看 ADR-0003 §1 会看到过时的“固定 4 列”。本 ADR 标题与 §2 明确取代关系，任务单与代码注释也会指向本 ADR。
  - Rust/Kotlin 两份列模型在非 4 宽下更容易漂移；必须用镜像测试（至少 1..8）锁定，后续共享 fixture 体系落地时补上。
  - 软换行开启时切换宽度是 O(document) 重建；必须保持后台重建 + 空闲重试，避免阻塞输入。
  - 现有“激活标签不安装 wrap 宽度”的缺口若不修，非 4 宽会直接暴露错位；T-0064 的验收包含该路径。
- **需要跟进的任务**：
  - T-0064：实现本 ADR 的列模型、FFI、插入语义、设置消费与多标签同步；补 Rust/Kotlin 测试与 `CHANGELOG.md`。
  - T-0049：设置页 Tab 控件、重启保留手测与 M2-A2 Tab 项判定。
  - 文档：`.agents/architecture.md` 的列模型/FFI 说明在 T-0064 中同步（不是本 ADR 的一部分）。
  - 设置分层与“设置页写全局、Edit 菜单只改会话”的规则见 ADR-0008；T-0064 只消费全局基线，不写入存储。
  - 可选后续：建立 ADR-0003 §10 的共享 fixture 体系；若产品需要 tab stop 或按语言配置，另立 ADR。
