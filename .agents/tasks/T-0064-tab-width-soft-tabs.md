# 任务：Tab 宽度与软/硬 Tab（编辑器列模型）

- **ID**：T-0064
- **里程碑**：M2
- **类型**：feat
- **状态**：Reviewed
- **负责人**：deepseek-v4p1-flash-1017 (max)
- **分支**：`feat/m2-t64-tab-width-soft-tabs`（任务单分支 `docs/m2-t64-tab-width-soft-tabs-task`）
- **依赖**：T-0048（`tab_width` / `soft_tabs` 键、默认值 4 / `true`、范围 1..8 已落地）；**ADR-0007**（新增，取代 ADR-0003 §1 的 `tab = 4` 条款，见 Q-T64-1）；**ADR-0008**（设置分层：默认 → 全局 → 工作区（M3 预留）→ 会话；本任务只消费全局基线）；T-0037 / T-0038（每标签一个 `EditorSession`、标签切换时序）；ADR-0005 §3（视图设置只立即应用活动标签，后台标签激活时安装）；反向被 T-0049 依赖
- **涉及模块**：`core/crates/rcode-buffer`（`wrap`、`VisualIndex`）、`core/crates/rcode-ffi`（`EditorSession` 新方法）、`app/editor`、`app/state`、`app/ui/MainScreen`、`platform/settings`（只读消费，不改存储层）
- **相关 skill**：rust-core、uniffi-bridge、editor-rendering、kotlin-compose-ui、testing-qa

## 背景

M2-A2 的验收清单包含“Tab”项：字号、字体、行号、软换行、Tab、主题都要在重启后保留。T-0048 已经交付存储层，`tab_width`（Int，默认 4，1..8）与 `soft_tabs`（Boolean，默认 `true`）已经能跨进程读写，但**没有任何代码消费它们**：当前 Tab 行为与显示宽度仍硬编码为 4 个空格 / 4 列。

把 `tab=4` 改成可配置会同时影响两侧的列模型（Rust 折行索引 + Kotlin 绘制/命中）、布局缓存失效、插入语义和标签切换后的会话状态，属于架构级变更。ADR-0003 §1 已经把“`tab` 展开为 4 列，不是 tab stop”记为决策。人类负责人已指定**新增 ADR-0007、ADR-0003 原文不修改**（2026-12-09），因此本任务以 ADR-0007 为 tab 宽度的权威依据，批准后再实现。

本任务只交付 **Tab 宽度与软/硬 Tab 的行为与接线**；设置页控件、文案与全量设置接线仍属 T-0049。默认值保持现状（宽 4、插空格），所以不改变老用户看到的行为。

## 现状与约束（2026-12-09 对照 `ed33246` 核对）

### 1. `tab = 4` 的硬编码点（全部需要参数化）

| 位置 | 作用 | 备注 |
|---|---|---|
| `core/crates/rcode-buffer/src/wrap.rs:25` | `TAB_COLUMNS = 4`，被 `char_columns` / `display_columns` / `cluster_columns` / `wrap_line_metrics` 使用 | `VisualIndex::rebuild` 与 `apply_edit` 都调用 `wrap_line_metrics`，所以索引里存了按 4 列算出的 `display_columns` / `rows` / checkpoint |
| `app/editor/SoftWrap.kt:212` | Kotlin 镜像的 `TAB_COLUMNS = 4`，被 `clusters` / `wrap` / `segmentIndexFor` 的私有 `columnsOf` 使用 | 与 Rust 的列模型必须逐列一致（ADR-0003 §1、§10） |
| `app/editor/EditorLineLayout.kt:144/150` | `LaidOutLine.TAB_SIZE = 4`、`TAB_SPACES = "    "`；`displayText`、`xOffsets`、`xForTextIndex`、`textIndexForX`、`displayIndexFor`、`tabAdvances` 都用它 | 光标、选区、命中、滚动宽度都依赖；缓存键是 `(documentId, version, fontConfig, line.index)`，`columnsPerRow` 不进键（ADR-0003 §7：变化时 `invalidateAll()`） |
| `app/editor/SyntaxHighlightRuns.kt:85` | span → 显示索引换算时也按 `LaidOutLine.TAB_SIZE` 展开 tab | backlog 原条目漏列；非 4 宽时高亮会错位，必须一起改 |
| `app/ui/MainScreen.kt:768`、`:332` | 底栏 Tab 按钮插入 `TAB_INSERT_TEXT = "    "` | 与硬件 Tab 必须共用同一个真源 |
| `app/editor/EditorKeyCommands.kt:125`、`:169`、`:187` | `TAB_TEXT = "    "`；硬件 `KEYCODE_TAB` 返回 `InsertText(TAB_TEXT)`；`barItemFor` 用字符串相等点亮底栏 Tab | 改成 `\t` 或非 4 空格后，`:187` 的相等比较会失效 |
| `app/editor/EditorSessionApi.kt` | `EditorLineSlice.displayColumns` 的注释写死 “tab = 4” | 文档需同步 |

