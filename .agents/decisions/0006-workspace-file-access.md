# ADR-0006：工作区文件访问采用 SAF 目录树（惰性列举 + Rust 侧忽略匹配）

- **状态**：Accepted
- **日期**：2026-12-09 16:10
- **决策人**：HBcao
- **相关任务**：T-0040（本 ADR）、T-0041（工作区打开与持久化）、T-0042（文件树枚举与 `.gitignore`）、T-0043（文件树 UI）、T-0046（全局搜索核心）、T-0047（全局搜索 UI）、T-0051（外部变化检测）、T-0063（文件树文件操作）；backlog Q19、Q20、Q21、Q22、Q23、Q25、Q31

## 背景

M2 要交付“文件树（打开文件夹，忽略 `.gitignore` 规则）”和“全局搜索”，验收 M2-A1 为“在 10 万文件的目录中，全局搜索首条结果 < 1 s”（`roadmap.md` §M2）。这两项都必须先确定一件事：**应用在 Android 上如何访问一个目录及其子文件**。

现状（以代码为准）：

- M1 只支持用 `ACTION_OPEN_DOCUMENT` 打开**单个文件**：`platform/document/ContentResolverDocumentIo.kt` 读整个文档字节（64 MiB 硬上限）、按 URI 取持久读/写授权、`DocumentIo.release` 释放授权。没有目录访问能力。
- `ContentResolverDocumentIo.documentPath()` 把 documents-provider 的 `documentId` 映射成 `/storage/emulated/0/...` 之类的**显示用**路径，它只是头部副标题；文件 I/O 一律走 `ContentResolver`，代码里没有任何 `java.io.File` 读取。
- `core/` 目前只有 `rcode-buffer`、`rcode-fs`、`rcode-syntax`、`rcode-ffi`；`rcode-search` 与工作区 crate 都还不存在。`architecture.md` §5 的依赖表写着“文件遍历 | `ignore` | ripgrep 同源，支持 .gitignore”，但把 `ignore` 用在 SAF 目录树上并不直接成立（见下）。
- 多文档与标签已按 ADR-0005 落地：`state/session/DocumentSessionHost` 的 `documentId` 语义是“安装新的 `EditorSession` 时分配”，标签身份是持久化 `tabId`，草稿主键是 `tabId`。**会话快照（`SessionSnapshot`）不是工作区**，ADR-0005 §6 已明确这一点。

Android 侧的硬约束：

1. **没有真实路径**：SAF 只给出 `content://` URI。应用能直接用 `java.io.File` 访问的只有自己的私有目录（`filesDir`、`cacheDir`）与随 APK 分发的文件；共享存储在 API 29+ 是 scoped storage，读不到别人的目录，从 API 30 起遍历共享存储需要 `MANAGE_EXTERNAL_STORAGE`（“所有文件访问权限”）。
2. **`MANAGE_EXTERNAL_STORAGE` 是敏感权限**：Play 要求逐项申报用途，用户需在系统设置里单独授予；对一个代码编辑器来说用途勉强成立，但会带来上架审核风险，并且与 M1 已经建立的“只用授权 URI”模型冲突。声明新权限按 `workflow.md` §4 需要人类审批。
3. **`ignore` crate 的常规入口是 `WalkBuilder`**，它直接走 `std::fs`（真实路径、`metadata`、符号链接）。SAF 下无法使用它的遍历；只有 `ignore::gitignore`（`GitignoreBuilder` + `matched_path_or_any_parents` 之类）可以在**不做文件系统访问**的前提下按相对路径匹配，前提是调用方自己按目录层级维护作用域。
4. **`grep-searcher` 只要求 `Read`**：可以搜一个 `&[u8]` 缓冲区，不需要文件路径；`grep-regex` 同样与文件系统无关。二进制检测由 `grep-searcher` 在 buffer 上完成。
5. **provider 查询是 binder 往返**：`ContentResolver.query` 每个目录一次，返回该目录**全部**子项（`DocumentsProvider` 不支持 `LIMIT/OFFSET`，不能分页）；一次查询通常 0.3–3 ms，离奇 provider 更慢。10 万文件如果分布在约 2 000 个目录，光是列目录就是 2 000 次往返。
6. `minSdk = 24`、`targetSdk = 36`。`ACTION_OPEN_DOCUMENT_TREE`（API 21）、`DocumentsContract.buildChildDocumentsUriUsingTree`（API 21）、`takePersistableUriPermission` 的树形前缀授权都可用。
7. API 30+ 的 DocumentsUI **禁止选择若干顶层目录**（内部存储根、`Download` 根、`Android/data`、`Android/obb`），用户只能选子目录。这直接影响工作区根的选择与 Q31 语料的搭建方式。

已确认的方向（Q19–Q22、Q25、Q31）：

