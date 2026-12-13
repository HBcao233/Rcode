# 任务：键盘与 IME 控制器 `EditorKeyInputController`（重构 10/12）

- **ID**：T-0083
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Review（实现完成，待独立审查）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t83-editor-key-input`（实现分支）；本任务单提交在
  `docs/t83-editor-key-input-controller`
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorKeyInputController.kt`；改 `EditorView.kt`；不改
  `EditorInputConnection.kt` 与其它控制器的逻辑）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局）、
T-0077（渲染）、T-0078（命中测试）、T-0079（滚动）、T-0080（选区）、
T-0081（剪贴板与浮动菜单）与 T-0082（指针输入）已完成并合并到
`main`（`2f9f5ea`）。本任务是 §4.8 的第十步。

当前 `main` 实测：`EditorView.kt` **1484** 行、`private fun` **20**、
`override fun` **23**、`override val` **20**、`internal fun …ForTest`
**32**；`EditorPointerController.kt` 482 行、
`EditorClipboardController.kt` 264 行、
`EditorSelectionController.kt` 611 行、
`EditorScrollController.kt` 388 行、`EditorViewHost.kt` 216 行。

本任务搬第十个控制器：IME 桥、硬件键分发与快捷键、修饰键/底栏高亮
镜像、底栏文本与光标动作，以及 `EditorInfo` 填充。`EditorView.kt`
当前 276–762 行的 `// region IME / input path` 大部分搬出（四个 host
实现 `onCheckIsTextEditor`、`showKeyboard`/`openSoftKeyboard`、
`updateImeSelection` 留在视图），另有 807–898 的底栏动作与 1319 的
`tabText`。搬出的块：

| 成员 | 行号 | 说明 |
|---|---|---|
| `onCreateInputConnection` | 280–287 | `EditorInfo` 填充，见 Q-T83-3 |
| IME 桥 11 个方法 | 289–398 | `commitText` … `handleImeKeyEvent` |
| `performEditorKey` | 400–452 | IME 转发键的编辑语义 |
| `isArrowKey` / `isEditorKey` | 454–479 | 键集合判定 |
| `onKeyDown` / `onKeyUp` | 480–489 | 见 Q-T83-2 |
| `handleHardwareKey` | 491–532 | 统一分发器与未处理键日志 |
| `strokeOf` | 534–544 | `EditorKeyStroke` 适配 |
| `performKeyCommand` | 546–612 | 快捷键命令 |
| `extendCaretBy` | 614–621 | `Shift+方向键` |
| `moveCaretToTarget` | 623–633 | `HOME`/`END` 与文档边缘 |
| `finishComposingForCaretMove` | 635–637 | K11：先结束组合 |
| 修饰键镜像 region | 639–658 | `reportHardwareModifiers` 等 |
| 底栏高亮 region | 660–688 | `reportHardwareAction` 等 |
| `undoBarAction` / `redoBarAction` | 807–820 | 底栏撤销/重做 |
| `moveCaret*BarAction` | 822–837 | 底栏四个方向 |
| `moveCaretVertically` | 839–877 | 软换行下的行内换行移动 |
| `insert*BarAction` / `finishBarAction` | 879–898 | 插入与统一刷新 |
| `tabText` | 1319 | Tab 插入文本（ADR-0007） |

行号以 `main`（`2f9f5ea`）为准；实现前重测，若前面任务已合并需换算。

这条链是所有键盘输入的入口：`EditorInputConnection` 的 10 个回调经
视图的 `internal fun` 进来，`onKeyDown`/`onKeyUp` 走同一分发器，二者
都汇到 `handleHardwareKey` → `performKeyCommand`/`performEditorKey`；
底栏按钮走 `*BarAction`，与快捷键共用 `finishBarAction` 的刷新路径。

- 上游：T-0082 的 `EditorPointerController`（它有两个临时 lambda
  `finishComposition`/`resetHardwareState`）；T-0080 的
  `EditorSelectionController`（`anchorForExtension`、`selectionUtf16`、
  `notifySelectionChanged`）；T-0081 的 `EditorClipboardController`
  （`dismissSelectionMenu`、`copySelection`、`pasteFromClipboard`）；
  T-0079 的 `EditorScrollController.refreshViewport`；T-0076 的
  `EditorLayoutController`（`caretRow`、`textOriginX`、`sliceForLine`、
  `segmentsFrom`、`segmentLayout`）。
- 下游：T-0084 搬 `onDocumentOpened`/`rebindSession` 时把直接访问
  `input.inputHandler` 改为本控制器的方法（`isComposing`、
  `finishComposition`、`abandonComposition`）；T-0085 收尾与 test hook
  归位；T-0073（IME 复制/粘贴/全选按钮）在本任务之后才排期。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数接收 `EditorViewHost`、状态持有者
  与其它控制器，**不接收** `View`/`EditorView`。

