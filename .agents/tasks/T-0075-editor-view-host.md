# 任务：`EditorViewHost` 窄接口与回调收敛（重构 2/12）

- **ID**：T-0075
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 编辑器视图解耦重构）
- **类型**：refactor（提交前缀 `refactor(editor):`，无用户可见变化）
- **状态**：Reviewed by claude-haiku-5-5
- **负责人**：deepseek-v4p1-flash-1017 <high>
- **分支**：`refactor/t75-editor-host`
- **涉及模块**：`app/src/main/kotlin/com/hbcao/rcode/editor/`（新增 `EditorViewHost.kt`、改 `EditorView.kt`）
- **相关 skill**：editor-rendering、kotlin-compose-ui

## 背景

T-0074 已把 `EditorView` 的 103 个字段按 5 组搬进 `EditorViewState.kt`，`EditorView.kt` 从 3800 行降到 **3378** 行（`private fun` 115 个、`override fun` 27 个、`internal fun …ForTest` 32 个），行为未变，审查已通过（`64e9ba0`）。

下一步要把行为搬出视图类（T-0076 `EditorLayoutController` 起）。现在每个待抽出的控制器都直接调用 `View` 原语（`width`/`height`/`padding*`/`post*`/`invalidate`/`requestFocus`/`getWindowVisibleDisplayFrame`…）、读 `session`、用 `input.inputHandler`、并回调 6 个构造函数参数。如果控制器直接持有 `EditorView`，搬运只是把 3378 行拆成多个仍互相耦合的文件，“改一条输入链路要通读全文件”的问题不会消失。

本任务只做**接缝**：定义一个窄接口 `EditorViewHost`（View 原语 + 视图级状态 + 6 个对外回调），让 T-0076 之后的控制器只依赖它，从而可以用假实现做 JVM 测试，也不再需要知道 `EditorView` 的存在。

- 上游：`T-0074`（已完成、已审查）。
- 终态约束（`backlog.md` §4.8）：不改变任何用户可见行为；不重命名包（仍是 `com.hbcao.rcode.editor`）；不新增依赖；不动 Rust/FFI；不顺手修 T-0073。
- 后续依赖：T-0076～T-0083 的控制器构造函数一律接收 `EditorViewHost`，不允许接收 `View` 或 `EditorView`。

## 范围

### 包含

