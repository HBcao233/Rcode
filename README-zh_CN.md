<div align="center">
  <h1>Rcode - Android 代码编辑器</h1>
  <img src=".github/logo.png" width="250">

  [![](https://github.com/HBcao233/Rcode/actions/workflows/ci.yml/badge.svg)](https://github.com/HBcao233/Rcode/actions/workflows/ci.yml)

</div>

Android 原生高性能代码编辑器。UI 使用 Kotlin + Jetpack Compose，核心逻辑使用 Rust，两者通过 [UniFFI](https://mozilla.github.io/uniffi-rs/) 连接。

[English](README.md) | 简体中文

> 状态：M1 (已达成), **M2 (进行中)**。

- [x] 打开文件/保存文件
- [x] 可见行渲染
- [x] 光标（触摸）
- [x] 选区
- [x] 底部快捷按钮
- [x] 实体键盘输入
- [x] 实体鼠标输入
- [x] 行号显示
- [x] 软换行
- [x] 草稿恢复
- [x] 代码高亮
- [ ] 多标签页
- [ ] 文件树
- [ ] 搜索
- [ ] 全局搜索
- [ ] 主题
- [ ] 设置
- [ ] 文件变化检测

## 目录结构

```
app/        Android 应用（Kotlin、Compose）
core/       Rust workspace；只有 crates/rcode-ffi 暴露给 Kotlin
scripts/    构建辅助脚本（build-core.sh）
```

## 环境要求

- JDK 17（或使用 JDK 21 工具链并设置 `jvmTarget` 17）
- Android SDK（compileSdk 36）和 NDK 29
- Rust stable，目标平台 `aarch64-linux-android`
- `cargo install cargo-ndk --locked`

## 构建

```bash
# Rust 核心 + UniFFI 绑定（Gradle :app:buildCore 也会自动执行）
bash ./scripts/build-core.sh

# Debug APK
./gradlew :app:assembleDebug

# 检查
(cd core && cargo fmt --all -- --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)
./gradlew :app:ktlintCheck :app:testDebugUnitTest
```

## AI 辅助开发

本项目使用 AI/LLM 辅助开发。若你对此介意，请勿使用本项目。

## 人类与 Agent 协作流程

人类在本项目中与编码 Agent 协作时，遵循以下步骤：

1. **起草任务单。** 让 Agent 起草任务单，并提交到 `docs/t233-xxx` 分支。此时任务单仅用于讨论，尚未确认。
2. **确认任务单。** 人类对任务单中的内容、待确认选项以及实现计划进行 Review，明确任务单中的需求与预想是否一致。确认无误后，将任务单提交到 `docs/t233-xxx` 分支。
3. **领取任务。** 让 Agent 从已确认的任务单中领取任务，并创建新分支开始工作。
4. **审查结果。** 人类对 Agent 修改的代码进行 Review，并在实机上进行检验。

## 文档

- [`docs/development.md`](docs/development.md)：环境配置与故障排查
- [`CONTRIBUTING.md`](CONTRIBUTING.md)：工作流与完成定义
- [`CHANGELOG.md`](CHANGELOG.md)
- [`.agents/`](.agents/README.md)：目标、路线图、架构、ADR

## 许可证

以 MIT OR Apache-2.0 双许可证发布。