## 范围

### 包含

1. 新增
   `app/src/main/kotlin/com/hbcao/rcode/editor/EditorKeyInputController.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：IME 长度一律 **UTF-16 code unit**（`commitText` 之外的
     `deleteSurroundingText*`、`textBefore/AfterCursor`、
     `setSelectionFromIme` 就是平台口径）；`newCursorPosition` 按
     Android 约定（1 = 文本之后，0 = 文本之前）；内部字节偏移是
     **UTF-8**；`deltaChars` 是字符数、`deltaLines` 是行数；上下文复制
     受 `MAX_CONTEXT_UNITS`（65 536）与 `MAX_SELECTION_UTF16_WINDOW`
     （1 MiB）夹取；本文件不出现像素。
   - **线程**：只在主线程；`InputMethodManager` 调用仍全部留在
     `EditorViewHost`（`updateImeSelection`、`showKeyboard`）；FFI 只经
     `host.session`/`host.inputHandler` 同步调用；不新建线程、不让
     `KeyEvent` 跨线程回流。
   - **状态所有权**：写 `input.reportedCtrl`/`reportedShift`/
     `reportedBarKeyCode`（修饰键与底栏高亮的去重状态），读
     `input.inputSuppressed`；**不写** `input.keyboardShowCount`/
     `keyboardOpenAtWindowFocusLoss`（T-0082 指针控制器）与
     `input.inputHandler` 本身；只读 `layout.softWrapEnabled`/
     `softTabs`/`requestedTabWidth`/`caretRect`/`visualRowCount`；不
     new 状态、不替换持有者、不缓存 `host.inputHandler`（T-0084 的
     `rebindSession` 会整体换掉它）。
   - **边界**：允许 import `android.view.KeyEvent`、
     `android.view.inputmethod.EditorInfo`、`android.util.Log`；不得
     import `android.view.View`、`EditorInputConnection`，也不得
     import `InputMethodManager` 或引用
     `EditorView`；平台能力只经 `EditorViewHost`（`session`、
     `inputHandler`、`onEditorInteraction`、`onSaveRequested`、
     `onHardwareModifiersChanged`、`onHardwareActionChanged`）与注入
     的控制器获得。对外副作用仍是原样：文档编辑、组合状态、光标/
     选区、视口刷新、菜单关闭、底栏 Ctrl 与按钮高亮、`Log.d`。
2. 推荐的构造签名（Q-T83-4 决定，先按此实现）：

   ```kotlin
   internal class EditorKeyInputController(
       private val host: EditorViewHost,
       private val layout: EditorLayoutState,
       private val input: EditorInputState,
       private val geometry: EditorLayoutController,
       private val scroll: EditorScrollController,
       private val selection: EditorSelectionController,
       private val clipboard: EditorClipboardController,
   )
   ```

3. `configureEditorInfo(outAttrs)`（Q-T83-3）：把今天
   `onCreateInputConnection` 的四行属性写入搬进来——`inputType` =
   `TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_MULTI_LINE`，`imeOptions` =
   `IME_ACTION_NONE or IME_FLAG_NO_FULLSCREEN`，`initialSelStart`/
   `initialSelEnd` 取 `selection.selectionUtf16()`。
4. IME 桥 11 个方法逐字搬移，只改接收者（Q-T83-1 决定它们留在视图
   作为一行委派）：
   - `commitText`：`onEditorInteraction()` → `host.onEditorInteraction`；
     `input.inputHandler` → `host.inputHandler`；`refreshViewport()` →
     `scroll.refreshViewport()`；`selection.notifySelectionChanged()`；
     `clipboard.dismissSelectionMenu()`。
   - `setComposingText`：同上，但**不**调 `notifySelectionChanged`
     （与今天一致）。
   - `finishComposingText`：不调 `onEditorInteraction`，只结束组合 +
     `scroll.refreshViewport()`。
   - `deleteSurroundingText`/`…InCodePoints`：`onEditorInteraction` →
     删除 → 刷新 → `notifySelectionChanged`（**不**关菜单，与今天
     一致）。
   - `textBeforeCursor`/`textAfterCursor`：`host.session.
     contextBefore/AfterCursor(n.coerceIn(0, MAX_CONTEXT_UNITS))`。
   - `selectedTextForIme`：空选区或 `byteCount > 1 MiB` 返回 `null`，
     否则 `host.session.selectedText(MAX_SELECTED_TEXT_BYTES)
     .ifEmpty { null }`。
   - `setSelectionFromIme`：组合中先结束组合 → `byteOffsetForUtf16`
     两端 → `session.setSelection` → 关菜单 → `scroll.refreshViewport()`
     （不带 `followCaret` 实参）→ `notifySelectionChanged`，返回 true。
   - `byteOffsetForUtf16`：保留光标短路、1 MiB 窗口夹取与
     `coerceAtLeast(0)`，`Utf8Offsets.utf8Length` 不变。
   - `handleImeKeyEvent` → `handleHardwareKey(event, viaIme = true)`。
5. 硬件键分发逐字搬移：
   - `onKeyDown`/`onKeyUp` 在控制器内为普通方法
     `fun onKeyDown(event: KeyEvent): Boolean = handleHardwareKey(
     event, viaIme = false)`；`super` 留在视图（Q-T83-2）。
   - `handleHardwareKey` 的 `input.inputSuppressed` 提前返回、
     `reportHardwareModifiers`、`EditorKeyCommands.commandFor(strokeOf)`
     查找、`repeatCount == 0 || command.repeatable`、
     `reportHardwareAction` + `barItemFor`/`barItemForKeyCode`、
     `Log.d` 的未处理键日志、非 DOWN 的 `releaseHardwareAction` 与
     返回式 `command != null || isEditorKey(...)` 全部保持不变；
     `host.session` 只在经 `performKeyCommand`/`performEditorKey`
     的路径上使用。
   - `performEditorKey`、`isArrowKey`、`isEditorKey`、`strokeOf`、
     `performKeyCommand`、`extendCaretBy`、`moveCaretToTarget`、
     `finishComposingForCaretMove` 逐字搬移；`performKeyCommand` 里
     `onSaveRequested` → `host.onSaveRequested()`，`clipboard.*`、
     `finishBarAction`、`moveCaretVertically` 走注入对象，`session.*`
     → `host.session.*`。
   - 修饰键镜像 region（`reportHardwareModifiers`、
     `resetHardwareModifiers`）与底栏高亮 region（
     `reportHardwareAction`、`releaseHardwareAction`、
     `resetHardwareAction`）整段搬移，`onHardwareModifiersChanged`/
     `onHardwareActionChanged` → host 回调。
6. 底栏动作逐字搬移（公开签名不变，视图保留一行委派）：
   `undoBarAction`、`redoBarAction`（`session.undo()/redo() == null`
   时返回 false 且**不**刷新）、`moveCaretHorizontalBarAction`、
   `moveCaretVerticalBarAction`、`insertTextBarAction`（空文本直接
   返回）、`insertTabBarAction`、`finishBarAction`（`editorInteraction`
   为真才 `host.onEditorInteraction()`，随后关菜单、刷新、上报选区）、
   `moveCaretVertically`（`deltaRows == 0`、`caretRow()` 为 null、
   目标行相等、`sliceForLine` 为 null、段缺失等提前返回点全保留）、
   `tabText`（`TabPolicy.text(layout.softTabs,
   layout.requestedTabWidth)`）。
7. 视图侧（顺序：`keyInput` 紧跟 `clipboard`，在 `pointerController`
   之前）：
   - 新增 `private val keyInput: EditorKeyInputController`，参数为
     `(this, layout, input, layoutController, scroll, selection,
     clipboard)`，显式标注类型。
   - 按 Q-T83-5 把 `pointerController` 的两个 lambda 换成
     `{ keyInput.finishComposingForCaretMove() }` 与
     `{ keyInput.resetHardwareModifiers() }`；`EditorPointerController`
     只在 KDoc 里改“临时接缝”的措辞。
   - 11 个 `internal fun`（`commitText` … `handleImeKeyEvent`，
     含 `byteOffsetForUtf16`）改成 1–3 行委派，签名与可见性不变。
   - 6 个公开 `*BarAction` 改成一行委派。
   - `onKeyDown`/`onKeyUp` 改成
     `keyInput.onKeyDown(event) || super.onKeyDown(keyCode, event)`
     （`onKeyUp` 同理）；`||` 的短路顺序等价于今天的写法。
   - `onCreateInputConnection` 改成 3 行：调
     `keyInput.configureEditorInfo(outAttrs)`，返回
     `EditorInputConnection(this)`。
   - 删除 17 个 `private fun`：`performEditorKey`、`isArrowKey`、
     `isEditorKey`、`handleHardwareKey`、`strokeOf`、
     `performKeyCommand`、`extendCaretBy`、`moveCaretToTarget`、
     `finishComposingForCaretMove`、`reportHardwareModifiers`、
     `resetHardwareModifiers`、`reportHardwareAction`、
     `releaseHardwareAction`、`resetHardwareAction`、
     `moveCaretVertically`、`finishBarAction`、`tabText`；删除两个
     `// region` 标记；删除不再使用的 import
     （`android.text.InputType`、`android.util.Log`；`KeyEvent`、
     `EditorInfo`、`InputConnection`、`InputMethodManager` 仍在视图）。
   - `onCheckIsTextEditor`、`showKeyboard`、`openSoftKeyboard`、
     `updateImeSelection` **原样保留**（host 实现，Q-T82-3）。
