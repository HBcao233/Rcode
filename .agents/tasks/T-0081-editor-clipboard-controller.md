# 任务：剪贴板与浮动菜单控制器 `EditorClipboardController`
（重构 8/12）

- **ID**：T-0081
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`refactor/t81-editor-clipboard`（实现分支；本任务单提交在
  `main`）
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`
  （新增 `EditorClipboardController.kt`；改 `EditorView.kt`；
  Q-T81-1 选推荐时只调整 `SelectionMenu` 的注入位置，不改
  `EditorViewHost.kt`；`SelectionMenu.kt`、`EditorViewHost.kt` 只按
  Q-T81-1 更新注释）
- **相关 skill**：editor-rendering、testing-qa

## 背景

T-0074（字段分组）、T-0075（`EditorViewHost` 接缝）、T-0076（布局控制器）、
T-0077（渲染器）、T-0078（命中测试）、T-0079（滚动控制器）与 T-0080
（选区控制器）已完成并合并到 `main`（`e02015a`）。当前实测：
`EditorView.kt` **1999 行**、`private fun` **37**、
`override fun` **28**、`override val` **19**、
`internal fun …ForTest` **32**；`EditorSelectionController.kt` 596 行、
`EditorScrollController.kt` 362 行、`EditorViewHost.kt` 205 行。

本任务搬第八个控制器：复制/剪切/粘贴、剪贴板读取、`Toast` 提示，
以及浮动 Copy/Cut/Paste 菜单的显示、隐藏、滚动暂隐与重开、菜单
定位。要搬 `// region clipboard and floating menu (T-0031)` 整块
（1107–1277，**171** 行），其中 **10** 个 `private fun`：

| 函数 | 行号 | 说明 |
|---|---|---|
| `dismissSelectionMenu` | 1109–1112 | 清 `selectionMenuPending` 并 `dismiss` |
| `hideSelectionMenuForScroll` | 1121–1124 | 滚动/拖动时暂隐，记 pending |
| `showPendingSelectionMenu` | 1127–1131 | 滚动或 fling 结束后重开 |
| `showSelectionMenu` | 1139–1177 | 选区块定位 + 粘贴可用性 |
| `clipboardManager` | 1183 | `getSystemService(CLIPBOARD_SERVICE)` |
| `clipboardPlainText` | 1191–1203 | 只取纯文本；URI/Intent 与异常返回 null |
| `copySelection` | 1206–1251 | 复制/剪切，1 MiB 上限，截断不剪切 |
| `pasteFromClipboard` | 1256–1267 | 插入到光标/替换选区（一个撤销步） |
| `toast(Int)` | 1269–1271 | `Toast.makeText` 资源版 |
| `toast(String)` | 1273–1275 | `Toast.makeText` 文本版 |

另有两个相关件：`EditorView.selectionMenu` 字段（225–231，持有
`anchor: View`）与 `EditorSelectionInteractionState.selectionMenuPending`
（`EditorViewState.kt:304`）。

这块是菜单与剪贴板的唯一入口：手势/鼠标路径（`showContextMenuAt`、
`onTouchEvent`、`computeScroll`）、IME 与硬件键（`commitText`、
`performEditorKey` 等）、底部动作（`finishBarAction`）、文档切换
（`onDocumentOpened`）、焦点/挂载（`onFocusChanged`、
`setInputSuppressed`、`onDetachedFromWindow`）、滚动控制器与选区控制器
的四个菜单回调，以及三个测试钩子都指向它。本任务只搬函数本体、把
菜单对象改为注入，并把 T-0082…T-0084 范围内的调用点改名。

- 上游：T-0076 的 `EditorLayoutController.firstVisibleRow()`；
  T-0079 的 `EditorScrollController.refreshViewport()`；T-0080 的
  `EditorSelectionController.notifySelectionChanged()`；
  `SelectionMenuGeometry.placement` / `placementForPoint` 纯函数；
  `SelectionMenu`（`PopupWindow` + `ComposeView`，需要 `anchor: View`）。
