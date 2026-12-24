# 任务：突出显示空格符（whitespace rendering）

- **ID**：T-0088
- **里程碑**：M2（`roadmap.md` §M2 设置与主题）
- **类型**：feat
- **状态**：Review
- **负责人**：deepseek-v4.1-flash-1214（2026-12-24 19:50 领取）
- **分支**：`feat/m2-t88-show-whitespace`
- **依赖**：T-0048（设置存储）、T-0049（设置页）、T-0050
  （主题色板）、T-0064（Tab 列模型）；`.agents/whitespace-rendering.md`；
  Q27（仅系统 `monospace`）、Q32（无设备）、Q33（设置分层）
- **涉及模块**：`platform/settings`、`state`、`ui/settings`、`editor`、
  `ui/theme`、资源、测试、文档；不改 Rust/FFI
- **相关 skill**：kotlin-compose-ui、testing-qa

## 背景

设置页已有“突出显示空格符”占位行与中英文文案，但没有持久化
键、没有设置开关，也没有任何绘制实现。仓库文档
`.agents/whitespace-rendering.md` 已整理完整绘制规范：`showWhitespace`
控制空格、Tab、行尾空白与换行标记；控制字符与不可见格式字符无论
开关如何都始终替换绘制；文本复制与文档内容保持原始字符。

当前编辑器只在 `displayText` 中把 `\t` 展开为固定宽度空格，再按
`Paint.getTextWidths` 测量并绘制普通文本与语法高亮 run；没有字符
分类、特殊占位字形、行尾空白背景或换行标记。`EditorColors` 也没有
`whitespace` / `trailingSpace` / `specialChar` 字段。布局、命中、
选区、IME 与高亮 run 共用 `LaidOutLine` 的 `text` /
`displayText` / `xOffsets`，因此标记必须是纯视觉层，不能改变文档
字节、版本、撤销栈、光标、选区或复制结果。

文档自身存在几处互相矛盾或与现有架构冲突的条款（Tab 列模型、
DEL/C1 与不可见字符分类、无效字符宽度、设置命名、行尾空白字符集）；
实现前必须按 §待确认 裁决，不得自行猜测。

## 范围

### 包含

1. **设置项与接线**
   - 按 Q-T88-4 在 `platform/settings` 新增持久化布尔键
     `show_whitespace`（默认 `true`），`PersistedSettings` 与
     `EditorViewSettings` 增加对应字段及不可变更新方法，
     `SettingsRepository` 增加 setter；沿用损坏回退。
   - `SettingsMerge`、`MainViewModel` 全局设置写入与有效值应用；
     `EditorSettingsScreen` 的占位行改为 `SettingsSwitchRow`，
     增加 `testTag` 与中英文文案（可复用现有字符串）。仅全局层
     持久化，不加会话覆盖或 `EditorMenu` 条目。
   - 切换该设置只重绘画布，不触碰 Rust 会话、文档版本、撤销栈、
     光标、选区或 dirty；字体、字号、主题切换时同步更新相关 paint。
2. **字符分类与视觉模型（纯 Kotlin）**
   - 新增可在 JVM 测试的分类/布局辅助逻辑，按
     `.agents/whitespace-rendering.md` 与 Q 裁决覆盖：普通空格、
     Tab、行尾连续空白、换行标记、C0、DEL、C1、不可见格式字符
     （§3.6 列表，注意 U+200C/U+200D/U+2068 不在集合内）、
     U+FFFD、孤立代理项、非字符。
   - 行文本不包含换行符；只有非文档最后一行的逻辑行绘制换行
     标记，软换行时画在最后一个视觉行右端；软换行时行尾空白
     背景按每个视觉行分别绘制。
   - 替换只发生在显示层，用于绘制的字符与宽度不得改变原始
     `EditorLineSlice.text`、UTF-8 偏移、复制内容或高亮 span 的
     字节边界。
3. **布局与宽度**
   - 在 `LineLayoutBuilder` / `LaidOutLine` / `EditorLayoutController`
     中接入显示层替换与宽度规则：Tab 按 Q-T88-1 的列模型占格；
     C0/DEL/不可见字符/孤立代理项的控制图片或 `•` 固定占 1 格；
     无效字符按 Q-T88-3 处理；其余文本继续按现有单宽字体测量。
   - 保持 `xOffsets`、`xForTextIndex`、`textIndexForX`、选中/拖拽
     命中、IME 组合下划线与高亮 run 在含 Tab、控制字符、CJK、
     emoji、组合字符的行上对齐；超长行仍按可见窗口截断。
   - 布局缓存与 `invalidateAll()` 覆盖所有影响几何的变化；开关
     本身若只影响绘制不应误清缓存，若实现改变 display 几何则
     必须保证缓存键不会串用。
