# 任务：M2 日常可用（草稿）

- **里程碑**：M2（`roadmap.md` §M2）
- **状态**：Ready（2026-12-04 09:17 起草）。本文件只做拆解与提问，未创建任务单。
- **上游**：M1 已归档到 `tasks/m1/backlog.md`。M1 的 A1–A3、A12 尚无实测结果（见下方“M1 欠账”），M2 的部分验收依赖这两个任务。
- **范围原则**：只有 `roadmap.md` §M2 列出的 7 项功能是 M2 承诺范围。除此之外的遗留项一律放进“候选任务”，需人类批准后才算进 M2。修改范围仍需 ADR（`roadmap.md` §变更规则）。

## 1. roadmap M2 验收（编号化，供任务引用）

| 编号 | 验收项 | 判定方法 |
|---|---|---|
| M2-A1 | 在 10 万文件的目录中，全局搜索首条结果 < 1 s | Macrobenchmark 或 tracing 计时；目录构成与参考机型见 Q31 |
| M2-A2 | 所有设置（字号、字体、行号、软换行、Tab、主题）重启后保留 | 仪器测试 + 手动用例（通过 `MoreMenu → Settings` 修改全局层 → 杀进程 → 重启；`EditorMenu` 的会话临时值按 ADR-0008 不持久化） |
| M2-A3 | 主要页面通过 Compose UI 测试：标签页、文件树、查找/替换、全局搜索、设置 | Compose UI Test（仪器测试） |

## 2. 依赖图（实施顺序）

```
M1 欠账（并行，先跑基线）
  T-0024 Compose UI 测试 ─┬─► 供 T-0038/T-0043/T-0045/T-0047/T-0049 的 UI 测试复用
  T-0025 10 MB 基准      ─┴─► 供 T-0044/T-0046/T-0055 对照

多文档主线
  T-0036 ADR-0005 多文档模型
     └─► T-0037 会话层多文档 ──► T-0038 标签页 UI ──► T-0039 多草稿与工作区恢复

工作区主线
  T-0036 ─► T-0040 ADR-0006 工作区访问方式（SAF tree vs 全盘）
     └─► T-0041 工作区打开（SAF tree）──► T-0042 文件树枚举 ──► T-0043 文件树 UI

搜索主线
  T-0044 当前文件查找（Rust，无新依赖风险低）──► T-0045 查找/替换 UI
  T-0041 + T-0042 ─► T-0046 全局搜索（rcode-search）──► T-0047 全局搜索 UI
  T-0046 ──► 100k 文件性能验收（M2-A1）

设置/主题主线（可与上面并行，但尽早落地，其它任务要用它持久化）
  ADR-0008 设置分层（默认 → 全局 → 工作区(M3) → 会话）
  T-0048 设置存储（DataStore，全局层）──► T-0049 设置页 UI ──► T-0050 主题（浅/深 + 跟随系统）──► T-0072 Markdown 字体属性
  T-0048 ──► T-0064 Tab 宽度与软/硬 Tab ──► T-0049 的 Tab 控件
  T-0049 ──► T-0066 EditorMenu 会话层按标签隔离（ADR-0008 已修订）
  T-0049 ──► M2-A2 验收

文件生命周期
  T-0051 外部文件变化检测（依赖 T-0048；可与 T-0049 并行）
```

## 3. M1 欠账（P0，沿用原编号，先于 M2 新功能）

- [ ] **T-0024 关键流程 Compose UI 测试**（M1-A12；无代码依赖，纯测试）
  - 范围：打开 → 输入 → 撤销 → 保存 → 重新打开核对内容的仪器测试；测试用 `DocumentIo` / `DocumentSaver` 假实现，不依赖真机 SAF。
  - 包含：把 `ui-test-junit4` 接到 CI 可跑的路径（若 CI 无模拟器，明确记录“仅本地/真机执行”并写入任务单）。
  - 验收：A12 流程在仪器测试中通过；测试失败时能定位到具体步骤。
  - 相关 skill：testing-qa、kotlin-compose-ui

- [ ] **T-0025 10 MB 性能基准（Macrobenchmark）**（M1-A1/A2/A3；依赖 Q10/Q31 的测试文件与机型）
  - 范围：`androidx.benchmark` Macrobenchmark：打开 10 MB 文件首屏、滚动帧时长、空闲内存；结果写入 `docs/` 并校准 `goals.md` §5。
  - 验收：A1 < 500 ms、A2 >16 ms 帧 < 5%、A3 内存 < 150 MB 的实测值记录，未达标项给出原因与后续任务。
  - 需审批依赖：`androidx.benchmark:benchmark-macro-junit4`、`androidx.profileinstaller`（如缺）。
  - 相关 skill：perf-benchmark、android-build

