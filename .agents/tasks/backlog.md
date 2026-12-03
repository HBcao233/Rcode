# 任务: M1

按优先级从上到下排列。领取任务时，将状态改为 In Progress 并填写负责人。
任务单模板见 `tasks/TEMPLATE.md`。每个任务开工前必须先补全模板中的验收标准。

## 已确认

- [x] **Q1 非 UTF-8 文件**：
  - M1 遇到 GBK/Shift-JIS 等文件时：拒绝打开并提示，M1 范围只承诺 UTF-8。
- [x] **Q2 BOM 保存策略**：
  - 打开带 BOM 的文件后保存：**保留原样**（与验收 A6 一致）。
- [x] **Q3/Q4 已决策（M0 已实施，记录于此便于引用）**：
  - Q3 最低 API 24。
- [x] **Q5 草稿存储与清理**：
  - 草稿存放于应用私有目录；保存成功或用户放弃后删除；未保存的草稿是否设上限。**单文件一份，保留 7 天**。
- [x] **Q6 超大文件策略**：
  - 超过 10 MB 时，**警告但允许打可**。
- [x] **Q7 软换行默认值**：
  - **默认关闭**（代码编辑习惯）。
- [x] **Q8 字号范围与默认值**：
  - **8–32 sp，默认 14 sp**。M1 仅做会话内有效，持久化在 M2 设置页完成。
- [x] **Q9 撤销合并窗口**：
  - 连续输入合并的时间窗口，**500 ms**，且遇到换行或光标跳动时强制断开。
- [x] **Q10 性能基准数据**：
  - A1–A3 使用的 10 MB 测试文件构成（纯 ASCII / 含 CJK / 行长分布），以及参考机型（中端机具体型号）。
- [x] **Q11 语法高亮语言与 grammar 许可证**：
  - M1 固定为 Kotlin、Rust、JSON、Markdown、Python 五种。需确认各 tree-sitter grammar 许可证（预计 MIT）满足 `conventions.md` §6。
- [x] **Q12 覆盖率工具**：
  - A11 需要 `cargo-llvm-cov`（开发期工具，不进入 APK）。**批准引入**。
- [x] **Q13 依赖审批（汇总）**：
  - M1 预计新增 `ropey`、`proptest`、`insta`、`tree-sitter` 及各 grammar、Compose UI Test 相关依赖、`cargo-llvm-cov`。需逐项按 `conventions.md` §6 的清单在 PR 中回答后批准。
- [x] **Q14 打开入口**：
  - M1 是否需要支持其它应用通过 `ACTION_VIEW`/`ACTION_EDIT` 直接打开文件，还是仅应用内 SAF 选择。**M1 仅应用内选择**，入口放到 M2。
- [x] **Q15 Undo 内存上限**：
  - 大文件的撤销历史是否限制条数或字节数。**按字节上限 64 MB 截断最旧历史**。

## Backlog

### 质量与验收
- [ ] **T-0024 关键流程 Compose UI 测试**（依赖 T-0013、T-0031）
  - 验收：A12 流程通过（打开 → 输入 → 撤销 → 保存 → 重新打开核对）。
- [ ] **T-0025 10 MB 性能基准**（依赖 T-0020）
  - 验收：A1、A2、A3 数值记录到 `docs/` 或任务单；按结果校准 `goals.md` §5 的成功指标表。
  - 相关 skill：perf-benchmark
- [ ] **T-0026 Rust 覆盖率门禁**（依赖 Q12）
  - 任务单 `T-0026-coverage-gate.md` - In Progress（分支 `chore/m1-t26-coverage-gate`，负责人 deepseek-v4p1-flash-1017）
  - 进展：`scripts/coverage.sh` + 独立 `coverage` CI job + 文档已完成；Debian 服务器基线 buffer 95.66% / fs 99.69% / syntax 94.85%（ffi 96.79%，仅报告），无需补测；待第二次运行、`MIN_LINES=101` 真实验证与 push 后的 CI 绿灯。
  - 验收：buffer / codec / syntax 覆盖率 ≥ 80%（A11）；CI 中以报告形式输出。
  - 相关 skill：testing-qa、rust-core

## 已完成

