# 任务：持久化 SAF 授权在重启后丢失（取授权时机、校验与降级）

- **ID**：T-0070
- **里程碑**：M2（维护 / fix）
- **类型**：fix
- **状态**：Review
- **负责人**：pi agent (2026-12-10)
- **分支**：`fix/t70-persisted-saf-grant`（基于 `3ad0566`，即 T-0069 的未合并提交）
- **涉及模块**：platform / document
- **相关 skill**：testing-qa、kotlin-compose-ui（仅阅读，无 UI 改动）

## 背景

人类在 Android 7.0（API 24）真机上观察到：debug 包通过 `ACTION_OPEN_DOCUMENT` 打开的文件，
**设备重启后** SAF 授权消失，重启前一切正常（可编辑、可原地保存）。

对照 `ContentResolverDocumentIo` 的现状，有四处与这次症状相关（按影响排序）：

1. `open()` 里 `readCapped(uri)` 在 `takePersistablePermission(uri)` **之前**（L78–82）：
   读失败（`TooLarge` / `Io` / `NotFound`）直接 throw，**永远不会去持久化授权**。
2. `takePersistablePermission()` 的两处 `SecurityException` 都只 `Log.i` 就吞掉，
   **没有任何地方用 `ContentResolver.persistedUriPermissions` 校验**。于是
   “provider 不给持久授权（只有临时的 transient grant）”和“只给了读权限”在代码里
   长得完全一样，都只表现为 `canWrite=false`；而 transient grant 只存在于
   system_server 内存，能撑过进程死亡、撑不过重启 —— 正是人类的症状。
3. 回退链只有 `READ|WRITE → READ`，缺 `WRITE` 单独一项。
4. T-0069 已实现的“恢复时只读 + 重新选择文件横幅”必须保持，不允许退化成静默失败。

## 范围

### 包含

- `platform/document/PersistedGrantPolicy.kt`（新增）：纯 Kotlin 的取授权/校验/回退决策，
  不依赖 `ContentResolver`，可在 JVM 单测覆盖。
- `platform/document/ContentResolverDocumentIo.kt`：
  - 取授权移到读取之前；读完就结束，IO 层不再自行释放（是否保留授权由持有标签决定）。
  - 取完立即用 `persistedUriPermissions` 校验，并区分三种结果（读写 / 只读 / 未持久化），
    写进 logcat 诊断。
  - 回退链为 `READ|WRITE → READ`；不请求 write-only（保存需要读回原文做备份，T-0010），
    避免把用不上的授权写进 `urigrants.xml`。
  - `release` 用 `persistedUriPermissions` 里的精确 flags 释放，不再靠“读写→读”抛异常试探。
  - `holdsReadGrant` 复用同一份 `persistedUriPermissions` 快照读取逻辑。
- `state/MainViewModel.kt`（T-0070 复审后）：新增 `readDocument` 作为唯一的读入口，
  读失败或协程被取消时释放未被标签持有的授权（`releaseUnheldDocument` 复用 T-0069 的
  引用计数守卫），使“取授权在读取之前”不会留下孤儿授权。
- 单测 `platform/document/PersistedGrantPolicyTest.kt`（JVM）与 `MainViewModelTest` /
  `MainViewModelRecoveryTest` 的授予/释放断言。
- `CHANGELOG.md`、`tasks/backlog.md`、本任务单。

### 不包含

- 不改 `DocumentIo` 接口、不改 `ReadDocument` / `WritableDocument` 字段（不加
  `grantPersisted` 之类的 UI 可见信息）。
- 不做“打开时就提示这份文件重启后可能失效”的 UI。
- 不改 T-0069 的恢复横幅与 `relinkDocument` 流程（第 4 项只做保持性验证）。
- 不修 `runOpen` 读失败路径上没有 `releaseQuietly(key)` 的既有遗留（与本次症状无关，
  见“阻塞/遗留”）。
- 不做 debug-only 的“导出授权诊断”界面（人类未要求；本任务只写 logcat）。

## 测试方案