`rcode-ffi/src/editor.rs:1703` 的 `set_wrap_columns` 是现成的参考实现：后台重建 `VisualIndex`、返回值 `{ installed_columns_per_row, version, complete }`、不改 `version` / 光标 / 撤销 / `dirty`、失败时调用方空闲重试。`set_tab_width` 应沿用同一套契约。

### 2. 会话与标签的现状（有风险，必须先确认）

- 每个标签一个 `EditorSession`；`EditorSession::new()` 的 `VisualIndex` 是 `VisualIndex::new(0)`（软换行关闭）。
- `MainViewModel.requestWrapColumns()` 只对**当前活动会话**调用 `setWrapColumns`；`bindActiveTabToView()` / `EditorView.rebindSession()` 切标签时不会为新会话安装 wrap 宽度。
- `EditorView.onDocumentOpened()` 会把 `requestedWrapColumns` 重置为 `-1`，但不主动发起重建；`EditorView.applySettings()` 的 `setInstalledWrapColumns(settings.wrapColumns)` 在切换标签时通常因值相同而直接返回。
- 结论：**软换行开启时，切换到一个尚未重建索引的标签，Rust 与 Kotlin 的列模型可能不一致**；默认 `tab=4` 下这个缺口被掩盖。T-0064 必须保证每个活动/新建/恢复的会话在激活时都按当前 tab 宽度重建，否则非 4 宽会把问题放大到可见错位。是否把“顺带修复默认宽度下的同一缺口”算在本任务内，见 Q-T64-4。

### 3. 设置分层与接线的现状

- 人类负责人已确认（2026-12-09，ADR-0008）：设置从低到高为 **默认（代码）→ 全局（DataStore）→ 工作区（M3 预留）→ 会话（内存）**；`EditorMenu` 的修改是**会话临时设置，不持久化**，`MoreMenu → Settings` 设置页才写全局层。M2 不实现工作区层。
- `EditorViewSettings` 目前是会话内状态（`textSizeSp` / `lineNumbers` / `softWrap` / `wrapColumns` / `wrapBuilding`），`MainViewModel` 构造时没有 `SettingsRepository`，`MainActivity` 也没有注入（T-0048 明确“UI 与运行时接线归 T-0049，Tab 行为归 T-0064”）。
- `PersistedSettings` 已经有 `DEFAULT_TAB_WIDTH = 4`、`MIN_TAB_WIDTH = 1`、`MAX_TAB_WIDTH = 8`、`normalizeTabWidth()`；`PersistedSettings.DEFAULT_TEXT_SIZE_SP` 已经复用 `EditorViewSettings` 的常量，Tab 常量建议同样收敛到 `EditorViewSettings`，避免两套边界。
- 当前没有设置页 UI 可改 Tab 宽度（T-0049 才加控件），也没有 Tab 的 `EditorMenu` 项。因此本任务只把**全局层**的 `tab_width` / `soft_tabs` 作为有效值的基线读取到内存，**不写回 DataStore**；真正的“改设置 → 杀进程 → 重开”手测归 T-0049（M2-A2 只验收全局层），本任务的“全局值变化 → 有效值更新”由 JVM 测试 + 假仓库验证。

### 4. 其它约束

- 无新增依赖：本任务只用现有 Rust/Kotlin 依赖。
- 不修改 `AndroidManifest.xml`、权限、签名、`minSdk` / ABI。
- `tab` 是**固定列宽**，不是 tab stop：`tabWidth=6` 时第 1 列和 100 列的 `\t` 都占 6 列，续行不缩进。该宽度**只作用于 `\t` 字符**；空格始终 1 列，与 `tabWidth` 无关。
- **设置不修改已有内容**：`tab_width` 只改变已有 `\t` 的显示宽度（并据此重算折行/几何）；`soft_tabs` 只改变未来 Tab 键插入什么。切换两者都不得把 `\t` 换成空格或反之、不得重新缩进、不得规范化任何行；`soft_tabs=true` 插入的普通空格在之后改 `tab_width` 时仍是原来的空格数，不会合并或重新解释。
- 视图状态：tab 宽度与 `soft_tabs` 不改变文本、`version`、光标、选区、撤销栈或 `dirty`，不产生编辑/撤销组，也不进入草稿/快照格式。

## 范围

### 包含

1. **ADR-0007（新增；ADR-0003 不修改）**
   - 新增 `decisions/0007-configurable-tab-width.md`：把“`tab_width` 只控制已有 `\t` 的显示宽度（默认 4，1..8，固定列宽而非 tab stop）”与“`soft_tabs` 只控制未来 Tab 键插入 `\t` 还是 `tab_width` 个空格”记为决策，并明确**两者都不改写已有 `\t` / 空格、不做缩进转换或重排**；声明**只取代 ADR-0003 §1 的 `tab = 4` 条款**；记录对 ADR-0003 §2（折行）、§5（`set_wrap_columns`）、§7（缓存失效）、§10（一致性用例）的影响。
   - 按人类决定，**不修改 ADR-0003 的正文与状态**；T-0064 的代码注释与测试引用 ADR-0007。
   - ADR-0007 需人类批准为 Accepted 后才能合并实现；实现期间不得私自改 ADR 状态。

