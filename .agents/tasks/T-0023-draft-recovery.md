# 任务：草稿恢复流程

- **ID**：T-0023
- **里程碑**：M1（G4；A8 的后半段，前半段写入见 T-0022）
- **类型**：feat
- **状态**：待确认
- **负责人**：未领取
- **分支**：实现分支建议 `feat/m1-t23-draft-recovery`（本任务单由 `docs/m1-t23-draft-recovery` 起草）
- **涉及模块**：state（新增恢复状态与 `MainViewModel` 接线）、ui（`MainScreen` 恢复对话框与提示）、app（`MainActivity` 仅在需要时接线）、`app/src/test`、`app/src/androidTest`、`values/strings.xml`、`values-zh-rCN/strings.xml`、`CHANGELOG.md`、`architecture.md` §3.6、`glossary.md`
- **相关 skill**：kotlin-compose-ui、testing-qa；真机 A8 用例参照 `perf-benchmark` 的“记录实际命令与数值”要求，不需要跑基准

## 背景

`goals.md` G4 要求“编辑内容不因崩溃、切后台、被系统杀进程而丢失”。T-0022（已在 `main` 标记 Reviewed）实现了写入侧：

- `platform/draft/DraftStore`：`list(): List<DraftMetadata>`、`read(key): DraftRecord?`、`delete(key)`、`deleteExpired(now)`；
- `FileDraftStore` 把 `EditorSession.encode(format())` 的输出、`DraftKey`、显示名、路径、文档版本、写入时间与 `DocumentFormat` 存进 `filesDir/drafts/<sha256>.rcdraft`，读取时校验 magic/长度/CRC；
- `MainViewModel` 在编辑停顿/`onStop` 时写草稿，保存成功或确认放弃后删除，启动时异步 `deleteExpired`；
- 草稿 payload 可直接交给 `EditorSession.open(bytes)`：BOM、CRLF 与保存结果一致（Q-T22-2）。

现状缺口：进程重启后没有任何地方读取草稿，A8“重新打开应用出现恢复提示，恢复内容与杀前一致；恢复后可保存或丢弃”仍未实现，G4 只完成了“写入”一半。

目标相关：G4；`roadmap.md` A8。

已知边界（不在本任务扩大）：

- T-0022 的 `DraftRecord` 不保存原文件的 mtime/大小/哈希，因此本任务**无法**判断原文件在进程死亡期间是否被修改；外部文件变化检测属于 M2。
- 草稿不加密，`android:allowBackup`/`fullBackupContent` 调整需单独审批（T-0022 已列为不包含）。
- 仪器测试与返回键的真机验证在 T-0022 交接记录中仍标记“未运行”；本任务的真机 A8 用例同样依赖设备，若本会话无设备则记录原因。
- 单文档会话（M1）：恢复一个草稿会替换当前 `untitled`/已打开文档；多标签页在 M2。

## 范围

### 包含

#### A. 启动列举与恢复状态（`state`）

- 新增 `state/DraftRecoveryState.kt`（不可变类型，供 Compose 直接消费）：
  - `DraftRecoveryState.Idle`：没有待恢复草稿或用户已关闭提示。
  - `DraftRecoveryState.Available(drafts: List<DraftMetadata>)`：启动时列出的草稿，**按 `savedAtMillis` 从新到旧**排序；至少一条。
  - `DraftRecoveryState.Restoring(key: DraftKey)`：正在读 payload / `open`。
  - `DraftRecoveryState.Failed(key: DraftKey, failure: DraftRecoveryFailure)`：一次恢复失败，供 snackbar 显示；草稿是否保留按 Q-T23-3。
- 新增 `DraftRecoveryFailure`（用户可见分类，异常只进日志）：
  - `Unreadable`：`read` 返回 `null`（文件消失/CRC 错/格式不支持）。
  - `InvalidPayload`：`EditorSession.open` 失败（正常情况下不应发生，因为 T-0022 存的是 `encode` 输出）。
  - `Internal`：其他未预期异常（adopt/IO），已记录堆栈。
