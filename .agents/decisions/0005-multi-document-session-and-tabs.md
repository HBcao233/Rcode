# ADR-0005：多文档会话模型与标签页语义

- **状态**：Accepted
- **日期**：2026-12-08 09:35
- **修订**：2026-12-09（T-0039）：草稿身份改为持久化 `tabId`、`DraftRecord` v2、`SessionSnapshot` 会话快照、启动懒加载；见 §1、§6。
- **决策人**：HBcao
- **相关任务**：T-0036（本 ADR）、T-0037（会话层多文档）、T-0038（标签页 UI）、T-0039（多草稿与会话恢复）；backlog Q16、Q17、Q18

## 背景

M2 要交付“多标签页”（`roadmap.md` §M2）。M1 的会话模型是单文档的：

- `app/src/main/kotlin/com/hbcao/rcode/state/MainViewModel.kt` 只持有一个 `editorSession`、一个 `dirty`、一个 `documentId`、一个 `currentKey`；打开另一个文件是对同一个 `EditorSession` 调用 `open`，原地替换文本（`architecture.md` §3.3，T-0011 Q-T11-1）。
- `core/crates/rcode-ffi/src/editor.rs` 的 `EditorSession` 本身是**一个**文档：`Mutex<Doc>` + `Mutex<SyntaxState>`，构造时创建一个空 `untitled.txt`。Rust 没有文档注册表，也没有文档 id。
- `EditorView.showDocument(documentId)` 用 `documentId` 判断是否需要重置视口与行布局缓存；M1 的 `documentId` 由 Kotlin 在每次成功 `open` 后 `+1`（`EditorView.kt`、`MainViewModel.kt`）。
- M1 的 `DraftKey` 是 SAF URI 字符串；未命名文档使用哨兵 `"untitled"`，因此 M1 只能有一份未命名草稿。T-0039 已删除该类型，改为持久化 `tabId` 作为草稿主键（见 §1）。
- `SyntaxHighlightController` 绑定单个 `EditorSession`，一个 worker 串行解析；`SyntaxEngine` 当前由每个 session 的 `SyntaxState` 各自持有。
- 撤销历史上限是**每个文档** 64 MiB（`core/crates/rcode-buffer/src/history.rs` 的 `UNDO_BYTE_LIMIT`）。

Q16–Q18 已确认方向：

- **Q16**：Kotlin 每个标签持有一个 `EditorSession`，Rust 不引入全局文档注册表。
- **Q17**：标签数量不设硬上限；按所有标签的 UTF-8 字节数（约 200 MB）做软提示；关闭脏标签弹“保存 / 丢弃 / 取消”；撤销历史改为跨标签共享预算（约全局 128 MiB，优先裁后台标签最旧的组）；只有当前标签保留 `SyntaxSession` + `HighlightCache`，切走时释放，小于 1–2 MB 的文档可保留高亮缓存。
- **Q18**：启动恢复上次的标签集合、顺序与各自草稿；切换标签时才真正读取文件。

### 需要决定的点

1. 多文档的权威归属：Rust 全局注册表，还是 Kotlin 持有多个 `EditorSession`。
2. `documentId` 在 M2 中的含义，以及它与 `tabId`、草稿身份的关系。
3. 标签生命周期：打开、去重、关闭脏标签、关闭最后一个标签、新建未命名标签。
4. 切换标签时哪些状态归 Rust、哪些归 Kotlin，以及 IME 组合输入如何处理。
5. `SyntaxSession` / `HighlightCache` / `SyntaxEngine` 在标签切换时的生命周期。
6. 跨标签撤销预算如何计量与裁剪，FFI 需要增加什么。
7. 草稿 key 与标签的映射，以及多标签恢复时的顺序来源（T-0039 定为 `tabId` + `SessionSnapshot`）。
8. 标签数量与内存的边界（硬上限还是软提示）。

### 约束

1. **文本权威在 Rust**（`architecture.md` §3.1）：Kotlin 不得为了切换标签缓存全文，也不得用“把文本搬到 Kotlin 再搬回去”实现多文档。
2. **同步 FFI ≤ 4 ms**（`architecture.md` §3.4）：标签切换、打开、关闭都必须避免 O(文档长度) 的同步工作落在 UI 线程。
3. **FFI 粗粒度**（`skills/uniffi-bridge`）：不按行、按字符增加接口；不把内部类型暴露给 Kotlin。
4. **不破坏 M1 行为**：单标签下的打开、保存、草稿恢复、语法高亮、IME 行为不能回退；未发布的 M1 草稿格式（v1）不在兼容范围内，按版本号跳过而不迁移（T-0039 已确认）。
5. **依赖与范围**：本 ADR 不新增第三方依赖；M2 功能范围仍以 `roadmap.md` §M2 的 7 项为准。