- **Q19**：保留“打开单个文件”，新增“打开文件夹”，两者共用标签栏。
- **Q20**：文件树能力为浏览 / 打开 / 新建 / 重命名 / 删除 / 移动。
- **Q21**：先用 SAF `ACTION_OPEN_DOCUMENT_TREE` + 惰性列举，接受 10 万文件可能达不到 M2-A1，并据此校准指标；`MANAGE_EXTERNAL_STORAGE` / 真实路径方案需 Play 申报。
- **Q22**：`.gitignore` 语义与 ripgrep 一致（嵌套 `.gitignore`、`.ignore`、全局 gitignore、`.git/info/exclude`）；忽略项文件名显示为灰色。
- **Q23**：`ignore`、`grep-regex`、`grep-searcher`、`regex`、`rayon` 等按任务逐项审批后引入。
- **Q25**：结果上限 1 000、每文件 50、单文件 5 MB、跳过二进制、默认不搜隐藏文件（可开关）。
- **Q31**：M2-A1 的语料构成与参考机型沿用 M1 Q10 的同一台机器。

### 需要决定的点

1. 访问模型：SAF 目录树、`MANAGE_EXTERNAL_STORAGE` 真实路径，还是两者并存。
2. 遍历权属：谁持有 DFS 状态机（Kotlin 还是 Rust），FFI 形状如何，是否引入 Rust→Kotlin 回调。
3. `.gitignore` 匹配放在哪一侧，`ignore` crate 具体用哪个模块；Q22 里的“全局 gitignore”在 Android 上是否可得。
4. 工作区身份、持久授权生命周期、与 ADR-0005 会话快照/草稿的关系。
5. 工作区内文件的打开与保存如何复用 M1 的 `DocumentIo`（子文档的授权来自树的前缀授权，不能逐个 `takePersistableUriPermission`）。
6. M2-A1 的可达性判断、测量口径，以及达不到时的处置规则。
7. 边界：单/多工作区、目录内条目数上限、深度上限、provider 能力差异、隐藏文件、大文件与二进制。

### 约束

1. **SAF I/O 只能在 Kotlin**（`architecture.md` §2：“文件读写 | Kotlin（SAF）读取 URI，Rust 处理内容”）。Rust 不解释 `content://` URI（只看到不透明的字符串或字节），也不得为遍历去趟 `std::fs`。
2. **同步 FFI ≤ 4 ms**（`architecture.md` §3.4）：任何 `ContentResolver.query` 都必须在 `Dispatchers.IO`（或专用 IO 调度器）上，不得在 UI 线程；Rust 的同步调用一次只处理有界批量（一批目录/一批文件），不得在单次调用里跑完整棵树。
3. **Kotlin 不缓存全文**（§3.1）：搜索按批次传字节，处理完即丢；不把整棵树的内容或全文留在 Kotlin 状态里。
4. **不新增权限**：M2 不声明 `MANAGE_EXTERNAL_STORAGE`、不新增 `READ_EXTERNAL_STORAGE`/`WRITE_EXTERNAL_STORAGE`（按 `workflow.md` §4，权限变更需人类审批，且本 ADR 提议不引入）。
5. **依赖政策**：`conventions.md` §6 五项清单；`ignore` 的 `WalkBuilder` 路径在 M2 不使用（见 §3），许可证仍按 §6 审批。
6. **范围不变**：M2 仍是 `roadmap.md` §M2 的 7 项；本 ADR 不引入索引、不引入文件监听、不做多工作区、不做虚拟文件系统抽象层。
7. **与 ADR-0005 的分工**：工作区（打开的文件夹）与会话快照是两件事；工作区状态不写进 `session.rcsnap`，草稿主键仍是 `tabId`，文档身份仍是 `DocumentKey`（文件 URI）。

## 备选方案

1. **方案 A：只用 SAF 目录树（`ACTION_OPEN_DOCUMENT_TREE`），惰性逐目录列举，忽略匹配在 Rust**（推荐）
   - 优点：
     - 与 M1 的 `ContentResolver` 模型一致：`DocumentIo`、`SavableDocument`、`AtomicDocumentSaver`、草稿、外部变化检测都能复用同一套 URI 语义，不需要第二套“文件字节怎么来”的抽象。
     - 不需要新权限，不需要 Play 申报，上架与隐私说明简单；用户授权范围显式可见（每棵树一条 `content://` 授权）。
     - 惰性列举天然满足“只展开的目录才查询”，首屏成本与目录规模无关；10 万文件不会在打开工作区时一次性阻塞。
     - `.gitignore` 匹配可以完全放在 Rust（`ignore::gitignore`），保留 ripgrep 语义与 Rust 单测（可用真实临时目录与 `ignore::Walk` 对拍），同时不违反“SAF I/O 在 Kotlin”。
     - 全局搜索按“批读文件 + 批搜缓冲”实现，搜索计算仍在 Rust，符合 G3。
   - 缺点：
     - 遍历受 binder 往返限制，10 万文件的冷扫描大概率 > 1 s，M2-A1 可能达不到（Q21 已接受这一点）。
     - 无法使用 `ignore::WalkBuilder` 的整树并行遍历；Rust 侧要自己维护“目录 → 忽略规则”的栈，存在与 ripgrep 语义漂移的风险（用测试兜底）。
     - 无法读取应用范围外的全局 gitignore（`$HOME/.config/git/ignore`、`core.excludesFile`），Q22 的“全局 gitignore”在 Android 上不可得。
     - provider 能力差异（列缺失、超大目录、MediaStore 类 provider 不支持目录语义）要逐项兜底。
     - 无法用 `FileObserver`/`inotify` 监听变化，刷新只能是“手动 + 回前台 + 打开文件时校验”。
