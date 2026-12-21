# 任务：文件树 UI（抽屉、懒加载与忽略项开关）

- **ID**：T-0043
- **里程碑**：M2（`roadmap.md` §M2）
- **类型**：feat
- **状态**：Review
- **负责人**：deepseek-v4.1-flash-1214
- **分支**：`feat/m2-t43-file-tree-ui`
- **依赖**：T-0042（Reviewed）、Q20、Q22、ADR-0006（Accepted）、Q32
- **涉及模块**：`ui`、`state/workspace`、`platform/workspace`、
  `MainScreen`、资源、测试、文档
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

M2 承诺“文件树（打开文件夹，忽略 `.gitignore` 规则）”。T-0041 已落地
SAF 工作区选择、持久授权、状态持久化与引用计数；T-0042 已提供 Rust
分类器、UniFFI 接口、Kotlin SAF 列举与可复用的惰性枚举会话
`WorkspaceEnumerationSession`，但当前没有文件树界面：`MainScreen` 的
`Menu` 导航按钮仍是空操作，用户只能看到工作区状态横幅，无法浏览或打开
工作区内的文件。

本任务只落地文件树的浏览与打开体验：抽屉入口、目录懒加载、展开/折叠、
忽略项灰显与开关、当前文件高亮与标签联动、刷新和错误/截断提示。文件新建、
重命名、删除、剪贴与粘贴留给 T-0063；全局搜索留给 T-0046/T-0047。

相关目标：G1（原生体验）、G4（可靠保存）、G5（可被 agent 持续开发）。

## 范围

### 包含

1. **抽屉入口与布局**
   - `MainScreen` 的 `TopAppBar` 导航图标（`icons/Menu`，Sidebar）打开
     左侧 `ModalNavigationDrawer`，替换当前空操作；禁用抽屉边缘手势
     （`gesturesEnabled = false`）避免与编辑器手势冲突；遮罩/返回/
     点击文件关闭抽屉。
   - 抽屉头部显示当前工作区名称、只读徽标（`!canWrite`）、刷新按钮、
     “隐藏被忽略项”开关；无工作区时显示提示与“打开文件夹”入口。
   - 工作区不可用时在抽屉内显示原因与重选入口（与
     `WorkspaceUiState.Unavailable` 一致）；移除 T-0041 的常驻
     `WorkspaceBanner` 与横幅重选入口，所有工作区提示只在抽屉内显示。
   - 抽屉不遮挡或移动编辑器内容区；抽屉打开时编辑器保持当前标签状态；
     关闭前的抽屉滚动位置在重新打开时保持。
   - 复用 `icons/` 现有 `File`、`Folder`、`FolderFilled` 等图标，
     不新增依赖；文件夹未展开时使用 `FolderFilled` 图标，展开后使用 `Folder`；
     用户可见文案进中英文 `strings.xml`。
   - 提供 testTag 与无障碍语义（目录/文件描述、展开状态、选中状态、
     只读徽标）。

2. **文件树状态与懒加载**
   - 新增树状态控制器（`state/workspace` 或 `ui`），持有
     `WorkspaceEnumerationSession`；只在 IO 调度器上列举，UI 线程不调用
     SAF；所有协程随 ViewModel/工作区切换取消。
   - 首次打开抽屉且工作区 `Active` 时列举根目录；目录首次展开时按需
     列举子目录，显示占位/加载行，不阻塞滚动与 UI 线程。
   - 每个目录节点维护展开、加载中、错误与截断/深度标记；单个目录失败
     显示错误行与重试，只影响该子树；`truncated`/`depthLimited` 显示
     “仅显示前 N 项/已达深度上限”提示。
   - 展开目录路径集合持久化到工作区 DataStore
     （`rcode_workspace.preferences_pb` 的可选集合键，仅属于当前树 URI；
     切换工作区时清空）；缺失、类型错误或损坏按空集合回退，不破坏
     `workspace_version=1` 记录，不写 `rcode_settings` 与会话快照。
   - 条目列举结果只在内存缓存，已展开目录缓存按 ADR-0006 §7 设有上限
     （50 000 条，可裁剪未展开/最旧目录），不持久化列举结果，不缓存
     文件内容。
   - 工作区切换时取消在途列举、清空内存树状态与持久化展开集合并关闭
     旧 `WorkspaceEnumerationSession`；不可用或 ViewModel 销毁时同样
     取消与释放；取消/过期结果不得覆盖新工作区。
   - 刷新丢弃内存缓存后重新列举根目录与当前展开目录，保留展开路径并
     显示加载/错误行；刷新期间可在进行中取消。

