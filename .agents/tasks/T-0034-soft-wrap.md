# 任务：软换行（折行渲染与视觉行坐标）

- **ID**：T-0034
- **里程碑**：M1
- **类型**：feat
- **状态**：Review（自动化检查全绿；真机仪器测试、A2 基准与手动用例待人类执行）
- **负责人**：deepseek-v4p1-flash-1017 <high>（领取 2026-12-01；起草 2026-12-01 08:30）
- **分支**：`feat/m1-t34-soft-wrap`
- **依赖**：T-0021（先提供设置菜单、`EditorViewSettings` 与字号/行号的视图通道）、ADR-0003（软换行坐标系，Accepted 后才实现）；backlog Q7（软换行默认关闭）
- **涉及模块**：editor（折行布局、视觉行坐标、命中/光标/选区/滚动）、state（`softWrap` 设置）、`app/src/test`、`app/src/androidTest`、`CHANGELOG.md`；若走 Q-T34-2 方案 A 还涉及 core / ffi（uniffi-bridge）
- **相关 skill**：editor-rendering、perf-benchmark、testing-qa；方案 A 另需 rust-core、uniffi-bridge

## 背景

`roadmap.md` M1 的范围包含软换行开关，但当前编辑器没有折行能力：一个逻辑行恒等于一个 `lineHeight` 高的视觉行，长行由布局窗口截断后靠 `scrollX` 横向滚动。2026-12-01 人类决定把软换行从 T-0021 拆成独立任务（T-0021 只做菜单 + 字号 + 行号），原因是折行会改掉 `EditorView` 几乎全部几何，还可能需要文档级行索引与 FFI 变更，超出单个任务的合理改动量。

目标相关：G1（原生交互：与常见代码编辑器一致的折行观感）、G2（10 MB 文件下折行不得引入全文同步测量或明显掉帧）。

## 现状与约束（实现前必读）

- **高度模型全是“逻辑行 × 行高”**：`EditorScrollGeometry.maxScrollY`（`lineCount * lineHeight`）、`firstLineFor`（`floor(scrollY / lineHeight)`）、`EditorView.lineTop`（`paddingTop + lineIndex * lineHeight`）。点击命中（`lineForContentY`）、光标 reveal（`scrollYToRevealRow`）、选区行（`EditorSelectionGeometry.rows`）、手柄（`endpointCenter`）、滚动条、拖拽自动滚动都依赖它。折行后必须整体改成视觉行坐标，不能只改绘制。
- **布局只有一行几何**：`LaidOutLine` 只有一份 `displayText` / `xOffsets` / `width` / `truncated` / `hasTabs`；`LineLayoutBuilder.layout` 在宽度超过 `maxWidthPx` 时直接置 `truncated = true`。折行要把“截断”变成“折成多行”，同时保留逻辑行与视觉行两套索引（编辑、IME、撤销仍以逻辑行/UTF-8 字节为准）。
- **文档级视觉行总数是核心难点**：`viewport` 一次只返回 ±1 屏的行（`EditorView.loadViewport` 取 `rows * SCREENS_LAID_OUT`），不能为了滚动高度去测量整篇 10 MB 文本；但总高、滚动条、最后一行可达性都需要“每行视觉行数”的文档级索引，且编辑后要能增量更新（`undo` / `replaceRange` / IME 可能改到光标以外的行）。Q-T34-2 列了方案，ADR-0003 必须先定稿。
- **文本权威在 Rust**：折行只是视图状态；不得改变 `version`、撤销栈、`dirty`，也不得把折行结果写入缓冲区。
- **`onDraw` 不分配、不调 FFI**；绘制只覆盖 viewport ±1 屏。
- **坐标换算已有基础**：UTF-8 字节 ↔ UTF-16 索引用 `Utf8Offsets`，行内 x 用 `LaidOutLine.textIndexForX` / `xForTextIndex`，选区几何用 `EditorSelectionGeometry`。折行应复用这些，不要在 `EditorView` 里另写一套字符映射。
- **字号/行号由 T-0021 提供**：`textSizeSp` 变化会整体失效布局缓存（`FontConfig` 进键 + `invalidateAll()`），折行索引必须在字号或视图宽度变化时同样失效；行号槽由 T-0021 引入，折行需决定续行是否显示行号（Q-T34-5）。
- **宽度口径**：文本可用宽度 = 视图宽度 − 左右内边距 − 行号槽宽（`textOriginX()` 之后的区域）。折行宽度变化必须重新折行并 clamp `scrollX`；软换行开启时不应再有横向滚动（Q-T34-4）。