- [x] **T-0001 初始化 Gradle 工程**：
  - 建立 `app` 模块，Compose 空白页，最低 API 24。（真机验收 2026-11-24）

- [x] **T-0002 初始化 Rust workspace**：
  - 建立 `core/` 与 `rcode-ffi` 空 crate，`cargo test` 通过。（真机验收 2026-11-24）

- [x] **T-0003 cargo-ndk 集成**：
  - Gradle 任务生成 `jniLibs`。依赖 T-0001、T-0002。（真机验收 2026-11-24）

- [x] **T-0004 UniFFI 端到端 ping**：
  - Kotlin 调用 Rust 的 `ping()` 并显示在界面。依赖 T-0003。（真机验收 2026-11-24）

- [x] **T-0005 CI 流水线**：
  - GitHub Actions 运行 fmt、clippy、test、assembleDebug。依赖 T-0004。（真机验收 2026-11-24）

- [x] **T-0006 基准与日志基础**：
  - 接入 `tracing` 到 logcat，建立 Criterion 空基准。（真机验收 2026-11-24）

- [x] **T-0027 启动即编辑 untitled.txt（输入法可用）**
  - 任务单 `T-0027-untitled-editor.md` - Reviewed

- [x] **T-0007 文本缓冲区核心（rope 替换 M1.0 临时 String）** — Reviewed（`feat/m1-buffer-rope`；自动化检查通过，V9 真机回归与 V10 依赖审批待人类）
  - 任务单 `T-0007-text-buffer.md` - Reviewed

- [x] **T-0009 编码与换行检测（codec）**
  - 任务单 `T-0009-codec.md` - Reviewed（`feat/m1-codec`）

- [x] **T-0010 原子保存（失败原子性）**
  - 任务单 `T-0010-atomic-save.md` - Reviewed（`feat/m1-atomic-save`）

- [x] **T-0008 撤销/重做与操作合并**（依赖 T-0007，Q9、Q15）
  - 任务单 `T-0008-undo-redo.md` - Reviewed（分支 `feat/m1-t8-undo-redo`）
  - 验收：A5 的 proptest 通过；500 ms 内连续插入合并为一步；换行断开合并。

- [x] **T-0011 编辑会话 FFI**（依赖 T-0007、T-0008、T-0009）
  - 任务单 `T-0011-edit-session.md` - Reviewed
  - 分支 `feat/m1-t11-edit-session`，负责人 deepseek-v4p1-flash-1017
  - 范围：通过 `rcode-ffi` 暴露 open / edit / 批量取行 / 当前版本号（undo / redo 已由 T-0008 导出，本任务复用并按需重组签名）。`open` 内部调用 `clear_history()`，加载本身不得成为可撤销步骤。Kotlin 侧不缓存完整文本（architecture §3.1）。
  - 验收：Kotlin 仪器测试可完成“打开 → 插入 → 撤销 → 取行”；FFI 层不 panic（`catch_unwind` 或等价保证）。

- [x] **T-0012 SAF 打开文件**（依赖 T-0009、T-0011、Q14）
  - 任务单 `T-0012-saf-open.md` - Reviewed
  - 分支 `feat/m1-t12-saf-open`，负责人 deepseek-v4p1-flash-1017
  - 范围：Kotlin 通过 SAF 选择并读取 URI 字节，交给 Rust 解码；错误映射为 UI 状态。
  - 验收：选择文件后可进入编辑；读取失败有可见错误提示；不吞异常。
  - 备注：仅通过手动安装apk 确认 SAF 可以打开并读取文件，`connectedDebugAndroidTest` 未跑

- [x] **T-0013 保存流程接入 UI**（依赖 T-0010、T-0012）
  - 任务单 `T-0013-save-ui.md` - Reviewed
  - 范围：保存菜单/工具栏 → Rust `encode(format)` → `AtomicDocumentSaver`；成功/失败反馈、脏状态改为“最近保存版本”、未命名与只读文档的另存为入口。
  - 验收：保存按钮与快捷路径可用；保存成功/失败有反馈；A6、A7 的仪器测试通过。

