# 如何贡献

**先确定你能做哪类工作。** 文档、接口设计、公开论坛版本的问题可从公开主线开始。针对第 71 批的修复须先由维护者提供或同步经过核验、可合法分发的对应源码；如果 clone 后只有 `93b606f`，不要把它当 `d45dddb`。不能取得候选时，提交设计或复现提案并标注待核，不上传内部包。状态及两个完整 SHA 在 [开发状态](docs/DEVELOPMENT_STATUS.md)。

## 建立可追踪的分支

在 GitHub 上 Fork **jiyuxistellar/starsector-coop-jyuxi**，选择包含 `xingji-gonghang` 的分支范围。若 Fork 默认只保留另一分支，可从官方目标分支创建工作分支。下面 `YOUR_ACCOUNT` 替换成自己的账号：

```sh
git clone https://github.com/YOUR_ACCOUNT/starsector-coop-jyuxi.git
cd starsector-coop-jyuxi
git remote add project https://github.com/jiyuxistellar/starsector-coop-jyuxi.git
git fetch project xingji-gonghang
git switch -c docs/issue-123 project/xingji-gonghang
git rev-parse HEAD
```

1. 在 Issue 留下编号、环境、拟改模块、复现条件、已有证据和验收标准。等确认没有重复认领，再开始较大改动。开放设计不代表专服实现或合并已获批准。
2. 一个分支解决一个问题或一组同因问题；示例分支名 `fix/F38-expired-round`。提交标题如 `fix(F38): 撤销未共同入场的过期轮部署许可`。保留作者/共同作者、来源、原始 Git 历史及第三方声明，不伪造历史或提交人。
3. 同步上游项目主线用 `git fetch project xingji-gonghang`；在个人工作分支处理冲突，避免重写共享提交。提交前审查 `git diff --check` 和 `git diff --cached`，只加入任务相关文件。
4. 按 [测试说明](docs/TESTING.md) 列出实际命令、精确构建、覆盖与未覆盖。提供去标识化的最短步骤、前后账目与断言；不要附私人日志、玩家档、受限资源或编译依赖。
5. 推送到 **个人 Fork 的工作分支**（例如 `git push -u origin HEAD`）；GitHub 创建 PR，**base repository** = `jiyuxistellar/starsector-coop-jyuxi`，**base branch** = `xingji-gonghang`。核实页面目标后填写 [模板](.github/pull_request_template.md)。不要给 AyoKeito/main 提此项目的变更。
6. 回应维护者评审；测试证据若来自不同提交，应分开记录。不得自行推送主线、合并、发布、改保护规则或把分支构建署名为正式版本。是否合并、上线以及冻结，由项目负责人决定。

## 权属与外部材料

请先读 [LICENSE](LICENSE) 和 [THIRD_PARTY.md](THIRD_PARTY.md)。项目本身适用现有 CC BY-NC 4.0 和许可文本中的条款、例外；第三方游戏、模组、素材各有自己的条款。提交者确认有权按适用许可贡献，保留上游署名、改动记录与出处。许可不清的内容不打包，提供合法原发布页与独立分析。安全公开的技术结论可以进仓库，私人链接、日志和未授权源码不能。
