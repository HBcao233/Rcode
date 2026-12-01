# 任务：草稿自动保存

- **ID**：T-0022
- **里程碑**：M1（G4；A8/A9 的前半段，恢复流程见 T-0023）
- **类型**：feat
- **状态**：待确认（等待人类对 Q-T22-1…5 的选择；默认按“推荐”实现）
- **负责人**：未领取
- **分支**：实现分支建议 `feat/m1-t22-draft-autosave`（本任务单由 `docs/m1-t22-draft-autosave` 起草）
- **涉及模块**：platform（新建 `app/src/main/kotlin/com/hbcao/rcode/platform/draft/`）、state（`MainViewModel` 触发与生命周期）、app（`MainActivity.onStop`）、`app/src/test`、`CHANGELOG.md`、`architecture.md` §3.6
- **相关 skill**：kotlin-compose-ui（只用到 ViewModel/生命周期，不写 UI）、testing-qa；若记录 10 MB 写入开销再看 perf-benchmark

## 背景

`goals.md` G4 要求“编辑内容不因崩溃、切后台、被系统杀进程而丢失”。M1 现有的保存链路（T-0010/T-0013）只在用户主动保存时写原文件；`architecture.md` §3.6 承诺“草稿：每 N 秒或每次编辑停顿后写入应用私有目录，格式为‘原文件路径 + 版本 + 内容’”，但尚未实现。

现状（开工前）：

- `MainViewModel` 已经跟踪 `dirty`（`session.version() != lastSavedVersion`）与 `currentKey` / `currentDocument`；`EditorView` 在每次版本变化后通过 `onVersionChanged` 回调 `MainViewModel.onDocumentVersionChanged(version)`（`EditorView.loadViewport`，每次刷新视口最多一次）。
- `EditorSession::encode(format)`（T-0010）能在 Rust 内把缓冲区按原文档的 BOM/换行编码成字节并返回对应 `version`；`format()` 由 T-0011 提供。Kotlin 不需要、也不允许缓存全文（`architecture.md` §3.1）。
- `AtomicDocumentSaver`（T-0010）只处理“覆盖原文件”的失败原子性，并明确把进程被杀时的内容保留交给本任务与 T-0023。
- `MainActivity` 目前没有 `onStop` 钩子；`filesDir` 只在 `CrashLog` 里使用，尚无草稿目录。
- `backlog.md` Q5 已确认草稿策略：**应用私有目录；保存成功或用户放弃后删除；单文件一份，保留 7 天**。

本任务只做“写入草稿”，不做恢复 UI/提示（T-0023 依赖本任务的 `DraftStore` 公共接口）。

目标相关：G4；`roadmap.md` A9（草稿写入中途失败不破坏上一份有效草稿，单元测试）。

## 范围

### 包含

#### A. 草稿存储（`platform/draft`）

- `DraftKey`：`@JvmInline value class`，值为文档标识字符串。已打开文件用持久化的 SAF URI 字符串（`currentKey.uri`）；启动时的 `untitled.txt` 用固定哨兵 `"untitled"`（无 URI）。
- `DraftRecord`（普通 `class`）：`key`、`path`（可为空）、`displayName`、`documentVersion: Long`、`savedAtMillis: Long`、`format: DocumentFormat`、`payload: ByteArray`。`payload` 就是 `EditorSession::encode(format)` 的输出，恢复时可直接 `session.open(payload)`，BOM/CRLF 与保存一致。
- `DraftStore` 接口（全部 `suspend`，调用方负责切到 IO 线程）：
  - `write(record: DraftRecord): DraftWriteResult`
  - `read(key: DraftKey): DraftRecord?`（文件缺失/损坏/校验失败返回 `null`，不抛异常，记录日志）
  - `list(): List<DraftMetadata>`（不含 payload，供 T-0023 启动时列举）
  - `delete(key: DraftKey)`
  - `deleteExpired(nowMillis: Long)`
