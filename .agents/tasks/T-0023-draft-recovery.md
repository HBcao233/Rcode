# 任务：草稿恢复流程

- **ID**：T-0023
- **里程碑**：M1（G4；A8 的后半段，前半段写入见 T-0022）
- **类型**：feat
- **状态**：Reviewed by HBcao
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`feat/m1-t23-draft-recovery`（任务单起草于 `docs/m1-t23-draft-recovery`）
- **涉及模块**：state（恢复状态与 `MainViewModel` 接线）、ui（顶栏“恢复中”副标题与结果 snackbar、More 菜单丢弃入口）、`app/src/test`、`app/src/androidTest`、`values/strings.xml`、`values-zh-rCN/strings.xml`、`CHANGELOG.md`、`architecture.md` §3.6、`glossary.md`、`roadmap.md` A8
- **相关 skill**：kotlin-compose-ui、testing-qa；真机 A8 用例记录实际命令与结果

## 背景

`goals.md` G4 要求“编辑内容不因崩溃、切后台、被系统杀进程而丢失”。T-0022（已在 `main` 标记 Reviewed）实现了写入侧：

- `platform/draft/DraftStore`：`list(): List<DraftMetadata>`、`read(key): DraftRecord?`、`delete(key)`、`deleteExpired(now)`；
- `FileDraftStore` 把 `EditorSession.encode(format())` 的输出、`DraftKey`、显示名、路径、文档版本、写入时间与 `DocumentFormat` 存进 `filesDir/drafts/<sha256>.rcdraft`，读取时校验 magic/长度/CRC；
- `MainViewModel` 在编辑停顿/`onStop` 时写草稿，保存成功或确认放弃后删除，启动时异步 `deleteExpired`；
- 草稿 payload 可直接交给 `EditorSession.open(bytes)`：BOM、CRLF 与保存结果一致（Q-T22-2）。

现状缺口：进程重启后没有任何地方读取草稿。A8 的验收方式已按人类决定改为：**启动时如果存在草稿，直接以 dirty 状态打开最新一份，不弹恢复对话框；可保存或丢弃；多草稿与文件变化检测留到 M2**。因此 G4 只完成了“写入”一半。

目标相关：G4；`roadmap.md` A8（本任务会更新其判定文案）。

已确认的边界：

- **不弹恢复对话框**：存在草稿就自动恢复最新一份；用户看到的是标题 dirty 标记与一条“已恢复”提示。
- **只恢复最新草稿**：按 `savedAtMillis` 取最大的一条；其它草稿保留在磁盘，多文档/多标签页恢复留到 M2。
- **不检测原文件变化**：`DraftRecord` 没有原文件 mtime/哈希；启动恢复不读取原文件内容。原文件在进程死亡期间被修改的检测留到 M2。
- **单文档会话（M1）**：恢复会替换启动时的空 `untitled`；多标签页在 M2。
- 草稿不加密，`allowBackup` 调整需单独审批（T-0022 已列为不包含）。
- T-0022 的真机仪器测试与返回键验证在交接记录中仍为“未运行”；本任务的 A8 手动用例同样依赖设备，无设备时记录原因。

## 范围

### 包含

#### A. 启动自动恢复（`state`）

- 新增 `state/DraftRecoveryState.kt`：
  - `DraftRecoveryState.Idle`：没有草稿、恢复完成或恢复被放弃。
  - `DraftRecoveryState.Restoring(key: DraftKey)`：正在读 payload / `adopt` / `open`；UI 顶栏副标题显示“恢复草稿…”，不阻塞编辑绘制。
  - 不再有 `Available`（列表/对话框）状态：M1 不弹恢复对话框。
- 新增一次性 `RecoveryOutcome`（风格与 `SaveOutcome`/`OpenError` 一致）：
  - `Restored(displayName: String)`：恢复成功，编辑内容为 dirty；UI 显示 snackbar“已恢复未保存的草稿”，用户点关闭或自动消失即可。
  - `Failed(failure: DraftRecoveryFailure)`：恢复失败；UI 显示失败文案，当前文档保持启动时的 `untitled`。
- 新增 `DraftRecoveryFailure`（用户可见分类，异常只进日志）：
  - `Unreadable`：`read` 返回 `null`（文件消失/CRC 错/格式不支持）。
  - `InvalidPayload`：`EditorSession.open` 失败（正常情况下不应发生，因为 T-0022 存的是 `encode` 输出）。
  - `Internal`：其他未预期异常（IO/adopt 之外），已记录堆栈。
