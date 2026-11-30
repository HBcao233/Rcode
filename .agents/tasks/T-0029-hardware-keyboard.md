# 任务：实体键盘输入与常用快捷键

- **ID**：T-0029
- **里程碑**：M1
- **类型**：feat
- **状态**：Review（JVM/Rust 检查通过；仪器测试已编译未运行，待真机）
- **负责人**：deepseek-v4p1-flash-1017 (2026-11-30 09:05 领取)
- **分支**：`feat/m1-t29-hardware-keyboard`（基于 `docs/t29-hardware-keyboard`）
- **依赖**：T-0011（编辑会话 FFI）、T-0014 / T-0015（渲染与光标）、T-0016 / T-0031（选区与剪贴板菜单）、T-0028（底栏 Ctrl/Shift 状态与 `onEditorInteraction`）；与 T-0030（鼠标）无依赖
- **涉及模块**：ffi（`core/crates/rcode-ffi/src/editor.rs`）、bridge（`UniffiEditorSession`）、editor（`EditorView`、`EditorInputHandler`、新增按键映射）、ui（`MainViewModel` 的修饰键状态）
- **相关 skill**：editor-rendering、uniffi-bridge、rust-core、testing-qa

## 背景

`EditorView` 目前只处理 6 类实体键：`Enter`/`NumpadEnter`、`Del`、`ForwardDel`、四个方向键（`performEditorKey`），以及 `Ctrl+S`（`isSaveShortcut`，Q-T13-1）。其余实体键全部落到 `super.onKeyDown`：`EditorView` 是普通 `View`（不是 `TextView`），没有任何组件把 `KeyEvent` 转成文本，所以**接上实体键盘后 A-Z、数字、符号、空格都打不出来**；`Ctrl+Z/Y/C/V/X/A` 与 `HOME`/`END` 也没有实现（T-0028 明确把 Ctrl 的功能留给本任务，T-0031 把 Shift+方向键留给本任务）。

目标是让 Rcode 在蓝牙/USB 键盘、DeX、Chromebook 等“有物理键盘的 Android”场景下可用，与软键盘（IME）共用同一条 Rust 权威状态链路。

目标相关：G1（原生交互）、G5（可独立完成并验证的小任务）、roadmap A0.1 的延伸（实体键盘部分）。

## 现状与约束（实现前必读）

- **按键入口**：`EditorView.onKeyDown` / `onKeyUp`（`EditorView.kt` 约 520 行）。`onCheckIsTextEditor() = true`，IME 走 `EditorInputConnection` → `EditorInputHandler`；实体键**不会**自动走 `InputConnection`，必须显式映射。`handleImeKeyEvent` 只服务 IME 的 `sendKeyEvent`。
- **文本编辑必须经 `EditorInputHandler`**：`commitText` / `setComposingText` 维护表现层组合区间（`composingStartByte`）与撤销分组（`beginComposition` / `endComposition`）。直接调 `session.insertText` 会绕过组合区间与撤销合并（Q9），因此可打印字符要走 `inputHandler.commitText(text, 1)`。
- **移动光标/选区不得改版本号**：`moveCursor*`、`setSelection`、`selectWordAt` 都不改 `version`；移动后必须自己 `dismissSelectionMenu()` + `refreshViewport()` + `notifySelectionChanged()`（`finishBarAction` 已是这个模式，可直接复用）；编辑类操作额外回调 `onEditorInteraction()`（Q-T28-7，释放底栏 Ctrl），编辑本身由 `refreshViewport` 内的 `onVersionChanged` 上报版本。
- **已有可复用能力**：`undoBarAction` / `redoBarAction`（T-0028）、`copySelection(deleteAfterCopy)` / `pasteFromClipboard()`（T-0031，含 1 MiB 截断与“超限不删除”规则 Q-T31-6）、`setShiftSelecting` 与 Shift 锚点（T-0028，仅服务触摸）、`EditorSelectionState.MAX_SELECTED_TEXT_BYTES`。
- **Kotlin 不缓存全文**（architecture §3.1）：`Ctrl+A`、`Ctrl+End` 不能通过 `text()` 求长度；`session.text()` 只允许用于测试/诊断。
- **选区语义**（T-0031，I3）：无 Shift 的左/右/上/下先把选区折叠到对应端再移动；Shift+方向键从锚点扩展/收缩。实体 Shift 的锚点取“按下 Shift 前的焦点端”，与 T-0028 的触摸 Shift 锚点（激活时缓存）保持一致，但两者状态互不共享（见 Q-T29-5）。
- **按键重复**：`onKeyDown` 对按住会持续回调（`event.repeatCount > 0`）。方向键/退格应重复；快捷键（Ctrl+S/Z/…）必须只在 `repeatCount == 0` 执行（`isSaveShortcut` 已是这个写法）。
- **不可吞掉系统键**：`Alt+Tab`、`Ctrl+Space`（输入法切换）、音量键、`KEYCODE_BACK` 等必须继续 `super` 处理，只在真正处理了按键时返回 `true`（`onKeyUp` 同理，否则会出现“按下被消费、抬起没消费”的不对称，部分外接键盘会重复输入）。
- **焦点**：`EditorView` 已 `isFocusable` / `isFocusableInTouchMode`，但只在触摸（`ACTION_DOWN` / `onSingleTapUp`）里 `requestFocus()`。冷启动后不点屏幕直接敲键盘是否收得到事件，需要在真机确认（Q-T29-6）。
- **底栏 Ctrl/Shift 是另一套状态**：`MainViewModel.actionBarState` 是触摸用的“待生效修饰键”，与物理键不是同一状态；本任务只能通过 `onEditorInteraction()` 让它在物理输入时释放（Q-T29-5）。