2. **Rust 列模型参数化（`rcode-buffer`）**
   - `char_columns` / `display_columns` / `wrap_line` / `wrap_line_metrics`（含 `cluster_columns`）接受 tab 宽度参数；默认 4，合法范围 1..8，越界在入口夹取。只有 `\t` 使用该宽度，空格仍按 1 列计；不得按宽度对连续空格分组或把空格当 tab。
   - `VisualIndex` 保存 tab 宽度（默认 4），新增 `tab_width()` 与 `set_tab_width(width, buffer)`（或等价入口）：变化时按现有分块重建，返回是否安装了新值；`rebuild` / `apply_edit` 都用当前宽度。
   - 软换行关闭（`columns_per_row == 0`）时 `set_tab_width` 只记录值、不扫描文本（O(1)），因为索引此时不产出列数；软换行开启时才重建。
   - 保持 `visual_row_of_line` / `line_at_visual_row` / checkpoint 语义不变；宽度变化后 `sum(rows) == total`、`line_at ∘ row_of` 等既有性质仍成立。

3. **FFI（`rcode-ffi`）**
   - 新增 `set_tab_width(tab_width: u32)`，契约照 `set_wrap_columns`：后台重建、返回 `{ installed_tab_width, version, complete }`（可复用 `WrapUpdateResult` 或新增同类 Record，按 Q-T64-5）、0/超大值夹取到 1..8、幂等、文本在重建期间变化时 `complete == false` 由调用方空闲重试。
   - 不改现有编辑接口；`set_wrap_columns` 重建时必须使用 `Doc` 当前的 tab 宽度。
   - 视图状态：不改变 `version`、光标、选区、撤销栈、`dirty`；补 FFI 层单测覆盖夹取、幂等、版本漂移与软换行关闭时的 O(1) 路径。
   - 更新 `scripts/build-core.sh` 生成的 Kotlin 绑定，不手写绑定。

4. **Kotlin 布局与高亮**
   - `SoftWrap`：`columnsOf` / `clusterOf` / `clusters` / `wrap` / `segmentIndexFor` 接受 tab 宽度（默认 4，方便既有测试）；`EditorView` 的三个调用点传入当前值。
   - `LineLayoutBuilder` / `LaidOutLine`：tab 宽度成为每次布局的输入（建议 `layout(..., tabWidth)`，`LaidOutLine` 保存该值）；`displayText`、`xOffsets`、`xForTextIndex`、`textIndexForX`、`tabAdvances` 都用它。`TAB_SIZE` / `TAB_SPACES` 不再作为全局常量使用。
   - `SyntaxHighlightRuns.runsForRow` 增加 tab 宽度参数（或从 `LaidOutLine` 取），span 边界与 `displayText` 索引在非 4 宽下仍对齐。
   - 布局缓存：tab 宽度变化时走与字体/字号相同的 `invalidateAll()` 重建路径（ADR-0003 §7）；失效的只是显示几何，不修改文本。纯空格行的几何不因 `tab_width` 改变；缓存键无需新增字段，但若实现选择把宽度放进键，必须保证同一 `documentId` / `version` 下不同宽度不串用。
   - `EditorLineSlice.displayColumns` 的注释与 `viewport` 语义同步更新；软换行关闭时仍为 0。

5. **插入语义（软/硬 Tab）**
   - **只影响新输入**：`soft_tabs == true`：插入 `tab_width` 个空格；`soft_tabs == false`：插入 `\t`。切换设置不转换、不删除、不重排已有 `\t` / 空格，文档字节在设置变化前后完全一致。
   - **插入时空格数取当时的 `tab_width`**：插入后的空格就是普通空格；之后修改 `tab_width`（例如 4 → 8）不会把这些空格合并、删除或按新宽度重新分组，也不会把它们变成 `\t`。
   - 单一真源：底栏 Tab（`MainScreen`）、硬件 `KEYCODE_TAB`（`EditorKeyCommands`/`EditorView`）与底栏高亮映射（`barItemFor`）由同一个策略/函数给出插入文本，不再用两处字符串常量做相等判断。建议新增不依赖 Android 的纯函数（例如 `TabPolicy.text(softTabs, tabWidth)`）并让 `EditorKeyCommands` 用专门的 Tab 命令或显式传入当前插入文本，避免 `\t`/空格比较失配。
   - 有选区时替换选区、撤销分组行为保持现状；`Shift+Tab` 仍交给平台（不做反缩进）。