- [x] **T-0014 Canvas 可见行渲染**（依赖已满足：T-0011、T-0012、T-0013 均 Reviewed）
  - 任务单 `T-0014-canvas-line-rendering.md` - Reviewed
  - 范围：自定义 Canvas 只绘制可见行；行布局缓存按版本号失效；视口 + 预取一屏。
  - 验收：10 MB 文件可滚动；A1 首屏 < 500 ms 的初版测量结果已记录。
  - 相关 skill：editor-rendering、perf-benchmark

- [x] **T-0015 光标（触摸）**（依赖 T-0014）
  - 任务单 `T-0015-cursor-and-scroll.md` - Reviewed
  - 验收：单击定位光标；光标位置由 Rust 返回的字符偏移决定；触摸手势单指拖动。

- [x] **T-0016 选区核心（Rust + FFI）**（依赖 T-0015）
  - 任务单 `T-0016-selection.md` - Reviewed
  - 范围：Rust 选区权威状态（anchor/focus，UTF-8 字节、归一化与字符边界吸附，选区变化不改版本）；`rcode-buffer` 选词边界；FFI `selection` / `set_selection` / `select_word_at` / `selected_text`，`EditorViewport` 带选区；光标相对编辑替换选区、显式范围编辑按传入范围执行。
  - 验收：Rust 单测覆盖端点/选词/截断/编辑语义与版本不变；`app` 仍可编译且无 Kotlin 源码改动。
  - 相关 skill：rust-core、uniffi-bridge、testing-qa

- [x] **T-0031 选区 UI（高亮、水滴手柄、上下文菜单）**（依赖 T-0016）
  - 任务单 `T-0031-selection-ui.md` - Ready
  - 范围：长按选词、拖动选区；选词后在上方或下方显示 Copy, Cut, Paste 按钮（即 context菜单）。
  - 定位光标时在竖线光标下方显示一个 类似 css border-radius: 50% 0 50% 50% 效果的 RoundedCornerShape 水滴形光标，颜色取主题 primary，并旋转45度使尖端朝上，拖动"水滴"可以移动光标
  - 选词时在选区左右两端各显示一个"水滴" (一个 50% 0 50% 50%, 另一个 0 50% 50% 50%), 拖动可以改变选区范围
  - 相关 skill：editor-rendering、kotlin-compose-ui、testing-qa

- [x] **T-0028 底部快捷按钮**
  - 任务单 `T-0028-bottom-actions.md` - Reviewed（`feat/m1-t28-bottom-actions`；JVM 检查通过，真机仪器测试待人类）
  - 范围：底部 action buttons 接线，点击时文字颜色改成 primary；底部快捷保存按钮，在dirty状态下显示圆点。
  - Ctrl 键是组合键, 点击一次变 primary 激活状态，再点一次或点击其他键或键盘输入取消激活，实际功能可留到 T-0029 再做
  - Shift 是组合键，点击一次激活（相当于实体键盘按住），激活状态下点击编辑区：选中当前光标到点击位置的文本。
  - Save 保存按钮在 dirty 状态时在右上角显示一个小圆点，颜色选偏暖的金黄色、橘黄色。
  - Search 和 MoreHoriz 的功能留到 M2 再做，只做点击变色 primary。

- [x] **T-0029 实体键盘输入**
  - 任务单 `T-0029-hardware-keyboard.md` - Reviewed（`feat/m1-t29-hardware-keyboard`）
  - 范围：A-Z、数字、符号输入；Ctrl+S/Ctrl+Z/Ctrl+Shift+Z/Ctrl+Y/Ctrl+C/Ctrl+V/Ctrl+X/Ctrl+A/HOME/END 等常见快捷键。
  - HOME: 光标跳到行首，END: 光标跳到行尾
  - Shift+方向键扩展选区（T-0031 留到本任务）

- [x] **T-0032 底栏按下反馈最短显示时长**
  - 任务单 `T-0032-bottom-bar-feedback.md` - Reviewed（`feat/m1-t32-bottom-bar-feedback`）
  - 范围：所有底栏按钮按下后高亮至少 150 ms；长按松开不拖尾；Ctrl/Shift 的开/关语义不变。

