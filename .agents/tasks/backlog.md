# 任务：M2 日常可用

## 验收

| 编号 | 验收项 | 判定方法 |
|---|---|---|
| M2-A1 | 在 10 万文件的目录中，全局搜索首条结果 < 1 s | Macrobenchmark 或 tracing 计时；目录构成与参考机型见 Q31 |
| M2-A2 | 所有设置（字号、字体、行号、软换行、Tab、主题）重启后保留 | 仪器测试 + 手动用例（通过 `MoreMenu → Settings` 修改全局层 → 杀进程 → 重启；`EditorMenu` 的会话临时值不持久化） |
| M2-A3 | 主要页面通过 Compose UI 测试：标签页、文件树、查找/替换、全局搜索、设置 | Compose UI Test（仪器测试） |

## 欠帐

- [ ] **T-0024 关键流程 Compose UI 测试**（M1 遗留；无代码依赖，纯测试）
  - 范围：打开 → 输入 → 撤销 → 保存 → 重新打开核对内容的仪器测试；测试用 `DocumentIo` / `DocumentSaver` 假实现，不依赖真机 SAF。
  - 包含：把 `ui-test-junit4` 接到 CI 可跑的路径（若 CI 无模拟器，明确记录“仅本地/真机执行”并写入任务单）。
  - 验收：打开 → 输入 → 撤销 → 保存 → 重新打开流程在仪器测试中通过；测试失败时能定位到具体步骤。
  - 相关 skill：testing-qa、kotlin-compose-ui

- [ ] **T-0025 10 MB 性能基准（Macrobenchmark）**（M1 遗留性能验收；依赖 Q31 的测试文件与机型）
  - 范围：`androidx.benchmark` Macrobenchmark：打开 10 MB 文件首屏、滚动帧时长、空闲内存；结果记录在任务单交接记录中。
  - 验收：打开 10 MB 首屏 < 500 ms、>16 ms 帧 < 5%、空闲内存 < 150 MB 的实测值记录，未达标项给出原因与后续任务。
  - 需审批依赖：`androidx.benchmark:benchmark-macro-junit4`、`androidx.profileinstaller`（如缺）。
  - 相关 skill：perf-benchmark、android-build

## 4. M2 Backlog

### 4.1 多文档与标签页（roadmap §M2 “多标签页”）

- [x] **T-0037 会话层多文档支持**（依赖 T-0036）
  - 任务单：`T-0037-document-sessions.md` - Reviewed by HBcao（设备用例待补测）
  - 分支：`feat/m2-t37-document-sessions`
  - 范围：Kotlin 每标签 `EditorSession` + 每文档高亮；FFI 增加历史
    裁剪/取消/释放四个方法与共享 `SyntaxEngine`。

- [x] **T-0038 标签页 UI**（依赖 T-0037）
  - 任务单：`T-0038-tab-strip.md` - Reviewed by HBcao
  - 分支：`feat/m2-t38-tab-strip`
  - 范围：顶部标签栏、切换时序、关闭脏标签三选与 200 MiB 软提示 UI。

- [x] **T-0039 多草稿保存与恢复**（依赖 T-0037、T-0038、Q18）
  - 任务单：`T-0039-multi-draft-recovery.md` - Reviewed
  - 分支：`feat/m2-t39-multi-draft-recovery`
  - 范围：持久化 `tabId` 草稿（v2）与会话快照；启动恢复多标签并
    懒加载。

- [x] **T-0062 MoreMenu “创建新文件” “关闭文件” “退出”**（依赖 T-0039）
  - 任务单：`T-0062-more-menu-actions.md` - Reviewed by HBcao
  - 分支：`feat/m2-t62-more-menu-actions`
  - 范围：MoreMenu 新建/关闭/退出 + 命名对话框与双语文案。

### 4.2 工作区与文件树（roadmap §M2 “文件树”）

- [x] **T-0041 工作区打开与持久化**（依赖 T-0040、T-0048、Q19）
  - 任务单：`T-0041-workspace-open.md` - Reviewed
  - 分支：`feat/m2-t41-workspace-open`
  - 负责人：deepseek-v4.1-flash-1214
  - 范围：SAF 目录树选择与 TreePermissions、独立 DataStore 工作区状态、树授权引用计数与切换释放、DocumentIo 树授权来源；文件树 UI 归 T-0043。