## 备选方案

1. **方案 A：Kotlin 每个标签持有一个 `EditorSession`（推荐，Q16 已选）**
   - 优点：
     - 与 M1 的 Rust 会话模型一致，`EditorSession` 已经是“单文档 + 自己的锁 + 自己的语法状态”，不需要把文档 id 塞进每个编辑接口。
     - Rust 没有全局文档表，关闭标签就是释放 Kotlin 引用；生命周期与 ViewModel/标签一致，不会出现“Rust 还记着一个已关闭文档”的泄漏路径。
     - 编辑、`viewport`、撤销/重做仍是无文档 id 的同步调用，M1 的 FFI 形状和测试基本保留；切换标签只需重绑视图，不需要把文本序列化。
     - 每个文档的 Rust 锁天然串行化该文档的编辑；不同标签的编辑互不阻塞。
   - 缺点：
     - 内存随标签数线性增长（rope、`VisualIndex`、历史、每文档元数据）。
     - 全局撤销预算、进程级共享的语法引擎需要额外的协调接口，不能靠“一个全局对象”顺手拿到。
     - Kotlin 必须自己维护标签集合、活动标签、每标签草稿与视图状态。

2. **方案 B：`rcode-ffi` 增加文档注册表，所有接口带 `document_id`**
   - 优点：全局撤销预算、共享语法引擎、文档数量统计都能在一个 Rust 对象里精确完成；Kotlin 只持有 id。
   - 缺点：
     - 所有编辑、查询、选区、高亮接口都要增加文档 id 参数，是破坏性变更；`bridge/`、`editor/`、`state/` 与 M1 测试要大面积重写。
     - 每次调用多一次注册表查找与生命周期校验，热路径成本增加；文档的关闭时机变成 Rust/Kotlin 双方的责任，容易泄漏或 use-after-close。
     - 与 Q16 已确认的“Rust 不引入全局文档注册表”相反。

3. **方案 C：仍然只有一个 `EditorSession`，切换标签时把旧文档编码保存到内存，再 `open` 新文档**
   - 优点：Rust 完全不用改；看起来改动最小。
   - 缺点：
     - 切换标签是 O(文档长度)：10 MB 文件每次切换都要 `encode` + `decode`，直接违反 4 ms 预算和“切换不卡顿”的体验。
     - Kotlin 必须持有旧文档的完整字节或文本，违反 §3.1；撤销历史在 `open` 时被清空，切回标签无法撤销。
     - 多标签下无法保留每文档的光标/选区/滚动位置，等于把多标签做成“打开文件”的快捷方式。

4. **方案 D：每个标签一个 `EditorView`（ViewPager/横向容器），只显示活动标签**
   - 优点：视图状态、IME 焦点天然按标签隔离；切换只是换页。
   - 缺点：
     - 每个 `EditorView` 都有自己的 `Paint`、行布局缓存、选区几何、滚动状态；标签多时内存显著高于共享一个 View。
     - Compose 与多个自定义 View 的焦点/IME 交接复杂，后台 View 仍可能被测量或绘制；与 ADR-0002 的“`AndroidView` 只包裹一个编辑器视图”边界冲突。
     - 标签数量不设硬上限时不可接受。

5. **方案 E：设置硬标签上限（如 10 个），超出时按 LRU 自动关闭**
   - 优点：内存上界明确，实现简单。
   - 缺点：会静默关闭用户文档；与 Q17 的“软提示、用户决定”冲突。未命名或脏标签被自动关闭还可能丢内容。

## 决定

采用 **方案 A**：Kotlin 侧 `DocumentSession` 持有者管理每个标签一个 `EditorSession`；Rust 不增加文档注册表，也不给编辑接口增加文档 id。标签数量不设硬上限，按总字节数做软提示；撤销历史增加跨标签的全局预算；语法引擎进程级共享，但增量树与高亮缓存只保留在前台标签。

理由：它在不破坏 M1 FFI 与 Rust 单文档模型的前提下满足 Q16–Q18，切换标签是 O(1) 的视图重绑而不是 O(n) 的文本搬运，代价是 Kotlin 需要承担标签集合与预算协调。

### 代价摘要

