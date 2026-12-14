# editor — 编辑器视图与控制器（M1 / T-0085）

职责：把 Rust 会话（`EditorSessionApi`）投影成 Android 上的自定义 `View`——绘制可见行、
处理输入与手势、维护滚动与选区；文本与撤销栈始终在 Rust，Kotlin 只缓存“当前版本的可见
布局”。架构约束见 `architecture.md` §3 与 ADR-0002，模块范围见 `backlog.md` §4.8。

## 装配顺序

`EditorView` 只做四件事：构造参数、组装 16 个字段、实现 `View` / `EditorViewport` /
`EditorViewHost`、把每个公开入口委派给一个控制器。

先声明 5 个状态持有者（`EditorViewState.kt`，只有值、没有行为），再按依赖顺序声明 11 个
控制器。所有字段都是 `private val`，并按声明顺序初始化；控制器构造函数只保存引用，**任何
控制器都不在构造期读 `this`**，所以后声明的控制器可以引用先声明的控制器，反之由 lambda
延迟绑定。

| 顺序 | 字段 | 类型 | 说明 |
|---|---|---|---|
| 1–5 | `paint`、`layout`、`sel`、`pointer`、`input` | 状态持有者 | 所有控制器的构造参数 |
| 6 | `layoutController` | `EditorLayoutController` | 取窗、排版、布局缓存、光标与 gutter 几何；后面三个控制器以它为 `geometry`。它需要 `documentBinder.documentId`、`scroll.clampScrollOffsets` 与 `selection`，因此三者用 lambda 延迟读取 |
| 7 | `scroll` | `EditorScrollController` | 像素滚动、fling、滚动条、视口刷新；以 `layoutController` 为几何 |
| 8 | `renderer` | `EditorRenderer` | 绘制；滚动条 thumb 用 lambda 从 `scroll` 取 |
| 9 | `hitTester` | `EditorHitTester` | 屏幕点 → UTF-8 字节，只读持有者 |
| 10 | `selection` | `EditorSelectionController` | 选区手势与几何；需要 `hitTester`、`scroll`、菜单 lambda |
| 11 | `selectionMenu` | `SelectionMenu` | 浮动菜单对象；必须先于 `clipboard` 构造，因为它被注入 |
| 12 | `clipboard` | `EditorClipboardController` | 复制/粘贴与菜单显隐；注入 11 |
| 13 | `keyInput` | `EditorKeyInputController` | IME 桥、硬件键、底栏镜像 |
| 14 | `pointerController` | `EditorPointerController` | 触摸/鼠标/焦点/挂载；两个 lambda 转给 `keyInput` |
| 15 | `appearance` | `EditorAppearance` | 字号、行号、Tab、软换行、配色 |
| 16 | `documentBinder` | `EditorDocumentBinder` | 绑定会话与文档、换文档复位；最后一个，因为所有复位对象都已就绪，且它接收构造参数 `session` 而不是委托属性 |

## 状态所有权

持有者对象只由视图创建并注入，控制器**不新建、不替换**持有者；控制器之间的依赖也只有
构造函数注入的引用和视图传进来的 lambda。

| 持有者 | 主要写入者 | 其它写入者 |
|---|---|---|
| `EditorPaintState` | `EditorAppearance`（字号、行号、配色、syntax paints） | `EditorLayoutController`（`lineHeight`、`gutterWidth`、行号标签缓存） |
| `EditorLayoutState` | `EditorLayoutController`（排版、缓存、视口快照、`caretRect`）、`EditorScrollController`（`scrollX`/`scrollY`） | `EditorAppearance`（软换行/Tab 配置）、`EditorRenderer`（`drawnRunCount`、`appliedHighlightVersion`）、`EditorSelectionController`（`composingUnderlines`）、`EditorDocumentBinder`（换文档整组复位） |
| `EditorSelectionInteractionState` | `EditorSelectionController`（选区、高亮行、手柄、拖动） | `EditorClipboardController`（`selection`、`selectionMenuPending`）、`EditorPointerController`（拖动归属）、`EditorAppearance`（`shiftSelecting`）、`EditorDocumentBinder`（复位） |
| `EditorPointerState` | `EditorPointerController`（鼠标按钮、滚轮、双击检测） | `EditorScrollController`（`scroller`、`scrollBarDragAxis`、`scrollBarGrabOffset`）、`EditorDocumentBinder`（复位） |
| `EditorInputState` | `EditorKeyInputController`（`reported*` 镜像） | `EditorPointerController`（`inputSuppressed`、键盘状态）、`EditorView.openSoftKeyboard`（`keyboardShowCount`）、`EditorDocumentBinder`（换会话时替换 `inputHandler`） |