- [x] **T-0042 文件树枚举（Rust/Kotlin 分工 + .gitignore）**（依赖 T-0041、Q21、Q22）
  - 任务单：`T-0042-workspace-enumeration.md` - Reviewed
  - 分支：`feat/m2-t42-workspace-enumeration`
  - 负责人：deepseek-v4.1-flash-1214
  - 范围：新建 `rcode-workspace` 分类器与 UniFFI 接口、Kotlin SAF 目录
    列举/忽略源读取、排序与上限；不含 UI、搜索与文件操作。

- [x] **T-0043 文件树 UI**
  - 任务单：`T-0043-file-tree-ui.md` - Reviewed
  - 分支：`feat/m2-t43-file-tree-ui`
  - 负责人：deepseek-v4.1-flash-1214
  - 范围：抽屉文件树、展开折叠、懒加载、忽略项灰显/开关、当前文件高亮与打开标签联动；不含文件操作（T-0063）。

- [x] **T-0063 文件树 新建/重命名/删除/剪切/粘贴**（依赖 T-0043）
  - 任务单：`T-0063-file-tree-file-operations.md` - Reviewed
  - 分支：`feat/m2-t63-file-tree-file-operations`
  - 负责人：deepseek-v4.1-flash-1214
  - 范围：文件树长按菜单的新建/重命名/删除/复制/剪切/粘贴与
    关闭文件夹，含 SAF 降级与打开标签联动。

### 4.3 当前文件查找/替换（roadmap §M2 “当前文件查找/替换，支持正则”）

- [ ] **T-0044 缓冲区查找/替换核心（Rust）**（依赖 Q24、Q25）
  - 范围：`rcode-buffer` 或 `rcode-search` 内的缓冲区内搜索：字面量 + 正则、大小写敏感、全词、增量（基于版本号与“上次匹配”游标）、匹配总数（有上限）；替换单个/全部（走既有 `replace_range` 生成一个撤销组）。不把全文复制到 Kotlin。
  - 验收：与 `regex` crate 语义对照的 proptest；全量替换是一个撤销步；空模式/零宽匹配不死循环（有界）；10 MB 文件单次 `find_next` < 4 ms（Criterion）。
  - 需审批依赖：`regex`（若允许用 `grep-regex` 复用 T-0046 的依赖可不新增，Q23）。
  - 相关 skill：rust-core、uniffi-bridge、testing-qa、perf-benchmark

- [ ] **T-0045 查找/替换 UI**（依赖 T-0044）
  - 范围：底栏 `Search` 按钮打开查找栏（M1 只有视觉反馈，T-0028 已留接口）；上一个/下一个、匹配计数、大小写/正则/全词开关、替换模式折叠、替换全部确认、`Esc`/返回关闭；匹配项在编辑器中高亮（与选区高亮分层，避免覆盖语法色）。
  - 验收：M2-A3 的查找页面 UI 测试通过；查找栏打开时输入法不遮挡目标行；替换后 dirty 与撤销行为正确。
  - 相关 skill：kotlin-compose-ui、editor-rendering、testing-qa

### 4.4 全局搜索（roadmap §M2 “全局搜索”）

- [ ] **T-0046 全局搜索核心（`rcode-search`）**（依赖 T-0041、T-0042、Q25、Q23）
  - 范围：`core/crates/rcode-search`：并发文件遍历（`ignore`）+ 行内匹配（`grep-regex`/`grep-searcher`）、二进制与超大文件跳过、结果流式回传（UniFFI 回调或分页拉取）、可取消、结果总数上限与 `truncated` 标记、每文件结果上限与上下文行数。
  - 包含：Criterion 基准 + 10 万文件实测；线程池与取消语义（`rayon` 或 std 线程 + `AtomicBool`）。
  - 需审批依赖：`ignore`、`grep-regex`、`grep-searcher`、`rayon`。
  - 验收：M2-A1（首条结果 < 1 s，10 万文件）在参考机型达成或给出基线校准数据；取消后线程在 200 ms 内退出；结果按文件分组到达且不丢行。
  - 相关 skill：rust-core、uniffi-bridge、perf-benchmark、testing-qa

