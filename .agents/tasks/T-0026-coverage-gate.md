# 任务：Rust 覆盖率门禁（cargo-llvm-cov）

- **ID**：T-0026
- **里程碑**：M1（G5；`roadmap.md` A11）
- **类型**：chore
- **状态**：In Progress（脚本/CI/文档/真实基线已完成；V1 第二次运行、V3 真实失败路径、V4 CI 待人类操作）
- **负责人**：deepseek-v4p1-flash-1017
- **分支**：`chore/m1-t26-coverage-gate`（任务单由 `docs/t26-coverage-gate` 起草）
- **涉及模块**：`core/crates/rcode-buffer`、`core/crates/rcode-fs`、`core/crates/rcode-syntax`（仅按基线补测试）、`.github/workflows/ci.yml`、`scripts/coverage.sh`（新建）、`.agents/conventions.md` §4、`.agents/roadmap.md` A11、`.agents/tasks/backlog.md`、本任务单
- **相关 skill**：testing-qa、rust-core

## 背景

`roadmap.md` A11 要求：“编辑、撤销、保存、高亮在 M1 结束时，Rust 核心覆盖率 ≥ 80%（buffer / codec / syntax）”。`conventions.md` §4 已把这条写进测试分层表，`skills/testing-qa/SKILL.md` 也明确“在 CI 中降低覆盖率门槛而不记录 ADR”属于禁止行为。`backlog.md` 的 Q12 已批准引入 `cargo-llvm-cov`（开发期工具，不进入 APK），T-0026 是它的落地任务。

现状（开工前）：

- `core/` 有四个 crate：`rcode-buffer`（rope、undo、视觉行/折行）、`rcode-fs`（codec，见 T-0009）、`rcode-syntax`（tree-sitter 高亮，T-0017–T-0020）、`rcode-ffi`（UniFFI 导出层）。A11 说的 “buffer / codec / syntax” 分别对应前三个；`rcode-ffi` 不在 A11 的名单里。
- `.github/workflows/ci.yml` 的 `rust` job 只跑 `cargo fmt --check`、`cargo clippy --workspace --all-targets -- -D warnings`、`cargo test --workspace`，没有任何覆盖率步骤；`android` job 依赖 `rust`。
- 三个目标 crate 已有较完整的测试：`rcode-buffer/tests/prop_*.rs`（属性测试 + `core/tests/regressions/` 种子）、`rcode-fs/tests/prop_codec.rs`、`rcode-syntax/tests/{五个快照, prop_spans, session}.rs` 与 `src/**/tests.rs`（crate 内单测）。**但当前没有任何覆盖率基线数据**：不知道哪个 crate 已经 ≥ 80%，也不知道短板在哪些分支。
- `core/rust-toolchain.toml` 固定 `stable`，components 只有 `rustfmt`、`clippy`，targets 只有 `aarch64-linux-android`。`cargo-llvm-cov` 需要 `llvm-tools-preview`。
- 本机（Termux）已安装 `cargo-llvm-cov`；CI 与本地都缺基线，因此本任务第一步必须是“先测量、再定门禁”，不能直接写死一个阈值就宣布完成。

已知的文本冲突，需要人类裁决（见 Q-T26-1）：任务名与 A11 说的是“门禁”，而 `backlog.md` 的验收写的是“CI 中以报告形式输出”。两者可以同时成立（既产出报告、又在低于阈值时让 job 失败），但“只报告不拦截”与“门禁”不是一回事。

### 开工前必须知道的事实

