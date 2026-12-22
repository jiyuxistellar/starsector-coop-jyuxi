# 星际共航 · 正式开发基线 1.1 补充说明
## 第三方模组优先适配与通用兼容接口规范（评审稿）

日期：2026-12-22（北京时间）  
依据：正式 DB-1.1、BATTLE-1.1、CAREER-1.1、ROADMAP-1.1；静态研究对照构建 d45dddb。  
性质：补充评审稿，不替换、不重新冻结基线1.1；经项目负责人审核后纳入后续开发规范。  
适用范围：星际共航0.3.4收尾至0.3.5初期；目标游戏 0.98a-RC8、势力争霸 0.12.2d、LazyLib 3.0.0、MagicLib 1.5.6；按仓库构建文件使用 JDK21 编译、Java17 运行/目标字节码。环境升级另行评审。

## 1. 目标与开发时序

目标不是为每一个模组单独重写一套网络协议，而是研究、识别并复用原版与势力争霸的公开接口、数据注册、生命周期、监听器和业务操作；对确实不同的玩法，才使用最小范围扩展。模组能够与势力争霸共存，不意味着已支持星际共航多人同步。

- **0.3.3：** 只处理当前稳定化、P0、旧通过回归与既定验收；禁止把第三方兼容框架扩展混入冻结候选。
- **0.3.4主体：** 完成正式基线已有生涯玩法，保留已有同步/事务/玩家归属/任务/存读档职责；设计时避免新增硬编码，但不额外承诺完整第三方适配。
- **0.3.4末尾／0.3.5初期：** 在前一阶段达到既定退出门槛后，先审查现有接口及本表，统一识别与注册契约，建立可复用通用层；按类别扩展。选取代表模组验证后再扩大，最后处理真正特殊的业务差异。不得仅因计划日期到达跳过稳定性门槛。
- **0.3.5：** 按表A推进各模组的逐项功能及独立实机验收。发现新共性时更新分类接口，避免重复写不同模组的同类业务。任何基线变更及公共仓库合并需负责人审核。

## 2. 表A：预计适配检查表（优先顺序）

原截图共26项；少女星域为另行补充，合计27条候选/环境记录。此前确定的优先批次是原编号中21项再加少女星域，共22项；其中21个原包已入库并静态研究，FSF未取得且按用户要求暂停下载。原表中的势力争霸是基准环境，不计入第三方数量；其他四项留作储备。此表保留原编号和优先批次编号，避免研究索引与截图编号混用。

证据等级 A=有专门联动/依赖记录；B=局部或旧版联动；C=共存或相关记录；D=之前公开说明待确认。证据等级是当时公开资料的排序依据，静态研究可能补充证据。研究分类“直接/有条件/类别/专项”是整包最难路径的保守工作量估计，可经二次去重调整，不能视为已实现；本表所有目标的联机验收状态均为未验收。

