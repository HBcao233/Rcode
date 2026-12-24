# 架构

## 1. 总体结构

```
┌──────────────────────────── Android App (Kotlin) ────────────────────────────┐
│  ui/          Compose 界面：文件树、标签页、设置、主题                       │
│  editor/      编辑器视图：绘制、手势、选区、IME（InputConnection）           │
│  state/       ViewModel、UI 状态（单向数据流）                              │
│  platform/    SAF 文件访问、生命周期、通知、权限、草稿存储                  │
│  bridge/      对 UniFFI 生成代码的薄封装（不含业务逻辑）                     │
└───────────────────────────────┬──────────────────────────────────────────────┘
                                │ UniFFI（JNI，批量调用）
┌───────────────────────────────┴──────────────────────────────────────────────┐
│                       Rust 核心库 librcode_ffi.so                                 │
│  buffer/      rope 文本缓冲区、编辑操作、撤销/重做                          │
│  syntax/      tree-sitter 增量解析、高亮 span 生成                          │
│  search/      文件遍历、.gitignore、全文搜索（流式结果）                    │
│  fs/          UTF-8 编解码、BOM 与换行检测（rcode-fs）                       │
│  lsp/         （M3）LSP 客户端                                              │
│  ffi/         对外 API 定义（UniFFI UDL 或 proc-macro）                      │
└──────────────────────────────────────────────────────────────────────────────┘
```

## 2. 职责边界

| 能力 | 归属 | 理由 |
|---|---|---|
| 界面布局、主题、动画 | Kotlin | Compose 原生支持 |
| 文本编辑状态（内容、光标、选区） | Rust（权威状态） | 便于测试和跨平台复用 |
| 光标/选区的视觉呈现 | Kotlin | 依赖屏幕坐标和手势 |
| IME 输入 | Kotlin 接收（`InputConnection`，见 ADR-0002），转换为 Rust 编辑命令 | IME 只能在 Android 侧实现 |
| 语法高亮计算 | Rust | 计算密集 |
| 高亮结果绘制 | Kotlin | Canvas 绘制 |
| 文件读写 | Kotlin（SAF）读取 URI，Rust 处理内容 | SAF 只能由 Android 访问 |
| 文件遍历（工作区） | Kotlin（SAF 目录树逐目录查询、忽略文件字节读取、DFS/取消/上限）；Rust `rcode-workspace`（忽略匹配、排序） | SAF 只能由 Android 访问；不引入 Rust→Kotlin 回调，不用 `WalkBuilder`（ADR-0006 §3） |
| 搜索 | Rust | 计算密集，需要流式返回 |

## 3. 关键设计决策

### 3.1 状态归属
Rust 持有文本缓冲区与版本号；Kotlin 持有“视图状态”（滚动位置、可见范围、是否聚焦）。
Kotlin 不得缓存完整文本副本作为权威数据。

**多标签（T-0037，ADR-0005 §1）**：每个标签一个 `state/session/DocumentSession`，各自持有一个独立的 Rust `EditorSession`（文本、版本、撤销历史、光标、选区、格式都在其中）。Kotlin 只保存标签身份 `tabId`、会话身份 `documentId`、文件句柄（`DocumentKey` 可空）、已保存版本标记与 `TabViewState`；草稿身份就是持久化的 `tabId`。`MainViewModel` 只暴露活动标签的投影（`documentState`、`dirty`、`editHistoryState`、`editorSession`）并协调标签集合与预算。打开/保存/草稿恢复只作用于活动标签，不允许把文本搬到 Kotlin 再搬回 Rust。

底栏的 Ctrl / Shift 修饰键状态由 `MainViewModel.actionBarState` 持有（T-0028）：打开/取消规则在纯类 `ActionBarState` 中，可 JVM 单测；编辑器视图只负责按 Shift 锚点扩展选区。`editHistoryState`（`canUndo` / `canRedo`）同样由 ViewModel 根据 Rust 会话与版本号派生，视图不缓存历史状态。Shift 锚点（UTF-8 字节偏移）属于视图状态，在 `EditorView` 内，切换文档时重置为 0。

物理键盘的 Ctrl / Shift 另存为 `MainViewModel.hardwareModifiers`（T-0029，Q-T29-5）：它只是显示用的镜像，与触摸开关互不覆盖，UI 取“两者之一为真”点亮底栏；按键映射本身在纯类 `EditorKeyCommands` 中（`KeyEvent` → 语义命令），可 JVM 单测。键盘扩展选区的锚点不额外存视图状态，而是从 Rust 返回的 `cursor()` / `selection()` 推导（焦点端取另一端点，空选区取光标），因此长按 Shift+方向键可连续扩展/收缩。