1. **codec 在 `rcode-fs`，没有独立的 `rcode-codec` crate。** 任务单里的 buffer/codec/syntax 映射必须写清楚，否则实现时容易把 `rcode-fs` 漏掉。
2. **`cargo llvm-cov` 的 `--fail-under-lines` 只作用于整次调用的总计**，不是按 crate。按 crate 门禁要么分三次 `-p` 运行（测试跑三遍，`rcode-syntax` 的属性测试不便宜），要么一次 `--workspace --json` 后按文件路径前缀聚合。后者只跑一遍测试，推荐后者。
3. **覆盖率插桩会显著拖慢测试**：属性测试（proptest）在插桩下通常慢 2–5 倍，`rcode-syntax` 的五语言属性/快照测试本身已经不轻。coverage job 需要单独观察耗时，不能假设与 `cargo test` 同量级。
4. **不要把 `llvm-tools-preview` 写进 `rust-toolchain.toml`。** 那会让所有开发者和 `android` job 都多下载一份与运行/APK 无关的组件；覆盖率是开发期工具，只应在 coverage job 安装。
5. **测试代码本身不应计入生产覆盖率。** `tests/`、`benches/`、`src/**/tests.rs`（如 `rcode-syntax/src/engine/tests.rs`）与 `src/test_text.rs`（`#[cfg(test)]` 辅助）都属于测试代码；不排除会让“写了更多测试”反而抬高或稀释数字，失去 A11 的意义。
6. **coverage 构建不能混入发布产物。** 覆盖率用 `-C instrument-coverage`，只允许在 CI job/本地脚本里运行；`./scripts/build-core.sh`、`./gradlew assembleDebug` 的流程保持不变，APK 不因此变大或变慢。

## 范围

### 包含

#### A. 工具与基线

- 记录实际版本（`cargo llvm-cov --version`、`rustc --version`）到交接记录。
- 在 `main` 当前提交上跑一次全 workspace 覆盖率，产出：
  - 每个 crate 的 line / region / function 覆盖率（`rcode-buffer`、`rcode-fs`、`rcode-syntax`、`rcode-ffi`）；
  - 目标三个 crate 中低于 80% 的**生产文件**与未覆盖分支清单（只列文件名与行号，不在任务单里贴大段报告）。
- 基线数字写入本任务单的“交接记录”，并注明 commit 哈希、命令、工具版本；同一提交重复运行两次，差异应 < 1%（只允许插桩/调度噪声）。

#### B. 门禁脚本 `scripts/coverage.sh`

- 单一入口，本地与 CI 共用；不依赖 Python/Node，使用 `cargo llvm-cov` + `jq`（Ubuntu runner 与当前 Termux 均已安装）。
- 行为：
  1. 在 `core/` 下执行一次 `cargo llvm-cov --workspace --json --output-path <临时目录>/coverage.json`（外加 `--lcov --output-path <临时目录>/lcov.info` 供 artifact）；
  2. 用 `--ignore-filename-regex` 排除测试代码：`tests/`、`benches/`、`examples/`、`src/**/tests.rs`、`src/test_text.rs`；
  3. 用 `jq` 按 `crates/<name>/` 前缀聚合每个 crate 的 lines 百分比，打印一张表（crate、lines、regions、functions、状态）；
  4. 对 `rcode-buffer`、`rcode-fs`、`rcode-syntax` 检查行覆盖率 ≥ 阈值（默认 80，可用 `MIN_LINES` 覆盖）；`rcode-ffi` 只报告、不设阈值（见 Q-T26-3）；
  5. 任一目标 crate 低于阈值时，打印实际数值与差值，退出码 1；全部达标退出 0；
  6. 提供 `--report-only`（只打印不失败）仅供排查使用，CI 默认**不得**使用该开关（见 Q-T26-1）。
- 临时产物写到 `$TMPDIR`/`mktemp` 或 `core/target/coverage/`，不得提交到仓库；`git status` 必须保持干净。
- 脚本自身可被 `sh -n`/`bash -n` 检查；不引入额外的 crate 或二进制依赖。

#### C. CI 接入

- `.github/workflows/ci.yml` 新增独立 `coverage` job（Q-T26-5）：
  - 与 `rust` 并行，`android` 的 `needs` 关系不变；
  - 安装 stable 工具链时追加 `llvm-tools-preview` component，并 `cargo install cargo-llvm-cov --locked`（Q-T26-4）；
  - 设置 `timeout-minutes: 30`，避免异常挂起占满默认时长；
  - 运行 `./scripts/coverage.sh`，日志中保留每 crate 的汇总表；
  - 使用 `actions/upload-artifact@v4` 上传 `lcov.info` 与 `summary.txt`（保留 14 天），artifact 名 `rust-coverage`；
  - **不添加** `continue-on-error: true` 来长期掩盖失败（见 Q-T26-1）；
  - 不修改 `rust` job 的 fmt/clippy/test 步骤，不降低现有检查级别。