- [ ] **T-0047 全局搜索 UI**（依赖 T-0046）
  - 范围：搜索面板/页面：查询输入、结果按文件分组、命中行预览与高亮片段、点击跳转到对应文件的对应行（打开标签并 `setSelection` + 滚动）、进度与取消、空结果与错误提示、结果上限提示。
  - 验收：M2-A3 的全局搜索页面 UI 测试通过；跳转后光标落在命中处且滚动到可见；大结果集滚动流畅（引用 T-0025 的帧指标方法）。
  - 相关 skill：kotlin-compose-ui、editor-rendering、testing-qa

### 4.5 设置与主题（roadmap §M2 “设置页”“主题”）

- [x] **T-0048 设置存储（DataStore）**（依赖 Q26；键清单已在任务单确定）
  - 任务单：`T-0048-settings-storage.md` - Reviewed by HBcao
  - 分支：`feat/m2-t48-settings-storage`
  - 范围：`platform/settings` + `SettingsRepository`：全局键、默认值
    与损坏回退。

- [x] **T-0064 Tab 宽度与软/硬 Tab（编辑器列模型）**（依赖 T-0048）
  - 任务单：`T-0064-tab-width-soft-tabs.md` - Reviewed
  - 分支：`feat/m2-t64-tab-width-soft-tabs`
  - 范围：Tab 列宽参数化（Rust/Kotlin）+ 软/硬 Tab 插入语义与设置
    接线。

- [x] **T-0049 设置页 UI 与接线**（依赖 T-0048、T-0064）
  - 任务单：`T-0049-settings-page.md` - Done
  - 分支：`feat/m2-t49-settings-page`
  - 范围：设置页 UI 分层合并（默认/全局/会话）。

- [x] **T-0050 主题：浅色/深色 + 跟随系统**（依赖 T-0048、T-0049）
  - 任务单：`T-0050-theme.md` - Reviewed by HBcao（设备项阻塞 Q32）
  - 分支：`feat/m2-t50-theme`
  - 范围：浅/深两套色板 + 跟随系统与对比度检查。

- [ ] **T-0072 Markdown 字体属性（粗体/斜体/删除线）**（依赖 T-0050）
  - 来源：Q28 的“Markdown 粗体/斜体/删除线/下划线进 M2”。2026-12-11 按人类裁决从 T-0050 拆出（T-0050 的 Q-T50-1）。
  - 背景：`rcode-syntax` 把 `text.emphasis`（斜体）与 `text.strong`（粗体）都映射到 `Category::MarkupEmphasis`；`rcode-ffi` 的 `HighlightSpan` 只有 `start_byte`/`end_byte`/`kind`，没有样式位；Kotlin 侧 `HighlightKind` 18 类穷举、`SyntaxColors.colorFor` 穷举，样式只能另开通道。
  - 范围：为高亮 span 增加字体样式（粗/斜/删除线/下划线位集），或在受控前提下扩展类目；Rust `Category`/`rcode-ffi` 的 `HighlightSpan` 新字段、Kotlin `HighlightKind` 映射与 `SyntaxHighlightRuns` 的 run 字段、`EditorView` 绘制（`Paint.isFakeBoldText` / `textSkewX` / `paintFlags` 删除线）；Markdown 查询映射（`emphasis`/`strong`/`strikethrough`）；`insta` 快照与 Rust↔Kotlin 对拍用例。
  - 不包含：主题色板与主题切换（T-0050）；代码语言的字体属性（M2 只做 Markdown）；打包斜体/粗体字体文件（Q27：M2 只有系统 `monospace`）；自定义主题/样式导入。
  - 待确认（建任务单时回答）：Q-T72-1 FFI 形状（推荐：保留冻结的 18 类目，给 `HighlightSpan` 增加 `style` 位集，避免类目爆炸与快照大改）；Q-T72-2 删除线/下划线的来源（Markdown 无原生下划线语法；推荐只做 `strikethrough` + `emphasis`/`strong`，下划线不做，需人类确认）；Q-T72-3 粗/斜用合成样式还是真实字体（推荐合成：`isFakeBoldText` + `textSkewX`，零体积、无字体打包）。
  - 验收：Markdown 粗/斜（/删除线）按语法渲染，浅/深主题下样式与颜色都正确；代码语言与纯文本样式不变；span 快照与 Rust/Kotlin 对拍通过；关闭高亮或切换到未支持语言时无残留样式；滚动/测量不回归（按 T-0025 的帧指标口径复核）。
  - 相关 skill：rust-core、uniffi-bridge、editor-rendering、testing-qa