| 优先序 | 原号 | 模组 | 入库版本 / 内部游戏版本 | 原证据等级 | 预估 | 可复用机制及须确认的例外 |
|---|---|---|---|---|---|---|
| 1 | 1 | 泰兰船包 | 1.4 / 0.98a | A | 专项 | 势力、佣兵、采矿；军团觉醒改外交参数，需按世界记录一次，另核剧情核心交付及换档残留。 |
| 2 | 3 | Moci的随意之作 | Beta5.1 / 0.98 | A | 专项 | 开局和背景目录、佣兵合同；个人原型解锁、开局舰及背景奖励按玩家独立保存。 |
| 3 | 4 | 让小飞机再次伟大 | 2026.11.22（发布附件11.23） / 0.98a-RC8 | A | 专项 | 争霸开局、采矿与市场；需争霸和工业革命。兑换绑定旧舰与新舰，移动殖民地要能恢复位置和产权。 |
| 4 | 6 | 工业革命 | 4.1.b / 0.98a | A | 专项 | 工业清单、易主与外交事件；使馆、雷区及占领副作用需专门核对，保存失败时还要恢复临时移除的对象。 |
| 5 | 8 | 地貌改造 & 空间站建设 | 10.0.9 / 0.98a-RC7 | A | 专项 | 建设队列、市场条件、材料扣付；空间站实体、轨道、市场绑定和地貌阶段须能恢复。现有原版设施表不足。 |
| 6 | 9 | 更大的殖民地 | 2.1.b / 0.98a | A | 类别 | 工业列表、市场条件、建设队列；增加殖民地经济结果核对。页码留在本机，超限建筑的维护费惩罚按房主结果结算。 |
| 7 | 10 | 重生 | 2.6.0 / 0.98a-RC8 | A | 专项 | 规则注册、事件和权益记录；隔离个人跨档继承和全房规则，复仇加成不能由每席各写一次。 |
| 8 | 13 | 布塔赫联盟 | 1.1.7 / 0.98a-RC8 | A | 类别 | 势力、固定图、开局舰队；增加脚本开局结果同步。房主一次选址并记位置与发舰结果。另核引导目标能否按玩家分离。 |
| 9 | 15 | 侵染威胁 | 0.60 / 0.98a | A | 专项 | 势力、开局与战略池读取；核实 threat_hq 来源，单独跟踪巡逻监听器及舰队资源池扣返，防止重复。 |
| 10 | 17 | 恶魔航电（原汁原味） | 3.0.6 / 0.98a-RC8 | A | 专项 | 普通舰队交互、战果与结算；特殊对话子类不满足普通追击的类名筛选。模拟战、旗舰处理和战后回返要单独判定。 |
| 11 | 19 | 星际小卖部 | 0.5.8b / 0.98a-RC8 | A | 专项 | 采矿、市场和地面战事件；救援和镇压同时牵涉个人物资与世界局势。校验同键出生点、特殊矿物及剧情奖励。 |
| 12 | 22 | 星际帝国 | 2.6.9 / 0.98a-RC8 | A | 专项 | 势力、开局、市场及特工报价；泰坦打击会改市场条件及声望。核实授权与一次性结果，另核实际偷船价格。 |
| 13 | 25 | 边境秘闻 | 0.15.1 / 0.98a-RC8 | A | 专项 | 任务登记、开局背景、权益账；绑定 Sierra、相关舰船、任务阶段和特遣队权限，断线补领不能复制唯一角色。 |
| 14 | 11 | 黑石船坞 | 0.9.5_cn0.4.5 / 0.98a-RC8 | B | 专项 | 势力、市场及酒馆入口；酒馆分支会向本地玩家增减舰船、支付货币和物品。绑定任务所有人和船只实例，另核月度库存。 |
| 15 | 18 | 骤雨军事公司 | 3.3.8 / 0.98a-RC6 | B | 专项 | 地面战回合、佣兵及易主事件；新增 cataphractStrike 动作。核对个人舰船战备消耗、伤害、停产及移交前旧主。 |
| 16 | 21 | 卢德骑士团 | 1.4.0 / 0.98a | B | 专项 | 联盟投票、外交和市场变动；永久联盟、关系下限与市场返还要保留因果关系。和平返还不能触发入侵分账。 |
| 17 | 补 | 少女星域 | 4.2.0 / 0.98a-RC8 | B | 直接 | 资源清单、加载顺序、肖像引用；按人物稳定 ID 显示，检查目标势力缺失时的资源回退。未见新增玩法写入。 |
| 18 | 12 | 光环动力 | 1.8.0-fix5 / 0.98a | C | 专项 | 固定图开局、市场及特工修正；区分市场从未生成与合法销毁，旧档补建时防止重复生成、重置剧情或发舰。 |
| 19 | 14 | FSF军事公司 | 5.1rc1-08（附件名） / 未核包内；发布帖标RC8 | C | 暂停；未取包 | 不下载、不研究；保留候选 |
| 20 | 16 | 风险矿业 | 0.5.0e / 0.98a-RC8 | C | 专项 | 采矿、棱镜估值、联系人信息；特殊兑换和联系人任务需绑定点数、蓝图和玩家身份，分支可达性待核。 |
| 21 | 26 | 远行之路 | 0.3700 / 0.98a-RC8 | C | 专项 | 军官快照、舰队归属与战斗结算；分开记录战斗阵营、临时控制和永久产权，防止本地军官清理影响其他玩家。 |
| 22 | 2 | 大豆船包 | 0.1.98.85 / 0.98a-RC8 | D | 有条件 | 船武器定义、采矿强度、原生战斗状态；校验无人机自毁和反相位效果只由战场权威生效，矿物到账与耗竭分别查账。 |
  