## 4. M2 Backlog

### 4.1 多文档与标签页（roadmap §M2 “多标签页”）

- [x] **T-0036 ADR-0005：多文档会话模型与标签页语义**（依赖 Q16、Q17、Q18）
  - 范围：决定 Rust 侧多文档方案（推荐 A：Kotlin 每个标签持有一个 `EditorSession`，Rust 不引入全局文档注册表；备选 B：`rcode-ffi` 增加文档 id 注册表）。同时确定：标签上限、关闭脏标签的三选（保存/丢弃/取消）、draft-key 与文档 id 的映射、切换标签时视图状态（scrollX/scrollY/光标/折叠）归属、`document_id` 的含义（M1 中由 Kotlin 每次打开 +1）。
  - 验收：ADR 记录取舍与代价（内存/FFI 调用量/`SyntaxSession` 生命周期）、被否决方案与理由；人类批准为 Accepted。
  - 相关 skill：uniffi-bridge、editor-rendering、kotlin-compose-ui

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

- [x] **T-0040 ADR-0006：工作区文件访问方式（SAF tree vs 全盘路径）**（依赖 Q19、Q20、Q21）
  - 草稿 `decisions/0006-workspace-file-access.md` - Accepted
  - 背景：`ignore` crate 需要真实路径；SAF tree 只能经 `DocumentsContract`/`ContentResolver` 逐目录查询，10 万文件枚举可能远慢于 M2-A1。备选：`MANAGE_EXTERNAL_STORAGE`（Play 需申报）、`ACTION_OPEN_DOCUMENT_TREE` 分目录惰性列举、或两者并存。
  - 决定方向：只用 SAF 目录树、不新增权限；Kotlin 持有 DFS + SAF I/O，Rust `rcode-workspace` 只做 `.gitignore` 匹配与排序；搜索为“Kotlin 分批读 + Rust 分批搜”；M2-A1 按 ADR §7 口径实测后判定。
  - 验收：ADR 给出 M2 的确定方案与 M2-A1 的可达性判断；明确 `.gitignore` 匹配在哪一侧（`ignore` crate 只用于匹配相对路径亦可）；人类批准为 Accepted。

- [ ] **T-0041 工作区打开与持久化**（依赖 T-0040、Q19）
  - 范围：`ACTION_OPEN_DOCUMENT_TREE` 选择目录、`takePersistableUriPermission`、工作区状态（URI、显示名）持久化到 `DataStore`（T-0048）；与“打开单个文件”并存；切换工作区时按引用计数释放旧树授权（ADR-0006 §2，不立即释放仍被标签引用的树）；无持久权限时降级为“只读/不可用”提示。
  - 验收：重启后工作区自动恢复；权限失效有可见提示且不崩溃；释放权限不误伤仍打开的标签。

- [ ] **T-0042 文件树枚举（Rust/Kotlin 分工 + .gitignore）**（依赖 T-0041、Q21、Q22）
  - 范围：`core/crates/rcode-workspace`（新 crate）或 `rcode-search` 的子模块：给定目录枚举（惰性、可取消、排序：目录优先 + 名称）、`.gitignore`/`.ignore`/全局 gitignore 匹配、文件数上限与截断标记。SAF 路径下由 Kotlin 提供“读目录”回调，Rust 只做匹配与排序；真实路径下用 `ignore::WalkBuilder`。
  - 注：ADR-0006 草案提议 M2 不引入 Rust→Kotlin 回调（Kotlin 持有 DFS 并逐目录调用 `WorkspaceClassifier`），也不使用 `WalkBuilder`、不支持全局 gitignore；以批准的 ADR 为准。
  - 包含：Criterion 基准（10 万文件）；`ignore` 语义与 ripgrep 一致的回归用例。
  - 需审批依赖：`ignore`（Q23）。
  - 验收：10 万文件目录首屏目录树 < 300 ms（惰性，只列展开层）；被忽略项不出现；与 `git check-ignore` 对照的用例通过。

