# 任务：指针输入控制器 `EditorPointerController`（重构 9/12）

- **ID**：T-0082
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Review（实现完成，V1–V8 通过；V9 见“实现记录”，V10 记录 Q32）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t82-editor-pointer`（实现分支）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorPointerController.kt`；改 `EditorView.kt`；
  按 Q-T82-2 改 `EditorViewHost.kt`；按 Q-T82-4 只给
  `EditorSelectionController.kt` 增加一个方法；按 Q-T82-6 只给
  `EditorScrollController.kt` 增加 `fling`）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）、
T-0077（渲染器）、T-0078（命中测试）、T-0079（滚动控制器）与 T-0080
（选区控制器）已完成并合并到 `main`；T-0081（剪贴板与浮动菜单控制器）
已起草并确认，尚未实现。

当前 `main`（`115173d`）实测：`EditorView.kt` **1999 行**、
`private fun` **37**、`override fun` **28**、`override val` **19**、
`internal fun …ForTest` **32**；`EditorSelectionController.kt` 596 行、
`EditorScrollController.kt` 362 行、`EditorViewHost.kt` 205 行。
T-0081 的验收要求把视图压到 ≤ **1850** 行、`private fun` = **27**；
本任务的分母以 T-0081 合并后的实测为准。

实现前在 `refactor/t82-editor-pointer`（基于 T-0081 合并后的
`c6d27e4`）重测的基线：`EditorView.kt` **1825 行**、`private fun`
**27**、`override fun` **28**、`override val` **19**、`ForTest` **32**、
`EditorSelectionController.kt` 596 行、`EditorScrollController.kt`
362 行、`EditorViewHost.kt` 208 行。下文行号仍以任务单起草时的
`115173d` 为参考。

本任务搬第九个控制器：全部指针输入链路（触摸、鼠标、滚轮）、手势检测器
接线、焦点/窗口焦点/挂载/卸载，以及软键盘可见性判断。搬出的块：

| 成员 | 当前行号 | 说明 |
|---|---|---|
| `gestureDetector` | 233–305 | 字段与回调（`init` 清双击监听） |
| `onTouchEvent` | 739–803 | 鼠标优先、滚动条/手柄优先级、拖拽路由、手势转发 |
| `performClick` | 805–808 | 平台点击反馈（见 Q-T82-3） |
| `onGenericMotionEvent` | 818–843 | 鼠标滚轮（`ACTION_SCROLL`） |
| `handleMouseEvent` | 857–905 | 鼠标按键分类与按下/移动/抬起路由 |
| `isShiftHeld` | 907 | `metaState` 的 Shift |
| `beginMousePress` | 917–948 | 左键：焦点、IME、锚点、拖拽起点 |
| `showContextMenuAt` | 957–992 | 右键：选区/光标处理；菜单块已归 T-0081 |
| `isInsideSelection` | 994–999 | 闭区间命中 |
| `onFocusChanged` | 1007–1022 | 获得焦点开键盘；失焦关菜单、重置硬件态 |
| `setInputSuppressed` | 1031–1044 | T-0049 的输入抑制 |
| `onWindowFocusChanged` | 1046–1057 | 记录/恢复窗口失焦时的键盘状态 |
| `isKeyboardVisible` | 1060–1064 | 可见窗口帧判断 |
| `onAttachedToWindow` | 1066–1074 | 重建后取焦点并开键盘 |
| `onDetachedFromWindow` | 1076–1082 | 关菜单、停边缘滚动、清鼠标键 |

`showKeyboard`（1084）与 `openSoftKeyboard`（1086–1091）**留在视图**：
它们是 `EditorViewHost.showKeyboard` 的实现，控制器调用 host 即可
（Q-T82-3）。行号以 `main` 为准；T-0081 会在 225 附近插入字段，合并后
整体下移约 10 行，实现前需重测。

这条链是触摸与鼠标的唯一入口：`onTouchEvent` 调选区控制器（手柄命中、
拖动、双击/长按选词）、滚动控制器（滚动条拖动、内容滚动、fling）、
剪贴板控制器（菜单暂隐/重开/关闭）与命中测试；`onFocusChanged` 等
挂载路径同时驱动选区几何与 IME。测试钩子（`keyboardShowCountForTest`、
`recordKeyboardAtWindowFocusLossForTest`）读的字段仍在
`EditorInputState`，签名不变。

- 上游：T-0080 的 `EditorSelectionController`（`handleAt`、
  `beginHandleDrag`、`trackSelectionDrag`、`finishSelectionDrag`、
  `handleDoubleTap`、`handleLongPress`、`moveCaretTo`、
  `refreshSelectionVisual`、`notifySelectionChanged`、
  `stopEdgeAutoScroll`、`rebuildSelectionVisuals`、`syncFromSession`）；
  T-0079 的 `EditorScrollController`（`handleScrollBarTouch`、
  `beginScrollBarDrag`、`scrollContentBy`、`refreshViewport`、
  `advanceFling`、`maxScrollX`/`maxScrollY`，按 Q-T82-6 收进 `fling`）；
  T-0078 的 `EditorHitTester.byteOffsetAt`；T-0081 的
  `EditorClipboardController`（`dismissSelectionMenu`、
  `hideSelectionMenuForScroll`、`showPendingSelectionMenu`、
  `showContextMenuAt`）；`MouseInput`、`DoubleTapDetector`、
  `ImeVisibility`、纯函数 `dp(value, density)`。
