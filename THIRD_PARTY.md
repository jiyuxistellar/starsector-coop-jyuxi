# 来源、修改与署名

| 来源 | 本仓库里的对应内容 | 声明 |
| --- | --- | --- |
| AyoKeito · Starsector Coop | 战役联机、网络、游戏适配和桌面启动器的上游基础，后续在本仓库扩展 | 根目录 `LICENSE` 保留上游 CC BY-NC 4.0 全文、Fractal Softworks 特例和第三方排除条款。原作者字段保留 AyoKeito。 |
| 手电筒_FW · BattleOnline | `CoopCombatWeaponBits.java` 的角度与开火标志位，`CoopCombatAuthorityFrameBinary.java` 的基础读写与组包设计 | 源文件保留作者注释；帧格式校验、权威选择及生涯结算由扩展处理。 |
| 手电筒_FW · BattleOnline | `CoopBattleEntityId.java` 的实体标识思路，`CoopCombatEntityStream.java` 的生成、同步、请求流程，`CoopCombatNativeWeapons.java` 对光束表现的参考 | 前述文件位于 `src/main/java/coop/combat/`。战斗实现随 Coop 源码构建，运行时不需要安装 BattleOnline。 |
| Fractal Softworks LLC · Starsector | `forks/com/fs/starfarer/` 有 10 个为模组修改的引擎/API 源文件，代码头保留来源 | 权利及模组使用范围见根许可证。编译依赖取自开发者本机的游戏安装。 |
| FormDev · FlatLaf 3.6 | 桌面界面库 | Apache-2.0；保留 `jars/FLATLAF-LICENSE.txt`。 |
| steamworks4j 1.10.0 / Valve | 可选 Steam 连接桥的依赖 | Java 包装层的 MIT 许可与制品来源见 `browser-launcher/steam/lib/`，原生 Steam API 组件保留其原权利归属。 |
| Noto Sans CJK SC | 游戏内补充汉字字形 | 字体署名及 SIL Open Font License 见 `graphics/coop/cjk/OFL.txt`。 |
| 远星汉化组及 Ivan Mac 汉化版 | 启动器记录受支持 RC8 版本的指纹与字体适配信息 | 汉化游戏本体由各自发布方提供。 |
| Gradle | 上游保留的 Wrapper | `gradle/wrapper/gradle-wrapper.jar` 内含 Gradle Wrapper 的许可声明。 |

《星际共航》的扩展开发与维护由给予舾负责。上游许可、第三方声明和文件头各自适用于对应内容。[Starsector Coop 原项目](https://github.com/AyoKeito/starsector-coop) · [BattleOnline 原作者发布页](https://www.fossic.org/thread-19733-1-1.html) · [扩展版原帖与致谢](https://www.fossic.org/thread-21822-1-1.html)