- [ ] **T-0043 文件树 UI**（依赖 T-0042、Q20）
  - 范围：侧栏/抽屉（`Drawer` 或 `ModalNavigationDrawer`）、展开/折叠、目录懒加载、文件图标（复用 `icons/` File, FolderFilled, Folder）、当前文件高亮、点击打开到新标签或当前标签（按 Q 结论）、刷新与“隐藏被忽略项”开关。
  - 不包含：新建/重命名/删除/剪贴/粘贴。
  - 验收：10 万文件目录中展开与滚动不阻塞 UI（枚举在 `Dispatchers.IO`/Rust 线程）；点击文件与标签联动正确；M2-A3 的文件树页面 UI 测试通过。

- [ ] **T-0063 文件树 新建/重命名/删除/剪贴/粘贴**（依赖 T-0043）
  - 范围：文件树中的文件长按菜单“复制/剪贴/重命名/删除”，文件夹长按菜单“复制/剪贴/重命名/删除/创建新文件/创建新文件夹”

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
  - 需审批依赖：`ignore`、`grep-regex`、`grep-searcher`、`rayon`（Q23；ADR-0006 草案提议 M2 不引入 `rayon`，以批准的 ADR 为准）。
  - 验收：M2-A1（首条结果 < 1 s，10 万文件）在参考机型达成或给出 A1 校准数据；取消后线程在 200 ms 内退出；结果按文件分组到达且不丢行。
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

- [x] **T-0064 Tab 宽度与软/硬 Tab（编辑器列模型）**（依赖 T-0048、ADR-0007、ADR-0008；ADR-0003 不修改）
  - 任务单：`T-0064-tab-width-soft-tabs.md` - Reviewed
  - 分支：`feat/m2-t64-tab-width-soft-tabs`
  - 范围：Tab 列宽参数化（Rust/Kotlin）+ 软/硬 Tab 插入语义与设置
    接线。

- [x] **T-0049 设置页 UI 与接线**（依赖 T-0048、T-0064（Tab 控件）、ADR-0008、Q26、Q27）
  - 任务单：`T-0049-settings-page.md` - Done
  - 分支：`feat/m2-t49-settings-page`
  - 范围：设置页 UI + ADR-0008 分层合并（默认/全局/会话）。

- [x] **T-0050 主题：浅色/深色 + 跟随系统**（依赖 T-0048、T-0049、Q28）
  - 任务单：`T-0050-theme.md` - Reviewed by HBcao（设备项阻塞 Q32）
  - 分支：`feat/m2-t50-theme`
  - 范围：浅/深两套色板 + 跟随系统与对比度检查。

- [ ] **T-0072 Markdown 字体属性（粗体/斜体/删除线）**（依赖 T-0050、ADR-0004 修订、Q28）
  - 来源：Q28 的“Markdown 粗体/斜体/删除线/下划线进 M2”。2026-12-11 按人类裁决从 T-0050 拆出（T-0050 的 Q-T50-1）。
  - 背景：`rcode-syntax` 把 `text.emphasis`（斜体）与 `text.strong`（粗体）都映射到 `Category::MarkupEmphasis`（ADR-0004 §4 已记录的粒度损失）；`rcode-ffi` 的 `HighlightSpan` 只有 `start_byte`/`end_byte`/`kind`，没有样式位；Kotlin 侧 `HighlightKind` 18 类穷举、`SyntaxColors.colorFor` 穷举，样式只能另开通道。
  - 范围：为高亮 span 增加字体样式（粗/斜/删除线/下划线位集），或在受控前提下扩展类目；Rust `Category`/`rcode-ffi` 的 `HighlightSpan` 新字段、Kotlin `HighlightKind` 映射与 `SyntaxHighlightRuns` 的 run 字段、`EditorView` 绘制（`Paint.isFakeBoldText` / `textSkewX` / `paintFlags` 删除线）；Markdown 查询映射（`emphasis`/`strong`/`strikethrough`）；`insta` 快照与 Rust↔Kotlin 对拍用例；ADR-0004 修订（新增决策，需人类批准 Accepted）。
  - 不包含：主题色板与主题切换（T-0050）；代码语言的字体属性（M2 只做 Markdown）；打包斜体/粗体字体文件（Q27：M2 只有系统 `monospace`）；自定义主题/样式导入。
  - 待确认（建任务单时回答）：Q-T72-1 FFI 形状（推荐：保留冻结的 18 类目，给 `HighlightSpan` 增加 `style` 位集，避免类目爆炸与快照大改）；Q-T72-2 删除线/下划线的来源（Markdown 无原生下划线语法；推荐只做 `strikethrough` + `emphasis`/`strong`，下划线不做，需人类确认）；Q-T72-3 粗/斜用合成样式还是真实字体（推荐合成：`isFakeBoldText` + `textSkewX`，零体积、无字体打包）。
  - 验收：Markdown 粗/斜（/删除线）按语法渲染，浅/深主题下样式与颜色都正确；代码语言与纯文本样式不变；span 快照与 Rust/Kotlin 对拍通过；关闭高亮或切换到未支持语言时无残留样式；滚动/测量不回归（按 T-0025 的帧指标口径复核）。
  - 相关 skill：rust-core、uniffi-bridge、editor-rendering、testing-qa