- [ ] **T-0066 EditorMenu 会话层设置按标签隔离**（依赖 T-0049、T-0064）
  - 范围：`EditorMenu` 的会话临时设置从 `MainViewModel` 全局一份改为**每个标签一份**；当前标签的修改只影响该标签，切换标签时按“全局层 + 该标签的会话覆盖”重新合并有效值（字号、行号、软换行；Tab 的会话控件同理）；新建/恢复的标签无覆盖时使用全局值；关闭标签时释放其覆盖；`EditorMenu` 显示当前标签的有效值。仍**不持久化**：进程重启全部回到全局值，不写入 DataStore/草稿/会话快照。切换标签时按时序应用目标标签的字号/行号/软换行并重算 `EditorView` 几何与折行索引。
  - 不包含：全局设置页与 DataStore 行为（T-0049）、工作区设置层（M3）、按标签不同的字体（Q27 仍只 `monospace`，如将来需要另立）、会话覆盖持久化。
  - 会话层改为**每标签一份**，`effective = merge(defaults, global, tabOverrides)`，切换标签应用目标标签的有效值；仍不持久化，重启回到全局层。实现按修订后的 §1/§3/§4 执行；如实现中发现要改变分层或重启语义，仍需人类批准。
  - 验收：两个标签分别设置不同字号/行号/软换行，来回切换互不串扰且布局/命中/折行正确；新标签与重启后的标签使用全局值；无覆盖的标签跟随全局值变化，有覆盖的标签不受影响；关闭标签后其覆盖被释放；无任何 DataStore/草稿/快照写入；Compose UI 测试覆盖 EditorMenu 与标签切换。
  - 相关 skill：kotlin-compose-ui、editor-rendering、testing-qa

- [ ] **T-0067 换行符显示与智能 HOME 设置**（依赖 T-0048（新增键）、T-0049（设置页）、T-0009、T-0029 Q-T29-3；M2）
  - 来源：原 T-0049 范围中的“换行符显示（LF/CRLF）”与“智能 HOME 开关”，2026-12-10 按人类指示移出（T-0049 的 Q-T49-4 随之关闭）。
  - 范围：
    - 存储：`PersistedSettings` / `SettingsRepository` 新增 `show_line_endings`（Boolean，默认 `false`）与 `smart_home`（Boolean，默认 `false`，保持 M1 行为）；`platform/settings` 的键表与 README 同步；夹取/损坏回退沿用 T-0048。
    - 智能 HOME：开启后第一次 `HOME` 跳到行内首个非空白字符；光标已在该处时第二次 `HOME` 跳到第 0 列。`Shift+HOME` 的扩展语义、全空白行、`\t`/软 Tab 缩进与 `Ctrl+HOME` 保持不变。
    - 换行符显示：只读展示当前文件/每行使用的 LF 或 CRLF；不改变 `DocumentFormat` 的读写与保存语义（显式切换仍归 T-0054）。
    - UI：设置页两个开关（复用 T-0049 的页面结构）；显示位置按 Q-T67-2。
  - 不包含：LF/CRLF/BOM 的转换与“另存为”切换（T-0054）、自动缩进/`Shift+Tab`、`.editorconfig`、按语言的 HOME 行为。
  - 待确认（建任务单时回答）：Q-T67-1 智能 HOME 的判定边界与是否需要新 FFI（推荐：Kotlin 用现有行文本前缀判断，不加 FFI）；Q-T67-2 换行符显示位（推荐：底栏/状态区只读显示当前文件 EOL，逐行标记留到后续）；Q-T67-3 两个键与 UI 是否同属一个任务（推荐同属）。
  - 验收：`smart_home` 关闭时行为与 M1 完全一致；开启时多行/缩进/空白行/`Shift+HOME` 用例通过；`show_line_endings` 只影响显示，不改变文档字节、`version`、撤销栈与保存格式；两键重启后保留；设置页 UI 测试覆盖。
  - 相关 skill：kotlin-compose-ui、editor-rendering、testing-qa（若新增 Rust 查询再加 rust-core、uniffi-bridge）

- [ ] **T-0088 突出显示空格符**
  - 任务单：`T-0088-show-whitespace.md` - Review
  - 分支：`feat/m2-t88-show-whitespace`
  - 范围：按 `.agents/whitespace-rendering.md` 实现空格/Tab/行尾空白/
    换行标记、始终生效的控制/不可见字符绘制、主题色与设置开关。