- `MainViewModel`：
  - 复用已注入的 `DraftStore?`；不新增构造参数。
  - init 中、`refresh()` 之后启动 `startDraftRecovery()`：
    1. `draftAutosave.pause()`（避免恢复期间写入/覆盖草稿）；
    2. `withContext(ioDispatcher) { deleteExpired(now); list() }`，严格先清理再列举；
    3. `drafts.maxByOrNull { it.savedAtMillis }`：为空 → `Idle`、`resume()`、结束；非空 → 只处理这一份，其余草稿原样保留（M2 再处理）。
  - 恢复成功/失败/放弃后都在 `finally` 中 `draftAutosave.resume()`；恢复过程中不调用 `saveDocument()`。
  - 启动竞态保护：恢复开始前记录 `startupVersion = editorSession.version()`；提交恢复结果前检查 `editorSession.version() == startupVersion && currentKey == null && !_dirty.value`。若用户已经在恢复完成前输入/打开文件，则**放弃恢复**、保持当前内容、草稿留在磁盘（记录日志；随后由 T-0022 的 autosave 按当前文本覆盖同名草稿，属预期）。
  - 恢复结果通过 `RecoveryOutcome` 暴露，UI 显示后调用 `dismissRecoveryOutcome()`。
  - 恢复期间 `openRequest`/`saveRequest` 的状态不变；恢复不占用打开/保存的 UI 状态机。
- 失败处理：
  - `Unreadable`/`InvalidPayload`：按 Q-T23-5 处理草稿（推荐删除不可读的最新草稿并记录日志，避免每次启动重复失败）；当前文档保持 `untitled`，不阻塞启动。
  - `adopt` 失败（文件草稿的授权丢失）：**不算恢复失败**，继续以只读方式恢复内容（见 B）。

#### B. 恢复内容（`MainViewModel`）

- 对选中的 `DraftMetadata`：
  1. 置 `Restoring(key)`；`draftAutosave.pause()`。
  2. `val record = draftStore.read(key)`（IO）。为 `null` → `Failed(Unreadable)`；按 Q-T23-5 决定是否删除。
  3. 文件草稿（`key != DraftKey.UNTITLED`）：
     - `documentIo.adopt(DocumentKey(key.value))`（IO）取得 `WritableDocument`，**不读取原文件内容**，避免把可能已变化的磁盘内容当成用户文本。
     - `adopt` 正常但 `canWrite == false`：只读恢复，保存走“另存为”。
     - `adopt` 抛异常：记录日志，按只读恢复；显示名/路径退回 `record.displayName` / `record.path ?: key.value`。
  4. `untitled` 草稿：不调用 `DocumentIo`，恢复为 `DocumentUiState.Untitled`，`currentKey = null`、`currentDocument = null`。
  5. 在提交前做 A 的竞态检查；通过后 `editorSession.open(record.payload)`（work）→ `OpenedDocumentState`。`open` 会重新检测 BOM/换行（与 payload 一致）、清空撤销历史、光标归零、版本 +1。失败 → `Failed(InvalidPayload)`，当前文档不变。
  6. 成功后一次性提交：
     - `currentKey` / `currentDocument` / `currentFormat = opened.format`；
     - `documentId += 1`（让 `EditorView.showDocument` 重置视口）；
     - `_documentState = Opened(displayName, path, canWrite, documentId)` 或 `Untitled`；
     - **`lastSavedVersion = opened.version - 1`**，令 `dirty = true`：恢复内容尚未写入原文件，必须显式保存才会清除草稿；保存成功后 T-0022 的 `onSaved` 会把 `lastSavedVersion` 更正为 `encoded.version` 并删除草稿。KDoc 说明构造时已读过一次版本，`opened.version >= 2`。
     - 刷新 `editHistoryState`（`open` 已清空历史，Undo/Redo 应为禁用）。
  7. **不删除草稿**：它仍是当前文本的崩溃保护；后续编辑由 T-0022 自动覆盖，保存/放弃时才删除。
  8. `_recovery = Idle`、`RecoveryOutcome.Restored(displayName)`；`finally` 中 `resume()`。
- 恢复后 `EditorView` 的首次 `onVersionChanged(opened.version)` 会再次把同一内容排入 autosave（新进程的版本表为空），1.5 s 后重写同一份 payload（新时间戳），属预期的幂等行为。
- 恢复后光标位于文档开头（`open` 的语义）；不恢复选区、撤销历史与滚动位置（M1 不承诺）。