2. **方案 B：`MANAGE_EXTERNAL_STORAGE` + 真实路径，`ignore::WalkBuilder` 全速遍历**
   - 优点：Rust 可以直接 `WalkBuilder` 并行遍历 + 并行 `grep`，10 万文件达到 A1 几乎无悬念；M1 的 `DocumentIo` 也能简化成 `File` 读写。
   - 缺点：
     - 新权限 + Play 逐项申报 + 用户需进系统设置手动授予；被拒时整个文件树不可用，必须再写一套 SAF 兜底，等于同时维护两条路径。
     - 违反 `architecture.md` §2 的“文件读写 Kotlin（SAF）”边界，且“所有文件访问”对一个宣称只读用户所选目录的编辑器是过度授权（G4 之外的安全与信任成本）。
     - Scoped storage 下真实路径读写仍有分区/挂载差异（`/sdcard`、`/storage/emulated/0`、`/storage/XXXX-XXXX`），需要自己做路径规范化与权限判定。
     - M1 的原子保存事务、草稿、权限释放、URI 去重都要按“有路径/无路径”分叉，回归面大。
3. **方案 C：两者并存——默认 SAF 目录树，另提供“全盘模式”开关（`MANAGE_EXTERNAL_STORAGE`）**
   - 优点：普通用户走 SAF，追求 A1 的用户可显式授予全盘权限；性能与合规各取所需。
   - 缺点：两套遍历/读文件/保存/权限实现同时存在，测试矩阵翻倍（每条路径都要覆盖打开、保存、草稿、忽略、搜索、外部变化），M2 交付风险过高；全盘模式还要新增权限申报与文案。**定位：M2 之后如果 A1 被证明必须达成，再以新 ADR 评估。**
4. **方案 D：SAF 目录树 + 首次全量子扫描 + 本地索引（文件清单缓存）**
   - 优点：重复搜索、文件树首屏、模糊跳转都会变快；首条结果可以在索引建立后做到百毫秒级。
   - 缺点：首次扫描在 SAF 下依旧慢（索引只摊薄后续成本，不改变首次）；SAF 没有可靠的变化通知，索引会静默过期，必须做“回前台全量校验”或接受结果集错误；索引持久化引入了新的数据格式与迁移（`conventions.md` 明确“不使用数据库，除非明确需求”）；M2 范围没有“索引”这一项。**定位：M3+ 候选，若 A1 长期不达标再评估。**
5. **方案 E：不引入工作区 crate，遍历与忽略匹配全放 Kotlin**
   - 优点：FFI 只保留“读字节 / 搜缓冲”，没有新 crate；Kotlin 侧代码更连贯（它本来就要做 SAF I/O）。
   - 缺点：`.gitignore` 语义（嵌套、否定、目录规则、`**`、优先级）在 Kotlin 重写一遍等于重写 `ignore` 的匹配器，Q22 的“与 ripgrep 一致”几乎无法保证，也无法用 `ignore::Walk` 对拍；违反 G3（核心逻辑进 Rust）。**不采用。**

## 决定

采用 **方案 A**：M2 的工作区访问**只**使用 SAF 目录树（`ACTION_OPEN_DOCUMENT_TREE`），由 Kotlin 持有 DFS 状态机并做全部 SAF I/O，Rust 新增 `rcode-workspace` crate 负责 `.gitignore`/`.ignore`/`.git/info/exclude` 的**匹配**与**排序/分页/上限**，全局搜索由 Kotlin 分批读字节、Rust 分批匹配。

一句话理由：在 Android 上，“能访问用户目录”与“有真实路径”不可兼得，而 M1 已经用 URI 模型把打开/保存/草稿/权限全部建立在 SAF 上；沿用 SAF 让 M2 只增加“列举目录”这一种新 I/O，代价是接受 10 万文件冷扫描的 binder 成本并据此校准 M2-A1。

### 代价摘要