- 单元测试：`PersistedGrantPolicyTest`（JVM，假 `UriGrantApi`）覆盖
  - 读写授权成功且被列出 → `READ_WRITE`
  - 只给读 → 回退 → `READ_ONLY`
  - 只给写 → 两次都抛 → `NONE`（保存需要读回原文做备份，T-0010；不请求 write-only）
  - provider 不给持久授权（每次都抛） → `NONE`，且只尝试一次完整回退链
  - 取授权“成功”但 `persistedUriPermissions` 里没有 → `NONE`（transient-only 判定）
  - `persistedUriPermissions` 拒绝查询（返回 null）→ 按取到的 flags 降级，不误判为失败
  - `releaseFlags`：精确 flags；快照里没有该 URI → 空；查询不可用 → 回退链
- 单元测试：`MainViewModelTest` / `MainViewModelRecoveryTest`
  - 读失败（`DocumentReadException` 四种）与取消读各释放一次该 key 的授权
  - 恢复中的标签（自身持有该 key）读失败时**不**释放，另一个标签持有的 key 也不释放
- 仪器测试：`ContentResolverDocumentIoInstrumentedTest` 既有用例必须仍然通过/编译
  （`file://` 无持久授权 → `canWrite=false`）。**无设备（Q32），不执行。**
- 手动验证（阻塞，见下）：真机 API 24 上打开 `/sdcard` 文本文件 → 强停后重开
  （授权应仍在）→ 重启后重开（才能判定是否真持久化）。

## 待确认/已确认

- [x] **Q-T70-1 由人类在对话中明确要求“按上面的 1-4 开始修复”**，故直接进入 Ready/In Progress，
      不另开审批。
- [x] **Q-T70-2 是否需要改 `DocumentIo` 暴露授权状态**：不需要。用 logcat 一行区分
      read-write / read-only / transient 即可，避免扩大公共接口。

## 验收标准

- [x] **V1** 取授权发生在读取之前：`open()` 中 `persistGrant`（内部 `PersistedGrantPolicy.take`）
      在 `readCapped` 之前；读取失败或取消时由 `MainViewModel.readDocument` 释放
      **未被任何标签持有**的授权（`releaseUnheldDocument`）。
- [x] **V2** 取完以后用 `persistedUriPermissions` 校验，三种结果分别落一条日志
      （`persisted read/write grant` / `persisted read-only grant` / `no persisted grant`）；
      `canWrite` 只在**校验过的**读写授权下为 `true`。
- [x] **V3** 回退链为 `READ|WRITE → READ`（`PersistedGrantPolicy.ATTEMPTS`），任一成功即停；
      write-only 既不尝试也不持久化。
- [x] **V4** T-0069 的恢复行为不变：`holdsReadGrant` 为 `false` 时走
      `markUnavailable(..., PermissionDenied)` + 横幅，不读 provider（`MainViewModel` 未改动）。
- [x] **V5** `PersistedGrantPolicyTest` 9/9 绿；`:app:ktlintCheck`、`:app:testDebugUnitTest`（522）、
      `:app:compileDebugAndroidTestKotlin` 通过。

### 实际运行的命令与结果

```
./gradlew :app:testDebugUnitTest :app:ktlintCheck --offline   → BUILD SUCCESSFUL; 522 tests, 0 failures, 0 errors
./gradlew :app:compileDebugAndroidTestKotlin --offline        → BUILD SUCCESSFUL
```
（`assembleDebug` 在首轮实现时已通过，复审只改 Kotlin，未重跑。）

## 计划

1. 写 `PersistedGrantPolicy` + JVM 单测（先红后绿）。
2. 改 `ContentResolverDocumentIo.open/adopt/release/holdsReadGrant` 接上策略与校验日志。
3. 跑 `:app:testDebugUnitTest`、`:app:ktlintCheck`。
4. 跑 `:app:compileDebugAndroidTestKotlin`、`:app:assembleDebug`。
5. 更新 `CHANGELOG.md`、`backlog.md`、本任务单与交接记录。