#### C. UI（`ui/MainScreen.kt`）

- 不新增恢复对话框、不新增列表页；启动时编辑器照常绘制，恢复完成后内容替换为草稿。
- 顶栏副标题：`DraftRecoveryState.Restoring` 时显示“恢复草稿…”（与 `OpenRequest.Reading` 的“打开中…”同位置）；恢复结束即消失。
- `RecoveryOutcome` 的一次性 snackbar：
  - `Restored`：“已恢复未保存的草稿”，不提供动作（保存/丢弃走正常入口）。
  - `Failed`：按 `DraftRecoveryFailure` 映射文案（例如“恢复草稿失败”“草稿已损坏”）。
  - 显示后调用 `viewModel.dismissRecoveryOutcome()`，旋转不重复弹出。
- 恢复成功后标题显示 dirty 标记（现有 `dirty` 逻辑），保存按钮可用；`untitled` 草稿的标题仍为 `untitled.txt`。
- 新增字符串全部放入 `values/strings.xml` 与 `values-zh-rCN/strings.xml`，不硬编码中文；不新增 XML 布局、不新增依赖。
- 崩溃日志对话框（`CrashLog`）与本流程互不依赖：恢复提示只是 snackbar，不会与 `AlertDialog` 叠放。

#### D. 保存与丢弃（复用 T-0022/T-0013）

- 保存：完全复用现有 `saveDocument()`：
  - 文件可写 → 原位保存；成功后 T-0022 删除该 key 的草稿。
  - 只读/无写权限（含 `adopt` 失败）→ 自动走“另存为”；成功后 T-0022 删除旧 key 与 `untitled` 草稿。
  - `untitled` → “另存为”；成功后删除 `untitled` 草稿。
- 恢复后的“丢弃”入口按 Q-T23-4：
  - 方案 A（最小）：不新增入口；用户通过“打开另一个文件 → 确认放弃”删除当前草稿（T-0022 已实现），或让草稿 7 天后过期。
  - 方案 B（推荐，满足 A8“恢复后可丢弃”）：More 菜单新增“丢弃未保存修改”，仅 `dirty` 时可用。实现：
    1. `draftAutosave.pause()`；
    2. 文件草稿：`documentIo.open(currentKey)`（IO）重新读取磁盘上的当前文件，再 `editorSession.open(bytes)`（work）；`untitled`：`editorSession.open(ByteArray(0))` 清空；
    3. 成功后更新 `DocumentUiState`、`currentDocument`、`currentFormat`、`lastSavedVersion = opened.version`、`dirty = false`、`documentId += 1`；
    4. 删除当前 key 的草稿（复用 `DraftAutosaveController.onDiscarded` 或 `DraftStore.delete`）；
    5. 重新读取文件失败时不删除草稿、保留当前恢复内容，只提示失败；`finally` 中 `resume()`。
  - 该入口对所有 dirty 文档有效，不限于恢复内容；不改变“打开另一个文件前确认放弃”的既有语义。

#### E. 测试

- JVM `app/src/test/kotlin/com/hbcao/rcode/state/MainViewModelRecoveryTest.kt`（`FakeEditorSession`、`FakeDocumentIo`、假 `DraftStore`）：
  1. 启动有草稿 → 只 `read` 最新一份（按 `savedAtMillis`），并发布 `Restored`；`deleteExpired` 先于 `list`。
  2. 启动无草稿 → 不恢复、不产生 `RecoveryOutcome`、不读草稿 payload。
  3. 多草稿 → 只恢复最新一份；较旧的草稿未被读取、未被删除。
  4. 恢复文件草稿：`session.text()` 与 payload 一致、`format` 保留、`dirty=true`、`currentKey/currentDocument/documentState` 正确、`documentId` +1、Undo/Redo 清空。
  5. 恢复 `untitled`：`DocumentUiState.Untitled`、`dirty=true`，保存触发 `SaveAsReason.Untitled`。
  6. `adopt` 失败/只读：内容仍恢复，`canWrite=false`，保存走另存为；不崩溃。
  7. `read` 返回 `null` / `open` 失败：发布 `Failed`、当前文档仍为空 `untitled`；按 Q-T23-5 断言草稿删除/保留。
  8. 恢复完成前用户输入：放弃恢复，不覆盖用户文本；草稿未被删除。
  9. 恢复期间 `pause`/`resume` 均被调用（含失败与取消）；恢复请求不会与打开/保存并发。
  10. 恢复后保存成功 → 草稿被删除；按 Q-T23-4 的丢弃路径同样删除草稿。