3. **行显示与忽略项**
   - 目录行在前、文件行在后，顺序直接使用 Rust 分类器结果，不在 UI 再
     排序或重新匹配 `.gitignore`。
   - 行缩进反映层级；目录显示展开/折叠指示与 `Folder`/`FolderFilled`
     （或现有 `FolderOpen`），文件显示 `File`/`FileFilled`；超长名称省略。
   - `ignored = true` 的文件/目录默认显示为弱化灰色，“隐藏被忽略项”开关
     默认关闭、打开后过滤忽略项；开关仅会话内有效，重启/切换工作区恢复
     默认，不写 DataStore。
   - `.git` 目录按 T-0042 语义显示但不展开子项；无权限进入的目录不
     额外发起查询。

4. **点击行为与标签联动**
   - 点击目录行切换展开/折叠；点击文件行复用 `MainViewModel.openDocument`
     语义：已打开 URI 激活既有标签；空白未修改未命名标签复用；否则
     新建标签；不替换当前非空白标签。打开文件后关闭抽屉。
   - 文件 URI 由
     `DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)`
     生成并转成 `DocumentKey`；不得使用显示路径或 `java.io.File` 做 I/O；
     树内文档沿用 `GrantSource.Tree` 的授权来源。
   - 当前活动标签的文件按文档 URI 精确匹配，仅高亮已加载且可见的行；
     打开抽屉或切换标签不自动展开祖先、不滚动到活动文件；抽屉保持
     关闭前的滚动位置。
   - 打开失败、只读或保存中沿用既有标签与保存守卫；切换标签后刷新
     当前文件高亮。