| 维度 | 本方案的代价 / 保障 |
|---|---|
| 新权限 | 无。不声明 `MANAGE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE`。 |
| 新依赖 | 仅 `ignore`（只使用 `gitignore` 模块），由 T-0042 按 §6 审批；`grep-regex`/`grep-searcher`/`regex` 由 T-0046/T-0044 审批；`rayon` M2 不引入（binder 是瓶颈，见 §5）。不引入 `androidx.documentfile`（直接用 `DocumentsContract`，避免逐名查询与多一层包装）。 |
| 性能 | 列目录成本与目录数线性相关，与文件大小无关；搜索是“批读 + 批搜”，首条结果取决于命中位置在 BFS 序中的早晚。M2-A1 需要实测并按 §7 的规则判定。 |
| Rust 复杂度 | 自建“忽略作用域栈”（`ignore::gitignore` 逐目录 push/pop），不能直接用 `WalkBuilder`；用 `ignore::Walk` 对拍测试把语义漂移压到可接受范围。 |
| Kotlin 复杂度 | 新增 `platform/workspace`（SAF 列举、树 URI 拼装、provider 错误映射）与 `state/workspace`（DFS、分批、取消、结果流）；`DocumentIo` 需要增加“子文档授权来自树”的路径。 |
| 兼容性 | M1 单文件流程不变；`DocumentKey` 仍是文档 URI 字符串；ADR-0005 的标签/草稿/快照模型不变。 |

以下小节是约束性内容；具体类名、方法名可在 T-0041–T-0047 中调整，但访问模型、I/O 归属、忽略匹配归属、权限与上限不得放宽。

### 1. 访问模型与权限

- 唯一入口是 `ACTION_OPEN_DOCUMENT_TREE`（`MainScreen` 发起，M1 的 `ACTION_OPEN_DOCUMENT` 与 `ACTION_CREATE_DOCUMENT` 保持不动）。Intent 必须带 `FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_WRITE_URI_PERMISSION | FLAG_GRANT_PERSISTABLE_URI_PERMISSION | FLAG_GRANT_PREFIX_URI_PERMISSION`。
- 结果 URI 交给 `platform/workspace/TreePermissions`：按 `READ|WRITE` 调 `takePersistableUriPermission`，失败则退化为 `READ`（只读工作区），再失败则整个工作区不可用并提示。只读/可写状态是工作区的一等属性（UI 用徽标显示），不允许“假装可写、保存时才失败”。
- 前缀授权意味着**子树内所有文档自动可读写**，因此：
  - 不得对树内文档再调 `takePersistableUriPermission`（对未持有显式授权的子 URI 调用会抛 `SecurityException`，某些 provider 甚至会对根 URI 报错）；
  - 不得对树内文档调 `releasePersistableUriPermission`（会误伤整棵树）；`DocumentIo.release` 必须能区分“单文件授权”与“树内文档”。
- **禁止把 `documentPath()` 的结果用于 I/O**。`documentPath` 只用于显示；任何 `java.io.File` 打开用户目录的代码都视为违规（评审项）。需要路径的 crate（`ignore::WalkBuilder`、`grep` 的 mmap 路径）在 M2 的工作区路径上不得启用。
- 持久授权有系统上限（AOSP 现为 128 条/应用）。M2 只有**一个**工作区，但旧工作区的授权在被打开文件引用期间予以保留（§2），因此仍要有一个上限：同时保留的树授权最多 4 条，超出时按最旧未引用者释放并记日志。

### 2. 工作区身份、持久化与生命周期

- **工作区身份 = 树 URI**（`content://.../tree/...`）。`WorkspaceKey(treeUri: String)` 与 `DocumentKey(uri: String)` 是两个类型，禁止互相隐式转换：前者代表“一个可列举的目录”，后者代表“一个可读写的文档”。
- 工作区状态（树 URI、显示名、`canWrite`、加入时间）持久化到 DataStore（T-0048 的存储层，T-0041 写入），**不写进** `SessionSnapshot`（ADR-0005 §6）。启动时读取工作区状态并校验 `contentResolver.persistedUriPermissions` 是否仍覆盖该树；不覆盖则工作区进入“不可用/只读”状态（§8），不回滚标签、不删除草稿。
- 只支持**一个**当前工作区（M2）。切换工作区：
  1. 先完成新树的授权与根列举校验，成功后原子替换 `WorkspaceState`；
  2. 旧树的授权**不立即释放**：`WorkspaceGrantRefs` 记录“还有没有打开的标签属于该树”（按 `treeUri` 前缀匹配文档 URI）；仍有引用则保留，最后一个引用关闭时释放；
  3. 旧树的展开状态、分页缓存全部丢弃；
  4. 旧树中被打开的标签**不关闭、不重载**，只是可能失去原地保存能力（§6）。
- 不持久化目录列举结果（磁盘或内存跨进程）。内存里只保留已展开目录的分类结果（§3 的 LRU），进程重启后重新列举。
- 展开/折叠的目录路径集合可以持久化（纯 UI 状态，体积小），由 T-0043 决定是否要做。
- 工作区不参与标签去重、不参与草稿命名：从树里打开的文档仍然是普通标签，`tabId`/`documentKey`/草稿规则完全沿用 ADR-0005。

### 3. 枚举与 FFI 分工

**权属**：Kotlin 持有 DFS 状态机与全部 SAF 调用；Rust 是无状态的“分类器 + 排序器 + 搜索器”。**不引入 Rust→Kotlin 回调**（理由见下）。