- PR 上能直接看到 coverage job 绿/红；失败时的日志足以定位是哪个 crate、差多少。

#### D. 补测试（按基线决定工作量）

- 只有基线低于 80% 的目标 crate 才需要补测试，且只补**生产代码的真实分支**（错误路径、边界条件、`match` 未覆盖臂等），不为凑数字写无断言测试。
- 优先顺序：`rcode-fs`（体积最小）→ `rcode-buffer` → `rcode-syntax`；单个 crate 的补测尽量控制在 150 行以内。
- 若三个 crate 合计补测预计超过 `conventions.md` §1 的约 400 行上限，停止并拆分为后续任务（例如 T-0026a/`rcode-fs`、T-0026b/`rcode-buffer`、T-0026c/`rcode-syntax`），本任务只交付基线 + 报告 + 已达标部分的门禁，并在任务单与 backlog 记录拆分。
- 补测不得删除或弱化现有断言，不得新增 `#[ignore]`，不得自动接受 `insta` 快照。

#### E. 文档

- `.agents/conventions.md` §4：补充本地与 CI 的覆盖率命令、80% 口径（行覆盖率）与排除规则，引用 `scripts/coverage.sh`。
- `.agents/roadmap.md`：A11 所在行补充“由 T-0026 落地”的状态说明；变更记录区加一行（不改变 M1 范围）。
- `.agents/tasks/backlog.md`：T-0026 条目更新为当前状态（待确认/已领取/Review），完成后归档到“已完成”。
- 各 crate `README.md` 若已有“测试”小节，补一条覆盖率命令；没有则不新建。
- 本任务单的“交接记录”必须含实际命令与输出摘要。

### 不包含

- Kotlin/Android 侧覆盖率（Jacoco 等）：A11 只针对 Rust 核心；Kotlin 覆盖率另立任务。
- 覆盖率与 PR 评论机器人、Codecov/Coveralls 等第三方服务：会增加外部依赖与权限，未获批准。
- 浏览器可视化报告（`cargo llvm-cov --open` 之外的 HTML 站点托管）。
- 修改 `cargo test` 的用例数量、`PROPTEST_CASES`，或 A4 的“每次 CI 至少 1000 个用例”要求：本任务只负责覆盖率统计，不改变测试规模。
- 门禁阈值之外的“每个文件都必须 ≥ 80%”这类更严格规则：A11 按 crate 计。
- 把 `llvm-tools-preview` 写进 `core/rust-toolchain.toml`。
- 覆盖率数据上传到任何外部地址（`AGENTS.md` 安全红线）。
- 修改 APK/build 流程、Rust 运行时依赖、`jniLibs` 产物。
- 为覆盖率引入 ADR：分层与依赖未变；若人类决定长期只报告不拦截（改变 A11 语义），则必须先写 ADR，本任务不自行决定。

## 测试方案

```bash
# 本地首次（记录版本）
cargo llvm-cov --version
rustc --version

# 基线 + 门禁（在仓库根）
./scripts/coverage.sh

# 失败路径自测（不修改仓库里的 80）
MIN_LINES=101 ./scripts/coverage.sh   # 预期退出码 1，并列出全部目标 crate

# 既有检查不受影响
cd core && cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd .. && ./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug
```

- CI：推送分支后由 `coverage` job 运行同一脚本；检查 job 日志汇总表与 `rust-coverage` artifact 可下载、内容非空。
- 手工核对排除规则：在 `coverage.json`/`lcov.info` 中搜索，确认没有 `tests/`、`benches/`、`src/**/tests.rs`、`src/test_text.rs` 的文件条目。
- 重复性：同一提交连续跑两次，记录耗时与每 crate 行覆盖率差异（< 1%）。
- 性能：只记录 coverage job 实际耗时；不做 A1–A3 判定，不跑 Macrobenchmark。
- 本任务无 UI 变化，不需要截图/仪器测试。
- 禁止：用 `#[ignore]`、删除断言、降低阈值或在 CI 里加 `continue-on-error` 让数字变绿。