- Compose/仪器测试（有设备时）`DraftRecoveryInstrumentedTest`：
  - 用真实 `FileDraftStore` 在 `filesDir/drafts` 预置一份 `untitled` 草稿 → 启动 `MainActivity` → 等待恢复 → 断言编辑器文本与 dirty、无恢复对话框 → 清理草稿。
  - 再预置一份 `content://` 草稿，验证授权不可用时以只读恢复、不崩溃。
- 手动 A8（真机，必须记录命令与结果）：
  1. `untitled.txt` 输入含 CJK/emoji 的多行文本，等待 ≥2 s（或切后台），`adb shell am force-stop com.hbcao.rcode`；
  2. 重新启动：没有恢复对话框，编辑器直接显示草稿内容且标题为 dirty；
  3. 保存/另存为后再次启动不再恢复；
  4. 再重复一次，恢复后走“丢弃”（按 Q-T23-4 的方案）→ 再次启动不再恢复；
  5. 文件草稿：打开 UTF-8+BOM/CRLF 文件、编辑、杀进程、重启自动恢复、保存，核对字节仍带 BOM/CRLF；
  6. 预置两份草稿（不同 key），确认只恢复 `savedAtMillis` 最新的一份，另一份仍在 `filesDir/drafts`。
- 10 MB：记录一次“读草稿 + `open(payload)`”耗时，供 T-0025 参考，不设硬门槛。

#### F. 文档

- `roadmap.md`：更新 A8 的判定文案为“重新打开应用**自动以 dirty 状态恢复最新草稿（无对话框）**，内容与杀前一致；可保存或丢弃”，并在“变更规则”记录本次验收细化。
- `architecture.md` §3.6：补充恢复流程——启动先 `deleteExpired` 再 `list`、只取最新、`adopt` 不读原文件、`lastSavedVersion = opened.version - 1`、恢复后草稿保留至保存/丢弃；注明多草稿与文件变化检测留到 M2。
- `glossary.md`：恢复（restore）、恢复后 dirty、丢弃（discard）。
- `CHANGELOG.md`：Added 启动自动恢复最新草稿（dirty、无对话框）与恢复后的丢弃入口。
- 本任务单、`tasks/backlog.md`。

### 不包含

- 恢复对话框、草稿列表、逐条恢复/删除 UI（人类决定：M1 不弹对话框）。
- 多草稿/多文档同时恢复、多标签页（M2）。
- 原文件在进程死亡期间变化的时间戳/哈希检测（M2）；本任务不读取原文件内容。
- 自动保存原文件（恢复后仍需用户显式保存）。
- 草稿加密、备份策略、`allowBackup` 调整（需单独审批）。
- 草稿历史版本/按时间回滚（Q5 已定“单文件一份”）。
- 修改 T-0022 的写入协议、`DraftRecord` 格式或 `DraftStore` 接口。
- 新增依赖、改 Manifest/签名/包名、新增 ADR（分层未变）。
- 覆盖率门禁（T-0026）。

## 验收标准