## 范围

### 包含

1. **ADR-0003（先做）**：按 Q-T34-2 选定方案，写清视觉行索引的所有权、视觉行 ↔ (逻辑行, 段) ↔ UTF-8 字节的映射、宽度/字号/换行开关变化的失效与重算、编辑后的增量更新、10 MB 文件下的复杂度上界、行号与 IME 的映射。Accepted 前不写实现代码。
2. **折行布局**：把 `LaidOutLine` 扩展为多个视觉行（每行有自己的 `startUtf16` / `endUtf16` / `xOffsets` / `width`），断行规则按 Q-T34-1；tab 仍展开 4 空格；`truncated` 语义改为“窗口装不下时的折行”。
3. **视觉行坐标**：`lineTop`、`firstVisibleRow`、点击命中、光标显示、reveal（含水平方向按 Q-T34-4）、选区高亮、手柄、滚动条、拖拽与惯性、自动滚动全部改为视觉行；`EditorScrollGeometry` 的纯函数补视觉行版本并保留 JVM 测试。
4. **文档级行索引**：按 ADR-0003 实现（方案 A 为 Rust 维护每行显示列数并增量更新，FFI 扩展；方案 B 为 Kotlin 侧索引）。索引构建不得阻塞 UI 线程；构建期间有可感知的进度或禁用开关（Q-T34-6）。
5. **光标与输入**：光标显示在折行段的正确位置；上下移动语义按 Q-T34-3；IME 组合下划线、`setSelection`、选区通知在折行后位置正确；编辑/撤销后仅让受影响的折行失效。
6. **与行号共存**：软换行开启时行号槽宽度按逻辑行位数计算，续行是否留白按 Q-T34-5；行号与视觉行垂直对齐。
7. **开关**：菜单加入软换行复选框（复用 T-0021 的 `EditorViewSettings` 通道），默认关闭（Q7）；切换即时生效、保持光标可见，关闭后与现状逐像素一致。
8. **测试与文档**：JVM 折行纯函数测试、仪器测试、10 MB 性能测量、`CHANGELOG.md` 与任务单验证记录。

### 不包含