## 待确认/已确认

- [x] **Q12 工具批准**（`backlog.md` 已确认）：允许引入 `cargo-llvm-cov`，仅开发期使用，不进入 APK。本任务直接使用。
- [x] **Q-T26-1 门禁形态**：`backlog.md` 写“CI 中以报告形式输出”，任务名与 A11 写“门禁”，两者如何统一？
  - **硬门禁 + 报告**。coverage job 产出 artifact 与日志表格，同时任一目标 crate 行覆盖率 < 80% 时 job 失败；A11 的“≥ 80%”因此可被 CI 强制执行。`--report-only` 只留给本地排查。
- [x] **Q-T26-2 度量口径**
  - 门禁用 **line coverage**（A11 未指定，行覆盖率最直观、对 80% 这个数字最稳定）；region/function 只打印在报告里，不作门禁。
- [x] **Q-T26-3 统计范围与排除**
  - 门禁范围 `rcode-buffer`、`rcode-fs`（codec）、`rcode-syntax`；`rcode-ffi` 只报告不设阈值（A11 未列，且其逻辑主要由 Kotlin 仪器测试覆盖）。排除 `tests/`、`benches/`、`examples/`、`src/**/tests.rs`、`src/test_text.rs`。
- [x] **Q-T26-4 CI 安装方式**
  - `cargo install cargo-llvm-cov --locked` + `llvm-tools-preview` component，不新增 GitHub Action；`Swatinem/rust-cache` 已在用，可缓存构建产物。
- [x] **Q-T26-5 CI 结构**
  - 新增独立 `coverage` job，与 `rust` 并行；不把覆盖率塞进 `rust` job（属性测试在插桩下变慢，会拖长每次 push 的反馈时间，也不利于定位）。
- [x] **Q-T26-6 基线不足 80% 时怎么办**
  - 本任务内补生产代码测试直到三个 crate 均 ≥ 80%；若预计超过 400 行改动，先停下来报告并拆分后续任务，**不降低阈值**。
- [x] **Q-T26-7 是否把 coverage 设为分支保护的必需检查**
  - 先在 PR 上稳定运行 1 周，再由人类在仓库设置里勾选；本任务的代码/配置不依赖该设置。
- [x] **Q-T26-8 本地可复现与脚本依赖**
  - `scripts/coverage.sh` 是本地与 CI 的唯一入口，使用 `bash` + `jq`；阈值用 `MIN_LINES` 覆盖，`--report-only` 仅供排查。文档写清首次安装命令。

## 验收标准

- [ ] **V1 基线可复现**：记录四个 crate 的 lines/regions/functions、commit 哈希、`cargo llvm-cov`/`rustc` 版本；同一提交连续两次运行，每个目标 crate 的行覆盖率差异 < 1%。命令与输出摘要写入交接记录。
  - 已完成一次（95.66 / 99.69 / 94.85，见交接记录）；仍缺第二次运行与工具版本。
- [x] **V2 三个 crate 达标**：`rcode-buffer`、`rcode-fs`、`rcode-syntax` 的行覆盖率均 ≥ 80%；`./scripts/coverage.sh` 默认退出码 0，并打印每 crate 的数值。
- [ ] **V3 失败路径有效**：`MIN_LINES=101 ./scripts/coverage.sh` 退出码非 0，打印每个目标 crate 的实际值与差值；仓库中默认阈值仍是 80（`git diff` 证明没有为了测试而改阈值）。
  - 脚本逻辑已用合成数据验证通过（退出码 1、逐 crate 差值、`--report-only` 退出 0）；真实数据的 `MIN_LINES=101` 运行待服务器执行。
- [ ] **V4 CI 产出报告**：PR 上 `coverage` job 运行成功；job 日志含每 crate 汇总表；`rust-coverage` artifact 可下载且包含非空的 `lcov.info` 与 `summary.txt`；没有 `continue-on-error`。
  - 任务已就绪，待 push 批准后验证。