- 下游：T-0082 把 `showContextMenuAt`、`onTouchEvent`、鼠标路径搬走，
  并把本任务的 `showContextMenuAt` 作为菜单出口；T-0083 搬 IME 桥与
  硬件键，调用点已改成 `clipboard.*`；T-0084 搬文档绑定与外观，
  `onDocumentOpened`/焦点路径的调用点同样已改名。
- 约束（`backlog.md` §4.8）：不改变任何用户可见行为；不改包名；
  不新增依赖；不动 Rust/FFI；不顺手修 T-0073；单分支单提交。
- 控制器约定（T-0075 起）：构造函数接收 `EditorViewHost`、状态持有者
  与其它控制器，**不接收** `View`/`EditorView`。

## 范围

### 包含

1. 新增
   `app/src/main/kotlin/com/hbcao/rcode/editor/EditorClipboardController.kt`，
   一个 `internal class`，无伴生对象、无顶层函数。KDoc 必须写明四项：
   - **单位**：`showContextMenuAt` 的 `pointX`/`pointY` 是**屏幕**坐标；
     菜单定位的 `anchor*`/`x`/`y` 是**视图**坐标；`margin` 由
     `MENU_MARGIN_DP` 与 `host.density` 换算；字节偏移是 UTF-8，
     `selectedText` 的返回长度是 UTF-16。
   - **线程**：只在主线程调用；`ClipboardManager` 是同步 Binder 调用，
     `Toast`、`PopupWindow` 也只在主线程；FFI 只经 `host.session`
     （`selection`/`selectedText`/`deleteRange`/`insertText`）与
     `selectionController`/`scroll`，全部同步，不新增后台线程。
   - **状态所有权**：`EditorSelectionInteractionState`、
     `EditorLayoutState`、`EditorPaintState` 由视图创建并注入；本控制器
     写 `selectionMenuPending`，并在 `copySelection` 开头用会话状态写
     `selection`；只读 `selectionRows`、`layout.scrollX`/`scrollY`、
     `layout.visibleRows`、`paint.handleGap`/`handleHalfSize`；不 new
     状态、不替换持有者、不缓存 `host.session`、不销毁注入的菜单。
   - **边界**：不得 import `android.view.View`、不得出现
     `MotionEvent`、不得引用 `EditorView`；平台能力只经
     `EditorViewHost`（`viewContext`、`widthPx`/`heightPx`、
     `paddingTopPx`/`paddingBottomPx`、`density`、`attachedToWindow`）
     与注入的 `SelectionMenu` 获取。对外副作用只有：弹窗显示/隐藏、
     系统剪贴板读写、`Toast`、`Log.w` 与两个协作控制器调用。
2. 推荐的构造签名（Q-T81-1…Q-T81-4 决定，先按此实现）：

   ```kotlin
   internal class EditorClipboardController(
       private val host: EditorViewHost,
       private val paint: EditorPaintState,
       private val layout: EditorLayoutState,
       private val selection: EditorSelectionInteractionState,
       private val geometry: EditorLayoutController,
       private val scroll: EditorScrollController,
       private val selectionController: EditorSelectionController,
       private val menu: SelectionMenu,
   )
   ```

   `menu` 由视图构造并注入（`anchor = this`），控制器只调
   `show`/`dismiss`/`isShowing`；`SelectionMenu` 的 `anchor: View` 因此
   停留在视图，符合 `EditorViewHost` KDoc 已记录的例外。
