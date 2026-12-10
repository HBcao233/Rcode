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
  - 取授权移到读取之前；读取失败时**只释放本次新建的授权**（先前已持有则不释放），
    避免 read 失败后 grant 泄漏到 `urigrants.xml`（每个 app 有数量上限）。
  - 取完立即用 `persistedUriPermissions` 校验，并区分三种结果（读写 / 只读 / 未持久化），
    写进 logcat 诊断。
  - 回退链补齐 `READ|WRITE → READ → WRITE`。
  - `holdsReadGrant` 复用同一份 `persistedUriPermissions` 快照读取逻辑。
- 单测 `platform/document/PersistedGrantPolicyTest.kt`（JVM）。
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
  - 只给写 → 回退 → `NONE`（保存需要读回原文做备份，T-0010）
  - provider 不给持久授权（每次都抛） → `NONE`，且只尝试一次完整回退链
  - 取授权“成功”但 `persistedUriPermissions` 里没有 → `NONE`（transient-only 判定）
  - `persistedUriPermissions` 拒绝查询（返回 null）→ 按取到的 flags 降级，不误判为失败
  - `releaseAfterFailure`：本次新建 → 返回释放链；先前已持有 → 不释放；
    查询不可用 → 不释放；`NONE` → 不释放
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

- [x] **V1** 取授权发生在读取之前：`open()` 中 `persistGrant`（内部 `PersistedGrantPolicy.take`）在
      `readCapped` 之前；读取抛异常时按 `releaseAfterFailure` 的规则释放（只释放本次新建的）。
- [x] **V2** 取完以后用 `persistedUriPermissions` 校验，三种结果分别落一条日志
      （`persisted read/write grant` / `persisted read-only grant` / `no persisted grant`）；
      `canWrite` 只在**校验过的**读写授权下为 `true`。
- [x] **V3** 回退链为 `READ|WRITE → READ → WRITE`（`PersistedGrantPolicy.ATTEMPTS`），任一成功即停。
- [x] **V4** T-0069 的恢复行为不变：`holdsReadGrant` 为 `false` 时走
      `markUnavailable(..., PermissionDenied)` + 横幅，不读 provider（`MainViewModel` 未改动）。
- [x] **V5** `PersistedGrantPolicyTest` 10/10 绿；`:app:ktlintCheck`、`:app:testDebugUnitTest`（523）、
      `:app:compileDebugAndroidTestKotlin`、`:app:assembleDebug` 通过。

### 实际运行的命令与结果

```
./gradlew :app:testDebugUnitTest --rerun-tasks      → BUILD SUCCESSFUL; 523 tests, 0 failures, 0 errors
./gradlew :app:ktlintCheck --rerun-tasks            → BUILD SUCCESSFUL
./gradlew :app:compileDebugAndroidTestKotlin        → BUILD SUCCESSFUL
./gradlew :app:assembleDebug                        → BUILD SUCCESSFUL
```

## 计划

1. 写 `PersistedGrantPolicy` + JVM 单测（先红后绿）。
2. 改 `ContentResolverDocumentIo.open/adopt/release/holdsReadGrant` 接上策略与校验日志。
3. 跑 `:app:testDebugUnitTest`、`:app:ktlintCheck`。
4. 跑 `:app:compileDebugAndroidTestKotlin`、`:app:assembleDebug`。
5. 更新 `CHANGELOG.md`、`backlog.md`、本任务单与交接记录。

## 阻塞/遗留

- **无设备（Q32）**：真机上“重启前后授权是否还在”的判定无法由 agent 执行；
  V1–V5 之外的手动用例标记为阻塞。人类需在 API 24 真机上按“手动验证”执行一次。
- 遗留（不在本任务范围）：`MainViewModel.runOpen` 的 `DocumentReadException` 分支
  `publishFailure` 后直接 `return`，没有 `releaseQuietly(key)`；若该 URI 已在另一个
  标签中打开，失败路径上的释放会误伤那个标签的授权。属 T-0069 遗留，另开任务处理。

## 交接记录

- 日期：2026-12-10
- 分支与提交：`fix/t70-persisted-saf-grant`，基于 `3ad0566`（T-0069 未合并提交）
- 已完成：
  - `platform/document/PersistedGrantPolicy.kt`（新增，纯 Kotlin，可 JVM 单测）
  - `platform/document/ContentResolverDocumentIo.kt`：先取授权再读、`persistGrant`（`content://` 才走授权 API）、
    校验 + 三态日志、读失败只释放本次新建的授权、回退链补齐、`holdsReadGrant` 复用同一快照
  - `platform/document/PersistedGrantPolicyTest.kt`（10 个用例）
  - `CHANGELOG.md`、`tasks/backlog.md`、本任务单
- 未完成：真机手动验证（阻塞，无设备且无法 adb 自己连自己）。人类需要在 API 24 真机上确认：
  1. 打开 `/sdcard` 文本文件后看 logcat `rcode-document` 是 `persisted read/write grant` 还是
     `no persisted grant`（若是后者，说明该 provider 不支持持久授权，重启必丢，属 provider 限制）；
  2. 强停后重开（授权应仍在）；3. 重启后重开（判定是否真跨重启）。
- 测试结果：见上“实际运行的命令与结果”。
- 下一步建议：与 `fix/saf-grant-and-discard-crash` 一起在真机上验证后再合并；
  若真机日志显示 `no persisted grant`，下一步是 catch `IllegalArgumentException`/改用
  “打开后用 `DocumentFile.fromSingleUri` 复核”或给用户可见提示（新任务）。