| 维度 | 本方案的代价 / 保障 |
|---|---|
| 内存 | 每标签一份 rope、`VisualIndex`、历史与元数据，随标签数线性增长；`SyntaxEngine` 共享，语法树/缓存只保留前台（≤ 1 MiB 文档保留 span 缓存）；200 MiB 只是软提示。 |
| FFI 调用量 | 编辑、`viewport`、撤销/重做仍是一次普通调用，不增加文档 id 或逐行查找；切换标签只多一次重绑、一次 `viewport` 与语言/高亮调用；新增的 `history_bytes`/`trim_history_to` 只在防抖/切换/关闭时调用。 |
| `SyntaxSession` | 每文档一个增量树，但只在前台存在；切走时取消解析并释放，切回时重建；共享 `SyntaxEngine` 不受影响。 |
| Kotlin 复杂度 | 标签集合、活动标签、每标签 `dirty`/草稿/滚动状态、历史预算协调器、关闭/另存为异步状态机；`MainViewModel` 的单文档字段需要拆解。 |
| 兼容性 | 现有编辑 FFI 不破坏；未发布的 v1 草稿按版本号跳过（不做迁移）；`documentId` 语义变化只影响 Kotlin 内部与测试。 |

以下小节是约束性内容；具体类名、方法名可以在 T-0037–T-0039 中调整，但所有权、`documentId` 语义、预算与生命周期不得放宽。

### 1. Kotlin 数据模型与身份

新增 `state/DocumentSession`（名称可调整），每个标签一个实例：

```kotlin
class DocumentSession(
    val tabId: Long,              // 稳定标签身份，持久化到会话快照，也是草稿主键
    var documentId: Long,         // 会话身份，仅进程内，给 EditorView/布局缓存用
    var session: EditorSessionApi,
    var documentKey: DocumentKey?, // 已落盘的 SAF URI；null = 尚无 URI
    var displayName: String,      // 文件名，默认 untitled.txt，与 URI 正交
    var lastSavedVersion: Long,
    var format: DocumentFormat,
    var path: String?,            // 头部可读路径；null = 无
    var unloaded: Boolean,        // 启动占位：首次激活才装载
    var viewState: TabViewState,  // caretByte/scrollX/scrollY 等纯视图状态
)
```

- **`tabId`**：标签身份，创建时分配，标签生命周期内不变、**永不复用**；用于 UI 选中、草稿主键、会话快照顺序、视图状态。T-0039 将它持久化。
- **`documentId`**：一次 `EditorSession` 绑定的身份，进程内单调递增，**不持久化**。语义从 M1 的“每次成功 `open` +1”改为“每创建一个新的 `EditorSession` 分配一个”。保存/另存为不改变 `documentId`；同一文件的显式重载也不改变（以便 T-0051 恢复滚动/光标附近位置）；把新文件加载进一个已有标签（复用空白标签），或启动时把草稿/文件装载进快照占位会话时，分配新 `documentId`，让 `EditorView.showDocument` 重置视口与布局缓存。
- **草稿身份**：草稿主键就是持久化的 `tabId`，不再有 `DraftKey`。`DraftRecord`/`DraftMetadata` 保存 `tabId` + 可空 `documentKey` + 路径/显示名/版本/时间/格式；`FileDraftStore` 的文件名是 `<tabId>.rcdraft`，头部 `tabId` 必须与请求一致，格式版本为 2。未发布的 v1 草稿按版本号跳过，不迁移。
- **名称与 URI 正交**（ADR-0005 §8）：`displayName` 是标签名字（默认 `untitled.txt`）；`DocumentKey` 只表示已持久化的 SAF URI，`null` = 尚未落盘。禁止把文件名放进 `DocumentKey`。“用户命名但未保存”的标签就是 `documentKey == null && displayName != "untitled.txt"`。
- **唯一性不变量**：`tabId` 全局唯一且不复用（新 id 的水位不低于所有已存在快照与草稿中的 id）。文件标签按 `DocumentKey.uri` 去重；若将来出现同一文件的不同 URI 别名，允许同时打开，但必须在实现中显式处理（M2 不做 URI 规范化/别名解析）。
- **复用条件 `isReusableBlank`**：默认名 `untitled.txt` + 无 URI + 空缓冲 + 无未保存修改。用户命名过的标签即使无 URI 也不复用，避免打开文件时丢掉名字。
- **活动标签**：`MainViewModel` 暴露 `activeTabId`、`tabs: StateFlow<List<TabUiState>>`，以及当前活动标签的投影（`documentState`、`dirty`、`editHistoryState` 等），以减小 `MainScreen` 的改动面。`dirty = session.version() != lastSavedVersion` 按标签计算，底栏与标签脏点都读当前活动标签。