- 下游：T-0083 搬 IME 桥与硬件键后，会把本任务的 IME 组合/硬件重置
  回调换成 `EditorKeyInputController` 的方法；T-0084 搬文档绑定与外观；
  T-0085 收尾（视图只剩 override、test hook 归位、收窄
  `EditorScrollController` 的可见性）。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数接收 `EditorViewHost`、状态持有者
  与其它控制器，**不接收** `View`/`EditorView`。

## 范围

### 包含

1. 新增
   `app/src/main/kotlin/com/hbcao/rcode/editor/EditorPointerController.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：`MotionEvent` 的 `x`/`y` 与当前代码一样是**视图本地像素**，
     不做屏幕坐标换算；滚轮轴值是平台原始轴值，经 `MouseInput.Wheel`
     按 `paint.lineHeight` 与 `dp(HORIZONTAL_NOTCH_DP, host.density)`
     换算；字节偏移是 UTF-8；`keyboardOpenAtWindowFocusLoss` 等是布尔
     标志，无单位。
   - **线程**：只在主线程；`GestureDetector`、`OverScroller`、
     `InputMethodManager` 状态都只在主线程；FFI 只经 `host.session`
     与协作控制器，全部同步，不新建线程、不让事件跨线程回流。
   - **状态所有权**：`EditorPointerState`、`EditorSelectionInteractionState`、
     `EditorInputState` 与 `EditorPaintState` 由视图创建并注入；本控制器
     写 `pointer.mouseButton`、经 `Wheel.consume` 写 `pointer.mouseWheel`、
     调用 `pointer.doubleTapDetector` 的 `onTap`/`reset`；`pointer.scroller`
     与 `pointer.scrollBarDragAxis` 只经 `scroll` 控制器操作。写
     `sel.selectionDrag`/`dragFixedByte`/`dragTouchX`/
     `dragTouchY`/`dragAutoScrollX`/`dragAutoScrollY`（拖拽起点，与今天
     相同），写 `input.inputSuppressed` 与
     `input.keyboardOpenAtWindowFocusLoss`；`input.keyboardShowCount`、
     `input.reported*` 与 `sel` 其它字段仍归视图/T-0083；不 new 状态、
     不替换持有者、不缓存 `host.session`。
   - **边界**：允许 import `android.view.MotionEvent`、
     `GestureDetector`、`KeyEvent`、`android.graphics.Rect`；不得 import
     `android.view.View`、不得引用 `EditorView`、不得持有
     `SelectionMenu`/`PopupWindow`；平台能力只经 `EditorViewHost`
     （`viewContext`、`widthPx`/`heightPx`、`paddingTopPx`/
     `paddingBottomPx`、`density`、`focused`、`hasWindowFocus`、
     `attachedToWindow`、`requestFocus`、`clearFocus`、`invalidate`、
     `postInvalidateOnAnimation`、`post`、`performClick`、
     `showKeyboard`、`getWindowVisibleDisplayFrame`、`session`、
     `inputHandler`）与注入的控制器获得。对外副作用仍是原样：焦点、
     键盘、菜单、滚动、选区与文档光标。
2. 推荐的构造签名（Q-T82-1…Q-T82-6 决定，先按此实现）：

   ```kotlin
   internal class EditorPointerController(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val sel: EditorSelectionInteractionState,
       private val pointer: EditorPointerState,
       private val input: EditorInputState,
       private val hitTester: EditorHitTester,
       private val scroll: EditorScrollController,
       private val selection: EditorSelectionController,
       private val clipboard: EditorClipboardController,
       private val finishComposition: () -> Unit,
       private val resetHardwareState: () -> Unit,
   )
   ```

   两个 lambda 是 T-0083 之前的临时接缝（Q-T82-5）：视图分别传
   `{ finishComposingForCaretMove() }` 与 `{ resetHardwareModifiers() }`。
3. `gestureDetector` 整块搬入控制器：字段与匿名
   `SimpleOnGestureListener` 逐字搬移，`context` → `host.viewContext`；
   `init { … setOnDoubleTapListener(null) }` 的注释与调用一起搬入控制器
   的 `init` 块。视图 `init` 删除这一行，其余（`isFocusable` 等）不动。
   回调接收者替换：
   - `performClick()` → `host.performClick()`
   - `isFocused` → `host.focused`
   - `requestFocus()` → `host.requestFocus()`（返回值仍不用）
   - `showKeyboard()` → `host.showKeyboard()`
   - `dismissSelectionMenu()` / `hideSelectionMenuForScroll()` /
     `showPendingSelectionMenu()` → `clipboard.*`
   - `selection.*` → `selection.*`（控制器参数，含 `handleDoubleTap`、
     `handleLongPress`、`moveCaretTo`）
   - `scroll.scrollContentBy` / `maxScrollX` / `maxScrollY` →
     `scroll.*`；按 Q-T82-6，`onFling` 的整段 scroller 调用改成
     `scroll.fling(velocityX, velocityY)`（Scroller 的取整、夹取与
     “内容跟随手指”的负号都在 `EditorScrollController.fling` 内）
   - `postInvalidateOnAnimation()` → `host.postInvalidateOnAnimation()`
     （只在 Q-T82-6 选备选、fling 留在控制器时出现）
4. 其余成员逐字搬移，只改接收者与 `super` 回退：
   - 接收者替换表同 §3；另加
     `resources.displayMetrics.heightPixels` → `host.displayHeightPx`
     （Q-T82-2），`getWindowVisibleDisplayFrame(frame)` →
     `host.getWindowVisibleDisplayFrame(frame)`，
     `dp(MouseInput.HORIZONTAL_NOTCH_DP)` →
     `dp(MouseInput.HORIZONTAL_NOTCH_DP, host.density)`，
     `session` → `host.session`，`input.inputHandler` →
     `host.inputHandler`，`selectionAnchorForExtension()` →
     `selection.anchorForExtension()`（Q-T82-4），
     `finishComposingForCaretMove()` → `finishComposition()`，
     `resetHardwareModifiers()` → `resetHardwareState()`。
   - `post { … }`（`onAttachedToWindow`）→ `host.post { … }`。
   - Q-T82-1：`onTouchEvent`、`onGenericMotionEvent` 与
     `handleMouseEvent` 的返回类型改为 `Boolean?`；原
     `super.onTouchEvent(event)` / `super.onGenericMotionEvent(event)`
     一律改成 `return null`。所有回退都在函数尾部，返回 `null` 前
     不写任何状态，视图用 `?:` 调 `super`。
   - 可见性：`onTouchEvent`、`onGenericMotionEvent`、`onFocusChanged`、
     `onWindowFocusChanged`、`onAttachedToWindow`、`onDetachedFromWindow`、
     `setInputSuppressed` 为模块内方法（视图 override 委派）；
     `handleMouseEvent`、`isShiftHeld`、`beginMousePress`、
     `showContextMenuAt`、`isInsideSelection`、`isKeyboardVisible`
     保持 `private`。不重排语句、不改条件、不改既有注释（只按上表
     换接收者）。
5. 视图侧（字段顺序见下，前向引用都在 lambda/方法体内）：
   - 在 `clipboard` 字段之后新增
     `private val pointerController: EditorPointerController`（显式标注
     类型），参数为
     `(this, paint, sel, pointer, input, hitTester, scroll, selection,
     clipboard, { finishComposingForCaretMove() },
     { resetHardwareModifiers() })`。
   - 28 个 `override fun` 中的 7 个改成 1–3 行委派：
     `onTouchEvent`/`onGenericMotionEvent` 用
     `pointerController.…(event) ?: super.…(event)`；
     `onFocusChanged`、`setInputSuppressed`、`onWindowFocusChanged`、
     `onAttachedToWindow`、`onDetachedFromWindow` 只转调控制器。
   - `performClick`、`showKeyboard`、`openSoftKeyboard` **原样保留**
     （Q-T82-3）；`computeScroll` 也在视图，不在本任务范围。
   - 删除 `gestureDetector` 字段与 `init` 里的
     `gestureDetector.setOnDoubleTapListener(null)`；删除
     `handleMouseEvent`、`isShiftHeld`、`beginMousePress`、
     `showContextMenuAt`、`isInsideSelection`、`isKeyboardVisible`
     六个 `private fun`（连同 `// region mouse input (T-0030)` 标记）；
     上述 7 个 override 只保留 1–3 行委派。删除因搬迁而不再使用的
     import（以编译与 `ktlint` 为准；`KeyEvent`、`MouseInput` 在视图
     其它地方仍有使用则保留）。