- `MainViewModel`：
  - 复用已注入的 `DraftStore?`；**不新增构造参数**（T-0022 的 `draftStore` 已是可空注入）。
  - 把 init 中现有的 `deleteExpired` 协程改为：`withContext(ioDispatcher) { deleteExpired(now); list() }`，严格先清理再列举，避免把已过期的草稿提示给用户；结果非空时发布 `Available`，否则保持 `Idle`。整个流程在 IO 线程，**不阻塞冷启动**（V9）。
  - 只在**进程启动时列举一次**；会话中 T-0022 写入的草稿不弹提示（当前文档就在编辑器里）。
  - `fun dismissRecovery()`：`Idle`，不删除任何草稿（“稍后”）。
  - `fun discardRecoveryDraft(key: DraftKey)`：`DraftStore.delete(key)`，从 `Available` 移除；列表空则 `Idle`。失败只记录日志并在 snackbar 提示（不崩溃）。
  - `fun restoreRecoveryDraft(metadata: DraftMetadata)`：见 B。
  - 与打开/保存互斥：`isSaving`/`openRequest != null` 时忽略恢复请求并记录日志（启动时通常不存在，但防止 Compose 重组/点击竞态）。
  - 一次性的恢复结果（`RecoveryOutcome.Restored(displayName)` / `Failed(failure)`）通过独立 `StateFlow` 暴露，UI 显示后调用 `dismissRecoveryOutcome()`；风格与 `SaveOutcome`/`OpenError` 一致。

#### B. 恢复流程（`MainViewModel`）

- `restoreRecoveryDraft` 的步骤（全部在 `viewModelScope`，文件 I/O 在 `ioDispatcher`、`open` 在 `workDispatcher`）：
  1. 校验 `DraftRecoveryState.Available` 中存在该 key；置 `Restoring`；`draftAutosave.pause()`。
  2. `val record = draftStore.read(key)`（IO）。为 `null` → `Failed(Unreadable)`；按 Q-T23-3 决定是否删除该草稿。
  3. 文件草稿（`key != DraftKey.UNTITLED`）：
     - `documentIo.adopt(DocumentKey(key.value))`（IO）取得 `WritableDocument`（**不读原文件**，避免把可能已变化的磁盘内容当成用户文本）。`adopt` 抛异常/拿不到写权限时不要中止恢复：记录日志，按只读处理（`canWrite = false`、`currentDocument = null`），保存时走“另存为”。
     - 显示名/路径优先用 `adopt` 的返回值；`adopt` 失败时退回 `record.displayName` / `record.path ?: key.value`。
  4. `untitled` 草稿：不调用 `DocumentIo`，恢复为 `DocumentUiState.Untitled`，`currentKey = null`、`currentDocument = null`。
  5. `editorSession.open(record.payload)`（work）→ `OpenedDocumentState`。`open` 会重新检测 BOM/换行（与 payload 一致）、清空撤销历史、光标归零、版本 +1。失败 → `Failed(InvalidPayload)`，当前文档不变。
  6. 成功后一次性提交状态：
     - `currentKey` / `currentDocument` / `currentFormat = opened.format`；
     - `documentId += 1`（让 `EditorView.showDocument` 重置视口）；
     - `_documentState = Opened(...)` 或 `Untitled`；
     - **`lastSavedVersion = opened.version - 1`**，使 `dirty = true`：恢复内容尚未写入原文件，必须走保存流程才会清除草稿；保存成功后 T-0022 的 `onSaved` 会把 `lastSavedVersion` 更正为 `encoded.version` 并删除草稿。KDoc 说明 `opened.version >= 2`（构造时已读过一次版本）。
     - 刷新 `editHistoryState`（`open` 已清空历史，Undo/Redo 应为禁用）。
  7. **不删除草稿**：它仍是当前文本的崩溃保护；后续编辑由 T-0022 自动覆盖，保存/放弃时才删除。
  8. `_recovery = Idle`、`RecoveryOutcome.Restored(name)`；`draftAutosave.resume()`（放 `finally`，取消也要恢复）。