### 未纳入首批（保留原始记录，不扩大本轮授权）

| 原号 | 模组 | 定位与计划 |
|---|---|---|
| 5 | 势力争霸 | 基础环境，0.12.2d；按现有正式基线持续验收，不计第三方 |
| 7 | 大远征 | 独立生涯，另立环境/方案；不等同于禁止与争霸共装 |
| 20 | 人之领相位研究所 | 后续储备，未入选本轮原包研究 |
| 23 | 军官捕获 | 后续储备，重点核对军官归属 |
| 24 | 弹道提示 | 后续储备，先确认准确 mod ID 与功能 |

版本警示：让小飞机再次伟大硬依赖势力争霸及工业革命，纯原版单独组合不适用；地貌改造10.0.9内部标RC7、骤雨3.3.8内部标RC6，Moci标0.98，不得冒充RC8实机通过；更大的殖民地锁2.1.b，不能套用2.1.c的0.98.5a修复记录。真实版本、依赖、哈希、启用顺序须在每次验收前核实。

## 3. 表B：兼容机制识别清单（43条，沿用研究编号）

来源于21包原件静态扫描及争霸/原版公开接口、d45dddb源码对照。21/21原包哈希一致，17个存在争霸专用关联，15个直接引用争霸类型/成员，16个贡献争霸配置，14个使用势力注册，9个有争霸主动识别第三方证据；各统计重叠。研究共123个不同的目标包与符号组合、228个按类计签名关联；不是123套接口。下列覆盖数为静态证据数量，不是调用次数或实测结果，亦不表示该机制的所有分支均使用。候选机制覆盖0表示本批未找到明确使用证据，不能标为实际接入。接口名称仅供研发定位，不要求照搬其内部实现。

