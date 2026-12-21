# 任务：工作区打开与持久化

- **ID**：T-0041
- **里程碑**：M2
- **类型**：feat
- **状态**：Ready
- **负责人**：待领取
- **分支**：`feat/m2-t41-workspace-open`
- **依赖**：T-0040（ADR-0006 Accepted）、T-0048（DataStore 设置存储已完成）、
  T-0070（单文件持久授权策略已完成）、Q19（已确认）
- **涉及模块**：`platform/workspace`（新增）、`platform/document`、`state`、
  `ui`、`MainActivity`、测试
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

M2 的文件树与全局搜索都依赖“打开一个文件夹作为工作区”。当前只能通过
`ACTION_OPEN_DOCUMENT` 打开单个文件：`MainActivity` 注入
`ContentResolverDocumentIo`、`SettingsDataStore` 与
`FileSessionSnapshotStore`，`MoreMenu` 没有“打开文件夹”入口，也没有工作区
状态或树授权的持久化。T-0070 已把单文件的持久授权取用、校验与精确释放收敛到
`PersistedGrantPolicy`；T-0048 已约定工作区状态使用独立文件
`rcode_workspace.preferences_pb`，不写入 `SessionSnapshot`。

ADR-0006（Accepted）已确定：只用 SAF 目录树、不新增权限、Kotlin 负责 SAF
I/O、Rust 负责匹配与搜索、树内文档继承前缀授权、只保留一个当前工作区，以及
切换工作区时按打开的标签引用计数决定旧树授权的释放时机。本任务落地 ADR-0006
§1/§2/§8 的工作区选择、授权生命周期与持久化，为 T-0042（枚举）和 T-0043
（文件树 UI）提供基础。

相关目标：G1（原生体验）、G4（可靠保存）、G5（可被 agent 持续开发）。

## 范围

### 包含

1. **工作区选择与树授权**
   - `MoreMenu` 新增“打开文件夹”入口，使用
     `ACTION_OPEN_DOCUMENT_TREE`，要求读写、持久化与前缀授权标志；与现有
     “打开文件”并存，共用标签栏与既有会话模型。
   - 新增 `platform/workspace/TreePermissions`：按 `READ|WRITE → READ` 取
     持久化授权并在 `persistedUriPermissions` 中校验；只有读写授权才
     `canWrite=true`，只读授权为只读工作区，取不到则整个工作区不可用并提示。
   - 树内文档不再逐个调用 `takePersistableUriPermission` 或
     `releasePersistableUriPermission`；根 URI 的前缀授权覆盖子树。
   - `WorkspaceKey(treeUri)` 与 `DocumentKey(uri)` 为独立类型，禁止隐式转换；
     显示用路径不得用于 I/O。

2. **工作区状态与持久化**
   - `WorkspaceState` 记录树 URI、显示名、`canWrite`、加入时间；只支持一个
     当前工作区。
   - 使用独立 DataStore 文件 `rcode_workspace.preferences_pb`（不与
     `rcode_settings.preferences_pb` 共用实例与键），启动时恢复并校验持久授权；
     缺失、损坏或类型错误按“无工作区”回退并记日志，不崩溃。
   - 不写入 `SessionSnapshot`，不改变 `tabId`、`DocumentKey`、草稿或标签恢复
     语义。
   - 授权失效或根目录不可用时进入“不可用（需重新授权）”状态，提供可见的重选
     入口；已打开的标签与草稿保持不动。

3. **切换工作区与授权引用计数**
   - 切换前先完成新树的授权与根校验，成功后原子替换 `WorkspaceState`；失败
     不破坏旧工作区。
   - 新增 `WorkspaceGrantRefs` 追踪仍被打开标签引用的旧树授权：无引用立即
     释放，仍有引用则保留到最后一个引用关闭。
   - 旧树中被打开的标签不关闭、不重载；展开状态与缓存丢弃（缓存本身归
     T-0042/T-0043）。
   - 同时保留的树授权最多 4 条，超出时只释放最旧的未引用者并记日志；释放使用
     平台列出的精确 flags。