- [ ] **T-0066 EditorMenu 会话层设置按标签隔离**（依赖 T-0049、T-0064（若 Tab 提供会话控件）、ADR-0008（已修订））
  - 范围：`EditorMenu` 的会话临时设置从 `MainViewModel` 全局一份改为**每个标签一份**；当前标签的修改只影响该标签，切换标签时按“全局层 + 该标签的会话覆盖”重新合并有效值（字号、行号、软换行；Tab 的会话控件同理）；新建/恢复的标签无覆盖时使用全局值；关闭标签时释放其覆盖；`EditorMenu` 显示当前标签的有效值。仍**不持久化**：进程重启全部回到全局值，不写入 DataStore/草稿/会话快照。切换标签时按 ADR-0005 §3 的时序应用目标标签的字号/行号/软换行并重算 `EditorView` 几何与折行索引。
  - 不包含：全局设置页与 DataStore 行为（T-0049）、工作区设置层（M3）、按标签不同的字体（Q27 仍只 `monospace`，如将来需要另立）、会话覆盖持久化。
  - ADR-0008 已修订（2026-12-09 20:25）：会话层改为**每标签一份**，`effective = merge(defaults, global, tabOverrides)`，切换标签按 ADR-0005 §3 应用目标标签的有效值；仍不持久化，重启回到全局层。实现按修订后的 §1/§3/§4 执行；如实现中发现要改变分层或重启语义，仍需人类批准。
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

### 4.6 文件生命周期（roadmap §M2 “外部文件变化检测”）

- [ ] **T-0051 外部文件变化检测与冲突处理**（依赖 T-0048、Q29）
  - 范围：在标签激活、应用回到前台、保存前三个时机检查当前文件的外部变化（SAF 用 `OpenableColumns.SIZE` + `lastModified`，不可靠时用前 4 KiB 哈希，Q29）；变化且本地 dirty 时提示“重载 / 保留我的内容 / 另存为”，不自动合并；未 dirty 时静默重载并保留光标附近位置。
  - 包含：草稿记录补充 `externalSize`/`externalMtime`/`externalHash`（格式版本 +1，旧草稿视为无基线）；保存前重读校验（与 T-0010 的备份事务衔接）。
  - 验收：仪器测试模拟“外部改写 + 本地 dirty”三种选择的最终内容；旧版本草稿文件仍可读；重载清空撤销历史并保持语言/选区语义正确。
  - 相关 skill：kotlin-compose-ui、testing-qa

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

#### 4.8 编辑器视图解耦重构（T-0074–T-0085）