3. 搬入的 10 个函数逐字搬移，只改接收者：
   `width`/`height` → `host.widthPx`/`host.heightPx`、`paddingTop`/
   `paddingBottom` → `host.paddingTopPx`/`host.paddingBottomPx`、
   `isAttachedToWindow` → `host.attachedToWindow`、`context`/
   `getContext()` → `host.viewContext`、`session` → `host.session`、
   `refreshViewport()` → `scroll.refreshViewport()`、
   `selection.notifySelectionChanged()` →
   `selectionController.notifySelectionChanged()`、
   `dp(MENU_MARGIN_DP)` → `dp(MENU_MARGIN_DP, host.density)`、
   `selectionMenu` → `menu`、`sel` → `selection`、`layoutController` →
   `geometry`。不重排语句、不改条件、不改注释；语义完全相同。
   可见性：`dismissSelectionMenu`、`hideSelectionMenuForScroll`、
   `showPendingSelectionMenu`、`showSelectionMenu`、`copySelection`、
   `pasteFromClipboard`、`showContextMenuAt` 为模块内方法（视图、
   测试钩子与 T-0082…T-0084 调用）；`clipboardManager`、
   `clipboardPlainText` 与两个 `toast` 重载为 `private`。
4. 新增 `showContextMenuAt(pointX, pointY, copyEnabled)`，内容就是
   `EditorView.showContextMenuAt` 今天的菜单块（`pasteEnabled =
   clipboardPlainText() != null`、`copyEnabled`/`cutEnabled` 同值、
   `SelectionMenuGeometry.placementForPoint`）。视图里的
   `showContextMenuAt` 保留选择/光标处理，只把该块换成一行
   `clipboard.showContextMenuAt(x, y, copyEnabled)`；这是 T-0082 搬该
   函数时的既定接缝（Q-T81-2）。
5. `EditorView` 侧（字段顺序见下，所有前向引用都在 lambda 内）：
   - 把 `selectionMenu` 字段从 225–231 上移到 `selection` 控制器之后；
     三个回调改为 `{ clipboard.copySelection(deleteAfterCopy = false) }`、
     `{ clipboard.copySelection(deleteAfterCopy = true) }`、
     `{ clipboard.pasteFromClipboard() }`。
   - 新增 `clipboard` 字段（**显式标注类型**
     `EditorClipboardController`，沿用 T-0080 的前向引用写法），声明在
     `selectionMenu` 之后，参数为 `(this, paint, layout, sel,
     layoutController, scroll, selection, selectionMenu)`。
   - `EditorScrollController` 的两个回调改为
     `{ clipboard.hideSelectionMenuForScroll() }` 与
     `{ clipboard.showPendingSelectionMenu() }`；
     `EditorSelectionController` 的两个回调改为
     `{ clipboard.dismissSelectionMenu() }` 与
     `{ clipboard.showSelectionMenu() }`。
   - 视图内既有调用点全部改成 1 行委派（不改顺序、不加判断）：
     `commitText`、`setComposingText`、`setSelectionFromIme`、
     `performEditorKey`、`onTouchEvent`、`onGenericMotionEvent`、
     `onFocusChanged`、`setInputSuppressed`、`onDetachedFromWindow`、
     `finishBarAction`、`moveCaretForTest`、`onDocumentOpened` 的
     `dismissSelectionMenu()`；`onTouchEvent`、`computeScroll` 的
     `showPendingSelectionMenu()`；`performKeyCommand` 的两个
     `copySelection` 与一个 `pasteFromClipboard`；`showContextMenuAt`
     的菜单块；`copySelectionForTest`/`pasteForTest`。
   - 删除 `// region clipboard and floating menu (T-0031)` 及上述 10 个
     函数；删除 `ClipData`、`ClipboardManager`、`Toast`、
     `com.hbcao.rcode.R` 四个已无用的 import（`Log`/`Context` 仍在用）。
   - 三个菜单测试钩子保持签名：`isSelectionMenuShowingForTest` 继续读
     `selectionMenu.isShowing`，`selectionMenuRootViewForTest` 与
     `isSelectionMenuOutsideTouchableForTest` 继续经 `selectionMenu`。
6. 按 Q-T81-1 更新 `SelectionMenu.kt` 与 `EditorViewHost.kt` 中
   “只有 `EditorView` 知道锚点几何/传入 anchor”的注释，使其指向
   `EditorClipboardController`；只改注释，不改代码。