4. **`DocumentIo` 授权来源**
   - `DocumentIo.open/adopt` 增加授权来源参数：
     `SingleFile | Tree(treeUri)`；单文件路径保持 M1/T-0070 行为。
   - `Tree` 来源不取、不释放单文档授权，`canWrite` 与 `holdsReadGrant`
     取自树授权；树内文档失去写权限时沿用现有只读/另存为降级与提示。

5. **最少 UI 接线**
   - “打开文件夹”菜单项与中英双语文案资源。
   - 当前工作区的显示名、只读/不可用状态与重选入口；在 T-0043 文件树落地前
     采用与 T-0069 一致的常驻提示条/状态展示（见 Q-T41-1）。

6. **测试**
   - JVM：`TreePermissions` 的读写/只读/失败回退与校验；`WorkspaceStore`
     跨实例持久化、缺失/损坏/非法值回退、键隔离；`WorkspaceGrantRefs` 的
     前缀匹配、最后一个引用释放、4 条上限与最旧未引用清理；启动恢复决策；
     `DocumentIo` 授权来源（假 `UriGrantApi`）。
   - 仪器（编译通过）：MoreMenu 入口与不可用横幅/重选入口的 Compose 测试；
     无设备时执行记阻塞（Q32）。
   - 既有 JVM/仪器测试不回归。

7. **文档**
   - `architecture.md` §3.6 补充工作区独立 DataStore 与树授权引用计数；
     新增 `platform/workspace/README.md`。
   - `CHANGELOG.md` 记录“打开文件夹”与只读/不可用提示。
   - 更新 `tasks/backlog.md` 中 T-0041 状态与后续任务引用。

### 不包含

- 文件树枚举、`.gitignore` 匹配、排序与分页（T-0042）。
- 文件树 UI、展开/折叠、懒加载、忽略项灰显、文件操作（T-0043/T-0063）。
- 全局搜索及其 UI（T-0046/T-0047）。
- 多工作区、工作区切换器、工作区设置层 `.rcode/settings.toml`（M3）。
- `MANAGE_EXTERNAL_STORAGE`、真实路径模式或 `java.io.File` 访问用户目录。
- 外部变化检测（T-0051）、文件监听、展开状态持久化。
- `androidx.documentfile`、`ignore`、`rcode-workspace` 等 Rust/FFI 改动。
- 新增 Android 权限、依赖或修改 `SessionSnapshot`/草稿格式。
- 权限失效时撤销标签或删除草稿。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - 纯策略类覆盖授权回退/校验、键结构与损坏回退、引用计数与前缀匹配；
  - 跨实例 DataStore 持久化使用临时目录与两个独立 scope；
  - 恢复决策覆盖授权仍在、只读、授权丢失、根不存在。
- **仪器（编译必须通过）**：`./gradlew :app:compileDebugAndroidTestKotlin`
  - MoreMenu “打开文件夹”入口、不可用提示条与重选入口；
  - 无设备时 `connectedDebugAndroidTest` 不执行，记录为阻塞（Q32）。
- **手测（Q32 阻塞）**：真机选择目录、重启恢复、撤销授权后的提示与重选、
  切换工作区后旧标签仍可保存/按只读降级。
- **静态检查**：`./gradlew :app:ktlintCheck`、
  `./gradlew :app:assembleDebug`。
- **基准**：不涉及（本任务不做目录枚举；仅一次根校验查询）。

## 待确认/已确认

- [x] **Q-T41-1 T-0043 之前的工作区入口与状态展示**：
  - 无，UI 接线留给 T-0043。
