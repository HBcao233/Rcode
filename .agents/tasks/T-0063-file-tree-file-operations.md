# 任务：文件树新建、重命名、删除、剪切/粘贴与关闭文件夹

- **ID**：T-0063
- **里程碑**：M2（`roadmap.md` §M2）
- **类型**：feat
- **状态**：Reviewed
- **负责人**：deepseek-v4.1-flash-1214（2026-12-22 16:32 领取）
- **分支**：`feat/m2-t63-file-tree-file-operations`
- **依赖**：T-0043（Reviewed：文件树抽屉、长按菜单落点与行状态）、
  T-0041（Reviewed：工作区授权与持久化）、T-0042（Reviewed：树枚举与
  分类器）、ADR-0006（Accepted §6 文件操作与降级）、Q20、Q32；
  `backlog.md` §4.2 的 T-0063 条目
- **涉及模块**：`platform/workspace`、`state/workspace`、
  `state`（文件操作与标签联动）、`ui/sidebar`、`ui/MainScreen`、
  资源、测试、文档
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

M2 承诺“文件树（打开文件夹，忽略 `.gitignore` 规则）”。Q20 已确认
文件树能力边界为浏览 / 打开 / 新建 / 重命名 / 删除 / 移动。T-0041
已落地工作区选择、树授权与持久化；T-0042 已落地 `rcode-workspace`
分类器与 Kotlin 枚举会话；T-0043 已落地文件树抽屉、懒加载、展开/
折叠、忽略项开关、刷新与当前文件高亮，但没有文件操作。

现状（以代码为准）：

- `ui/sidebar/WorkspaceTab.kt` 的目录/文件/根目录行只有点击行为
  （展开/折叠或打开文件），没有长按菜单；`FileTreeController`
  只有列举、展开/折叠、刷新与展开集合持久化，没有变更后的按目录
  失效/重载入口。
- `platform/workspace` 只有 `DirectoryLister` 与
  `WorkspaceDocumentReader`（仅用于读取忽略源），没有
  `DocumentsContract.createDocument`/`renameDocument`/`deleteDocument`/
  `moveDocument` 的封装，也没有文件流复制/删除的实现。
- `WorkspaceStore.clear()` 已存在但 `MainViewModel` 没有“关闭文件夹”
  入口；`WorkspaceGrantRefs` 已按打开标签的前缀引用保留旧树授权。
- 标签关闭已有 `requestCloseTab`/`closeTab` 与脏标签 Save/Discard/
  Cancel 状态机（ADR-0005 §2）；草稿主键是持久化 `tabId`；当前
  保存句柄 `DocumentSession.document` 绑定旧 URI。
- 工作区只读时 ADR-0006 §8 要求禁用新建/重命名/删除/移动并说明
  原因；ADR-0006 §6 要求删除前确认、provider 不支持操作时捕获异常并
  降级、不能把异常漏到 UI。删除打开文档的标签处理按已确认的
  Q-T63-4（转为 dirty 草稿），不按 ADR-0006 §6 的旧措辞关闭标签。

相关目标：G1（原生体验）、G4（可靠保存）、G5（可被 agent 持续开发）。

## 范围

### 包含

1. **平台层文件变更接口（`platform/workspace`）**
   - 新增窄接口（名称可调，如 `WorkspaceFileOperations`）与基于
     `ContentResolver` + `DocumentsContract` 的实现：在指定父目录
     创建文件/文件夹、重命名、删除、移动、复制文件字节（流式、
     分块、可取消）。
   - 目录文档 ID 从 `DocumentsContract.getTreeDocumentId(treeUri)`
     取得；目标父 URI 与文档 URI 用
     `buildChildDocumentsUriUsingTree` / `buildDocumentUriUsingTree`
     构造；禁止用显示路径、`java.io.File` 或 `documentPath()` 做 I/O。
   - 新建文件使用 `DocumentsContract.createDocument`（默认
     `text/plain`；可扩展名无关，语言提示由标签名决定），新建
     文件夹使用 `MIME_TYPE_DIR`；新建文件自动打开标签且不写入文件
     内容；新建文件夹不打开标签、不自动展开目标文件夹。
   - 所有调用只在传入的 IO 调度器执行（含复制流、递归遍历与删除），
     协程取消传播；捕获 provider 异常/null/false 并映射为有类型的
     操作错误（NotFound / PermissionDenied / UnsupportedProvider /
     Io，或复用 `TreeError` 风格类型），不把平台异常漏到 UI。
   - provider 能力降级按 Q-T63-6：`renameDocument`/`moveDocument`
     不支持时文件走“复制副本 + 删除原文件”，文件夹递归复制后删除
     原目录；任何失败都不得破坏原条目或留下未提示的半成品。
   - 不新增权限、不引入 `androidx.documentfile`、不改 Rust/FFI。

