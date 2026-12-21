# 任务：文件树 UI（抽屉、懒加载与忽略项开关）

- **ID**：T-0043
- **里程碑**：M2（`roadmap.md` §M2）
- **类型**：feat
- **状态**：Ready
- **负责人**：未领取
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
   - `MainScreen` 的 `TopAppBar` 导航图标（`icons/Menu`）打开左侧
     `ModalNavigationDrawer`，替换当前空操作；返回或点遮罩关闭抽屉。
   - 抽屉头部显示当前工作区名称、只读徽标（`!canWrite`）、刷新按钮、
     “隐藏被忽略项”开关；无工作区时显示提示与“打开文件夹”入口。
   - 工作区不可用时显示原因与重选入口（与 T-0041 的
     `WorkspaceUiState.Unavailable` 一致）；现有常驻横幅是否保留按
     Q-T43-6 结论执行。
   - 抽屉不遮挡或移动编辑器内容区；抽屉打开时编辑器保持当前标签状态。
   - 复用 `icons/` 现有 `File`、`FileFilled`、`Folder`、`FolderFilled`
     等图标，不新增依赖；用户可见文案进中英文 `strings.xml`。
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
   - 已展开目录的条目缓存按 ADR-0006 §7 设有上限（50 000 条，可裁剪
     未展开/最旧目录），不持久化列举结果，不缓存文件内容。
   - 工作区切换、不可用或会话关闭时取消在途列举、清空树状态并关闭旧
     `WorkspaceEnumerationSession`；取消/过期结果不得覆盖新工作区。
   - 刷新按 Q-T43-4 结论丢弃缓存并重新列举；刷新期间可取消。

3. **行显示与忽略项**
   - 目录行在前、文件行在后，顺序直接使用 Rust 分类器结果，不在 UI 再
     排序或重新匹配 `.gitignore`。
   - 行缩进反映层级；目录显示展开/折叠指示与 `Folder`/`FolderFilled`
     （或现有 `FolderOpen`），文件显示 `File`/`FileFilled`；超长名称省略。
   - `ignored = true` 的文件/目录默认显示为弱化灰色（按 Q-T43-3 结论），
     “隐藏被忽略项”开关打开后过滤忽略项；开关状态不写 DataStore。
   - `.git` 目录按 T-0042 语义显示但不展开子项；无权限进入的目录不
     额外发起查询。

4. **点击行为与标签联动**
   - 点击目录行切换展开/折叠；点击文件行按 Q-T43-2 结论打开：推荐复用
     `MainViewModel.openDocument`（已打开 URI 激活既有标签；空白未修改标签
     复用；否则新建标签），不替换非空白当前标签。
   - 文件 URI 由
     `DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)`
     生成并转成 `DocumentKey`；不得使用显示路径或 `java.io.File` 做 I/O；
     树内文档沿用 `GrantSource.Tree` 的授权来源。
   - 当前活动标签的文件在树中对应行高亮（按文件 URI 精确匹配）；文件
     不在已加载行中时不自动展开或滚动（按 Q-T43-5 结论）。
   - 打开文件后的抽屉关闭行为与切换标签后的高亮刷新按 Q-T43-2、
     Q-T43-5 结论执行；打开失败、只读或保存中沿用既有标签与保存守卫。

5. **测试**
   - JVM：树控制器用假枚举会话/假 lister 覆盖根列举、展开/折叠懒加载、
     并发取消、过期结果丢弃、工作区切换清空与关闭、目录错误隔离与重试、
     截断/深度标记、忽略项过滤开关、缓存上限裁剪、刷新、文件 URI 构造与
     `openDocument` 参数、当前文件高亮判断。
   - Compose UI 测试（编译必须通过；有设备时执行）：抽屉打开/关闭与返回键、
     根行显示、目录展开/折叠、文件打开生成/激活标签、当前文件高亮、
     忽略项灰显与隐藏开关、错误行重试、只读徽标、刷新、无工作区与不可用
     状态重选入口。
   - 仪器：`./gradlew :app:compileDebugAndroidTestKotlin` 必须通过；
     无设备（Q32）时执行记阻塞，不声称通过。
   - 手测（真机，Q32 阻塞）：在含 10 万文件的目录中展开、滚动与打开不
     阻塞 UI；记录根首屏与单目录展开耗时；软键盘、横竖屏与切换标签下
     抽屉与编辑器状态正常。
   - 静态检查：`./gradlew :app:testDebugUnitTest :app:ktlintCheck
     :app:assembleDebug`；不得降低检查级别。

6. **文档**
   - 更新 `ui/README.md`（抽屉与文件树组件）与
     `state/workspace/README.md`（树状态控制器、缓存与取消），必要时
     更新 `architecture.md` §3.6 的状态归属。
   - 更新 `CHANGELOG.md`：用户可见的“文件树抽屉、忽略项灰显/隐藏开关、
     只读徽标、当前文件高亮”。
   - 更新 `backlog.md` 的 T-0043 条目与交接记录；不修改 ADR-0006 决定。

### 不包含

- 文件新建/重命名/删除/移动/剪贴/粘贴与长按菜单（T-0063）。
- 当前文件查找/替换、全局搜索及其 UI（T-0045/T-0046/T-0047）。
- 外部文件变化检测、文件监听与自动刷新（T-0051）；只做手动刷新。
- 多工作区、工作区切换器、工作区设置层、展开状态/开关跨进程持久化
  （除非 Q-T43-4 另行确认）。