Kotlin 侧（`platform/workspace`）：

- 列举一个目录：`DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)` + `resolver.query(uri, PROJECTION, null, null, null)`，投影为 `DOCUMENT_ID, DISPLAY_NAME, MIME_TYPE, SIZE, LAST_MODIFIED`；游标读完立即 `close()`（`use {}`）。
- 目录判定用 `MIME_TYPE == DocumentsContract.Document.MIME_TYPE_DIR`；缺失列一律按 `null` 处理（provider 不保证支持全部列，`getColumnIndex` 可能返回 -1）。
- 条目数上限：单个目录最多 20 000 条，超出时保留前 20 000 条并置 `truncated`（`DocumentsProvider` 不支持分页，只能一次读完）。
- 错误映射为 `TreeError`（`NotFound`/`PermissionDenied`/`UnsupportedProvider`/`Io`），**单个目录失败只影响该子树**，不终止整棵树。
- 取消：协程取消即可。每次 `query` 不可中断，但粒度是一个目录，可接受。

Rust 侧（新 crate `core/crates/rcode-workspace`，只经 `rcode-ffi` 暴露）：

- `WorkspaceClassifier` 持有“忽略作用域栈”：`push_scope(rel_dir, ignore_files) -> ()`、`pop_scope()`、`classify(entries) -> Vec<ClassifiedEntry>`。作用域叠加规则与 ripgrep 一致（子目录规则优先、否定规则、目录规则只对子树生效）。
- 排序：目录在前，然后按名称**大小写不敏感**比较（Unicode 简单小写），同键用原始字节序兜底；结果完全确定，不受系统 locale 影响。这与系统文件管理器可能不同，属于已接受的差异。
- 分页：`classify` 一次返回**整目录**的分类结果（≤ 20 000 条）；UI 用 `LazyColumn` 虚拟滚动，不做“列举分页”（`DocumentsProvider` 也不支持分页）。
- 上限由 Kotlin 执行：单目录 20 000 条（截断并标记）、单棵树枚举条目 200 000、深度 32；Rust 侧另限忽略文件 512 KiB、单个名称 4 KiB（防御性）。

**为什么不是 Rust 驱动遍历 + Kotlin 回调**：在 UniFFI 下让 Rust 在 worker 线程同步回调 Kotlin 做 binder 查询，会引入重入（Rust 持锁 → Kotlin → 再进 Rust）、错误跨三层传播、以及 rayon worker 线程上 JNI 附着的线程安全问题；而瓶颈本来就是 binder 往返，Rust 并行没有收益（§5）。Kotlin 驱动 + Rust 分类保持了 M1 的单向调用形状：**只有 Kotlin→Rust 的同步调用**，每次调用都是 O(一页) 的有界工作。

**FFI 形状（草图，T-0042 可微调）**：

```rust
// rcode-ffi
enum TreeEntryKind { File, Directory }

dictionary TreeEntry {
    name: string,
    document_id: string,   // provider 的 document id，仅用于拼子目录 URI
    kind: TreeEntryKind,
    size_bytes: u64?,      // null = provider 未提供
    last_modified_millis: i64?,
}

dictionary IgnoreSource { name: string, contents: sequence<u8> }  // .gitignore/.ignore/exclude 的原始字节

dictionary ClassifiedEntry { entry: TreeEntry, ignored: bool, relative_path: string }

interface WorkspaceClassifier {
    constructor();
    // 进入一个目录（相对路径 + 该目录下的忽略文件）；根目录先 push 一次
    void push_scope(string relative_dir, sequence<IgnoreSource> ignore_files);
    void pop_scope();
    sequence<ClassifiedEntry> classify(sequence<TreeEntry> entries);
}
```

调用预算：每列一个目录 1 次 `push_scope` + 1 次 `classify` + 1 次 `pop_scope`，即每目录 3 次 FFI 调用；单次调用的工作量以该目录的条目数为界（≤ 20 000 条）。这远低于逐条目调用的成本，也低于 binder 的边际成本。

### 4. `.gitignore` 语义的落点

- 匹配**完全在 Rust**（`rcode-workspace` 用 `ignore::gitignore::GitignoreBuilder`，不启用需要文件系统的 `WalkBuilder`）。Kotlin 负责把每个目录里的 `.gitignore`、`.ignore` 以及仓库根的 `.git/info/exclude` 以**原始字节**读出来，交给 `push_scope`。忽略文件读不到（权限/不存在/超 512 KiB）按“不存在”处理，只记日志，不影响浏览。
- 生效来源（Q22 的子集）：嵌套 `.gitignore`、`.ignore`、工作区内仓库的 `.git/info/exclude`。
- **Q22 的“全局 gitignore”在 Android 上不可得**：`core.excludesFile` / `$XDG_CONFIG_HOME/git/ignore` / `$HOME/.config/git/ignore` 位于应用沙箱与授权树之外，SAF 无法读取，`ignore` crate 读取全局配置同样要访问这些路径。M2 明示不支持，作为已知限制记录在 §10，需人类确认（backlog Q33）。
- 语义偏差（记录并测试）：
  - 不特殊处理嵌套 git 仓库边界（`ignore::Walk` 内部对 `has_git` 有额外处理）；M2 把子模块当普通目录，外层规则继续生效。
  - 不做 `core.ignoreCase` 判定：一律大小写敏感匹配（与 AOSP 外部存储的 ext4/f2fs 行为一致）。
  - 不处理 `.git` 目录的“自动忽略”：`.git` 目录按普通目录返回（是否显示由“显示隐藏文件”开关决定），但遍历**不进入** `.git`（避免把对象库当文本搜索），只读取 `.git/info/exclude`。