- 恢复过程中不自动调用 `saveDocument()`；不修改原文件；不读取原文件内容（V10）。
- 恢复后 `EditorView` 的首次 `onVersionChanged(opened.version)` 会再次把同一内容排入 autosave（T-0022 的新进程版本表为空），1.5 s 后重写同一份草稿，属于可接受的幂等行为；任务单记录此行为。

#### C. 恢复 UI（`ui/MainScreen.kt`）

- `MainScreen` 收集 `recoveryState`、`recoveryOutcome`，在 `shownCrashReport == null` 时显示恢复对话框（Q-T23-6：崩溃日志优先）。
- 对话框（`AlertDialog`）：
  - 标题/说明/按钮全部走 `strings.xml`（英文 + 简体中文），不硬编码中文。
  - 多条草稿时按 `savedAtMillis` 从新到旧逐行显示：`displayName`、路径（`TextOverflow.StartEllipsis`）、保存时间（`DateFormat.getDateTimeInstance()`，不新增依赖），每行“恢复”/“删除”；底部“稍后”。单条时也使用同一布局，避免两套 UI。
  - “稍后”调用 `dismissRecovery()`，不删除。
  - `Restoring` 时显示“恢复中…”并禁用重复点击；可在顶栏副标题或 snackbar 显示，保持与 `OpenRequest.Reading` 一致的最小提示。
  - 恢复成功 snackbar：“已恢复 <名称>，尚未保存”；失败 snackbar 按 `RecoveryFailure` 映射文案；失败后仍可回到列表重试（若草稿保留）。
- 不新增 XML 布局、不新增依赖；对话框使用现有 Compose Material3 组件。
- 若恢复的是 `untitled`，标题保持 `untitled.txt` 并显示 dirty 标记；保存按钮走现有 `SaveAsReason.Untitled`。

#### D. 保存与丢弃（复用 T-0022/T-0013）

- 保存：完全复用现有 `saveDocument()`：
  - 文件可写 → 原位保存；成功后 T-0022 删除该 key 的草稿。
  - 只读/无写权限（含 `adopt` 失败）→ 自动走“另存为”；成功后 T-0022 删除旧 key 与 `untitled` 草稿。
  - `untitled` → “另存为”；成功后删除 `untitled` 草稿。
- 提示阶段的“删除”= `discardRecoveryDraft`（不恢复、只删草稿）。
- 恢复后的“丢弃”按 Q-T23-2 决定：
  - 方案 A（最小）：不新增入口；用户可通过“打开另一个文件 → 确认放弃”删除草稿（T-0022 已实现），或让草稿 7 天后过期。
  - 方案 B（推荐，满足 A8 的“恢复后可丢弃”）：在 More 菜单新增“丢弃未保存修改”，仅 `dirty` 时可用；实现为删除当前 key 的草稿并从磁盘重新打开当前文件（`documentIo.open` → `session.open`，`dirty=false`），`untitled` 则 `session.open(ByteArray(0))` 清空并回到 `Untitled`。读取失败时保留恢复内容与草稿，只提示失败。

#### E. 测试

- JVM `app/src/test/kotlin/com/hbcao/rcode/state/MainViewModelRecoveryTest.kt`（`FakeEditorSession`、`FakeDocumentIo`、假 `DraftStore`）：
  1. 启动有草稿 → `Available` 按时间倒序；空 → `Idle`；`deleteExpired` 先于 `list` 调用。
  2. 恢复文件草稿：`session.text()` 与 payload 一致、`format` 保留、`dirty=true`、`currentKey/currentDocument/documentState` 正确、`documentId` +1、`editHistory` 清空。
  3. 恢复 `untitled`：`DocumentUiState.Untitled`、`dirty=true`，保存触发 `SaveAsReason.Untitled`。
  4. `adopt` 失败/只读：内容仍恢复，`canWrite=false`，保存走另存为；不崩溃。
  5. `read` 返回 `null` / `open` 失败：发布 `Failed`、当前文档不变、不删除（或按 Q-T23-3 删除）草稿。
  6. `discardRecoveryDraft` 只删目标 key；`dismissRecovery` 不删；多草稿逐条处理。
  7. 恢复后保存成功 → 草稿被删除（复用 T-0022 行为）；按 Q-T23-2 的丢弃路径同样删除。
  8. 恢复期间 `pause`/`resume` 被调用，且恢复失败也会 `resume`。
  9. 恢复请求在打开/保存进行中被忽略。