### 2. 标签生命周期

- **新建空白标签**：创建 `EditorSession`、`tabId`（新 id 水位之上）、新 `documentId`、空内容，`documentKey = null`，显示名默认为 `untitled.txt`；切换为活动标签。用户命名的新建（T-0062）只多传一个 `displayName`（如 `a.txt`），`documentKey` 仍为 `null`，直到另存为成功。
- **打开文件**：
  1. 若 `DocumentKey.uri` 已在某个标签中打开，激活该标签，不创建第二个会话；这样也避免同一 URI 的两份草稿与两份并发写入。
  2. 否则，若当前活动标签满足 `isReusableBlank`（默认名 `untitled.txt`、无 URI、空缓冲、无未保存修改），复用它：先完成文件读取/解码并在新会话中 `open` 成功，再关闭旧 `EditorSession`、把标签指向新会话与新 `documentId`，`tabId` 不变（草稿槽位天然不变）；这避免“启动即空白标签 + 每次打开多一个标签”的杂物。读取期间若用户在该标签输入，改用新建标签，不得丢弃输入。
  3. 否则在末尾追加新标签并激活。
- **打开失败**：新标签不保留，活动标签与旧会话不变；复用空白标签时，因为旧会话直到新会话 `open` 成功后才关闭，失败自然回滚到打开前的空标签状态。
- **关闭标签**：
  - 非脏标签：取消高亮、释放会话、删除该 `tabId` 的草稿、移除视图状态，激活右邻标签；没有右邻则激活左邻。未装载（`unloaded`）的标签同样可以直接关闭，不需要先读文件。
  - 脏标签：弹“保存 / 丢弃 / 取消”。选“取消”则关闭中止；选“保存”时，无 URI 或只读文档走 `ACTION_CREATE_DOCUMENT`，保存成功才关闭，另存为取消则关闭中止，保存失败则标签保留并显示错误；选“丢弃”则删除该 `tabId` 的草稿并关闭。
  - 关闭最后一个标签后，必须创建一个新的空 `untitled.txt` 标签，保持“始终至少有一个编辑界面”。
  - 释放标签时，若同一 URI 仍被其它标签引用，延迟到最后一个引用关闭时再调用 `DocumentIo.release`；引用计数由 `DocumentSessionHost` 维护。M2 不允许同一 URI 多标签，但引用计数仍作为防御性约束保留（另存为、工作区切换可能引入共享 grant）。
- **保存**：只保存活动标签；M2 不做“全部保存”。保存事务一次只允许一个（沿用 M1 的串行化），其它标签仍可编辑；保存期间关闭目标标签必须等待或拒绝。保存成功后删除该 `tabId` 的草稿并把快照中的 `dirty` 置为 `false`；另存为不改变 `tabId`。
- **标签顺序**：新标签追加到末尾，关闭后删除；M2 不支持拖动重排、固定或分组。顺序由 T-0039 的 `SessionSnapshot` 提供，不是 T-0041 的文件夹工作区。
- **系统入口**：`ACTION_OPEN_DOCUMENT` 与文件树点击遵循上述“已打开则激活，空白未命名则复用，否则新建”的规则。`ACTION_VIEW`/`ACTION_EDIT` 的入口在 T-0053（候选任务），不在本 ADR 范围。

### 3. 切换标签与视图状态

- **Rust 权威状态**：文本、版本、撤销/重做、光标、选区、`DocumentFormat` 都在各标签自己的 `EditorSession` 里，切换不需要搬运或复制。切回标签时直接使用该会话的当前状态。
- **Kotlin 视图状态**：每个标签保存 `TabViewState`，至少包含 `caretByte`、`scrollX`、`scrollY`。若实现需要，可增加 `firstVisibleVisualRow` 作为软换行/字号变化后的锚点；M2 没有代码折叠，不定义 fold 状态。`caretByte` 是 UTF-8 字节偏移，随会话快照持久化，只在 `open(payload)` 成功后用 `setSelection(caretByte, caretByte)` 恢复（不能先设光标）。切换顺序必须是：
  1. 提交活动标签的 IME 组合文本（调用与 `finishComposingText` 等价的路径），结束组合，保证输入不丢；
  2. 保存当前 `EditorView` 的 `caretByte`/`scrollX`/`scrollY` 到旧标签；
  3. 重绑到新标签的 `EditorSession`（`EditorView.showDocument(newDocumentId)`）；
  4. 恢复新标签的滚动位置并按当前内容高度夹取；
  5. `restartInput`，让输入法重新查询新会话。