### 4.6 文件生命周期（roadmap §M2 “外部文件变化检测”）

- [x] **T-0051 外部文件变化检测与冲突处理**（依赖 T-0048）
  - 任务单：`T-0051-external-file-change.md` - Reviewed
  - 分支：`feat/m2-t51-external-file-change`
  - 范围：三时机外部变化检测、基线/草稿 v3 兼容、静默可撤销重载、
    dirty 冲突（取消/重新读取/对比占位/覆盖）与保存前校验。

- [ ] **T-0061 文件对比**
  - 范围：在文件变化冲突时提供“对比”选项，也可手动选择两文件进行对比；修改前、修改后上下分栏显示（如果是横屏则左右分栏），可选择接受修改前/修改后
    功能类似 diff、git diff，以红色显示删除，绿色显示新增，光标在红色/绿色区域时显示菜单可选择该区域接受修改前/修改后。

### 4.7 维护（chore）

- [x] **T-0065 修复 main 上已有的 ktlint 违规（icons/MoreMenu）**（人类已批准，2026-12-09；已在 `feat/m2-t48-settings-storage` 上完成）
  - 背景：提交 `3034895` 引入的 `icons/File.kt`、`icons/Folder.kt`、`icons/FolderFilled.kt`（160 处缩进/链式调用）与 `ui/MoreMenu.kt`（import 顺序）使 `./gradlew :app:ktlintCheck` 在 main 上即为红色，阻塞 T-0048 的 V7。
  - 范围：只做格式化，不改逻辑；用 `./gradlew :app:ktlintFormat` 后人工核对 diff 仅限这 4 个文件，单独 `chore(ktlint): ...` 提交。
  - 验收：`:app:ktlintCheck` 全绿；diff 不改任何图标路径/菜单文案（已完成，见 T-0048 交接记录）。

- [x] **T-0069 恢复标签的 SAF 授权丢失与“丢弃并关闭”崩溃** - Done
  - 背景：安装新版本后，从会话快照恢复的 SAF 文件标签读不出内容（编辑器空白且不易察觉）。持久化的 URI 授权并不保证跨更新/重装存活（厂商 ROM、卸载重装、签名变化）；原行为是保留空标签 + 一次性 snackbar。另有一个崩溃：关闭脏标签选“丢弃”时，高亮 worker 已在后台 `close()` 旧 session，而 `EditorView` 仍指向它（`applyInstalledVisualState → setTabWidth → invalidateAll → viewport`），抛 `EditorSession object has already been destroyed`。
  - 范围：
    - `state/MainViewModel`（`closeTab` 先重绑视图再交给高亮 worker；恢复时先用 `ContentResolver.persistedUriPermissions` 判断授权是否还在，缺失则直接标为不可用；新增 `unavailableDocument`/`relinkRequest`/`requestRelink`/`relinkDocument`）
    - `platform/document`（`DocumentIo.holdsReadGrant`；provider 报非零 SIZE 却读到 0 字节视为读失败）
    - `editor/EditorView.applyInstalledVisualState` 只记录不刷新
    - `ui/MainScreen` 的常驻提示条与重新选择 picker
  - 不包含：外部文件变化检测（T-0051）；工作区树授权（T-0041）。
  - 相关 skill：kotlin-compose-ui、testing-qa

- [x] **T-0071 长按标题复制文件名/路径** - Done

- [x] **T-0070 持久化 SAF 授权在重启后丢失（取授权时机、校验与降级）**
  - 任务单：`T-0070-persisted-saf-grant.md` - Done
  - 分支：`fix/t70-persisted-saf-grant`
  - 范围：`PersistedGrantPolicy`、先取授权再读、精确释放与 JVM 单测。

- [x] **T-0068 修复 `EditorSettingsMenuTest` 对行号默认值的过时断言**
  - 任务单：`T-0068-editor-settings-menu-test.md` - Reviewed by HBcao（设备执行阻塞 Q32）
  - 分支：`chore/t68-editor-settings-menu-test`
  - 范围：只修测试断言与共享 `SettingsBaseline`，不改产品行为。

- [x] T-0074 ~ T-0085 编辑器视图解耦重构

- [x] **T-0086 修复 main 上 `ThemeLaunchHintTest` / `MainViewModelSettingsTest` 的编译错误（chore）**
  - 验收：`:app:testDebugUnitTest` 全绿；“缺失/损坏回退 SYSTEM”与“写入后可读回”两个语义仍有断言覆盖。
  - 分支：`chore/t86-launch-hint-tests`