- `FileDraftStore(directory: File, clock: () -> Long = System::currentTimeMillis)`：不依赖 Android API，JVM 可测。
  - 目录：`context.filesDir/drafts/`（`MainActivity` 注入；测试传临时目录）。首次写入时懒创建。
  - 文件名：`<sha256(key 的 UTF-8 字节)>.rcdraft`，避免 URI/中文路径进文件名；key 本身存在文件头里。
  - 临时文件：同目录 `<同名>.tmp`（必须在同一文件系统，保证 rename 语义）。
  - 文件格式（手写 `DataOutputStream`/`DataInputStream`，不引入序列化依赖）：
    ```
    magic         8 bytes  "RCDRAFT1"
    formatVersion u16      = 1
    bom           u8       0/1
    lineEnding    u8       0=LF, 1=CRLF
    documentVersion u64
    savedAtMillis u64
    keyLen u32 + key UTF-8
    pathLen u32 + path UTF-8          (可为 0)
    nameLen u32 + displayName UTF-8   (可为 0)
    payloadLen u32 + payload bytes
    crc32 u32              （对 payload 计算）
    ```
    读取时校验 magic / `formatVersion` / 各长度上限（key ≤ 8 KiB、path ≤ 32 KiB、name ≤ 4 KiB、payload ≤ 32 MiB）与 CRC32；不满足即视为损坏。
  - 写入协议（A9 的关键）：写入 `.tmp` → `flush` → 尽力 `FileDescriptor.sync()` → 关闭 → `renameTo(target)`。`renameTo` 返回 `false`、或任一步抛 `IOException`，都删除 `.tmp` 并返回失败，**目标草稿文件保持上一份内容不变**。成功后才替换目标文件，不在写入前删除旧草稿。
  - 串行化：同一 `FileDraftStore` 用一个 `Mutex` 保护写/删；`write` 内部丢弃过期请求（`record.documentVersion <= 已写入版本` 时直接返回 `Skipped`），避免排队写入旧版本。
  - 失败返回结构化 `DraftWriteResult`（`Written` / `Skipped` / `Failure(cause)`），不向调用方抛 `IOException`；`CancellationException` 继续传播。
  - `deleteExpired(now)`：删除 `mtime < now - 7 天` 的 `.rcdraft`；删除 `mtime < now - 1 小时` 的遗留 `.tmp`；单个失败只记录，不中断其余删除。
- KDoc 写明：rename 只保证“进程被杀/写入失败不破坏上一份草稿”，不承诺掉电（power loss）后的目录项持久性；磁盘级崩溃恢复仍属 M2 评估范围（与 Q-T10-1 的边界一致）。

#### B. 自动保存触发（`state` / 生命周期）

- `DraftAutosaveController`（放在 `state/`，只依赖 `DraftStore`、`EditorSessionApi` 与协程，JVM 可测）：
  - `onVersionChanged(version: Long, key: DraftKey?, format, path, displayName)`：在 `DRAFT_DEBOUNCE_MS` 内合并连续编辑；**连续输入时**每 `DRAFT_MAX_INTERVAL_MS` 至少落盘一次；版本未变或 `key == null` 时不写。
  - `flushNow()`：立即快照并写入（用于 `ON_STOP`、保存前置检查等），可取消等待中的 debounce。
  - `onDiscarded(key)` / `onSaved(key)`：取消挂起任务并删除草稿；不再写该 key。
  - `snapshot`：先在 `workDispatcher` 调 `editorSession.encode(editorSession.format())`（10 MB 编码不在 UI 线程），再到 `ioDispatcher` 写文件；整个写入在 `NonCancellable` 中完成，避免取消留下半个 `.tmp`。
  - 同一时刻最多一个写入任务；新版本到来时只记“待写版本”，由正在执行的任务结束后补写最新版本。
  - 写入失败：logcat（标签 `rcode-draft`）记录一次，保留上一份草稿，下一次停顿重试；**不弹 UI、不改变 `dirty`、不阻塞编辑**。本任务不新增用户可见状态。
- `MainViewModel` 接线：
  - `onDocumentVersionChanged(version)` 里同时更新 `dirty` 与 `draftAutosave.onVersionChanged(...)`；`key` 用 `currentKey?.uri ?: UNTITLED_KEY`。
  - `dirty == false`（打开完成、保存成功）时不安排写入；保存成功与“放弃并打开另一个文件”确认后删除对应草稿（见 Q-T22-5）。
  - `onSaved` 若保存期间仍有编辑（`stillDirty`），保存成功后重新安排一次草稿写入（版本漂移场景，Q-T13-5）。
  - 打开流程 `runOpen` 在“确认放弃编辑”分支里删除**旧文档**的草稿；`open` 成功后不删除新文档的草稿（等用户编辑后覆盖，或 T-0023 恢复后处理）。
  - 打开/保存进行中暂停自动保存，避免与 10 MB 保存事务叠加 I/O。