- **背景**：`editor/EditorView.kt` 已 3800 行（103 个字段、119 个 `private fun`、21 个 `override`、32 个 test hook）。键盘/IME、鼠标、触摸、选区、滚动、布局、绘制、文档绑定全在一个类里：改任一条输入链路要通读全文件，`T-0073` 这类 IME 缺陷的定位成本也来自这里。
- **终态**：`EditorView.kt` ≤ 300 行，只保留构造参数、状态持有者的组装、`EditorViewHost` 实现和 21 个 `override`（每个 1–3 行委派）。
- **不做**：不改变任何用户可见行为；不重命名包（仍是 `com.hbcao.rcode.editor`）；不新增依赖；不动 Rust/FFI；不顺手修 `T-0073` 的 IME 缺陷。
- **约束**：每个任务单独分支（`refactor/t7x-editor-*`）、单独提交，提交信息用 `refactor(editor): …`；提交前 `./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug` 必须通过，仪器测试按 `Q32` 记录（无设备时只编译、不声称通过）。
- **顺序**：T-0074 → T-0075 → T-0076 → … → T-0085 严格串行（每一步都要保持编译与测试通过，后一步才允许依赖前一步的接口）。
- **测试欠账（T-0076/T-0077 审查记录）**：控制器已只依赖 `EditorViewHost`，假 host JVM 单测已可行（取窗、gutter 同步、`MAX_VIEWPORT_LINES` 夹取；渲染器的版本门控与 run 重建）。T-0075/T-0076/T-0077 按批准结论未新增测试。建议在 T-0085 或单独 `chore` 任务补 `EditorLayoutController` 与 `EditorRenderer` 的假 host 单测。
- **可见性欠账（T-0079 审查记录；T-0080 按 Q-T80-3 修正）**：
  `EditorScrollController` 的
  `maxScrollX`/`maxScrollY`/`contentHeight`/`clampScrollOffsets`/
  `revealCaretHorizontally` 暂为 public：除了 `EditorView` 的
  `onFling` 与测试钩子，T-0080 搬完的
  `EditorSelectionController.refreshSelectionVisual`（“滚到光标”）与
  `EditorLayoutController` 的 `clampScrollOffsets` 回调仍在用它们；搬
  它们的人不能改语句，否则违反“逐字搬移”。收口：T-0082 按
  Q-T82-6 把 `onFling` 的 scroller 调用收进
  `EditorScrollController.fling`，`maxScrollX`/`maxScrollY` 不再有
  滚动控制器外的产出调用者（**已落地**，见
  `T-0082-editor-pointer-controller.md` 的“实现记录” 3）；
  `contentHeight`/`clampScrollOffsets`/`revealCaretHorizontally` 在
  T-0080 之后仍被选区控制器与布局回调使用，无法收窄。这些成员统一到
  T-0085 复核（可先把三者合并成 `revealCaret()` 再收窄）；T-0085 复核
  `EditorScrollController` 不再有超出 `EditorView` 所需的 public
  成员。
- **目标结构**（最终文件，均在同包）：

| 文件 | 职责 |
|---|---|
| `EditorView.kt` | 构造参数、状态组装、`EditorViewHost` 实现、只做委派的 override |
| `EditorViewHost.kt` | 窄接口：View 原语（尺寸/内边距/焦点/attach/density/post/invalidate/IME 显示）+ session + 6 个对外回调 |
| `EditorViewState.kt` | `EditorLayoutState` / `EditorSelectionInteractionState` / `EditorPaintState` / `EditorInputState`，只存状态、无行为 |
| `EditorViewConstants.kt` | 常量、`dp`/`sp`、`createHandlePath(halfSize, rotate, mirrored)` 纯函数 |
| `EditorLayoutController.kt` | `viewport` 取窗、行/段排版、布局缓存、光标与 gutter 几何、行号标签 |
| `EditorRenderer.kt` | `onDraw`、行号、手柄、滚动条、语法 Paint、高亮版本应用 |
| `EditorHitTester.kt` | 屏幕坐标 → UTF-8 字节（点击、拖动、长行加宽测量） |
| `EditorScrollController.kt` | `scrollX/scrollY`、fling、滚动条拖动、夹取与“滚到光标” |
| `EditorSelectionController.kt` | 长按/双击/选词/手柄拖动/边缘自动滚动/选区矩形与手柄中心 |
| `EditorClipboardController.kt` | 复制/剪切/粘贴、浮动菜单的显示/隐藏/定位 |
| `EditorPointerController.kt` | 触摸/鼠标/手势、焦点与窗口焦点、attach/detach、IME 可见性、输入抑制 |
| `EditorKeyInputController.kt` | IME 桥（`commitText` 等）、硬件键分发与快捷键、底栏镜像回调 |
| `EditorDocumentBinder.kt` | `onDocumentOpened`/`showDocument`/`rebindSession`/`restoreScroll`/组合提交 |
| `EditorAppearance.kt` | `applySettings`、字号/行号/软换行/Tab/配色 |
| `EditorViewTestHooks.kt` | 32 个 `internal fun …ForTest()`（签名不变，androidTest 直接调用） |

- [x] **T-0074 状态分组与常量抽取（重构 1/12，无行为变化）** - Reviewed by HBcao
  - 范围：新建 `EditorViewState.kt`，把 103 个字段按 5 组（paint / layout / selectionInteraction / pointer / input）搬进 `internal class`，字段仍 `internal var`；新建 `EditorViewConstants.kt`，搬 companion 常量与 `dp`/`sp`，`createHandlePath` 改为纯函数、显式传入 `halfSize`（消除对后初始化字段的隐式依赖）；`EditorView` 只改字段引用路径。