8. 本任务单与 `backlog.md` 的 T-0083 行：补任务单文件名、实现分支、
   Q 结论与事实修正。

### 不包含

- 不改 `EditorInputConnection.kt`（Q-T83-1）；不改
  `EditorInputHandler.kt`、`EditorKeyCommands.kt`、`EditorViewHost.kt`、
  `EditorSelectionController.kt`、`EditorScrollController.kt`、
  `EditorClipboardController.kt`。
- 不搬 `onDocumentOpened`/`showDocument`/`rebindSession`
  （`input.inputHandler` 的替换点）、`applySettings` 等 T-0084 范围；
  不改 `isComposingForTest`、`EditorViewport.isComposing`、`commitComposition`、
  `abandonComposition` 的现有实现（T-0084/T-0085）。
- 不修 T-0073（IME 复制/粘贴/全选/剪贴按钮）；不改
  `performContextMenuAction` 路径与 `sendKeyEvent` 语义。
- 不改 `ui/`、`state/`、`platform/`、`app/src/test`、
  `app/src/androidTest`；不新增测试文件（延续 T-0076…T-0082；假
  host 单测仍见 §4.8 “测试欠账”）。
- 不改行为，逐条保持（V9 核对）：
  1. `commitText`：先上报交互，再改文档，然后刷新、上报选区、关菜单。
  2. `setComposingText`：不调 `notifySelectionChanged`。
  3. `finishComposingText`：不调 `onEditorInteraction`。
  4. `deleteSurroundingText*`：不关菜单；选区删除仍是一个撤销步。
  5. `textBefore/AfterCursor`：夹取 `0..65536`，无副作用。
  6. `selectedTextForIme`：空选区或超过 1 MiB 返回 `null`。
  7. `setSelectionFromIme`：组合中先结束组合；刷新用默认
     `followCaret`（不带 `false`）；返回 true。
  8. `byteOffsetForUtf16`：光标短路、窗口夹取、负数夹到 0。
  9. `handleImeKeyEvent` 与 `onKeyDown` 共用 `handleHardwareKey`，
     `viaIme` 只影响日志。
  10. `handleHardwareKey`：`inputSuppressed` 时返回 false 且无副作用；
      DOWN 命中命令 → 执行 + 高亮 + true；否则命中编辑键 → 高亮 +
      true；都不命中 → `Log.d` + false；非 DOWN → 释放高亮并返回
      `command != null || isEditorKey`。
  11. 方向键组合中先结束组合（K11），下一次输入开新撤销组。
  12. `performEditorKey`：回车插入 `"\n"`；DEL/FORWARD_DEL 删前后；
     ←/→ 按字符；↑/↓ 在软换行时走 `moveCaretVertically`，否则
     `moveVertical`；处理成功才上报交互、关菜单、刷新、上报选区。
  13. `performKeyCommand`：撤销/重做先结束组合，`changed == false`
     只上报交互不刷新；粘贴走剪贴板控制器；全选用 `byteLength()`
     不读正文；`Shift+方向`用 `anchorForExtension()` 固定锚点。
  14. `reportHardwareModifiers` 去重后才回调；重置先清底栏高亮再清零
     Ctrl/Shift；未映射按键的高亮保持（不误清方向键）。
  15. 底栏：撤销/重做无变化返回 false 且不刷新；插入空文本直接返回；
     Tab 与硬件 Tab 插入同一串字符（ADR-0007 的 `TabPolicy`）。
  16. `moveCaretVertically`：`deltaRows == 0` 与各提前返回点都不刷新；
     目标行夹取；`extend` 用锚点，否则 `moveCursor`；结束时
     `finishBarAction(true)`。
  17. `finishBarAction`：`editorInteraction` 为真才上报；随后关菜单、
     刷新、上报选区，顺序不变。
  18. `inputSuppressed` 语义（T-0049）与 T-0082 的抑制路径不变。
  19. `showKeyboard`/`openSoftKeyboard`/`updateImeSelection` 的行为与
     调用点不变；`keyboardShowCount` 仍只在 `openSoftKeyboard` 自增。
  20. `super` 只为“分发器返回 false”的键运行，且只运行一次。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`EditorKeyCommandsTest`（10 例）、`EditorInputHandlerTest`
    （26 例）、`ImeVisibilityTest`（4 例）、`MouseInputTest`
    （19 例）；全套 ≥ **535** 例（T-0082 基线，本任务不增测试）。
  - 仪器（Q32：无设备，只编译）：`EditorKeyboardInstrumentedTest`
    （19 例）、`BottomActionBarInstrumentedTest`（9 例）、
    `EditorSelectionInstrumentedTest`（29 例）、
    `EditorTabSwitchInstrumentedTest`（4 例）、
    `SoftWrapInstrumentedTest`（8 例）。