5. **测试**
   - JVM：树控制器用假枚举会话/假 lister 覆盖根列举、展开/折叠懒加载、
     并发取消、过期结果丢弃、工作区切换清空与关闭、目录错误隔离与重试、
     截断/深度标记、忽略项过滤开关、缓存上限裁剪、展开集合持久化与
     缺失/损坏回退、刷新重载展开目录、文件 URI 构造与 `openDocument`
     参数、当前文件高亮判断。
   - Compose UI 测试（编译必须通过；有设备时执行）：抽屉打开/关闭与返回键、
     根行显示、目录展开/折叠、文件打开生成/激活标签并关闭抽屉、当前文件
     高亮、忽略项灰显与隐藏开关、错误行重试、只读徽标、刷新、无工作区与
     不可用状态重选入口、抽屉滚动位置保持；移除常驻横幅后的断言更新。
   - 仪器：`./gradlew :app:compileDebugAndroidTestKotlin` 必须通过；
     无设备（Q32）时执行记阻塞，不声称通过。
   - 手测（真机，Q32 阻塞）：在含 10 万文件的目录中展开、滚动与打开不
     阻塞 UI；记录根首屏与单目录展开耗时；重启后恢复展开集合、切换
     工作区清空展开集合；不可用/授权丢失提示仅在抽屉内；软键盘、横竖屏
     与切换标签下抽屉与编辑器状态正常。
   - 静态检查：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
     :app:assembleDebug`；不得降低检查级别。

6. **文档**
   - 更新 `ui/README.md`（抽屉与文件树组件）、`state/workspace/README.md`
     （树状态控制器、缓存与取消）与 `platform/workspace/README.md`
     （展开集合持久化键与损坏回退）；必要时更新 `architecture.md` §3.6。
   - 更新 `CHANGELOG.md`：用户可见的“文件树抽屉、忽略项灰显/隐藏开关、
     只读徽标、当前文件高亮”及常驻横幅改为抽屉内提示。
   - 更新 `backlog.md` 的 T-0043 条目与交接记录；不修改 ADR-0006 决定。

### 不包含

- 文件新建/重命名/删除/移动/剪贴/粘贴与长按菜单（T-0063）。
- 当前文件查找/替换、全局搜索及其 UI（T-0045/T-0046/T-0047）。
- 外部文件变化检测、文件监听与自动刷新（T-0051）；只做手动刷新。
- 多工作区、工作区切换器、工作区设置层、条目列举结果或忽略项开关的
  跨进程持久化（展开路径集合除外，见“包含”）。
- 文件排序选项、过滤语法、书签、拖放排序、符号链接支持。
- 读取文件内容做预览、缩略图、二进制识别（打开仍走 M1 流程）。
- 新增 Rust/FFI、`rcode-workspace` 语义修改、`ignore` 匹配改动。
- 新增依赖、`androidx.documentfile`、新权限或 `java.io.File` 访问。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - 树控制器与存储：懒加载、展开折叠、取消/关闭、过期结果、错误重试、
    截断、深度上限、忽略项过滤、缓存裁剪、展开集合持久化/损坏回退、
    刷新展开目录、工作区切换清空、文件打开参数、当前高亮。
  - 使用假 `DirectoryLister`/假分类器或可控假会话，不依赖设备与 SAF。
- **Compose UI**：`./gradlew :app:compileDebugAndroidTestKotlin`，有设备时
  `./gradlew :app:connectedDebugAndroidTest` 运行文件树抽屉用例；无设备
  时记录阻塞（Q32）。
- **手测（Q32 阻塞）**：真机选择工作区后逐项验证抽屉、展开、滚动、打开、
  当前离线、只读/不可用/错误降级；重启恢复展开、切换清空展开；10 万文件
  目录记录等待与不阻塞 UI。
- **静态检查**：`./gradlew :app:ktlintCheck`、`./gradlew :app:assembleDebug`。
- **基准**：本任务不新增 Rust 基准；性能以 JVM 假 lister 的调用次数断言与
  真机手测记录为准，不声称达成 T-0042 的 300 ms 设备目标。

## 待确认/已确认

- [x] **Q-T43-1 抽屉形态与手势**：
  - 左侧 `ModalNavigationDrawer`，由 `TopAppBar` 的 `Menu` (Sidebar)
    按钮打开，遮罩/返回/点击文件关闭；禁用抽屉边缘手势
    （`gesturesEnabled = false`），避免与编辑器滚动/选区手势冲突。
- [x] **Q-T43-2 点击文件打开到哪个标签**：
  - 复用现有 `openDocument` 语义——已打开 URI 激活原标签；
    空白未修改未命名标签复用；否则追加新标签；不替换当前非空白标签。
    手机打开文件后关闭抽屉。
- [x] **Q-T43-3 忽略项默认显示与开关状态**：
  - 默认显示忽略项并灰显，“隐藏被忽略项”开关默认关闭；
    开关仅会话内有效，重启/切换工作区恢复默认，不写 DataStore。
- [x] **Q-T43-4 展开状态与刷新语义**：
  - 把展开集合持久化到 DataStore，切换工作区清空；
    刷新丢弃缓存后重新列举根目录与当前展开目录，保留展开路径并显示
    加载/错误行，可在进行中取消。
- [x] **Q-T43-5 当前文件高亮与自动定位**：
  - 仅对已加载且可见的行按文档 URI 精确匹配高亮；
    打开抽屉/切换标签不自动展开祖先或滚动到活动文件，保持关闭前的滚动位置。
- [x] **Q-T43-6 只读/不可用/错误提示位置**：
  - 抽屉头部显示名称、只读徽标与工作区错误；移除 T-0041 的常驻横幅
    与重选入口，所有提示只在抽屉内显示；单目录错误与截断/深度提示只在对应树节点行内显示。
- [x] **Q-T43-7 无设备时的验证口径（Q32）**：
  - JVM 假 lister/控制器测试 + Compose 测试仅编译；真机
    10 万文件展开/滚动/耗时与仪器执行记阻塞，不声称通过。

## 验收标准

- [x] **V1 抽屉与工作区入口**：`Menu` 按钮或遮罩/返回/点击文件关闭抽屉，
  边缘手势禁用；头部显示工作区名称、只读徽标、刷新与“隐藏被忽略项”
  开关；无工作区和不可用状态在抽屉内有提示与重选/打开文件夹入口；
  T-0041 常驻横幅已移除，不遮挡编辑器。
- [x] **V2 懒加载文件树**：根目录与子目录按需列举，目录展开/折叠、文件
  图标与层级缩进、超长名省略、排序沿用分类器；忽略项默认灰显，开关
  默认关闭且仅会话内有效；截断/深度/错误行与重试可用。
- [x] **V3 线程与取消约束**：所有 SAF 列举只在 IO 调度器；UI 线程无枚举
  调用；展开/滚动不等待 binder（先显示加载行）；工作区切换/关闭/刷新
  取消旧任务且过期结果不覆盖新状态；条目缓存有上限。
- [x] **V4 打开与标签联动**：点击文件生成树文档 URI 并走 `openDocument`；
  已打开文件激活原标签、空白标签复用/新标签符合 Q-T43-2；点击文件后
  抽屉关闭；当前标签仅高亮已加载可见行，不自动展开/滚动且保持滚动
  位置；打开失败不破坏当前标签。
- [x] **V5 刷新、持久化与降级**：展开路径集合跨进程恢复、切换工作区
  清空、缺失/损坏回退空集合；刷新重载根目录与当前展开目录并保留
  展开状态；只读工作区不提供写入入口；不可用/授权丢失只在抽屉内显示
  原因与重选入口且不清空标签；单个目录失败不终止其他目录。
- [x] **V6 测试**：新增 JVM 用例全部通过；Compose UI 测试编译通过，
  有设备时执行（无设备按 Q32 记阻塞）；移除横幅后的既有工作区入口
  断言已更新且不回归；
  `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug`
  与 `./gradlew :app:compileDebugAndroidTestKotlin` 贴出实际命令与结果。
- [x] **V7 文档与范围**：`ui/README.md`、`state/workspace/README.md`、
  `platform/workspace/README.md`、`CHANGELOG.md`、`backlog.md`
  （必要时 `architecture.md`）已更新；未新增依赖/权限，未改 Rust/FFI，
  未实现 T-0063 文件操作。

## 计划

（实现 agent 领取后补充细节，保持 3–7 步）

1. 在 `state/workspace` 新增文件树状态控制器：接入
   `WorkspaceEnumerationSession`，实现懒加载、展开/折叠、取消、错误隔离、
   截断/深度标记、忽略项过滤、缓存上限、刷新与展开集合持久化；先写
   JVM 假 lister 与 `WorkspaceStore` 测试。
2. 在 `ui` 实现文件树抽屉与行组件：工作区头部/只读徽标/工作区错误/
   刷新/开关，目录与文件图标、缩进、当前文件高亮、抽屉滚动位置、
   testTag 与无障碍语义；移除 `WorkspaceBanner`，接入 `MainScreen` 与
   TopAppBar 导航按钮。
3. 接线点击行为：目录展开/折叠；文件 URI 构造、调用 `openDocument` 并
   关闭抽屉；工作区切换/不可用/关闭时清空状态、展开集合并释放会话；
   中英文案资源。
4. 补 JVM 与 Compose UI 测试，修正受影响既有测试；无设备项按 Q32 记录。
5. 运行 `./gradlew :app:testDebugUnitTest :app:ktlintCheck
   :app:assembleDebug` 与 `:app:compileDebugAndroidTestKotlin`，记录结果。
6. 更新 `ui/README.md`、`state/workspace/README.md`、
   `platform/workspace/README.md`、`CHANGELOG.md`、`architecture.md`
   （如需）与 `backlog.md`，填写交接记录。

## 阻塞

- 无阻塞。
- 无设备（Q32）：Compose/仪器测试只能编译，真机手测与性能记录记阻塞，
  不声称通过。

## 交接记录

- 日期：2026-12-21 19:28
- 分支：`feat/m2-t43-file-tree-ui`
- 已完成：-
- 未完成：实现未开始
- 测试结果：-
- 下一步建议：由实现 agent 领取

### 实现轮次（2026-12-21 20:05）

- 日期：2026-12-21 20:05
- 分支：`feat/m2-t43-file-tree-ui`
- 最后提交：`c4c18e1`
- 已完成：
  - `state/workspace` 新增 `WorkspaceTreeSource`、`FileTreeState`、
    `FileTreeController`：首次打开抽屉列根目录、展开懒加载子目录、
    失败按目录隔离与重试、截断/深度提示、忽略过滤仅会话内、50 000
    条内存缓存裁剪、刷新重建会话并恢复展开目录、取消在途任务、
    工作区切换/不可用/`close()` 关闭旧会话，展开路径集合持久化到
    `rcode_workspace.preferences_pb` 的 `workspace_expanded_paths`（切换
    清空、缺失/类型错误回退空集合并保持 `workspace_version=1`）。
  - `MainViewModel` 注入树会话工厂与树文档 URI 构造器，新增抽屉/树
    操作与 `openTreeDocument`（走 `openDocument`、树授权来源）；当前
    标签 URI 通过 `tabs`/`activeTabId` 同步到控制器做精确高亮。
  - `ui/WorkspaceDrawer.kt` + `MainScreen` 改为
    `ModalNavigationDrawer(gesturesEnabled = false)`：头部名称/只读徽标/
    刷新取消/隐藏忽略开关、无工作区与不可用入口、目录/文件行、加载/
    错误重试/截断/深度行、无障碍语义与 testTag；移除常驻
    `WorkspaceBanner` 与其重选入口，工作区提示仅在抽屉内显示。
  - `MainActivity` 接线 `ContentResolverDirectoryLister`、
    `ContentResolverWorkspaceDocumentReader`、`UniffiWorkspaceClassifier`
    与 `WorkspaceEnumerationSession`；中英文字符串补齐。
  - 测试：JVM 新增 `FileTreeControllerTest`、
    `MainViewModelFileTreeTest`、`WorkspaceStoreTest` 展开集合用例；
    Compose 新增 `WorkspaceDrawerInstrumentedTest` 并更新
    `WorkspaceBannerInstrumentedTest` 为抽屉断言。
  - 文档：`ui/README.md`、`state/workspace/README.md`、
    `platform/workspace/README.md`、`architecture.md` §3.6、
    `CHANGELOG.md`、`backlog.md`。
- 未完成（Q32 阻塞，不声称通过）：
  - 真机手测（10 万文件展开/滚动/耗时、重启恢复展开、切换清空、
    不可用提示、软键盘/横竖屏/切换标签）。
  - `./gradlew :app:connectedDebugAndroidTest` 仪器执行。
- 测试结果：
  - 命令：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
    :app:assembleDebug :app:compileDebugAndroidTestKotlin`
  - 结果：`BUILD SUCCESSFUL`（63 tasks；JVM 663 个用例通过；
    ktlint、debug APK 打包与 androidTest Kotlin 编译通过）。
  - 未运行：`connectedDebugAndroidTest` 与真机手测（无设备，Q32）。
- 下一步建议：审查 diff；有设备后按 Q32 执行手测与仪器测试。