4. **绘制与主题**
   - `EditorRenderer` 按文档顺序分层绘制：行尾空白背景 → 普通
     文本/高亮 → 空格 `·` 与 Tab `→` 标记 → 控制/不可见字符
     占位 → 非末行 `↵` 标记；选区层保持清晰可见并与现有主题
     叠放一致。
   - 空格与 Tab 标记使用主题 `whitespace`、与所在位置相同的
     字体变体；行尾空白用 `trailingSpace` 整行高矩形（无圆角）；
     不可见格式字符用 `specialChar` 红色 `•`；控制字符与
     U+FFFD 等按文档使用普通语法颜色/字体。
   - `EditorColors` 增加 `whitespace` / `trailingSpace` /
     `specialChar` 字段与默认值；`LightEditorColors` 与
     `DarkEditorColors` 按文档取值；`EditorAppearance.setColors`
     同步重着色而不重建布局。
   - 所有标记裁剪在文本区域内，不进入命中测试、选区、复制或
     IME；`onDraw` 不分配、不调用 FFI、不进行全行测量，只遍历
     已布局的可见行。
5. **测试与文档**
   - 新增/更新 JVM、Compose UI/仪器测试与文档（见测试方案），
     更新 `CHANGELOG.md`（控制字符替换始终生效属于用户可见行为）。
   - 按 Q 裁决同步修正 `.agents/whitespace-rendering.md` 的矛盾
     条款，并更新 `backlog.md` 本条目与本任务单状态/交接记录。

### 不包含

- 不改 Rust/FFI，不改缓冲区、保存编码、语言高亮或高亮快照。
- 不改 Tab 键插入语义、软 Tab、自动缩进、`.editorconfig`。
- 不改文档格式/行尾转换（T-0054/T-0067 的换行符显示开关）。
- 不改设置分层（仍是默认 → 全局 → 工作区预留 → 会话）；不新增
  会话层覆盖或 `EditorMenu` 控件。
- 不做按语言/文件类型的空白显示、缩进参考线、括号彩虹等其它
  设置页占位项。
- 不改包名、权限、签名或 CI；不新增依赖。

## 测试方案

- **JVM 单元测试**
  - 分类表：空格、Tab、行尾空白（行尾连续 U+0020/U+0009、软换行
    分段、空白行）、控制字符全范围、DEL/C1、§3.6 每个码点及
    U+200C/U+200D/U+2068 反例、U+FFFD、孤立代理项、非字符。
  - 布局几何：关闭/开启 `showWhitespace` 前后文本内容与版本
    不变；控制字符/不可见字符/无效字符占格符合 Q 裁决；含
    Tab/CJK/emoji/组合字符的行上 `xOffsets`、命中、
    `xForTextIndex` 与高亮 run 对齐；超长行截断不退化。
  - 设置与合并：`PersistedSettings` 默认值/损坏回退、
    `SettingsRepository` 读写假实现、`SettingsMerge.applyTo` 保留
    运行时字段、`MainViewModel` 切换设置不触碰会话且切换标签
    后一致；缓存不因纯绘制开关错误复用或丢失旧布局。
  - 纯绘制辅助函数：标记位置、行尾空白矩形范围、换行标记仅
    非末行、绘制层级顺序（不依赖桩 `Canvas` 结果）。
- **仪器/Compose UI 测试（Q32 无设备时只编译，不声称通过）**
  - `EditorSettingsScreen` 开关默认开、点击写全局、`testTag`
    可达、滚动后仍可见、旋转保留，并同步更新
    `SettingsPageInstrumentedTest` 与 `SettingsBaseline`。
  - `EditorRenderingInstrumentedTest`：有设备时用像素/颜色检查
    空格 `·`、Tab `→`、行尾红底、换行 `↵`、控制字符占位与主题
    切换；确保关闭设置时只保留始终生效的控制/不可见字符替换。
- **构建检查**
  - `./gradlew :app:ktlintCheck :app:testDebugUnitTest
    :app:assembleDebug :app:compileDebugAndroidTestKotlin`。
  - 仅文档变更时无需运行 Rust 检查；如发现必须改 Rust 则在任务
    单记录并补跑 `cargo fmt`/`clippy`/`test`。
- **手动验证**
  - 有设备时验证浅/深主题、软换行、水平滚动、选区/IME 组合、
    复制粘贴原始字符与设置重启保留；无设备按 Q32 记阻塞。

## 待确认/已确认