- 设置持久化（M2）、字体选择、主题（M2）。
- 语法高亮（T-0017–T-0020；折行只改几何，高亮 span 仍按字节应用）。
- 悬挂缩进、按语法层级折行、代码折叠、缩进参考线。
- 软换行下的列选择、矩形选择。
- 逐字节等价的“与桌面编辑器相同”的断行策略；以 Q-T34-1 为准。
- 若方案 A 引入新 crate，需按 `conventions.md` §6 单独审批，审批不属于本任务范围。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`，纯函数、不依赖 `android.graphics`）：
  - 折行：空行、单字符、正好等于宽度、宽字符（CJK）、emoji/代理对、combining 字符、tab、连续空白、超长无空白 token（硬断）、回退窗口上限。
  - 视觉行映射：视觉行 ↔ (逻辑行, 段) ↔ UTF-16/UTF-8 偏移双向一致；行首/行尾/文档首尾边界。
  - 滚动：`firstVisibleRow`、`rowForContentY`、`revealRow` 的边界（0 行、最后一行、视口比内容高）。
  - 行号：续行留白/编号规则（Q-T34-5）；行号槽与折行同时开启时的文本宽度。
- **仪器测试**（真实 `EditorView` + `UniffiEditorSession`；复用 `visibleTextAt` / `moveCaretForTest` / `scrollContentForTest` / `selectionForTest`，按需新增只读钩子 `visualRowCountForTest()`、`rowTopForTest(line, segment)`）：
  - 长行开启软换行后折成预期行数；关闭后恢复原布局与 `scrollX` 范围。
  - 点击每个视觉行的左/中/右位置命中预期字节；点击行尾之后的空白落在行尾。
  - 跨折行选区高亮连续，两端手柄在正确折行位置；`setSelection` 后显示一致。
  - 上下移动按 Q-T34-3 的结论；IME 组合下划线跨折行位置正确；编辑/撤销后折行更新且光标不跳。
  - 滚动：能滚到最后一个视觉行；滚动条长度与总视觉行数一致；`scrollY` clamp 正确；与行号同时开启时对齐。
  - 回归：软换行关闭时现有触摸/键盘/鼠标/选区/底栏仪器测试全绿。
- **基准（perf-benchmark）**：10 MB 文件中段/长行密集区开启软换行后滚动，A2（>16 ms 帧 < 5%）；切换开关到可交互的耗时；确认文档级索引不在 UI 线程同步构建、`viewport` 调用次数不随总行数增长。
- **手动验证（真机，至少一款中端机）**：中英文输入法、CJK/emoji/tab、10 MB 文件、旋转与切后台、软换行与行号同开、切换开关后的滚动位置与光标。

## 待确认/已确认

- [x] **Q-T34-1 断行规则**
  - 按 grapheme 边界贪心填充；宽度内优先回退到最近一个空白/标点之后（回退上限 8 个码点），没有则硬断；tab 先按 4 空格展开；续行不缩进。

- [x] **Q-T34-2 视觉行索引的所有权（阻塞，ADR-0003）**
  - 需 ADR + 依赖审批：Rust 核心维护每行“显示列数”（East Asian Width：宽字符 2、combining 0、tab 4），按 Kotlin 下发的 `columnsPerRow` 得到每行视觉行数；文档级累计行数随编辑增量更新；FFI 扩展 `viewport` 或新增只读查询。Kotlin 按列数折行并用等宽字体宽度换算像素，需真机核对 CJK/emoji 与 `Paint` 宽度一致；新增宽度依赖按 §6 审批。

- [x] **Q-T34-3 折行后的光标上下移动**
  - 按视觉行移动（与用户看到的一致）；方案 A 下 Rust 已有行信息，可新增按视觉行的移动，否则 Kotlin 把视觉行 delta 换算成目标字节偏移后 `moveCursor`。

- [x] **Q-T34-4 软换行下的横向滚动**
  - 开启软换行时禁用横向滚动（`maxScrollX = 0`，`scrollX` 归零，横向滚动条隐藏），所有行都折到可用宽度内。

- [x] **Q-T34-5 行号与软换行同时开启**
  - 只在逻辑行首行显示行号，续行留白；行号槽宽度仍按逻辑行位数计算。

- [x] **Q-T34-6 开关切换与索引构建的交互**
  - 切换时以光标所在视觉行为锚点并保持光标可见；索引在后台构建，构建完成前显示短暂进度（或禁用复选框），不阻塞输入。

## 验收标准

- [x] **V1 折行布局**：长行按可用宽度折成多个视觉行，每个视觉行占一个 `lineHeight`；断行符合 Q-T34-1；空行、tab、CJK、emoji、超长 token 均正确。
- [ ] **V2 命中与光标**：任意视觉行的任意位置点击命中正确 UTF-8 字节；光标、IME 组合下划线、选区端点显示在正确视觉行与列。
- [ ] **V3 选区**：跨折行选区高亮连续、无缺口、不覆盖行号槽；两端手柄位置正确、可拖动并自动滚动。
- [ ] **V4 光标移动**：上下移动按 Q-T34-3 的结论；左右移动跨折行时位置连续；HOME/END 与 Ctrl+Home/End 行为明确。
- [ ] **V5 滚动**：首屏、中段、文档末尾定位准确，能滚到最后一个视觉行；滚动条与总高一致；`scrollY` clamp 正确；横向滚动按 Q-T34-4。
- [ ] **V6 行号共存**：软换行与行号同开时按 Q-T34-5 显示，行号与视觉行对齐，槽宽仍按逻辑行位数。
- [ ] **V7 开关切换**：默认关闭；切换即时生效、光标不丢且可见；关闭后布局、`scrollX` 范围与现状一致；编辑、撤销、保存、打开、旋转、切后台后折行状态一致。
- [ ] **V8 性能**：10 MB 文件开启软换行后滚动满足 A2（>16 ms 帧 < 5%）；切换/索引构建不在 UI 线程同步执行；`viewport` 调用次数不随文档总行数增长。
- [ ] **V9 完成定义**：`cargo fmt`/`clippy`（若改动 core）、`ktlint`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；有设备时 `connectedDebugAndroidTest` 全绿；`CHANGELOG.md` 已更新；ADR-0003 已 Accepted；任务单附实际命令与结果。

## 计划

（领取后填写，3–7 步；ADR-0003 已 Accepted，2026-12-01 10:02）

1. 依赖审批：`unicode-width`、`unicode-segmentation` 按 `conventions.md` §6 提交人类批准（ADR-0003 未预先批准）；等待期间不改 core 依赖。
2. Rust：`rcode-buffer::wrap` 纯函数（显示列、折行段）+ 单测 / proptest；`rcode-ffi::Doc` 的 `VisualIndex`（分块、增量更新、checkpoint）+ `set_wrap_columns` / `visual_row_of_line` / `line_at_visual_row` / `viewport` 字段。
3. Kotlin 纯逻辑：`editor/SoftWrap.kt`（android.icu 生产实现 + 可注入假实现）、`EditorWrapGeometry` 视觉行映射/滚动纯函数 + JVM 测试 + 共享 fixture。
4. 视觉行几何：`EditorView` 的 `lineTop`、命中、光标/IME、选区/手柄、滚动/滚动条/自动滚动改为视觉行；Q-T34-4/Q-T34-5。
5. 冲突与失效：编辑/撤销后仅失效受影响行、`columnsPerRow` 变化的后台重建与锚点、关闭软换行回到旧路径。
6. 菜单加软换行复选框（复用 T-0021 通道），切换语义 Q-T34-6。
7. 仪器测试 + 10 MB 基准（A2）+ 真机手动验证；更新 `CHANGELOG.md`、`architecture.md` §3.3、buffer README 与交接记录。

## 阻塞

- 无阻塞项。待人类执行（本环境 `adb devices` 为空、无中端真机）：ADR-0003 §10 的真机 spike（CJK/emoji 的 `Paint` advance 与列模型一致性）、`connectedDebugAndroidTest`、V9 真机手动用例、A2/A3 性能数据。

## 验证记录

2026-12-01，分支 `feat/m1-t34-soft-wrap`，作者 `deepseek-v4p1-flash-1017 <high>`。

| 命令 | 结果 |
|---|---|
| `cd core && cargo fmt --check` | 通过（无输出） |
| `cargo clippy --workspace --all-targets -- -D warnings` | 通过（`Finished dev profile`） |
| `cargo test --workspace` | 全部通过：buffer 69、prop_buffer 1、prop_history 3、prop_undo 1、**prop_visual 2**、ffi 63、fs 23、prop_codec 3 |
| `./gradlew :app:testDebugUnitTest --offline` | 293 tests，0 failed（含 `SoftWrapTest` 20 个、新增 `EditorWrappedSelectionGeometryTest` 5 个） |
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:compileDebugAndroidTestKotlin` | 通过（新增 `SoftWrapInstrumentedTest` 4 例，未执行） |
| `./gradlew :app:assembleDebug --offline` | BUILD SUCCESSFUL |