## FFI 缺口：HOME / END 是否需要新接口

**结论：需要新增 FFI，但只需要两个“查询”方法（不改文档、不改版本），推荐按 Q-T29-1 的“推荐”方案落地。**

现状盘点（`rcode-ffi::EditorSession`）：

| 能力 | 现有接口 |
|---|---|
| 光标信息 | `cursor()` → `byte_offset` / `line` / `column_bytes` |
| 移动光标 | `move_cursor(byte_offset)`、`move_cursor_horizontal(delta_chars)`、`move_cursor_vertical(delta_lines)` |
| 按行批量读 | `viewport(first_line, max_lines)` → 每行 `start_byte` + `text`（不含换行符） |
| 行首/行尾偏移 | **缺失** |
| 文档字节长度 | **缺失** |

逐项分析：

- **HOME（行首）**：可以零 FFI —— `cursor().byteOffset - cursor().columnBytes` 就是行首（`column_bytes` 是光标相对行首的字节偏移，且一定是字符边界）。但这是把偏移算法放到 Kotlin，且与 `move_cursor_vertical` 的“行首”定义存在两份实现。
- **END（行尾）**：不能零成本实现。行尾 = 行内容末尾（`line_content_range().end`，不含 `\n`）。Kotlin 唯一的按行读取是 `viewport(line, 1)`，它会把整行**文本复制**过 FFI：对一个压缩过的 10 MB 单行 JSON，每按一次 END 就复制 10 MB 到 Java 堆，直接违反 architecture §3.1 与 perf-benchmark 的“热路径不复制全文”。
- **Ctrl+End / Ctrl+A**：需要文档字节长度，现有接口完全拿不到；用 `viewport(lineCount - 1, 1)` 求最后一行末尾同样有上面的复制问题。
- **Shift+Home/End**：需要“目标偏移”而**不想先移动光标**（先移动会产生一次多余的视口刷新与选区抖动），所以查询式接口比“直接移动光标”的接口更合适：一次 `setSelection(anchor, target)` 完成扩展。

推荐新增（UniFFI，`rcode-ffi/src/editor.rs`，均 O(log n)、不复制文本、不 panic）：

```rust
/// Which end of a logical line a caret query targets.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LineEdge {
    /// Offset of the first character of the line (its start byte).
    Start,
    /// Offset just past the last character, excluding the `\n` terminator.
    End,
}

impl EditorSession {
    /// Byte offset of the requested edge of the line containing `byte_offset`.
    ///
    /// `byte_offset` is clamped to the document and floored to a character
    /// boundary. Does not move the caret, change the selection, the version or
    /// the undo history.
    pub fn line_edge_offset(&self, byte_offset: u32, edge: LineEdge) -> u32;

    /// Length of the current document in UTF-8 bytes (BOM stripped, `\r\n` normalized).
    pub fn byte_length(&self) -> u32;
}
```