- [x] **T-0033 实体键盘与底栏按钮**
  - 任务单 `T-0033-keyboard-bar-buttons.md` - Reviewed（`feat/m1-t33-keyboard-bar-buttons`）
  - 范围：Tab 键、方向键、括号键，实体键盘按下后底栏视觉上显示激活。底栏方向键可以触摸按住连续移动光标。

- [x] **T-0030 实体鼠标输入** — Review
  - 任务单 `T-0030-mouse-input.md` - Reviewed
  - 负责人：deepseek-v4p1-flash-1017；分支 `feat/m1-t30-mouse-input`
  - 范围：鼠标接入时左键选区，右键显示context菜单，滚轮上下滚动，Shift+滚轮左右滚动。

- [x] **T-0021 行号、字号**（依赖 T-0014，Q8）
  - 任务单 `T-0021-editor-settings.md` - Reviewed（分支 `feat/m1-t21-editor-settings`）
  - 范围：给 TopAppBar 的 Edit 按钮添加 DropdownMenu，其中添加行号显示复选框、字号大小，设置只对当前会话生效
  - 验收：两项开关/调整即时生效；字号范围符合 Q8；行号槽不参与文本命中、不随横向滚动移动。

- [x] **T-0034 软换行（折行渲染与视觉行坐标）**（依赖 T-0021、ADR-0003，Q7）
  - 任务单 `T-0034-soft-wrap.md` - Reviewed（分支 `feat/m1-t34-soft-wrap`）
  - 范围：长行按可用宽度折成多个视觉行；点击/光标/选区/滚动条/行号按视觉行映射；默认关闭，切换即时生效。
  - 验收：折行、命中、选区、滚动与行号对齐正确；关闭软换行时行为与现状一致；10 MB 下满足 A2。

- [x] **T-0035 行号滚动修复**（依赖 T-0021）
  - 任务单 `T-0035-line-number-gutter.md` - Reviewed（`fix/m1-t35-line-number-gutter`）
  - 问题：T-0021 实现后，在软换行关闭时，手指左滑时行号会跟着内容一起往左导致看不见行号
  - 验收：行号在横向上不随内容一起滚动

- [x] **T-0022 草稿自动保存**（依赖 T-0011、Q5）
  - 任务单 `T-0022-draft-autosave.md` - Reviewed
  - 范围：按“编辑停顿”或固定间隔写入私有目录；格式为“原路径 + 版本 + 内容”；写入采用临时文件 + rename。
  - 验收：A9 模拟写入失败时，上一份有效草稿可读取。

- [x] **T-0023 草稿恢复流程**（依赖 T-0022）
  - 任务单 `T-0023-draft-recovery.md` - Reviewed
  - 范围：启动自动以 dirty 状态恢复最新草稿（无对话框）→ 保存或丢弃；多草稿/多标签页与文件变化检测留到 M2。
  - 验收：A8 手动用例通过（`adb shell am force-stop` 后重启自动恢复最新草稿、内容与杀前一致）；恢复后可保存或丢弃。

### 语法高亮

- [x] **T-0017 高亮框架与 JSON/Markdown 首批 grammar**（依赖 Q11、Q13）
  - 任务单 `T-0017-syntax-framework.md` - Reviewed（分支 `feat/m1-t17-syntax-framework`）
  - 范围：`core/crates/rcode-syntax`，输出 span（字节范围 + 类别）；JSON、Markdown 两种语言先跑通。
  - 验收：`insta` 快照稳定；span 不跨越 UTF-8 字符边界。（已实现：快照 + proptest + 基准 + `cargo ndk` 交叉编译；未接 FFI/jniLibs，属 T-0020）
  - 相关 skill：rust-core、testing-qa