- 人工核对：`git diff -w` 逐 hunk 确认没有函数体改写（只允许新文件、
  字段与委派、接收者替换、`super` 回退、region 与成员删除、import
  删除）。
- 性能：不新增基准；键盘路径没有新增分配、FFI 或跨线程。

## 待确认/已确认

- [x] **Q-T83-1 `EditorInputConnection` 与 11 个视图入口**：
  - 背景：`EditorInputConnection` 继承 `BaseInputConnection`，构造时
    必须拿到一个 `View`，而 `BaseInputConnection` 的方法都转发给它；
    仪器测试又直接调用 `view.commitText`、`view.setComposingText`、
    `view.handleImeKeyEvent`、`view.selectedTextForIme`、
    `view.setSelectionFromIme`。
  - 推荐：**保留** `EditorView` 的 11 个 `internal fun`（含
    `byteOffsetForUtf16`）作为 1–3 行委派，签名不变；
    `EditorInputConnection.kt` 一行不改，仍收 `EditorView`。这样平台
    与测试都不受影响，`EditorView` 只多 11 个委派。备选：引入
    `EditorImeTarget` 接口并让连接持有 `(View, 接口)`，会动
    `EditorInputConnection.kt` 且测试仍要视图入口，故不推荐。

- [x] **Q-T83-2 `onKeyDown`/`onKeyUp` 的 `super` 回退**：
  - 背景：今天是 `handleHardwareKey(event, false) || super.onKeyDown(
    keyCode, event)`；控制器不是 `View`，不能调 `super`。
  - 推荐：控制器保留返回 `Boolean` 的 `onKeyDown(event)`/
    `onKeyUp(event)`，视图写成
    `keyInput.onKeyDown(event) || super.onKeyDown(keyCode, event)`。
    `||` 只在左侧为 false 时求值右侧，调用顺序与今天完全一致，
    因此不需要 T-0082 的 `Boolean?` 协议（那里的 `super` 分散在函数
    中部）。