6. 按 Q-T82-2 给 `EditorViewHost` 增加 `val displayHeightPx: Int`
   （= `resources.displayMetrics.heightPixels`），KDoc 只写单位与用途；
   视图实现一行。按 Q-T82-4 给 `EditorSelectionController` 增加
   `fun anchorForExtension(): Int`，函数体就是今天的
   `selectionAnchorForExtension`；视图原私有方法删除。按 Q-T82-6 给
   `EditorScrollController` 增加 `fun fling(velocityX, velocityY)`，
   函数体就是今天 `onFling` 的 scroller 调用。
7. 本任务单与 `backlog.md` 的 T-0082/T-0083 行：补任务单文件名、
   实现分支、Q 结论与事实修正。

### 不包含

- 不搬 IME 桥（`onCreateInputConnection`、`commitText` 等）、
  `performEditorKey`、`handleHardwareKey`、`performKeyCommand`、
  `selectionAnchorForExtension` 的键盘调用路径、硬件修饰键镜像、
  底栏动作（T-0083）。本任务只保留两个临时 lambda 和
  `host.inputHandler`，T-0083 再换掉。
- 不搬 `onDocumentOpened`/`showDocument`/`rebindSession`/
  `applySettings`（T-0084）；不搬剪贴板与菜单内部（T-0081）。
- 不改 `EditorViewState.kt`、`EditorViewConstants.kt`、
  `EditorViewport.kt`、`EditorRenderer.kt`、`EditorHitTester.kt`、
  `EditorLayoutController.kt`、`SelectionMenu*.kt`、`MouseInput.kt`、
  `DoubleTapDetector.kt`；`EditorSelectionController.kt` 只加
  `anchorForExtension`，`EditorScrollController.kt` 只加 `fling`，
  `EditorViewHost.kt` 只加 `displayHeightPx`。