会话与文档 id 只由 `EditorDocumentBinder` 持有和改写；视图通过 `EditorViewHost.session`
暴露只读引用，控制器每次使用时现读，**不得缓存**（标签切换会换会话）。

## 控制器边界

- 控制器只依赖 `EditorViewHost` 与注入的持有者/lambda，**不得 import `EditorView`**；
  需要平台操作时在 `EditorViewHost` 上加具名成员，而不是把 `View` 传进去。`EditorViewHost`
  自己的 KDoc 说明了这条约定；已知例外只有 `SelectionMenu` 的 `anchor: View`。
- `EditorScrollController` 是最严格的一个：不 import `android.view.View`，`MotionEvent` 只
  出现在 `handleScrollBarTouch` 的签名里，且只读 `actionMasked` / `x` / `y`。
- 只有 `editor/` 内部可以引用控制器；`ui/`、`state/`、`platform/` 只能接触
  `EditorView`、`EditorViewport` 与 `EditorViewHost` 的公开成员。
- 控制器之间不互相 import 类型做跨层调用：需要回调用 lambda（例如滚动控制器把“隐藏/重开
  菜单”交给视图注入的 `EditorClipboardController` 方法）。
- 可见性：控制器类都是 `internal`，成员沿用默认可见性（访问范围由类本身限制在模块
  内，不逐个写 `internal`）；只有 `contentHeight`、`revealCaretHorizontally`、
  `scrollContentTo` 三个为 `private`。

## 绘制约束

- `onDraw` 里没有 FFI 调用、没有分配、没有文本测量：只画 `EditorLayoutState` 里缓存的行、
  高亮 run、选区矩形、手柄与滚动条。
- 布局缓存的键是 `(document_id, version, line_index, font_config, tab_width)`；字号或
  Tab 宽度变化后整组失效。
- 绘制只覆盖视口 ± 1 屏的行；滚动一帧若仍落在已加载窗口内，不调用 `viewport`。
- 高亮结果异步到达后按版本门控局部失效；高亮完成的唯一公共入口是
  `EditorView.applyHighlightedVersion`（委派给 `EditorRenderer`），不把渲染器暴露给 `ui/`。

## test hook 约定

- 44 个只服务仪器测试的成员在
  `app/src/androidTest/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt`（T-0087 从 main
  源集移入）。它们被声明为 `internal` 的 **`EditorView` 扩展函数/属性**，且所在包是
  `com.hbcao.rcode`（与 23 个测试同包，调用 `view.visibleTextAt(0)` 不需要任何 import）。
  放在 androidTest 意味着 44 个成员不再进入 debug/release 产物；所有同包测试与
  `platform/` 下的 6 个仪器测试都无需 import 改动。
- 视图只为它们保留 9 个 `internal val test*` 访问器（`paint`/`layout`/`sel`/`input`/
  `scroll`/`layoutController`/`selection`/`clipboard`/`selectionMenu`），每个都带
  `@VisibleForTesting` 与一句“只服务 androidTest”的 KDoc；hook 不得再写回
  `EditorView`，也不得新增公共成员。
- 另有 2 个遗留测试成员留在 `SelectionMenu.kt`（`rootViewForTest`、
  `isOutsideTouchableForTest`，`internal`），不属于上面这 44 个；新增测试入口优先走
  hooks 文件，不要继续往产品类上挂。
- 只在 `app/src/androidTest` 使用：`ui/`、`state/`、`platform/` 与 `app/src/test` 都不得
  调用这些扩展；新增 hook 只用于断言既有行为，不引入产品逻辑。