- [x] **Q-T83-3 `onCreateInputConnection` 的边界**：
  - 背景：填充 `EditorInfo` 需要选区的 UTF-16 端点，构造连接又需要
    `View`；控制器不能碰 `View`。
  - 推荐：控制器提供 `fun configureEditorInfo(outAttrs: EditorInfo)`
    （四行属性 + `selection.selectionUtf16()`），视图
    `onCreateInputConnection` 保留 3 行并返回
    `EditorInputConnection(this)`。`outAttrs.initialSel*` 的值与今天
    逐字节一致。

- [x] **Q-T83-4 `inputHandler` 的读取来源**：
  - 背景：今天是 `input.inputHandler`（可变持有者字段）；
    `EditorViewHost.inputHandler` 是同一对象的只读视图，T-0084 的
    `rebindSession` 会整体替换它。
  - 推荐：控制器一律读 `host.inputHandler`（每次现读、不缓存）；
    只有修饰键/抑制标志用注入的 `input`。这样 T-0084 搬
    `rebindSession` 后控制器无需改动。

- [x] **Q-T83-5 T-0082 的两个临时 lambda 接缝**：
  - 背景：`EditorPointerController` 收 `finishComposition` 与
    `resetHardwareState` 两个 lambda（Q-T82-5），KDoc 写明由本任务
    换成控制器方法。
  - 推荐：只改视图构造处，传
    `{ keyInput.finishComposingForCaretMove() }` 与
    `{ keyInput.resetHardwareModifiers() }`；`EditorPointerController`
    的构造参数与逻辑不动，仅改两处 KDoc 措辞（“临时接缝”去掉）。
    备选：改指针控制器直接收 `EditorKeyInputController`，会在
    T-0082 已验收的文件里引入新依赖，不推荐。

- [x] **Q-T83-6 本任务搬迁量约 420 行，是否拆分**：
  - 背景：`conventions.md` §1 建议单个任务 ≤ 约 400 行有效改动，
    而 §4.8 把 IME 桥、硬件键与底栏动作定为同一个第十步。
  - 推荐：**不拆分**。三者共用 `handleHardwareKey` →
    `performKeyCommand`/`finishBarAction` 这一条刷新路径，拆开会让
    `finishComposingForCaretMove`/`finishBarAction`/`tabText` 二次搬迁，
    并让 `EditorInputState` 的修饰键标志跨两个任务；T-0082 也以 482 行
    新文件单任务完成。若人类要求拆分，顺序为 10a（IME 桥 + 视图
    委派 + 两个 lambda 收口）、10b（硬件键、快捷键、底栏动作）。

## 验收标准

- [x] **V1** 新增 `editor/EditorKeyInputController.kt`：
  `internal class`，构造签名与范围 §2 一致；KDoc 含“单位/线程/状态
  所有权/边界”四项；`rg -n 'import android.view.View'`、
  `rg -n 'InputMethodManager'`、`rg -P 'EditorView(?!Host)'` 无命中。