2. **状态层：剪贴板、操作协调与树失效（`state/workspace`）**
   - 仅在内存中保存单个工作区剪贴板条目（复制/剪切来源的树 URI、
     文档 ID、相对路径、名称、文件/文件夹类型），不写系统剪贴板、
     不持久化；工作区切换/关闭、枚举会话关闭与进程结束清空。
   - 文件操作串行化：同一时刻只允许一个新建/重命名/删除/粘贴/
     复制操作；操作进行中拒绝重复触发；工作区切换、关闭或
     ViewModel 销毁时取消在途任务并丢弃过期结果，旧结果不得写回
     新工作区状态。
   - 递归复制/删除只在 IO 调度器流式执行、可取消，并受树深度与
     条目上限约束：失败时尽力清理半成品并保留原条目。
   - 变更成功后只失效/重载受影响目录（源父目录、目标父目录与必要
     的已加载祖先），保留其他目录的缓存与展开状态；删除/重命名/
     移动文件夹时移除其子树路径的展开记录并持久化到
     `WorkspaceStore`（`workspace_expanded_paths`），目标文件夹不自动
     展开；受影响的已加载目录重载失败时沿用现有错误行与重试。
   - 更新当前活动标签 URI 后同步 `FileTreeState` 的当前文件高亮；
     单目录缓存上限与 50 000 条内存上限保持不变。
   - 扩展 `MainViewModel` 的入口与状态：选择菜单目标、新建/重命名/
     删除/粘贴/剪贴板/关闭文件夹，以及一次性的操作结果/失败提示
     （文案经资源文件，不把异常字符串直接展示给用户）。

3. **UI：长按菜单、对话框与只读/错误状态（`ui/sidebar`、`ui/MainScreen`）**
   - 文件行、文件夹行、根目录行支持长按菜单（保留原有单击行为）：
     文件行为“复制/剪切/重命名/删除”；文件夹行为“粘贴/复制/剪切/
     创建新文件/创建新文件夹/重命名/删除”；根目录行为“创建新文件/
     创建新文件夹/粘贴/关闭文件夹”。粘贴项在剪贴板为空时禁用
     （按 Q-T63-1）。
   - 新建文件/新建文件夹/重命名使用名称输入对话框（`AlertDialog` +
     `OutlinedTextField`，`rememberSaveable` 保存草稿，旋转不丢），
     校验与重名规则按 Q-T63-3，错误内联显示；确认后才发起操作。
   - 删除始终先弹确认对话框（文件夹需说明会删除其内容）；取消不
     执行任何标签关闭或文件操作。
   - 只读工作区（`canWrite=false`）或不可用工作区：新建/重命名/
     删除/粘贴/剪切移动入口禁用并显示原因（复制可保留），根目录
     “关闭文件夹”仍可用；操作进行中禁用重复触发。
   - 操作失败与降级提示在抽屉内/界面可见位置显示（不崩溃、不静默
     失败）；新增文案进中英文 `strings.xml`，不得硬编码；补齐
     `testTag` 与无障碍语义（菜单项、对话框、输入框、确认/取消、
     错误与操作进行中状态）。