- `HOME` → `moveCursor(lineEdgeOffset(caret, Start))`；`END` → `moveCursor(lineEdgeOffset(caret, End))`。
- `Ctrl+Home` → `moveCursor(0)`；`Ctrl+End` → `moveCursor(byteLength())`；`Ctrl+A` → `setSelection(0, byteLength())`（`setSelection` 已做 clamp/归一化）。
- 服务端已有实现：`buffer.byte_to_line` + `line_content_range`（`rcode-buffer`），无需新算法。

## 范围

### 包含

1. **可打印字符输入**：`A-Z`、`a-z`、数字、符号、空格，用 `KeyEvent.getUnicodeChar(metaState)` 取值后经 `inputHandler.commitText(char, 1)` 插入；`unicodeChar == 0`、带 Ctrl/Alt/Meta（非 Shift）时一律不插入（避免把 `Ctrl+A` 的 `\u0001` 写进文档）。键盘布局差异交给 Android 的 `unicodeChar`，不自己维护 keyCode → 字符表。
2. **快捷键**：
   - `Ctrl+S` 保存（保留现有实现，沿用“重复回调只触发一次”）。
   - `Ctrl+Z` 撤销、`Ctrl+Shift+Z` / `Ctrl+Y` 重做（复用 `undoBarAction` / `redoBarAction`）。
   - `Ctrl+C` / `Ctrl+X` / `Ctrl+V`（复用 `copySelection` / `pasteFromClipboard`；无选区时按 Q-T29-8）。
   - `Ctrl+A`：全选（新 FFI `byte_length()`，不得读全文）。
   - `Ctrl+Home` / `Ctrl+End`：文档首/尾。
3. **HOME / END**：
   - `HOME` → 当前行行首；`END` → 当前行行尾（`\n` 之前；buffer 已把 CRLF 归一化为 `\n`）。
   - 有选区且无 Shift 时：先折叠到行首/行尾（同时取消选区）。
   - 按住重复：与方向键一致（Q-T29-4）。
   - `Shift+HOME` / `Shift+END`：从锚点扩展到行首/行尾，不改锚点。
4. **Shift + 方向键扩展选区**（T-0031 明确留到本任务）：`Shift+←/→` 按字符扩展，`Shift+↑/↓` 按行扩展；锚点在“第一次按 Shift+方向键时”取当前焦点端（有选区时保留原锚点），松开 Shift 后恢复普通移动语义。
5. **修饰键状态与既有 UI 对齐**：任意物理键输入触发 `onEditorInteraction()`（释放底栏 Ctrl，Q-T28-7）；不改变底栏 Shift 开关（Q-T29-5）。
6. **按键归属**：只消费自己处理的键；其余交还 `super`（Alt+Tab、Ctrl+Space、音量、返回键、未知组合）。
7. **FFI 增量**：按 Q-T29-1 落地 `line_edge_offset` / `byte_length`，同步 `UniffiEditorSession`、`FakeEditorSession`、仪器测试用的 delegate 包装，并在 `architecture.md` 的接口清单更新。
8. **文档**：`CHANGELOG.md` 记录快捷键；任务单交接与验证记录。

### 不包含

- 鼠标（T-0030）、滚轮、右键菜单。
- `Ctrl+Backspace` / `Ctrl+Delete`（按词删除）、`Ctrl+←/→`（按词跳转）、`Shift+Ctrl+↑/↓`（按段选择）：需要 `rcode-buffer` 的词边界能力，按 Q-T29-7 推后。
- `Ctrl+F` 查找、`Ctrl+/` 注释、`F1-F12`、`Alt` 组合、多光标、宏/录制。
- 软键盘（IME）行为改动；中文组合输入语义不变。
- 底部栏 Ctrl/Shift 的视觉与开关规则（T-0028 已完成）。
- `TAB` 键的缩进语义（Q-T29-2）、智能 HOME（Q-T29-3）、键位可配置、键盘布局映射表。
- 编辑器获得焦点的策略大改（仅在 Q-T29-6 结论需要时加最小改动）。

## 测试方案