- 该文件不放在 `editor/`、也不在 main 源集，是两次约束的结果：Kotlin 不允许
  `internal` 接口成员（`Modifier 'internal' is not applicable inside 'interface'`），
  而 public 接口成员不能暴露内部持有者类型，抽象类又被 `View` 的单继承挡住；改用同包
  扩展是唯一能同时满足“internal 可见性”和“同包测试零 import”的形态（T-0085），
  而 main 源集会把 249 行测试代码带进 debug 包，所以 T-0087 把它整体移到 androidTest。

## 文件表

控制器与视图（§4.8 目标结构，14 个在本目录，1 个 hook 文件在其外）：

| 文件 | 职责 |
|---|---|
| `EditorView.kt` | 构造参数、字段组装、`View`/`EditorViewport`/`EditorViewHost` 实现、一行委派、9 个 `test*` 访问器 |
| `EditorViewHost.kt` | 平台窄接口：尺寸/内边距/焦点/attach/post/invalidate/IME 显示 + session + 6 个对外回调 |
| `EditorViewState.kt` | 5 个状态持有者：`EditorPaintState` / `EditorLayoutState` / `EditorSelectionInteractionState` / `EditorPointerState` / `EditorInputState` |
| `EditorViewConstants.kt` | 常量、`dp`/`sp`、`createHandlePath(halfSize, rotate, mirrored)` |
| `EditorLayoutController.kt` | 取窗、行/段排版、布局缓存、光标与 gutter 几何、行号标签 |
| `EditorRenderer.kt` | `onDraw`、行号、手柄、滚动条、syntax Paint、高亮版本应用 |
| `EditorHitTester.kt` | 屏幕坐标 → UTF-8 字节（点击、拖动、长行加宽测量） |
| `EditorScrollController.kt` | `scrollX`/`scrollY`、fling、滚动条拖动、夹取、`revealCaret` |
| `EditorSelectionController.kt` | 长按/双击/选词/手柄拖动/边缘自动滚动/选区几何/IME 上报 |
| `EditorClipboardController.kt` | 复制/剪切/粘贴、浮动菜单显隐与定位 |
| `EditorPointerController.kt` | 触摸/鼠标/手势、焦点与窗口焦点、attach/detach、IME 可见性、输入抑制 |
| `EditorKeyInputController.kt` | IME 桥（`commitText` 等）、硬件键与快捷键、底栏镜像与光标动作 |
| `EditorDocumentBinder.kt` | `onDocumentOpened`/`showDocument`/`rebindSession`/`restoreScroll`/组合提交 |
| `EditorAppearance.kt` | `applySettings`、字号/行号/软换行/Tab/配色 |
| `app/src/androidTest/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt` | 44 个 test-only 扩展（41 方法 + 3 属性），仅 `androidTest` 使用 |

其余 27 个文件按职责归组：

| 分组 | 文件 |
|---|---|
| 状态持有者 | `EditorViewTypes.kt`（可视行与组合下划线类型）、`EncodedDocument.kt`、`OpenedDocumentState.kt` |
| 几何与排版 | `EditorLineLayout.kt`、`EditorScrollGeometry.kt`、`EditorSelectionGeometry.kt`、`SelectionHandleGeometry.kt`、`SelectionMenuGeometry.kt`、`LineNumberGutter.kt`、`LineNumberLabels.kt`、`SoftWrap.kt`、`EditorScrollBar.kt` |
| 输入与命中 | `EditorHitTest.kt`、`DoubleTapDetector.kt`、`MouseInput.kt`、`EditorKeyCommands.kt`、`EditorInputHandler.kt`、`EditorInputConnection.kt`、`ImeVisibility.kt`、`TabPolicy.kt` |
| 文档类型与对外类型 | `DocumentFormat.kt`、`DocumentOpenException.kt`、`Utf8Offsets.kt`、`SyntaxHighlightRuns.kt`、`EditorSessionApi.kt`、`EditorViewport.kt`、`SelectionMenu.kt` |
