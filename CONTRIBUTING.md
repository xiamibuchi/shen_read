# 神羊阅读 Git 开发流程

## 从 main 开始

每项改动从远端最新的 `main` 创建独立分支，向 `main` 提交 PR。分支名使用 `<type>/<kebab-case>`，名称部分只用小写英文字母、数字和单连字符。

| 类型 | 用途 |
| --- | --- |
| `feat` | 新功能 |
| `fix` | 缺陷修复 |
| `docs`、`test` | 文档、测试 |
| `refactor`、`perf`、`style` | 重构、性能、代码格式 |
| `build`、`ci`、`chore` | 构建依赖、持续集成、仓库维护 |
| `revert` | 回退提交 |

```powershell
git fetch origin main
git switch -c fix/dictionary-download origin/main
```

从自己的 fork 开发时，以原仓库的 `main` 为基线，推送到自己的 fork。

## 提交和 PR 标题

使用 Conventional Commits。格式为 `type(scope)!: summary`，其中 `scope` 和 `!` 可省略。类型取自上表。范围可使用小写字母、数字及 `.`、`_`、`/` 和 `-`，以字母或数字开头。摘要用中文或英文说明具体改动。破坏兼容性的改动用 `!` 标记，并在正文的 `BREAKING CHANGE:` 段落写清影响和迁移方式。

```text
feat(reader): 增加书签跳转
fix(dictionary): 下载失败时保留已安装词典
docs: 更新设备测试说明
feat(sync)!: revise progress payload
```

提交聚焦于一个改动。按范围运行 [本地检查](docs/DEVELOPMENT.md#三常用检查)，再检查分支名和本次提交。

```powershell
git add <files>
git commit -m 'fix(dictionary): keep the installed dictionary after a failed update'
python tools/check_git_conventions.py --base origin/main
git push -u origin HEAD
```

## 评审和合并

1. 开 PR 时写明改动目的、验证结果和相关 Issue，按需附截图或迁移说明。可以用 Draft PR 提前跑 CI。
2. PR 检查分支名、提交标题和 PR 标题，范围从目标分支到本次 PR 的提交。同步 `main` 产生的 merge commit 跳过标题检查。
3. 更新分支时，个人分支可以 rebase 到最新的 `main`，共享分支用 merge 同步。完成评审并通过适用的 CI 后使用 **Squash and merge**，以 PR 标题作为合并提交摘要。合并后可删除开发分支。

## CI

面向 `main` 的 PR 和 `main` 上的推送会运行格式检查、静态分析、架构测试、Android 和 JVM 单测、APK ABI 校验，以及网页和编辑器的构建或测试。x86_64 模拟器测试通过 GitHub Actions 的 **Android emulator tests** 工作流手动运行。词典格式检查按改动路径触发，词典发布通过单独的手动工作流运行。

仓库维护者可以在 GitHub 为 `main` 配置 ruleset，要求通过 PR 合并，并将常驻的 CI 检查设为必需状态检查。词典格式检查按路径运行，适合在相关 PR 中核对结果。