4. **标签与草稿联动（按 Q-T63-4/Q-T63-5）**
   - 删除文件/删除文件夹时不关闭受影响标签，而是转为 dirty 草稿。
   - 重命名或移动仍打开的文件：更新该标签的 `documentKey`、
     `displayName`、`path` 与保存句柄（重新取得新 URI 的
     `SavableDocument`，不得继续写旧 URI），保留文本、dirty、撤销
     历史、选区、滚动与草稿槽位；刷新标题/标签/草稿与会话快照。
   - 重命名/移动文件夹前，只按 ADR-0005 §2 关闭已确认位于该文件夹
     子树内的标签（按树文档相对路径判定；无法判定的标签改为提示或
     按不可用处理），其余同树标签保留；脏标签 Save/Discard/Cancel，
     取消或保存失败则中止文件操作；关闭最后一个标签仍自动补
     `untitled.txt`。
   - 新建文件自动打开标签（不写入文件内容）；新建文件夹不自动展开
     目标文件夹；复制不影响任何打开标签；未受影响的标签、草稿、
     会话快照与设置保持不变。
   - 删除失败时已打开标签与草稿保持不变；重命名/移动失败时，已关闭
     的受影响标签保持关闭并显示失败原因，不恢复旧 URI 标签；原文件/
     目录保持可用。

5. **根目录“关闭文件夹”（按 Q-T63-7）**
   - 清空 `WorkspaceStore`（含展开集合）、取消树列举并关闭枚举会话、
     清空 `FileTreeController` 状态与剪贴板、发布
     `WorkspaceUiState.None`；不关闭标签，不写设置或会话快照。
   - 已打开标签转为 dirty 草稿；旧树授权释放（释放失败只记日志不
     崩溃）。不可用状态也允许关闭。
   - 关闭后重新选择同一/其他文件夹从干净状态开始，不残留旧展开
     路径、行或当前文件高亮。