- Compose/仪器测试（有设备时）`DraftRecoveryInstrumentedTest`：
  - 用真实 `FileDraftStore` 在 `filesDir/drafts` 预置一份 `untitled` 草稿 → 启动 `MainActivity` → 断言对话框出现 → 点“恢复” → 断言编辑器文本与 dirty → 清理草稿。
  - 再预置一份 `content://` 草稿，验证只读/无授权时不崩溃（provider 不可用时走只读分支）。
- 手动 A8（真机，必须记录命令与结果）：
  1. `untitled.txt` 输入含 CJK/emoji 的多行文本，等待 ≥2 s（或切后台），`adb shell am force-stop com.hbcao.rcode`；
  2. 重新启动，出现恢复提示，恢复后内容逐字符一致（含光标在 0 的行为说明）；
  3. 另存为 → 保存成功 → 再次启动不再提示；
  4. 再重复一次，恢复后走“丢弃”（按 Q-T23-2 的方案）→ 再次启动不再提示；
  5. 文件草稿：打开一个 UTF-8+BOM/CRLF 文件、编辑、杀进程、重启恢复、保存，核对字节仍带 BOM/CRLF。
- 10 MB：记录一次“读草稿 + `open(payload)`”耗时，供 T-0025 参考，不设硬门槛。

#### F. 文档

- `architecture.md` §3.6：补充“恢复流程”——启动先 `deleteExpired` 再 `list`、恢复对话框、`adopt` 不读原文件、`lastSavedVersion = opened.version - 1`、恢复后草稿保留至保存/放弃；以及原文件变化无法检测的边界。
- `glossary.md`：`DraftRecoveryState`、恢复（restore）、丢弃（discard）与“恢复后 dirty”条目。
- `CHANGELOG.md`：Added 草稿恢复提示与恢复后的保存/丢弃。
- 本任务单、`tasks/backlog.md`、`roadmap.md` 的状态。

### 不包含

- 自动恢复（不经用户确认直接打开草稿）：A8 要求提示。
- 草稿加密、备份策略、`allowBackup` 调整（需单独审批）。
- 原文件外部变化检测/时间戳比较（M2）；本任务不读原文件。
- 多标签页、多文档同时恢复（M2）。
- 草稿历史版本/按时间回滚（Q5 已定“单文件一份”）。
- 修改 T-0022 的写入协议、`DraftRecord` 格式或 `DraftStore` 接口（若恢复确实需要新字段，先在本任务单提出问题，另开任务）。
- 新增依赖、改 Manifest/签名/包名、新增 ADR（分层未变）。
- 覆盖率门禁（T-0026）。

## 验收标准

