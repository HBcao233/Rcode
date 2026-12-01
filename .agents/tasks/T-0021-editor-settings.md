# 任务：编辑器视图设置（软换行、行号、字号）

- **ID**：T-0021
- **里程碑**：M1
- **类型**：feat
- **状态**：待确认（Q-T21-1、Q-T21-8 阻塞实现）
- **负责人**：未领取（起草：deepseek-v4p1-flash-1017 <high>，2026-12-01 08:20）
- **分支**：未创建（任务单建议 `docs/t21-editor-settings`，实现建议 `feat/m1-t21-editor-settings`）
- **依赖**：T-0014（已完成：可见行布局与缓存）；backlog Q7（软换行默认关闭）、Q8（字号 8–32 sp、默认 14、仅会话内生效）；阶段 B 另依赖 ADR-0003（软换行坐标系）
- **涉及模块**：editor（`EditorView`、新增行号槽几何、设置应用）、ui（`MainScreen` 顶栏 Edit 菜单）、state（`MainViewModel` 设置状态）、res/strings（en + zh-rCN）、`app/src/test`、`app/src/androidTest`、`CHANGELOG.md`
- **相关 skill**：editor-rendering、kotlin-compose-ui、testing-qa；阶段 B 另需 perf-benchmark，若选 Q-T21-8 方案 A 还需 uniffi-bridge

## 背景

backlog 要求给顶栏 Edit 按钮加一个 DropdownMenu，提供软换行、行号、字号三项会话内设置。目前三项在代码里都不存在：

- 顶栏 `Edit` 图标按钮是空实现（`MainScreen.kt` 的 `TopAppBar` actions，`onClick = {}`），没有菜单；
- 字号写死：`EditorView.DEFAULT_TEXT_SIZE_SP = 14f`，`textPaint.textSize` 与 `lineHeight = textPaint.fontSpacing` 在构造时确定，`textSize` 没有任何 setter，`lineHeight` 还是 `val`；
- 没有行号槽：`paddingLeft` 同时充当“视图内边距”和“文本左边界”；
- 没有软换行：一个逻辑行恒等于一个 `lineHeight` 高的视觉行。`lineTop(i) = paddingTop + i * lineHeight`、`firstLine = floor(scrollY / lineHeight)`、点击用 `EditorScrollGeometry.lineForContentY`、长行由 `layoutWindowPx` 截断后靠 `scrollX` 横向滚动。

目标相关：G1（原生交互与 Compose UI）、G2（大文件性能：三项设置都不能引入全文同步测量或每帧分配）。

## 现状与约束（实现前必读）

### 通用

- **文本权威在 Rust**：三项设置只影响 Kotlin 侧的布局与绘制，不经过 FFI、不改变 `version`、不产生撤销步骤、不影响 `dirty`。
- **缓存键已经含字体**：`EditorLineLayoutCache` 的键是 `(documentId, version, lineIndex, FontConfig)`，`FontConfig` 含 `textSizePx` / `lineHeightPx`（`EditorLineLayout.kt`）。字号变化天然 miss，但仍要调用现有的 `EditorView.invalidateAll()` 主动释放旧几何；该方法的注释已写明“T-0021 calls this after a font change”。
- **`onDraw` 不分配、不调 FFI**（T-0014/T-0015 验收项）。行号文本必须在 `onDraw` 外按“首行 + 可见行数 + 版本”预生成，绘制时只 `drawText` 已缓存的字符串。
- **文本左边界统一用 `paddingLeft`**：`moveCaretTo`（`lineX = x + scrollX - paddingLeft`）、`EditorSelectionGeometry.rows(paddingLeft = …)`、`endpointCenter`、`caretRect`、`onDraw` 的 `drawText(…, paddingLeft, …)`、`computeLayoutWindowPx` / `maxScrollX` 的 `contentWidth`、滚动条拖动与绘制、拖拽边缘自动滚动的左边界（`x < paddingLeft + edge`）。加行号槽必须把这些统一改成 `textOriginX()`，漏一处就会出现光标/选区整体偏移。
- **字号变化后的重建路径**：`visibleRows`、`lineCount`、`maxLineWidth`、滚动条尺寸都由 `lineHeight`/`lineCount` 推出。改字号后走现有 `refreshViewport(followCaret = true)`（重新取可见行、clamp `scrollX/scrollY`、把光标滚进视野），不要另写一套。
- **状态放 ViewModel 而不是 Composable**：`MainViewModel` 已有 `StateFlow` 模式；设置通过 `AndroidView.update` 与 `showDocument` / `setShiftSelecting` 同一路径推给视图。按 Q8 不落盘。
- **字符串双语**：`values/strings.xml` 与 `values-zh-rCN/strings.xml` 必须同时新增（`conventions.md` §1）。