| 编号 | 原研究分类 | 识别机制 | 静态关联包数 | 识别规则/接口/配置 |
|---|---|---|---|---|
| B01 | 通用 | 原版加载与重入 | 19 | ModPlugin.onGameLoad(boolean newGame) · onNewGame() · onNewGameAfterProcGen() · onNewGameAfterEconomyLoad() · onNewGameAfterTimePass() |
| B02 | 通用 | 存在性检测 | 14 | ModManagerAPI.isModEnabled(String id) → boolean，id 为 nexerelin |
| B03 | 通用 | 显式硬前置 | 1 | mod_info.json → dependencies[].id = nexerelin 与 IndEvo |
| B04 | 通用 | 争霸类型或方法直接关联 | 15 | 活动 JAR 的父类、接口、外部成员引用 → exerelin.* 或原版命名空间下的 Nex_* 类 |
| B05 | 通用 | 争霸配置贡献总集 | 16 | data/config/exerelin/、exerelinFactionConfig/ 或 modSettings.json 的 nexerelin 下有效数据 |
| B06 | 通用 | 势力注册 | 14 | mod_factions.csv[faction] → NexUtilsFaction.doesFactionExist(String) → NexFactionConfig(String) → <factionId>.json |
| B07 | 通用 | 固定星图与随机星图 | 10 | SectorManager.getManager() → boolean isCorvusMode() |
| B08 | 类别 | 初始外交关系 | 13 | NexFactionConfig.startRelationships · fillRelationshipMap(settings, …, "startRelationships") |
| B09 | 类别 | 外交特征与权重 | 12 | diplomacyTraits[]、diplomacyPositiveChance、diplomacyNegativeChance |
| B10 | 类别 | 开局舰队表 | 12 | NexFactionConfig.loadStartShips(JSONObject) 解析 startShipsSolo / CombatSmall 等 startShips* 键 |
| B11 | 类别 | 初始特殊物品 | 9 | startSpecialItems → NexFactionConfig.loadStartSpecialItems |
| B12 | 类别 | 工业种子 | 11 | industrySeeds → NexFactionConfig.industrySeeds，id / mult / count / roundUp |
| B13 | 类别 | 固定星图出生点 | 6 | corvus_spawnpoints.csv[faction,system,entityID] → ExerelinCorvusLocations.SPAWN_POINTS |
| B14 | 类别 | 脚本化开局 | 8 | customStarts.json → starts[].id / className → CustomStartDefs.loadCustomStart(String,InteractionDialogAPI,Map<String,MemoryAPI>) → CustomStart.execute(dialog,memoryMap) |
| B15 | 类别 | 角色背景 | 2 | character_backgrounds.csv[id,plugin] → CharacterBackgroundLoader.load() → BaseCharacterBackground.onNewGameAfterTimePass(FactionSpecAPI,NexFactionConfig) |
| B16 | 类别 | 佣兵公司 | 3 | mercConfig.json → companies.<companyId> → MercDataManager.loadDefs()，含可选 requiredMods |
| B17 | 类别 | 特遣队命名 | 3 | specialForcesNamerClass → SpecialForcesNamer.getFleetName(CampaignFleetAPI,MarketAPI,PersonAPI) → String |
| B18 | 类别 | 采矿装备 CSV | 2 | mining_ships.csv / mining_weapons.csv，id、strength、hidden → MiningHelperLegacy |
| B19 | 类别 | 采矿装备 MagicSettings | 5 | modSettings.json → nexerelin.mining_ship_strengths / mining_weapon_strengths → MagicSettings.getFloatMap → putAll |
| B20 | 类别 | 矿物与殖民估值 | 1 | mining_resources.csv 与 conditions_to_commodities.csv 以 id 映射商品列；第三方再扩展 OUTPUT_COMMODITIES |
| B21 | 类别 | 地面战规则 | 2 | groundBattleDefs.json → GBDataManager.loadDefs()，conditions.*.plugin / abilities.*.plugin |
| B22 | 类别 | 谍报与工业 | 1 | agentConfig.json → industrySuccessMods / industryDetectionMods → CovertOpsManager.getIndustrySuccessMult(Industry) / getIndustryDetectionMult(Industry) |
| B23 | 专用 | 偷船费用覆盖疑点 | 1 | agent_steal_ship_mults.ii_olympus=3 → CovertOpsManager.getStealShipCostMult(String) |
| B24 | 类别 | 规则事件插入 | 5 | data/campaign/rules.csv → ExerelinNGCStep3 / nex_* 选项 / Nex_MercMeetBlurb / $entity.nex_sfIntel 等 |
| B25 | 类别 | 市场变更调用 | 2 | SectorManager.transferMarket(MarketAPI,FactionAPI,FactionAPI,boolean,boolean,List<String>,float[,boolean silent]) |
| B26 | 类别 | 市场变更监听 | 1 | InvasionListener.reportMarketTransfered(MarketAPI,FactionAPI,FactionAPI,boolean,boolean,List<String>,float) |
| B27 | 类别 | 争霸主动识别第三方 | 9 | 争霸自身代码、规则或列明目标 ID 的有效数据；不含通用合并与注释 |
| B28 | 类别 | 玩家开局势力 | 8 | PlayerFactionStore.setPlayerFactionIdNGC(String) / getPlayerFactionIdNGC() |
| B29 | 类别 | 势力配置运行时访问 | 4 | NexConfig.getFactionConfig(String) / getFactionConfig(String,boolean) |
| B30 | 类别 | Memory 协议线索 | 9 | MemoryAPI.set / get / contains，$nex_* 常量存在于有效类文件 |
| B31 | 通用 | 原版存档边界 | 5 | ModPlugin.beforeGameSave() / afterGameSave() / onGameSaveFailed() |
| B32 | 类别 | 争霸侧工业注册 | 2 | industryClassDefs.csv[id,class,priority,special,requiredMod] → NexMarketBuilder.loadIndustries() |
| B33 | 专用 | 争霸向重生注册规则 | 1 | UNGP_rules.csv[id,effectPlugin] → UNGP_RuleInfoLoader.loadAllRuleInformation() → UNGP_BaseRuleEffect |
| B34 | 专用 | 特殊交互与战后回返 | 1 | CampaignPlugin.pickInteractionDialogPlugin(SectorEntityToken) → NexFleetInteractionDialogPluginImpl.backFromEngagement(EngagementResultAPI) |
| B35 | 专用 | 巡逻路线与舰队资源池 | 1 | FleetPoolHelperListener.reportRouteAdded(RouteManager.RouteData) · ResourcePoolManager.getCurrentPool(String) / modifyPool(String,float) |
| B36 | 专用 | 联盟、外交直接修改 | 2 | AllianceManager.createAlliance(String,String,Alignment) → Alliance.addPermaMember(String) / DiplomacyManager.adjustRelations(FactionAPI,FactionAPI,float,RepLevel,RepLevel,RepLevel) |
| B37 | 专用 | 全局集合扩展或排除 | 4 | ADMIN_POSTS / OUTPUT_COMMODITIES / NO_MILITARY_MARKET / NO_TRANSFER_FACTIONS / NO_BLACK_MARKET |
| B38 | 专用 | 地面战主动技能 | 1 | AbilityPlugin.activate(InteractionDialogAPI,PersonAPI) → GroundBattleRoundResolve.distributeDamage 与个人舰 CR 变化 |
| B39 | 通用 | 原版 API 或表现层，未定位争霸专用入口 | 4 | MarketAPI / EveryFrameScript / .faction.portraits |
| B40 | 候选 | 争霸生命周期转发 | 0 | ModPluginEventListener.onGameLoad(boolean) / beforeGameSave() / afterGameSave() / onGameSaveFailed() 及三个新档后置回调 |
| B41 | 候选 | 默认地面战回调 | 0 | GroundBattleCampaignListener.reportBattleStarted / reportPlayerJoinedBattle / reportBattleEnded(GroundBattleIntel) 与 reportBattleBeforeTurn / reportBattleAfterTurn(GroundBattleIntel,int) |
| B42 | 候选 | 联盟、战略、特工事件 | 0 | AllianceEventListener.reportAllianceFormed(Alliance,FactionAPI,FactionAPI) / StrategicAIListener.reportStrategyMeetingHeld(StrategicAI) / AgentActionListener.reportAgentAction(CovertActionIntel) |
| B43 | 候选 | 任务跳过与链插件 | 0 | questSkip.json → questChains / quests / plugin → QuestChainSkipEntry.initEntries() 与四阶段回调 |