- 组合输入期间也允许切换：先提交旧标签的组合文本，再切换；不得把组合区间带到另一个会话。若切换由“关闭并丢弃”触发，则取消组合而不是提交。
- **Shift 锚点**、拖动手柄状态、浮动菜单、滚动 fling 等纯视图状态在切换时重置；`architecture.md` §3.1 已规定 Shift 锚点切换文档时归零。
- **软换行（ADR-0003）**：`VisualIndex` 仍按文档保存在 Rust，会话存活期间不重建。软换行开关是全局设置；设置变化只立即应用到活动标签，后台标签在下次激活时应用并等待 `setWrapColumns` 安装完成，避免为所有标签同时重建 10 MB 文档的索引。
- **字号/字体/行号**：仍为全局视图设置，不属于 `TabViewState`；变化时所有标签共享同一 `EditorView`，只重排当前标签。
- **IME/键盘**：底栏 Ctrl/Shift、硬件修饰键、`EditorInputHandler` 的组合状态都属于“当前活动会话”，切换时清理或重建；不得让旧会话的 `InputConnection` 继续写入新标签。

### 4. 语法高亮生命周期

- **进程级共享 `SyntaxEngine`**：`SyntaxEngine`（编译后的 grammar/query）改为进程内惰性创建并共享，所有 `EditorSession` 引用同一个 `Arc<SyntaxEngine>`（或等价的内部 provider）。`SyntaxEngine` 已经是 `Send + Sync` 的不可变对象（ADR-0004 §4），共享不改变它的契约。构造失败的结果也缓存，避免每个标签重复尝试；失败时所有标签都按 ADR-0004 §7 降级为不高亮，编辑不受影响。此举替换 ADR-0004 中“每个 session 各建一个 engine”的实现细节，增量 `SyntaxSession` 仍按文档独立。
- **只保留前台语法状态**：每个标签的 `EditorSession` 仍拥有自己的 `SyntaxSession`（增量树）与 `HighlightCache`（全文档 span 缓存），但**只有活动标签允许存在/更新它们**。切走时：
  - 取消该标签的 debounce、重试与未开始的解析请求；
  - 若解析正在进行，调用新增的 `cancel_highlight()`，让 `refresh_highlight` 在 tree-sitter 的 `ParseOptions::progress_callback` 中退出并返回“已取消”；取消结果不得安装到缓存；
  - 解析退出后，调用 `release_highlight(keep_span_cache)`：大于 1 MiB 的文档同时丢弃增量树与 span 缓存；不超过 1 MiB 的文档只保留 span 缓存、丢弃增量树（Q17 的折中），切回时先显示旧颜色再重新解析；
  - 释放调用不得在 UI 线程同步等待长解析；由高亮 worker 在退出路径上完成。
- **切回标签**：对活动会话 `set_language_hint(displayName)`（语言未变时是 no-op），然后按现有 120 ms 防抖/500 ms 上限调度一次刷新；若保留了 span 缓存，`viewport` 可以先返回缓存颜色。
- **worker 数量**：M2 只有一个高亮 worker（`Dispatchers.Default.limitedParallelism(1)`），绑定当前活动会话；后台标签没有 worker，也不解析。切换标签时旧解析必须先取消，新解析才能开始；T-0037 必须验证取消延迟（目标 < 100 ms），若 tree-sitter 回调粒度不足，再评估独立 worker 或分片方案，不得静默让旧解析占用数秒。
- **`SyntaxHighlightController` 生命周期**：从“每个 `MainViewModel` 一个、绑定唯一 session”改为“每个活动标签绑定，切换时重绑”；其 `generation` 必须同时覆盖文档切换与取消，旧结果不得发布到新标签的 `highlightVersion`。
- **关闭标签的顺序**：先取消高亮，等 worker 完成退出路径（不得在 UI 线程等待长解析），再 `release_highlight` / `close`；任何高亮 worker 调用都不得发生在 `EditorSession.close()` 之后。

### 5. 撤销/重做历史预算