- **Rust 单元测试**（`core/crates/rcode-ffi/src/editor.rs`，与 `move_cursor_*` 测试同风格）
  - `line_edge_offset`：空文档（`Start == End == 0`）；首行/中间行/末行（末行无 `\n`）；行尾含 CJK/emoji（边界落在字符后）；`byte_offset` 超过文档 → clamp；`byte_offset` 落在多字节字符中间 → floor 到字符起点；`\r\n` 打开后被归一的文档；调用前后 `cursor()`、`selection()`、`version()`、`can_undo()` 不变。
  - `byte_length`：空文档、纯 LF、CRLF、BOM+CRLF、含 `\0` 以外的合法 UTF-8、10 MB 级夹具（用 `proptest` 之外的普通用例，避免测试过慢）。
- **Kotlin JVM 单元测试**
  - 新增纯映射类（例如 `editor/EditorKeyCommands.kt`）：`(keyCode, metaState, unicodeChar) -> KeyCommand` 的判定表。覆盖：可打印字符、`Ctrl`/`Alt`/`Meta` 屏蔽、`Ctrl+Z` 与 `Ctrl+Shift+Z` 的优先关系、`Ctrl+Y`、`HOME/END`（含 Shift/Ctrl 组合）、未知键返回 `null`（交还系统）。不依赖 Android 类，便于 JVM 测试。
  - `FakeEditorSession` 增加 `lineEdgeOffset` / `byteLength`；`EditorInputHandler` 的 HOME/END 辅助（若有）覆盖“有选区先折叠”。
- **仪器测试**（`app/src/androidTest/.../EditorKeyboardInstrumentedTest.kt`，通过 `dispatchKeyEvent` 注入 `KeyEvent`）
  - 输入 `a`、`Z`、`1`、`;`、空格各一次 → 文本正确、只插入一次（防止 `onKeyDown` + IME 双重输入）。
  - `Ctrl+Z` 撤销最近一组、`Ctrl+Shift+Z` / `Ctrl+Y` 重做；无可撤销时无副作用。
  - `Ctrl+A` 后 `selection()` 为 `0..byteLength`，且计数 session 记录到**没有**调用 `text()`、`viewport` 次数不增加。
  - `HOME/END` 在多行、CJK、emoji、最后一行无换行时的落点；有选区时折叠。
  - `Shift+HOME/END` 与 `Shift+方向键`：锚点保持不变、反向扩展、跨行扩展；再松开 Shift 后普通移动会折叠。
  - `Ctrl+Home/End` 到文档两端。
  - 组合输入中按 `HOME` → `endComposition` 被调用、无残留组合区间。
  - 未处理键（`KEYCODE_VOLUME_UP`、`Ctrl+Space` 之外的未知组合）返回 `false` 交给系统。
- **手动验证（真机）**
  - 蓝牙/USB 键盘：连续输入、按住重复、`Ctrl+S` 保存、撤销/重做、复制/粘贴/剪切/全选、`HOME/END`、`Shift+HOME/END`、`Ctrl+Home/End`。
  - 与中文输入法混用：组合输入中按方向键/`HOME`/`END` 不残留下划线；`Ctrl+Space` 切输入法不被吞。
  - DeX/Chromebook（如有）：`Ctrl+A` 一个 10 MB 文件不卡顿、内存不暴涨。
  - 冷启动不触摸直接敲键（Q-T29-6 的结论）。
- **基准**：不新增 Criterion 基准；用计数 session 断言 `HOME/END/Ctrl+A` 各自只是一次廉价 FFI 查询（无 `text()`、无 `viewport` 整行复制）。

## 待确认

- [x] **Q-T29-1 HOME/END 的 FFI 形态**
  - 新增 2 个查询方法 `line_edge_offset(byte_offset, edge)` + `byte_length()`（见“FFI 缺口”）。理由：`END`/`Ctrl+End`/`Ctrl+A` 无现有接口可零成本实现；查询式接口让 `Shift+HOME/END` 一次 `setSelection` 完成；Rust 端 O(log n)、不复制文本；无需 ADR（不是新模块/新分层）。
- [x] **Q-T29-2 `TAB` 键**
  - 插入 4 个空格，与底栏 `Tab` 按钮一致（T-0028）。