- [x] **Q-T88-1 Tab 列模型是否改为 tab stop**
  - 背景：文档 §3.2/§3.5 写 Tab 占位到下一 `tabSize` 停止位
    （`cells = tabSize - (col % tabSize)`）；但 T-0064/ADR-0007
    已确认固定列宽模型（`\t` 恒占 `tabWidth` 列），Rust
    `VisualIndex` 与 Kotlin 折行/命中都按固定列宽实现。
  - 已确认：本任务保持固定列宽，只在 Tab 起始列画 `→`，
    宽度仍占 `tabWidth` 格；同步修正文档 §3.2/§3.5 的 tab stop
    措辞。

- [x] **Q-T88-2 DEL / C1 控制字符如何绘制**
  - 背景：文档互相矛盾——§3.5 规定 `code < 32` 或 `127` 用
    Control Pictures（`127` → `␡`）且 U+0080–U+009F 走普通字形；
    §2 表格同时提到 `•` 与“U+0080–U+009F 按普通字形绘制”；
    §3.6 又把 U+007F–U+009F 列入“红色 `•`”。
  - 已确认：C0（除 Tab）用 U+2400+code；DEL `U+007F` 用
    `␡` 且保持普通语法颜色；U+0080–U+009F 画成红色 `•`
    （同步修正文档）。

- [x] **Q-T88-3 无效/替换字符的宽度与处理**
  - 背景：§2 写无效字符按字体替换字形绘制且空白宽度最小
    0.25 格；§3.7 写孤立代理项显式按 U+FFFD 处理并保证 1 格；
    §5 又写“控制字符与替换字符固定占 1 格”。
  - 已确认：孤立代理项统一按 U+FFFD 处理并固定占 1 格；
    U+FFFD 与非字符使用字体替换字形/tofu，测得宽度接近整数格
    时取整，否则至少 0.25 格；§5 的“替换字符”仅指控制字符与
    不可见格式字符（同步澄清文档）。

- [x] **Q-T88-4 设置键、字段名与范围**
  - 背景：文档称 `showSpaces`，设置页资源与 backlog 标题用
    “突出显示空格符/show whitespace”；当前没有持久化键。
  - 已确认：DataStore 键 `show_whitespace`（Boolean，默认
    `true`），Kotlin 字段统一为 `showWhitespace`，设置页占位
    改为全局开关并持久化；不加会话覆盖或 `EditorMenu` 项；同步
    修正文档 §1 命名。

- [x] **Q-T88-5 行尾空白的字符集合**
  - 背景：§2 表格写“空格/Tab/`\s`”，§3.3 明确只判定行尾连续
    的 U+0020 与 U+0009。
  - 已确认：只把行尾连续 U+0020 与 U+0009 视为行尾空白，同步
    修正 §2 表格表述。

- [x] **Q-T88-6 文档修订与范围确认**
  - 已确认：本任务实现只改 Kotlin/资源/设置与文档，不改 Rust
    FFI 与列模型；按上述 Q 的裁决同步修正
    `.agents/whitespace-rendering.md` 的矛盾条款，并在
    `CHANGELOG.md` 记录控制/不可见字符始终生效。

## 验收标准

- [x] **V1 设置**：`show_whitespace` 键默认 `true`、读写/损坏
  回退测试通过；设置页开关可操作并持久化（有设备时验证重启
  保留）；切换不改变文档版本、撤销栈、光标、选区、dirty 或
  复制结果；无会话覆盖/`EditorMenu` 变更。
- [x] **V2 分类**：§3 的每类字符与所有特殊码点（含反例）有 JVM
  用例；Q-T88-1/2/3/5 的裁决逐条有断言且文档已同步。
- [x] **V3 显示**：`showWhitespace=true` 时空格 `·`、Tab `→`、
  行尾空白红底、非末行 `↵` 按文档绘制；关闭时不画这四类标记；
  C0/DEL/不可见格式字符/无效字符在两种开关下都按裁决显示。
- [x] **V4 布局**：含 Tab、控制字符、CJK、emoji、组合字符、
  孤立代理项与超长行的 `xOffsets`、命中、选区、IME 下划线和
  高亮 run 对齐；软换行下行尾空白背景按视觉行分别绘制；
  `onDraw` 无分配/无 FFI。
- [x] **V5 主题**：`EditorColors` 有新字段与默认值，浅/深色板
  按文档取值，主题切换同步重着色且不触发文档或布局回归。
- [x] **V6 测试与 DoD**：`./gradlew :app:ktlintCheck
  :app:testDebugUnitTest :app:assembleDebug
  :app:compileDebugAndroidTestKotlin` 通过并贴出实际结果；
  仪器/真机项按 Q32 明确标注未执行或阻塞原因，不声称通过。
- [x] **V7 文档**：`CHANGELOG.md`、`.agents/whitespace-rendering.md`
  （按 Q 裁决）、`backlog.md` 与本任务单已更新；无无关改动。

## 计划

1. 先补齐纯 Kotlin 分类/布局辅助与 JVM 失败测试：字符分类表、
   行尾空白范围、显示替换与宽度、行尾空白/换行标记视觉模型。
