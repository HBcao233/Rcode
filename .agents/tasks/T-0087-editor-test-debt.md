# 任务：编辑器测试债与测试配置清理（chore）

- **ID**：T-0087
- **里程碑**：M2（`roadmap.md` §M2；`backlog.md` §4.8 之后的 chore）
- **类型**：chore（提交前缀 `chore(editor):` / `docs(test):`）
- **状态**：Reviewed
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`chore/t87-editor-test-debt`
- **涉及模块**：`editor/`、`app/src/main/kotlin/com/hbcao/rcode/`、
  `app/src/androidTest/`、`app/src/test/`、`.agents/conventions.md`、
  `.agents/skills/testing-qa/SKILL.md`、`.agents/tasks/backlog.md`
- **相关 skill**：editor-rendering、testing-qa、task-handoff

## 背景

T-0085 把 `EditorView.kt` 收到 500 行并移出 44 个 test hook，审查留下
四项测试债（`backlog.md` §4.8 的 T-0087 条目、T-0085 的“交接记录 →
下一步建议”）。四项都属于“验证与可维护性”，对应 G5（可被 agent 持续
开发、可验证）；`revealCaret()` 的滚动算术正确性间接影响 G2 的体验。

1. **`revealCaret()` 没有 JVM 用例**：`EditorScrollController.kt:134`
   把选区控制器原先内联的 4 行滚动序列收成一处（见 124–133 的 KDoc），
   T-0085 的 V9 只做了人工逐句等价核对。
   `refreshViewport(followCaret = true)`（同文件 348–375）仍内联同样
   4 行：① 垂直揭示、② clamp、③ 水平揭示、④ 再 clamp。改一处容易
   漏另一处。
   阻碍：`EditorScrollController` 的构造需要 `EditorPointerState`
   （`EditorViewState.kt:316`），后者构造期调用
   `ViewConfiguration.get(context).scaledDoubleTapSlop` 与
   `OverScroller(context)`；而 `app/src/test` 只有 JUnit 与
   coroutines-test（`app/build.gradle.kts:135-136`）。`isReturnDefaultValues`
   只能让桩方法返回默认值，对象返回值是 `null`，仍是 NPE。
2. **test hook 留在 main 源集**：
   `app/src/main/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt` 249 行
   （44 个 `internal` 扩展）与 `EditorView.kt:221-229` 的 9 个
   `internal val test*` 访问器都会进入 debug 产物。release 开
   `isMinifyEnabled = true` 且 `app/proguard-rules.pro` 没有对应
   `-keep`，所以只影响 debug 包与“产品源集里有测试代码”这件事。
3. **`isReturnDefaultValues` 缺规则**：`app/build.gradle.kts:54-62` 的
   注释引用了 Q-T85-6，但 `conventions.md` §4 与 `testing-qa` 都没有
   写“为什么开、什么断言允许”。现有 JVM 测试的 KDoc 已经出现
   “Android graphics are stubs”的说法，新人（或下一个 agent）看不出
   哪些断言是安全的。
4. **同一序列两处实现**：见第 1 项的 `revealCaret()` 与
   `refreshViewport(followCaret = true)`。

- 上游：T-0085（Reviewed，`refactor/t85-editor-finalize`）。
- 下游：无强制依赖；T-0073 的排期不受本任务阻塞。
- 约束：不改用户可见行为；不动 Rust/FFI；不新增依赖（除非
  Q-T87-1 批准 Robolectric，需按 `conventions.md` §6 逐项回答并联网）；
  单个任务只做这四项，不顺手修 T-0073。

## 范围

### 包含