- [x] **Q-T29-3 `HOME` 落点**
  - M1 一律跳到行首第 0 列（可预测、易测）；“智能 HOME”（首个非空白字符，再按一次到第 0 列）留到 M2 设置项。
- [x] **Q-T29-4 按住键的重复行为**
  - 方向键/退格/删除/可打印字符允许重复（`onKeyDown` 的重复回调直接处理）；所有快捷键只在 `repeatCount == 0` 执行。
- [x] **Q-T29-5 物理修饰键与底栏 Ctrl/Shift 的关系**
  - 物理 Ctrl/Shift 按住期间底栏 Ctrl/Shift 显示为激活（纯视觉效果），如果已经通过触摸激活在 `onKeyUp` 时不修改激活状态。
- [x] **Q-T29-6 冷启动后的焦点**
  - 保持现状（触摸编辑区后聚焦），并在 `EditorView` 首次 `onAttachedToWindow` 或首次收到快捷键时补一次 `requestFocus()`（仅当当前没有焦点且没有其它输入框）。先在真机确认不点屏幕能否打字，再决定是否需要改动。
- [x] **Q-T29-7 单词级操作是否纳入本任务**
  - 不纳入。`Ctrl+Backspace`/`Ctrl+Delete`/`Ctrl+←/→` 需要 `rcode-buffer` 的词边界 API（T-0016 的 `select_word_at` 只适合“选中”，不适合“删除到词边界”），单开 M2 任务更清晰。
- [x] **Q-T29-8 无选区时 `Ctrl+C` / `Ctrl+X`**
  - no-op（不复制整行），与现有浮动菜单（无选区时 Copy/Cut 不可用）一致。

## 验收标准

- [ ] **K1 可打印字符**：`a`、`Z`、`1`、`;`、空格各按一次，文档分别多出对应字符且**只插入一次**；`Ctrl`/`Alt`/`Meta` 组合不插入控制字符。
- [ ] **K2 按键重复**：按住 `a` / `→` / `Backspace` 产生连续输入/移动（符合 Q-T29-4）；按住 `Ctrl+S`、`Ctrl+Z` 只触发一次。
- [ ] **K3 撤销/重做**：`Ctrl+Z` 撤销一组、`Ctrl+Shift+Z` 与 `Ctrl+Y` 重做一组；无可撤销/可重做时不改文本与光标；版本号与 `dirty` 正确变化。
- [ ] **K4 剪贴板**：`Ctrl+C` 复制选区、`Ctrl+X` 剪切（一次撤销步骤）、`Ctrl+V` 在光标处替换选区（一次撤销步骤）；超过 1 MiB 的选区按 Q-T31-6 只复制前缀且剪切不删除；无选区时按 Q-T29-8。
- [ ] **K5 全选**：`Ctrl+A` 后 `selection()` 为 `(0, byteLength)`；10 MB 文档下不复制文本（计数 session 断言无 `text()`），不产生明显卡顿。
- [ ] **K6 HOME/END**：首行、中间行、末行（无 `\n`）、空文档、含 CJK/emoji 的行，落点分别是行首/行内容末尾；有选区时先折叠。
- [ ] **K7 Ctrl+Home/End**：落点为 `0` 与 `byteLength()`。
- [ ] **K8 Shift+HOME/END**：从锚点扩展到行首/行尾，锚点与方向不变；连续按可反向收缩；松开 Shift 后 `HOME` 折叠选区。
- [ ] **K9 Shift+方向键**：`Shift+←/→` 按字符、`Shift+↑/↓` 按行扩展，选区高亮与两端手柄更新，`updateSelection` 的 start/end 与 `selection()` 一致（T-0028 S2 同款断言）。
- [ ] **K10 系统键不被吞**：`KEYCODE_VOLUME_UP`、`Alt+Tab` 组合、`Ctrl+Space`、`KEYCODE_BACK` 返回 `false` 并交给系统；只处理已知键。
- [ ] **K11 IME 组合**：组合输入中按 `HOME`/`END`/方向键/编辑键先 `endComposition`，提交后无残留下划线、无重复字符。
- [ ] **K12 底栏状态**：物理键输入后底栏 Ctrl 恢复未激活（`onEditorInteraction`），底栏 Shift 开关不受物理 Shift 影响（按 Q-T29-5）。
- [x] **K13 无全文缓存**：生产路径不调用 `session.text()`（`rg '\.text\(\)' app/src/main` 只剩桥接实现）；`HOME/END/Ctrl+A` 各只产生一次 FFI 查询（计数 session 断言已写入仪器测试）。
- [x] **K14 无障碍/文案**：无新增用户可见字符串；若新增提示（如“只复制了前 1 MiB”）必须复用 `strings.xml` 既有条目，中英齐全。
- [x] **K15 文档与 DoD**：`architecture.md` 的 FFI 接口清单更新；`CHANGELOG.md` 记录快捷键；`conventions.md` §7 逐项通过并附实际命令与真机结果（真机项见“验证记录”）。