### 软换行（阶段 B）

- **高度模型全是“逻辑行 × 行高”**：`EditorScrollGeometry.maxScrollY`、`firstLineFor`、`EditorView.lineTop`；命中、光标 reveal（`scrollYToRevealRow`）、选区行（`EditorSelectionGeometry.rows`）、手柄（`endpointCenter`）、滚动条、拖拽自动滚动都依赖它。软换行后同一逻辑行对应多个视觉行，这些公式都要改成视觉行坐标。
- **布局只有一行几何**：`LaidOutLine` 只有一份 `displayText` / `xOffsets` / `width` / `truncated` / `hasTabs`，`LineLayoutBuilder.layout` 在宽度超过窗口时直接置 `truncated = true`。软换行要把“截断”变成“折成多行”，同时保留逻辑行与视觉行两套索引（编辑、IME、撤销仍按逻辑行/字节偏移）。
- **文档级视觉行总数是难点**：`viewport` 一次只返回 ±1 屏的行（`EditorView.loadViewport`），不能为了滚动高度测量整篇 10 MB 文本。总高、滚动条、最后一行可达性都需要文档级“每行视觉行数”索引，且编辑后要能增量更新（`undo` / `replaceRange` / IME 可能改到光标以外的行）。Q-T21-8 列了可选方案；实现前必须先落 ADR-0003，并按 `workflow.md` §4 由人类确认 Accepted。
- **光标上下移动目前按逻辑行**：`EditorInputHandler.moveVertical` → Rust `moveCursorVertical(deltaLines)`。软换行后“按看到的行上下移动”需要额外映射，见 Q-T21-9。
- 软换行默认关闭（Q7）；关闭时必须与当前行为逐字节一致，现有触摸/键盘/鼠标/选区仪器测试是回归基线。

## 范围

### 包含

**A. 设置菜单与会话状态**

1. 顶栏 `Edit` 按钮打开 Material3 `DropdownMenu`（点击菜单外/返回关闭），含：软换行复选框、行号复选框、字号 `A− / 当前值 / A+`。菜单项作用于编辑器视图；`Edit` 的 `contentDescription` 一并改为字符串资源。
2. 新增 `EditorViewSettings(textSizeSp = 14f, lineNumbers = false, softWrap = false)` 状态，放 `MainViewModel`（`MutableStateFlow`）；字号 setter clamp 到 8..32、步长 1；默认值取 Q7/Q8。通过 `AndroidView.update` 推给 `EditorView`。
3. 三项即时生效，不需要重开文档；设置不写盘（Q8）。

**B. 字号**

4. `EditorView.setTextSizeSp(sp)`：更新 `textPaint.textSize`，按新 `fontSpacing` 重算 `lineHeight`（改为 `var`），然后 `invalidateAll()` + `refreshViewport(followCaret = true)`；光标的字节偏移由 Rust 权威保持，只做最小滚动让它可见，并重新 clamp `scrollX/scrollY`。
5. 字号变化后行高、可见行数、`maxScrollX/maxScrollY`、滚动条、点击/拖动/选区手柄/IME 组合下划线的坐标全部按新度量（Q-T21-5 决定滚动锚点）。

**C. 行号**

6. 新增纯几何 `editor/LineNumberGutter.kt`：由 `lineCount` 的十进制位数算槽宽（含左右内边距），给出 `textOriginX()`；JVM 可测，不依赖 `Paint`。
7. 绘制：只画可见逻辑行，右对齐、与文本基线对齐，颜色按 Q-T21-4；行号文本在 `onDraw` 外按“首行 / 可见行数 / 版本”预生成，`onDraw` 不分配。
8. 文本左边界统一为 `textOriginX()`：点击/选区/光标/手柄/横向滚动范围/布局窗口/滚动条/拖拽边缘判定；槽内不参与文本命中（Q-T21-3）。
9. 槽宽只在位数变化时变一次（9→10、99→100），变化后保持光标可见；关闭行号后恢复原布局与横向范围。

**D. 软换行（阶段 B，是否留在本单由 Q-T21-1 决定）**