- [x] **V5 排除规则正确**：报告中不存在 `tests/`、`benches/`、`src/**/tests.rs`、`src/test_text.rs` 的文件条目；四个 crate 都出现在汇总表中（`rcode-ffi` 标记为“仅报告”）。
- [x] **V6 无运行时/产物影响**：各 crate 的 `[dependencies]` 未新增；`./scripts/build-core.sh` 的构建命令未改；coverage 只在 CI job 与本地脚本中运行；APK 流程不受影响。
- [x] **V7 测试未退化**：`cargo test --workspace` 通过，测试数量不少于 `main`；未新增 `#[ignore]`；`git diff` 中没有被自动更新的 `.snap` 文件。
- [x] **V8 既有检查通过**：`cargo fmt --all -- --check`、`cargo clippy --workspace --all-targets -- -D warnings`、`./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug` 全部通过（实际命令与结果写入交接记录）。
- [x] **V9 文档同步**：`conventions.md` §4 含覆盖率命令与口径；`roadmap.md` A11 有 T-0026 落地说明；`backlog.md` 状态更新；本任务单交接记录完整。任务无 UI 变化，不需要截图。

## 计划

1. **装工具、测基线**：`llvm-tools-preview` 与 `cargo-llvm-cov` 已安装；在 `main` 上跑全 workspace 覆盖率，把每 crate 数值与低于 80% 的生产文件记入任务单（V1）。
2. **先写脚本与失败路径**：实现 `scripts/coverage.sh`（JSON 聚合 + 排除规则 + `MIN_LINES` + `--report-only`），先用 `MIN_LINES=101` 确认失败行为，再用默认阈值跑通（V3、V5）。
3. **补测试到阈值**：按基线从 `rcode-fs` 开始补生产分支测试；每补一个 crate 就重跑脚本确认数字；若总量超限，停下来拆分（Q-T26-6、V2）。
4. **接入 CI**：新增独立 `coverage` job，运行脚本、上传 artifact、设置超时；不改 `rust`/`android` 的既有步骤（V4）。
5. **回归与排除核对**：重跑 `cargo fmt`/`clippy`/`cargo test`/Gradle 检查；核对报告文件列表与两次运行差异（V6、V7、V8）。
6. **文档收尾**：更新 `conventions.md` §4、`roadmap.md` A11、`backlog.md`、crate README（如有测试小节）与本任务单；输出交接记录。

## 阻塞

- **已解除**：基线改由人类在 Debian GNU/Linux 12 服务器上运行 `bash scripts/coverage.sh` 得到（产物已复制回 `core/target/coverage/`），三个目标 crate 均远高于 80%，不需要 D 步补测。
- **仍待人类操作**：
  1. V1 要求的第二次运行（同一提交、不同时点，确认每个目标 crate 行覆盖率差异 < 1%）与服务器上的 `cargo llvm-cov --version` / `rustc --version`；
  2. V3 的真实失败路径（可在服务器执行 `MIN_LINES=101 bash scripts/coverage.sh`，预期退出码 1）；
  3. V4：批准 `git push` 本分支，确认 CI `coverage` job 绿灯、`rust-coverage` artifact 可下载（需网络审批）。
- 本机限制（已写入 `conventions.md` §4）：Termux 的 rust 在 `-C instrument-coverage` 下写 raw profile v11，而其 `llvm-profdata` 只认 v10，且 instrumented 二进制退出时 SIGSEGV，所以覆盖率只能在 Linux/CI 上测量；与仓库代码无关。

## 交接记录

- 日期：2026-12-03 13:35（Debian 基线）
- 分支与提交：`chore/m1-t26-coverage-gate`；被测代码树 = `53c7580`（仅文档变更在后，不影响 crate 代码）
- **V1 基线（一次运行）**：命令 `bash scripts/coverage.sh`（在仓库根，Debian GNU/Linux 12；工具版本与第二次运行待补，见阻塞）：

  | crate | lines | regions | functions | 门禁 |
  |---|---|---|---|---|
  | rcode-buffer | 95.66% | 95.71% | 88.70% | ≥ 80% ✅ |
  | rcode-fs | 99.69% | 99.51% | 100.00% | ≥ 80% ✅ |
  | rcode-syntax | 94.85% | 93.86% | 92.00% | ≥ 80% ✅ |
  | rcode-ffi | 96.79% | 97.36% | 97.84% | 仅报告 |

  脚本退出码 0；`summary.txt` 内容与此表一致。