## 验证记录

实现完成后实际运行的命令（2026-11-30，分支 `feat/m1-t29-hardware-keyboard`）：

| 命令 | 结果 |
|---|---|
| `cargo fmt --all -- --check` | 通过 |
| `cargo clippy -p rcode-ffi --all-targets -- -D warnings` | 通过 |
| `cargo test -p rcode-ffi --lib` | 通过（57 个，其中新增 `line_edge_offset` 4 个、`byte_length` 2 个） |
| `PROFILE=debug bash ./scripts/build-core.sh` | 通过（jniLibs + UniFFI 绑定重新生成） |
| `./gradlew :app:ktlintCheck --offline` | 通过 |
| `./gradlew :app:testDebugUnitTest --offline --rerun-tasks` | 通过（新增 `EditorKeyCommandsTest` 10 个、`MainViewModelTest` 1 个） |
| `./gradlew :app:compileDebugAndroidTestKotlin --offline` | 通过（新增 `EditorKeyboardInstrumentedTest` 15 个用例已编译） |
| `./gradlew :app:assembleDebug --offline` | 通过 |
| `./gradlew :app:connectedDebugAndroidTest` | **未运行**：`adb devices` 为空 |

新增/修改的自动化测试：

- `core/crates/rcode-ffi/src/editor.rs`：`line_edge_offset` 的行边界/空文档/末行/字符边界/clamp/不改状态，`byte_length` 的 UTF-8 计数与 BOM+CRLF 归一。
- `app/src/test/.../editor/EditorKeyCommandsTest.kt`：可打印字符、控制字符与 Ctrl/Meta 屏蔽、AltGr、全部快捷键、`HOME`/`END` 与 `KEYCODE_HOME` 区分、Shift 方向键、`TAB`、未知键返回 `null`、重复语义。
- `app/src/test/.../state/MainViewModelTest.kt`：物理修饰键发布且不覆盖触摸开关。
- `app/src/androidTest/.../EditorKeyboardInstrumentedTest.kt`：K1–K12 的设备用例（单次插入、重复、撤销/重做、LINE 边界、Shift 扩展、Ctrl 文档边、全选不读全文、`TAB`、系统键放行、修饰键上报与 `onEditorInteraction`），以及 IME 转发路径（`sendKeyEvent`）的字母/编辑键/快捷键用例。

真机反馈（2026-11-30，蓝牙键盘）：只有方向键与回车可用，字母/数字/符号打不出来。按症状定位为“物理键被输入法消费后经 `InputConnection.sendKeyEvent` 转发”，而该路径原来只跑 `performEditorKey`（方向键/回车/退格）——已改成与 `onKeyDown` 共用 `handleHardwareKey` 分派，并给未处理的键加了 `rcode-editor` 日志，便于在下一次真机反馈时区分“没收到键”与“键映射为 0”。

仍需人类在真机上完成：`./gradlew :app:connectedDebugAndroidTest` 全量，蓝牙/USB 键盘与中文输入法混用的手动用例（K1–K12 的实际观感）、DeX/Chromebook 的 10 MB `Ctrl+A`、以及“冷启动不触摸直接敲键”的确认（`EditorView.onAttachedToWindow` 已有 `requestFocus()`，预期可用，需实机确认）。

## 计划