6. **设置消费与接线（仅这两个键，只读全局层）**
   - `EditorViewSettings` 增加 `tabWidth: Int = 4`（1..8 夹取）与 `softTabs: Boolean = true`，并提供不可变 `withTabWidth` / `withSoftTabs`；常量与夹取规则复用 `PersistedSettings`（或把常量上移到 `EditorViewSettings` 后由 `PersistedSettings` 引用，二选一但只保留一套）。
   - `MainViewModel` 注入 `SettingsRepository?`（默认 `null` 关闭读取，保持既有 JVM 测试不被迫构造），只收集 `tabWidth` / `softTabs` 两个键作为**全局基线**写入有效设置；`MainActivity` 传入 `DataStoreSettingsRepository(SettingsDataStore.get(...))`。
   - **只读**：T-0064 不调用 `SettingsRepository` 的任何 setter；`EditorMenu` 的修改（本任务不新增 Tab 控件）若将来存在，只更新内存、不写 DataStore。会话覆盖的通用合并入口由 T-0049 按 ADR-0008 实现，本任务只需保证基线可以后续被覆盖，不把基线值当作持久化命令。
   - **给 T-0049 的接口约定**：`requestTabWidth(...)` 是唯一会安装宽度的入口。T-0049 的会话覆盖修改 `EditorViewSettings.tabWidth` 后必须调用它，否则新值只改变 Tab 键插入的空格数，不会重建 Rust 视觉索引（已写在 `MainViewModel.requestTabWidth` 的 KDoc 里）。
   - `EditorView.applySettings` 应用这两个值：更新布局宽度、在软换行开启时请求 Rust 重建，并更新硬件 Tab 的插入文本。
   - **不新增设置页控件、不加字符串资源、不改 `EditorMenu` 其它项**；T-0049 负责设置页（写全局）与会话覆盖（只写内存），不重复实现本任务的 Tab 行为。

7. **多标签一致性（按 Q-T64-4 的裁决执行）**
   - 新建/恢复/切换到某标签时，如果该会话的 `VisualIndex.installed_tab_width`（或等价状态）与当前设置不同，激活路径必须在后台按当前宽度重建；软换行关闭时只同步记录值。
   - 切标签期间不阻塞 UI；重建失败/`complete == false` 时沿用现有“空闲重试”语义，不得显示错位几何作为最终状态。

8. **测试与文档**
   - 按下一节新增/更新 Rust、Kotlin JVM、仪器编译测试与文档；更新 `architecture.md` §3.3（列模型）、§3.2（FFI 清单，如有）、§3.6（设置分层）、`platform/settings/README.md` 的行为说明、`CHANGELOG.md`、`backlog.md` 链接。

### 不包含

- 设置页 UI、设置项文案/滑杆/开关、`strings.xml`、`EditorMenu` 新入口（T-0049）。
- 主题应用（T-0050）。
- 自动缩进、`Enter` 后复制上一行缩进、`Shift+Tab` 反缩进、按语言/文件类型的 Tab 规则、`.editorconfig`。
- 任何缩进转换/规范化：`\t` ↔ 空格互转、全局 reindent、保存时转换、按新 `tab_width` 重排已有空格；`soft_tabs` 只影响新按键输入，`tab_width` 只影响已有 `\t` 的显示。
- Tab 可视化（箭头/点/下划线）、行尾空白显示。
- 修改默认行为：默认仍是 `tab_width=4`、`soft_tabs=true`，不迁移任何已有设置（M1 没有持久化 Tab 设置）。
- 改变 ADR-0003 §2 的断行规则、§1 的 EAW/组合字符规则；共享 fixture 体系（ADR-0003 §10 目前尚未实现）不在本任务补齐，只加本任务需要的对照用例。
- Macrobenchmark / 10 MB 基准（T-0025 欠账）。
- 逐标签保存不同的 tab 宽度（全局设置；如果将来需要按文件类型区分，另行立项）。

## 测试方案

- **Rust 单元/属性测试（`cargo test`）**
  - `wrap`：`display_columns` / `wrap_line` / `wrap_line_metrics` 在 tab 宽度 1..8 下的列数、段边界与 checkpoint；混合 CJK + tab + emoji 的行；宽度夹取（0 → 1、9/`u32::MAX` → 8）。
  - `VisualIndex`：宽度 1..8 的 `display_columns` / `rows` / `visual_row_of_line` / `line_at_visual_row`；编辑、undo、重做后仍与整篇重建一致；`set_tab_width` 幂等、软换行关闭时不扫描文本（用可观察的调用/计时或既有测试手段）、`columns_per_row` 与 tab 宽度组合重建正确。
  - `rcode-ffi`：`set_tab_width` 返回值、夹取、版本漂移重试、不改 `version` / 光标 / 选区 / 撤销 / `dirty`；`set_wrap_columns` 使用最新 tab 宽度。