## 4. 表C：面向星际共航的通用契约规划（拟定，不是已实现的 API）

设计时按行为和状态领域去重，而不是按模组名硬编码。通用层负责注册、授权、事件、命令、资产、存储；类别扩展负责不同玩法的数据结构与业务规则；专用适配只提交独有事件和参数，复用同一事务通道。未知业务不得静默判兼容、不得跳过权限或验收。

| 规划编号 | 通用领域 | 对应B证据 | 现有代码与主要缺口 | 统一预期及代表验证 |
|---|---|---|---|---|
| G01 | 模组识别/配置/资源 | B01–06, B39–40 | CoopHandshakeManifest、CoopOptionalModDataParity：已采集启用信息，固定数据路径；扩动态有效配置与实际摘要 | 同版本资源与配置一致；缺依赖/版本差异明确拒绝或降级；少女星域、大豆 |
| G02 | 世界生成与实体注册 | B06–07, B13–15, B28–29 | CoopNexWorldgenProfile（26字段）、CoopWorldDelta、CoopNexStableIds；去除固定开局/实体名单限制 | 势力、开局、舰队/市场稳定ID；房主一次创建、客机应用结果；布塔赫、光环、地貌改造 |
| G03 | 外交、联盟与世界事件 | B08–09, B25–27, B30, B36–37, B42 | CoopNexEventJournal、NexAllianceVoteListener；联盟部分回调为空，补统一结果事件 | 新增势力无需独立同步；识别外交原因与市场易主，和平返还不得误作入侵；泰兰、卢德 |
| G04 | 个人资产与交易事务 | B10–11, B16, B18–20, B22–24 | CoopMarketSync、CareerAssetCheckpoint、CareerEntitlements、CoopNexCommandLedger；主机资金通道不可直接用于个人扣付 | 统一赠送、兑换、扣款、发船、货物/蓝图/军官权益；绑定playerId与操作号，一次提交、补发回执；黑石、Moci、MFGA、风险矿业 |
| G05 | 殖民地/市场/建造及持久实体 | B12, B20–22, B25–26, B32, B37 | CoopColonySync、CareerFacilityConstruction；现有设施类型有限 | 建设、材料、维护费、空间站/轨道/市场变更和保存恢复；工业革命、更大的殖民地、地貌改造 |
| G06 | 任务与奖励/跨档规则 | B14–16, B24, B30, B33, B43 | CareerMissionAdapters按指定ID与原类替换；扩阶段、触发、唯一奖励、持久化策略注册 | 接取、推进、结算、个人/共享奖励、永久解锁、跨档规则；边境秘闻、重生、星际小卖部 |
| G07 | 战场交互与状态/结算 | B17, B34–35, B38–39 | CoopBattleBridge；精确类名筛选待抽象为行为能力；保留权威与战果边界 | 自然入口到真实共同战斗、追击、恢复、结算及动态实体归属；恶魔航电、大豆、远行之路 |
| G08 | 地面战与策略行为 | B21–22, B25–26, B35, B38, B41–42 | NexGroundFireSupport仅四类支援动作，NexGroundOwnerActions仅现有MOVE；扩注册与可校验执行契约 | 同等条件下类别扩展可复用，独有动作参数和效果适配；骤雨、星际小卖部、侵染威胁 |
| G09 | 保存、重连、生命周期与幂等 | B01, B30–31, B40及所有有写入的机制 | CoopSaveCheckpoint、CoopReconnectCoordinator、CoopGuestSnapshotStore；第三方载荷仍需同代绑定 | 区分新建/冷读/重连，恢复同一代档，不重复发奖励、不吞回执；覆盖所有有持久状态的模组 |