- 每个文档仍有本地硬上限 64 MiB（`UNDO_BYTE_LIMIT` 不变，作为单文档失控的保险），但**全局有效预算为 128 MiB**（所有标签的 undo/redo/pending 组文本字节之和，按 `History::byte_len` 口径）。
- 新增 Kotlin 侧 `HistoryBudgetController`（名称可调整）负责全局策略，Rust 只提供计量与裁剪原语：
  - `EditorSession.history_bytes() -> u64`：返回该会话 `History::byte_len`，不改变任何状态。
  - `EditorSession.trim_history_to(max_bytes: u64) -> HistoryTrim`：按最旧组优先丢弃已闭合的 undo/redo 组，直到不超过 `max_bytes` 或只剩最新组/打开的组合组；返回实际剩余字节与丢弃组数。**不得**修改文本、版本、光标、选区、`dirty` 或 `DocumentFormat`；打开中的组合组可以保留并计入剩余字节。
- 触发与算法：
  - 在编辑/撤销/重做后防抖（约 500 ms）检查一次，在切换标签、关闭标签、打开文件时立即检查；
  - 若总量超过 128 MiB，先按“后台标签最后编辑时间由旧到新”排序，逐个 `trim_history_to` 直到总量回到预算内；后台标签全部清空后仍超预算时，才裁剪活动标签；
  - 不裁剪正在组合输入或保存事务中的会话；单次编辑可能把总量短暂推高，下一轮检查收敛；
  - 裁剪活动标签后要刷新 `editHistoryState`（`canUndo/canRedo` 可能变化）；后台标签在激活时刷新。版本不变，因此不触发重绘或 `dirty`。
- Q17 的“优先裁后台标签最旧的组”在本 ADR 中解释为：先选最后编辑时间最旧的后台标签，再在该标签内从最旧的撤销组开始裁；不要求跨标签做全局组级排序。若需要更精确的跨标签顺序，可在 T-0037 增加每会话“最旧组时间”查询，但不是 M2 的硬要求。
- 预算检查只读取/裁剪历史，不得与 `open`、`save`、`encode` 并发修改同一会话；实现必须使用会话级串行化或等待事务结束。

### 6. 标签数量、内存提示与草稿

- **不设硬上限**。以所有标签的 `EditorSession.byteLength()`（解码后的 UTF-8 字节数）之和作为软指标：
  - 达到 200 MiB 时提示一次“当前打开的文档较多，可能占用较多内存”，提供“继续”和“管理标签”两个选择，不阻止继续打开；
  - 降到 180 MiB 以下后重置提示状态（迟滞），避免反复弹窗；
  - 检查时机：打开/新建/关闭/切换标签后，以及编辑后低频（约 2 s）检查；不在每次按键时遍历全部会话。
- 该数值只是 UX 提示，不是进程内存上限：rope 开销、撤销历史、语法树、View 缓存都不在其中；M1 的 A3（单文件空闲内存 < 150 MB）不因本 ADR 改变。Android 进程被系统杀死时，草稿仍是兜底。
- **草稿映射**：每个标签有自己的 `DraftAutosaveController`，主键是 `tabId`（与标签同寿、跨进程稳定、永不复用）。只允许活动标签的实例持有 pending/定时器；切走标签时对旧标签 `flushNow()`，允许该次写入在后台完成，不阻塞切换。后台标签不再产生新的草稿写入，切回时恢复。关闭/丢弃时删除该 `tabId` 的草稿；保存成功后也删除该 `tabId` 的草稿（另存为不改变 `tabId`，只占一个槽位）。
- **会话快照**：T-0039 新增 `platform/session/SessionSnapshotStore`（`filesDir/session/session.rcsnap`），保存有序标签列表、活动标签、`nextTabId` 水位与每标签的 `tabId`/可空 `documentKey`/显示名/路径/`dirty`/`caretByte`/`scrollX`/`scrollY`。它是**会话快照**，不是 T-0041 的文件夹工作区，不包含文档正文。写入采用 `.tmp` + `renameTo` 的原子协议；读取校验 magic/版本/长度/`tabCount`/`tabId` 唯一性/活动标签/水位/浮点有限性，任一不符就删文件并当作没有快照。`state/session/SessionSnapshotWriter` 合并写入（同一时刻最多一个写协程，新快照替换 pending），`Activity.onStop` 调 `flushNow`；恢复完成前禁止写快照，避免占位标签覆盖旧快照。
- **启动恢复（与 T-0039 的契约）**：
  - 严格顺序：`deleteExpired(now)` → `DraftStore.list()` → 会话快照 `read()`，都在 IO 上。有快照时按顺序 `restoreTabs`：沿用持久化 `tabId`、分配新 `documentId`、为每标签建 O(1) 空会话并标 `unloaded`；`nextTabId` 取 `max(快照 nextTabId, 快照内最大 tabId+1, 磁盘草稿最大 tabId+1)`，保证新 id 永不复用、永不命中孤儿草稿。
  - **只装载活动标签**（Q18）：脏标签读自己的草稿（文件标签先 `adopt` 取得可写句柄，不读原文件），干净文件标签读原文件（授权丢失则只读），无 URI 标签无需 I/O；成功后恢复光标/滚动。其它标签首次激活时才开始装载，装载期间标签栏冻结并显示“正在读取”。
  - **故障隔离**：草稿的 `documentKey` 必须与快照中该 `tabId` 的一致，否则视为孤儿删除；单份草稿损坏/CRC 失败/`open` 失败只删除该草稿并回退到原文件/空内容，标签保留（Q-T39-3），其它标签不受影响。恢复不弹对话框（Q-T39-6）。
  - **无快照（首次升级/快照损坏）**：保留 M1 行为——按 `savedAtMillis` 取最新一份草稿恢复到单标签；文件草稿只 `adopt` 不读原文件；`lastSavedVersion = opened.version - 1` 保持 dirty；坏草稿删除并一次性提示。若该草稿的 `tabId` 与启动标签不同，写一份新 `tabId` 的副本后再删旧草稿，使后续快照与草稿一致。
  - 恢复出的标签分配新 `documentId`；活动标签恢复草稿后仍标记为 dirty（沿用 Q-T23-6）。恢复全程在 `finally` 中 `resume()` 所有草稿控制器，冷启动不被草稿 I/O 阻塞；先重绑 `EditorView` 再允许高亮 worker 关闭启动会话。