- **Kotlin JVM（`./gradlew :app:testDebugUnitTest`）**
  - `SoftWrap`：宽度 1..8 的段边界/visual rows，与 Rust 用同一组期望值（见下）。
  - `LaidOutLine` / `LineLayoutBuilder`：`displayText`、`xOffsets`、`xForTextIndex`、`textIndexForX`、选中/命中在非 4 宽下正确；`tabAdvances` 按宽度重算。
  - `SyntaxHighlightRuns`：跨 tab、tab 前后、CJK + tab 的 span → run 边界在 1..8 宽下与 `displayText` 对齐。
  - 布局缓存：tab 宽度变化经 `invalidateAll` 后不返回旧宽度的 `LaidOutLine`（或键包含宽度时不串用）。
  - `EditorKeyCommands`：`soft_tabs=true` 插入 `tabWidth` 个空格、`false` 插入 `\t`；底栏高亮映射对两种文本都点亮 Tab；`Shift+Tab` 仍不被消费；有选区时替换行为不变。
  - **不改写已有内容**：对同时含 `\t` 与空格串的文档，切换 `soft_tabs` 与全部 1..8 的 `tab_width` 后，`encode()` 字节完全一致、`version` / 光标 / 选区 / 撤销栈 / `dirty` 不变、没有新增撤销组；`soft_tabs=true` 在宽度 2 下插入的 2 个空格，改为宽度 8 后仍是 2 列（不合并、不重新解释），而同一文档中已有的 `\t` 改为 8 列。
  - `SoftWrap` / `LaidOutLine`：纯空格行的列数、段边界与几何在所有 `tab_width` 下保持不变；只有含 `\t` 的行按新宽度变化。
  - `MainViewModel`：假的 `SettingsRepository` 发 `tabWidth` / `softTabs` 后更新 `editorViewSettings`，并调用当前会话的 `setTabWidth`（假 `EditorSession` 记录调用）；切标签/新标签的激活路径按当前宽度同步。
  - 既有 458 个 JVM 用例不回归。
- **跨语言对照**
  - ADR-0003 §10 的共享 fixture 目前不存在（`core/tests/fixtures/soft-wrap/` 缺失）。本任务至少用一份**同一组输入/期望值**的镜像测试锁定 1..8 宽度的 Rust/Kotlin 列数；若实现成本可接受，新增 `core/tests/fixtures/tab-widths/`（纯文本 + 期望列/段边界，Rust 与 Kotlin 仪器测试读取），并在 ADR-0007 中记录该文件格式。不得只测一侧。
- **仪器测试**
  - 更新受影响的 `:app:compileDebugAndroidTestKotlin` 编译用例（布局/高亮/键位）。无设备（Q32），`connectedDebugAndroidTest` 记阻塞；有设备时补“非 4 宽下光标/选区/命中/软换行”一条端到端用例。
- **性能**
  - 软换行开启时切换 tab 宽度会触发 O(document) 重建，必须在后台线程（复用 `set_wrap_columns` 路径），不得阻塞输入/首帧；记录一次 10 MB 文档重建耗时到交接记录（无 T-0025 基线，只作观测值）。软换行关闭时必须 O(1)。
- **手动验证**
  - 没有设置页控件，本任务不做 UI 手测；真正的“改值 → 杀进程 → 重开”与 M2-A2 Tab 项归 T-0049（无设备时同样只记阻塞）。

涉及文件（预估）：
`core/crates/rcode-buffer/src/wrap.rs`、`core/crates/rcode-buffer/src/visual.rs`、`core/crates/rcode-buffer/tests/prop_visual.rs`、
`core/crates/rcode-ffi/src/editor.rs`、
`app/src/main/kotlin/com/hbcao/rcode/editor/{SoftWrap.kt, EditorLineLayout.kt, SyntaxHighlightRuns.kt, EditorView.kt, EditorKeyCommands.kt}`、
`app/src/main/kotlin/com/hbcao/rcode/state/{EditorViewSettings.kt, MainViewModel.kt}`、
`app/src/main/kotlin/com/hbcao/rcode/ui/MainScreen.kt`、`app/src/main/kotlin/com/hbcao/rcode/MainActivity.kt`、
`app/src/main/kotlin/com/hbcao/rcode/editor/EditorSessionApi.kt`、`app/src/main/kotlin/com/hbcao/rcode/bridge/UniffiEditorSession.kt`、
`app/src/test/kotlin/...`、`app/src/androidTest/kotlin/...`、
`.agents/decisions/0007-configurable-tab-width.md`（ADR-0003 不修改）、`.agents/decisions/0008-settings-layering.md`、`.agents/architecture.md`、`CHANGELOG.md`、`.agents/tasks/backlog.md`、本任务单。

## 待确认/已确认

- [x] **Q-T64-0 依赖与键**：T-0048 已交付 `tab_width`（默认 4，1..8）与 `soft_tabs`（默认 `true`）的存储、夹取与测试；本任务只消费，不改存储层。
- [x] **Q-T64-1 ADR 形式（人类已裁决，2026-12-09）**：**新增 `ADR-0007`「Tab 显示宽度可配置，软/硬 Tab 只影响新输入」**，只取代 ADR-0003 §1 中“`tab` 展开为 4 列”这一条；**ADR-0003 原文不修改**（保持历史记录，状态仍为 Accepted）。任务单最初提议的“修订 ADR-0003 §1”已被否决。ADR-0007 当前状态 Proposed，需批准为 Accepted。
- [x] **Q-T64-2 Tab 语义（已写入 ADR-0007，待随 ADR 批准）**：`tab_width` 只作用于**已有 `\t` 的显示宽度**（固定列宽，不是 tab stop，续行不缩进；空格始终 1 列），`soft_tabs` 只作用于**未来 Tab 键的插入内容**；两者都**不改写已有 `\t` / 空格、不做缩进转换或重排**。备选 tab stop 被否决。
- [x] **Q-T64-3 接线归属与分层（与 T-0049 的边界；ADR-0008）**
  - T-0064 只把 **全局层**的 `tab_width` / `soft_tabs` 作为基线读入 `EditorViewSettings`（`MainViewModel` 可选注入仓库，默认 `null`），不做设置页、不调用任何 setter；T-0049 实现“设置页写全局、`EditorMenu` 写会话（内存）不持久化”的通用合并与控件。
  - 会话覆盖在 T-0064 中不新增 Tab 控件，但实现时不得把有效值或会话修改写回 DataStore；合并入口应能按 ADR-0008 在后续插入会话层。M2-A2 的完整手测仍在 T-0049，且只验收全局层。