10. 先写 ADR-0003（坐标系、文档级行索引、编辑增量、10 MB 复杂度上界），Accepted 后实现。布局层把逻辑行折成多个视觉行（断行规则 Q-T21-7），提供视觉行 ↔ (逻辑行, 段) ↔ 字节偏移的映射。
11. 所有高度/命中/光标/选区/滚动条/自动滚动改用视觉行；行号只标在逻辑行首行。
12. 开关即时生效且不丢光标位置；关闭时行为与现状一致（现有仪器测试全绿）。

### 不包含

- 设置页、持久化（DataStore/SharedPreferences）、主题切换、字体选择（M2 设置页）。
- 语法高亮接入（T-0017–T-0020）、查找替换。
- 行号点击选行、当前行高亮、代码折叠、缩进参考线。
- 软换行的悬挂缩进、按单词/标点的复杂断行优化（见 Q-T21-7）。
- `MoreMenuButton` 里已有的硬编码中文字符串（另立 chore，不在本任务顺手改）。
- 新增依赖；若 Q-T21-8 方案 A 需要 `unicode-width` 一类 crate，按 `conventions.md` §6 单独审批并在 PR 中逐项回答。

## 测试方案

- **JVM 单元测试**（`./gradlew :app:testDebugUnitTest`）：
  - `EditorViewSettings`：默认值（14 / 关 / 关）、字号 clamp（7→8、33→32、小数取整）、步进到边界后不再变化。
  - `LineNumberGutter`：位数 1/2/3/4/5 的槽宽；`lineCount = 0` 与负数；关闭时不占宽度；`textOriginX` 随槽宽变化。
  - 行号文本缓存失效键（首行、可见行数、版本、字号），纯数据逻辑。
- **Compose UI 测试**（`app/src/androidTest/.../EditorScreenTest.kt` 或新文件）：
  - 点 `Edit` 菜单出现；点外部/返回关闭；三个控件可见；字号到达 8/32 时对应按钮禁用；复选框状态与菜单文案一致；旋转后菜单状态与设置保留。
- **仪器测试**（真实 `EditorView` + `UniffiEditorSession`，复用现有钩子并新增只读钩子）：
  - 字号：`lineHeightPx()` 随设置变化；`caretScreenXPixels()` 与光标字节偏移保持对应；`visibleRows` 减少；`maxScrollXPixels()` 重算；同一屏幕点在新字号下仍命中预期字节；滚动条拖动与选区手柄仍可用。
  - 行号：开启后 `textOrigin` 钩子大于关闭时；在槽内点击不改变 `selectionForTest()` 与光标；`scrollContentForTest(dx, …)` 后文本原点不变（槽固定）；位数增长后槽宽只变一次；关闭后恢复。
  - 软换行（阶段 B）：点击每个视觉行段落命中正确字节；跨折行选区高亮连续、两端手柄位置正确；能滚动到最后一个视觉行；开关软换行后光标字节偏移不变；行号与软换行同时开启时只在逻辑行首行显示行号。
  - 回归：现有 `EditorTouchInstrumentedTest`、`EditorSelectionInstrumentedTest`、`EditorKeyboardInstrumentedTest`、`EditorMouseInstrumentedTest`、`EditorRenderingInstrumentedTest`、`BottomActionBarInstrumentedTest` 全绿（软换行关闭时的默认路径）。
- **手动验证（真机）**：英文/中文输入法下改字号后组合输入下划线位置正确；CJK、emoji、tab、超长行在字号变化与行号开关下的点击/选区；旋转与切后台后设置保留、进程重启回默认；10 MB 文件开关软换行、滚动与帧率。
- **基准**：字号/行号不应改变滚动帧时间；软换行按 A2（>16 ms 帧 < 5%）与 T-0025 的方法测量，并确认测量不在 UI 线程同步执行。

## 待确认/已确认

- [ ] **Q-T21-1 任务拆分（阻塞）**
  - 推荐：拆成两单。T-0021 只做阶段 A（菜单 + 字号 + 行号，软换行项暂不进菜单，预计 ≤ 400 行）；软换行另开任务单（编号由人类分配），先写 ADR-0003 再实现。理由：软换行要改 `EditorView` 几乎全部几何，可能新增 FFI，远超 `conventions.md` §1 的 400 行拆分线。
  - 备选：合单、两个 PR（PR1 = A，PR2 = B + ADR），验收分 A/B 两组，合并前 B 必须完成。
  - 备注：backlog 现在把三项写在 T-0021 下；若拆分，需要人类同时调整 backlog 与 `roadmap.md` M1 条目（agent 不擅自改里程碑范围）。