- `MainActivity`：`onStop` 调 `viewModel.flushDraftNow()`；不在 `onCreate` 主线程做 I/O，`deleteExpired` 在 `viewModelScope` 的 IO 上异步执行（失败只记录日志）。
- 常量集中在一处（建议 `DraftAutosaveController` 的 `companion object`）：`DRAFT_DEBOUNCE_MS = 1_500`、`DRAFT_MAX_INTERVAL_MS = 15_000`、`DRAFT_RETENTION_MS = 7 天`。

#### C. 测试

- JVM `app/src/test/kotlin/com/hbcao/rcode/platform/draft/FileDraftStoreTest.kt`（真实临时目录）：
  1. 写入后 `read` 往返：key/path/name/version/format/payload 完全一致（含 CJK、emoji、空 payload、CRLF+BOM）。
  2. **A9**：先写一份有效草稿；注入第二次写入中途失败（`directory` 只读、或用可注入的 `OutputStream` 工厂让 `write` 在 payload 中途抛 `IOException`）。断言返回 `Failure`，旧草稿仍可 `read`，内容与第一份逐字节相同，且目录中没有残留 `.tmp`（或残留被 `deleteExpired` 清理）。
  3. `renameTo` 失败（目标被替换为目录/注入 rename 失败）：旧草稿不变，返回 `Failure`。
  4. 损坏文件：截断、CRC 错、magic 错、`formatVersion` 不支持、长度超上限 → `read` 返回 `null`，不抛异常。
  5. `delete` 后 `read` 返回 `null`；删除不存在的 key 不报错。
  6. `documentVersion` 不递增的重复写入被 `Skipped`，文件不被重写（比较 mtime 或内容）。
  7. 两个不同 key（文件 URI vs `untitled`）互不覆盖；同名不同 URI 的显示名不冲突。
  8. 并发 `write` 串行执行，最终文件是其中一个完整 payload，不出现交错内容。
  9. `deleteExpired`：8 天前删除、6 天前保留、1 小时前的 `.tmp` 删除；单个文件删除失败不影响其它。
- JVM `app/src/test/kotlin/com/hbcao/rcode/state/DraftAutosaveControllerTest.kt`（`kotlinx-coroutines-test`）：
  - 连续多次 `onVersionChanged` 在 debounce 窗口内只写一次，写入的是最新版本。
  - 连续输入超过 `DRAFT_MAX_INTERVAL_MS` 会强制落盘。
  - `flushNow()` 立即写；`onSaved` / `onDiscarded` 取消挂起任务并删除草稿，之后不再写。
  - `encode` 抛异常 / 写入返回 `Failure`：记录日志、不崩溃、`dirty` 不变。
  - 版本未变、key 为 null 时不写。
- JVM `MainViewModelTest` 增补：编辑后推进虚拟时间 → 草稿文件存在；保存成功 → 草稿被删除；保存期间仍有编辑 → 保存后再次写草稿；确认放弃并打开新文件 → 旧草稿删除（用假 `DraftStore` 记录调用）。
- 仪器/真机：本任务不新增 UI，A8 的完整手动用例由 T-0023 验收；`FileDraftStore` 的真实 `filesDir` + `fd.sync` + `renameTo` 路径在有设备时跑一次 `FileDraftStoreInstrumentedTest`（无设备则记录原因，同 T-0010 的 V9 条款）。
- 10 MB 文档：记录一次“编辑停顿 → 编码 + 写草稿”耗时与峰值（不设硬门槛，供 T-0025 参考）；若单次写入超过 200 ms，需在交接记录中给出建议（提高 debounce 或对大文件降低频率），不擅自改 A9 语义。

#### D. 文档

- `architecture.md` §3.6：把草稿条目细化为本任务的目录、文件格式、触发间隔、保留期与失败原子性边界。
- `CHANGELOG.md`：Added 草稿自动保存（私有目录、临时文件 + rename、7 天保留、保存/放弃后删除）。
- `glossary.md`：若尚无“草稿（draft）”条目则补充（含 `DraftKey`、`DraftRecord`）。
- 本任务单的“交接记录”与 `tasks/backlog.md` 状态。