- [x] **Q-T64-4 多标签视觉索引缺口**
  - **约束（已确认）**：ADR-0005 §3 已规定“软换行设置变化只立即应用到活动标签，后台标签在下次激活时应用并等待 `setWrapColumns` 安装完成”；tab 宽度是同一类全局视图设置，必须按同一规则处理。
  - 本任务按 ADR-0005 §3 实现“激活标签时安装 tab 宽度（软换行开启时后台重建）”，并顺带验证/修复现有 wrap 设置未在激活路径安装的同类缺口（同一条路径，默认宽度 4 也可验证）。
- [x] **Q-T64-5 FFI 返回类型**
  - 新增 `TabUpdateResult { installed_tab_width, version, complete }`，字段语义与 `WrapUpdateResult` 对齐，但命名明确，避免调用方把“列数”和“tab 宽度”混淆。
- [x] **Q-T64-6 `soft_tabs` 默认值**
  - 保持 `true`（当前行为就是插入 4 个空格），M2 不改默认。
- [x] **Q-T64-7 共享 fixture**
  - [x] 推荐：先加一组 1..8 宽度的镜像测试（Rust 单测 + Kotlin JVM），成本低；若实现时能顺手建立 `core/tests/fixtures/tab-widths/`，则按 ADR 修订记录格式并在两侧读取。
  - [ ] 备选：必须落地共享 fixture 才能算完成。会扩大本任务范围（ADR-0003 §10 的完整 fixture 体系尚未实现）。

## 验收标准

- [x] **V1 单一真源**：Tab 宽度的默认值（4）、范围（1..8）与夹取规则在 Rust（`wrap::DEFAULT_TAB_WIDTH` / `clamp_tab_width`）、Kotlin `EditorViewSettings`（`PersistedSettings` 只做别名）、`TabPolicy` 中只有一套；`rg 'TAB_COLUMNS|TAB_SIZE|TAB_SPACES|TAB_TEXT|TAB_INSERT_TEXT'` 在非文档/非测试代码中已无命中。
- [x] **V2 Rust 列模型**：`wrap` / `VisualIndex` 覆盖 1..8、夹取、混合 CJK/emoji/tab、编辑/undo 后增量与整篇重建一致；`TabWidthParityTest` 与 Rust 的 parity 用例使用同一组输入和期望段边界。
- [x] **V3 FFI 契约**：`set_tab_width` 返回 `TabUpdateResult`、夹取、幂等、软换行关闭 O(1)、不改 `version`/光标/选区/撤销；`set_wrap_columns` 使用当前 tab 宽度。
- [x] **V4 Kotlin 几何**：非 4 宽的 `displayText`、`xOffsets`、`textIndexForX`、命中、高亮 run 与布局缓存均有 JVM 用例；缓存键含宽度并同时走 `invalidateAll`。
- [x] **V5 插入语义**：`TabPolicy` 单一真源；`EditorKeyCommand.Tab` 覆盖硬件 Tab 与底栏 Tab，底栏高亮不再比较插入文本；有选区/撤销分组/`Shift+Tab` 行为不变；JVM 用例验证切换 1..8 与 `soft_tabs` 后文本、版本、撤销状态不变。
- [x] **V6 多标签一致**：`DocumentSession` 记录每标签已安装的 `tabWidth` / `wrapColumns`；激活、新建、恢复路径在后台按当前值重建（软换行关闭只同步记录），编辑器只使用已安装值绘制；JVM 测试覆盖后台标签激活时的重建。
- [x] **V7 设置消费与分层**：`MainViewModel` 可选注入仓库，只读 `tab_width` / `soft_tabs`；假仓库测试断言零写入、未注入时默认值不变、软 Tab 变更不触发 Rust 重建。
- [x] **V8 文档**：ADR-0007/0008 已 Accepted；ADR-0003 未修改；`architecture.md`、`platform/settings/README.md`、`CHANGELOG.md`、`backlog.md` 已更新。
- [x] **V9 DoD**：命令与结果见交接记录；`git diff --stat` 与涉及文件一致；无设备时 `connectedDebugAndroidTest` 按 Q32 记阻塞。

## 计划