- [x] **T-0018 Kotlin / Python / Rust grammar**（依赖 T-0017、Q11、Q13）
  - 任务单 `T-0018-grammars.md` - Reviewed by HBcao（分支 `feat/m1-t18-grammars`）
  - 实现结果：`Language::{Kotlin, Python, Rust}` + `Language::from_path`（正则/扩展名表见 crate README）；Kotlin 用 `tree-sitter-kotlin-ng` 1.1.0（fwcd 0.3.8 依赖 tree-sitter <0.23，与 0.27.2 不兼容）；该 crate 不带 query，Kotlin query 由本仓库自写。
  - 体积：grammar 对象增量 ≈4.92 MiB（Kotlin 3.34、Rust 1.12、Python 0.46 MiB），超出原 Q-T18-6 的 1.5 MB 上限；2026-12-02 人类裁决**接受**（APK ≈15 MB → ≈20 MB 仍可接受），上限作废；缩减方案（按语言拆包/按需加载）留给 M2。
  - 范围：`Language::{Kotlin, Python, Rust}` + vendor query + capture 审计扩展；`from_path` 扩展名映射。
  - 验收：每种语言一份快照；语言按扩展名选择。
  - 相关 skill：rust-core、testing-qa
- [x] **T-0019 增量解析与一致性测试**（依赖 T-0017、T-0018）
  - 任务单 `T-0019-incremental.md` - Reviewed by HBcao（分支 `feat/m1-t19-incremental`；D1–D5 与 ADR-0004 修订已批准）
  - 实现结果：`SyntaxSession`（`TextEdit`/`HighlightStats`）＋自研单层 `QueryCursor` 遍历；`tree-sitter-highlight` 降为 dev-dependency（oracle）；错误树走全量回退。
  - 验收：A10 增量结果与全量解析一致（五种语言各 500 例随机编辑 + 300 例 fixture 编辑，树/span 均相等；另有 300 例 oracle 对拍）；单字符编辑只重算 dirty 行（4 KiB 比全量快 18–35×，1 MiB 快 7.6–35×）；11 份 `insta` 快照逐字节不变。
  - 相关 skill：rust-core、testing-qa、perf-benchmark
- [x] **T-0020 高亮接入渲染**（依赖 T-0019、T-0014）
  - 任务单 `T-0020-highlight-rendering.md` - Reviewed（分支 `feat/m1-t20-highlight-rendering`）
  - 实现结果：`SyntaxSession::spans()`；`rcode-ffi` 的 `SyntaxLanguage`/`HighlightKind`/`HighlightSpan`/`HighlightRefresh`、`set_language_hint`、`refresh_highlight` 与 `viewport` 窗口 span；Rust 内 `TextEdit` 队列（独立语法锁、generation 与 4 096 上限）；Kotlin `SyntaxHighlightController` 单 worker + 120 ms 防抖 / 500 ms 上限 + 有界重试；`EditorView` 预计算 run、`onDraw` 零 FFI/零分配；18 类 `SyntaxColors` 浅色色板；失败降级为纯文本。
  - 基准（aarch64 Termux，Android 11）：4 KiB 全量 2.23 ms；1 MiB 编辑+增量 73.4 ms；1 MiB 三屏 `viewport` 155 µs。`.so` +8.15 MiB。
  - 未跑：真机 `connectedDebugAndroidTest`、五语言手动验证（无设备）；对比度待人类确认。
  - 范围：`rcode-syntax` 只读 `spans()`；`rcode-ffi` 的 `SyntaxLanguage`/`HighlightKind`/`HighlightSpan`/`set_language_hint`/`refresh_highlight` 与 `viewport` 带窗口 span；Rust 内 `TextEdit` 队列；`Dispatchers.Default` 单 worker 调度；span → run 预计算与按类别着色；`SyntaxColors` 主题色板；失败降级。
  - 验收：高亮采用视口 + 预取一屏；高亮计算不在 UI 线程执行（≤4 ms 的 Rust 调用例外，需基准证明）。
  - 相关 skill：uniffi-bridge、editor-rendering、kotlin-compose-ui、perf-benchmark、testing-qa

## 阻塞

- **T-0026 覆盖率门禁**：本机（Termux/Android）无法产出 Rust 覆盖率数据（raw profile 版本不匹配 + instrumented 进程退出 SIGSEGV，与仓库代码无关），已改在 Debian 服务器测量：三个目标 crate 行覆盖率 95.66% / 99.69% / 94.85%，均已达标。仍待：同一提交的第二次运行（差异 < 1%）、`MIN_LINES=101` 真实失败路径、以及人类批准 `git push` 后确认 CI `coverage` job 与 artifact。详见 `tasks/T-0026-coverage-gate.md`。