### 不包含

- 恢复提示、恢复后的“保存/丢弃”UI、跨启动列举草稿并提示（T-0023）。
- 草稿加密、KeyStore、`android:allowBackup` / `fullBackupContent` 调整（涉及 Manifest，需单独审批）。
- 多版本草稿、多文档标签页、按时间回滚历史；Q5 已定“单文件一份”。
- 对 `untitled.txt` 的首次保存目标选择（T-0013 已有 `SaveAsReason`）。
- Rust 侧草稿逻辑：草稿是 Kotlin 的私有文件 I/O，Rust 只提供 `encode`/`format`，不新增 FFI。
- 设置项（间隔、开关）持久化：M2 设置页，本任务常量写死。
- 磁盘 journal、掉电一致性、启动时修复半写草稿（M2）。
- 修改 `AtomicDocumentSaver` 的保存协议、外部文件冲突检测（M2）。
- 覆盖率门禁（T-0026）；不新增依赖（无 JSON/序列化库），因此不需要 `conventions.md` §6 审批。
- 新增 ADR：分层未变（Kotlin 私有文件持久化，Rust 负责文本/编码），属实现细节；若审查认为草稿文件格式属于架构级契约，再补 ADR。

## 验收标准

- [ ] **V1（A9）** 模拟草稿写入中途失败：返回结构化失败，上一份有效草稿仍可读取且内容逐字节不变；目录无残留 `.tmp`（或被过期清理），日志有记录。
- [ ] **V2** 草稿写入采用“同目录临时文件 + `renameTo`”，成功前不删除旧草稿；写入含 `flush` 与尽力 `fd.sync()`；不新增外部依赖。
- [ ] **V3** `DraftRecord` 往返一致：key、path、displayName、`documentVersion`、`format`（BOM/换行）、payload 全部保留；`read` 对损坏/截断/CRC 错文件返回 `null` 且不抛异常。
- [ ] **V4** 触发策略：编辑停顿 `DRAFT_DEBOUNCE_MS` 后写入；连续输入每 `DRAFT_MAX_INTERVAL_MS` 至少一次；`ON_STOP` 立即 flush；版本未变不写。JVM 用虚拟时间断言调用次数与内容。
- [ ] **V5** 保存成功、确认放弃并打开其它文件后删除对应草稿；保存期间仍有编辑时保存成功后重新写草稿；打开/保存进行中不并发写草稿。
- [ ] **V6** `untitled.txt` 与已打开文件使用不同 `DraftKey`，互不覆盖；不同文档切换后草稿不串。
- [ ] **V7** 所有编码与文件 I/O 都不在 UI 线程（`workDispatcher` 编码、`ioDispatcher` 写盘）；`onDraw` / 输入路径无新增 I/O。
- [ ] **V8** 启动时异步清理 7 天前草稿与 1 小时前临时文件；清理失败只记录日志，不影响启动。
- [ ] **V9** 10 MB 文档的草稿写入耗时与峰值已记录到交接记录；未阻塞输入，未在 `onDraw` 中触发。
- [ ] **V10** DoD（`conventions.md` §7）本机可完成部分满足：`ktlintCheck`、`lintDebug`、`testDebugUnitTest`、`assembleDebug` 通过；`CHANGELOG.md`、`architecture.md` §3.6、任务单与 backlog 已更新。本任务不涉及 UI，不需要截图。
- [ ] **V11** 未新增依赖、未改 Manifest/签名/包名、未新增 ADR；`git diff` 只包含本任务列出的文件。

## 测试方案

```bash
./gradlew :app:ktlintCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
# 有设备时：
./gradlew :app:connectedDebugAndroidTest --tests '*FileDraftStoreInstrumentedTest*'
```