- 文件排序选项、过滤语法、书签、拖放排序、符号链接支持。
- 读取文件内容做预览、缩略图、二进制识别（打开仍走 M1 流程）。
- 新增 Rust/FFI、`rcode-workspace` 语义修改、`ignore` 匹配改动。
- 新增依赖、`androidx.documentfile`、新权限或 `java.io.File` 访问。

## 测试方案

- **JVM**：`./gradlew :app:testDebugUnitTest`
  - 树控制器：懒加载、展开折叠、取消/关闭、过期结果、错误重试、截断、
    深度上限、忽略项过滤、缓存裁剪、刷新、工作区切换、文件打开参数、
    当前高亮。
  - 使用假 `DirectoryLister`/假分类器或可控假会话，不依赖设备与 SAF。
- **Compose UI**：`./gradlew :app:compileDebugAndroidTestKotlin`，有设备时
  `./gradlew :app:connectedDebugAndroidTest` 运行文件树抽屉用例；无设备
  时记录阻塞（Q32）。
- **手测（Q32 阻塞）**：真机选择工作区后逐项验证抽屉、展开、滚动、打开、
  当前离线、只读/不可用/错误降级；10 万文件目录记录等待与不阻塞 UI。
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

- [ ] **V1 抽屉与工作区入口**：`Menu` 按钮打开/关闭抽屉；头部显示工作区
  名称、只读徽标、刷新与“隐藏被忽略项”开关；无工作区和不可用状态有
  对应提示与重选/打开文件夹入口；不遮挡编辑器，返回键关闭抽屉。
  （按 Q-T43-1、Q-T43-6 结论）
- [ ] **V2 懒加载文件树**：根目录与子目录按需列举，目录展开/折叠、文件
  图标与层级缩进、超长名省略、排序沿用分类器；忽略项灰显/隐藏开关
  生效；截断/深度/错误行与重试可用。
  （按 Q-T43-3 结论）
- [ ] **V3 线程与取消约束**：所有 SAF 列举只在 IO 调度器；UI 线程无枚举
  调用；展开/滚动不等待 binder（先显示加载行）；工作区切换/关闭/刷新
  取消旧任务且过期结果不覆盖新状态；条目缓存有上限。
- [ ] **V4 打开与标签联动**：点击文件生成树文档 URI 并走 `openDocument`；
  已打开文件激活原标签、空白标签复用/新标签语义符合 Q-T43-2；当前
  标签对应文件行高亮符合 Q-T43-5；打开失败不破坏当前标签。
- [ ] **V5 刷新与降级**：刷新按 Q-T43-4 重载并保留展开状态；只读工作区
  不提供写入入口；不可用/授权丢失显示原因与重选入口且不清空标签；
  单个目录失败不终止其他目录。
- [ ] **V6 测试**：新增 JVM 用例全部通过；Compose UI 测试编译通过，
  有设备时执行（无设备按 Q32 记阻塞）；既有 JVM/仪器断言不回归；
  `./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:assembleDebug`
  与 `./gradlew :app:compileDebugAndroidTestKotlin` 贴出实际命令与结果。
- [ ] **V7 文档与范围**：`ui/README.md`、`state/workspace/README.md`、
  `CHANGELOG.md`、`backlog.md`（必要时 `architecture.md`）已更新；
  未新增依赖/权限，未改 Rust/FFI，未实现 T-0063 文件操作。

## 计划

（实现 agent 领取后补充细节，保持 3–7 步）

1. 在 `state/workspace` 新增文件树状态控制器：接入
   `WorkspaceEnumerationSession`，实现懒加载、展开/折叠、取消、错误隔离、
   截断/深度标记、忽略项过滤、缓存上限与刷新；先写 JVM 假 lister 测试。
2. 在 `ui` 实现文件树抽屉与行组件：工作区头部/只读徽标/刷新/开关，
   目录与文件图标、缩进、当前文件高亮、testTag 与无障碍语义；接入
   `MainScreen` 与 TopAppBar 导航按钮。
3. 接线点击行为：目录展开/折叠；文件 URI 构造并调用 `openDocument`；
   工作区切换/不可用/关闭时清空状态并释放会话；中英文案资源。
4. 补 JVM 与 Compose UI 测试，修正受影响既有测试；无设备项按 Q32 记录。
5. 运行 `./gradlew :app:testDebugUnitTest :app:ktlintCheck
   :app:assembleDebug` 与 `:app:compileDebugAndroidTestKotlin`，记录结果。
6. 更新 `ui/README.md`、`state/workspace/README.md`、`CHANGELOG.md`、
   `architecture.md`（如需）与 `backlog.md`，填写交接记录。

## 阻塞

- 无任务依赖阻塞（T-0042 已 Reviewed，ADR-0006 已 Accepted）。
- Q-T43-1 至 Q-T43-7 待人类确认后任务单才可转为 Ready。
- 无设备（Q32）：Compose/仪器测试只能编译，真机手测与性能记录记阻塞，
  不声称通过。

## 交接记录

- 日期：2026-12-21 19:04
- 分支：`feat/m2-t43-file-tree-ui`
- 已完成：核对 ADR-0006、T-0041、T-0042、backlog Q19–Q22/Q32 与现有
  枚举接口、`MainScreen`/`MainViewModel` 现状；起草本任务单并更新
  backlog 链接
- 未完成：实现未开始
- 测试结果：-
- 下一步建议：由实现 agent 领取
