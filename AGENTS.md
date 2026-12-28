# 星际共航：开发入口

**当前状态（2026-12-28）：暂停开发与实机派单，未冻结。** [最新检查点](docs/status/CHECKPOINT_2026-12-28.md) 优先于以下历史 R3 记录。

**历史第71批交接修订 R3。** `93b606f` 是旧论坛公开底本，`d45dddb` 是当时的开发构建。源码预览分支 `review/b71-source-r3` 和注释标签 `v0.3.3-b71-dev-preview.3` 保留历史定位；协作文档及源码 PR #3、#4 已于 2026-12-23 合入 `xingji-gonghang`。R3 并非正式冻结版本，F38 P0 失败，N01/N12 仅指定分支通过。

本项目在 AyoKeito 的 Starsector Coop 上继续扩展生涯联机及同场 PvE。贡献的起点是本仓库已有的 `xingji-gonghang`，不是上游的 `main`，也不是新建空仓库。首次接手请按下面顺序阅读。公共贡献直接从 `xingji-gonghang` 开始；复现历史 R3 前先核对精确标签与 Git 对象，参见[交接方法与目录树](docs/COLLABORATION_HANDOFF.md)。

1. [当前状态与第一项任务](docs/DEVELOPMENT_STATUS.md)：先核对手里的提交。公开论坛源码和第 71 批开发候选都是 0.3.3，却不是同一棵树。不要在缺少的旧实现上代修并宣布新候选通过。
2. [正式 1.1 基线及冻结记录](docs/baseline/1.1/README.md) → [路线图](docs/baseline/1.1/04_DEVELOPMENT_ROADMAP_ZH.md)。正式四卷优先于口头进度、研究提案和旧版 README。
3. [架构与源码入口](docs/ARCHITECTURE.md) → [构建](docs/BUILD.md) → [测试与证据等级](docs/TESTING.md)。
4. [第三方兼容草案](docs/baseline/MOD_COMPATIBILITY_SUPPLEMENT.md) · [静态研究与来源](docs/research/mod-compatibility/README.md) · [服务器方案](docs/SERVER_DEVELOPMENT.md)。草案不是已上线接口，也不是当前候选发布任务。
5. [贡献流程](CONTRIBUTING.md) · [PR 模板](.github/pull_request_template.md) · [维护者审查](docs/MAINTAINER_REVIEW.md)。

**环境。** RC8（Starsector 0.98a-RC8）、Nexerelin 0.12.2d、LazyLib 3.0.0、MagicLib 1.5.6；JDK 21 编译，目标 Java 17（class 61），游戏运行用 Java 17。游戏 JAR、第三方依赖与授权示例自备。Java 主体在 `src/main/java/coop/`；测试在 `src/test/java/`；引擎适配在 `forks/`；桌面启动器在 `src/launcher/java/`，浏览器与 Steam 桥在 `browser-launcher/`。运行参数见构建文档。

**最短命令**（在已有合法 RC8 核心及依赖目录的克隆中，先设 `STARSECTOR_CORE`、`STARSECTOR_MODS`）：
```sh
git branch --show-current
git rev-parse HEAD
python3 scripts/prepare_source_build.py --game-core "$STARSECTOR_CORE"
./gradlew jar verifyEngineForkArtifact launcherJar
./gradlew test --tests 'coop.net.CoopReconnectCoordinatorTest'
python3 scripts/check_collaboration_docs.py
```
最后一条只核文档，不启动游戏，也不证明测试包通过。Windows 用 `.\gradlew.bat`，目录、完整离线计划和依赖缺失的处理见 [TESTING](docs/TESTING.md)。

**工作顺序。** 领一个原编号或设计提案 → 记录基线 SHA 与环境 → 能在本地确定的失败先有回归样例 → 最小改动 → 受影响的正／负／恢复路径 → 同候选完整离线汇总 → 独立窗口按约定实机。0.3.3 优先修 F38，守住 N01、N12/F12、B16 及既有回归；0.3.4 做生涯主线；通用接口在 0.3.4 末至 0.3.5 初逐步实施。四至五人是后续目标；提高上限不是交付。

**不可变约束。** 一个会话一份权威结果；认证后的 playerId 决定个人资产/任务，重连、重复请求不得再次扣款或派奖。未知结果先核账，不盲退或重放。禁止删校验、改断言掩盖失败、跨构建继承「通过」、将静态或离线写成实机。不要公开游戏、未授权代码/原包、凭据、玩家私人存档和未审原始日志。经脱敏的指定独立测试档与完整日志走独立附件，不进生产 Git 历史。只通过 PR 提交；维护者审核决定是否合并。