### 3.2 桥接原则
- **批量调用**：一次返回一段可见行的数据，不逐字符调用。
- **版本号**：每次编辑与每次打开都返回新版本号（打开时 `TextBuffer::reset` 使版本 +1，即使内容相同），Kotlin 根据版本判断是否需要重绘。
- **异步**：耗时操作（搜索、大文件加载、高亮全量计算）在 Rust 侧线程池执行，通过回调或 Flow 通知 Kotlin。
- **所有权**：跨 FFI 传递的字符串统一使用 UTF-8；行号、偏移量统一定义为字节偏移与“字符（Unicode scalar）”两套，接口注释必须写清楚使用哪一套。
- **换行**：缓冲区内部只把 `\n` 当作换行符。CRLF 自然算一个换行，`\r` 不计入行内容；单独的 `\r`、U+2028 等是普通字符。BOM 与换行由 `rcode-fs::codec`（T-0009）检测与还原：`decode` 剥掉 BOM 并把 `\r\n` 归一化为 `\n`，`encode` 按记录的 `DocumentFormat`（是否 BOM + 单一换行形式）写回。因此**缓冲区文本不含 BOM、只含 `\n`**。文件的换行形式混合时只记录主导形式，保存时统一为它（Q-T9-2，见 `core/crates/rcode-fs/README.md`）。
- **打开**：`EditorSession::open(bytes)`（T-0011）在 Rust 内调用 `codec::decode`：解码在锁外完成，失败时不动文档；成功后在同一把锁内 `TextBuffer::reset`（整体替换，版本 +1）、`clear_history()`、光标归零、把 `codec::decode` 得到的 `DocumentFormat` 存入会话。会话因此持有保存所需格式，Kotlin 用 `format()` 取值再调用 `encode(format)`；Kotlin 不自己记录格式，也不把打开当作编辑。
- **打开链路（Kotlin，T-0012）**：`MainScreen` 用 `ACTION_OPEN_DOCUMENT` 选文件（无 MIME 过滤，Q-T12-1；请求读写持久权限，Q-T12-2），`platform/document/ContentResolverDocumentIo` 按 URI 读出整个文件字节（一次性 `ByteArray`，硬上限 64 MiB，Q-T12-3；显示名取 `OpenableColumns.DISPLAY_NAME`，失败回退 URI 末段）。`MainViewModel` 在 I/O 调度器读字节、在工作调度器调用 `session.open(bytes)`，Kotlin 只传字节、不解析文本（§3.1）。读取结果超过 10 MiB 时先让用户确认（Q6）；读取/权限/超限/非 UTF-8 等失败映射为 `OpenFailure`，会话与当前文档保持不变；打开前若 `session.version() != lastSavedVersion`（T-0012 时名为 `lastLoadedVersion`）先确认丢弃未保存修改。打开成功后 UI 调 `EditorView.onDocumentOpened()` 重置视口并 `restartInput`（Q-T12-6），并释放上一个 URI 的持久权限（Q-T12-5）。
- **保存编码**：保存时由 `EditorSession::encode(format)`（T-0010）在 Rust 内调用 `codec::encode_into` 生成字节，并在同一把锁内取文本快照与版本号；Kotlin 只负责把字节写入 URI，不得用 `text()` 自行编码（违反 §3.1 并重复 codec 逻辑）。
- **硬件键盘（T-0029）**：`EditorView.onKeyDown` / `onKeyUp` 把 `KeyEvent` 交给纯映射类 `EditorKeyCommands`（Ctrl 快捷键、`HOME`/`END`、`Shift+方向键`、`TAB`、可打印字符），可打印字符与 `TAB` 仍走 `EditorInputHandler.commitText`，所以组合区间与撤销合并规则与 IME 一致；映射未命中的键交还 `super`（系统键不被吞），快捷键只在 `repeatCount == 0` 执行。`Ctrl+Home` / `Ctrl+End` / `Ctrl+A` 需要行边界与文档长度，但不得把文本复制到 Kotlin（§3.1），因此 `EditorSession` 新增两个查询（Q-T29-1）：`line_edge_offset(byte_offset, edge)`（O(log n)，夹取并向下吸附字符边界，`End` 不含 `\n`）与 `byte_length()`（解码后的 UTF-8 字节数，BOM 已剥、`\r\n` 已归一）；两者都不移动光标、不改变选区、版本或历史。`END` 的落点因此是“行内容末尾”，光标不会停在 `\n` 之后；智能 HOME（首个非空白）留到 M2（Q-T29-3）。
- **保存链路（Kotlin，T-0013）**：`MainViewModel.saveDocument()` 取 `session.format()` 与 `encode(format)`（在 `workDispatcher`）→ `DocumentSaver.save(savable, bytes)`（生产实现 `AtomicDocumentSaver`，内部切到 I/O 调度器并在 `NonCancellable` 中完成事务）→ 成功时把 `lastSavedVersion` 置为 `encoded.version` 并重算 `dirty = session.version() != lastSavedVersion`（保存期间继续编辑即版本漂移，仍为脏，Q-T13-5）。入口有菜单“保存”、底部工具栏 `Save` 与硬件键盘 `Ctrl+S`（`EditorView.onKeyDown` 回调）。未命名文档与只读文档（`canWrite == false`）不能原地写，走 `ACTION_CREATE_DOCUMENT` 另存为：`DocumentIo.adopt(key)` 取持久权限并包装成 `WritableDocument`（不读取内容），保存成功后当前文档切换到新 URI、释放旧 URI 权限，`documentId` 不变以免编辑器重置视口。保存中忽略打开与重复保存请求，避免 `release` 在事务中途释放目标 URI 权限（Q-T13-7）。失败按 `SaveStage` 映射为 `SaveFailure`（`WriteFailed`/`BackupLost`/`Internal`），异常进 logcat、`backupPath` 由 AlertDialog 展示（V5）。
- **撤销/重做**：历史在 `rcode-buffer::history`，与文本同锁；一次 undo 回放一个撤销组（§3.3）。`open` 内部已经清空历史，所以加载本身不是可撤销步骤（T-0011）；其它方式替换文本后必须自己调 `clear_history()`（T-0012）。
- **选区（T-0016）**：选区也是 Rust 权威状态，`Doc` 只多存一个 `selection_anchor`，焦点端就是既有 `cursor`，两者同锁，避免两套偏移漂移。对外只暴露归一化的 `EditorSelection { start_byte, end_byte, is_empty }`（UTF-8 字节、`start <= end`、空区间表示无选区）；端点一律夹到 `0..=len` 并向下吸附到字符边界，`set_selection` / `select_word_at` 返回实际生效的选区，Kotlin 以返回值为准。**选区变化不改变 `version`、不进历史**（否则拖手柄会让行布局缓存整库失效）。`move_cursor*`、`open`、成功的 `undo` / `redo`、以及任何真正改变文本的编辑都会折叠选区；光标相对操作（`insert_text` / `delete_backward` / `delete_forward`）在有选区时先删除选区再执行，整体一个撤销组（`insert_text` 用一次 `replace` 完成，因此不与后续输入合并），显式范围操作（`replace_range` / `delete_range`）严格按传入区间执行、不额外消费选区（Q-T16-5）。空操作（空文本插入、空区间编辑）不改版本、不进历史、也不移动光标与选区。
- **选词边界（T-0016）**：`rcode-buffer::TextBuffer::word_range_at` 纯函数手写、零依赖：Word = `char::is_alphanumeric() || '_' || '$'`，Space = 其它 `char::is_whitespace()`（含 `\n`、`\r`），Other = 标点与 emoji；向两侧扩到同一类别的最长连续区间，结果永不跨行（`\n` 是硬边界）。偏移落在空白上返回空区间（调用方只定位光标、不弹菜单）；CJK 连写汉字算一个词，不做 grapheme cluster 切分（Q-T16-2 的已知限制）。`select_word_at` 命中时把焦点放在词尾、锚点放在词首，因此归一化选区正好是整个词。
- **选区快照与复制（T-0016）**：`viewport()` 的 `EditorViewport` 增加 `selection`，与 `lines` / `cursor` / `version` 取自同一把锁的同一快照，绘制选区不需要第二次往返；`selected_text(max_bytes)` 只复制选区，按 `max_bytes` 在字符边界截断（不会返回半个字符），`max_bytes == 0` 与空选区都返回空串，供 T-0031 的复制/剪切使用。
- **选区 UI（T-0031）**：Kotlin 侧只做坐标换算与绘制。`EditorSessionApi` 增加 `EditorSelectionState { startByte, endByte }`（UTF-8 字节、`start <= end`、`isEmpty` 派生）、`selection()` / `setSelection()` / `selectWordAt()` / `selectedText()`，并把 `selection` 放进 `EditorViewportSnapshot`。选区变化不改 `version`，因此 `EditorView` 在选区/排版变化时直接 `invalidate()` 并在不在 `onDraw` 的路径上重算高亮矩形（`EditorSelectionGeometry`）；`onDraw` 只遍历预分配的 `RectF`/`Path`，不调 FFI、不分配对象。手柄几何与菜单定位抽成纯函数（`SelectionHandleGeometry`、`SelectionMenuGeometry`），JVM 可测；命中判定与绘制共用同一个“夹进视口后的中心”，所以屏幕左右边缘的水滴仍可拖动。手势优先级：手指落在可见水滴上时选区手柄优先，否则滚动条拖动优先于 `GestureDetector`（长按选词、双击选词、点击定位、拖动滚动）；双击由 `DoubleTapDetector` 从完成点击自行判定（沿用 `ViewConfiguration` 的 timeout/minTime/slop），不重装 `OnDoubleTapListener`，否则第二次按下会把 MOVE 路由到 `onDoubleTapEvent`、抑制滚动（T-0015 回归）。长按后的移动固定锚点扩展焦点、期间不滚动，拖手柄时端点按 `setSelection` 返回值归一化，端点离开已加载三屏时才调用一次 `viewport`。浮动菜单是 `PopupWindow` + `ComposeView`，Copy/Cut/Paste 全部经 Rust 编辑，复制上限 1 MiB（Q-T31-6）。IME 路径中 `getSelectedText` / `setSelection` 与 Kotlin 侧选区同步，键入、组合、退格与方向键都先按选区语义处理（方向键折叠而不扩展）。
- **IME 组合**：组合输入只在 Kotlin 侧有区间；`EditorInputHandler` 用 `begin_composition()` / `end_composition()` 把一次组合的编辑合并为一个撤销组，组合期间不产生独立撤销步（T-0008）。