- [x] **V2** 17 个 `private fun` 与两个 region 从视图消失：
  `rg -n 'handleHardwareKey|performKeyCommand|reportHardwareAction'`
  在视图无命中；`performEditorKey|isArrowKey|isEditorKey|strokeOf`、
  `extendCaretBy|moveCaretToTarget|finishComposingForCaretMove`、
  `reportHardwareModifiers|resetHardwareModifiers`、
  `releaseHardwareAction|resetHardwareAction|moveCaretVertically|
  finishBarAction|tabText` 同样无命中。
- [x] **V3** 指标（实测写入交接记录）：基线 `B` = **1484** 行；本任务
  后 `EditorView.kt` ≤ `B − 350`（预计 1010–1110 行）；`private fun`
  = **3**（`openSoftKeyboard`、`isRowDrawn`、`requestWrapColumnsIfNeeded`）；
  `override fun` = **23**、`override val` = **20**、`ForTest` = **32**
  与基线相同；新控制器约 **470–560** 行（含四段 KDoc）。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、
  `keyInput` 字段与两个 lambda 实参、11 个 IME 委派、6 个
  `*BarAction` 委派、`onKeyDown`/`onKeyUp` 的 `||` 委派、
  `onCreateInputConnection` 三行、17 个 `private fun` 与两个 region
  删除、`InputType`/`Log` import 删除、`EditorPointerController` 的
  KDoc 措辞（Q-T83-5）；不存在条件/顺序/注释改写。
- [x] **V5** 下列路径在 `git diff --stat` 中为空：
  `app/src/test`、`app/src/androidTest`、
  `app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`；且
  `EditorInputConnection.kt`、`EditorInputHandler.kt`、
  `EditorKeyCommands.kt`、`EditorViewHost.kt`、
  `EditorSelectionController.kt`、`EditorScrollController.kt`、
  `EditorClipboardController.kt` 无改动；
  `EditorPointerController.kt` 只允许 KDoc 改动。