## 阻塞/遗留

- **无设备（Q32）**：真机上“重启前后授权是否还在”的判定无法由 agent 执行；
  V1–V5 之外的手动用例标记为阻塞。人类需在 API 24 真机上按“手动验证”执行一次。
- 原先记录的遗留（`runOpen` 的 `DocumentReadException` 分支不释放授权）已随复审修好：
  释放统一在 `MainViewModel.readDocument` 里做，并且用 `releaseUnheldDocument` 的引用计数
  守卫，不会误伤另一个标签持有的授权。

## 交接记录

### 审查轮次 1（2026-12-11，独立会话）

发现与处理：

- **阻塞 0 条。** 方向正确，DoD 代码/测试/ktlint/CHANGELOG 均达标。
- 建议 1（write-only 被折叠成 `NONE`，日志与释放都不对）：实现方改为**不请求 write-only**
  （`ATTEMPTS` 去掉 `GRANT_WRITE`），从构造上消除该状态；对应单测改为
  `aWriteOnlyProviderPersistsNothing`。
- 建议 2（`NONE` 的日志把“平台接受了却没列出”与“provider 不给授权”说成一件事）：
  logcat 文案改为同时说明两种可能；未引入新的枚举值，避免扩大策略返回值。
- 建议 3（取消读会留下孤儿授权，且取授权提前后窗口变大）：新增
  `MainViewModel.readDocument`，读失败/取消时 `releaseUnheldDocument`；
  `MainViewModelTest` 的“取消读”用例断言释放。
- 建议 4（IO 层与 ViewModel 两套释放判据互相矛盾 + 释放链靠抛异常试探）：
  IO 层不再自行释放，`open()` 只负责取授权；`release()` 改用 `persistedUriPermissions`
  里的精确 flags（`PersistedGrantPolicy.releaseFlags`），删除 `releaseAfterFailure`。
  `runOpen` 的两处失败释放改走 `releaseUnheldDocument`，与 relink 一致。
- 建议 5：`HeldGrant` 改 `data class`；`file://` 不再做无用的 `persistedUriPermissions`
  查询（`release()` 提前返回，`open()` 里 `persistGrant` 先判 scheme）；`open()` 里那个
  `catch (Exception)` 随释放逻辑一起消失。

### 实现轮次（2026-12-10）

- 日期：2026-12-10
- 分支与提交：`fix/t70-persisted-saf-grant`，基于 `3ad0566`（T-0069 未合并提交）
- 已完成：
  - `platform/document/PersistedGrantPolicy.kt`（新增，纯 Kotlin，可 JVM 单测）
  - `platform/document/ContentResolverDocumentIo.kt`：先取授权再读、`persistGrant`（`content://` 才走授权 API）、
    校验 + 三态日志、回退链 `READ|WRITE → READ`、`holdsReadGrant` 复用同一快照、
    `release` 用精确 flags
  - `platform/document/PersistedGrantPolicyTest.kt`（9 个用例）
  - `state/MainViewModel.kt`：`readDocument` 统一在读失败/取消时释放未被标签持有的授权
  - `CHANGELOG.md`、`tasks/backlog.md`、本任务单
- 未完成：真机手动验证（阻塞，无设备且无法 adb 自己连自己）。人类需要在 API 24 真机上确认：
  1. 打开 `/sdcard` 文本文件后看 logcat `rcode-document` 是 `persisted read/write grant` 还是
     `no persisted grant`（若是后者，说明该 provider 不支持持久授权，重启必丢，属 provider 限制）；
  2. 强停后重开（授权应仍在）；3. 重启后重开（判定是否真跨重启）。
- 测试结果：见上“实际运行的命令与结果”。
- 下一步建议：与 `fix/saf-grant-and-discard-crash` 一起在真机上验证后再合并；
  若真机日志显示 `no persisted grant`，下一步是 catch `IllegalArgumentException`/改用
  “打开后用 `DocumentFile.fromSingleUri` 复核”或给用户可见提示（新任务）。