### 7. 线程与 FFI 形状

- **新增 FFI（全部是 `EditorSession` 上的附加方法，不改变现有编辑接口）**：
  - `history_bytes() -> u64`
  - `trim_history_to(max_bytes: u64) -> HistoryTrim { remaining_bytes: u64, groups_removed: u32 }`
  - `cancel_highlight()`：设置取消标志；正在执行的 `refresh_highlight` 通过 tree-sitter 的 `ParseOptions::progress_callback` 尽早返回，结果标记为取消或 `complete = false`。
  - `release_highlight(keep_span_cache: bool)`：丢弃 `SyntaxState.session`，使下一次 `refresh_highlight` 必须重建增量树；`keep_span_cache` 决定是否保留 `HighlightCache`。保留缓存时**不得**改变 `Doc::syntax_generation` 或 `HighlightCache.generation`，否则缓存会被判为过期而失去 Q17 的折中意义；丢弃缓存时同时失效两者。
- 现有 `open`、`encode`、`viewport`、`insert_text`、`replace_range`、`undo/redo`、选区与视口接口**不增加文档 id**。`documentId` 只存在于 Kotlin。
- **线程规则**：
  - 编辑、`viewport`、光标/选区查询仍在 UI/IME 线程调用，保持现有 ≤ 4 ms 约束；
  - `open`、`encode`、草稿写入、保存事务在后台调度器；
  - 每个会话的 `open`/`save`/`close` 生命周期操作由该 `DocumentSession` 的互斥量串行化；不同标签可以并行做 I/O，但保存事务全局一次一个（沿用 M1）；
  - `history_bytes`/`trim_history_to` 在后台调度器调用；`cancel_highlight` 可在任意线程调用，必须无阻塞；`release_highlight` 在高亮 worker 退出路径调用，不得在 UI 线程等待长解析；
  - 高亮 worker 只有一个，按“活动标签”重绑；Rust 会话本身是线程安全的，但 `SyntaxSession` 仍是 `Send + !Sync`，只能由该 worker 串行使用。

### 8. 已确认的新增点

以下不是 Q16–Q18 已经回答的内容，而是本 ADR 为落地必须补的决定；批准时可逐条确认或修改：