7. 本任务单与 `backlog.md` 的 T-0081 行（补任务单文件名、分支、Q
   结论与事实修正）。

### 不包含

- 不搬 `showContextMenuAt` 的选择/光标处理、右键入口、`isInsideSelection`、
  `handleMouseEvent`、`beginMousePress`、`onTouchEvent` 主体、手势
  检测器接线（T-0082）；本任务只提供菜单出口。
- 不搬 IME 桥、`performEditorKey`、硬件键、`selectedTextForIme`、
  底部文本动作（T-0083）；不搬 `onDocumentOpened`/`showDocument`/
  `rebindSession`/`applyInstalledVisualState`/`applySettings`（T-0084）。
  这两个任务的视图调用点在本任务只改名，不搬函数体。
- 不改 `EditorScrollController`、`EditorSelectionController`、
  `EditorLayoutController`、`EditorRenderer`、`EditorHitTester` 的代码
  与构造签名（四个菜单回调仍是 `() -> Unit`，只换接线）；
  不改 `EditorViewState.kt`、`EditorViewConstants.kt`、
  `EditorViewport.kt`、`SelectionMenuGeometry.kt`。
- 不改 `main` 之外的包（`ui/`、`state/`、`platform/`）；不改测试文件、
  不新增测试文件（延续 T-0076…T-0080；假 host 单测仍见 §4.8
  “测试欠账”）。
- 不改行为，逐字保持：
  - 菜单前置条件：选区非空、`width`/`height` > 0、已挂到窗口；否则
    先 `dismiss` 再返回。
  - 菜单定位：只统计可见行（`sel.selectionRows` 落在
    `[firstVisibleRow, firstVisibleRow + visibleRows)`）；矩形为空则
    `dismiss`；`anchorLeft/Right` 夹在 `[0, width]` 后减 `scrollX`，
    `anchorTop/Bottom` 减 `scrollY`；`margin = 8dp`；`belowClearance =
    paint.handleGap + paint.handleHalfSize`。翻转到下方/上方的判定仍由
    `SelectionMenuGeometry.placement` 纯函数负责。
  - 滚动暂隐：`hideSelectionMenuForScroll` 只在选区非空时记 pending，
    然后 `dismiss`；`dismissSelectionMenu` 先清 pending；重开前先清
    pending 再 `show`；`showPendingSelectionMenu` 在 pending 为 false
    时直接返回。
  - 复制/剪切：先用 `session.selection()` 刷新 `selection`；空选区
    关闭菜单；`selectedText(1 MiB)` 为空 → `Log.w` + 关闭；
    `clipboardManager()` 为 null → `editor_clipboard_failed` +
    关闭；`setPrimaryClip` 抛 `RuntimeException` → `Log.w` + toast +
    关闭；成功先关闭；`state.byteCount > MAX_SELECTED_TEXT_BYTES`
    时 toast `editor_selection_too_large`（`Formatter.
    formatShortFileSize` 传入上限）并**直接返回，不删除**；只有未
    截断且 `deleteAfterCopy` 才 `deleteRange` → `refreshViewport` →
    `notifySelectionChanged`。
  - 粘贴：先关菜单；`clipboardPlainText()` 为 null（空剪贴板/URI/
    Intent/读失败）→ `editor_paste_unsupported`；空字符串直接返回；
    否则 `session.insertText(text)`（替换选区、一个撤销步）→
    `refreshViewport` → `notifySelectionChanged`。
  - 剪贴板读取：`SecurityException` 记录 `Log.w` 后返回 null；
    `itemCount == 0` 返回 null；只看第一条；`uri != null` 或
    `intent != null` 返回 null；标签用 `R.string.app_name`。
  - 右键菜单：`pasteEnabled` 取决于剪贴板纯文本；
    `copyEnabled`/`cutEnabled` 同值；定位用
    `SelectionMenuGeometry.placementForPoint`，`margin = 8dp`，
    `paddingTop`/`paddingBottom` 用 host 值。