### 3.3 编辑器渲染
- 只绘制可见行（LazyColumn 不适合作为文本编辑器的底层，使用自定义 Canvas/View 绘制）。
- 行布局缓存按版本号失效。
- 高亮采用“视口 + 预取一屏”策略。
- **布局层与缓存（T-0014）**：`editor/EditorLineLayout.kt` 把“一行怎么画”从 View 里拆出来：`LineLayoutBuilder` 用注入的 `LineMeasurer`（生产实现是 `PaintLineMeasurer`，一次 `getTextWidths` 量一个 256 单元的分块；JVM 测试用固定宽度的假实现）算出 `LaidOutLine`（Tab 展开后的 `displayText`、每个 UTF-16 边界的 `xOffsets`、行宽）。Tab 展开为可配置的 `tab_width` 个空格（默认 4，1..8，ADR-0007；空格始终 1 列），不假设一字符一宽；组合字符按 scalar 处理（Q-T14-7，丛书级光标留给后续任务）。
- **缓存键与失效（T-0014 / T-0037）**：`EditorLineLayoutCache` 的键是 `(documentId, version, lineIndex, fontConfig, tabWidth)`。tab 宽度进键（ADR-0007 §7）：同一 `documentId` / `version` 下不同宽度不得串用；宽度变化仍走 `invalidateAll()`，Rust 视觉索引也必须重建。`documentId` 由 `DocumentSessionHost` 在**安装新的 `EditorSession`** 时分配（进程内单调递增、不持久化）；保存/另存为/同一文件重载不变，复用原始空白标签加载文件时改变。`EditorView.rebindSession(session, documentId)` 在切换标签时替换 session 并走 `showDocument` 的失效路径；id、字体或视图**宽度**变化时整库失效（宽度不进键，`onSizeChanged` 只在宽度变化时重建缓存）。**高度变化**（输入法弹出/收起导致的 `adjustResize`、分屏改变高度）不影响行布局，只重算可见行数与容量，缓存保留。容量 `max(3 × 可见行数, 256)`，只增不减；最少使用的条目先被淘汰（Q-T14-1）；版本变化不做整体清空，未请求的行不会被误用。保存（T-0013）不改变版本也不回调，因此不会触发重排。
- **预取与绘制（T-0014）**：每次刷新只调一次 `viewport(firstLine - rows, 3 × rows)`（上下各一屏，Q-T14-2，上限 10000），可见行以外的行只布局不绘制。`onDraw` 只读 `LaidOutLine`、不调 FFI、不分配对象；光标与组合下划线用 `xOffsets` 换算，不再从行首 `measureText`。
- **长行窗口与横向滚动（T-0014 / T-0015）**：`LineLayoutBuilder` 只量到布局窗口为止（`truncated = true`），开销与窗口宽度相关、不随行长度线性增长。T-0015 把窗口设为 `内容宽度 + ceil(scrollX / 512 px) × 512 px + 一个行高`，硬上限 100 000 px；`scrollX` 跨过分档时 `EditorView` 丢弃行布局缓存并用已取回的 slice 重排（分档不进缓存键），不额外调用 FFI。横向范围取已布局行的最大宽度，在同一 `(documentId, version, fontConfig, 视图宽度)` 内单调不减。
- **触摸视口（T-0015）**：`EditorView` 用像素级 `scrollX` / `scrollY`（Kotlin 视图状态，§3.1），`GestureDetector` + `OverScroller` 实现跟手拖动、fling 与“按下打断”，`onDraw` 平移画布后只画已布局的可见行。滚动只在可见行越出已加载的三屏时才调用一次 `viewport`；编辑、方向键或视图尺寸变化后按最小幅度把光标滚到可见，用户手动滚动后不再自动跳回。点击定位由纯函数 `EditorScrollGeometry` / `EditorHitTest` / `LaidOutLine.textIndexForX` 换算成 `moveCursor` 的 UTF-8 偏移，再 `updateSelection` 通知输入法；点击超出已量取前缀的长行时，只对该行做一次性加宽布局（Q-T15-4）。
- **软换行与视觉行（T-0034，ADR-0003）**：软换行把“行号”与“视觉行”拆开：逻辑行仍是文本、UTF-8 字节、光标/选区、撤销与 IME 的单位，视觉行只用于绘制、命中、滚动、行号对齐（ADR-0003）。列模型（tab 宽度 1..8、默认 4（ADR-0007 取代 ADR-0003 §1 的固定 4 列条款）、EAW W/F=2、组合/格式/控制=0）与折行规则在 Rust `rcode-buffer::wrap` 与 Kotlin `editor/SoftWrap.kt` 各有一份，共享 fixture 锁定；Rust `VisualIndex` 保存当前 tab 宽度（`set_tab_width`，软换行关闭时 O(1) 只记录）并按 512 行分块维护每行 `display_columns` / `rows` 与块级前缀和（宽/高或 tab 宽度变化时后台重建），编辑、undo、IME 只重算受影响行（±行数与行数 delta），默认关闭时每行恒为 1 行且不扫描文本。`viewport` 额外返回 `visual_row_count` / `first_visual_row`，每行带 `display_columns` / `visual_rows` / `wrap_checkpoints`（长行每 64 段一个 checkpoint，渲染从最近的 checkpoint 起折行，最多再走 63 段）。几何换算入口：全局视觉行 ↔ `(line, segment)` 只能走 `line_at_visual_row` / `visual_row_of_line(line)+segment`；段内 x 用 `LaidOutLine.textIndexForX`；行内 UTF-16 ↔ 文档字节仍用 `Utf8Offsets`。
- **A1 初版测量（T-0014）**：仪器测试用合成 10 MB 文本分别计时 `open`、首次 `viewport` + 布局、首帧 `draw`，写 logcat 标签 `rcode-editor-t14`；T-0025 做正式 Macrobenchmark 判定。`onDocumentOpened()` 里 T-0012 加的 `first viewport after open: …ms` 日志保留，作为同一来源的粗粒度参考。
- **标签切换时序与视口 API（T-0038，ADR-0005 §3）**：切换由 `MainViewModel` 驱动，顺序固定为“提交旧标签 IME 组合 → 写回旧标签 `TabViewState(scrollX, scrollY)` → `rebindSession(newSession, documentId)` → `restoreScroll`（按新内容高度/最大行宽夹取，软换行时 `scrollX` 归零，不启动 fling）→ `restartInput`”，不得出现 `restartInput` 之后再改滚动。`EditorViewport`（`editor/EditorViewport.kt`）是这条路径的窄接口（`isComposing` / `commitComposition` / `abandonComposition` / `scrollOffsets` / `rebindSession`），由 `MainScreen` 在 `AndroidView` factory 里挂到 ViewModel、离开组合时摘下；`rebindSession` 对同一 `(session, documentId)` 幂等，所以重组不会把恢复好的视口冲掉。“丢弃并关闭”走 `abandonComposition`（只清视图组合态，不 `end_composition`），组合文本随会话一起被丢弃。`TabViewState` 只在切换回调里读，重组路径不覆盖。
- **关闭脏标签状态机（T-0038，ADR-0005 §2）**：`requestCloseTab` 对非脏标签立即关闭；脏标签先激活（保存分支复用 M1 保存流程，它只作用于活动标签）再发布一次性 `CloseRequest`，由 UI 弹“保存 / 丢弃 / 取消”。对话框期间与保存期间 `isTabStripFrozen`，激活/关闭/新建/打开/保存都被拒绝，重复关闭请求不产生二次关闭；“保存”成功后由 `runSave` 的收尾自动关闭该标签，另存为被取消或保存失败则标签保留。关闭最后一个标签由 `DocumentSessionHost` 自动补一个空未命名标签。
- 会话模型（T-0011 / T-0037）：`rcode-ffi::EditorSession` 表示**一个**打开中的文档，基于 `rcode-buffer::TextBuffer`（`ropey` rope，只以 `\n` 分隔行）。M1 只有一个会话；M2 按 ADR-0005 方案 A 由 Kotlin 每个标签持有一个 `EditorSession`（Rust 不引入文档注册表、编辑接口不加文档 id），打开另一个文件创建新会话并追加标签，空白未命名标签在新会话 `open` 成功后被复用。
- 批量取行协议（T-0011）：`viewport(first_line, max_lines)` 是唯一的取行入口，一次调用返回本周期的 `EditorViewport { version, line_count, first_line, lines, cursor, selection }`。`first_line` 夹到文档范围，`max_lines` 夹到 `1..=10000`（Rust 与 Kotlin 桥接层同一上限）；每行 `EditorLine { index, start_byte, text }` 的 `start_byte` 是缓冲区 UTF-8 字节偏移，`text` 不含终止符；`version` 与行、光标、选区取自同一把锁的同一快照。预取通过扩大行范围实现，仍然只调用一次；不新增逐行接口。
- 版本与缓存（T-0011 / T-0037）：版本号在会话生命周期内单调递增，`open` 也递增一次（即使字节内容相同），所以 Kotlin 的布局缓存键 `(documentId, version, lineIndex, fontConfig)` 中 `documentId` 只用于区分不同的 `EditorSession`，不用于抵消版本回退；Rust 不暴露文档 id，它由 Kotlin 的 `DocumentSessionHost` 分配。
- 撤销/重做（T-0008）：`EditorSession` 的 `Doc` 持有 `rcode-buffer::History`，与 `TextBuffer` 共用一把 `Mutex`。undo/redo 是一次 rope 替换，返回新版本号；历史按 64 MiB 文本字节截断最旧组，连续编辑在 500 ms 窗口内合并为一步。Kotlin 只拿到 `undo()`/`redo()`/`canUndo()`/`canRedo()`/`clearHistory()` 与组合边界，看不到组结构。

