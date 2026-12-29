# 星际共航 · Starsector Coop

**2026-12-29：0.3.3 开发检查点，未冻结、未发布。** 已恢复云端双席模组运行，并取得真实双人联机战斗证据；逐舰战备核销、自动保存及完整共同存读档仍待修复与复验。[最新开发进度](docs/status/CHECKPOINT_2026-12-29.md) · [12 月 28 日历史检查点](docs/status/CHECKPOINT_2026-12-28.md)。

**历史第71批交接修订 R3。** `93b606f` 是旧论坛公开底本，`d45dddb` 是当时的开发构建。源码预览分支 `review/b71-source-r3` 和注释标签 `v0.3.3-b71-dev-preview.3` 保留历史定位；协作文档及源码 PR #3、#4 已于 2026-12-23 合入 `xingji-gonghang`。R3 并非正式冻结版本，F38 P0 失败，N01/N12 仅指定分支通过。 [历史接手方法](docs/COLLABORATION_HANDOFF.md)

《星际共航》是 AyoKeito 的 **Starsector Coop 非官方扩展版**，由**给予舾**开发和维护。历史公开底本 93b606f 对应 FOSSIC 论坛当时的 v0.3.3 开发测试包，适配《远行星号》**0.98a-RC8**。模组 ID 为 `coop`。

原项目建立了双人生涯联机、网络通信、共享战役和桌面启动器的基础。《星际共航》在此基础上扩展了多人会话、客机参与同场 PvE 战斗、追击与战利品归属、生涯任务与重连处理，并提供中文桌面启动器、浏览器启动器及 Steam 连接桥。双人、三人可以参与测试。四人实机稳定性仍待验证。

**玩家下载与反馈**请使用[《星际共航》论坛原帖](https://www.fossic.org/thread-21822-1-1.html)。扩展版问题也可发到本仓库的 Issues，请注明模组版本、游戏版本、平台、房主或客机及复现步骤。公开贴图和日志前请移除房间口令、邀请及个人地址。

## 源码入口

| 要找的代码 | 位置 |
| --- | --- |
| 生涯、网络、战斗与任务结算 | `src/main/java/` |
| 引擎适配和冻结类校验指纹 | `forks/` |
| 中文桌面启动器、游戏版本白名单 | `src/launcher/java/coop/launcher/`，白名单在 `CoopEngineProfiles.java` |
| 浏览器启动器、本地服务与网页 | `browser-launcher/src/`、`browser-launcher/web/` |
| Steam 连接桥 | `browser-launcher/steam/src/` |
| 模组数据、资源与单元测试 | `data/`、`graphics/`、`src/test/` |

开发环境、构建命令及论坛包校验方法见[源码构建说明](docs/BUILD.md)。玩家可在原帖下载可安装版本。

## 来源与致谢

- **AyoKeito** 为 Starsector Coop 原作者。保留原始许可证、源码内声明和 `mod_info.json` 的作者字段。[上游仓库](https://github.com/AyoKeito/starsector-coop) · [许可证全文](LICENSE)
- **手电筒_FW（Flansh Wright）** 为 BattleOnline 原作者。武器状态位编码、二进制消息的基础读写与组包、实体标识和同步流程参考或改编了其工作。感谢原作者的许可和技术指导。涉及的文件逐项列在[第三方来源说明](THIRD_PARTY.md)。[BattleOnline 原帖](https://www.fossic.org/thread-19733-1-1.html)
- **来日明年**参与策划，**薄荷糖、来日明年**参与测试。感谢提交复现步骤和协助核对主客机行为的玩家。