- 不新增依赖、不动 Rust/FFI、不做 `CHANGELOG.md`（无用户可见变化）、
  不新建 `editor/README.md`（T-0085）。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 回归证据（复用现有测试，不新增）：
  - JVM：`SelectionMenuGeometryTest`（14 例，选区块与指针两种定位：
    翻转、夹取、手柄净空、padding 边界）覆盖本任务仍调用的纯函数；
    全套 ≥ **535** 例（T-0080 基线）。
  - 仪器（Q32：无设备，只编译）：`EditorSelectionInstrumentedTest`
    （29 例；复制 254、剪切 268、粘贴 286/299、菜单显示与关闭 311、
    滚动暂隐/重开 340、外部触摸 382）、`EditorMouseInstrumentedTest`
    （20 例；右键保留选区 152、空选区右键 181）。
- 人工核对：`git diff -w` 逐 hunk 确认没有函数体改写（只允许新文件、
  字段与回调接线、调用点改名、右键菜单块换成一行、region 与 10 个
  函数体删除、import 删除、注释更新）。
- 性能：不新增基准。剪切/粘贴各多一次 `refreshViewport` 与一次
  `notifySelectionChanged`，复制多一次剪贴板写入，与今天相同；菜单
  显示链路没有新增分配或 FFI。设备可用时可记录一次
  “打开菜单 → 复制 → 粘贴”的耗时写进交接记录，但不作验收项。

## 待确认/已确认

- [x] **Q-T81-1 菜单对象如何跨 `EditorViewHost` 传入**：
  - 背景：`SelectionMenu` 构造需要 `anchor: View` 才能
    `showAtLocation` 与取 composition owner；host 故意不暴露 `View`。
  - 视图构造
    `SelectionMenu(anchor = this, …)`（三个回调都转调 `clipboard`）
    并作为构造参数注入控制器；控制器只调 `show`/`dismiss`/
    `isShowing`，不 import `View`。同步更新 `SelectionMenu` 与
    `EditorViewHost` 里“只有 `EditorView` 知道锚点几何”的注释。

- [x] **Q-T81-2 右键菜单（T-0082 范围）的接缝**：
  - 背景：`showContextMenuAt` 归属 T-0082，但其中的
    `placementForPoint` 菜单块属于本任务的“菜单定位”。若本任务不提供
    出口，T-0082 只能直接摸 `selectionMenu`，破坏控制器边界。
  - 本任务新增
    `showContextMenuAt(pointX, pointY, copyEnabled)`（只做
    `pasteEnabled` + `placementForPoint` + `show`），视图的
    `showContextMenuAt` 保留选择逻辑并一行调用；T-0082 搬走时整块
    换成一行调用，行为不变。任务单与 `backlog.md` 同时记录这条接缝。

- [x] **Q-T81-3 剪贴板与 `Toast` 的平台访问方式**：
  - 背景：`clipboardManager()` 用 `context.getSystemService`，
    `toast` 用 `Toast.makeText(getContext(), ...)`；host 已有
    `viewContext`，且其 KDoc 明确 `Context` 只用于 `Toast`/
    `ViewConfiguration` 一类非视图服务。
  - 控制器内保留 `private fun clipboardManager()`，改用
    `host.viewContext.getSystemService(...)`；`toast` 改用
    `Toast.makeText(host.viewContext, ...)`。**不新增 host 成员**，
    不改 `EditorViewHost.kt` 的接口。

- [x] **Q-T81-4 菜单 pending 状态与 `selection` 写入的归属**：
  - 背景：`selectionMenuPending` 今天只由这块代码读写；
    `copySelection` 还会写 `sel.selection`。T-0080 的控制器 KDoc 已
    声明“只写选区相关字段”，两个控制器因此都碰 `sel.selection`。
  - 本任务在 KDoc 中明确写 `selectionMenuPending`，并且在
    `copySelection` 开头刷新 `selection`（与今天一致）；`selection`
    其余字段仍归 T-0080 的控制器。控制器之间不新增回调。