- [x] 打开同一 URI 时激活已有标签，不创建第二个标签。
- [x] 打开文件时复用满足 `isReusableBlank` 的标签（默认名、无 URI、空、干净），其余情况新建标签。
- [x] 菜单 “创建新文件” 可以创建带文件名（弹窗输入）的空白标签；“未命名标签”相当于一个文件名为 "untitled.txt" 的标签
- [x] 保留单文档 64 MiB 历史硬上限，另加全局 128 MiB 软预算；全局策略由 Kotlin 协调器执行，Rust 只提供计量/裁剪。
- [x] `SyntaxEngine` 进程级共享；`refresh_highlight` 增加可取消路径；小于等于 1 MiB 的文档切走时保留 span 缓存。
- [x] 200 MiB 软提示、180 MiB 迟滞；关闭最后一个标签后自动创建空未命名标签。
- [x] 标签切换不等待草稿写盘；允许切走时那次写入在后台完成。
- [x] 草稿身份 = 持久化的 `tabId`，删除 `DraftKey`；草稿格式升到 v2，未发布的 v1 按版本跳过、不迁移。
- [x] 草稿记录保留可空 `documentKey`；“名字”与“URI”正交，复用条件为 `isReusableBlank`（默认名 + 无 URI + 空 + 干净）。
- [x] 启动恢复用 `SessionSnapshot`（不是 T-0041 的文件夹）：顺序/活动标签/`nextTabId`/光标/滚动；只装载活动标签，其它标签 `unloaded`、首次激活才读。
- [x] 无快照时仍保留 M1 单草稿恢复；单份草稿损坏只影响该标签，不阻塞启动。

## 后果

- **正面**：
  - 多标签切换是 O(1) 的视图重绑，不复制文本、不重解码，满足 4 ms 预算与大文件体验。
  - 每个标签的文本、光标、选区、撤销历史天然隔离；关闭标签即释放 Rust 会话，生命周期清晰。
  - M1 的 FFI 编辑接口与大量测试保持不变；新增能力都是附加方法。
  - 进程级共享语法引擎避免“标签数 × grammar 表”的内存放大；只有前台解析符合 Q17。
  - 全局历史预算在标签增多时仍把撤销内存控制在约 128 MiB。

- **负面 / 风险**：
  - 内存随标签数线性增长（rope、`VisualIndex`、每文档锁与元数据）；200 MiB 只是软提示，不是硬保证。
  - Kotlin 状态显著变复杂：标签集合、活动标签、每标签 `dirty`/`lastSavedVersion`/`format`/草稿/`unloaded`/视图状态都需要正确迁移；M1 的 `MainViewModel` 单文档字段要拆解。
  - 全局历史预算的裁剪会让后台标签“突然不能撤销到更早”，且裁剪是异步防抖的，短时间内总量可能略超 128 MiB；需要明确的 UI 说明与测试。
  - 语法取消依赖 tree-sitter 的进度回调；若取消延迟不可接受，切换标签可能短暂等待旧解析，T-0037 必须实测。
  - 切换标签涉及 IME 组合提交；处理不当会丢字、重复提交或把组合下划线画到新文档。
  - 关闭脏标签的“保存”可能触发 SAF 另存为流程，关闭操作变成异步状态机；期间用户可能再次点击关闭或切换标签，T-0038 需要防重入。
  - URI 去重只按字符串，不解析同一文件的不同 URI 别名；M2 接受这一限制。

- **需要跟进的任务**：
  - **T-0037**：实现 `DocumentSession` 持有者、每标签会话、`documentId` 新语义、高亮取消/释放、共享 `SyntaxEngine`、历史计量/裁剪 FFI 与 Kotlin 协调器；拆分 `MainViewModel` 的单文档字段。
  - **T-0038**：标签栏 UI、脏点、关闭三选、切换/恢复滚动、IME 组合提交时序；实现软提示 UI。
  - **T-0039**：草稿以持久化 `tabId` 为主键（v2 格式，v1 跳过）；`SessionSnapshot` 保存标签顺序/活动标签/水位/光标/滚动；启动只装载活动标签，其余懒加载；无快照时保留 M1 单草稿恢复。
  - **T-0062**：“创建新文件”菜单 + 命名对话框，复用 `DocumentSessionHost.appendBlankTab(displayName)`；不在本 ADR 新增状态。
  - 更新 `architecture.md` §3.1/§3.3/§3.3.1/§3.4/§3.6，记录 `documentId` 新语义、每标签会话、共享引擎、全局历史预算与高亮取消。
  - 更新 ADR-0004 的“每 session 一个 engine”实现说明，改为共享 engine + 每文档增量树；ADR-0004 的 API、类别、失败语义不变。
  - 更新 M1 回归测试中对 `documentId`“每次 open +1”的假设，并为多标签新增：切换后文本/光标/选区/撤销互不串扰、关闭释放、后台不解析、历史预算裁剪、IME 组合切换、草稿恢复顺序。
  - T-0025 的 10 MB 基准在多标签场景下补一组“两个 10 MB 标签切换”的测量，确认切换不触发重排/重解析。