- [ ] **V1** 启动时存在草稿 → 发布 `Available`，按 `savedAtMillis` 倒序；不存在 → 无对话框、无额外提示；不会自动恢复。
- [ ] **V2** 恢复文件草稿：编辑器文本与 `payload` 逐字节一致（含 CJK/emoji/BOM/CRLF），`dirty=true`，标题/副标题/只读标记与 `adopt` 结果一致，`documentId` +1，Undo/Redo 禁用；草稿**未被删除**。
- [ ] **V3** 恢复 `untitled` 草稿：显示 `untitled.txt` 且 dirty，保存走“另存为”，成功后 `untitled` 草稿被删除。
- [ ] **V4** 文件草稿的 URI 授权丢失/`adopt` 失败：内容仍可恢复，`canWrite=false`，保存走“另存为”，不崩溃、不写原文件。
- [ ] **V5** “稍后”不删除草稿；“删除”只删除目标 key，其它草稿保留；列表空后对话框关闭。
- [ ] **V6** `read` 返回 `null` / `open` 失败：显示失败文案、当前文档与草稿不被破坏；按 Q-T23-3 的策略处理损坏草稿，并记录日志。
- [ ] **V7** 恢复不是自动保存：在用户点击保存前，原文件字节不发生变化；保存仍走 `AtomicDocumentSaver`（A7 语义不变）。
- [ ] **V8** A8 手动用例通过：`am force-stop` 后重启出现提示，恢复内容与杀前一致；恢复后可保存或丢弃，第二次启动不再提示。
- [ ] **V9** 所有 `list`/`read`/`adopt`/`open` 都在 IO/Default 调度器，冷启动不被草稿 I/O 阻塞；`onDraw`/输入路径无新增 I/O。
- [ ] **V10** 恢复对话框在崩溃日志对话框关闭后才出现，二者不同时叠放；旋转后提示状态不丢失（`StateFlow` + `rememberSaveable` 所需部分）。
- [ ] **V11** 新增用户可见字符串全部在 `strings.xml` 与 `values-zh-rCN/strings.xml`；TalkBack 有可读的名称；有设备时附截图，无设备则记录原因。
- [ ] **V12** DoD（`conventions.md` §7）本机可完成部分：`ktlintCheck`、`lintDebug`、`testDebugUnitTest`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`CHANGELOG.md`、`architecture.md` §3.6、`glossary.md`、任务单与 backlog 已更新。
- [ ] **V13** 未新增依赖、未改 Manifest/签名/包名、未新增 ADR；`git diff` 只包含本任务列出的文件。
- [ ] **V14** 10 MB 草稿的“读 + open”耗时已记录到交接记录（不设硬门槛）。

## 测试方案

```bash
./gradlew :app:ktlintCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
./gradlew :app:assembleDebugAndroidTest
# 有设备时：
./gradlew :app:connectedDebugAndroidTest --tests '*DraftRecoveryInstrumentedTest*'
# A8 手动用例：
adb shell am force-stop com.hbcao.rcode
# （重新启动应用，执行恢复 → 保存/丢弃 → 再次启动核对）
```

- JVM：`MainViewModelRecoveryTest`（列举/排序/恢复/丢弃/失败/只读/保存删除/多草稿/互斥）。
- JVM：现有 `FileDraftStoreTest` 覆盖 `read`/`list` 损坏与排序基础；必要时补充“`list` 只返回可读元数据”的用例。
- Compose/仪器：`DraftRecoveryInstrumentedTest`（真实 `filesDir/drafts`，预置草稿后启动 Activity）。
- 手动：A8（`untitled` 与 BOM/CRLF 文件各一次），必须记录设备型号、命令与结果。
- 基准：只记录 10 MB 草稿读取 + `open` 耗时，不跑 Macrobenchmark。
- 禁止用 `@Ignore` 跳过失败用例；未运行的测试必须在交接记录中注明。

## 待确认/已确认

- [x] **依赖**：T-0022 已完成并在 `main` 标记 Reviewed；本任务使用其 `DraftStore` / `DraftRecord` / `DraftMetadata` 公共接口，不修改存储格式。
- [ ] **Q-T23-1 多份草稿如何展示**
  - 推荐：启动时在一个对话框里列出全部未过期草稿（按时间倒序），每行“恢复 / 删除”，底部“稍后”；一次只恢复一份（恢复会替换当前文档）。
  - 备选：只提示最新一份，其余保留到 7 天过期（UI 更小，但用户无法主动访问旧草稿）。