- 不改 `ui/`、`state/`、`platform/`；不改测试文件、不新增测试文件
  （延续 T-0076…T-0081；假 host 单测仍见 §4.8“测试欠账”）。
- 不改行为，逐字保持（V9 逐条核对）：
  1. 鼠标事件在触摸链之前分派，鼠标按键/拖动不进手势检测器。
  2. 滚动条拖动优先于手势；`ACTION_DOWN` 时可见手柄优先于滚动条宽
     触摸带。
  3. `ACTION_DOWN`：关菜单、停 fling、组合中则结束组合且不跟随
     光标；手柄命中则起拖并返回。
  4. `ACTION_MOVE`/`UP`/`CANCEL` 只在拖拽态路由给选区控制器。
  5. 手势检测器：`onDown` 返回 true；单点按先 `performClick`、
     必要时取焦点、开键盘、关菜单，再按 `DoubleTapDetector` 判断
     双击选词或移动光标；长按重置双击检测并选词；滚动重置双击检测、
     暂隐菜单、按距离滚动；fling 暂隐菜单、按 `-velocity` 与
     最大偏移启动 scroller 并请求下一帧重绘。
  6. `performClick` 先 `super.performClick()` 再返回 true。
  7. 滚轮：只处理鼠标 + `ACTION_SCROLL`；经 `Wheel.consume`
     （Shift 横滚、`paint.lineHeight`、48dp 横步长）；非零时停 fling、
     关菜单、滚动并 `postInvalidateOnAnimation`；始终返回 true。
  8. 左键按下：`performClick`、取焦点、开键盘、关菜单、停 fling、
     重置双击检测、停边缘自动滚动、组合中结束组合、命中有字节才继续、
     Shift 用扩展锚点、`setSelection`/`moveCursor`、同步选区、写拖拽
     起点、`refreshSelectionVisual(followCaret = true)`、
     `notifySelectionChanged()`。
  9. 右键：`width`/`height` 为 0 或未挂载直接返回；停 fling；命中点
     不在选区内则结束组合、移动光标、同步、刷新（不跟随）；随后
     `notifySelectionChanged`、`copyEnabled = !selection.isEmpty`、调
     T-0081 的 `clipboard.showContextMenuAt(x, y, copyEnabled)`。
  10. `isInsideSelection` 用 `startByte..endByte` 闭区间。
  11. 失焦：关菜单、重置硬件态；无论得失焦都重建手柄并 `invalidate`；
     获得焦点开键盘。
  12. `setInputSuppressed`：同值提前返回；解除抑制时先确保焦点（标志
     仍为 true，避免 `onFocusChanged` 弹键盘）再清零；抑制时置位、
     已聚焦则 `clearFocus`、关菜单、重置硬件态。
  13. 窗口失焦记录 `isKeyboardVisible()`；重新获得时消费标志并只在
     原为 true 时开键盘。
  14. `onAttachedToWindow` 用 `post`：输入被抑制则不动，否则取焦点并
     开键盘；`super` 先调。
  15. `onDetachedFromWindow`：关菜单、停边缘自动滚动、鼠标键置
     `NONE`、重置硬件态，最后 `super`。
  16. 未处理事件仍回到 `View.super`（Q-T82-1 的 `null` 协议）。
  17. `showKeyboard` 的守卫（抑制/未聚焦）、计数与
     `SHOW_IMPLICIT` 不变；`isKeyboardVisible` 仍用可见窗口帧比较。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`ImeVisibilityTest`（4 例）、`MouseInputTest`（19 例）、
    `DoubleTapDetectorTest`、`EditorScrollGeometryTest`、
    `SelectionMenuGeometryTest`（14 例）；全套 ≥ **535** 例（T-0080
    基线，T-0081 不增测试）。
  - 仪器（Q32：无设备，只编译）：`EditorTouchInstrumentedTest`
    （13 例：点按定位、滚动偏移、拖拽不移动光标、滚动条拖动、滚动
    不取焦点而点按取焦点等）、`EditorMouseInstrumentedTest`（20 例：
    左键/拖动/Shift 点击、右键三态、滚轮三行/分数轴/Shift 横滚/
    边界、边缘自动滚动）。
- 人工核对：`git diff -w` 逐 hunk 确认没有函数体改写（只允许新文件、
  字段与委派、接收者替换、`null` 回退、三个 Q 决定的小改动、region
  与成员删除、import 删除）。
- 性能：不新增基准；手势链路没有新增分配、FFI 或跨线程。设备可用时
  可记录一次“点按 → 拖动 → fling”的帧时间写进交接记录，不作验收项。

## 待确认/已确认

- [x] **Q-T82-1 未处理事件如何回到 `View.super`**：
  - 背景：`handleMouseEvent` 有 3 处、`onGenericMotionEvent` 有 1 处
    `super` 调用；`onTouchEvent` 把鼠标事件原样交给
    `handleMouseEvent`，所以三个函数的返回类型都要放宽。控制器不是
    `View`，不能直接调 `super`。
  - 控制器对这两个入口返回 `Boolean?`，`null` 表示“未处理、请
    调 super”；视图写成
    `pointerController.onTouchEvent(event) ?: super.onTouchEvent(event)`
    （`onGenericMotionEvent` 同理）。已核对所有 `super` 都在返回值
    尾部、返回前无状态写入，因此语义等价，且无需把 `MotionEvent`
    加进 `EditorViewHost`。