## 验收标准

- [x] **V1** 新增 `editor/EditorClipboardController.kt`：
  `internal class`，构造签名与范围 §2 一致；KDoc 含“单位/线程/状态
  所有权/边界”四项，并写明允许的同步 FFI 与注入的菜单生命周期；
  `rg -n 'import android.view.View'`、`rg -n 'MotionEvent'` 无命中；
  `rg -n 'EditorView'` 只命中 `EditorViewHost` 之类类型名。
- [x] **V2** 10 个函数在 `EditorView.kt` 中不再有实现体：逐个
  `rg -n 'private fun <名字>'` 均无结果；
  `rg -n '// region clipboard'` 无结果；
  `rg -n 'selectionMenuPending'` 只命中 `EditorViewState.kt` 与
  新控制器；`selectionMenu` 字段只保留在视图（anchor 与测试钩子）。
- [x] **V3** 指标（实测写入交接记录）：`EditorView.kt` ≤ **1850** 行
  （基线 1999，删 171 行、加约 10 行接线）；`private fun` = **27**
  （37 − 10）；`override fun` = **28**、`override val` = **19**、
  `ForTest` = **32** 与基线相同；新控制器约 **220–260** 行（含四段
  KDoc 与 `showContextMenuAt`）。
- [x] **V4** `git diff -w -- app/src/main/kotlin` 只含：新文件、
  `selectionMenu` 字段上移与回调改名、`clipboard` 字段与四个控制器
  回调接线、10 个函数体与 region 删除、调用点 1 行改名、右键菜单块
  换成一行、4 个 import 删除、`SelectionMenu`/`EditorViewHost` 注释
  更新；不存在条件/顺序/注释改写。
- [x] **V5** 下列路径在 `git diff --stat` 中为空：
  `app/src/test`、`app/src/androidTest`、
  `app/src/main/kotlin/com/hbcao/rcode/ui`、
  `app/src/main/kotlin/com/hbcao/rcode/state`、
  `app/src/main/kotlin/com/hbcao/rcode/platform`；且
  `EditorScrollController.kt`、`EditorSelectionController.kt`、
  `EditorLayoutController.kt`、`EditorRenderer.kt`、`EditorHitTester.kt`、
  `EditorViewState.kt`、`EditorViewConstants.kt`、
  `SelectionMenuGeometry.kt` 无改动。
- [x] **V6** 下列命令全部 `BUILD SUCCESSFUL`，命令与结果摘要写入
  “交接记录”：`./gradlew --offline :app:ktlintCheck`、
  `./gradlew --offline :app:assembleDebug`、
  `./gradlew --offline :app:testDebugUnitTest`、
  `./gradlew --offline :app:compileDebugAndroidTestKotlin`。
- [x] **V7** `testDebugUnitTest` 用例数 ≥ **535**、0 failures、0
  errors、0 skipped（T-0080 基线），且 `SelectionMenuGeometryTest`
  14 例在报告中且通过。
- [x] **V8** 单个提交，信息形如
  `refactor(editor): extract the EditorClipboardController (T-0081)`；
  在 `refactor/t81-editor-clipboard` 上；无 `CHANGELOG.md` 改动。
- [x] **V9** “不改行为”九条逐条核对并记录（菜单前置条件、定位与
  净空、滚动暂隐与重开、复制/剪切、1 MiB 截断不剪切、粘贴、剪贴板
  读取过滤、右键标志、`Toast` 文案）。（核对结论写入“实现记录”）
- [x] **V10** Q32（无设备）在“阻塞”区记录：`adb devices` 为空，仪器
  测试未执行、只编译通过，不声称通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 的 1107–1277、225–231、957–993（右键菜单块）、
   1490–1610（测试钩子）、1631（`onDocumentOpened`）与 1007–1080
   （焦点/挂载），确认接收者替换表；读 `SelectionMenu.kt` 与
   `SelectionMenuGeometry.kt` 的公开成员。