2. 接线设置：`PreferenceKeys`、`PersistedSettings`、
   `SettingsRepository`、`EditorViewSettings`、`SettingsMerge`、
   `MainViewModel` 全局写入/有效值应用，以及设置页开关与文案。
3. 扩展 `EditorColors` 浅/深色板字段与默认值，`EditorAppearance`
   同步重着色，纯绘制开关只重绘不清布局缓存。
4. 布局接入：`LineLayoutBuilder`/`LaidOutLine` 显示层替换与占格，
   保持 `xOffsets`/命中/选区/IME/高亮 run 对齐（含软换行分段）。
5. 绘制接入：`EditorRenderer` 按层级绘制行尾背景、空格/Tab、控制/
   不可见字符占位与 `↵`，裁剪在文本区域内且 `onDraw` 无分配/无 FFI。
6. 补齐 JVM 与 Compose/仪器测试，更新 `CHANGELOG.md`、本任务单与
   `backlog.md`，跑齐 Kotlin 检查并记录无设备阻塞。

## 阻塞

- 无设备（Q32）：仪器测试与真机视觉走查只能编译与记录阻塞。

## 交接记录

- 日期：2026-12-24 20:37
- 分支与提交：`feat/m2-t88-show-whitespace`，实现提交
  `20aef2c`，默认值调整 `959a2b6`，NBSP 调整 `a53ae0c`
  （文档修订 `3dfcd8f`）
- 已完成：
  - 按 Q-T88-1～6 修订 `.agents/whitespace-rendering.md` 与
    任务单；按人类指示将 `showWhitespace` 默认值改为 `true`
    （代码、文档与测试同步）。
  - 新增 `WhitespaceRendering`（分类、显示替换、固定格/无效宽度、
    行尾空白范围、换行标记与绘制层级），并接入
    `LineLayoutBuilder`/`LaidOutLine`/`EditorLayoutController`。
  - 设置键 `show_whitespace` 接入 DataStore、`PersistedSettings`、
    `EditorViewSettings`、`SettingsMerge`、`MainViewModel` 与设置页
    开关；扩展 `EditorColors` 浅/深色板与 `EditorRenderer` 分层
    绘制；纯绘制开关不清理布局缓存。
  - 按人类指示让 U+00A0 与 U+0020 一样绘制 `·` 标记（宽度仍按
    字体空格测量，行尾空白集合仍只含 U+0020/U+0009）。
  - 新增/更新 JVM、Compose/仪器测试与 `CHANGELOG.md`、
    `backlog.md`。
- 未完成：无设备（Q32），`connectedDebugAndroidTest` 与手动视觉
  走查未执行；仪器测试已编译。
- 测试结果：
  - 命令：`./gradlew :app:ktlintCheck :app:testDebugUnitTest
    :app:assembleDebug :app:compileDebugAndroidTestKotlin`
    → BUILD SUCCESSFUL；JVM 773 tests / 0 failures / 0 errors /
    0 skipped。
  - 未改 Rust/FFI，未运行 cargo 检查。
- 下一步建议：审查 diff；有设备后执行
  `:app:connectedDebugAndroidTest` 与任务单手测清单，重点核对
  浅/深主题、软换行、水平滚动、选区/IME 组合与复制粘贴原始字符。

### 审查修复（2026-12-24 21:00）

- 分支与提交：`feat/m2-t88-show-whitespace`，修复提交 `8b8517d`。
- 已完成：
  - U+00A0 改为按字体空格宽度推进并在显示层替换为普通空格；
    更新 NBSP 布局测试，用不同测量宽度覆盖。
  - 删除未使用的 `WhitespaceDrawLayer` / `DRAW_ORDER` 自证常量及
    对应测试。
  - 扩展 `EditorRenderingInstrumentedTest`：像素校验空格/Tab/行尾
    空白/换行标记开关、控制/不可见字符始终绘制、主题切换重着色
    且不重建布局。
  - 修正任务单测试方案“默认关”为“默认开”，背景命名改为
    `showWhitespace`。
  - 在 `backlog.md` 登记 T-0089：软换行控制/不可见字符列宽对齐。
- 未完成：无设备（Q32），新增仪器测试仅编译，未运行
  `connectedDebugAndroidTest`。
- 测试结果：
  - 命令：`./gradlew --offline :app:ktlintCheck
    :app:testDebugUnitTest :app:assembleDebug
    :app:compileDebugAndroidTestKotlin`
    → BUILD SUCCESSFUL in 2m 6s。
  - 未改 Rust/FFI，未运行 cargo 检查。
- 下一步建议：复审 `8b8517d`；有设备后执行仪器测试与手测清单。