- 忽略项**仍然返回给 UI**（`ignored = true`），由 T-0043 以灰色显示并提供“隐藏被忽略项”开关（Q22）；全局搜索默认跳过忽略项，开关打开时同样灰显结果分组标题。
- 测试：`rcode-workspace` 用真实临时目录构造树，把 `WorkspaceClassifier` 的判定与 `ignore::Walk`（作为 oracle）逐条对拍；另有一组从 `git check-ignore` 导出的 fixture。这保证即使生产路径不用 `Walk`，语义仍与 ripgrep 对齐。

### 5. 全局搜索（T-0046）的形状与约束

- 搜索分两层：**Kotlin 驱动 I/O 与并发**，**Rust 做行内匹配**。
  - Kotlin 用 DFS（与文件树共用同一套分类器）遍历，`SIZE` 已知且 > 5 MB 或 `ignored` 且未开“搜索被忽略项”时直接跳过（Q25），不读字节；
  - 按批（默认 64 个文件或 8 MiB 总量，先到者为准）读出字节，调用一次 Rust `search_batch(query, files, limits)`，返回每文件的命中行与截断标记；
  - 结果通过 `Flow` 流式回传给 UI（按文件分组），命中达到 1 000 条时停止遍历并置 `truncated`。
- 并发：Kotlin 侧用 `limitedParallelism(4)` 并行读目录/读文件；`rayon` **M2 不引入**——瓶颈是 binder 往返与 provider 串行度，Rust 侧单批匹配（≤ 8 MiB）通常在数十毫秒内完成。
- 取消：两层都是协作式。Kotlin 协程取消后不再发新批次；单批 ≤ 8 MiB，最坏等待在百毫秒级，满足 T-0046 的“取消后 200 ms 内退出”。
- Rust 侧仍使用已批准的 `grep-searcher`/`grep-regex`：在 `&[u8]` 上做二进制检测、行切分、正则匹配、`truncated` 与“每文件 50 条”上限；`rcode-search` 不接触 URI、不接触文件系统。
- 与 `roadmap.md` 措辞的差距：M2 的“全局搜索（Rust…）”中，**遍历**由 Kotlin 完成而不是 Rust。这是约束 1（SAF I/O 归属 Kotlin）的必然结果，需要在 `architecture.md` 写明；若将来出现方案 B/C 的路径模式，遍历可以整体移进 Rust，而 `search_batch` 的接口不变。

### 6. 工作区内文件的打开、保存与文件操作

- 文档 URI 由 `DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)` 生成，存入 `DocumentKey`。它是稳定字符串（同一棵树同一 document id 总得到同一 URI），可以直接进草稿与 `SessionSnapshot`。
- `DocumentIo` 增加“授权来源”的概念（名称可调，例如 `DocumentIo.open(key, grant: GrantSource)`，`GrantSource = SingleFile | Tree(treeUri)`）：
  - `Tree` 下**不**取持久授权、**不**释放授权，`canWrite` 取自树的写授权；
  - `SingleFile` 保持 M1 行为（`ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`）。
  - `SavableDocument` 仍只依赖 `ContentResolver` + URI，`AtomicDocumentSaver` 不需要改动。
- 保存语义：树内文档就地保存走 M1 的原子保存事务；若树授权已失效或只读，保存（含 `Ctrl+S`）降级为“另存为”（`ACTION_CREATE_DOCUMENT`）并给出一次可见提示，不静默失败，也不丢草稿。
- 新建/重命名/删除/移动（T-0063）用 `DocumentsContract.createDocument` / `renameDocument` / `deleteDocument` / `moveDocument`。provider 能力不同：AOSP 外部存储 provider 支持前三者，`moveDocument` 往往抛 `UnsupportedOperationException`，`renameDocument` 也可能被拒绝；所有调用都要 `catch` 这些异常并降级（例如“新建副本 + 删除原文件 + 提示”），不能把异常漏到 UI。删除前必须走确认对话框；删除的是仍打开的文档时，先关闭标签（遵循 ADR-0005 §2 的脏标签三选），再删文件。
- 外部变化检测（T-0051）按 URI 查询 `OpenableColumns.SIZE` 与 `DocumentsContract.Document.COLUMN_LAST_MODIFIED`（树内文档同样不取/不释放逐文档授权，并按 `GrantSource` 校验读权限），不额外读取全文；provider 不给该列时回退到“前 4 KiB 哈希”。单文件标签没有目录列举结果可复用，按 URI 查询也避免标签与文件树缓存耦合；该实现口径已经审查确认。
- 文件树不跟随符号链接（SAF 不暴露符号链接语义，指向树外的链接可能表现为普通文件的 `NotFound`）。