### 3.3.1 语法高亮（T-0017 框架，T-0018 语言集，T-0019 增量，ADR-0004）
- **归属**：高亮计算全部在 `core/crates/rcode-syntax`（纯 Rust，不接触 UniFFI/Android）；Kotlin 只按 `Category` 取主题颜色绘制（T-0020）。grammar 的 C 由 `cc` 在 `cargo-ndk` 下编译，不引入 node/tree-sitter CLI。
- **span 契约**：`Span { start_byte, end_byte, category }`，单位是**相对传入文本起点的 UTF-8 字节**、半开区间；`0 <= start < end <= len`，两端都在字符边界，按 `start` 严格递增且互不重叠；空文本返回空 `Vec`。`u32` 足够（打开上限 64 MiB，Q-T12-3），更大的输入返回 `TextTooLarge` 而不是截断。
- **失败语义**：文档本身的语法错误**不是** API 错误（tree-sitter 产出 `ERROR` 节点，照常返回能标出的 span）；只有 query 编译、grammar 加载、内部错误或非法的 `TextEdit` 才返回 `SyntaxError`，调用方降级为“本次不高亮”，不得阻塞打开或输入（ADR-0004 §7）。
- **类别**：18 个 `Category` 冻结为跨边界语义（ADR-0004 §3）；capture 名 → 类别的映射表在 `rcode-syntax/src/capture.rs`，`every_query_capture_is_audited` 保证 vendored query 里出现的每个 capture 都有显式条目（包括 `@none` 这类“故意不高亮”）。
- **Markdown 双子 grammar**：block grammar 解析一次得到结构 span（标题、围栏、列表/引用标记），同一棵树给出 `inline` / `pipe_table_cell` 节点的字节范围，再逐个用 inline grammar 高亮；因此围栏代码块内容不会被当成 Markdown 再解析（Q-T17-3 不启用 injections），block span 与 inline span 重叠时 block 优先。
- **两条路径**：`SyntaxEngine::highlight` 是全量接口（首帧、降级、测试 oracle）；`SyntaxSession` 持增量树与“已绘制 capture”缓存，`edit(TextEdit)` 后只对 dirty 区间（编辑 + `changed_ranges`，向外扩到行/整节点）用 `QueryCursor::set_byte_range` 重查，未变区间复用 span。`tree-sitter-highlight` 已降为 dev-dependency（仅作 `incremental == full == oracle` 对拍），生产路径是自研的单层 Query 遍历。session `Send + !Sync`，一个文档一个，调用方串行使用。
- **错误树回退**：tree-sitter 的错误恢复不保证增量 parse 与全量 parse 同树，故增量树 `has_error()` 时 session 改走全量；代价是语法错误的文档每次高亮都做全量工作，M2 再优化。
- **线程与预算**：`SyntaxEngine` 不可变且 `Send + Sync`，全量调用自建 `QueryCursor`/`Parser`，调用间无隐藏状态；全量 10 MB 高亮实测 JSON 4.4 s、Markdown 23.7 s，1 MiB 代码语言 0.6–0.7 s，远超同步 FFI 的 4 ms 预算；4 KiB 单字符编辑约 70–320 µs。因此“视口 + 预取一屏、是否分片/异步”仍是 T-0020 的范围（基准数据见 `core/crates/rcode-syntax/README.md`）。
- **语言选择**：语言由扩展名映射（`Language::from_path`，T-0018），大小写不敏、取最后一个扩展名、不做内容嗅探；未知扩展名返回 `None` → 不高亮但可正常编辑。M1 语言集为 Kotlin、Rust、JSON、Markdown、Python（Q11）。
- **分工**：T-0017 交付框架 + JSON/Markdown 与全量接口；T-0018 追加 Kotlin/Python/Rust 与扩展名映射；T-0019 交付 `SyntaxSession` 增量与一致性测试；FFI 与渲染属 T-0020。
- **FFI 形状（T-0020 Q-T20-1）**：所有能力挂在现有 `EditorSession` 上。`set_language_hint(file_name)` 只按显示名的扩展名选语言（未知/无扩展名 → `None` = 纯文本，不是错误），并清空该文档的语法树、编辑队列与 span 缓存，但不动文本、版本、光标、选区与历史；`open` 把语言重置为 `None`，调用方随后设置。`refresh_highlight()` 是唯一解析入口，返回 `HighlightRefresh { version, span_count, complete, fallback_full, elapsed_millis }`。`viewport(first_line, max_lines)` 在返回行文本的**同一个 `Doc` 锁快照**里带上窗口 span：`spans`（UTF-8 字节、已裁剪到返回行的字节范围、升序不重叠、单窗口上限 20 000）、`highlighted_version`（`0` = 当前版本无缓存，等于 `version` = 窗口 span 完整）与 `highlight_truncated`，因此文本与高亮不会错配。
- **线程与锁（T-0020 Q-T20-4/Q-T20-5）**：`refresh_highlight` **只能**从后台线程调用，应用侧由 `SyntaxHighlightController` 的单个 worker 协程独占（`SyntaxSession` 是 `Send + !Sync`）。`Doc` 锁只用于取语言/generation/待处理 `TextEdit` 队列与 rope 快照，解析在独立的 syntax 锁下进行；锁序固定为 **syntax → doc**，而编辑路径与 `viewport` 只拿 doc，所以解析期间输入与首帧都不被阻塞（10 MB 首次全量仍可能数秒，Q-T20-3）。每条改变文本的编辑（插入/替换/删除/撤销/重做）都登记一次 `TextEdit`，`Point` 由 `Edit` 的字节偏移与 `removed` 文本推导；队列上限 4 096，超出时丢弃队列并递增 generation，让 worker 直接全量重画而不是回放上万条编辑。
- **缓存与版本（T-0020 V5）**：worker 只在 `version` 与 `generation` 都未变时安装 `HighlightCache { generation, version, spans }`，过期结果返回 `complete = false`。缓存按**文档 generation** 服务：编辑后不立即丢弃，而是用同一 `TextEdit` 平移未受影响的 span、丢弃被编辑命中的 span，`viewport` 继续返回这些仍对齐的旧 span（`highlighted_version` 可能落后一个版本），因此连续输入不会每敲一键就闪回纯文本；只有被编辑的 token 要等下一次解析。`open`/语言切换会清空缓存，旧文件的颜色不会残留；乱序完成的刷新也不会覆盖新版本。
- **降级（T-0020 Q-T20-9）**：grammar/query 编译失败只记录一次 `tracing::error!` 并在本 session 禁用它；`highlight` 返回 `Err` 时清空该版本缓存、记日志并返回 `complete = false`，客户端有界重试，下一次刷新可能重新上色。任何高亮失败都不影响打开、输入、保存，也不把错误文本送进 UI 文案层（ADR-0004 §7）。
- **进程级共享引擎与前台高亮（T-0037，ADR-0005 §4）**：`rcode_syntax::shared_engine()` 用 `OnceLock` 惰性构建并缓存**整个进程**唯一的 `Arc<SyntaxEngine>`（构造失败也缓存），所有 `EditorSession` 共享它；增量树 `SyntaxSession` 仍按文档独立。只有活动标签允许解析：切走时 `cancel_highlight()` 通过 tree-sitter parse/query 的 progress callback 中止正在进行的 pass（返回 `complete = false`，不安装结果），worker 退出后调用 `release_highlight(keep_span_cache)`：≤ 1 MiB 保留 span 缓存与 generation（切回先显示旧颜色），更大的文档或关闭标签时同时丢弃缓存并失效 generation。`SyntaxEngine::highlight_cancellable` / `SyntaxSession::highlight_cancellable` 是带取消检查的入口，原 `highlight` 行为不变。