1. Rust 列模型：`wrap.rs` 增加 `DEFAULT_TAB_WIDTH` / 夹取，`char_columns` / `wrap_line` / `wrap_line_metrics` 接受宽度；`VisualIndex` 保存宽度并提供 `set_tab_width`（软换行关闭时 O(1)），补 1..8 与属性测试。
2. FFI：新增 `set_tab_width` + `TabUpdateResult`，`set_wrap_columns` 使用当前宽度；补夹取、幂等、版本漂移与视图状态不变量测试。
3. Kotlin 布局与高亮：`SoftWrap` / `LaidOutLine` / `LineLayoutBuilder` / `SyntaxHighlightRuns` 接受宽度，缓存失效与几何跟随；补 JVM 测试。
4. 插入语义：`EditorKeyCommand.Tab` + `TabPolicy`，底栏/硬件 Tab/高亮共用；补键位测试。
5. 接线：`EditorViewSettings` 增加 `tabWidth` / `softTabs`（含已安装宽度），`MainViewModel` 只读注入 `SettingsRepository` 并同步活动会话，激活标签时安装；`MainActivity` 注入 DataStore 实现。
6. 文档与 DoD：更新架构、settings README、CHANGELOG、backlog、交接记录，运行 V9 全部检查。

## 阻塞

- **ADR-0007 / ADR-0008**：已分别批准为 Accepted（2026-12-09），不再阻塞。
- **设置分层口径**：M2-A2 只验收全局层（`MoreMenu → Settings`）；`EditorMenu` 的会话临时值重启后消失是预期行为。T-0064 只读全局基线、不写回存储；控件与会话合并仍属 T-0049。
- **无设备（Q32）**：仪器测试只要求编译通过；非 4 宽的端到端视觉验证与“杀进程重启”手测记阻塞，M2-A2 Tab 项在 T-0049 判定。
- **多标签缺口（Q-T64-4）**：已按 ADR-0005 §3 修复；后台标签在激活路径安装当前宽度，软换行开启时后台重建，编辑器只画已安装宽度。

## 交接记录

- 日期：2026-12-09 19:15（起草）
- 分支：`docs/m2-t64-tab-width-soft-tabs-task`（本任务单 + `backlog.md` 链接）
- 已完成：
  - 核对 `wrap.rs`（`TAB_COLUMNS` / `display_columns` / `wrap_line_metrics`）、`VisualIndex`（`set_columns_per_row` / `rebuild` / `apply_edit`）、`rcode-ffi` 的 `set_wrap_columns` 契约；
  - 核对 Kotlin `SoftWrap`、`LaidOutLine` / `LineLayoutBuilder`、`SyntaxHighlightRuns`、`EditorView.applySettings` / `onDocumentOpened` / `rebindSession`、`MainViewModel.requestWrapColumns`、`MainScreen` 底栏 Tab、`EditorKeyCommands`；
  - 核对 T-0048 的键/默认值/夹取（`PersistedSettings`、`platform/settings/README.md`）与 T-0037/T-0038 的标签时序；
  - 发现并记录 backlog 未列出的硬编码点 `SyntaxHighlightRuns.kt:85`，以及“切标签不重建软换行索引”的潜在缺口（待 Q-T64-4 裁决；ADR-0005 §3 已规定激活时安装）。
- 未完成：未领取；未改任何代码、未运行构建；ADR-0003 与 `CHANGELOG.md` 未改（ADR-0007 见下条）。
- 测试结果：未运行（只有文档改动）。
- 下一步建议：
  1. 批准后由实现 agent 领取，建 `feat/m2-t64-tab-width-soft-tabs`；
  2. 先写 Rust/Kotlin 的 1..8 宽度失败测试，再实现参数化与 FFI，最后接仓库与多标签重建，按 V1–V9 自检。

### 2026-12-09 实现交接

- 分支：`feat/m2-t64-tab-width-soft-tabs`
- 最后提交：`9462c6b`（实现与测试；本任务单/backlog 在随后一次文档提交中更新）
- 已完成：
  - **Rust**：`wrap` 的 `char_columns` / `display_columns` / `wrap_line` / `wrap_line_metrics` 接受 1..8 的 `tab_width`（默认 4，入口夹取）；`VisualIndex` 保存宽度并提供 `set_tab_width`（软换行关闭 O(1)，开启时重建）；`lib.rs` 导出默认/边界常量与 `clamp_tab_width`。
  - **FFI**：新增 `set_tab_width` / `TabUpdateResult`；软换行开启时在锁外重建、用 `version` + `visual_generation` 防止并发安装旧索引，软换行关闭只记录；`set_wrap_columns` 使用当前宽度。
  - **Kotlin 几何**：`SoftWrap` / `IcuWrapMeasurer`、`LaidOutLine` / `LineLayoutBuilder`、`SyntaxHighlightRuns`、`EditorLineLayoutCache` 全部按宽度参数化；缓存键含宽度并仍走 `invalidateAll`。
  - **插入**：新增 `TabPolicy` 与 `EditorKeyCommand.Tab`；底栏 `insertTabBarAction()`、硬件 Tab、底栏高亮共用；`Shift+Tab` 仍交平台。
  - **接线**：`EditorViewSettings` 增加 `tabWidth` / `softTabs` / `installedTabWidth`；`DocumentSession` 记录每标签已安装的宽度与 wrap 列数；`MainViewModel` 只读收集全局 `tab_width` / `soft_tabs`，在激活/新建/恢复路径后台安装，编辑器只按已安装值绘制（新增 `EditorViewport.applyInstalledVisualState`）；`MainActivity` 注入 `DataStoreSettingsRepository`。
  - **测试**：Rust 1..8、混合 CJK/emoji/tab、parity、夹取、幂等、增量与整篇重建一致；Kotlin SoftWrap/布局/命中/高亮/缓存/键位/设置；`MainViewModelTabSettingsTest` 覆盖假仓库、激活后台标签、零写入和“不改写已有文本”。
  - **文档**：`architecture.md`、`platform/settings/README.md`、`CHANGELOG.md`、`backlog.md` 已更新；ADR-0007/0008 已 Accepted，ADR-0003 未修改。