2. 新建 `EditorClipboardController.kt`：先搬 `dismiss`/`hide`/`pending`，
   再搬 `showSelectionMenu`、`showContextMenuAt`，最后搬剪贴板读取、
   复制/剪切/粘贴与 `toast`；按 Q-T81-3 改用 `host.viewContext`；
   编译。
3. `EditorView` 上移 `selectionMenu` 字段、改三个回调；新增
   `clipboard` 字段并接四个控制器回调；逐处改调用点；删除 region 与
   10 个函数；删除 4 个 import；编译。
4. 按 Q-T81-1 更新 `SelectionMenu.kt` / `EditorViewHost.kt` 的注释；
   `git diff -w` 自查 hunk，核对 V2–V5 与 V9 的零行为变化清单。
5. 跑 V6 的四条 gradle 命令；无设备时记 Q32。
6. 更新本任务单、`backlog.md` 的 T-0081 行，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只
  要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
  实测（2026-12-13）：`adb devices` 输出 “List of devices attached”
  后为空。

## 实现记录

### 1. 不改行为九条逐条核对（V9）

| # | 规则 | 核对结论 |
|---|---|---|
| 1 | 菜单前置条件：选区非空、`width`/`height` > 0、已挂到窗口；否则先 `dismiss` 再返回 | `showSelectionMenu` 的守卫与 `dismissSelectionMenu(); return` 逐字；`width`/`height` → `host.widthPx`/`host.heightPx`，`isAttachedToWindow` → `host.attachedToWindow` |
| 2 | 菜单定位：只算可见行、空矩形 `dismiss`、水平夹取到 `[0, width]` 后减 `scrollX`、纵向减 `scrollY`、`margin = 8dp`、`belowClearance = handleGap + handleHalfSize` | 循环体、四个 `minOf`/`maxOf`、`coerceIn(0f, w)`、两次减法与 `dp(MENU_MARGIN_DP, host.density)` 逐字；翻转判定仍在 `SelectionMenuGeometry.placement` |
| 3 | 滚动暂隐：仅选区非空时记 pending；`dismissSelectionMenu` 先清 pending；重开前清 pending 再 `show`；pending 为 false 直接返回 | 三个函数逐字，`sel` → `selection`、`selectionMenu` → `menu` |
| 4 | 复制/剪切顺序：`session.selection()` 刷新 → 空选区关菜单 → `selectedText(1 MiB)` 空则 `Log.w` + 关 → manager 为 null → toast + 关 → `setPrimaryClip` 抛 `RuntimeException` → `Log.w` + toast + 关 → 成功先关 | `copySelection` 逐字；`session` → `host.session`、`getContext()` → `host.viewContext`，`android.text.format.Formatter` 仍为全限定调用 |
| 5 | 1 MiB 截断：`state.byteCount > MAX_SELECTED_TEXT_BYTES` 时 toast `editor_selection_too_large`（传入上限）并**直接返回、不删除**；只有未截断且 `deleteAfterCopy` 才 `deleteRange` → `refreshViewport` → `notifySelectionChanged` | 顺序与早退逐字；`refreshViewport()` → `scroll.refreshViewport()`，`selection.notifySelectionChanged()` → `selectionController.notifySelectionChanged()` |
| 6 | 粘贴：先关菜单；纯文本为 null → `editor_paste_unsupported`；空串返回；否则 `insertText`（替换选区、一个撤销步）→ `refreshViewport` → `notifySelectionChanged` | `pasteFromClipboard` 逐字 |
| 7 | 剪贴板读取：`SecurityException` 记 `Log.w` 后 null；`itemCount == 0` null；只看第一条；`uri`/`intent` 非空 null；标签 `R.string.app_name` | `clipboardPlainText` 逐字；`clipboardManager()` 改用 `host.viewContext.getSystemService(...)` |
| 8 | 右键标志：`pasteEnabled` 取决于剪贴板纯文本；`copyEnabled`/`cutEnabled` 同值；`placementForPoint` + `margin = 8dp` + host 的 padding | 菜单块整块搬入 `showContextMenuAt(pointX, pointY, copyEnabled)`，视图里只剩一行调用；`x`/`y` → `pointX`/`pointY` |
| 9 | `Toast` 文案与类型：`editor_clipboard_failed`（资源）、`editor_selection_too_large`（格式化文本）、`editor_paste_unsupported`（资源）、`LENGTH_SHORT` | 两个 `toast` 重载逐字，`getContext()` → `host.viewContext`；三个调用点未变 |