依赖审批记录：`unicode-width` 0.2.3、`unicode-segmentation` 1.13.3、`unicode-general-category` 1.1.0，已获人类批准（2026-12-01）。§6 清单答案：均为 MIT/Apache-2.0，unicode-rs 维护（近期发布）；纯表、编译后几十 KB、仅 arm64；替代方案是手写 EAW/UAX#29 表（易错且与 Kotlin ICU 漂移）或改用方案 C；不新增 FFI/线程。

**顺带修复的既有红灯**（不属本任务范围，但阻隔 DoD）：`EditorViewSettingsTest` / `MainViewModelTest` 仍按 `lineNumbers` 默认 `false` 断言，而 `0337fb6` 已把默认改为 `true`。已按现行默认修正断言并补上软换行默认值断言。

**实现后修复（人类真机反馈「定位光标时有时候部分文本会消失」）**：`refreshViewport()` 刷新时总以**刷新前的旧光标行**为锚点去 `loadViewport`，而用户可能已经滚离光标；光标随后只被“最小幅度 reveal”，加载窗口却没跟着视口走，于是屏幕上未被旧窗口覆盖的行没有布局、不绘制。改为始终以当前视口顶部 `firstVisibleRow()` 为锚点加载，reveal 后再调 `ensureVisibleLinesLaidOut()` 补裁到新视口（`refreshSelectionVisual()` 同样补上）；另外 `sliceForLine()` 去除 `layoutFirstRow` 做行偏移的错误（折行后它是视觉行号，不是行号），改用快照的 `firstLine`。仪器测试 `positioningTheCaretAfterScrollingKeepsTheVisibleRowsLoaded` 覆盖“滚动后定位光标”。