### 7. 性能预期与 M2-A1 的判定规则

已知成本模型（T-0042/T-0046 必须用实测替换这些估计）：

| 操作 | 估计成本 | 备注 |
|---|---|---|
| 单个目录列举（≤ 100 条） | 0.3–3 ms binder | 与目录条目数弱相关 |
| 10 万文件、约 2 000 目录的全量列举 | 1–6 s（串行）/ 0.5–3 s（4 并发） | 构成见 Q31；provider 越“远”（云盘、SMB）越慢 |
| 单个文件读字节（≤ 5 MB） | 1–10 ms | 二进制与超大文件在列举阶段就跳过，不读 |
| Rust 单批匹配（8 MiB） | 10–50 ms | `grep-regex` 行扫描 |

- **M2-A1 的测量口径**（T-0046 交付时执行）：在 Q31 的 10 万文件语料上、Q31 的参考机型上，用“命中位于 BFS 序前 10% 的查询”测**首条结果时间**，同时记录“全量扫描完成时间”和“0 命中查询的首条结果时间”（等于全量）。三者都要写进任务单的交接记录。
- **判定规则**：首条结果 < 1 s 则 M2-A1 达成；不达成时，**不得**通过放宽判定、改语料、改机型来“达成”，而是把实测值写进 `goals.md` §5 的校准栏，并在任务单里给出两个选项供人类选择：(a) 接受 SAF 下的实测值并修改 M2-A1 的判据（属于修改里程碑验收，需人类审批）；(b) 立项评估方案 C（全盘模式）或方案 D（索引），各自需要新 ADR。
- UI 线程零 SAF 调用：`ContentResolver.query`/`openInputStream` 只允许出现在注入的 IO 调度器上；T-0043 的展开/滚动不得等待列举完成（先显示占位行）。
- 内存：已展开目录的条目缓存上限 50 000 条（LRU，条目按需丢弃）；搜索批次 ≤ 8 MiB；这两项保证 10 万文件浏览不把进程内存推到 A3 之外。

### 8. 失败与降级

| 情况 | 行为 |
|---|---|
| 启动时树授权已被系统回收 | 工作区标记“不可用（需重新授权）”，文件树显示重选入口；已打开的标签保留，保存降级为另存为；草稿照常恢复。 |
| 根目录 `NotFound`（目录被删除/移动/云盘离线） | 同上，但文案区分“目录不存在”；不崩溃、不清空标签。 |
| 单个子目录 `PermissionDenied`/`Io` | 该节点显示错误行并可重试，其余目录继续；不弹全屏错误。 |
| provider 不返回 `MIME_TYPE` | 该条目按文件处理；点击失败时提示“提供方不支持目录列举”（`UnsupportedProvider`）。 |
| 目录条目数 > 20 000 | 截断并在该节点显示“仅显示前 20000 项”；不阻塞。 |
| 枚举总量 > 200 000 | 停止遍历，置 `truncated` 并提示；文件树仍可用（已枚举部分）。 |
| 树是只读授权 | 工作区只读：新建/重命名/删除/移动禁用并说明原因；打开与搜索正常。 |
| 忽略文件损坏/超大 | 视为不存在，只记日志。 |
| 方案 A 达不到 A1 | 按 §7 的判定规则处理，不擅自改里程碑。 |

## 已确认的新增点

以下不是 Q19–Q22 已经回答的内容，而是本 ADR 为落地必须补的决定；批准时请逐条确认或修改：

- [x] M2 **只**用 SAF 目录树，不声明 `MANAGE_EXTERNAL_STORAGE`（也就没有“全盘路径”模式）；方案 C 留待新 ADR。
- [x] DFS 状态机在 Kotlin，Rust 只做忽略匹配/排序/搜索；UniFFI 保持“只有 Kotlin→Rust 调用”，不引入 Rust→Kotlin 回调。
- [x] `ignore` crate 只使用 `gitignore` 匹配模块（逐目录 `push/pop` 作用域栈），不使用 `WalkBuilder`；用 `ignore::Walk` 作为测试 oracle 对拍。
- [x] Q22 的“全局 gitignore”在 Android + SAF 下不可得，M2 不支持；`.git` 目录不遍历，只读 `.git/info/exclude`。
- [x] 树内文档继承前缀授权：不逐个 `takePersistableUriPermission`，也不逐个 `releasePersistableUriPermission`；`DocumentIo` 增加授权来源参数。
- [x] 只支持一个当前工作区；切换时不立即释放旧树授权，由打开的标签引用计数决定释放时机（保留上限 4 条树授权）。
- [x] 列表上限：单目录 20 000 条、总条目 200 000、深度 32、忽略文件 512 KiB；排序为“目录优先 + 大小写不敏感名称 + 字节序兜底”。
- [x] 搜索为“Kotlin 分批读 + Rust 分批搜”，批大小 64 文件 / 8 MiB；`rayon` M2 不引入；取消粒度为批次。
- [x] `androidx.documentfile` 不引入，直接用 `DocumentsContract`。
- [x] M2-A1 按 §7 的口径实测，不达标时只校准指标或另立 ADR，不改判据。