- JVM：`FileDraftStoreTest`（往返、A9 注入失败、rename 失败、损坏、删除、版本跳过、多 key、并发、过期清理）。
- JVM：`DraftAutosaveControllerTest`（debounce、最大间隔、flushNow、保存/放弃、失败降级）。
- JVM：`MainViewModelTest` 增补草稿接线用例。
- 仪器：真实 `filesDir` 下的写/读/rename（无设备记录原因）。
- 手动：本任务无用户可见变化；A8 的杀进程恢复用例属于 T-0023。
- 基准：只记录 10 MB 单次草稿写入耗时与峰值，不跑 Macrobenchmark。
- 禁止用 `@Ignore` 跳过失败用例；未运行的测试必须在交接记录中注明。

## 待确认/已确认

- [x] **Q5 草稿策略**（`backlog.md` 已确认）：应用私有目录；保存成功或用户放弃后删除；单文件一份；保留 7 天。本任务按此实现。
- [ ] **Q-T22-1 触发节奏**
  - 推荐：编辑停顿 1 500 ms 写入；连续输入时最多 15 s 落盘一次；`Activity.onStop` 立即 flush。
  - 备选：固定 10 s 定时写入（实现更简单，但杀进程前的输入窗口更大）。
- [ ] **Q-T22-2 草稿内容形态**
  - 推荐：存 `EditorSession::encode(format())` 的输出字节，并记录 `DocumentFormat` 与 `version`；恢复时可直接 `open(payload)`，保留 BOM/CRLF。
  - 备选：只存规范化 UTF-8 文本，恢复时按原格式重新编码（多一次转换，`DocumentFormat` 仍需记录）。
- [ ] **Q-T22-3 `untitled.txt` 是否自动保存**
  - 推荐：保存，`DraftKey = "untitled"`；这样启动即编辑的文档也能被 G4 覆盖。
  - 备选：只对已打开文件保存草稿（A8 的手动用例主要针对已打开文件）。
- [ ] **Q-T22-4 10 MB 文档的写入频率**
  - 推荐：与普通文档相同（停顿 15 s），由 `encode` + 写盘实测决定是否调大；失败不阻塞编辑。
  - 备选：超过 10 MiB 时只在 `ON_STOP` 与每 60 s 写一次，降低 I/O 与耗电。
- [ ] **Q-T22-5 “用户放弃”的删除时机**
  - 推荐：`onSaved` 成功后删除；`runOpen` 的“放弃未保存编辑”确认为真时删除**旧文档**草稿；应用正常退出不删除（进程被杀时草稿必须保留）。T-0023 的“丢弃恢复内容”也走 `DraftStore.delete`。
  - 备选：仅保存成功后删除，打开新文件时保留旧草稿，交给 T-0023 决定（会让 7 天内旧草稿一直存在，但恢复提示更完整）。

## 计划

1. **草稿存储先行**：写 `FileDraftStoreTest` 的失败用例（往返、A9、损坏、清理、并发），确认无实现时失败；实现 `DraftKey` / `DraftRecord` / `DraftStore` / `FileDraftStore`。
2. **触发控制器**：写 `DraftAutosaveControllerTest` 的虚拟时间用例；实现 debounce、最大间隔、`flushNow`、`onSaved`/`onDiscarded`。
3. **ViewModel 接线**：`MainViewModel` 注入 `DraftStore`（生产用 `FileDraftStore(filesDir/drafts)`，测试用假实现），接 `onDocumentVersionChanged`、`runOpen`、`onSaved`；`MainActivity` 传目录并在 `onStop` flush。
4. **生命周期与清理**：启动时 `deleteExpired`；补日志（`rcode-draft`）与失败降级。
5. **仪器与实测**：有设备时跑真实目录测试；记录 10 MB 写入耗时。
6. **文档收尾**：`architecture.md` §3.6、`CHANGELOG.md`、`glossary.md`、本任务单、backlog；运行 DoD 命令。

## 阻塞

- （无）

## 交接记录

- 日期：2026-12-02
- 分支与提交：`docs/m1-t22-draft-autosave`（仅任务单、backlog、roadmap 记录；无代码）
- 已完成：起草本任务单，明确存储格式、写入协议、触发策略、保留期与 A9 测试方案。
- 未完成：Q-T22-1…5 待人类确认；实现、测试与文档更新均未开始。
- 测试结果：本任务为文档起草，未运行测试。
- 下一步建议：人类确认 Q-T22-1…5 后，把状态改为 Ready 并由实现 agent 按“计划”领取；恢复流程在 `DraftStore` 稳定后交给 T-0023。