1. 按 Q-T87-1 落地 JVM 测试接缝，并新增
   `app/src/test/kotlin/com/hbcao/rcode/editor/EditorScrollControllerTest.kt`：
   - 复用 `FakeEditorViewHost`、`FakeEditorSession` 与
     `EditorLayoutControllerTest.Fixture` 的做法（`DisplayMetrics` +
     `LightEditorColors` 构造 `EditorPaintState`）。
   - 用例覆盖（名称可调，覆盖面不变）：光标在视口下方/上方的最小
     移动；文档末尾把 `scrollY` 夹到 `maxScrollY()`；`caretRect` 超过
     右界时 `scrollX = caretX - rightLimit`；`maxLineWidth` 很小时被
     第二次 clamp 夹到 `maxScrollX()`；软换行时 `scrollX` 保持 0；
     `refreshViewport(followCaret = true)` 与显式
     `revealCaret(caretRow)` 在同一初态下得到相同偏移。
   - 顺序断言只用现有可观测状态（`layout.scrollX`/`scrollY`、
     `FakeEditorSession.viewportCalls`、`EditorLayoutController` 的回调
     计数）；若某一步无法在不新增 public API 的前提下观测，改为断言
     终态并在任务单“实现记录”写清口径。
2. 按 Q-T87-2 归位 test hook：
   - 方案 A（移动）：把 `EditorViewTestHooks.kt` 移到
     `app/src/androidTest/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt`
     （包仍是 `com.hbcao.rcode`，23 个同包测试零 import；
     `app/src/androidTest/kotlin/com/hbcao/rcode/platform/draft/
     FileDraftStoreInstrumentedTest.kt` 需补 1 行 import）；删除 main
     源集的文件属于“移动文件”，提交前需人类确认（`workflow.md` §4、
     `AGENTS.md` 安全红线）。
   - 两种方案都要给 9 个 `internal val test*` 访问器加
     `@VisibleForTesting` 并在 KDoc 说明“只服务 androidTest、不得从
     `ui/`/`state/`/`platform/` 调用”。`androidx.annotation` 是否已在
     编译类路径需先确认（预期由 `androidx.core.ktx` 传递，不算新增
     依赖）。
   - 同步 `editor/README.md` 的“test hook 约定”（第 75–79 行描述的是
     main 源集与“androidTest 零改动”）；若选 A，更新路径与 import
     说明，并记录 T-0085 V1 的“androidTest 零改动”约束由本任务放宽。
3. 按 Q-T87-3 把 `isReturnDefaultValues` 的背景写进
   `conventions.md` §4：开关作用、允许断言的类型（控制器算术、传给
   session 的参数）、禁止依赖桩测量值（文本宽度、`fontMetrics`、
   `Canvas` 绘制结果）、以及“去掉开关后 6/6 渲染器用例抛
   `RuntimeException`”的实测结论。`skills/testing-qa/SKILL.md` 的
   “禁止”或“测试分层”处补一行指向 §4，不重复全文。
4. 按 Q-T87-4 让 `refreshViewport(followCaret = true)` 复用
   `revealCaret(geometry.caretRow() ?: geometry.firstVisibleRow())`，
   行为等价（`scrollYToRevealRow` 的入参完全相同），删除重复的 4 行。
5. 更新 `backlog.md` 的 T-0087 条目与本任务单（状态、交接记录、
   实测数值）。

### 不包含

- 不改 Rust/FFI；不改 `ui/`、`state/`、`platform/`。
- 不修 T-0073（IME 复制/粘贴/全选/剪贴按钮）。
- 不改任何用户可见行为与文案；`CHANGELOG.md` 不改（chore）。
- 不引入 Robolectric，除非 Q-T87-1 明确批准；不引入任何其它测试
  依赖（MockK、Truth 等）。
- 不搬 `SelectionMenu.kt` 里的 `rootViewForTest`/
  `isOutsideTouchableForTest`（`editor/README.md` 已记为遗留，另开）。
- 不为测试新增 public 生产 API；Q-T87-1 的接缝只允许 `internal`。
- 不新增基准；不改 `EditorView` 的其它成员；不重构滚动/布局逻辑。

## 测试方案