- [x] **T-0075 `EditorViewHost` 窄接口与回调收敛**（依赖 T-0074）
  - 任务单：`T-0075-editor-view-host.md` - Reviewed by claude-haiku-5-5
  - 分支：`refactor/t75-editor-host`
  - 范围：`EditorViewHost` 窄接口 + 回调收敛，保持对外签名不变。

- [x] **T-0076 布局控制器 `EditorLayoutController`**（依赖 T-0075）
  - 任务单：`T-0076-editor-layout-controller.md` - Reviewed
  - 分支：`refactor/t76-editor-layout`
  - 范围：取窗/排版/布局缓存/光标与 gutter 几何。

- [x] **T-0077 渲染器 `EditorRenderer`**（依赖 T-0076）
  - 任务单：`T-0077-editor-renderer.md` - Reviewed
  - 分支：`refactor/t77-editor-renderer`
  - 范围：`onDraw`、行号、手柄、滚动条与语法 Paint。

- [x] **T-0078 命中测试 `EditorHitTester`**（依赖 T-0076）
  - 任务单：`T-0078-editor-hit-tester.md` - Reviewed
  - 分支：`refactor/t78-editor-hit-tester`
  - 范围：屏幕坐标 → UTF-8 字节的点击/拖动命中与长行测量。

- [x] **T-0079 滚动控制器 `EditorScrollController`**（依赖 T-0076）
  - 任务单：`T-0079-editor-scroll-controller.md` - Reviewed
  - 分支：`refactor/t79-editor-scroll`
  - 范围：像素滚动、fling、滚动条与视口刷新。

- [x] **T-0080 选区控制器 `EditorSelectionController`**（依赖 T-0078、
  T-0079）
  - 任务单：`T-0080-editor-selection-controller.md` - Reviewed
  - 分支：`refactor/t80-editor-selection`
  - 范围：长按/双击/手柄拖动/边缘滚动/选区几何与 IME 上报。
  - 实现记录：`EditorView.kt` 2497 → **1999** 行、`private fun`
    63 → **37**；新增控制器 596 行；`EditorViewHost` 新增
    `updateImeSelection`；构造签名多一个 `pointer` 参数（见任务单
    “实现记录” 2）。

- [x] **T-0081 剪贴板与浮动菜单控制器
  `EditorClipboardController`**（依赖 T-0080）
  - 任务单 `T-0081-editor-clipboard-controller.md` - Reviewed
  - 实现分支 `refactor/t81-editor-clipboard`
  - 范围：搬 `dismissSelectionMenu`、`hideSelectionMenuForScroll`、
    `showPendingSelectionMenu`、`showSelectionMenu`、
    `clipboardManager`、`clipboardPlainText`、`copySelection`、
    `pasteFromClipboard` 与两个 `toast` 重载（171 行、10 个
    `private fun`），加上菜单定位；`selectionMenu` 改为视图构造后
    注入；1 MiB 上限与“截断不剪切”规则不变。
  - 实现记录：`EditorView.kt` 1999 → **1825** 行、`private fun`
    37 → **27**（`override fun` 28、`override val` 19、`ForTest` 32
    不变）；新增控制器 264 行；无行为变化，V1–V10 全部核对。

- [ ] **T-0082 指针输入控制器 `EditorPointerController`**（依赖 T-0080、T-0081）
  - 任务单 `T-0082-editor-pointer-controller.md` - Review
  - 分支 `refactor/t82-editor-pointer`
  - 范围：搬 `onTouchEvent` 主体、`onGenericMotionEvent`、
    `performClick` 的调用点、`gestureDetector`/`DoubleTapDetector`
    接线、鼠标路径（`handleMouseEvent`、`beginMousePress`、
    `showContextMenuAt`、`isInsideSelection`、`isShiftHeld`）、
    `onFocusChanged`、`onWindowFocusChanged`、`onAttachedToWindow`、
    `onDetachedFromWindow`、`setInputSuppressed`、`isKeyboardVisible`、
    `keyboardOpenAtWindowFocusLoss`（约 390 行）；`showKeyboard`
    留作 host 实现。
  - 实现记录：`EditorView.kt` 1825 → **1484** 行、新增控制器 **482** 行；
    `private fun` 27 → **20**（少一个来自 Q-T82-4）；
    `override fun` 视图 23 + 控制器内手势回调 5 = 28。