- [ ] **Q-T23-2 恢复后的“丢弃”入口**
  - 推荐（B）：More 菜单新增“丢弃未保存修改”，仅 dirty 时可用；删除当前草稿，并从磁盘重新读取当前文件（`untitled` 则清空回 `Untitled`）。这满足 A8“恢复后可保存或丢弃”。
  - 备选（A）：不新增入口；只在恢复提示里“删除”，恢复后通过“打开另一个文件 → 确认放弃”删除草稿（更小，但没有一键丢弃）。
- [ ] **Q-T23-3 损坏/不可读草稿**
  - 推荐：`read` 返回 `null` 时显示“草稿已损坏，无法恢复”，**删除该草稿**并刷新列表（它永远无法恢复，继续提示只会骚扰）；日志保留原因。
  - 备选：保留文件，用户可在列表里手动删除；下次启动仍会提示。
- [ ] **Q-T23-4 恢复后是否立即把草稿视为“已存在”**
  - 推荐：保留草稿不删除，直到保存成功或用户丢弃；恢复后的首次 autosave 会重写同一份 payload（同内容、新时间戳），可接受。
  - 备选：恢复后删除草稿，由 autosave 在 1.5 s 后重建；存在“恢复后 1.5 s 内被杀”的窗口。
- [ ] **Q-T23-5 原文件在进程死亡期间被修改**
  - 推荐：M1 不检测（`DraftRecord` 没有原文件 mtime/哈希）；恢复提示文案提醒“原文件可能已变化，保存会覆盖”；可写时原位覆盖，只读/无授权时走另存为。
  - 备选：恢复前读取原文件并比较字节，发现变化则只允许另存为——需要读文件，且超出 M1 范围；建议留到 M2 外部变化检测。
- [ ] **Q-T23-6 恢复提示与崩溃日志的先后**
  - 推荐：先显示崩溃日志对话框，关闭后再显示恢复提示（避免两个 `AlertDialog` 叠放）。
  - 备选：恢复优先（崩溃日志下一次启动再看）。

## 计划

1. **状态与列举**：新增 `DraftRecoveryState`/`DraftRecoveryFailure`/`RecoveryOutcome`；`MainViewModel` 启动协程改为“清理后列举”，加 `dismiss`/`discard`/`restore` 接口与互斥；先写 `MainViewModelRecoveryTest` 的失败用例。
2. **恢复核心**：实现 `restoreRecoveryDraft`（`read` → `adopt`（文件）→ `open` → 提交状态 → dirty/草稿保留），处理 `untitled`、只读、无授权、损坏 payload。
3. **UI**：`MainScreen` 恢复 `AlertDialog`（列表/稍后/恢复/删除）、`Restoring` 与结果 snackbar、崩溃日志优先；新增英文/中文字符串。
4. **丢弃**：按 Q-T23-2 结论实现提示阶段删除与（若 B）More 菜单丢弃入口；确保保存后草稿删除仍由 T-0022 负责。
5. **测试**：补齐 JVM 恢复用例；有设备时写/跑 `DraftRecoveryInstrumentedTest`；执行 A8 手动用例（`untitled` + BOM/CRLF 文件），记录 10 MB 读+open 耗时。
6. **文档与收尾**：`architecture.md` §3.6、`glossary.md`、`CHANGELOG.md`、任务单、backlog、roadmap；运行 DoD 命令并贴结果。

## 阻塞

- 待人类确认 Q-T23-1…6 后才能把状态改为 Ready 并开始实现。

## 交接记录

- 日期：2026-12-02
- 分支与提交：`docs/m1-t23-draft-recovery` @ `8ec6a7f`（`docs(tasks): draft T-0023 draft recovery`）
- 已完成：起草本任务单，明确启动列举、恢复/丢弃/失败路径、只读与授权丢失处理、A8 测试步骤及 6 个待确认决策。
- 未完成：Q-T23-1…6 待人类确认；实现、测试与文档更新均未开始。
- 测试结果：本任务为文档起草，未运行测试。
- 下一步建议：人类确认 6 个 Q 后，由实现 agent 按“计划”领取；若采用推荐方案，恢复后首次 autosave 会重写同一草稿，属预期行为。