1. **Rust + FFI**（先写失败测试）：`LineEdge`、`line_edge_offset`、`byte_length` 及单测（空文档/末行/CJK/emoji/clamp/不改状态）；`bash ./scripts/build-core.sh` 重新生成绑定。
2. **桥接层**：`EditorSessionApi` + `UniffiEditorSession` + `FakeEditorSession`（以及仪器测试里的 delegate 包装）补两个方法；JVM 测试覆盖行边界。
3. **按键映射**：新增纯类 `EditorKeyCommands`（`KeyEvent` 判定表），JVM 单测覆盖 Q-T29-1…Q-T29-4 的判定与“未知键返回 null”。
4. **`EditorView` 接线**：`onKeyDown`/`onKeyUp` 用映射类分派；可打印字符走 `inputHandler.commitText`；撤销/重做/剪贴板复用既有方法；`HOME/END/Ctrl+Home/End/Ctrl+A` 用新 FFI + `setSelection`；Shift+方向键扩展选区（复用 T-0028 锚点语义）；统一 `finishBarAction` 刷新与 `onEditorInteraction`。
5. **仪器测试**：新增 `EditorKeyboardInstrumentedTest`（K1–K11），并补 `EditorSelectionInstrumentedTest` 的物理键盘回归。
6. **验证**：`cargo fmt` / `cargo clippy` / `cargo test`；`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug`；有设备时 `./gradlew :app:connectedDebugAndroidTest`，否则按 T-0028 的先例记录“待真机”。
7. **文档**：任务单交接、`CHANGELOG.md`、`architecture.md` 接口清单；若 Q-T29-6 需要改焦点逻辑，在任务单说明。

## 阻塞

- 无

## 交接记录

- 日期：2026-11-30 09:02
- 分支与提交：任务单在 `docs/t29-hardware-keyboard`（仅文档，未实现）
- 已完成：任务拆解、现状调研、FFI 缺口分析、验收标准草案
- 未完成：全部实现与验证
- 测试结果：不适用（未改动代码）
- 下一步建议：领取并创建 `feat/m1-t29-hardware-keyboard`
- 2026-11-30 09:05 领取：分支 `feat/m1-t29-hardware-keyboard`（基于 `docs/t29-hardware-keyboard`，含任务单与 Q-T29 确认结论）。按“计划”第 1 步开始：先写失败的 Rust 单测，再实现 `line_edge_offset` / `byte_length`。
- 2026-11-30 10:05 实现完成，转 Review：
  - Rust/FFI：`LineEdge`、`line_edge_offset`、`byte_length` 与 6 个单测；绑定已重新生成。
  - Kotlin：`EditorKeyCommands`（纯映射）+ `EditorKeyStroke`/`EditorKeyCommand`；`EditorView.onKeyDown`/`onKeyUp` 接入（快捷键只在 `repeatCount == 0`，未命中交还 `super`），`Shift+方向键`/`Shift+HOME/END` 用会话推导的锚点扩展；`EditorSessionApi`/`UniffiEditorSession`/`FakeEditorSession` 补两个查询。
  - UI：`HardwareModifiersState` + `MainViewModel.hardwareModifiers`，底栏 CTRL/SHFT 取“触摸或物理”点亮，互不覆盖（Q-T29-5）。
  - 文档：`CHANGELOG.md`、`architecture.md` §3.1/§3.2。
  - 验证：见“验证记录”；仪器测试已编译，因无设备未执行。
- 分支与提交：`feat/m1-t29-hardware-keyboard`（实现提交见 `git log`）。
- 下一步建议：人类在真机跑 `./gradlew :app:connectedDebugAndroidTest` 并按 K1–K12 手动检查；若键盘布局（AltGr、非 US 布局）有差异，回到实现调整 `EditorKeyCommands` 的字符判定。
- 2026-11-30 真机反馈蓝牙键盘打不出字母/数字/符号（方向键、回车可用）：推断键事件经 `InputConnection.sendKeyEvent` 转发，原实现只处理了 `performEditorKey` 认识的键。修复：`onKeyDown` / `onKeyUp` / `handleImeKeyEvent` 统一走 `handleHardwareKey`（映射 → 原有编辑键 → 交还平台），未处理的键输出 `rcode-editor` 日志。新增 2 个设备用例覆盖转发路径。若下次真机仍不行，用 `adb logcat -s rcode-editor` 查看 `unhandled key:` 行（含 keyCode/metaState/unicodeChar）。