- **V2 通过**：三个目标 crate 行覆盖率 95.66 / 99.69 / 94.85 ≥ 80%，默认阈值下退出码 0。
- **V5 通过（真实报告核对）**：`coverage.json` 只有 12 个文件，全部是生产文件（buffer 4、fs 1、syntax 4、ffi 3）；`lcov.info` 的 12 个 `SF:` 条目中命中排除正则（`tests|benches|examples|src/**/tests.rs|src/test_text.rs`）的为 0；四个 crate 都在汇总表中，`rcode-ffi` 标“report only”。
- **D 步结论：无需补测**。生产文件行覆盖率最低为 `rcode-buffer/src/visual.rs` 91.94%，没有任何目标 crate 的生产文件低于 80%。
- **未覆盖行清单（供后续参考，不阻塞门禁）**：`rcode-fs/src/codec.rs` 1 行（356）；`rcode-buffer` 共 65 行（history 12、lib 26、visual 27）；`rcode-syntax` 共 43 行（engine 9、language 3、session 31）；`rcode-ffi` 68 行（仅报告）。
- **V7 通过**：`cd core && cargo test --workspace` → 251 passed, 0 failed；未新增 `#[ignore]`；无 `.snap` 变更。
- **V8 通过**：`cargo fmt --all -- --check`、`cargo clippy --workspace --all-targets -- -D warnings`、`./gradlew :app:ktlintCheck :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 全部退出码 0。
- **V6 通过**：四个 crate 的 `Cargo.toml` 无变更；`scripts/build-core.sh` 无变更；覆盖率只在 `scripts/coverage.sh` 与 `coverage` CI job 中运行。
- **V9 通过**：`conventions.md` §4、`roadmap.md` A11 + 变更记录、三个 crate README、`backlog.md` 与本任务单均已更新。
- 未完成：V1 的第二次运行与工具版本；V3 的真实失败路径；V4 的 CI 验证（需 push 批准）。
- 下一步：
  1. 人类在服务器补跑一次 `bash scripts/coverage.sh` 并给出 `cargo llvm-cov --version` / `rustc --version`，以及 `MIN_LINES=101 bash scripts/coverage.sh` 的退出码；
  2. 批准 push 后确认 `coverage` job 与 artifact；
  3. 三项齐备后将状态改为 Review 并归档 backlog。

- 日期：2026-12-03 13:16（本地实现）
- 分支与提交：`chore/m1-t26-coverage-gate`，最后代码提交 `53c7580`（另含任务单/backlog 的文档提交）
- 已完成：
  - **B 门禁脚本** `scripts/coverage.sh`：一次 `cargo llvm-cov --workspace --no-report` 跑完测试，再用 `cargo llvm-cov report` 导出 `coverage.json`（`--json --summary-only`）与 `lcov.info`；`jq` 按 `/crates/<name>/` 前缀聚合 lines/regions/functions；`rcode-buffer`/`rcode-fs`/`rcode-syntax` 按 `MIN_LINES`（默认 80）检查行覆盖率，`rcode-ffi` 只报告；产物写到 `core/target/coverage/{coverage.json,lcov.info,summary.txt}`（git-ignored）。
  - **脚本逻辑已在合成数据上验证**（本机无法真实运行，见阻塞；用 `$TMPDIR` 下的合成 `coverage.json` + 伪 `cargo` 驱动脚本，未修改仓库阈值）：
    - 默认 80：`rcode-syntax` 60% → 退出码 1，打印每 crate 数值与 `by 20.00 pp`；
    - `MIN_LINES=60`：全部 ok → 退出码 0；
    - `MIN_LINES=101`：三个目标 crate 全部 FAIL 并打印差值 → 退出码 1（V3 的失败路径逻辑）；
    - `MIN_LINES=101 --report-only` → 退出码 0（仅打印）；
    - `MIN_LINES=abc` / `--nope` → 退出码 2；`summary.txt` 含表头、四个 crate 与 `line gate:` 行。
  - **排除规则正则已核对**：`/(tests|benches|examples)/|/src/([^/]*/)*tests\.rs$|/src/test_text\.rs$` 命中 `tests/**`、`benches/**`、`examples/**`、`src/tests.rs`、`src/engine/tests.rs`、`src/session/tests.rs`、`src/test_text.rs`；生产文件（`src/lib.rs`、`src/engine/mod.rs`、`src/contest.rs`、`src/codec/test_text_helpers.rs`）不命中。
  - **C CI**：`.github/workflows/ci.yml` 新增独立 `coverage` job（`dtolnay/rust-toolchain@stable` + `llvm-tools-preview`、`cargo install cargo-llvm-cov --locked`、`timeout-minutes: 30`、`Swatinem/rust-cache`、上传 `rust-coverage` artifact 保留 14 天、未加 `continue-on-error`、未改 `rust`/`android` 既有步骤）。
  - **E 文档**：`conventions.md` §4 增补覆盖率命令/口径/排除规则/阈值改动需 ADR；`roadmap.md` A11 改为 `./scripts/coverage.sh` 并注明 T-0026 落地，变更记录加一行；三个 crate README 的测试小节加入覆盖率命令。
  - **V7**：`cd core && cargo test --workspace` → 251 passed, 0 failed（20 个 test target，含 69 + 80 + 41 等）。
  - **V8（Rust 部分）**：`cargo fmt --all -- --check` 通过；`cargo clippy --workspace --all-targets -- -D warnings` 通过（5.46s）。Gradle 三项未运行，本任务无 Kotlin/UI 改动，等 CI 或需要时补跑。
- 未完成：
  - **V1 真实基线**、**V2 真实数值/补测（D 步）**、**V3 真实运行的失败路径**、**V4 CI 验证**：均被本机工具链阻塞（见“阻塞”第 1、2 条）。
  - V6 的 `./scripts/build-core.sh` 未改（`git diff` 可证），无需运行；APK 流程未触碰。
- 测试结果：
  - `cd core && cargo test --workspace` → 通过（251 passed, 0 failed）。
  - `cargo fmt --all -- --check`、`cargo clippy --workspace --all-targets -- -D warnings` → 通过。
  - `bash -n scripts/coverage.sh` → 通过。
  - 合成数据下的门禁路径（见上）→ 符合预期。
  - `bash scripts/coverage.sh`（真实运行）→ 在本机以 101 失败：`rcode_buffer ... (signal: 11, SIGSEGV)`，为本机环境问题（见阻塞）。
- 下一步建议：
  1. 人类批准方案 A（`git push` 后看 CI `coverage` job）或提供 Linux 环境；
  2. 批准 `chmod +x scripts/coverage.sh` 并补一个只改文件模式的提交（`git update-index --chmod=+x` 或 chmod 后 `git add`）；
  3. 拿到基线后：若某目标 crate < 80%，从体积最小的 `rcode-fs` 开始补生产分支测试（`core/crates/rcode-fs/src/*.rs` 的错误路径、未覆盖 `match` 臂、边界条件），每补一个 crate 重跑 `./scripts/coverage.sh`；
  4. 若合计补测 > 400 行（`conventions.md` §1），按 Q-T26-6 停下并拆成 T-0026a/b/c，本任务只交付基线 + 脚本 + CI + 已达标部分。

- 日期：2026-12-03 13:02（起草）
- 分支与提交：任务单分支 `docs/t26-coverage-gate`；实现分支拟为 `chore/m1-t26-coverage-gate`
- 已完成：任务单起草、backlog/roadmap 记录
- 未完成：基线测量、脚本、CI、补测、文档均未开始
- 测试结果：-
- 下一步建议：确认后按“计划”第 1 步测基线，再决定补测范围