1. 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorViewHost.kt`，只含一个接口（不含实现、不含常量）。KDoc 必须写明：这是唯一允许出现 `View` 原语的地方、成员的单位（px/dp/sp）、以及每个成员的线程约束（全部只在主线程调用）。
2. 接口成员（**按当前代码实际用到的**，不为未来的假想需求预留空成员）：

   - 尺寸与内边距（`width`/`height` 在 `View` 上是 `final`，不能作为同名属性重写，因此改名）：
     `val widthPx: Int`、`val heightPx: Int`、
     `val paddingLeftPx: Int`、`val paddingTopPx: Int`、`val paddingRightPx: Int`、`val paddingBottomPx: Int`
   - 度量与平台对象：`val density: Float`、`val viewContext: Context`（`Toast`、`ViewConfiguration` 用；不暴露 `View` 本身）
   - 焦点与 attach：`val isFocused: Boolean`、`val hasWindowFocus: Boolean`、`val isAttachedToWindow: Boolean`、`fun requestFocus()`、`fun clearFocus()`
   - 重绘与调度：`fun invalidate()`、`fun postInvalidateOnAnimation()`、`fun postOnAnimation(action: Runnable)`、`fun post(action: Runnable)`、`fun postDelayed(action: Runnable, delayMillis: Long)`、`fun removeCallbacks(action: Runnable)`
   - 输入与窗口：`fun showKeyboard()`（把 `InputMethodManager.showSoftInput` 关在视图内；不把 `InputMethodManager` 暴露给控制器）、`fun getWindowVisibleDisplayFrame(outRect: Rect)`、`fun performClick(): Boolean`
   - 视图级状态（换标签/换绑时会被替换，故为 `var`）：`var session: EditorSessionApi`、`var inputHandler: EditorInputHandler`
   - 6 个对外回调（T-0075 之前的构造函数参数逐一对应，签名不变）：
     `val onVersionChanged: (Long) -> Unit`、`val onSaveRequested: () -> Unit`、`val onEditorInteraction: () -> Unit`、
     `val onHardwareModifiersChanged: (ctrl: Boolean, shift: Boolean) -> Unit`、`val onHardwareActionChanged: (ActionBarItemId?) -> Unit`、
     `val onWrapColumnsRequested: (Int) -> Unit`

   **实现时按编译器结果确定的签名（4 处偏差，2026-12-12）**：

   - `val focused: Boolean` = `View.isFocused`；`val attachedToWindow: Boolean` = `View.isAttachedToWindow`。
     不能叫 `isFocused`/`isAttachedToWindow`：`View.isFocused()`/`isAttachedToWindow()` 是 final 方法，
     声明同名 Kotlin 属性会报 `Accidental override (isFocused()Z)`，而不声明又报
     `Class 'EditorView' is not abstract and does not implement abstract members`（Kotlin 不把 final
     Java getter 当作 Kotlin 接口属性的实现）。
   - `requestFocus()`、`post(action)`、`postDelayed(action, delayMillis)`、`removeCallbacks(action)`
     返回 **`Boolean`**：接口声明为 `Unit` 时编译器报 `'fun post(...): Boolean' ... clashes with
     'fun post(...): Unit' ... return types are incompatible`。返回值即 `View` 同名方法的返回值。
   - `hasWindowFocus` 保持与 `View` 同名（`View.hasWindowFocus()` 不是 Kotlin 合成属性，属性 getter 是
     `getHasWindowFocus()`，不冲突），实现为 1 行 `get() = hasWindowFocus()`。
   - 其余成员名字、类型、顺序与上文清单一致。这些偏差只影响 T-0076+ 的调用写法，不改变行为。
   - `density` 与 `postDelayed` 目前在 `EditorView` 中没有直接调用点（`density` 由 `EditorPaintState` 的既有字段承担，`postDelayed` 尚无调用者）。按 V1 的成员清单保留，供 T-0076+ 的控制器使用；若审查要求严格按“当前调用点”裁剪，删除这两个成员不影响本任务其它部分。
3. `EditorView` 实现 `EditorViewHost`：
   - 6 个构造函数参数由 `private val` 改为 `override val`（`MainScreen` 用命名实参调用，**不需要改**）。
   - `session`/`inputHandler`/`showKeyboard`/`widthPx`/`heightPx`/`padding*Px`/`density`/`viewContext` 写成 1 行委派（如 `override val widthPx: Int get() = width`），**不搬任何方法体**。
   - 若编译器要求对 `invalidate`/`post*`/`requestFocus` 等继承自 `View` 的成员显式重写，同样只写 1 行委派。
   - 现有 27 个 `override`、115 个 `private fun`、32 个 test hook 的位置与签名全部不变。
4. 保持 `EditorViewport`（T-0038）不变，继续由 `EditorView` 实现；本任务**不合并**这两个接口（`EditorViewport` 是 `MainViewModel` 的换标签接缝，`EditorViewHost` 是视图内部的接缝，语义和生命周期不同）。
5. 本任务单与 `backlog.md` 的状态记录。

### 不包含

- 不抽取任何控制器（T-0076 及之后）；不搬方法体、不改调用顺序、不改 `init {}`/`onSizeChanged` 时序。
- 不改 `EditorView` 的公开构造参数、`EditorViewport` 的方法、`applySettings`/`setColors`/`onDocumentOpened`/`showDocument` 等现有公开签名。
- 不改 `MainScreen`、`MainViewModel`、`state/`、`platform/`。
- 不改任何测试文件（含 12 个用到 `EditorView(` 的 androidTest）；不新增测试文件。
- 不改默认值、UI、字符串资源；无 `CHANGELOG.md` 条目（无用户可见变化）。
- 不新增依赖、不动 Rust/FFI；不修 T-0073 的 IME 缺陷。
- 不新建 `editor/README.md`（归 T-0085）；本任务的接口 KDoc 是唯一的接缝文档。

## 测试方案

- 编译与静态检查（必须全绿）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`（Q32：无设备，仪器测试只编译）
- 无新增测试：本任务不产生行为，用“现有测试清单与结果不变”作为回归证据；`git diff --stat -- app/src/test app/src/androidTest` 必须为空。
- 人工核对：`git diff -w` 逐 hunk 确认没有方法体搬移（只允许类声明、可见性修饰符、1 行委派）。
- 基准：不适用（不触碰热路径；`onDraw` 零 FFI/零分配的性质不变）。

## 待确认/已确认

- [x] **Q-T75-1 接口可见性**：
  - `public interface EditorViewHost`，与 `EditorViewport`（已 public）同构。
  - 理由：`EditorView` 是 public 类，Kotlin 对 “public 类实现 internal 接口” 报 `ExposedSuperInterface`（public class exposes its internal supertype）；`:app` 是应用模块、不对外发布，扩大公开面没有实际代价。
  - 实施时以编译结果为准：若该诊断在此 Kotlin 版本上不成立，可改为 `internal` 且不写适配对象，并在任务单记录。
- [x] **Q-T75-2 与 `View` final getter 冲突的成员命名**：
  - 只对**必须改名**的三个用接口自有名字（`widthPx`/`heightPx`/`viewContext`），其余保持与 `View` 同名（`invalidate`/`post*`/`requestFocus`/`clearFocus`/`performClick`/`getWindowVisibleDisplayFrame`/`isFocused`/`hasWindowFocus`/`isAttachedToWindow`），这样 `EditorView` 多数成员无需写委派。
  - 若编译器要求显式 `override`，就写 1 行委派，**不要**为了少写几行而给所有成员统一加 `editor` 前缀（会让 T-0076 之后的代码可读性变差）。
- [x] **Q-T75-3 `session`/`inputHandler` 的可写性**（2026-12-12 修订：原定 `var`，审查后改为只读）：
  - 接口成员为 `val`；`EditorView` 内部用私有 `boundSession` 字段承载 `session`，`inputHandler` 只通过 `input.inputHandler` 写入。
  - 唯一写入路径是 `rebindSession`（`EditorViewport` 既有方法），两者成对替换，并先提交旧会话的 composition。不新增写入点，不改换绑时序。
  - 理由：`session` 与 `inputHandler` 必须成对更新，独立 setter 会让控制器只换一个，导致 IME 写入旧会话。T-0084 如需绑定器，再单独决定形状。
- [x] **Q-T75-4 后续控制器仍需的 `View`**：
  - **不**把 `View` 放进接口。T-0081 需要的 `SelectionMenu(anchor = view)` 由 `EditorView` 在构造控制器时直接传 `this` 作为独立参数（局部例外，写在 T-0081 任务单里），`Toast`/`ViewConfiguration` 走 `viewContext`，IME 走 `showKeyboard()`。
- [x] **Q-T75-5 是否顺带把 `documentId` 放进接口**：
  - **否**。`documentId` 属于文档绑定（T-0084），本任务只收敛“视图原语 + 会话句柄 + 回调”，避免提前决定绑定器的形状。

## 验收标准

- [x] **V1** 新增 `editor/EditorViewHost.kt`，接口成员与上文清单一致（不多、不少）；KDoc 写明“唯一允许出现 `View` 原语的地方”、单位与主线程约束。
  - 例外即上文“实现时按编译器结果确定的签名”的 4 处（`focused`/`attachedToWindow` 改名、`requestFocus`/`post`/`postDelayed`/`removeCallbacks` 返回 `Boolean`），由编译器强制，已在清单下逐条记录。
- [x] **V2** `EditorView` 声明 `: View(context), EditorViewport, EditorViewHost`；6 个回调参数改为 `override val`，**签名与默认值不变**；`MainScreen` 的 6 处命名实参调用零改动。
- [x] **V3** `git diff -w -- app/src/main/kotlin` 只包含：新文件、类声明行、可见性修饰符（`private val` → `override val`）、以及每个新成员的 1 行委派；`rg -c 'private fun'` 仍为 **115**，`rg -c 'override fun'` 为 **27 + 新增委派数**，32 个 `ForTest` hook 不变。
  - 实测：`private fun` **115**、`override fun` **28**（27 + `override fun showKeyboard()`；原 `private fun showKeyboard()` 改名为 `openSoftKeyboard()` 后方法体未动，故 `private fun` 计数不变）、`ForTest` **32**。
- [x] **V4** `EditorView.kt` 行数 ≤ **3460**（原 3378，允许 ≤ 约 80 行增长）；`EditorLayoutState`/`EditorPaintState` 等 5 个 holder 文件零改动。
  - 实测：**3415** 行（+37）；`git status` 中 holder 文件与其余 `editor/` 文件均未修改。
- [x] **V5** `git diff --stat -- app/src/test app/src/androidTest app/src/main/kotlin/com/hbcao/rcode/ui app/src/main/kotlin/com/hbcao/rcode/state` 为空（主代码以外的 Kotlin 零改动）。
- [x] **V6** `./gradlew --offline :app:ktlintCheck :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部通过，命令与结果摘要写入“交接记录”。
- [x] **V7** 现有 JVM 与仪器测试清单与 T-0074 结束时一致（不新增/不删除/不改写测试），`testDebugUnitTest` 无新增失败。
  - 实测：`testDebugUnitTest` 535 个用例、0 failures、0 errors、0 skipped；`git diff --stat -- app/src/test app/src/androidTest` 为空。
- [x] **V8** 单个提交，信息形如 `refactor(editor): add the EditorViewHost seam (T-0075)`；分支 `refactor/t75-editor-host`；无 `CHANGELOG.md` 改动。
- [x] **V9** 无行为变化：`onDraw` 仍零 FFI/零分配；`init {}`、`onSizeChanged`、`rebindSession` 的语句顺序未被调整。
  - `git diff -w` 已逐 hunk 核对：只有类声明、6 个构造参数的 `private val` → `override val`、`session` 的可见性、新增的 1 行委派与 `showKeyboard` 的委派/改名。
- [x] **V10** Q32（无设备）在“阻塞”区记录：仪器测试未执行，只编译通过。

## 计划

（实现 agent 按需调整；以下是起草时的建议顺序）

1. 读 `EditorView.kt` 全文，按“实际调用点”核对接口成员清单（用 `rg` 列每个 View 原语的所有出现位置），删掉清单里当前无调用者的成员。
2. 新建 `EditorViewHost.kt`，写接口与 KDoc（单位、线程、为何不暴露 `View`）。
3. 改 `EditorView`：加超类型、6 个参数改 `override val`、补 1 行委派（`widthPx`/`heightPx`/`padding*Px`/`density`/`viewContext`/`session`/`inputHandler`/`showKeyboard`）。
4. 编译，按编译器要求补写其它成员的显式 `override`（仍只 1 行委派）。
5. `git diff -w` 自查 hunk，核对 V3/V4/V5 的数量指标。
6. 跑 V6 的四条 gradle 命令；更新本任务单、`backlog.md`，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；按既有约定只要求 `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。

## 交接记录

- 日期：2026-12-12 15:55（起草）
- 分支：实现分支计划 `refactor/t75-editor-host`
- 已完成：-
- 未完成：实现与验证
- 测试结果：未运行
- 下一步建议：由实现 agent 按“计划”执行；完成后由独立会话审查 `git diff -w` 是否只有委派、以及 V3/V4 的行数指标是否成立

### 实现轮次（2026-12-12）

- 分支：`refactor/t75-editor-host`，基于 `005a112`（T-0075 确认）；本分支唯一提交 `refactor(editor): add the EditorViewHost seam (T-0075)`
- 已完成：
  - 新增 `app/src/main/kotlin/com/hbcao/rcode/editor/EditorViewHost.kt`：`public interface EditorViewHost`，含尺寸/内边距/`density`/`viewContext`/焦点与 attach/重绘与 `post*`/`showKeyboard`/`getWindowVisibleDisplayFrame`/`performClick`/`session`/`inputHandler` + 6 个回调；KDoc 写明单位、仅主线程、`View` 不得越过接缝。
  - `EditorView` 增加 `EditorViewHost` 超类型；6 个回调构造参数 `private val` → `override val`；`session` 改为 `override var`；新增 `inputHandler` 的 get/set 委派与尺寸/内边距/`density`/`viewContext`/`focused`/`hasWindowFocus`/`attachedToWindow` 的 1 行委派；`showKeyboard()` 改为 `override fun` 委派到原方法体（原 `private fun showKeyboard()` 改名为 `openSoftKeyboard()`，方法体未动）。
  - 编译器强制的 4 处签名偏差（`focused`/`attachedToWindow` 改名、`requestFocus`/`post`/`postDelayed`/`removeCallbacks` 返回 `Boolean`）已按上文“实现时按编译器结果确定的签名”记录；`MainScreen` 零改动。
  - 更新本任务单与 `backlog.md` 的进展记录。
- 验证（命令与结果）：
  - `./gradlew --offline :app:ktlintCheck` → `BUILD SUCCESSFUL`（26s）
  - `./gradlew --offline :app:assembleDebug` → `BUILD SUCCESSFUL`
  - `./gradlew --offline :app:testDebugUnitTest` → `BUILD SUCCESSFUL`，535 tests / 0 failures / 0 errors / 0 skipped
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`（Q32：无设备，未执行 `connectedDebugAndroidTest`，不声称仪器测试通过）
  - 四项目标合并跑：`BUILD SUCCESSFUL in 30s`
  - `git diff -w -- app/src/main/kotlin` 逐 hunk 核对通过；`EditorView.kt` 3415 行；`private fun` 115、`override fun` 28、`ForTest` 32；V5 的 `git diff --stat` 为空。
- 未完成：独立会话审查（`git diff -w` 是否只有委派、V1 的 4 处签名偏差是否接受）。
- 下一步建议：审查通过后按 `backlog.md` §4.8 顺序开始 T-0076 `EditorLayoutController`；T-0076+ 的控制器构造函数只接收 `EditorViewHost`，不接收 `View`/`EditorView`。