- [x] **T-0087 编辑器测试债与测试配置清理（chore）**（T-0085 审查遗留）
  - 任务单：`T-0087-editor-test-debt.md` - Reviewed
  - 分支：`chore/t87-editor-test-debt`
  - 范围：`revealCaret()`/`refreshViewport(followCaret)` 的 JVM 测试与
    去重；44 个 test hook 移出 main 源集（或至少加
    `@VisibleForTesting`）；`isReturnDefaultValues` 的规则写进
    `conventions.md` §4。

- [x] **T-0073 输入法“复制”，“粘贴”，“全选”，“剪切”按钮不起作用**
  - Add `EditorInputConnection::performContextMenuAction` - Done

- [ ] **T-0089 软换行控制/不可见字符列宽对齐（T-0088 审查遗留）**
  - 背景：`LineLayoutBuilder` 已把 C0/DEL/C1 与不可见格式字符固定占 1 格，
    但 Kotlin `SoftWrap` 与 Rust `rcode-buffer::wrap` 的列模型仍把控制/格式
    字符计为 0 列；软换行时含大量控制字符的行会超出视觉行宽并被裁剪。
  - 范围：对齐 Kotlin/Rust 折行列模型与编辑器布局的固定占格规则；同步
    软换行夹具与测试；不改文档内容、复制语义或保存编码。
  - 验收：含控制/不可见字符的软换行行宽、行数、命中与 Rust
    `VisualIndex` 一致，不出现行溢出裁剪；相关 Kotlin/Rust 测试通过。
  - 相关 skill：rust-core、uniffi-bridge、kotlin-compose-ui、testing-qa

## 5. 候选任务（未纳入 `roadmap.md` §M2 范围，需人类批准）

以下条目来自 M1 的遗留备注，价值明确但会增加 M2 范围；**批准前不排期、不建任务单**。

- [ ] **T-0052 词级移动与删除**（T-0029 遗留）：`Ctrl+←/→`、`Ctrl+Backspace/Delete`，需要 `rcode-buffer` 的词边界 API（T-0016 的 `select_word_at` 不适用）；同时评估 `unicode-segmentation`（需 §6 审批）。
- [ ] **T-0053 外部入口与最近打开**（Q14 遗留）：`ACTION_VIEW`/`ACTION_EDIT` 接收外部文件、最近打开列表、新建空白文档。注意 `ACTION_VIEW` 与多标签的交互（新标签或替换当前标签）。
- [ ] **T-0054 保存格式显式切换**（T-0009 遗留）：状态栏显示 BOM/换行符，允许“另存为 LF/CRLF/带 BOM”，需扩展 `DocumentFormat` 语义与 A6 的往返契约。
- [ ] **T-0055 高亮大文件优化**：语法错误文档的错误树全量回退改为 dirty 局部回退；10 MB 首次全量解析的分片/降级（若 T-0025 证明影响可用性）。
- [ ] **T-0056 语言包按需加载**（T-0018）：按语言拆分 `.so` 或动态特性，目标是把 ≈5.8 MiB grammar 体积移出基础包。当前体积已被人类接受，优先级低。
- [ ] **T-0057 磁盘级崩溃恢复**（T-0010/T-0022 遗留，“M2 评估”）：journal 或启动检查；评估结论写入任务单即可，实现视结论。推荐 M2 只做启动时的半写文件清理 + 保存前重读校验，不做 journal（Q30）。
- [ ] **T-0058 大文件流式读取**（T-0012 遗留）：>64 MiB 文件的流式解码，当前硬上限 64 MiB 依赖“M2/流式读取”。
- [ ] **T-0059 无障碍支持**：编辑器 Canvas 的 `AccessibilityNodeProvider` 文本暴露、TalkBack 走查。
- [ ] **T-0060 剪贴板 M2 验证项**（T-0031 遗留）：复制多字节/跨行文本与系统剪贴板逐字节一致（可由 T-0024 的测试骨架覆盖，避免单开任务）。

## 待确认

**范围与模型（阻塞后续任务，优先回答）**

- [x] **Q16 多文档模型**：
  - Kotlin 每标签一个 `EditorSession`，M1 代码基本可复用，Rust 无全局状态；代价是内存与 FFI 调用量随标签数线性增长