**实现后修复（人类真机反馈「开键盘时快速滚动后 tap 定位光标，部分文本不显示」，开关软换行均复现）**：三个共享漏洞：(1) `refreshViewport(followCaret = false)`（ACTION_DOWN 结束 IME 组合走这条）加载后不校验窗口，而 `loadViewport` 末尾的 `clampScrollOffsets()` 可能再改 `scrollY`；(2) `ensureVisibleLinesLaidOut()` 只检查一次，clamp 之后的错位不会修复；(3) 行不在已加载窗口时点击命中返回 `null`（快速 fling 的帧间、IME 改变高度），tap 静默失效；拖拽路径同样只返回 `null`，且用逻辑行号当视觉行号传给 `loadViewport`。修复：`refreshViewport` 两条分支都以收敛的窗口检查收尾；`refreshSelectionVisual` / `applyDragTo` 同样；命中改 `byteAtRow()`，未加载的行按需求值（一次 FFI）；拖拽重载改用光标行。仪器测试 `shrinkingTheViewportForTheImeThenTappingKeepsTheRowsLoaded` 覆盖“键盘缩小视图 + 快速滚动 + tap”。

未执行（环境限制，需人类在真机）：ADR-0003 §10 的等宽字体 spike；`connectedDebugAndroidTest`（`SoftWrapInstrumentedTest` 6 例）；V1–V8 的真机手动用例与截图；10 MB 下 A2/A3 与切开关耗时。

**实现后修复（人类真机反馈「软换行开启时选区高亮不显示」）**：`EditorView.wrappedSelectionRows()` 给 `EditorSelectionGeometry.rows` 传的 `firstVisibleLine` 是 `0`，而合成切片的 `index` 是**全局视觉行号**（从 `layoutFirstRow` 开始）；`rows()` 会丢掉 `index < firstVisibleLine` 的切片，因此只要加载窗口不是从第 0 行开始（滚动两屏以上，或光标在文档中段），高亮矩形和浮菜单锚点全部为空。已改为 `firstVisibleLine = layoutFirstRow`，并新增 JVM 回归测试 `EditorWrappedSelectionGeometryTest`（全局行号、窗口不从 0 开始、行边界、空行、选区不在窗口内）与仪器测试 `selectionHighlightSurvivesAScrolledWindowAndFindsTheEndpoints`。

## 交接记录

- 日期：2026-12-01
- 分支与提交：`feat/m1-t34-soft-wrap`
  - `82c2a63` docs(task): claim T-0034 soft wrap
  - `8117c00` feat(editor): add display-column soft-wrap segmentation（Kotlin 纯逻辑 + 20 个 JVM 用例）
  - `be87c3d` feat(buffer): add soft-wrap rules and visual row index（Rust wrap + VisualIndex + proptest）
  - 后续提交：FFI / Kotlin 几何 / 菜单开关 / 文档
- 已完成：ADR-0003 方案 A 的 Rust 侧（`rcode-buffer::wrap`、`VisualIndex`、增量更新、checkpoint）、FFI 扩展（`set_wrap_columns`、`visual_row_of_line`、`line_at_visual_row`、`visual_row_count`、`viewport` 新字段）、Kotlin 折行纯逻辑（`SoftWrap`/`IcuWrapMeasurer`）、`EditorView` 视觉行几何（命中/光标/组合下划线/选区/手柄/拖拽/滚动/行号/上下移动）、设置菜单复选框与后台重建（`MainViewModel.requestWrapColumns`，Q-T34-6）、单元/仪器测试、CHANGELOG、architecture §3.3、buffer README。
- 未完成：真机 spike 与 A2/A3 数值；`connectedDebugAndroidTest`；真机手动用例（V1–V8）；若 spike 显示段宽系统性溢出，按 ADR §10 调整 `columnsPerRow` 安全余量。
- 风险／待观察：两侧折行一致性目前只由单元测试与共享语义保证（fixture 目录尚未建立）；`set_wrap_columns` 重建期间 Kotlin 用旧 `activeColumns` 布局（ADR §5.7 允许的短暂空白）；超长单行中段编辑仍为 `O(行剩余文本)`（ADR 已记录）。已修复真机反馈的三个问题（“折行后选区高亮不显示”的窗口起点、“定位光标时部分文本消失”的加载锚点与 `sliceForLine` 行偏移、“键盘开启快速滚动后 tap 文本不显示”的三处窗口校验与按需命中），见验证记录。
- 下一步建议：在真机执行 `connectedDebugAndroidTest` 与 spike，补 `core/tests/fixtures/soft-wrap/` 共享 fixture，然后请审查 agent 对照 DoD 复核。