- [x] **Q-T82-2 `isKeyboardVisible` 需要的显示高度**：
  - 背景：判断用 `resources.displayMetrics.heightPixels`；host 只有
    `density` 与 `getWindowVisibleDisplayFrame`，拿不到显示高度。
  - `EditorViewHost` 增加 `val displayHeightPx: Int`
    （视图实现 `resources.displayMetrics.heightPixels`），与
    `density` 同源；`ImeVisibility.isVisible` 保持纯函数。

- [x] **Q-T82-3 `performClick` 与 `showKeyboard` 的 host 实现边界**：
  - 背景：两者今天都是视图 override，且 host 接口同名成员由视图实现。
    控制器若调用 `host.performClick()` / `host.showKeyboard()`，而视图
    override 又委派给控制器，就会无限递归。
  - 视图的 `performClick`（`super.performClick()` + true）、
    `showKeyboard`（`= openSoftKeyboard()`）与 `openSoftKeyboard`
    **保持原样**，不委派；它们就是 host 实现。控制器的点击反馈与开
    键盘一律调 `host.performClick()` / `host.showKeyboard()`。

- [x] **Q-T82-4 `selectionAnchorForExtension` 的归属**：
  - 背景：`beginMousePress` 的 Shift 分支需要它，T-0083 的键盘扩展也
    需要它；它只读 `host.session` 的选区与光标，是选区语义。
  - 本任务把它搬进 `EditorSelectionController` 作为
    `fun anchorForExtension(): Int`（7 行、逐字搬移），视图删除原
    `private fun`；T-0083 直接复用。这是对 §4.8/T-0083 原计划的小
    修正，需在 `backlog.md` 同步。

- [x] **Q-T82-5 IME 组合结束与硬件重置的接缝**：
  - 背景：`beginMousePress`/`showContextMenuAt` 调
    `finishComposingForCaretMove()`，失焦/抑制/卸载调
    `resetHardwareModifiers()`；两者都属于 T-0083 的键盘/IME 范围，
    但 T-0083 在本任务之后。
  - 控制器构造参数接收
    `finishComposition: () -> Unit` 与 `resetHardwareState: () -> Unit`，
    视图分别传现有私有方法；T-0083 落地后把两个 lambda 换成
    `EditorKeyInputController` 的方法，不动控制器其余部分。KDoc 标明
    这是临时接缝。

- [x] **Q-T82-6 `onFling` 与 `maxScrollX`/`maxScrollY`**：
  - 背景：`onFling` 搬进控制器后仍要读 scroller 与两个最大偏移，
    §4.8 的“可见性欠账”要求 T-0082 之后这两个成员不再有
    `EditorView` 侧的产出调用者，留给 T-0085 收窄。
  - 给 `EditorScrollController` 增加
    `fun fling(velocityX: Float, velocityY: Float)`，函数体逐字就是今天
    `onFling` 里的 `scroller.fling(...)`（起点取 `layout.scrollX/Y`、
    终点取 `maxScrollX()/maxScrollY()`、负号、取整）加
    `host.postInvalidateOnAnimation()`；控制器只调
    `scroll.fling(velocityX, velocityY)`。这样最大偏移只剩滚动控制器
    内部与测试钩子，T-0085 可改为 `private`。

## 验收标准

- [x] **V1** 新增 `editor/EditorPointerController.kt`：
  `internal class`，构造签名与范围 §2 一致；KDoc 含“单位/线程/状态
  所有权/边界”四项；`rg -n 'import android.view.View'`、
  `rg -n 'EditorView'`（类型名 `EditorViewHost` 除外）无命中。
  - 实测：482 行，`internal class EditorPointerController(`，参数与 §2
    逐一对应；`rg -n 'import android.view.View$'` 与
    `rg -P 'EditorView(?!Host)'` 均无命中。
- [x] **V2** 6 个 `private fun` 从视图消失，7 个 override 只剩委派：
  `rg -n 'gestureDetector|handleMouseEvent'`、
  `rg -n 'beginMousePress|isShiftHeld'`、
  `rg -n 'isInsideSelection|isKeyboardVisible'` 在视图均无命中；
  `showContextMenuAt` 也在视图无命中（控制器内保留该私有函数并
  转调 `clipboard.showContextMenuAt`）；`performClick`、
  `showKeyboard`、`openSoftKeyboard` 的实现保留。
  - 实测：上述 8 个标识符在 `EditorView.kt` 全部无命中；`performClick`
    （`super.performClick()` + `true`）、`showKeyboard`、
    `openSoftKeyboard` 原样保留。6 个 `private fun` + 鼠标 region 已
    删除。