- [x] **Q17 标签上限与关闭脏标签**：
  - 标签数量不设硬上限；按所有标签的 UTF-8 字节数（例如 200 MB）做软提示；关闭脏标签弹“保存 / 丢弃 / 取消”三选。
  - 撤销历史改成跨标签共享预算（例如全局 128 MiB，优先裁后台标签最旧的组）
  - 只有当前标签保留 SyntaxSession + HighlightCache，切走时释放；小于1–2 MB 的文档可保留高亮缓存作折中。
- [x] **Q18 启动恢复范围**：
  - 恢复上次的标签集合 + 顺序 + 各自草稿（T-0039），切换标签页时才真正读取文件
- [x] **Q19 工作区与单文件并存**：
  - 保留 M1 的“打开单个文件”，并新增“打开文件夹”；两者共用标签栏。
- [x] **Q20 文件树能力边界**：
  - 浏览 / 打开 / 新建/重命名/删除/移动。
- [x] **Q21 工作区访问方式**：
  - 先用 SAF `ACTION_OPEN_DOCUMENT_TREE` + 惰性列举，接受 10 万文件可能达不到 M2-A1 并据此校准指标；`MANAGE_EXTERNAL_STORAGE`/真实路径方案需 Play 申报
- [x] **Q22 `.gitignore` 语义**：
  - 使用 `ignore` crate 与 ripgrep 一致（嵌套 `.gitignore`、`.ignore`、全局 gitignore、`.git/info/exclude`）；忽略项文件名显示为灰色。

**依赖与实现**

- [x] **Q23 M2 新依赖审批汇总**（逐项按 `conventions.md` §6 在 PR 中回答）：
  - `ignore`、`grep-regex`、`grep-searcher`、`regex`、`rayon`、`androidx.datastore:datastore-preferences`、`androidx.benchmark:benchmark-macro-junit4`（+ `profileinstaller`）、可选 `unicode-segmentation`。
  - 任务进行时按需引入
- [x] **Q24 正则能力**：
  - 使用 Rust `regex`（不支持 lookaround/反向引用）。
- [x] **Q25 搜索上限与跳过规则**：
  - 结果上限: 1 000 条，超出标记 `truncated`
  - 每文件上限: 50 条
  - 单文件大小上限: 5 MB）
  - 跳过二进制: `grep-searcher` 的二进制检测
  - 是否搜索隐藏文件: 默认不搜，可开关
- [x] **Q26 设置存储与键集合**：
  - `DataStore Preferences`
  - 需要持久化的键清单与默认值在 T-0048 任务单再行讨论。
- [x] **Q27 字体**：
  - M2 只支持系统 `monospace`（推荐，零体积），暂不考虑打包字体。
- [x] **Q28 主题范围**：
  - 浅/深两套手写色板 + 跟随系统（推荐）
  - 暂时不做 VS Code 主题导入
  - Markdown 粗体/斜体/删除线/下划线进 M2。
- [x] **Q29 外部变化检测机制**：
  - SAF 元数据不可靠时用“前 4 KiB 哈希”作为兜底；
  - 冲突处理: 弹窗提供“取消 / 重新读取 / 对比 / 覆盖”（对比由 T-0061 实现；T-0051 Q-T51-2 统一了措辞）。
- [x] **Q30 磁盘级崩溃恢复**：
  - M2 只做启动清理 + 保存前重读校验（推荐），journal 留到 M3 之后。
- [x] **Q31 性能测试数据与机型**：
  - M2-A1 的 10 万文件目录构成（目录深度、平均文件大小、命中位置）与参考机型，与既有 M1 性能测试保持同一台机器（参考机型在任务单记录）。
- [x] **Q32 M1 欠账处置**：
  - T-0024 / T-0025 缺少设备，暂时搁置（M1 的关键流程 UI 测试与性能验收尚无实测，且 M2-A1 需要同一套基准设施）。

**设置分层**

- [x] **Q33 设置分层与持久化边界**：
  - 优先级从低到高：**默认（代码硬编码）→ 全局（DataStore）→ 工作区（M3 预留：当前文件夹 `.rcode/settings.toml`）→ 会话（内存）**。
  - `EditorMenu`（Edit 菜单）修改的是**会话临时设置**，只改内存、不持久化；`MoreMenu → Settings` 设置页才写全局层。
