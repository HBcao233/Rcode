# platform/settings — 持久化设置（T-0048）

职责：用 `androidx.datastore:datastore-preferences` 保存用户设置，并在文件缺失、
损坏或含非法值时退回默认值。本模块只提供存储层，不读取也不修改编辑器的运行时
状态（其它设置接线见 T-0049，主题见 T-0050；Tab 行为已由 T-0064 只读消费）。

本文件保存的是**全局层**。按 ADR-0008，设置优先级为“默认（代码）→ 全局（本模块）
→ 工作区（M3 预留 `.rcode/settings.toml`）→ 会话（内存）”：`MoreMenu → Settings`
设置页只读写全局层；`EditorMenu` 的修改是会话临时值，**不得**调用本模块的 setter
或写入 DataStore。其中 `theme_mode` 是全局层专属键：没有工作区或会话覆盖（ADR-0008），
唯一写入入口是设置页的“主题”页（`MainViewModel.setGlobalThemeMode`）。

| 类型 | 职责 |
|---|---|
| `PreferenceKeys` | 唯一的键名与键类型常量；任何地方都不得再写字面量。 |
| `SettingsDataStore` | 进程内唯一的 `DataStore<Preferences>` provider，安装损坏处理器；`create(file, scope, logger)` 供 JVM 测试使用临时文件。 |
| `DataStoreSettingsRepository` | `state.SettingsRepository` 的 DataStore 实现：逐键读取与回退、每个 setter 一个事务、读失败时 `catch` 并发射默认值。 |

模型与接口在 `state/`：`PersistedSettings`（不可变默认值 + 夹取/枚举回退）、
`ThemeMode`、`SettingsRepository`。

## 文件位置与单实例

- 文件名：`filesDir/datastore/rcode_settings.preferences_pb`（`PreferenceKeys.FILE_NAME`
  不含扩展名，DataStore 自行追加）。
- 一个 DataStore 文件在每个进程只能创建一次。生产代码必须通过
  `SettingsDataStore.get(context, logger)` 获取实例；重复调用返回同一个对象，不会抛
  `IllegalStateException`。
- 工作区状态（T-0041）使用独立文件 `rcode_workspace.preferences_pb`，**不**共享本
  文件，也不得在本模块添加工作区键。

## 键与默认值

| key | 类型 | 默认 | 合法值 / 夹取 | 消费任务 |
|---|---|---|---|---|
| `text_size_sp` | Int | 14 | 8..32，四舍五入（复用 `EditorViewSettings.normalizeTextSize`） | T-0049 |
| `line_numbers` | Boolean | `true` | — | T-0049 |
| `soft_wrap` | Boolean | `false` | — | T-0049 |
| `font_family` | String | `"monospace"` | 仅 `monospace`，其它回退默认 | T-0049 |
| `tab_width` | Int | 4 | 1..8 | T-0064 |
| `soft_tabs` | Boolean | `true` | — | T-0064 |
| `theme_mode` | String | `"system"` | `system` / `light` / `dark`，其它回退 `system` | T-0050（已接线） |
| `settings_version` | Int | 1 | 保留给未来迁移 | — |

`tab_width` 只影响已有 `\t` 的显示宽度和 `soft_tabs` 插入的空格数；一个空格始终
占 1 列。`soft_tabs` 只影响未来的 Tab 键输入。两者都**不改写**已有 `\t` / 空格，
不做缩进转换或重排（ADR-0007）。

读取时逐键独立回退：缺键、类型不匹配（例如 Int 键里存了字符串）、未知枚举都不会
抛异常，只让该键回到默认值；已存储的数字仍会再夹取一次。

## 主题冷启动提示（T-0050）

`theme_mode` 必须以第一帧就正确，否则选“深色”冷启动会先闪一下浅色。DataStore 只能以
`Flow` 读取，而本模块禁止主线程 `first()`，所以设置 Flow 会把 `theme_mode` 镜像到一个
单行文件 `filesDir/theme_mode.txt`（`ThemeLaunchHint`）：

- `MainActivity.newMainViewModel()` 在 `setContent` 前同步 `read()`（几字节，一次/进程），
  据此选 `RcodeTheme_Light` / `RcodeTheme_Dark` 平台主题，并作为
  `MainViewModel.initialThemeMode` 的第一帧值。
- 设置 Flow 每次发射后由 `MainViewModel` 异步回写（临时文件 + rename）。
- 它**不是**事实源：缺失、不可读或未知值一律回退 `system`，DataStore 到达后纠正；
  删除该文件只会多一次首帧颜色回落，不会丢设置。

## 损坏与线程

- 文件损坏时 `SettingsDataStore` 安装的 `ReplaceFileCorruptionHandler` 记录一条
  `rcode-settings` 日志、用空 Preferences 替换文件，读者随即看到默认值，后续写入
  会重新生成合法文件。
- 其它读失败由 `DataStoreSettingsRepository.settings` 的 `catch` 记录并以默认值
  发射一次，不终止调用方的收集；重新收集或写入后恢复。
- 所有 I/O 在 DataStore 的 IO 协程上执行；调用方只用 `Flow`/`suspend`。本模块没有
  `runBlocking`，也不允许在主线程调用 `first()`。

## 接入方式

```kotlin
val repository: SettingsRepository =
    DataStoreSettingsRepository(SettingsDataStore.get(context, ::log), ::log)
```

T-0064 在 `MainActivity` 注入这一实例，`MainViewModel` 只读收集 `tab_width` / `soft_tabs` 作为全局基线，并在活动标签激活时安装到 Rust 视觉索引；**不调用任何 setter**。

T-0049 已把全部键接入：`MainViewModel` 收集 `settings` 作为全局层，按 ADR-0008 与当前标签的内存覆盖合并成 `EditorViewSettings`。**唯一**写本模块的入口是 `MoreMenu → Settings` 设置页（`MainViewModel.setGlobal*`，一次只调用一个 setter）；`EditorMenu` 的会话临时值只写 `state/TabSettingsOverrides`，不调用本模块、不写草稿或会话快照。设置页始终显示本 Flow 的值，写入失败只记日志，不做乐观更新。

`theme_mode` 由 `MainActivity` 直接订阅：`RcodeTheme(resolveDarkTheme(themeMode, isSystemInDarkTheme()))`
同时切换 Material scheme 与 `ui/theme/ThemePalettes.kt` 的浅/深色板，`EditorView.setColors`
负责重涂编辑器；它不经过 `EditorViewSettings`/`SettingsMerge`，因此也没有按标签的主题覆盖。