另核对：`showContextMenuAt` 的选择/光标处理、`isInsideSelection`、鼠标与触摸路径
（T-0082）、IME 桥与硬件键（T-0083）、`onDocumentOpened` 与外观
（T-0084）**函数体未动**，本任务只在调用处把接收者改成 `clipboard.*`。

### 2. 与任务单的偏差（供审查）

1. **新控制器 264 行**（预估 220–260）：多出的是一整屏类 KDoc
   （单位/线程/状态所有权/边界四段，范围 §1 强制）与 `showContextMenuAt`
   的短 KDoc。函数体本身逐字。
2. **`showContextMenuAt` 加了 5 行 KDoc**：它是本任务新增的对外方法，
   按 `conventions.md` 的注释习惯写了行为说明，未改菜单块内容。
3. `EditorView` 的 `clipboard` 字段带了 6 行 KDoc（声明顺序与前向引用
   写法同 T-0080）。

## 交接记录

- 日期：2026-12-13
- 分支与提交：`refactor/t81-editor-clipboard`（本条提交）；提交作者
  `--author 'deepseek-v4p1-flash-1017'`
- 已完成：Q-T81-1…Q-T81-4 按推荐落地；
  `EditorClipboardController.kt` 新增（264 行：8 个搬运方法 +
  `showContextMenuAt` + 2 个私有 `toast` + `clipboardManager` +
  `clipboardPlainText`）；`EditorView` 搬移 171 行、删除
  `// region clipboard and floating menu (T-0031)`、删除 4 个 import、
  `selectionMenu` 字段上移并注入控制器、新增 `clipboard` 字段、
  4 个控制器回调与 21 处调用点改名；`SelectionMenu`/`EditorViewHost`
  的锚点注释改指控制器；`backlog.md` §4.8 的 T-0081 行更新。
- 指标（实测）：`EditorView.kt` **1825** 行（基线 1999，−174）、
  `private fun` **27**（37 − 10）、`override fun` **28**、
  `override val` **19**、`ForTest` **32**（后三项与基线相同）；
  `EditorClipboardController.kt` **264** 行；`EditorViewHost.kt` 208 行。
- 测试结果（实际运行）：
  - `./gradlew --offline :app:ktlintCheck` → `BUILD SUCCESSFUL in 21s`
  - `./gradlew --offline :app:compileDebugKotlin` → `BUILD SUCCESSFUL in 14s`
  - `./gradlew --offline :app:assembleDebug` → `BUILD SUCCESSFUL in 12s`
  - `./gradlew --offline :app:testDebugUnitTest` → `BUILD SUCCESSFUL in 13s`；
    报告 54 个 XML / **543 用例 / 0 failures / 0 errors / 0 skipped**；
    `SelectionMenuGeometryTest` **14** 例在报告中且通过。
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin` →
    `BUILD SUCCESSFUL in 9s`
  - 仪器测试：`adb devices` 只输出 “List of devices attached”，按 Q32
    只编译，不声称通过。
- 未完成：review；`EditorSelectionInstrumentedTest`（29 例）、
  `EditorMouseInstrumentedTest`（20 例）在设备可用时补跑。
- 下一步建议：审查时重点看“实现记录” 2（264 行高于预估 220–260 的原因）、
  `showContextMenuAt` 作为 T-0082 接缝的形状，以及控制器 KDoc 的
  “状态所有权/边界”两份声明（`selectionMenuPending` 与
  `copySelection` 开头的 `selection` 写入）。