- [ ] **T-0083 键盘与 IME 控制器 `EditorKeyInputController`**（依赖 T-0080、T-0081、T-0082）
  - 任务单 `T-0083-editor-key-input-controller.md`（待起草）
  - 注（T-0082）：`EditorPointerController` 的两个临时接缝
    `finishComposition`/`resetHardwareState` 在本任务换成
    `EditorKeyInputController` 的方法；`showKeyboard`/`openSoftKeyboard`
    仍是视图的 host 实现。`EditorView` 的 `performEditorKey` 等键盘
    路径还会用到 `selection.anchorForExtension()`（Q-T82-4 已搬好）。
  - 范围：搬 `onCreateInputConnection` 的 `EditorInfo` 填充、IME 桥（`commitText`/`setComposingText`/`finishComposingText`/`deleteSurroundingText*`/`textBefore/AfterCursor`/`selectedTextForIme`/`setSelectionFromIme`/`byteOffsetForUtf16`/`handleImeKeyEvent`）、`performEditorKey`、`isArrowKey`/`isEditorKey`、`handleHardwareKey`、`strokeOf`、`performKeyCommand`、`extendCaretBy`、`moveCaretToTarget`、`selectionAnchorForExtension`、`finishComposingForCaretMove`、硬件修饰键与底栏高亮镜像、底栏文本动作（`insertTextBarAction`/`insertTabBarAction`/`moveCaret*BarAction`/`undo/redoBarAction`/`finishBarAction`/`moveCaretVertically`/`tabText`）。
  - 注意：`EditorInputConnection` 依赖的 11 个 `internal fun` 签名不得变化；`inputSuppressed` 语义（T-0049）保持不变。
  - 注（T-0082 Q-T82-4）：`selectionAnchorForExtension` 已在
    T-0082 搬入 `EditorSelectionController`；本任务直接复用，不再搬。
  - 验收：`EditorKeyboardInstrumentedTest`、`EditorKeyCommandsTest`、`BottomActionBarInstrumentedTest`、`EditorInputHandlerTest`。
  - 相关 skill：editor-rendering、testing-qa

- [ ] **T-0084 文档绑定与外观设置 `EditorDocumentBinder` / `EditorAppearance`**（依赖 T-0083）
  - 备注（T-0077）：`applyHighlightedVersion` 的公共委派留在视图（`MainScreen.kt:478` 调用，签名不变），归 T-0085 收尾。
  - 范围：搬 `onDocumentOpened`、`showDocument`、`rebindSession`、`applyInstalledVisualState`、`isComposing`/`commitComposition`/`abandonComposition`、`scrollOffsets`、`applySettings`、`setSoftTabs`、`setTabWidth`、`setSoftWrap`、`requestWrapColumnsIfNeeded`、`setInstalledWrapColumns`、`setTextSizeSp`、`setLineNumbersVisible`、`setColors`、`invalidateAll`、`setShiftSelecting`。
  - 验收：`EditorTabSwitchInstrumentedTest`、`EditorSettingsInstrumentedTest`、`DocumentSessionsInstrumentedTest`、`EditorDocumentOpenInstrumentedTest`、`EditorViewSettingsTest`、`TabWidthParityTest`。
  - 相关 skill：editor-rendering、testing-qa

