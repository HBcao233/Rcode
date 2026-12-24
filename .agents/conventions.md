# 规范

以下规范对 agent 和人类开发者同样适用。与工具自动检查冲突时，以工具配置为准。

## 1. 通用

- 语言：代码标识符、提交信息、代码注释使用英文；面向用户的字符串使用资源文件（`strings.xml`），初期支持英文和简体中文。
- 文档：`.agents/` 中的文档使用中文。
- 单个 PR/任务只做一件事。超过约 400 行有效改动应拆分。
- 禁止提交密钥、签名文件、`local.properties`、`*.jks`。

## 2. Kotlin / Android

- 代码风格：官方 Kotlin 风格，由 `ktlint` 检查。
- UI：仅使用 Jetpack Compose，禁止新增 XML 布局（除非 Android 平台要求）。
- 状态：`ViewModel` + `StateFlow`；Composable 参数使用不可变类型。
- 协程：使用结构化并发，禁止 `GlobalScope`。
- 依赖注入：初期手动构造；超过 10 个组件后再评估 Hilt/Koin。
- 包名：`com.hbcao.rcode`。
- 禁止在 Composable 内直接调用 Rust 的重计算函数，必须通过 ViewModel 或 `Dispatchers.Default`。
- 资源命名：`snake_case`；Composable 函数使用 `PascalCase`。

## 3. Rust

- 版本：使用 `rust-toolchain.toml` 固定稳定版。
- 格式：`cargo fmt --check` 必须通过。
- Lint：`cargo clippy --workspace --all-targets -- -D warnings` 必须通过。
- 错误：库 crate 使用 `thiserror`；禁止在库代码中使用 `unwrap()` / `expect()`，测试代码除外。
- `unsafe`：默认禁止。确需使用时必须写 `// SAFETY:` 注释，并在 PR 中单独说明。
- FFI：只允许在 `rcode-ffi` 中出现 UniFFI 相关代码。导出函数不得 panic。
- 公开 API 必须有文档注释（`///`），包括单位（字节/字符/行）。
- 性能敏感路径需要 Criterion 基准（见 `skills/perf-benchmark`）。

## 4. 测试

| 层 | 工具 | 最低要求 |
|---|---|---|
| Rust 单元测试 | `cargo test` | 缓冲区、文件编解码、高亮的核心逻辑覆盖率目标 80% 以上 |
| Rust 属性测试 | `proptest` | 缓冲区编辑序列的不变量 |
| Rust 快照测试 | `insta` | 高亮输出 |
| Kotlin 单元测试 | JUnit4.13.2 | ViewModel、状态映射 |
| Android 仪器测试 | Compose UI Test | 关键用户流程（打开、编辑、保存） |
| 基准 | Criterion（Rust）；Macrobenchmark（Android，待 T-0025 落地） | 见 `skills/perf-benchmark` |

覆盖率：Rust 核心按 **行覆盖率（line coverage）** 计，唯一入口是 `./scripts/coverage.sh`。

- 门禁范围：`rcode-buffer`（buffer / undo / visual）、`rcode-fs`（codec）、`rcode-syntax`（语法高亮）各自 ≥ 80%；`rcode-ffi` 只打印数值、不设阈值（未列入门禁，且其逻辑主要由 Kotlin 仪器测试覆盖）。
- 排除规则：`tests/`、`benches/`、`examples/`、`src/**/tests.rs`、`src/test_text.rs` 不计入分母（见脚本内的 `--ignore-filename-regex`）。
- 本地准备：`cargo install cargo-llvm-cov --locked`；工具链需带 `llvm-tools-preview`（rustup），或在 PATH 提供与 rustc 匹配的 `llvm-cov` / `llvm-profdata`。
- 阈值可用 `MIN_LINES`（默认 80）覆盖，`--report-only` 仅供排查；CI 的 `coverage` job 使用默认硬门禁，改成“只报告不拦截”属于降低检查级别。
- 报告写入 `core/target/coverage/{coverage.json,lcov.info,summary.txt}`，不入库。
- Android/Termux 主机无法测量（rust 包写出的 raw profile 与打包的 LLVM 工具版本不匹配），请在 CI 或桌面主机上运行。

Bug 修复必须先写能复现的测试。

### JVM 单元测试的 `isReturnDefaultValues`

`app/build.gradle.kts` 打开 `testOptions.unitTests.isReturnDefaultValues`（T-0085 Q-T85-6，
规则由 T-0087 Q-T87-3 落地），让 JVM 测试能在没有 Robolectric 的情况下构造编辑器状态
持有者。使用规则：

- **作用**：`android.jar` 里的方法调用返回默认值（`0` / `false` / `null`），不再抛
  "not mocked"；构造函数体同样被去掉，所以 `RectF(left, top, right, bottom)` 之类的
  `android.graphics` 构造参数不会被保存（字段仍可直接赋值）。
- **允许断言**：控制器自己的算术（滚动偏移、行数、布局窗口、夹取结果）、传给会话或平台
  的参数、状态持有者上的普通字段。
- **禁止依赖桩测量值**：`Paint.measureText` / `fontMetrics` 恒为 `0` / `null`，`Canvas`
  绘制结果、`RectF` 的构造参数、`toString()` / `equals()` 的结果都不可信；需要真实测量值
  的行为留给仪器测试。
- **实测**（T-0085）：去掉该开关后，6/6 个渲染器用例抛 `RuntimeException`。
- **收窄接缝优先**：需要绕过平台对象时先缩小构造期的平台依赖（例如
  `EditorPointerState` 的 `scroller` / `doubleTapDetector` 改成 `by lazy`），
  引入 Robolectric 必须按 §6 逐项审批。

## 5. Git 与提交

- 分支：`main` 受保护；功能分支命名 `feat/<短描述>`、`fix/<短描述>`、`chore/<短描述>`。
- 提交信息遵循 Conventional Commits：
  ```
  feat(buffer): add undo grouping by time window
  fix(editor): correct caret position after CRLF insert
  ```
- 每个提交应可编译、测试通过。
- 不使用 `git push --force` 到共享分支。

## 6. 依赖引入检查清单

新增任何依赖前，必须在 PR 描述中回答：

1. 许可证是否与项目兼容（MIT/Apache-2.0/BSD 优先；LGPL,GPL 默认禁止）
2. 最近 12 个月是否有维护 (12 个月内有维护 beta 也算)
3. 包体积和 NDK 体积影响
4. 是否有替代方案，为什么选它
5. 是否增加 FFI 边界或线程复杂度

## 7. 完成定义（Definition of Done）

一个任务只有满足以下全部条件才算完成：

- [ ] 代码已实现，且符合本文件规范
- [ ] 相关测试已新增或更新，并全部通过
- [ ] Rust 检查通过（在 `core/` 下运行）：`cargo fmt --all -- --check`、`cargo clippy --workspace --all-targets -- -D warnings`、`cargo test --workspace`
- [ ] Android 检查通过：`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug`
- [ ] 若涉及 UI，已在模拟器或真机上手动验证并附截图/录屏说明；无设备时在任务单记录阻塞原因与已实际运行的检查，不得声称已通过
- [ ] 若涉及性能，已运行基准并记录结果
- [ ] 若改变用户可见行为，已更新 `CHANGELOG.md`
- [ ] 任务单状态已更新（见 `tasks/`）

## 8. 文档

- 不再为模块单独维护 README；职责与接口说明写在代码注释中。
- 过时文档必须删除或修正，禁止留下与代码矛盾的说明。