6. **测试**
   - JVM（`./gradlew :app:testDebugUnitTest`）：
     - 平台操作映射：内部 seam 注入假 provider，覆盖
       create/rename/delete/move/复制成功，返回 null/false 与各
       provider 异常映射，复制/删除流式取消与半成品清理，降级
       复制+删除。
     - 状态层：剪贴板复制/剪切/粘贴（同目录剪切 no-op、成功后剪切
       清空/复制保留、切换工作区/关闭清空）、操作串行与取消、树
       受影响目录重载/展开路径裁剪/缓存上限、重名与名称校验、
       只读 gating、关闭文件夹状态。
     - `MainViewModel` 标签联动：删除打开文件/文件夹转为 dirty 草稿；
       重命名/移动文件夹走受影响标签的脏标签三选与保存失败/取消
       中止；重命名/移动打开文件更新 URI/名称/保存句柄且保留
       dirty/撤销/草稿；关闭文件夹保留标签并转为 dirty 草稿、正确
       清理与释放授权。
   - Compose UI 测试（`./gradlew :app:compileDebugAndroidTestKotlin`
     必须通过；有设备时执行，无设备按 Q32 记阻塞，不声称通过）：
     文件/文件夹/根目录长按菜单条目与禁用态、粘贴项显隐、名称
     对话框校验/取消/确认、删除确认/取消、只读与操作中状态、错误
     提示、关闭文件夹回到无工作区、单击打开/展开/折叠不回归。
   - 手测（真机，Q32 阻塞）：文件与文件夹的创建/重命名/删除/复制/
     剪切/粘贴；含打开标签与脏标签的删除/移动；只读工作区；provider
     不支持时的降级提示；关闭文件夹后旧标签保存与授权；10 万文件
     目录下操作不阻塞 UI。
   - 静态检查：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
     :app:assembleDebug :app:compileDebugAndroidTestKotlin`；未改
     Rust/FFI 时不涉及 `cargo` 检查；不得降低检查级别。
   - 既有测试不回归（文件树抽屉、标签关闭、草稿/会话恢复、保存）。

7. **文档**
   - 更新 `platform/workspace/README.md`（文件变更接口、错误映射与
     provider 降级）、`state/workspace/README.md`（剪贴板、操作串行、
     失效/重载与取消）、`ui/README.md`（长按菜单/对话框/testTag）、
     `architecture.md` §3.6（文件操作与标签联动）、`CHANGELOG.md`
     （用户可见的文件树文件操作与关闭文件夹）。
   - 更新 `backlog.md` 的 T-0063 条目状态与交接记录；如实现需要改变
     ADR-0006 的访问模型或降级规则，先请求人类批准，不自行修改
     Accepted ADR。

### 不包含

- 当前文件查找/替换、全局搜索及其 UI（T-0044/T-0045/T-0046/T-0047）。
- 外部文件变化检测、文件监听、自动刷新（T-0051）；文件操作后只
  刷新受影响目录。
- 文件对比（T-0061）、最近打开（T-0053）、多工作区、工作区切换器、
  工作区设置层。
- 多选/批量操作、拖放移动与排序、书签、压缩/解压、预览/缩略图、
  文件内容搜索、二进制编辑、文件回收站/操作撤销、符号链接。
- 编辑器内的编码/换行转换、另存为格式切换（T-0054）。
- 新增依赖、`androidx.documentfile`、新的存储权限、`java.io.File`
  访问用户目录、Rust/FFI 修改、`rcode-workspace` 分类语义改动。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - 平台操作映射与降级、流复制取消/清理、名称校验与重名；
  - 剪贴板生命周期、操作串行/取消、树重载与展开路径裁剪、只读；
  - `MainViewModel` 与标签/草稿/授权联动（使用现有假
    `DocumentIo`/假会话/假 `WorkspaceStore`/假枚举会话）。
- **Compose UI**：`./gradlew :app:compileDebugAndroidTestKotlin`，
  有设备时 `./gradlew :app:connectedDebugAndroidTest`；无设备时记录
  阻塞（Q32）。
- **手测（Q32 阻塞）**：真机工作区逐项验证菜单、对话框、只读、
  降级、打开标签联动、关闭文件夹与性能手感。
- **静态检查**：`./gradlew :app:ktlintCheck`、
  `./gradlew :app:assembleDebug`。
- **基准**：本任务不新增 Rust 基准；要求大目录下操作不阻塞 UI
  线程，手测记录耗时即可，不声称达成新的性能门槛。

## 待确认/已确认

- [x] **Q-T63-1 长按菜单条目与粘贴入口**：
  - 已确认：文件行菜单为“复制/剪切/重命名/删除”；文件夹行菜单为
    “粘贴/复制/剪切/创建新文件/创建新文件夹/重命名/删除”；根目录行
    菜单为“创建新文件/创建新文件夹/粘贴/关闭文件夹”。粘贴只在
    文件夹/根目录菜单出现，剪贴板为空时禁用。

- [x] **Q-T63-2 剪贴板模型与复制/移动范围**：
  - 已确认：仅应用内工作区剪贴板（单个条目、不写系统剪贴板、不持久化，
    切换/关闭工作区或进程结束清空）；复制/剪切支持文件与文件夹；
    粘贴到文件夹/根目录：复制为创建副本（文件夹递归复制），剪切为
    移动（优先 `moveDocument`）；复制成功后剪贴板保留，剪切成功后
    清空；同目录剪切粘贴为 no-op。递归复制/删除只在 IO 调度器流式
    执行、可取消、受树深度与条目上限约束，失败尽力清理半成品并
    保留原条目。

- [x] **Q-T63-3 名称校验与重名处理**：
  - 已确认：复用 T-0062 名称规则（trim、非空、拒绝 `/` `\` `:`、
    ≤255 字符且 ≤4 KiB UTF-8，另拒绝 `.`/`..`）
  - 新建文件时目标目录已有同名条目（大小写敏感比较）时拒绝并在对话框内
    显示内联错误，不自动改名；provider 仍拒绝时按操作错误提示。
  - 粘贴时如果重名自动追加 ` (1)`/` (2)`...

- [x] **Q-T63-4 文件操作与已打开标签/草稿的联动**：
  - 已确认：新建文件自动打开标签，新建文件夹不自动展开目标文件夹。
  - 重命名或移动文件时，若其 URI 在标签中打开，用返回的新 URI 更新
    该标签的 `documentKey`/`displayName`/`path` 与保存句柄，保留文本、
    dirty、撤销历史、选区、滚动与草稿槽位（草稿主键仍是 `tabId`）
  - 删除文件/删除文件夹时不关闭受影响标签，而是转为 dirty 草稿。

- [x] **Q-T63-5 文件夹操作影响的打开标签范围**：
  - 已确认：仅关闭已确认位于该文件夹子树内的标签（需为树文档记录
    相对路径；无法判定的标签改为提示或按不可用处理），其余同树
    标签保留。

- [x] **Q-T63-6 provider 不支持时的降级**：
  - 已确认：按 ADR-0006 §6 捕获 `UnsupportedOperationException`/
    `SecurityException`/`FileNotFoundException`/`IllegalArgumentException`
    与返回 null/false，映射为可读错误，不向 UI 抛异常。创建失败
    直接报错且不改原条目；`renameDocument`/`moveDocument` 不支持时
    对文件“复制新名副本 + 删除原文件”，对文件夹递归复制后删除原
    目录（删除失败保留副本并提示）；非空文件夹删除失败也走递归
    删除；复制/递归删除均可取消并报告部分完成状态。

- [x] **Q-T63-7 根目录“关闭文件夹”的语义**：
  - 已确认：立即执行、不弹确认（不删除文件、不关闭标签）：取消树任务
    并关闭枚举会话、清空 `FileTreeController` 状态与持久化展开集合、
    调用 `WorkspaceStore.clear()`、发布 `WorkspaceUiState.None`
  - 已打开标签转为 dirty 草稿，旧树授权释放
  - 不可用状态也允许关闭
  - 不改设置或会话快照

## 验收标准

- [x] **V1 平台层边界**：新增的文件变更接口只使用
  `DocumentsContract`/`ContentResolver`，所有操作在 IO 调度器执行；
  无 `java.io.File`/显示路径做 I/O、无新权限/依赖、无 Rust/FFI 改动；
  异常/null/false 全部映射为类型化错误且不泄漏到 UI。
- [x] **V2 菜单与对话框**：文件/文件夹/根目录长按菜单符合 Q-T63-1；
  单击行为不变；新建/重命名对话框可旋转保存草稿、按 Q-T63-3 校验并
  内联报错；删除始终确认；只读与操作中状态禁用对应入口；文案全部
  资源化且中英文齐备、testTag 与无障碍语义完整。
- [x] **V3 新建/重命名/删除/移动/复制**：文件与文件夹的创建、重命名、
  删除、剪切（移动）、复制（粘贴）按 Q-T63-2/6 成功完成；成功后只
  刷新受影响目录并正确裁剪/保留展开路径与缓存，新建文件自动打开
  标签、新建文件夹不自动展开；失败时原条目不受破坏并显示可读错误。
- [x] **V4 剪贴板**：内存单条目剪贴板支持复制/剪切/粘贴；复制保留、
  剪切成功后清空；同目录剪切粘贴 no-op；切换/关闭工作区后清空；
  不写系统剪贴板、不持久化。
- [x] **V5 标签与草稿联动**：删除打开文件/文件夹不关闭标签而转为
  dirty 草稿；重命名/移动文件夹只关闭已确认位于子树内的标签（走
  ADR-0005 §2，取消或保存失败中止操作）；重命名/移动仍打开文件更新
  URI/名称/保存句柄且保留内容、dirty、撤销、选区、滚动与草稿；未
  受影响标签/草稿/快照不变。
- [x] **V6 关闭文件夹**：根目录“关闭文件夹”按 Q-T63-7 清空工作区与
  树状态、取消任务，不关闭标签并将已打开标签转为 dirty 草稿，释放
  旧树授权；关闭后重新打开文件夹无旧展开路径/旧行/高亮残留。
- [x] **V7 降级与并发**：provider 不支持/抛异常/null/false 时按
  Q-T63-6 降级并提示；操作串行且可取消；工作区切换/关闭期间的在途
  结果不写回新状态；复制/递归删除清理半成品；大目录操作不阻塞 UI
  线程。
- [x] **V8 测试与文档**：新增/更新 JVM 与 Compose UI 测试通过（仪器
  编译通过，设备执行按 Q32 记阻塞不声称通过）；
  `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug
  :app:compileDebugAndroidTestKotlin` 贴出实际命令与结果；
  `platform/workspace/README.md`、`state/workspace/README.md`、
  `ui/README.md`、`architecture.md`、`CHANGELOG.md`、`backlog.md` 已更新。

## 计划

1. 平台层：`platform/workspace` 新增文件变更接口与 `ContentResolver`
   实现（创建/重命名/删除/移动/流式复制、类型化错误与 provider 降级），
   补 JVM 假 provider 测试。
2. 状态层：`state/workspace` 增加内存剪贴板、操作协调/串行/取消与
   `FileTreeController` 受影响目录失效/重载、展开路径裁剪和关闭清空；
   补控制器测试。
3. 标签联动：扩展 `MainViewModel` 文件操作入口，处理新建自动打开、
   删除/关闭文件夹转 dirty 草稿、重命名/移动更新 URI/句柄与受影响
   标签关闭，以及只读/错误提示状态；补 `MainViewModel` JVM 测试。
4. UI：`WorkspaceTab` 长按菜单/名称与删除对话框/只读禁用/错误提示，
   `MainScreen` 接线与中英文资源、testTag/无障碍语义；补 UI 测试。
5. 更新文档（模块 README、architecture、CHANGELOG、backlog）并运行
   全部 JVM/静态检查/编译与既有测试回归。

## 阻塞

- 无技术阻塞。
- 无设备（Q32）：仪器测试只能编译、真机手测与性能记录记阻塞，不
  声称通过。

## 交接记录

- 日期：2026-12-22 16:58
- 分支与提交：`feat/m2-t63-file-tree-file-operations` @ `6426460`
- 已完成：
  - 任务单按已确认 Q-T63-1 至 Q-T63-7 修订（新建文件自动开标签、
    删除转 dirty 草稿、文件夹操作仅关闭已确认子树标签、根菜单
    顺序、关闭文件夹转草稿并释放旧树授权），补计划与领取记录
    （`5a790d1`）。
  - `platform/workspace` 新增 `WorkspaceFileOperations` /
    `ContentResolverWorkspaceFileOperations`（`DocumentsContract`
    创建/重命名/删除/移动、流式递归复制、复制+删除降级、递归
    删除、类型化错误、取消清理半成品）及 JVM 假 provider 测试。
  - `state/workspace` 新增内存单条剪贴板、粘贴重名后缀与名称校验、
    `FileTreeController` 按目录失效/重载、子树展开路径裁剪与操作
    状态发布；`FileTreeState`/`FileTreeRow` 带根/父文档 ID。
  - `MainViewModel` 文件操作串行化/取消、新建文件自动打开、删除/
    关闭文件夹转 dirty 草稿、重命名/移动打开文件更新 URI/名称/
    保存句柄与草稿元数据、文件夹操作按相对路径关闭受影响标签
    （脏标签三选，取消/保存失败中止）、关闭文件夹清空存储并释放
   旧树授权；`DocumentSession` 记录 `treeRelativePath`。
  - `WorkspaceTab`/`MainScreen` 长按菜单、名称/删除对话框、只读原因
    与禁用、错误/成功提示、中英文资源与 testTag/无障碍语义；
    `WorkspaceDrawerInstrumentedTest` 新增 4 个 Compose UI 用例（仅
   编译，未在设备运行）。
  - 文档：`platform/workspace/README.md`、`state/workspace/README.md`、
    `ui/README.md`、`architecture.md` §3.6、`CHANGELOG.md`、`backlog.md`。
  - 新增 JVM 测试：`WorkspaceFileOperationsTest`（11 例）、
    `FileTreeMutationTest`（5 例）、`MainViewModelFileOpsTest`（11 例）。
- 未完成：真机手测（菜单/对话框/降级/含打开标签的删除与移动/
  只读/关闭文件夹授权/大目录手感）与 `connectedDebugAndroidTest`
  按 Q32 阻塞。
- 测试结果：
  - `./gradlew :app:testDebugUnitTest :app:ktlintCheck`
    与 `:app:assembleDebug :app:compileDebugAndroidTestKotlin` →
    BUILD SUCCESSFUL；JVM 共 693 tests / 0 failures / 0 errors；
    ktlint、assembleDebug、AndroidTest 编译均通过。
  - 未改 Rust/FFI，未运行 cargo 检查；无设备，未运行仪器测试。
- 下一步建议：审查实现；有设备后执行
  `./gradlew :app:connectedDebugAndroidTest` 与任务单手测清单，重点
  验证 provider 降级（`moveDocument`/`renameDocument` 不支持）与
  文件夹重命名/移动时的脏标签三选。