- [ ] **Q-T21-2 字号控件形式**
  - 推荐：菜单内 `A−  14 sp  A+` 三元素，步长 1；到 8/32 时对应项禁用；点击后菜单保持展开便于连点；显示当前值。
  - 备选：菜单内放 `Slider`（8–32，step 1），占高度大、触控精度差。

- [ ] **Q-T21-3 行号槽的交互与横向滚动**
  - 推荐：槽固定，不随 `scrollX` 水平移动；`scrollX` 只作用于文本区域；槽内点击/拖动不移动光标、不开始选区、不弹菜单（纯装饰），槽宽计入 `textOriginX()`。
  - 备选：点击槽选中整行（需要新 FFI 或多次调用，M1 不做）；整行（含槽）一起横向滚动（观感差）。

- [ ] **Q-T21-4 行号视觉**
  - 推荐：与正文同字号（字号设置同时作用于行号）；`EditorColors` 新增 `lineNumber` 字段，取主题 `onSurfaceVariant`。
  - 备选：行号小 1–2 sp；不新增字段，复用 `text` 的 60% alpha。

- [ ] **Q-T21-5 字号变化后的滚动锚点**
  - 推荐：保持“首个可见逻辑行”为锚点（换字号前后 `firstLine` 不变），再按现有 `scrollYToRevealRow` 最小滚动让光标可见；`scrollX` 重新 clamp 并 `revealCaretHorizontally`。
  - 备选：按像素比例缩放 `scrollY`（视觉连续，但行号/光标容易跳）。

- [ ] **Q-T21-6 设置保留范围**
  - 推荐：`MainViewModel` 内存状态，旋转/切后台保留，进程死亡回默认（符合 Q8 的“会话内”）；不写盘。
  - 备选：`rememberSaveable`（项目已有 ViewModel，无优势）。

- [ ] **Q-T21-7 软换行断行规则**
  - 推荐：按 grapheme 边界贪心填充；宽度内优先回退到最近一个空白/标点之后（回退上限 8 个码点），没有则硬断；tab 先按 4 空格展开；不缩进回绕行。
  - 备选：纯硬断（简单，但英文单词被切开）；悬挂缩进（观感好，坐标映射更复杂，M1 不做）。

- [ ] **Q-T21-8 软换行坐标系与文档级行索引（阻塞，ADR-0003）**
  - 方案 A（推荐，但需 ADR + 依赖审批）：Rust 在核心维护每行“显示列数”（East Asian Width：宽字符 2、combining 0、tab 4），按 Kotlin 下发的 `columnsPerRow` 得到每行视觉行数；文档级累计行数随编辑增量更新；FFI 扩展 `viewport` 或新增只读查询。Kotlin 按列数折行并用等宽字体宽度换算像素，需真机核对 CJK/emoji 与 `Paint` 宽度一致；`unicode-width` 一类 crate 属新增依赖，按 §6 审批。
  - 方案 B（备选，不改 FFI）：切换软换行时 Kotlin 后台整篇测量建立行索引；10 MB 下切换慢，且每次版本变化要整篇重算或维护脏行，编辑卡顿风险高。
  - 方案 C（不建议）：只对已加载窗口折行，文档总高按逻辑行计；末尾与长行不可达、滚动条与位置跳动。
  - ADR-0003 必须写清：视觉行索引的所有权、宽度/字号/换行开关变化时的失效与重算、编辑增量更新、10 MB 复杂度上界、行号与 IME 的映射。

- [ ] **Q-T21-9 软换行后的光标垂直移动**
  - 推荐：按视觉行移动（与用户看到的一致）；若 Q-T21-8 选方案 A，Rust 已有行信息，可新增按视觉行的移动，否则 Kotlin 把视觉行 delta 换算成目标字节偏移后 `moveCursor`。
  - 备选：沿用 Rust 现有逻辑行移动，软换行开启时把“上下键跳整段折行”记为已知限制。

## 验收标准

