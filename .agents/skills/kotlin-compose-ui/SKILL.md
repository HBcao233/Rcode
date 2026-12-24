---
name: kotlin-compose-ui
description: Build Android UI in Kotlin with Jetpack Compose for Rcode, including screens, ViewModels, theming, and the custom editor view wrapper. Use when editing files under app/ that involve UI, state, or navigation.
---

# Kotlin + Compose UI 开发

## 何时使用
修改 `app/src/main/kotlin/**/ui/`、`state/`、`editor/`（Compose 部分）或主题相关代码。

## 原则
- 仅使用 Compose，不新增 XML 布局。
- 状态单向流动：`Event → ViewModel → StateFlow<UiState> → Composable`。
- Composable 无副作用，不直接调用 Rust。
- Rust 调用通过 `bridge/` 的封装，并在 `Dispatchers.Default` 或 `IO` 上执行。

## 步骤
1. 先读任务单与当前模块代码；编辑器相关改动同时加载 `editor-rendering` skill。
2. 为新界面定义 `UiState` 数据类（不可变）和 `UiEvent` 密封类。
3. 先写 ViewModel 单元测试（用假的 bridge 实现），再写 Composable。
4. Composable 使用 `@Preview`，且预览不依赖真实 Rust 库。
5. 字符串全部放入 `res/values/strings.xml`（英文）和 `values-zh-rCN/strings.xml`。
6. 颜色、字体、间距只从 `ui/theme/` 读取，不在页面中硬编码。
7. 运行：
   ```bash
   ./gradlew :app:ktlintCheck :app:testDebugUnitTest
   ./gradlew :app:assembleDebug
   ```

## 编辑器视图（editor/）
- 使用 `AndroidView` 或自定义 `View` 承载 Canvas 绘制，不使用 `BasicTextField` 作为主编辑器。
- `EditorView` 是组合根，具体职责拆到 Layout/Scroll/Selection/Pointer/KeyInput/Clipboard 等 controller；controller 通过 `EditorViewHost` 访问平台，不直接持有 `View`。
- 只绘制可见行及预取窗口；行数据通过 Rust 批量获取。
- 触摸、按键与 IME 输入由对应 controller 处理，直接与当前 `EditorSessionApi` 交互；不存在统一的 `EditorCommand` 层。
- IME：实现 `InputConnection`，所有文本变更通过 Rust 缓冲区完成，版本号变化后再刷新。

## 禁止
- 在 Composable 中做文件 IO、正则搜索或语法高亮。
- 在 UI 线程解码大文件。
- 使用 `GlobalScope`。