### 3.4 线程模型
- UI 线程：仅做绘制和输入分发。
- Rust 内部：每个文档一个编辑任务队列（串行），搜索与解析使用独立线程池。
- 禁止在 UI 线程调用可能超过 4 ms 的 Rust 函数（由 `perf-benchmark` skill 校验）。
- 语法高亮（T-0020）：`state/SyntaxHighlightController` 在 `Dispatchers.Default` 上运行**单个** worker 协程（`SyntaxSession` 串行），按版本合并请求、编辑后防抖 120 ms、连续输入最长 500 ms 必刷一次；滚动、光标与选区移动不触发解析。UI 线程上唯一与高亮相关的 Rust 调用是 `viewport`（含三屏窗口 span，基准 p50 ≈155 µs / p99 < 4 ms 于 1 MiB Rust 文档），`EditorView.onDraw` 只读预计算的 run 与预建 `Paint`，零 FFI、零分配。
- **多标签串行化（T-0037）**：每个 `DocumentSession` 的 `open`/另存为/关闭/历史裁剪由该标签的互斥量串行；不同标签的 I/O 可以并行，保存事务仍全局一次一个。`history_bytes`/`trim_history_to` 只在后台调度器调用，检查时机为编辑后 500 ms 防抖与切换/关闭/打开时立即；`cancel_highlight` 无阻塞、可在任意线程，`release_highlight` 在 worker 退出路径执行。全局撤销预算 128 MiB 由 `HistoryBudgetController` 协调（先裁最旧的后台标签，最后才裁活动标签；正在组合输入或保存的标签跳过），200 MiB/180 MiB 内存软提示由 `MemoryPressureController` 做迟滞计量（编辑后约 2 s 低频检查）。

### 3.5 错误处理
- Rust 侧错误使用 `thiserror` 定义枚举，经 UniFFI 映射为 Kotlin sealed 类型。
- 禁止 panic 穿过 FFI 边界；导出函数必须使用 `catch_unwind` 或确保不 panic。
- Kotlin 侧不吞异常，必须映射为 UI 状态或记录日志。

