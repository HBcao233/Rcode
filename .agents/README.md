# .agents — Agent 工作区索引

本目录记录 Rcode（暂定名）的范围、规范、协作流程与任务，供 AI agent 和人类开发者共同使用。

- 目标、范围、流程以本目录为准。
- 实现细节以代码为准；版本号以 `gradle/libs.versions.toml` 和 `core/rust-toolchain.toml` 为准。
- 发现文档与代码矛盾时不要照着过时文档做。事实性过时（路径、包名、命令）直接修正；涉及目标或范围的矛盾记录到 `tasks/backlog.md`，由人类决定。

仓库根的 `AGENTS.md` 是 agent 的入口，由 harness 自动加载，规定工具用法并指向本文件。

## 目录结构

```
.agents/
├── README.md                 # 本文件：索引与阅读顺序
├── roadmap.md                # 路线图
├── conventions.md            # 代码、提交、测试、文档规范，完成定义（DoD）
├── workflow.md               # Agent 的任务循环、权限、审批节点
├── skills/
│   ├── README.md             # skill 索引，以及如何让 harness 自动发现
│   └── <name>/SKILL.md       # 每个 skill 一个子目录
├── tasks/
│   ├── TEMPLATE.md           # 任务单模板
│   ├── backlog.md            # 任务队列、待确认问题
│   └── T-XXXX-<slug>.md      # 已领取任务的任务单
```

## 阅读顺序

每次会话必读：

1. `roadmap.md` 的“当前状态”：确认所处里程碑
2. `workflow.md`：执行流程、权限与审批边界
3. `conventions.md`：规范与 DoD（§7）
4. `tasks/backlog.md`：领取任务，或找到当前任务的条目

按任务读取：

- `skills/<name>/SKILL.md`：按 `skills/README.md` 的“典型触发”选择
- 已标记 `Reviewed` / `Done` 的任务单仅作历史记录，可能引用已删除的 architecture/glossary/ADR；执行任务时以当前文档和代码为准

## 硬性规则（摘要）

完整规则在各文档中，这里只列最容易出错的几条。

- 只做 Android。不引入 WebView 作为主 UI。
- Kotlin 负责 UI 与平台集成；Rust 负责核心逻辑。两者通过 UniFFI 通信，只有 `rcode-ffi` 对 Kotlin 暴露接口。
- 不复制 Acode 的源代码或资源；只参考界面设计思路。不得使用 “Acode” 名称、图标或商标。
- 不确定的需求先写入 `tasks/backlog.md` 的“待确认”区，不要擅自决定。
- 任何删除/移动文件、新增依赖、改动目标或里程碑范围、改包名/权限/签名、合并到 `main`，都需要人类审批（见 `AGENTS.md` 与 `workflow.md` §4）。
- 每个任务结束前必须通过 `conventions.md` §7 的完成定义（DoD），并贴出实际运行的命令和结果，不能只说“测试通过”。
- 禁止在代码注释或类型文档中提及任何与代码无关内容，包括 T编号、Q编号、提交hash

## 任务单起草规范

- 任务单按照模板 `.agents/tasks/TEMPLATE.md` 编写
- 在任务单中不要出现超长行，一行最多 80 个字符，超出折行
- 交接记录日期通过命令 `date '+%Y-%m-%d %H:%M'` 获取
- 任务单状态有且仅有 Backlog / Block / Ready / In Progress / Review / Reviewed / Done
  - 起草完成时状态仅可为 Backlog 或 Block，Backlog 表示待确认，Block 表示任务被依赖任务阻塞
  - 不要在任务单状态后面写任何内容，如 "Backlog （Q-T1-1~Q-T1-5 待确认）"，Backlog 一词已足够说明有Q待确认
- 不要在任务单中书写与任务无关的内容
- 任务单起草完成后更新 backlog，将任务单文件名填入 backlog，并精简范围描述，格式：
  - [ ] **T-XXXX <任务标题>**
    - 任务单：`T-XXXX-xxx.md` - Backlog
    - 分支：`<任务分支名>`
    - 范围：<任务梗概>
- 任务单起草完成时，交接记录中的 '已完成', '未完成', '测试结果' 三项应填 '-'，待实现agent领取任务并完成后填写