- 测试结果（实际运行）：
  - `cd core && cargo fmt --all -- --check`：通过。
  - `cargo clippy --workspace --all-targets -- -D warnings`：通过。
  - `cargo test --workspace`：全部通过；`rcode-ffi` 92 passed、1 ignored（10 MB 手工观测用例）。
  - `./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`：通过；JVM 479 tests、0 failures。
  - `connectedDebugAndroidTest`：未运行（无设备，Q32）。新增的 `SoftWrapInstrumentedTest.nonDefaultTabWidthKeepsRowsAndHitTestingInSync` 只做到编译通过。
- 性能观测：`observe_ten_megabyte_tab_width_rebuild`（ignored，手工运行）在 debug 构建下对 10,350,000 bytes、80 columns 的文档执行 `set_tab_width(4→8)`，耗时 **17,982 ms**；重建在后台线程，软换行关闭路径为 O(1)。该值仅作观测，无 T-0025 基线。
- 遗留/风险：隐藏的多标签仪器端到端视觉验证仍需设备；无设置页控件，真正的“改值 → 杀进程 → 重开”手测仍归 T-0049。
- 下一步建议：审查 `9462c6b`；合并后把本任务标记 Done，并由 T-0049 接 Tab 控件与 M2-A2 验收。

### 2026-12-09 审查修复

- 分支：`feat/m2-t64-tab-width-soft-tabs`（在 `9462c6b` 之上追加提交，未改写原提交：`310d83f` 测试、`feb9b1f` 清理、本提交文档）
- 修复内容（按审查意见）：
  - **P1 生成代际守卫缺测试**：把安装判定抽成纯函数 `rcode_ffi::editor::visual_install_is_current(version, current_version, generation, current_generation)`，`set_tab_width` / `set_wrap_columns` 共用；新增单测 `a_rebuild_is_discarded_when_the_text_or_a_visual_install_moves_on`（版本漂移 / 代际漂移 / 两者）与并发用例 `a_tab_width_rebuild_loses_to_typing_and_reports_incomplete`（写线程在文末成对插入/删除，版本持续变化且文档大小不变 → 3 次尝试全部丢弃 → `complete == false`、`installed_tab_width` 仍是旧值、旧几何不变；空闲重试成功）。代际分支由判定函数单测覆盖，未声称覆盖真实并发生成代际竞争。
  - **P1 Kotlin 重试路径**：`FakeEditorSession` 增加 `failNextTabWidth`；`MainViewModelTabSettingsTest.an incomplete tab install keeps the old width and retries when idle` 用虚拟时间验证“失败不安装 → 空闲重试后安装 6”。
  - **P2 文档**：`.agents/architecture.md` 与 `skills/editor-rendering/SKILL.md` 的布局缓存键补上 `tabWidth`；`backlog.md` 的提交 SHA 改为 `9462c6b`。
  - **P3 清理**：删除未使用的 `LaidOutLine.EMPTY`；`DocumentSession.installedTabWidth` / `installedWrapColumns` 补“仅主线程读写”说明；`FakeEditorSession.viewport` 的 `displayColumns` 按 tab 宽度计算（与 `visualRows` 一致）。
- 测试结果（实际运行）：
  - `cd core && cargo fmt --all -- --check`：通过。
  - `cargo clippy --offline --workspace --all-targets -- -D warnings`：通过。
  - `cargo test --offline --workspace`：全部通过；`rcode-ffi` 94 passed、1 ignored（新增 2 条）。
  - `./gradlew --offline :app:ktlintCheck :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`：通过；JVM **480** tests、0 failures（新增 1 条）。
  - `connectedDebugAndroidTest`：仍未运行（无设备，Q32）。
- 遗留：真实并发生成代际竞争只能靠判定函数单测 + 版本漂移用例间接覆盖；如需直接覆盖，需要 `#[cfg(test)]` 的安装暂停钩子（本次未加，避免生产代码带测试缝）。