### 3.6 持久化
- 草稿：每 N 秒或每次编辑停顿后写入应用私有目录，格式为“原文件路径 + 版本 + 内容”。
- **草稿自动保存（T-0022，T-0039）**：Kotlin `platform/draft` 负责私有文件持久化，Rust 只提供 `encode`/`format`。草稿目录为 `filesDir/drafts/`，文件名是 `<tabId>.rcdraft`（`tabId` 跨进程稳定，由工作区快照持久化）；`DraftRecord` 同时记录可空的 `documentKey`（SAF URI，`null` = 尚未落盘）。文件内容是二进制记录：magic `RCDRAFT1`、格式版本 2、BOM/换行、文档版本、写入时间、`tabId`、documentKey/path/显示名、payload（`EditorSession.encode(format())` 的输出）、payload 的 CRC32；读取时校验 magic/版本/长度上限/校验和以及文件头与请求的 `tabId` 一致，任何一项不符都返回 `null` 而不是抛异常。v1 草稿（`sha256(key)` 文件名、无 `tabId`）未发布，按版本号跳过而不迁移。写入先写同目录 `.tmp`，`flush` 后尽力 `fd.sync()`，关闭后再 `renameTo` 目标文件；失败时删除 `.tmp`，上一份草稿逐字节不变（A9）。
- **草稿触发与清理（T-0022 / T-0037）**：`state/DraftAutosaveController` 在编辑停顿 1 500 ms 后写一次，连续输入时每 15 s 至少落盘一次；`Activity.onStop` 调 `flushNow()` 立即写。编码在 `Dispatchers.Default`、写盘在 `Dispatchers.IO`，整个写入在 `NonCancellable` 中执行；写入失败只记 logcat（`rcode-open`），不改变 `dirty`、不阻塞编辑。打开/保存事务进行中暂停草稿 I/O；保存成功、用户确认放弃并打开其它文件后删除对应草稿。启动时在 `viewModelScope` 的 IO 上异步删除 7 天前的草稿与 1 小时前的遗留 `.tmp`（Q5，失败只记日志）。rename 只保证进程被杀/写入失败不破坏上一份草稿，不承诺掉电后的目录项持久性（Q-T10-1）。
- **每标签草稿（T-0037，T-0039）**：每个 `DocumentSession` 有自己的 `DraftAutosaveController`，只有活动标签持有 pending/定时器；切走时 `flushNow()`（写盘在后台完成，不阻塞切换），后台标签不再产生新的写入；关闭/丢弃删除该 `tabId` 的草稿，保存成功后也删除该 `tabId` 的草稿（另存为不改变 `tabId`，天然只占一个槽位）。`DraftKey` 已移除：草稿主键就是 `tabId`。
- **会话快照（T-0039）**：`platform/session/FileSessionSnapshotStore` 把标签集合写到 `filesDir/session/session.rcsnap`（手写大端记录：magic `RCSNAP01`、格式版本、活动标签、`nextTabId` 水位、每标签的 `tabId`/可空 `documentKey`/显示名/路径/`dirty`/光标字节/滚动像素）。写入复用 `.tmp` + `renameTo` 协议；读取校验 magic/版本/长度/`tabCount`/`tabId` 唯一性/活动标签/水位/浮点有限性，任一不符就删文件并返回 `null`（降级到 M1 路径）。`state/session/SessionSnapshotWriter` 在主线程接收快照、在 IO 上合并写入：同一时刻最多一个写协程，期间的新快照替换 pending；`Activity.onStop` 调 `flushNow`。
- **启动恢复与懒加载（T-0023 / T-0039）**：启动顺序固定为 `deleteExpired(now)` → `DraftStore.list()` → 快照 `read()`（都在 IO 上）。有快照时按顺序 `restoreTabs`：沿用持久化 `tabId`、重新分配 `documentId`、每个标签建 O(1) 空会话并标 `unloaded`；新标签 id 水位取 `max(快照 nextTabId, 快照内最大 tabId+1, 磁盘草稿最大 tabId+1)`，保证永不复用。**只装载活动标签**（Q18）：脏标签读自己的草稿，干净文件标签读原文件（授权丢失则只读），无 URI 标签无需 I/O；成功后恢复光标（`setSelection`）与滚动，其它标签首次激活才读。草稿的 `documentKey` 必须与快照一致，否则视为孤儿删除；单份草稿损坏只删除该草稿并回退到文件/空内容（Q-T39-3），不关闭标签。装载期间标签栏冻结、头部显示“正在读取”；恢复不弹对话框（Q-T39-6）。无快照（首次升级/快照损坏）时保留 M1 行为：取 `savedAtMillis` 最新一份草稿恢复为单标签（`DraftAutosaveController.pause()` → 只对该 `tabId` `read`；文件草稿只 `adopt` 不读原文件；`lastSavedVersion = opened.version - 1` 保持 dirty；提交前校验启动版本/无 URI/不 dirty；失败删除草稿并一次性提示）。恢复全程在 `finally` 中 `resume()`，冷启动不被草稿 I/O 阻塞。
- **外部变化检测与冲突（T-0051）**：`DocumentBaseline` 保存大小、前 4 KiB SHA-256 与可得 provider `LAST_MODIFIED`，在打开/保存/另存为/重载时从已有字节计算；`ContentResolverDocumentIo.probe` 先查 `SIZE`/`LAST_MODIFIED`，缺失或不可比时只读前 4 KiB 哈希，失败映射为 `NotFound`/`PermissionDenied`/`Unavailable`/`Io` 且不弹冲突。纯函数 `ExternalChangePolicy` 决定无基线、未变、需哈希或已变化。检测时机为标签激活、`MainActivity.onStart→onAppForeground()`（仅活动标签，不刷新文件树，Q-T51-7）与原位保存前；同标签在途探测合并，结果发布前校验 `tabId`/`documentId`/`documentKey`/基线/版本，过期或非活动结果丢弃。未 dirty 的静默重载与 dirty 的“重新读取”都把外部内容作为一次可撤销的整篇替换（`replaceDocument`：用现有 `replaceRange` 保留撤销/重做历史，不解码新会话），保持 `documentId`、夹取光标、折叠选区、保留滚动、更新格式/句柄/基线并删除草稿；`EditorViewport.reloadDocument` 显式刷新布局与 IME。dirty 冲突使用 `com.hbcao.rcode.ui.Dialog`（标题“检测到外部修改”），选项为取消 / 重新读取 / 对比（禁用占位，归 T-0061）/ 覆盖；取消保留未决但不重复弹同一指纹，保存时强制再弹。覆盖复用保存事务（不检查基线，保留撤销历史，成功后更新基线并清脏）；只读/无 URI 标签的覆盖降级为另存为。保存前快速探测失败或 dirty 冲突会中止保存，关闭前保存同样保持标签打开。草稿格式 v3 持久化基线并继续读取 v2（视为无基线）；`FileDraftStore`/`DraftAutosaveController` 允许同版本仅基线变化时重写元数据。保存事务备份阶段在同一遍读取中核对大小与前 4 KiB 哈希，不匹配返回 `SaveResult.ExternalChanged` 且在截断前中止、原文件不变。探测与备份校验之间仍有外部写入窗口；元数据相同且前 4 KiB 未变的尾部修改在非保存时机可能漏检（Q29/Q-T51-1 已接受）。
- **设置（T-0048 / T-0049）**：使用 `androidx.datastore:datastore-preferences`（Q26），文件为 `filesDir/datastore/rcode_settings.preferences_pb`（Q-T48-1）。`platform/settings` 定义键（`PreferenceKeys`）、进程内唯一的 provider（`SettingsDataStore.get`，重复初始化不会抛 `IllegalStateException`）与 DataStore 实现（`DataStoreSettingsRepository`）；`state` 只暴露 `PersistedSettings`（不可变模型 + 夹取/回退）与 `SettingsRepository` 接口。损坏文件由 `ReplaceFileCorruptionHandler` 清空并记录一条 `rcode-settings` 日志，随后按默认值工作，不崩溃、不阻塞首屏；缺失键、类型不匹配、未知枚举一律回退默认值。所有读写经 DataStore 的 IO 协程（`Flow`/`suspend`），禁止 `runBlocking` 和主线程 `first()`。工作区状态使用**独立文件** `rcode_workspace.preferences_pb`（T-0041），不共享本文件。设置分层按 ADR-0008：默认（代码）→ 全局（本 DataStore）→ 工作区（M3 预留 `.rcode/settings.toml`）→ 会话（内存）。`MoreMenu → Settings` 设置页是**唯一**写全局层的入口，只调用 `SettingsRepository` 的逐键 setter；`EditorMenu` 只写当前标签的内存覆盖，不持久化。运行时有效值由 `state/SettingsMerge.merge(defaults, global, overrides)` 合并后投影到 `EditorViewSettings`（保留 `wrapColumns`/`wrapBuilding`/`installedTabWidth` 等运行时字段），`tabWidth` 变化调用 `requestTabWidth()`、软换行关闭调用 `requestWrapColumns(0)`，不绕过 T-0034/T-0064 的视觉索引重建路径。设置页用 `navigation-compose` 作为覆盖层叠在编辑器之上（编辑器不离开 composition，滚动与光标不变），覆盖期间调用 `MainViewModel.setEditorInputSuppressed(true)` 让下层 `EditorView` 放弃焦点并屏蔽硬件键/IME，避免改到被遮住的文档；M2-A2 只验收全局层。主题（T-0050）在 Compose 层解析并由 `MainActivity` 应用：`resolveDarkTheme(theme_mode, isSystemInDarkTheme())`（纯函数，JVM 可测）决定浅/深，`RcodeTheme(darkTheme)` 一次性切换手写的 `lightColorScheme`/`darkColorScheme` 与 `ui/theme/ThemePalettes.kt` 的两套 `EditorColors`/`ActionBarColors`（`LocalEditorColors` / `LocalActionBarColors` 提供）。编辑器不重建：`MainScreen` 在 `AndroidView.update` 调 `EditorView.setColors()`，只重涂 Paint/背景并 `invalidate()`，不调 session、不改版本/选区/视口、不重算高亮；色板完整性与 WCAG 对比度由 `ThemePalettesTest` / `ThemeContrastTest` 守护。冷启动窗口由 `values/themes.xml` + `values-night/themes.xml` 的 `@style/RcodeTheme` 跟随系统深浅，运行时用 `WindowInsetsControllerCompat` 调状态栏/导航栏图标明暗（Q-T50-4）。；会话层按标签隔离的切换/新建/恢复/关闭时序与验收归 T-0066。
- **工作区（T-0041，ADR-0006）**：只支持一个当前工作区，状态（树 URI、显示名、
  `canWrite`、加入时间）保存在独立 DataStore 文件
  `filesDir/datastore/rcode_workspace.preferences_pb`（`platform/workspace/WorkspaceStore`，
  键 `workspace_tree_uri` / `workspace_display_name` / `workspace_can_write` /
  `workspace_added_at_millis` / `workspace_version=1`），不与设置文件或 `SessionSnapshot`
  共享实例、键或记录。SAF 树授权由 `TreePermissions` 按 `READ|WRITE → READ` 持久化并在
  `persistedUriPermissions` 中校验，只对树根取/释放；树内文档继承前缀授权，`DocumentIo`
  的 `GrantSource`（`SingleFile` / `Tree(treeUri)`）据此跳过逐文档授权，`canWrite` 与
  `holdsReadGrant` 取自树授权。启动时恢复工作区并校验授权与一次根目录查询：授权缺失、
  根不存在或 provider 不支持时进入“不可用（需重新授权）”状态（保留存储记录、标签与
  草稿，界面提供重选入口），可验证的只读授权降级为只读。切换工作区先完成新树授权、
  根校验与持久化再原子替换，失败不破坏旧工作区；旧树授权由
  `WorkspaceGrantRefs` 按文档 URI 的树前缀引用计数保留，最后一个引用关闭时按平台
  列出的精确 flags 释放，同时保留的树授权最多 4 条（超出时只清理最旧未引用者，全部
  仍被引用则保留并记日志）。