- [ ] **U1 菜单可用**：`Edit` 按钮打开/关闭菜单，三个控件可见、文案来自 `strings.xml` 的 en 与 zh-rCN；不遮挡标题与底栏，不吞掉其它工具栏点击。
- [ ] **U2 设置隔离**：三项设置不改变文本、`version`、撤销栈或 `dirty`；切文档、撤销/重做、保存后保持不变。
- [ ] **U3 会话内保留**：旋转、切后台后设置与编辑器状态一致；进程重启回默认（14 sp、行号关、软换行关）。
- [ ] **U4 字号范围**：8–32 sp、步长 1、默认 14；到边界时无法越界，菜单显示当前值（Q-T21-2）。
- [ ] **U5 字号即时生效**：调整后行高与字宽立即变化，无旧字号残影；布局缓存失效；光标字节偏移不变且保持可见（Q-T21-5）。
- [ ] **U6 字号与几何一致**：新字号下点击、拖动、选区手柄、IME 组合下划线、横向/纵向滚动范围、滚动条都落在正确位置；`scrollX/scrollY` 已 clamp。
- [ ] **U7 行号开关**：关闭时不占空间、行为与现状一致；开启后文本右移、行号与对应行基线对齐，只画可见行。
- [ ] **U8 行号槽稳定**：槽不随 `scrollX` 移动；槽内点击/拖动不改变光标或选区（Q-T21-3）；选区高亮不覆盖槽；可见行滚动时行号同步。
- [ ] **U9 行号槽宽**：位数变化（9→10、99→100）时槽宽只变一次；变化后光标仍可见；关闭行号恢复原布局与横向范围。
- [ ] **U10 绘制约束**：`onDraw` 不新增每帧分配、不调 FFI（行号文本按首行/可见行数/版本预生成）。
- [ ] **U11 软换行布局**：开启后长行按窗口宽度折行，每个视觉行一个 `lineHeight`；关闭后完全恢复原布局与横向滚动（阶段 B，Q-T21-1）。
- [ ] **U12 软换行坐标映射**：任意视觉行/列点击命中正确字节偏移；上下移动按 Q-T21-9 的结论；选区跨折行连续、两端手柄在正确折行位置；行号只在逻辑行首行显示。
- [ ] **U13 软换行滚动**：首屏、中段、文档末尾定位准确，能滚到最后一个视觉行；滚动条与总高一致；10 MB 文件开启软换行后滚动仍满足 A2，且文档级索引不在 UI 线程同步构建。
- [ ] **U14 完成定义**：`ktlint`、`./gradlew :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；有设备时 `connectedDebugAndroidTest` 全绿；`CHANGELOG.md` 已更新；无未审批依赖；任务单附实际命令与结果。

## 计划

（领取后填写，3–7 步；Q-T21-1 确认前不开始阶段 B）

1. 确认 Q-T21-1：若拆分，本单只做阶段 A，并把软换行条目交回人类规划。
2. 加设置状态与顶栏菜单（`MainViewModel` + `MainScreen` + 双语字符串），先写 Compose 失败测试。
3. 实现字号：`lineHeight` 改 `var`、`setTextSizeSp`、缓存失效与 `refreshViewport`，补 JVM/仪器测试。
4. 实现行号：`LineNumberGutter` 纯几何 + 预生成行号文本 + 统一 `textOriginX()`（点击/选区/手柄/滚动条/布局窗口），补测试。
5. 阶段 B：写 ADR-0003（Q-T21-8 方案）→ 人类确认 Accepted → 折行布局与视觉行坐标 → 全链路测试。
6. 验证：`./gradlew --offline :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug`；有设备时 `connectedDebugAndroidTest`；10 MB 手动/基准（阶段 B）。
7. 更新 `CHANGELOG.md`、任务单验证记录与交接。

## 阻塞

- Q-T21-1、Q-T21-8 未确认前不开始实现；Q-T21-1 未确认前不开始阶段 B。

## 验证记录

（实现后填写：命令、结果摘要、设备型号与手动用例结论。）

## 交接记录

- 日期：2026-12-01 08:20
- 分支与提交：任务单在 `docs/t21-editor-settings`（仅文档，未实现）
- 已完成：现状调研（顶栏菜单、字号/行高、`paddingLeft` 文本原点、布局缓存、滚动与选区几何、软换行的行高模型缺口）、范围与验收标准草案
- 未完成：全部实现与验证
- 测试结果：不适用（未改动代码）
- 下一步建议：人类确认 Q-T21-1..9（尤其 Q-T21-1 拆分与 Q-T21-8 方案）后改状态 Ready；确认前可从 `main` 切 `feat/m1-t21-editor-settings` 只做阶段 A 的准备工作。