- [x] **V6** 下列命令全部 `BUILD SUCCESSFUL`，命令与结果摘要写入
  “交接记录”：`./gradlew --offline :app:ktlintCheck`、
  `./gradlew --offline :app:assembleDebug`、
  `./gradlew --offline :app:testDebugUnitTest`、
  `./gradlew --offline :app:compileDebugAndroidTestKotlin`。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0
  errors、0 skipped，且 `EditorKeyCommandsTest` 10 例、
  `EditorInputHandlerTest` 26 例在报告中且通过。
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorKeyInputController (T-0083)`；
  在 `refactor/t83-editor-key-input` 上；无 `CHANGELOG.md` 改动。
- [x] **V9** “不改行为”20 条逐条核对并记录（核对结论写入“实现记录”）。
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 重测 `EditorView.kt` 行数、`private fun`、`override` 与 `ForTest`
   数，把基线 `B` 写进任务单；确认行号表（`2f9f5ea` 之后是否有插入）。
2. 读 `EditorView.kt` 的 276–762、807–898、1319 与
   `EditorInputState`/`EditorKeyCommands`/`EditorViewHost`，落实
   接收者替换表。
3. 新建 `EditorKeyInputController.kt`：先搬 IME 桥 11 个方法 +
   `configureEditorInfo`，再搬 `handleHardwareKey` 一链，最后搬
   修饰键/底栏高亮与底栏动作；KDoc 四段一次写全。
4. 视图接 `keyInput` 字段与委派，删除 17 个 `private fun`、两个
   region 与两个 import；按 Q-T83-5 改两个 lambda 实参。
5. 编译并跑 `ktlint`；`git diff -w` 自查 hunk，核对 V2–V5 与 V9。
6. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
7. 更新本任务单、`backlog.md` 的 T-0083 行（任务单、分支、Q 结论），
   写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只
  要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  实测（2026-12-13）：`adb devices` 输出 “List of devices attached”
  后为空。
- 上游 T-0080/T-0081/T-0082 均已合并；Q-T83-1…Q-T83-6 已确认
  （`474a9fa`），无依赖阻塞。

## 实现记录

### 1. 变更清单（实测）

| 文件 | 变化 |
|---|---|
| `editor/EditorKeyInputController.kt` | 新增 **562** 行：KDoc 四段（单位/线程/状态所有权/边界）、`configureEditorInfo`、IME 桥 11 个方法、硬件键 16 个方法（`onKeyDown`/`onKeyUp`/`performEditorKey`/`isArrowKey`/`isEditorKey`/`handleHardwareKey`/`strokeOf`/`performKeyCommand`/`extendCaretBy`/`moveCaretToTarget`/`finishComposingForCaretMove`/`reportHardwareModifiers`/`resetHardwareModifiers`/`reportHardwareAction`/`releaseHardwareAction`/`resetHardwareAction`）、底栏 8 个方法、`tabText` |
| `editor/EditorView.kt` | **1484 → 1110** 行（−374）；新增 `keyInput` 字段（紧跟 `clipboard`）与两个 lambda 实参；`onCreateInputConnection` 改 3 行；11 个 IME `internal fun`、6 个 `*BarAction`、`onKeyDown`/`onKeyUp` 改委派；删 17 个 `private fun`、两个 region 与 `InputType`/`Log` import |
| `editor/EditorPointerController.kt` | 仅 KDoc：去掉“临时接缝”措辞，构造参数与逻辑不变（Q-T83-5） |

`git diff --stat`：2 files changed, 46 insertions(+), 420 deletions(-)；
新文件 562 行不计入。

指标核对（V3）：`EditorView.kt` **1110** 行（基线 1484，−374，阈值 ≤ 1134，
落在计划的 1010–1110 内）；`private fun` **3**（`openSoftKeyboard`、`isRowDrawn`、
`requestWrapColumnsIfNeeded`）；`override fun` **23**、
`override val` **20**、`ForTest` **32**（与基线相同）；新控制器
**562** 行（略超预估的 470–560，多出的 2 行来自 KDoc 换行）。

### 2. V9 “不改行为” 20 条核对

逐条对照 `git diff -w` 与控制器文件，结论全部一致：

1. **`commitText`**：`host.onEditorInteraction()` →
   `host.inputHandler.commitText` → `scroll.refreshViewport()` →
   `selection.notifySelectionChanged()` →
   `clipboard.dismissSelectionMenu()`，顺序与条件未变。
2. **`setComposingText`**：同样的开头与刷新，但不调
   `notifySelectionChanged`。
3. **`finishComposingText`**：不调 `onEditorInteraction`，只结束组合 +
   `scroll.refreshViewport()`。
4. **`deleteSurroundingText*`**：仍先上报交互再删，刷新后上报选区，
   **不**关菜单。
5. **`textBefore/AfterCursor`**：仍 `coerceIn(0, MAX_CONTEXT_UNITS)`，
   无副作用。
6. **`selectedTextForIme`**：空选区或 `byteCount > 1 MiB` 返回 `null`，
   否则 `selectedText(...).ifEmpty { null }`。
7. **`setSelectionFromIme`**：组合中先结束组合 → 两端
   `byteOffsetForUtf16` → `setSelection` → 关菜单 → 默认
   `followCaret` 刷新 → 上报选区，返回 true。
8. **`byteOffsetForUtf16`**：光标短路、1 MiB 窗口夹取、负数
   `coerceAtLeast(0)` 与 `Utf8Offsets.utf8Length` 全部原样。
9. **统一分发**：`handleImeKeyEvent` 与 `onKeyDown` 都进
   `handleHardwareKey`，`viaIme` 只影响未处理键日志。
10. **`handleHardwareKey`**：`inputSuppressed` 早退返回 false 且无副作用；
    DOWN 命中命令 → 执行 + 高亮 + true（`repeatCount == 0 ||
    command.repeatable` 不变）；否则命中编辑键 → 高亮 + true；都不命中
    → `Log.d` + false；非 DOWN → `releaseHardwareAction` 并返回
    `command != null || isEditorKey(...)`。
11. **K11**：方向键与编辑键移动前先结束组合（`performEditorKey` 首段、
    `finishComposingForCaretMove` 未改）。
12. **`performEditorKey`**：回车插入 `"\n"`、DEL/FORWARD_DEL、←/→
    按字符、↑/↓ 软换行走 `moveCaretVertically` 否则 `moveVertical`；
    命中后统一上报交互、关菜单、刷新、上报选区。
13. **`performKeyCommand`**：撤销/重做先结束组合，无变化只上报交互；
    粘贴走剪贴板控制器；全选用 `byteLength()`；`Shift+方向` 用
    `anchorForExtension()`。
14. **修饰键镜像**：`reportHardwareModifiers` 去重后才回调；
    `resetHardwareModifiers` 先清底栏高亮再清零 Ctrl/Shift；未映射按键
    不改当前高亮。
15. **底栏**：撤销/重做无变化返回 false 且不刷新；插入空文本直接返回；
    Tab 与硬件 Tab 走同一个 `TabPolicy.text`。
16. **`moveCaretVertically`**：`deltaRows == 0`、`caretRow()`/切片/段
    缺失等提前返回点都不刷新；目标行夹取；`extend` 用锚点，否则
    `moveCursor`；结束 `finishBarAction(true)`。
17. **`finishBarAction`**：`editorInteraction` 为真才上报，随后关菜单、
    刷新、上报选区，顺序不变。
18. **`inputSuppressed`**：语义不变（T-0049），抑制时所有键盘路径无副作用。
19. **键盘可见性**：`showKeyboard`/`openSoftKeyboard`/`updateImeSelection`
    原样留在视图；`keyboardShowCount` 仍只在 `openSoftKeyboard` 自增。
20. **`super` 回退**：视图 `keyInput.onKeyDown(event) ||
    super.onKeyDown(...)`，只对分发器返回 false 的键运行一次，顺序与
    原实现一致。

### 3. Q 结论落地校正

- **Q-T83-1**：11 个 `internal fun`（含 `byteOffsetForUtf16`）全部保留为
  1–3 行委派，`EditorInputConnection.kt` 一行未改。
- **Q-T83-2**：`super` 留在视图，`||` 短路顺序与原实现一致，未引入
  `Boolean?` 协议。
- **Q-T83-3**：`configureEditorInfo` 写四个属性；常量改用
  `EditorInfo.TYPE_CLASS_TEXT`/`TYPE_TEXT_FLAG_MULTI_LINE`（与
  `InputType` 同值、继承自同一类），因此视图可删 `InputType` import。
- **Q-T83-4**：控制器每次现读 `host.inputHandler`，不缓存；`input`
  只用于修饰键/高亮去重与 `inputSuppressed`。
- **Q-T83-5**：两个 lambda 实参改为
  `{ keyInput.finishComposingForCaretMove() }` /
  `{ keyInput.resetHardwareModifiers() }`；`EditorPointerController` 只改
  KDoc 三处措辞。
- **Q-T83-6**：未拆分；新增控制器 562 行、视图净减 374 行。
- 与发起时描述的差异：`finishComposingForCaretMove` 与
  `resetHardwareModifiers` 在控制器内是 `fun`（`internal class` 内等价
  internal），因为视图的两个 lambda 要调用它们；其余搬移方法保持
  `private`。

### 4. 未做（按范围）

不搬 `onDocumentOpened`/`showDocument`/`rebindSession`/`applySettings`/
组合提交（T-0084）；不改 `EditorInputConnection`、`EditorInputHandler`、
`EditorKeyCommands`、`EditorViewHost`、选区/滚动/剪贴板控制器；不修
T-0073；不新增测试文件；不改 Rust/FFI、不新增依赖。

## 交接记录

- 日期：2026-12-13 17:4x（实现）
- 分支与提交：`refactor/t83-editor-key-input`，单个提交
  `refactor(editor): extract the EditorKeyInputController (T-0083)`，
  作者 `--author 'deepseek-v4p1-flash-1017'`
- 已完成：V1–V10；Q-T83-1…Q-T83-6 全部按结论落地；新增
  `EditorKeyInputController.kt`；视图 11 个 IME 入口、6 个 `*BarAction`、
  `onKeyDown`/`onKeyUp` 改委派，17 个 `private fun` + 两个 region 删除；
  `backlog.md` 的 T-0083 行补实现记录。
- 指标（实测）：见“实现记录” 1；`EditorView.kt` **1110** 行、
  `private fun` **3**、`override fun` **23**、`override val` **20**、
  `ForTest` **32**；`EditorKeyInputController.kt` **562** 行。
- 测试结果（实际运行）：
  - `./gradlew --offline :app:ktlintCheck` → `BUILD SUCCESSFUL in 24s`
    （首次发现 3 个 ktlint 违规并已修正）。
  - `./gradlew --offline :app:assembleDebug` → `BUILD SUCCESSFUL in 24s`
  - `./gradlew --offline :app:testDebugUnitTest` → `BUILD SUCCESSFUL in 16s`；
    54 个 XML / **535 用例 / 0 failures / 0 errors / 0 skipped**；
    `EditorKeyCommandsTest` 10 例、`EditorInputHandlerTest` 26 例在报告中
    且通过。
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin` →
    `BUILD SUCCESSFUL in 11s`
  - 最后的 KDoc-only 变更后复跑四条命令：`BUILD SUCCESSFUL in 24s`
    （`ktlintCheck` 重新执行，其余任务 UP-TO-DATE，字节码未变）。
  - 仪器测试：`adb devices` 输出 “List of devices attached” 后为空，按
    Q32 未执行，不声称通过。
- 未完成：独立审查；设备可用时补跑
  `EditorKeyboardInstrumentedTest`（19 例）、
  `BottomActionBarInstrumentedTest`（9 例）、
  `EditorSelectionInstrumentedTest`（29 例）、
  `EditorTabSwitchInstrumentedTest`（4 例）、`SoftWrapInstrumentedTest`
  （8 例）。
- 下一步建议：T-0084 搬 `onDocumentOpened`/`rebindSession` 时，把直接
  访问 `input.inputHandler` 的点改走文档绑定控制器；本控制器不缓存
  handler（Q-T83-4），换绑后自动读到新的 `host.inputHandler`。