- **工作区目录枚举（T-0042，ADR-0006）**：Kotlin `platform/workspace` 用
  `DocumentsContract.buildChildDocumentsUriUsingTree` + `ContentResolver.query` 按目录列举
  （投影 `DOCUMENT_ID`/`DISPLAY_NAME`/`MIME_TYPE`/`SIZE`/`LAST_MODIFIED`，缺失列按
  `null`、缺 MIME 按文件处理；目录判定用 `MIME_TYPE_DIR`；单目录 20 000 条截断并置
  `truncated`；`TreeError` 映射 `NotFound`/`PermissionDenied`/`UnsupportedProvider`/`Io`），
  所有查询只在注入的 IO 调度器上执行，协程取消粒度为目录。忽略文件（每目录
  `.gitignore`/`.ignore` 与工作区根 `.git/info/exclude`，后者经 `.git`/`.git/info` 定位）
  以原始字节读取，读不到或超 512 KiB 按不存在处理。`state/workspace/WorkspaceEnumerationSession`
  负责按需列举、把根到当前目录的忽略源重放到 `rcode-ffi` 导出的
  `WorkspaceClassifier` 作用域栈（push→classify→pop）、总条目 200 000 与深度 32 守卫、
  错误子树隔离与截断标记，不缓存/持久化条目列举结果；`.git` 作为条目返回但会话不进入。
  Rust `rcode-workspace` 不接触文件系统，只做忽略匹配与确定性排序，每目录 3 次同步 FFI
  调用（以该目录条目数为界）。