- [x] **V1** 启动时存在草稿：自动恢复 `savedAtMillis` 最新的一份，**不出现任何恢复对话框**；恢复完成后发布 `RecoveryOutcome.Restored`。
- [x] **V2** 恢复文件草稿：编辑器文本与 `payload` 逐字节一致（含 CJK/emoji/BOM/CRLF），`dirty=true`，标题/副标题/只读标记与 `adopt` 结果一致，`documentId` +1，Undo/Redo 禁用；草稿未被删除。（JVM 已验文本/dirty/documentId/Undo-Redo/草稿保留；BOM/CRLF 部分写在仪器测试里，无设备未运行）
- [x] **V3** 恢复 `untitled` 草稿：显示 `untitled.txt` 且 dirty，保存走“另存为”，成功后 `untitled` 草稿被删除。
- [x] **V4** 文件草稿的 URI 授权丢失/`adopt` 失败：内容仍可恢复，`canWrite=false`，保存走“另存为”，不崩溃、不写原文件。
- [x] **V5** 启动无草稿：编辑器保持空 `untitled`，不产生 `RecoveryOutcome`，不读草稿 payload，冷启动行为与 T-0022 之前一致。
- [x] **V6** 多份草稿：只恢复最新一份；其它草稿保留在磁盘，未被读取或删除（M2 处理）。
- [x] **V7** `read` 返回 `null` / `open` 失败：显示失败 snackbar、当前文档仍为空 `untitled`、不阻塞启动；按 Q-T23-5 处理损坏草稿并记录日志。
- [x] **V8** 恢复完成前用户已经输入/打开文件：放弃恢复，不覆盖用户内容；草稿留在磁盘（不删除）。
- [x] **V9** 恢复不是自动保存：用户点击保存前原文件字节不变；保存仍走 `AtomicDocumentSaver`（A7 语义不变）；按 Q-T23-4 的丢弃路径删除草稿。
- [ ] **V10** A8 手动用例通过：`am force-stop` 后重启**自动**显示草稿且 dirty，内容与杀前一致；可保存或丢弃，第二次启动不再恢复。（无设备，未运行）
- [x] **V11** 所有 `list`/`read`/`adopt`/`open` 都在 IO/Default 调度器，冷启动不被草稿 I/O 阻塞；`onDraw`/输入路径无新增 I/O。
- [x] **V12** 恢复期间顶栏显示“恢复草稿…”，结束后消失；成功/失败 snackbar 均为一次性，旋转不重复；新增字符串在英文与简体中文资源中，TalkBack 可读；有设备时附截图，无设备记录原因。（无设备，未附截图，原因见交接记录）
- [ ] **V13** 10 MB 草稿的“读 + open”耗时已记录到交接记录（不设硬门槛）。（无设备未测量）
- [x] **V14** DoD（`conventions.md` §7）本机可完成部分：`ktlintCheck`、`lintDebug`、`testDebugUnitTest`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`CHANGELOG.md`、`architecture.md` §3.6、`glossary.md`、`roadmap.md`、任务单与 backlog 已更新。
- [x] **V15** 未新增依赖、未改 Manifest/签名/包名、未新增 ADR；`git diff` 只包含本任务列出的文件。

## 测试方案

```bash
./gradlew :app:ktlintCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
./gradlew :app:assembleDebugAndroidTest
# 有设备时：
./gradlew :app:connectedDebugAndroidTest --tests '*DraftRecoveryInstrumentedTest*'
# A8 手动用例：
adb shell am force-stop com.hbcao.rcode
# （重新启动应用，确认自动恢复/dirty → 保存或丢弃 → 再次启动核对）
```

- JVM：`MainViewModelRecoveryTest`（最新草稿选择、无草稿、多草稿、恢复/只读/失败/竞态/丢弃/保存删除）。
- JVM：现有 `FileDraftStoreTest` 覆盖 `read`/`list` 损坏与排序基础；必要时补充“`list` 只返回可读元数据”的用例。
- Compose/仪器：`DraftRecoveryInstrumentedTest`（真实 `filesDir/drafts`，预置草稿后启动 Activity）。
- 手动：A8（`untitled` 与 BOM/CRLF 文件各一次），必须记录设备型号、命令与结果。
- 基准：只记录 10 MB 草稿读取 + `open` 耗时，不跑 Macrobenchmark。
- 禁止用 `@Ignore` 跳过失败用例；未运行的测试必须在交接记录中注明。

## 待确认/已确认

- [x] **Q-T23-1 启动行为**
  - 存在草稿时**不弹对话框**，直接以 dirty 状态打开；打开的是启动时存在的最新一份草稿。
- [x] **Q-T23-2 多草稿**
  - M1 只恢复最新一份，多草稿/多标签页留到 M2；其它草稿保留在磁盘，不删除。
- [x] **Q-T23-3 原文件变化检测**
  - 留到 M2；M1 恢复时不读取原文件内容，可写时保存会覆盖原文件，只读/无授权时走另存为。
- [x] **Q-T23-4 恢复后的“丢弃”入口**
  - 不新增入口；通过“打开另一个文件 → 确认放弃”/或正常退出删除草稿，待M2实现多标签页时“关闭该标签页=丢弃草稿”。
- [x] **Q-T23-5 损坏/不可读草稿**
  - `read` 返回 `null` 或 `open` 失败时显示“草稿已损坏，无法恢复”，**删除最新那份草稿**并记录日志；当前文档保持空 `untitled`。避免每次启动重复失败。
- [x] **Q-T23-6 恢复后草稿保留**
  - 决定：保留草稿到保存成功或用户丢弃；恢复后如果没有编辑不会 autosave。若恢复后 1.5 s 内再次被杀，草稿仍在。

## 计划