## 后果

- **正面**：
  - 不新增任何存储权限，上架与隐私申报保持简单，用户授权范围是“他选中的那棵树”。
  - 与 M1 的 `DocumentIo`/`SavableDocument`/`AtomicDocumentSaver`/草稿/外部变化检测共用同一套 URI 语义，M2 只增加“列举目录”这一种新 I/O。
  - `.gitignore` 语义仍由 Rust 的 `ignore` 实现并有 `ignore::Walk` 对拍测试，Q22 的“与 ripgrep 一致”有可验证的判据。
  - 惰性列举让打开工作区与首屏渲染与目录规模无关；10 万文件只在用户展开时付成本。
  - FFI 形状简单（同步、单向、有界），不引入回调重入、跨线程 JNI 附着与新的死锁路径。
- **负面 / 风险**：
  - 10 万文件的冷扫描受 binder 限制，M2-A1 有实际不达成的可能；这是 Q21 已接受的代价，但必须在任务单里留下实测数字。
  - Rust 侧的忽略作用域栈是自己维护的，与 ripgrep 的差异（嵌套仓库边界、`core.ignoreCase`、全局 gitignore）需要持续用测试守住。
  - Q22 明确要求“全局 gitignore”，本 ADR 判定其在 Android 上不可得，属于对已答问题的偏差，需要人类确认（backlog Q33）。
  - 遍历与搜索分散在 Kotlin（I/O）与 Rust（匹配）两侧，阅读代码时需要在两个文件之间跳；`architecture.md` 必须写清边界，否则后续容易把 `WalkBuilder` 或 `File` 误用到 SAF 路径上。
  - provider 能力参差（不返回 `SIZE`/`MIME_TYPE`、超大目录、云盘延迟），无法像本地文件系统那样给出统一的时间承诺。
  - API 30+ 不能选择存储根/`Download` 根作为工作区，用户必须选子目录；文档与帮助文案要说明。
  - 没有文件监听，文件树只能“手动刷新 + 回前台刷新 + 打开文件时校验”，与桌面 IDE 的体验有差距。
- **需要跟进的任务 / 文档**：
  - **T-0041**：`ACTION_OPEN_DOCUMENT_TREE` 选择器、`TreePermissions`（前缀授权、只读降级、引用计数）、`WorkspaceState` 持久化（经 T-0048）、与“打开单个文件”的共存、切换工作区的引用计数释放。
  - **T-0042**：新建 `core/crates/rcode-workspace`（`WorkspaceClassifier`、排序、上限）、`rcode-ffi` 的 `WorkspaceClassifier` 接口与 UniFFI 生成、`ignore` 依赖按 §6 审批、`ignore::Walk` 对拍测试与 `git check-ignore` fixture、Criterion 基准（10 万条分类）。
  - **T-0043**：文件树 UI（惰性展开、页缓存、错误行、只读徽标、忽略项灰显与开关、截断提示），使用 `icons/` 中已有的 `File`/`FileFilled`/`Folder`/`FolderFilled`。
  - **T-0046**：`rcode-search` 的 `search_batch`（缓冲匹配、二进制检测、上限、`truncated`）、Kotlin 驱动的批次遍历与并发、M2-A1 实测与交接记录；把 `rayon` 从该任务的必选依赖中移除（若 profiling 证明 Rust 侧是瓶颈再单独审批）。
  - **T-0051**：外部变化检测按 URI 查询 `SIZE`/`LAST_MODIFIED` 并回退到前 4 KiB 哈希，不回退到全量重读；树内文档沿用前缀授权，不取/释放逐文档授权。
  - **T-0063**：`DocumentsContract` 的新建/重命名/删除/移动，删除仍打开的文件时先走 ADR-0005 §2 的关闭流程。
  - 更新 `architecture.md` §2（文件遍历的 Kotlin/Rust 分工）、§3.6（工作区状态、树授权引用计数）、§4（新增 `rcode-workspace` crate）、§5（`ignore` 只用于匹配、明确不用 `WalkBuilder`；`rayon` M2 不引入）。
  - 更新 `roadmap.md` §M2 的 M2-A1 判定说明（若批准 §7 的测量口径）；`goals.md` §5 的校准栏在实测后填入。
  - backlog：Q22 的“全局 gitignore”偏差记为 Q33，等待人类确认。
  - `CHANGELOG.md` 在 T-0041/T-0043 落地时记录用户可见变化（打开文件夹、文件树、忽略项灰显）。