- **文件树状态与 UI（T-0043）**：`state/workspace/FileTreeController` 持有当前工作区的
  `WorkspaceTreeSource`（生产为 `WorkspaceEnumerationSession`），首次打开抽屉才列根目录，
  展开时按需列子目录，失败按目录隔离并支持重试，截断/深度以行内提示展示；条目缓存
  只在内存且上限 50 000 条（优先裁剪未展开/最旧目录）。展开路径集合持久化到工作区
  DataStore 的可选键 `workspace_expanded_paths`，缺失/类型错误回退空集合，切换工作区清空，
  不写设置文件或会话快照；“隐藏被忽略项”开关仅会话内有效。工作区切换、不可用、刷新与
  `ViewModel.onCleared` 取消在途列举、丢弃过期结果并关闭旧会话。`MainScreen` 用
  `ModalNavigationDrawer`（`gesturesEnabled=false`）承载 `WorkspaceDrawer`，不移动或重建
  编辑器；树内文件 URI 由 `DocumentsContract.buildDocumentUriUsingTree` 生成并沿用
  `GrantSource.Tree` 与 `openDocument`；当前文件按文档 URI 精确匹配高亮已加载可见行，
  不自动展开或滚动。常驻 `WorkspaceBanner` 已移除，工作区提示只在抽屉内显示。
- **文件树文件操作（T-0063）**：`platform/workspace/WorkspaceFileOperations` 封装
  `DocumentsContract.createDocument` / `renameDocument` / `deleteDocument` /
  `moveDocument` 与流式复制（只在 IO 调度器执行，异常映射为
  `WorkspaceOperationError.NotFound/PermissionDenied/UnsupportedProvider/Io`）。
  `renameDocument`/`moveDocument` 不支持时降级为“复制副本 + 删除原文件”（文件夹递归
  复制/删除，失败或取消清理半成品并保留原条目）；非空文件夹删除被拒时递归删除子项。
  `state/workspace/FileTreeController` 持有单条内存剪贴板与操作进行中标记，按父目录
  重载缓存、裁剪被删/改名/移动子树的展开路径并持久化，目标文件夹不自动展开。
  `MainViewModel` 串行化文件操作（工作区切换/关闭/销毁时取消并丢弃过期结果）：新建
  文件自动打开标签、新建文件夹不展开；删除文件/文件夹不关闭标签而是转为 `dirty` 草稿
  （清空 `documentKey`/保存句柄/路径，保留文本、撤销、选区、滚动与 `tabId` 草稿槽）；
  重命名/移动打开文件时用返回的新 URI 更新标签键、显示名、路径与保存句柄并刷新草稿元数据；
  重命名/移动文件夹前仅关闭已确认位于子树内的标签（相对路径无法判定时中止并提示），
  其余同树标签保留并走 ADR-0005 §2 脏标签三选；取消或保存失败中止操作。根目录“关闭
  文件夹”清空 `WorkspaceStore`（含展开集合）与树/剪贴板状态、不关闭标签而将当前树标签
  转为 `dirty` 草稿，并通过 `WorkspaceGrantRefs.deactivate` 释放无引用旧树授权、不写
  设置或会话快照。用户可见文案全部进中英文 `strings.xml`，长按菜单/对话框/错误提示
  带 `testTag` 与无障碍语义。
- 不使用数据库，除非 M2 之后出现明确需求。
- **保存事务**（T-0010）：Kotlin `platform/document/AtomicDocumentSaver` 先在 `cacheDir/save/` 写入新字节，再备份原文件，然后用 `"wt"` 截断覆盖并回读校验；任何可捕获的失败都用备份回滚。事务主体在 `NonCancellable` 中执行，同一 saver 实例用 `Mutex` 串行化。
- **保证边界（Q-T10-1、Q-T10-2）**：只保证**失败原子性**——可捕获的 I/O/校验失败后，原文件字节与保存前一致（A7）。不保证进程在“截断原文件之后、回滚完成之前”被系统杀死时的磁盘一致性；此时保存未报告成功，未保存内容由草稿（T-0022/T-0023，G4）兜底。磁盘级崩溃恢复（journal、启动检查）留到 M2 评估。
- **保存事务的调用方（T-0013）**：`MainViewModel` 只通过 `DocumentSaver` 接口调用事务（JVM 测试用假实现），并在保存期间拒绝打开/另存为，保证 `AtomicDocumentSaver` 运行期间目标 URI 的持久权限不被释放。事务返回的字节数与 `encode`/`save` 分段耗时进 logcat（`rcode-open` 标签），供 T-0025 对照 A1。

## 4. 目录结构（规划）

```
Rcode/
├── .agents/                  # 本工作区
├── app/                     # Android 应用模块（Kotlin + Compose）
│   └── src/main/kotlin/…/
│       ├── ui/
│       ├── editor/
│       ├── state/
│       ├── platform/
│       └── bridge/
├── core/                    # Rust workspace
│   ├── Cargo.toml
│   ├── crates/
│   │   ├── rcode-buffer/
│   │   ├── rcode-fs/        # 文件内容处理：编解码、BOM、换行（不接触 UniFFI）
│   │   ├── rcode-syntax/
│   │   ├── rcode-workspace/ # SAF 工作区忽略匹配、排序（不接触文件系统/UniFFI）
│   │   ├── rcode-search/
│   │   └── rcode-ffi/       # UniFFI 导出层（唯一对 Kotlin 暴露的 crate）
│   └── tests/
├── docs/                    # 面向人类的正式文档（由 .agent 派生）
├── scripts/                 # 构建与辅助脚本
├── .github/workflows/
├── settings.gradle.kts
└── build.gradle.kts
```

规则：只有 `rcode-ffi` 对外暴露接口，其它 crate 不得被 Kotlin 直接依赖。

## 5. 依赖选择（初版，需 ADR 确认）

| 用途 | 候选 | 备注 |
|---|---|---|
| 文本缓冲 | `ropey` | 成熟的 rope 实现 |
| 语法高亮 | `tree-sitter`（0.27.2）与五种 grammar；`tree-sitter-highlight`（0.27.2）仅 dev-dependency（测试 oracle） | 见 ADR-0004；query vendor 在 `core/crates/rcode-syntax/queries/`，版本 pin 在 `core/Cargo.lock` |
| 文件遍历 | `ignore` | ripgrep 同源；只使用 `gitignore` 匹配模块与逐目录作用域栈，SAF 路径不使用 `WalkBuilder`，不支持 Android 上不可得的全局 gitignore（ADR-0006） |
| 搜索 | `grep-regex`、`grep-searcher` | 与 ripgrep 相同；遍历由 Kotlin 分批读、Rust 分批搜（ADR-0006 §5） |
| FFI | `uniffi` | 生成 Kotlin 绑定 |
| 构建 | `cargo-ndk` | 交叉编译 Android |
| 异步 | `tokio`（仅 M3 起）、`rayon`（并行搜索） | 按需引入；M2 不引入 `rayon`（ADR-0006 §5） |
| 错误 | `thiserror` | 库层错误 |
| 日志 | `tracing` | Rust 侧统一日志，转发到 logcat |
| 编辑器视图 | 自研 Canvas | 不默认引入 Sora Editor，见 ADR 0001 说明 |

每新增依赖必须在 `conventions.md` 的依赖检查清单中通过审核。