- [ ] **T-0085 收尾：`EditorView` 只剩 override，test hook 归位，模块 README**（依赖 T-0084；完成后解除 T-0073 阻塞）
  - 范围：`EditorView.kt` 删除全部已迁出的 `private fun`，21 个 `override` 改成 1–3 行委派；32 个 test hook 搬到 `EditorViewTestHooks.kt`（签名不变）；新增 `editor/README.md`（职责、状态所有权、控制器边界、绘制约束）；核对 `EditorView.kt` ≤ 300 行、`wc -l` 与 `rg -c 'private fun'` 结果写入任务单；复核 §4.8 “可见性欠账”，把 `EditorScrollController` 中只服务 `EditorView` 的成员收为 `private`。
  - 验收：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug` 通过；instrumented 测试清单在设备可用时全跑、无设备时记 Q32；`EditorView` 不再出现布局/绘制/手势实现代码。
  - 相关 skill：editor-rendering、testing-qa、task-handoff

- [x] **T-0086 修复 main 上 `ThemeLaunchHintTest` / `MainViewModelSettingsTest` 的编译错误（chore）**
  - 验收：`:app:testDebugUnitTest` 全绿；“缺失/损坏回退 SYSTEM”与“写入后可读回”两个语义仍有断言覆盖。
  - 分支：`chore/t86-launch-hint-tests`

- [ ] **T-0073 输入法“复制”，“粘贴”，“全选”，“剪贴”按钮不起作用**（**推迟**：依赖 T-0085 完成后再排期，届时在 `EditorKeyInputController`/`EditorInputConnection` 上定位 `performContextMenuAction` 路径）

## 5. 候选任务（未纳入 `roadmap.md` §M2 范围，需人类批准）

以下条目来自 M1 的遗留备注，价值明确但会增加 M2 范围；**批准前不排期、不建任务单**。

- [ ] **T-0052 词级移动与删除**（T-0029 遗留）：`Ctrl+←/→`、`Ctrl+Backspace/Delete`，需要 `rcode-buffer` 的词边界 API（T-0016 的 `select_word_at` 不适用）；同时评估 `unicode-segmentation`（需 §6 审批）。
- [ ] **T-0053 外部入口与最近打开**（Q14 遗留）：`ACTION_VIEW`/`ACTION_EDIT` 接收外部文件、最近打开列表、新建空白文档。注意 `ACTION_VIEW` 与多标签的交互（新标签或替换当前标签）。
- [ ] **T-0054 保存格式显式切换**（T-0009 遗留）：状态栏显示 BOM/换行符，允许“另存为 LF/CRLF/带 BOM”，需扩展 `DocumentFormat` 语义与 A6 的往返契约。
- [ ] **T-0055 高亮大文件优化**（ADR-0004 遗留）：语法错误文档的错误树全量回退改为 dirty 局部回退；10 MB 首次全量解析的分片/降级（若 T-0025 证明影响可用性）。
- [ ] **T-0056 语言包按需加载**（T-0018 / ADR-0004 遗留，需新 ADR）：按语言拆分 `.so` 或动态特性，目标是把 ≈5.8 MiB grammar 体积移出基础包。当前体积已被人类接受，优先级低。
- [ ] **T-0057 磁盘级崩溃恢复**（T-0010/T-0022 遗留，“M2 评估”）：journal 或启动检查；评估结论写入 ADR 或任务单即可，实现视结论。推荐 M2 只做启动时的半写文件清理 + 保存前重读校验，不做 journal（Q30）。
- [ ] **T-0058 大文件流式读取**（T-0012 遗留）：>64 MiB 文件的流式解码，当前硬上限 64 MiB 依赖“M2/流式读取”。
- [ ] **T-0059 无障碍支持**（ADR-0002 遗留）：编辑器 Canvas 的 `AccessibilityNodeProvider` 文本暴露、TalkBack 走查。
- [ ] **T-0060 剪贴板 M2 验证项**（T-0031 遗留）：复制多字节/跨行文本与系统剪贴板逐字节一致（可由 T-0024 的测试骨架覆盖，避免单开任务）。

## 6. 待确认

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
- [x] **Q21 工作区访问方式（ADR-0006 的核心）**：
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
  - 暂时不做 VS Code 主题导入（ADR-0004 记录为备选，需要新 ADR）
  - Markdown 粗体/斜体/删除线/下划线进 M2。
- [x] **Q29 外部变化检测机制**：
  - SAF 元数据不可靠时用“前 4 KiB 哈希”作为兜底（推荐）；
  - 冲突处理: 弹窗提示 “丢弃 / 对比 / 覆盖”。
- [x] **Q30 磁盘级崩溃恢复**：
  - M2 只做启动清理 + 保存前重读校验（推荐），journal 留到 M3 之后。
- [x] **Q31 性能测试数据与机型**：
  - M2-A1 的 10 万文件目录构成（目录深度、平均文件大小、命中位置）与参考机型，与 M1 Q10 保持同一台机器。
- [x] **Q32 M1 欠账处置**：
  - T-0024 / T-0025 缺少设备，暂时搁置（M1-A12 与 M1-A1–A3 尚无实测，且 M2-A1 需要同一套基准设施）。

**设置分层（ADR-0008）**

- [x] **Q33 设置分层与持久化边界**：
  - 优先级从低到高：**默认（代码硬编码）→ 全局（DataStore）→ 工作区（M3 预留：当前文件夹 `.rcode/settings.toml`）→ 会话（内存）**。
  - `EditorMenu`（Edit 菜单）修改的是**会话临时设置**，只改内存、不持久化；`MoreMenu → Settings` 设置页才写全局层。
  - M2 只实现默认/全局/会话三层，不读不写 `.rcode/`；M3 工作区层需另立 ADR。详见 `decisions/0008-settings-layering.md`。

## 7. 阻塞

- 各任务的任务单与阻塞项见对应条目；本文件仍是 M2 的规划与待确认问题入口。