### 专项候选再归并规则

研究中的21模组分类为1个直接候选（少女）、1个有条件候选（大豆）、2个类别扩展候选（更大殖民地、布塔赫）、17个有特殊玩法待处理的候选。此处的17与具有争霸专用关联的17是不同统计口径。禁止直接以17个模组为由设计17套专用网络接口。对每条特殊路径先检查 G01–G09 能否承接语义；可通过参数、注册表、类型或类别扩展解决的应汇入通用接口；仅当业务触发、因果、权限或持久状态确实不能表达时保留专用适配器。对新旧状态必须给出可观察的实测步骤及证据需求。6个包缺入口源码（Moci、MFGA、工业革命、地貌改造、更大的殖民地、侵染威胁），只以已核实配置及允许读取的公开引用为依据，不凭推测宣布全覆盖。

### 验收矩阵与治理

1. 对每个模组保留表A优先编号、原号、ID、版本、依赖、哈希、兼容类型、B证据、G契约、特殊例外、原版组合/争霸D组合、代码实现/离线/实机状态和证据。普通包在原版+目标包和原版+争霸D+目标包分别验证；硬依赖组合按实际前置，独立生涯单独环境；禁止默认把所有包堆装。
2. 开发只做代码核查、离线构建、自动化、协议/故障注入与业务完整流程模拟；每个代表包验证通用契约的正向、反向、版本不一致、旧档、重复事件、断线/回执丢失、无权限等边界。开发候选同一构建校验；单纯加载成功、配置可读或符号匹配不算通过。
3. 独立测试按正式基线使用同一冻结候选，分别真实双人/三人：自然入口、事件、个人/世界归属、资源扣发、战斗结果、退出重连、完全退出同代冷读、再次保存闭环。四人实机是否列入某阶段按正式基线另行决定；不因提高连接上限而宣称通过。
4. 优先代表：纯资源17、带特殊效果22、类别06/08；之后用14的资产事务、10的特殊交互、15的特殊动作等验证扩展机制。在代表路径和旧通过回归守住后逐批扩展，失败/阻塞记录实际日志、位置、线程（可得时）、构建、存档代次及复现步骤。未经验证状态保持待验，禁止虚报。
5. 对外贡献：向公开仓库提交可审阅的独立变更与测试证明，保留许可证和作者署名。不公开私有资料库链接、游戏本体、受限第三方制品、玩家敏感存档/日志。公开贡献规范引用审核后的本补充；本次不提交GitHub、不修改生产代码、不更改原基线正文。

## 5. 研究材料与追溯

[逐包适配表](../research/mod-compatibility/ADAPTATION_MATRIX.md) · [来源与摘要](../research/mod-compatibility/MOD_SOURCES.tsv) · [机制研究](../research/mod-compatibility/NEX_MECHANISMS.md) · [覆盖评估](../research/mod-compatibility/COVERAGE.md) · [证据与续接](../research/mod-compatibility/README.md)。K 编号对应第 71 批候选，不保证每个符号已存在于公开分支。服务器模式见[设计提案](../SERVER_DEVELOPMENT.md)。

本补充是评审稿，不改变四份正式基线。只有项目负责人明确批准、记录生效提交与批准范围后，方作为正式补充。
