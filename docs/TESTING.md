# 验证与送测

实机复测用 N01/N12/F38 实际档和完整日志见独立证据附件。源码 ZIP 不包含这个附件。不要以此替代历史测试输入；另见 [本地缺件及合法准备方法](status/LOCAL_FIXTURE_INPUTS.md)。本轮未运行历史 29,958 项测试。

**先问两个问题：测的哪棵树？这个证据能证明哪一层？** 不混用论坛可构建性、候选成品回归和独立实机。如无合法游戏依赖，可做文档一致性和源码审查；不做编译成功承诺。

## 1. 公开主线的可复现入口

需要 Git、Python 3.10+、JDK 21 与 Gradle Wrapper 8.10.2，游戏合法副本提供 RC8 的核心 JAR。构建文件声明 `options.release = 17`；运行时 Java 17。准备**隔离的**两套依赖路径：原版组合不要无意加载 Nex；争霸 D 使用 0.12.2d、LazyLib 3.0.0、MagicLib 1.5.6。无 `ExerelinCore.jar` 时构建明确排除两个 Nex 监听器，不能据原版编译宣布争霸已覆盖。查看原 [BUILD.md](BUILD.md) 的 Windows 与 POSIX 示例。

```sh
git rev-parse HEAD
java -version
python3 --version
export STARSECTOR_CORE="/path/to/your/starsector-core"
export STARSECTOR_MODS="/path/to/the/pinned/mods"
python3 scripts/prepare_source_build.py --game-core "$STARSECTOR_CORE"
./gradlew jar verifyEngineForkArtifact launcherJar
./gradlew test --tests 'coop.net.CoopReconnectCoordinatorTest' --tests 'coop.save.CoopSaveCheckpointTest' --tests 'coop.save.CoopGuestSnapshotStoreTest'
./gradlew test --tests 'coop.net.CoopNetFaultTest'
./gradlew test
```

要测试真正的**无网络构建环境**，先依许可准备本地测试依赖或已有 Gradle/Maven 缓存，Wrapper 的指定版本也需预备，再在本地运行 `./gradlew --offline clean test jar verifyEngineForkArtifact launcherJar`；缺依赖记录阻塞，不降低测试数。测试阶段的“离线”指无真实游戏客户端，环回多席/模拟时钟仍可使用。构建产物在工作树的 `jars/`，不要在玩家日常安装目录执行构建。制作论坛版构建还要执行 `python3 browser-launcher/scripts/build.py` 和 `python3 browser-launcher/scripts/package_game_runtime.py`；`scripts/verify_forum_build.py` 绑定旧论坛包的摘要，**不能**拿来认证第 71 批。

**第 71 批专用。** 在已授权并核验的候选源码上，额外定向例子是 `./gradlew test --tests 'coop.combat.CoopPreStartTimeout789Test' --tests 'coop.career.DebrisLostReceiptTcpTest'`。第一条覆盖预启动超期相关断言，不是 G29/F38 实机通过。公开旧树若无这些类，应申请正确源码，不要“0 个测试”就报绿。在独立解压的完整开发资料根目录 `d45dddb/`，该包自带的 `python3 verify.py /absolute/path/to/Starsector-Coop-0.3.3-d45dddb.zip` 核原 198 行、构建/主 JAR、实际离线测试 ID 及 B16 XML；它是**证据核对**，不是重新编译或游戏实测。不提供不存在的通用一键命令，也不将开发包中的专用 harness 当作公开仓库自带。

## 2. 测试边界与回归选取

| 层次 | 必要结论与所需证据 | 不能声称 |
|---|---|---|
| 静态／代码 | 实际源码、方法、许可与依赖；记录一处可审查差异 | 能启动、能联机 |
| 离线单测／制品 | 提交、ZIP/JAR 摘要、JDK/字节码、成功/失败/排除及原因；用保护表选择受影响用例 | 原生战场、真实资产结算已通过 |
| 模拟联机/故障注入 | 环回或测试替身；请求来源、操作号、轮次和切点；用可重复失效/时钟制造条件 | 两台真实客户端已通过 |
| 独立实机 | 固定制品；真正运行的 H/A（或 B）及加载来源；自然入口→实际操作→账物→冷读/重连/复存 | 跨版本沿用，或以一条局部分支代替整项 |

开发窗口只做代码审查、离线/自动化、模拟联机与故障注入。集中完整离线回归后交固定候选给独立测试窗口；测试窗口只测不修、不编译、不换包。这里没有实机操作。正式等级、间隔及烟测明细以[冻结基线目录](baseline/1.1/README.md)为准。

## 3. 必测断面

- **F38 先复验：** 第一轮权利保留；已选追击、子轮尚未共同提交，客机失联过期。房主关闭再重开原生部署窗仍不得生成船、消耗部署点或推进旧轮。对照合法共同入场、未超期恢复；分开记故事点与部署点。不拿先前未出现手动追击的场次代替命中。
- **N01：** 合法共同保存→双方全退→同代冷读重进→复存→再次全退读回。核船 ID、个人余额、货舱和每席权益。
- **N12/F12：** 三区分：受邀/已接受、正式启动、实际入场。未启动退场后有效席保存；模拟退出/保存回执丢失与重送，不能让离席者阻塞或误写。未测分支单列。
- **B16：** 扣料前、扣后货单前、货单后回执前各断线；同一原单之归属、实际扣料、货舱、只领一次、冷读继续。未知结果要核账，不能把拒绝重复操作计作已收到货。双人不替代三人接手，独立库存不与原单混账。
- **组合：** 原版双/三人、争霸 D 双/三人分别记结果，不靠全装模组制造混杂条件。目标包硬依赖/不适用必须解释；独立生涯用独立环境；4–5 人为后期目标。
- **结果格式：** 原编号、提交/制品/环境、复现步骤、有效席/代次、期望、实际、第一处差异、证据和未验证段。记为通过／失败／阻塞／未测／条件不适用；未触发不算通过，离线和真实列分开。个人存档、原始日志、第三方包不提交 Git。

## 4. 本文实际核验

核对公开、候选两份构建文件、脚本入口、命令参数及存在的测试类；在公开树运行两个 Python 构建/比对入口的 `--help`。文档包交付前另核基线逐字节、Git 树、固定 ZIP、主 JAR 及内置副本。**没有重新编译、没有重跑 Gradle 套件，没有启动游戏。** 原因是任务为整理，且公开克隆不带游戏和私有回放输入。文档校验命令为 `python3 scripts/check_collaboration_docs.py`。