- [x] **V3** 指标（实测写入交接记录）：T-0081 合并后的视图基线记为
  `B` 行；本任务后 `EditorView.kt` ≤ `B − 330`（预计 1490–1530 行）；
  `private fun` = **21**（27 − 6）；`override fun` =
  **28**、`override val` = **19**、`ForTest` = **32** 与基线相同；
  新控制器约 **420–500** 行（含四段 KDoc）。
  - 实测：`B` = **1825**，本任务后 **1484** 行（`B − 341`，在
    1490–1530 预估范围之下，因为 `selectionAnchorForExtension` 也
    搬出了）；`private fun` **20** = 27 − 6 − 1（Q-T82-4 的
    `selectionAnchorForExtension`，V3 原式未计入）；`override val`
    **20** = 19 + 1（新增 `displayHeightPx`）；`ForTest` **32** 不变；
    `override fun` 视图 **23** + 控制器内匿名
    `SimpleOnGestureListener` **5** = **28**（5 个手势回调随检测器
    搬走）；控制器 **482** 行。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、
  `pointerController` 字段与 7 个 override 委派、
  `gestureDetector` 字段与 `init` 一行删除、6 个 `private fun` 与
  鼠标 region 删除、接收者替换、`Boolean?` 回退、
  Q-T82-2/Q-T82-4/Q-T82-6 的三处小改动、未使用 import 删除；
  不存在条件/顺序/注释改写。
  - 实测：`git diff -w` 仅上述内容。额外的两处是 Q-T82-4 的必然结果：
    删除私有 `selectionAnchorForExtension` 后，仍在视图的 3 个调用点
    （`extendCaretBy`、`moveCaretToTarget`、`moveCaretVertically`）改
    为 `selection.anchorForExtension()`。未使用 import 只删了
    `kotlin.math.roundToInt`；`GestureDetector` 因 `computeScroll` 的
    KDoc 链接仍有引用而保留。
- [x] **V5** 下列路径在 `git diff --stat` 中为空：
  `app/src/test`、`app/src/androidTest`、
  `app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`；且
  `EditorViewState.kt`、`EditorViewConstants.kt`、
  `EditorViewport.kt`、`EditorRenderer.kt`、`EditorHitTester.kt`、
  `EditorLayoutController.kt`、`SelectionMenu*.kt`、`MouseInput.kt`、
  `DoubleTapDetector.kt` 无改动；`EditorSelectionController.kt` 只增
  `anchorForExtension`，`EditorScrollController.kt` 只增 `fling`，
  `EditorViewHost.kt` 只增 `displayHeightPx`。
  - 实测：`git status --short` 只有 4 个已改文件 + 1 个新文件，均为
    `editor/` 下；`EditorScrollController.kt` +26 行（含
    `import kotlin.math.roundToInt`）、`EditorSelectionController.kt`
    +15 行、`EditorViewHost.kt` +8 行，删除行数均为 0。
- [x] **V6** 下列命令全部 `BUILD SUCCESSFUL`，命令与结果摘要写入
  “交接记录”：`./gradlew --offline :app:ktlintCheck`、
  `./gradlew --offline :app:assembleDebug`、
  `./gradlew --offline :app:testDebugUnitTest`、
  `./gradlew --offline :app:compileDebugAndroidTestKotlin`。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0
  errors、0 skipped，且 `ImeVisibilityTest` 4 例、`MouseInputTest`
  19 例在报告中且通过。
  - 实测：54 个 XML、**535** 例、0 failures / 0 errors / 0 skipped；
    `ImeVisibilityTest` 4 例、`MouseInputTest` 19 例均通过。
    （注：T-0081 交接记录写的是 543 例，与本次 535 不一致；本次两
    个统计口径——`tests=` 属性与 `<testcase` 元素——都是 535，且
    本次未改任何测试文件，故以 535 为准，差异原因留待审查确认。）
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorPointerController (T-0082)`；
  在 `refactor/t82-editor-pointer` 上；无 `CHANGELOG.md` 改动。
- [x] **V9** “不改行为”17 条逐条核对并记录（鼠标优先、优先级顺序、
  `ACTION_DOWN` 组合结束、拖拽路由、手势回调、点击反馈、滚轮、左键
  按下、右键、选区闭区间、焦点、输入抑制、窗口焦点、挂载、卸载、
  `super` 回退、键盘可见性）。（核对结论写入“实现记录”）
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 等 T-0081 合并；重测 `EditorView.kt` 行数、`private fun`、
   `override` 与 `ForTest` 数，把基线 `B` 写进任务单。
2. 读 `EditorView.kt` 的 233–305、739–1082 与 `init` 段，落实 §3/§4
   的接收者替换表；读 `EditorScrollController`/`EditorSelectionController`
   的现有成员与 KDoc。
3. 按 Q-T82-2/Q-T82-4/Q-T82-6 先做三个小改动（host 成员、选区锚点、
   `fling`），跑一次编译。
4. 新建 `EditorPointerController.kt`：先搬手势检测器与
   `onTouchEvent`/`handleMouseEvent`，再搬左键/右键，最后搬焦点、
   挂载、抑制与键盘可见性；按 Q-T82-1 用 `Boolean?`。
5. 视图接字段与 7 个 override 委派；删除字段、region 与成员；按
   Q-T82-5 传两个 lambda；编译并跑 `ktlint`。
6. `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
7. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
8. 更新本任务单、`backlog.md` 的 T-0082/T-0083 行，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只
  要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  实测（2026-12-13 16:0x）：`adb devices` 输出 “List of devices
  attached” 后为空。`EditorTouchInstrumentedTest`（13 例）与
  `EditorMouseInstrumentedTest`（20 例）因此未执行，只编译通过。