1. **状态与启动恢复**：新增 `DraftRecoveryState`/`DraftRecoveryFailure`/`RecoveryOutcome`；`MainViewModel` init 改为“清理 → 列举 → 取最新 → 恢复”，加竞态保护与 `pause`/`resume`；先写 `MainViewModelRecoveryTest` 的失败用例。
2. **恢复核心**：实现 `read` → `adopt`（文件，不读原内容）→ `open` → 提交状态 → dirty/草稿保留；处理 `untitled`、只读、无授权、损坏 payload、启动竞态。
3. **UI**：`MainScreen` 顶栏“恢复草稿…”副标题与一次性结果 snackbar；不新增对话框；新增英文/中文字符串。
4. **丢弃**：按 Q-T23-4 结论实现 More 菜单“丢弃未保存修改”（推荐 B）或保持最小方案 A；保存后草稿删除仍由 T-0022 负责。
5. **测试**：补齐 JVM 恢复用例；有设备时写/跑 `DraftRecoveryInstrumentedTest`；执行 A8 手动用例（`untitled` + BOM/CRLF 文件 + 多草稿），记录 10 MB 读+open 耗时。
6. **文档与收尾**：`roadmap.md` A8、`architecture.md` §3.6、`glossary.md`、`CHANGELOG.md`、任务单、backlog；运行 DoD 命令并贴结果。

## 阻塞

- 无。Q-T23-4/5 已由人类确认（丢弃入口按方案 A 不新增入口；损坏草稿删除并记录日志）。

## 交接记录

- 日期：2026-12-02（实现完成，待审查）
- 分支与提交：`feat/m1-t23-draft-recovery`；领取 `7788943 task: claim T-0023`；实现 `1b5e4e9 feat(draft): restore the newest draft at startup`
- 已完成：
  - 新增 `state/DraftRecoveryState.kt`：`DraftRecoveryState`（`Idle`/`Restoring`）、`DraftRecoveryFailure`（`Unreadable`/`InvalidPayload`/`Internal`）、`RecoveryOutcome`（`Restored`/`Failed`）。
  - `MainViewModel`：init 启动 `recoverLatestDraft`（`pause` → IO 上 `deleteExpired` 再 `list` → `maxByOrNull(savedAtMillis)` → `read` → `adopt`（文件，不读原内容）→ 竞态校验 → `open(payload)` → 提交 dirty 状态），`finally` 中 `resume`；发布 `draftRecovery` 与一次性 `recoveryOutcome`；损坏草稿删除（Q-T23-5）。
  - UI：顶栏 `Restoring` 时显示“正在恢复草稿…”，`RecoveryOutcome` 一次性 snackbar（成功/损坏/失败），旋转不重复；未新增对话框、未新增丢弃入口（Q-T23-4 方案 A）。
  - 英文与简体中文字符串 4 条；`CHANGELOG.md`（T-0023 小节）、`architecture.md` §3.6、`glossary.md`（恢复/恢复后脏状态/丢弃）、`roadmap.md` 当前状态。
- 测试结果（本机实际运行）：
  - `./gradlew :app:ktlintCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug --offline` → BUILD SUCCESSFUL。
  - `./gradlew :app:assembleDebugAndroidTest --offline` → BUILD SUCCESSFUL。
  - `MainViewModelRecoveryTest`：12 个用例全部通过（`app/build/test-results/testDebugUnitTest/TEST-com.hbcao.rcode.state.MainViewModelRecoveryTest.xml`：tests=12 failures=0 errors=0）。
  - `cargo fmt --check`、`cargo test --workspace --offline`、`cargo clippy --workspace --all-targets --offline -- -D warnings` 通过（Rust 未改动，例行回归）。
- 未运行（无设备：`adb devices` 为空；无可用截图）：
  - A8 手动用例（`adb shell am force-stop` → 重启自动恢复 → 保存/丢弃），V10 待真机确认。
  - `DraftRecoveryInstrumentedTest`（已编译进 androidTest APK，未在设备运行）：View 级用例用真实 `FileDraftStore` + 真实 Rust session；Activity 级用例预置 `filesDir/drafts` 后断言 dirty 点与 `untitled.txt`。
  - 10 MB 草稿“读 + open”耗时（V13）未测量。
  - V2 的“BOM/CRLF 逐字节一致”由仪器测试覆盖（未运行）；JVM 假 session 不区分换行格式，因此只在 JVM 层确认文本与 dirty。
- 下一步建议：设备可用时跑 `./gradlew :app:connectedDebugAndroidTest --tests '*DraftRecoveryInstrumentedTest*'` 与 A8 手动用例（`untitled` + BOM/CRLF 文件 + 多草稿），补 V10/V13 与截图；然后交给审查 agent。