- 编译与静态检查（提交前必须全绿，命令与结果写入交接记录）：
  - `./gradlew --offline :app:ktlintCheck`
  - `./gradlew --offline :app:testDebugUnitTest`
  - `./gradlew --offline :app:assembleDebug`
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin`
- 新增 JVM 用例：见范围 §1。基线是 T-0085 的 **555** 例
  （0 failures / 0 errors / 0 skipped），实现前重测，用例数只增不减。
- 仪器测试：Q32 无设备，只编译；不声称执行通过。
- 人工核对：
  - `git diff -w` 逐 hunk 确认 hooks 文件是逐字搬移（只改包路径与
    import）。
  - `git diff --stat` 确认 `ui/`、`state/`、`platform/` 与 `core/`
    为空。
- 行为等价：Q-T87-4 的替换按“入参相同、语句相同、顺序相同”逐项
  对比 `revealCaret(row)` 与
  `refreshViewport(followCaret = true)` 的 4 行，并引用新增的等价
  用例。

## 待确认/已确认

- [x] **Q-T87-1 滚动控制器的 JVM 测试怎么绕开 `Context`**：
  - 背景：`EditorScrollController` 构造需要 `EditorPointerState`；
    后者构造期就调用 `ViewConfiguration.get(context)` 与
    `OverScroller(context)`。`revealCaret()` 本身完全不碰 pointer
    字段。
  - 推荐 B（最小接缝，无新依赖、不联网）：把
    `EditorPointerState.scroller` 与 `doubleTapDetector` 改为
    `by lazy(LazyThreadSafetyMode.NONE)`，使“构造 holder”不再触碰
    平台对象；JVM 测试用 `android.test.mock.MockContext()` 传入，
    断言只覆盖 `revealCaret`/`refreshViewport`。需在任务单记录“字段
    初始化时机后移”的代价（行为等价，首帧不再分配），并确认
    `assembleDebug` 与仪器编译不受影响。
  - 备选 A：引入 Robolectric（真实 `Context`、`ViewConfiguration`、
    `OverScroller`）。按 `conventions.md` §6 逐项回答（许可证、
    12 个月维护、体积、替代方案、FFI/线程影响），需要联网安装依赖
    与人类批准；单测启动变慢，但覆盖面最大。
  - 决定：**选择 B**
    （实现事实修正：compileSdk 36 的 `android.jar` 已不含
    `android.test.mock.MockContext`，测试改用 `ContextWrapper(null)`；
    见“实现记录”。）

- [x] **Q-T87-2 test hook 归位到哪里**：
  - 背景：44 个扩展在 main 源集，包 `com.hbcao.rcode`；androidTest
    里 23 个测试同包、1 个在 `com.hbcao.rcode.platform.draft`。
  - 推荐 A（移动）：整文件移到 `app/src/androidTest/kotlin/
    com/hbcao/rcode/`，包名不变。收益：debug 产物不再含 249 行测试
    代码，产品源集只剩 9 个带 `@VisibleForTesting` 的访问器。代价：
    1 行 import、T-0085 V1 的“androidTest 零改动”约束被放宽、移动
    文件需人类确认。
  - 备选 B（保留）：只加 `@VisibleForTesting` 与 KDoc，不改源集。
    零风险，但 debug 包与“产品源集含测试代码”的问题保留到以后。
  - 无论哪个方案，访问器都必须标注；差异只记在交接记录。
  - 决定：**选择 A**
    （实现事实修正：`app/src/androidTest` 中 `platform/` 子包共 6 个
    仪器测试文件且都未引用 hook，搬家后 import 改动为 0；见
    “实现记录”。）

- [x] **Q-T87-3 `isReturnDefaultValues` 的规则写在哪里**：
  - 正文写进 `conventions.md` §4（与“Bug 修复必须先写测试”同一
    节），`skills/testing-qa/SKILL.md` 只加一行指向。理由：§7 的 DoD
    引用 §4 的检查项，规则跟门禁放一起；skill 是操作手册，避免两份
    全文漂移。

- [x] **Q-T87-4 `refreshViewport(followCaret = true)` 与
  `revealCaret()` 的关系**：
  - 直接调 `revealCaret(geometry.caretRow() ?:
    geometry.firstVisibleRow())`，删掉重复 4 行。等价性：两处的
    `scrollYToRevealRow` 入参（row、lineHeight、scrollY、
    contentHeight）与之后的 3 步完全一致。

## 验收标准

- [x] **V1**（按 Q-T87-1 落地）`EditorScrollControllerTest.kt` 存在，
  覆盖范围 §1 的六类情形，用例数与结果写入交接记录；除 Q-T87-1 批准
  的接缝外没有新增生产 API，接缝逐条列在“实现记录”。
- [x] **V2**（按 Q-T87-2 落地）若选 A：
  `rg --files app/src/main | rg EditorViewTestHooks` 为空；
  `app/src/androidTest/kotlin/com/hbcao/rcode/EditorViewTestHooks.kt`
  存在且 `package com.hbcao.rcode`；`git diff -w` 显示逐字搬移；
  `git diff -w` 中的 import 只新增
  `FileDraftStoreInstrumentedTest.kt` 一处。若选 B：文件仍在 main，
  差异只在注解与 KDoc。（实测：无任何 import 改动，见“实现记录”。）
- [x] **V3** 9 个 `test*` 访问器都有 `@VisibleForTesting` 与一句
  KDoc；`rg -n '@VisibleForTesting' app/src/main` 命中 9 处。
- [x] **V4** Q-T87-4 落地：`refreshViewport(followCaret = true)` 只调用
  `revealCaret(...)`，`git diff -w` 中这一处之外没有滚动逻辑改动；
  等价用例通过。
- [x] **V5** `conventions.md` §4 新增段落包含：开关用途、允许的断言
  类型、禁止依赖桩测量值、T-0085 的 6/6 `RuntimeException` 实测；
  `rg -n 'isReturnDefaultValues' .agents` 命中 `conventions.md` 与
  `testing-qa` 各一处（skill 那处指向 §4）。
- [x] **V6** `editor/README.md` 的 test hook 约定与落地形态一致
  （路径、import、9 个访问器、`@VisibleForTesting`）。
- [x] **V7** 四条 gradle 命令全部 `BUILD SUCCESSFUL`；JVM 用例数
  ≥ 555 + 新增数，0 failures / 0 errors / 0 skipped。
- [x] **V8** Q32：无设备，仪器测试未执行，只做到
  `compileDebugAndroidTestKotlin` 通过，不声称仪器测试通过。
- [x] **V9** `git diff --stat` 不含 `ui/`、`state/`、`platform/`、
  `core/`；`CHANGELOG.md` 未改。
- [x] **V10** `backlog.md` 条目与本任务单状态更新为 Review；分支
  `chore/t87-editor-test-debt` 内提交（代码与文档可分两个提交），
  提交信息用 `chore(editor):` / `docs(test):` 前缀。

## 计划

1. 重测基线：JVM 用例数、`EditorScrollControllerTest` 的依赖缺口
   （构造 `EditorPointerState` 时的实际异常），写入“实现记录”。
2. 按 Q-T87-1 落地接缝，先写 `revealCaret` 的失败用例（垂直、水平、
   两次 clamp、软换行），再补等价用例。
3. 按 Q-T87-2 移动/保留 hooks 文件，给 9 个访问器加注解与 KDoc；
   更新 `editor/README.md`。
4. 按 Q-T87-4 替换 `refreshViewport` 的 4 行，跑 V1 的等价用例。
5. 按 Q-T87-3 写 `conventions.md` §4 与 skill 的一行指向。
6. 跑 V7 的四条命令；按 V2/V3/V5/V6/V9 逐条核对。
7. 更新 `backlog.md` 与本任务单，写交接记录并提交。

## 阻塞

- **Q32 无设备**：`connectedDebugAndroidTest` 无法执行；只要求
  `compileDebugAndroidTestKotlin` 通过。

## 实现记录

- 基线（实现前实测）：`:app:testDebugUnitTest` **563** 例，0 failures /
  0 errors / 0 skipped（56 个测试类）。任务单写的 555 是 T-0085 的
  数值，T-0086 之后已增加。
- 接缝（Q-T87-1，无新增生产 API）：
  1. `EditorPointerState.scroller` → `by lazy(LazyThreadSafetyMode.NONE)`；
  2. `EditorPointerState.doubleTapDetector` → 同上；
  3. `EditorPointerState.context` 收窄为 `private val`，供两个 lazy 捕获。
  构造 holder 不再触碰 `ViewConfiguration` / `OverScroller`；首次
  fling、拖动滚动条或双击时才分配，仍在主线程，行为等价。
- 事实修正（Q-T87-1 的 `MockContext`）：compileSdk 36 的 `android.jar`
  已不含 `android.test.mock.*`，编译期即 `Unresolved reference`。测试
  改用 `ContextWrapper(null)`；两个 lazy 字段从不被滚动用例读取。
- 事实修正（Q-T87-2 的 import）：`app/src/androidTest` 中 23 个测试与
  hook 同包；其余 6 个在 `platform/...` 的仪器测试都没有引用 hook，
  因此搬家后 import 改动为 0。
- 事实修正（`isReturnDefaultValues`）：该开关下 `RectF(left, top,
  right, bottom)` 的构造函数体被去掉、参数不保存，所以水平用例用字段
  赋值构造 `caretRect`（测试内有注释）。
- 新增用例（8 例）：垂直向下最小移动、垂直向上最小移动、已可见时不
  动、文档末尾夹到 `maxScrollY()`（用越界 row 表达 stale row）、右界
  水平揭示、`maxLineWidth` 过小时的第二次 clamp、软换行保持
  `scrollX = 0`、`refreshViewport(true)` 与显式 `revealCaret(row)` 等价。
- 去重（Q-T87-4）：`refreshViewport(followCaret = true)` 现只调用
  `revealCaret(...)`；`git diff -w` 中该处之外无滚动逻辑改动。
- 搬移核对：git 识别为重命名（相似度 96%），差异只在文件头 KDoc
  （补源集说明），44 个声明逐字未改。

## 交接记录

- 日期：2026-12-14 11:56
- 分支与提交：`chore/t87-editor-test-debt`
  （`chore(editor): cover revealCaret and move test hooks to
  androidTest`），文档提交为本提交（分支 tip）。作者为
  `deepseek-v4p1-flash-1017 <high>`：按人类要求用 `--author` 指定
  名字，git 匹配到仓库内既有同名作者条目。
- 已完成：Q-T87-1/2/3/4 全部落地；V1–V10 逐条自检通过；hooks 文件
  从 main 逐字搬移到 androidTest。
- 未完成：无（Q32 无设备，仪器测试按 V8 只编译）。
- 测试结果：
  - `./gradlew --offline :app:ktlintCheck` → BUILD SUCCESSFUL
  - `./gradlew --offline :app:testDebugUnitTest` → BUILD SUCCESSFUL，
    571 例（563 + 8），0 failures / 0 errors / 0 skipped
  - `./gradlew --offline :app:assembleDebug` → BUILD SUCCESSFUL
  - `./gradlew --offline :app:compileDebugAndroidTestKotlin` →
    BUILD SUCCESSFUL
  - `rg --files app/src/main | rg EditorViewTestHooks` → 无输出
  - `rg -c '@VisibleForTesting' .../EditorView.kt` → 9
- 下一步建议：审查 `git diff -w` 的 hooks 搬移（只改 KDoc）
  与 `refreshViewport` 的等价替换。