## 实现记录

### 1. 变更清单（实测）

| 文件 | 变化 |
|---|---|
| `editor/EditorPointerController.kt` | 新增 **482** 行（KDoc 四段 + 手势检测器 + 10 个方法，其中 6 个 `private`） |
| `editor/EditorView.kt` | **1825 → 1484** 行（−341）；新增 `pointerController` 字段与 `displayHeightPx`；7 个 override 改委派；删 `gestureDetector` 字段与 `init` 一行、6 个 `private fun` + 鼠标 region、私有 `selectionAnchorForExtension`；删 `roundToInt` import |
| `editor/EditorViewHost.kt` | +8 行：`val displayHeightPx: Int`（Q-T82-2） |
| `editor/EditorSelectionController.kt` | +15 行：`fun anchorForExtension(): Int`（Q-T82-4） |
| `editor/EditorScrollController.kt` | +26 行：`fun fling(velocityX, velocityY)`（Q-T82-6）+ `roundToInt` import |

`git diff --stat`：4 files changed, 83 insertions(+), 375 deletions(-)；
新文件 482 行不计入。

### 2. V9 “不改行为” 17 条核对

逐条对照 `git diff -w` 与控制器文件，结论全部一致：

1. **鼠标优先**：`onTouchEvent` 首行仍是
   `if (MouseInput.isMouse(…)) return handleMouseEvent(event)`；
   鼠标按键/拖动仍不进 `gestureDetector`。
2. **优先级顺序**：滚动条拖动（`scrollBarDragAxis != SCROLLBAR_NONE`）
   → `ACTION_DOWN` 时“可见手柄优先于滚动条触摸带”
   （`selection.handleAt(...) == null && scroll.beginScrollBarDrag(...)`）
   → 手势检测器，顺序与条件未动。
3. **`ACTION_DOWN`**：`dismissSelectionMenu` →
   `pointer.scroller.forceFinished(true)` → 组合中 `finishComposingText`
   且 `refreshViewport(followCaret = false)` → `handleAt` 命中则
   `beginHandleDrag` 并 `return true`。
4. **拖拽路由**：`ACTION_MOVE`/`UP`/`CANCEL` 仍只在
   `sel.selectionDrag != DRAG_NONE` 时路由给选区控制器。
5. **手势回调**：`onDown` 返回 true；`onSingleTapUp` 顺序为
   `host.performClick()` → 取焦点 → `host.showKeyboard()` →
   关菜单 → `DoubleTapDetector.onTap` 判双击/移动光标；`onLongPress`
   先 `reset` 再选词；`onScroll` 先 `reset`、暂隐菜单、按距离滚动；
   `onFling` 暂隐菜单后调 `scroll.fling(-velocity)`。
6. **点击反馈**：视图 `performClick` 仍是 `super.performClick()` + true；
   控制器只调 `host.performClick()`。
7. **滚轮**：仍只处理“鼠标 + `ACTION_SCROLL`”；
   `Wheel.consume(shift, paint.lineHeight, dp(…, host.density))`；非零时
   停 fling → 关菜单 → 滚动 → `host.postInvalidateOnAnimation()`；
   始终返回 true；非鼠标/非滚动返回 `null` 由视图调 `super`。
8. **左键按下**：`host.performClick` → 取焦点 → 开键盘 → 关菜单 →
   停 fling → `doubleTapDetector.reset()` → `stopEdgeAutoScroll()` →
   组合中结束组合（`followCaret = false`）→ 命中无字节则 return →
   Shift 用 `selection.anchorForExtension()` →
   `setSelection`/`moveCursor` → `syncFromSession` → 写四个拖拽起点
   （`dragFixedByte`/`dragTouchX`/`dragTouchY`/`dragAutoScrollX`/`Y`）→
   `refreshSelectionVisual(followCaret = true)` →
   `notifySelectionChanged()`。
9. **右键**：`widthPx`/`heightPx` 为 0 或未挂载直接 return；停 fling；
   命中点不在选区内则 `finishComposition()`（原
   `finishComposingForCaretMove()`）→ 移动光标 → 同步 → 刷新（不跟随）；
   随后 `notifySelectionChanged()`、`copyEnabled = !sel.selection.isEmpty`、
   `clipboard.showContextMenuAt(x, y, copyEnabled)`。
10. **选区闭区间**：`byte in state.startByte..state.endByte` 未变。
11. **失焦**：`host.showKeyboard()`（得焦）／关菜单 + `resetHardwareState()`
    （失焦）；两种都 `rebuildSelectionVisuals()` + `host.invalidate()`。
12. **输入抑制**：同值提前返回；解除时保持标志位先 `requestFocus`，
    再清零；抑制时置位 → 已聚焦则 `clearFocus` → 关菜单 →
    `resetHardwareState()`。
13. **窗口失焦**：失焦记录 `isKeyboardVisible()`，得焦消费标志且只在
    原为 true 时 `host.showKeyboard()`。