- [x] **Q-T41-2 工作区 DataStore 的键结构**：
  - 独立文件 `rcode_workspace.preferences_pb`，扁平键
    `workspace_tree_uri`、`workspace_display_name`、
    `workspace_can_write`、`workspace_added_at_millis`、
    `workspace_version=1`；缺键、损坏、类型不匹配回退“无工作区”。
- [x] **Q-T41-3 4 条树授权上限且全部仍被标签引用时**：
  - [x] 不释放仍被引用的授权，保留并记日志（不误伤已打开标签），
    仅清理最旧的未引用授权。
  - [ ] 备选：切换到新工作区时拒绝并提示先关闭旧标签，严格守住 4 条上限。
- [x] **Q-T41-4 新工作区选择的根校验深度**：
  - [x] 校验持久授权后用一次 `DocumentsContract` 查询确认根目录可
    列举且 provider 受支持；不枚举子项（枚举归 T-0042）。
  - [ ] 备选：只校验持久授权，不查询 provider；根目录错误延迟到 T-0042
    展开时提示。
- [x] **Q-T41-5 依赖与范围**：T-0040（ADR-0006）与 T-0048/T-0070 已完成；
  本任务不含 Rust/FFI 与新权限（按 ADR-0006）。

## 验收标准

- [ ] **V1 打开文件夹与授权降级**：`MoreMenu` 能选择目录并取得
  `READ|WRITE`、仅 `READ` 或不可用三种结果；只读工作区 UI 明确显示，
  `canWrite` 与授权一致；不对树内文档取/释放单文档授权。
- [ ] **V2 持久化与恢复**：工作区状态写入独立 DataStore 文件，不写
  `rcode_settings.preferences_pb` 与 `SessionSnapshot`；缺失、损坏、类型
  错误回退“无工作区”且不崩溃；重启后自动恢复工作区状态。
- [ ] **V3 权限失效降级**：启动或切换时树授权缺失、根不存在、provider
  不支持均进入不可用状态，有可见提示与重选入口，不崩溃，不清空标签或草稿。
- [ ] **V4 切换与引用计数**：切换失败不改旧状态；成功后旧树授权无引用立即
  释放、有引用保留到最后一个标签关闭释放；释放使用精确 flags；4 条上限只
  清理最旧未引用授权；关闭标签、失败打开与取消打开均不误伤树授权。
- [ ] **V5 `DocumentIo` 授权来源**：`SingleFile` 行为与 M1/T-0070 一致；
  `Tree(treeUri)` 不取/不释放单文档授权，`canWrite` 与 `holdsReadGrant`
  取自树授权；既有打开、保存与恢复测试不回归。
- [ ] **V6 测试**：新增 JVM 用例全部通过；仪器测试编译通过（设备执行记
  阻塞 Q32）；`./gradlew :app:testDebugUnitTest`、
  `./gradlew :app:ktlintCheck`、`./gradlew :app:assembleDebug`、
  `./gradlew :app:compileDebugAndroidTestKotlin` 通过并贴出实际命令与结果。
- [ ] **V7 文档与范围**：`architecture.md`、`platform/workspace/README.md`、
  `CHANGELOG.md`、`backlog.md` 已更新；未新增权限/依赖，未改 Rust/FFI，
  未修改会话快照与草稿格式。

## 计划

（实现 agent 领取后填写，3–7 步）

1. ...
2. ...

## 阻塞

- 无技术阻塞（依赖 T-0040、T-0048、T-0070 已完成）。
- 无设备（Q32）：仪器测试与真机手测只能编译或记录阻塞，不声称通过。

## 交接记录

- 日期：2026-12-21 14:04
- 分支：`feat/m2-t41-workspace-open`
- 已完成：核对 ADR-0006、T-0048、T-0070、`DocumentIo`、
  `ContentResolverDocumentIo`、`MainActivity`、`MoreMenu` 与 backlog 范围；
  起草本任务单并更新 backlog 链接
- 未完成：-
- 测试结果：-
- 下一步建议：由实现 agent 领取实现