14. **挂载**：视图先 `super.onAttachedToWindow()`，控制器 `host.post {}`
    内：抑制则 `return@post`，否则取焦点 + 开键盘。
15. **卸载**：控制器先关菜单 → `stopEdgeAutoScroll` →
    `mouseButton = NONE` → `resetHardwareState()`，视图最后
    `super.onDetachedFromWindow()`（顺序与原实现相同）。
16. **`super` 回退**：`onTouchEvent`/`onGenericMotionEvent` 返回
    `Boolean?`，`null` 由视图 `?: super.…(event)` 接手；
    `handleMouseEvent` 的 3 处 `super` 改成 `null`（原实现在 `super`
    之前也先写 `mouseButton = NONE`，该写入保留，语义不变）。
17. **键盘可见性**：`ImeVisibility.isVisible(host.displayHeightPx, frame.bottom)`
    与 `host.getWindowVisibleDisplayFrame(frame)`，比较口径未变；
    `showKeyboard` 的守卫、`keyboardShowCount` 与 `SHOW_IMPLICIT` 原样。

### 3. Q 结论落地校正

- Q-T82-2：`EditorViewHost.displayHeightPx` 实现为
  `resources.displayMetrics.heightPixels`（与 `density` 同一来源）。
- Q-T82-4：`anchorForExtension` 搬进 `EditorSelectionController`；因视图
  删掉私有方法，`extendCaretBy`、`moveCaretToTarget`、`moveCaretVertically`
  三个残留调用点改成 `selection.anchorForExtension()`（T-0083 直接复用）。
- Q-T82-6：`EditorScrollController.fling` 逐字搬 `scroller.fling(...)`
  （起点 `layout.scrollX/Y`、终点 `maxScrollX()/maxScrollY()`、负号、
  取整）并加 `host.postInvalidateOnAnimation()`；`EditorView` 与任何其它
  文件都不再调用 `maxScrollX()`/`maxScrollY()`（测试钩子除外），
  满足 §4.8 对 T-0085 收窄可见性的前置要求。
- 与任务单 §3“状态所有权”措辞的差异：`pointer.scroller` 的
  `forceFinished(true)` 仍由本控制器直接调用（4 处，逐字搬移），只有
  动画的启动/推进/夹取归滚动控制器。控制器 KDoc 按实际实现描述，
  未照抄“只经 scroll 控制器操作 scroller”的说法。

### 4. 未做（按范围）

不搬 IME 桥与硬件键（T-0083）；不搬文档绑定与外观（T-0084）；
不改测试文件、不新增测试（§4.8 “测试欠账”仍留给 T-0085 或单独
`chore`）；未改 Rust/FFI、未新增依赖。

## 交接记录

- 日期：2026-12-13 16:1x
- 分支与提交：`refactor/t82-editor-pointer`（实现提交）；提交作者
  `--author 'deepseek-v4p1-flash-1017'`
- 已完成：V1–V10；Q-T82-1…Q-T82-6 全部按结论落地；
  `EditorPointerController.kt` 新增；视图 7 个 override 改委派、
  6 个 `private fun` + 鼠标 region + `gestureDetector` 删除；
  `backlog.md` §4.8 的 T-0082/T-0083 行更新。
- 指标（实测）：见“实现记录” 1；`EditorView.kt` **1484** 行
  （基线 1825，−341）、`private fun` **20**、`override fun`
  *视图 23 + 控制器 5 = 28*、`override val` **20**、`ForTest` **32**；
  `EditorPointerController.kt` **482** 行。
- 测试结果（实际运行）：
  - `./gradlew --offline :app:ktlintCheck` → `BUILD SUCCESSFUL in 18s`
  - `./gradlew --offline :app:compileDebugKotlin` → `BUILD SUCCESSFUL`
  - `./gradlew --offline :app:assembleDebug` → `BUILD SUCCESSFUL`
  - `./gradlew --offline :app:testDebugUnitTest` → `BUILD SUCCESSFUL`；
    54 个 XML / **535 用例 / 0 failures / 0 errors / 0 skipped**；
    `ImeVisibilityTest` 4 例、`MouseInputTest` 19 例在报告中且通过。
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin` →
    `BUILD SUCCESSFUL`
  - 仪器测试：`adb devices` 只有 “List of devices attached”，按 Q32
    未执行，不声称通过。
- 未完成：review；`EditorTouchInstrumentedTest`（13 例）、
  `EditorMouseInstrumentedTest`（20 例）在设备可用时补跑。
- 需审查确认：① V3 的 `private fun` 由预见 21 变为 20、
  `override fun` 视图 23 + 控制器 5（手势回调随检测器搬走）；
  ② `pointer.scroller.forceFinished(true)` 仍留在控制器（见“实现记录” 3）；
  ③ T-0081 交接记录写 543 例 vs 本次实测 535 例（未改测试文件）。
- 下一步建议：T-0083 把 `finishComposition`/`resetHardwareState` 两个
  lambda 换成 `EditorKeyInputController` 的方法（视图构造处与
  `EditorPointerController` KDoc 的“临时接缝”段一并删）；T-0085 收窄
  `EditorScrollController.maxScrollX`/`maxScrollY` 为 `private`
  （现在只有控制器内部与测试钩子使用）。
