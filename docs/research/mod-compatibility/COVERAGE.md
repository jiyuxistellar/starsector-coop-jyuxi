# 星际共航｜通用接口能直接覆盖多少个模组

> 编号说明：下文“原号”指研究的 22 项优先序，而非截图的 26 项顺序；[优先表 A](../../baseline/MOD_COMPATIBILITY_SUPPLEMENT.md)载有交叉索引。所有“通过”以原文指定的校验范围为限。

2026-12-22 · 基线 1.1 · 0.98a-RC8 · Nexerelin 0.12.2d · 共航 0.3.3 d45dddb

**排期建议按 1 个直接候选、1 个有条件候选、2 个类别扩展、17 个预留专项工作量。** 这是按已识别的整包玩法估算的开发量。没有为本表改动代码，未开展实机验收。原编号保留，排除 19。

## 估算前提

假设共航已有通用注册、模组与资源校验、房主发布世界状态、原生战场权威同步、按 playerId 归属和原操作号回执、同代存档与重连。各模组按自身必要前置启用，不假设全部一起加载。统计按整包最难处理的已知路径归类。

- **直接**代表预计无需专用逻辑。**有条件**代表须先确认原生战斗效果及采矿结果已被通用层完整承接。
- **类别**需增加可供多包复用的玩法处理器及少量映射。若无法从最终结果还原玩家权益，升级为专项。
- **专项**至少有一条路径涉及特有触发、恢复或归属，建议预留小型适配器或单独核查。无需为每个模组设计独立网络协议。
- 14 包贡献势力注册、8 包提供脚本开局、6 包提供采矿强度。这三组重叠。原研究中 17 个包有争霸关联，下面 17 个专项候选是另一组。举例来说，22 有争霸配置，21 未见争霸专用入口却存在军官和战斗归属问题。

## 逐项判断

| 原号与模组 | 预估 | 可复用机制 | 剩余工作或放行条件 | 共航证据 |
|---|---|---|---|---|
| 17 少女星域 4.2.0 | 直接 | 资源清单、加载顺序、肖像引用 | 按人物稳定 ID 显示，检查目标势力缺失时的资源回退。未见新增玩法写入。 | K1 K18 |
| 22 大豆船包 0.1.98.85 | 有条件 | 船武器定义、采矿强度、原生战斗状态 | 校验无人机自毁和反相位效果只由战场权威生效，矿物到账与耗竭分别查账。 | K1 K10 K19 |
| 06 更大的殖民地 2.1.b | 类别 | 工业列表、市场条件、建设队列 | 增加殖民地经济结果核对。页码留在本机，超限建筑的维护费惩罚按房主结果结算。 | K5 K18 |
| 08 布塔赫联盟 1.1.7 release | 类别 | 势力、固定图、开局舰队 | 增加脚本开局结果同步。房主一次选址并记位置与发舰结果。另核引导目标能否按玩家分离。 | K2 K3 K6 |
| 01 泰兰船包 1.4 | 专项 | 势力、佣兵、采矿 | 军团觉醒改外交参数，需按世界记录一次，另核剧情核心交付及换档残留。 | K4 K6 K13 |
| 02 Moci的随意之作 Beta5.1 | 专项 | 开局和背景目录、佣兵合同 | 个人原型解锁、开局舰及背景奖励按玩家独立保存。 | K2 K6 K13 |
| 03 让小飞机再次伟大 2026.11.22 | 专项 | 争霸开局、采矿与市场 | 需争霸和工业革命。兑换绑定旧舰与新舰，移动殖民地要能恢复位置和产权。 | K3 K5 K6 |
| 04 工业革命 4.1.b | 专项 | 工业清单、易主与外交事件 | 使馆、雷区及占领副作用需专门核对，保存失败时还要恢复临时移除的对象。 | K4 K11 K16 |
| 05 地貌改造 & 空间站建设 10.0.9 | 专项 | 建设队列、市场条件、材料扣付 | 空间站实体、轨道、市场绑定和地貌阶段须能恢复。现有原版设施表不足。 | K3 K11 K18 |
| 07 重生 2.6.0 | 专项 | 规则注册、事件和权益记录 | 隔离个人跨档继承和全房规则，复仇加成不能由每席各写一次。 | K4 K6 K11 |
| 09 侵染威胁 0.60 | 专项 | 势力、开局与战略池读取 | 核实 threat_hq 来源，单独跟踪巡逻监听器及舰队资源池扣返，防止重复。 | K3 K4 K12 |
| 10 恶魔航电（原汁原味） 3.0.6 | 专项 | 普通舰队交互、战果与结算 | 特殊对话子类不满足普通追击的类名筛选。模拟战、旗舰处理和战后回返要单独判定。 | K6 K10 |
| 11 星际小卖部 0.5.8b | 专项 | 采矿、市场和地面战事件 | 救援和镇压同时牵涉个人物资与世界局势。校验同键出生点、特殊矿物及剧情奖励。 | K5 K6 K7 K15 |
| 12 星际帝国 2.6.9 | 专项 | 势力、开局、市场及特工报价 | 泰坦打击会改市场条件及声望。核实授权与一次性结果，另核实际偷船价格。 | K3 K5 K12 |
| 13 边境秘闻 0.15.1 | 专项 | 任务登记、开局背景、权益账 | 绑定 Sierra、相关舰船、任务阶段和特遣队权限，断线补领不能复制唯一角色。 | K2 K6 K9 |
| 14 黑石船坞 0.9.5_cn0.4.5 | 专项 | 势力、市场及酒馆入口 | 酒馆分支会向本地玩家增减舰船、支付货币和物品。绑定任务所有人和船只实例，另核月度库存。 | K5 K6 K9 |
| 15 骤雨军事公司 3.3.8 | 专项 | 地面战回合、佣兵及易主事件 | 新增 cataphractStrike 动作。核对个人舰船战备消耗、伤害、停产及移交前旧主。 | K8 K13 K15 K16 |
| 16 卢德骑士团 1.4.0 | 专项 | 联盟投票、外交和市场变动 | 永久联盟、关系下限与市场返还要保留因果关系。和平返还不能触发入侵分账。 | K4 K16 K17 |
| 18 光环动力 1.8.0-fix5 | 专项 | 固定图开局、市场及特工修正 | 区分市场从未生成与合法销毁，旧档补建时防止重复生成、重置剧情或发舰。 | K2 K3 K11 |
| 20 风险矿业 0.5.0e | 专项 | 采矿、棱镜估值、联系人信息 | 特殊兑换和联系人任务需绑定点数、蓝图和玩家身份，分支可达性待核。 | K5 K6 K9 K19 |
| 21 远行之路 0.3700 | 专项 | 军官快照、舰队归属与战斗结算 | 分开记录战斗阵营、临时控制和永久产权，防止本地军官清理影响其他玩家。 | K6 K10 K18 |

## 影响分组的补查证据

源代码行号按原始物理行计。文件以各包根目录或文件名定位。引用的配置和符号只证明存在，实际触发仍需验证。

| 原号 | 包内证据 | 共航对照与判断 |
|---|---|---|
| 17 | 原包有 1,451 张 PNG、31 份势力文件及一份清单。势力文件所见为 portraits 下的男女肖像列表 | 预计资源和顺序校验即可，不新增世界业务。K1 当前仍是固定可选数据路径表 |
| 22 | data/config/modSettings.json 第 2–5 行。BSC_Blasterdrone.ship 引用受限电网。BSC_Limitedgrid.java 第 13–26 行修改战斗阵营并置为残骸。BSC_anti_phase.java 第 136–156 行令目标过载 | CoopSharedDeploymentRuntime.java 第 58–60 行的部署计费路径跳过战机和无人机。还要核战场表现、子机死亡与矿物到账。若三者均由既有通道可靠覆盖，可转直接 |
| 06 | data/config/LunaSettings.csv 第 3–5 行，默认开启惩罚，阈值 12，倍率配置 1.1。data/campaign/market_conditions.csv 第 2–3 行。CrampedCondition 引用 getUpkeepMult 和 modifyMult | CoopColonySync.java 第 517–556、782–809 行可采集初建工业、条件 ID 和勘探状态。CoopColonyIncome.java 第 19–30 行说明各端本地经济结算背景。建议核对阈值前后及拆建后的实际维护费，页码留在本地 |
| 08 | bt_murtach_start.java 第 40、64、82 行发舰、选址及写入出生点。ork_ModPlugin.java 第 238–245 行注册引导对象，bt_sirenghost.java 第 18–33 行读取本地玩家舰队 | K2 通用开局需保存最终位置、个人舰队及目标。若引导对象影响其他席的业务状态，另加专用映射 |
| 12 | data/campaign/rules.csv 第 137–144 行有泰坦打击确认入口。II_TitanStrike.java 第 93、422–457 行涉及玩家舰队、声望和星球环境 | 仅同步市场条件会遗漏声望与星球变化。应按同一操作核对前后状态 |
| 14 | BRDY_StenosBarEvent.java 第 169–173、211–225 行直接增减玩家舰船及发钱。BDRY_NanoPlanetBarEvent.java 第 162–187 行支付信用点和物品 | K9 的匹配表仅处理列明的任务和原类。K6 需登记合法玩家、舰船实例、任务阶段与已付明细 |
| 10、15 | DANexVirtuousFleetInteractionDialogPluginImpl.java 第 15–47、64–107 行。CataphractStrikeAbilityPlugin.java 第 77–118、136、402 行 | CoopOptionalFleetDialogs.java 第 33–65 行检查确切的类与配置。NexGroundFireSupport.java 第 24–29、272–284 行只支持四类动作。两个扩展都应按其原生触发方式另核 |

## 共航源码定位

下列 K 编号沿用[证据索引](EVIDENCE_INDEX.json)。每个原号的第三方原始路径、包摘要及两种组合的证据在其 A 表。共航定位以源码包中 src/main/java/coop/ 为根。仅记录判断依据，未提供原始代码和私有素材。

| 编号 | 现有能力与边界 | 源码位置 |
|---|---|---|
| K1 握手与版本 | CoopHandshakeManifest.capture() 采集启用列表。fromModSpec 存元数据、可读数据摘要及争霸开局值，JAR 摘要在该路径标为 unavailable。CoopOptionalModDataParity.paths(String) 为固定表，未列出这些第三方包的完整动态路径。 | handshake/CoopHandshakeManifest.java:53-60,124-155 · handshake/CoopOptionalModDataParity.java:10-15,164-185 · config/CoopNexVersions.java:6-16 |
| K2 世界与开局 | CoopNexWorldgenProfile.captureNewCampaign() 按 FIELDS 规范化 26 项。CoopNexSetupImport.applyInvitation 与 CoopNexOpeningGrants.afterTimePass 是已存在的入口。NexOpeningBackground.supported 仅支持空、nex_none、nex_unpaid_debt。 | compat/CoopNexWorldgenProfile.java:20-38,103-114 · compat/CoopNexSetupImport.java:22-35,93-104 · compat/CoopNexOpeningGrants.java:66-76,105-115 · save/NexOpeningBackground.java:12-27,85 |
| K3 世界变化与稳定标识 | CoopWorldDelta.Kind 按类型指定 hostOnly 和覆盖策略。CoopNexStableIds.id 按本地原生引用持久绑定递增 ID，有 4096 上限。不能拿对象引用跨端。 | campaign/CoopWorldDelta.java:45-54,182-208,245-257 · compat/CoopNexStableIds.java:11-29 |
| K4 事件与外交 | CoopNexEventJournal.append(domain,id,label,result) 只容许房主追加，按同域同 ID 最近结果去重。token / page / receive 管游标。外交及行动 Capture 采集只读状态。 | compat/CoopNexEventJournal.java:38-68 · compat/CoopNexerelinDiplomacyCapture.java:22-35 · compat/CoopNexerelinOperationCapture.java:40-56 |
| K5 市场与经济 | CoopMarketSync.Transaction 描述市场交易。CoopMarketTransactionReceiver.receive 及 authenticatedActor 校验发送人。CoopNexMarketCompat 处理棱镜市场与购买历史。未见由此支持任意第三方定价。 | campaign/CoopMarketSync.java:69-74,100-110 · campaign/CoopMarketTransactionReceiver.java:46-59,98-110 · compat/CoopNexMarketCompat.java:19-25,43-68 |
| K6 资产与权益 | CareerAssetCheckpoint 管理变更屏障、授权绑定和写后复核，CoopAssetRevision 记录个人资产版本。CareerEntitlements 有 Asset / Decision / Award 三种记录，需另定各包权益政策。 | career/CareerAssetCheckpoint.java:31-44,101-142,220-234 · save/CoopAssetRevision.java:53-73 · career/CareerEntitlements.java:22-28,42-48,76 |
| K7 命令、审批与幂等 | CoopNexCommandLedger.submit(owner,id,offer) 拒绝同号变参。decide 先写 RUNNING，异常变 UNCERTAIN，恢复时未完成也转待核。该渠道明示费用和收益属于主机原生资产，不能直接用于个人扣付。 | compat/CoopNexCommandLedger.java:11-22,29-64 · compat/CoopNexCommandChannel.java:27-42 |
| K8 地面战 | CoopNexerelinGroundBattleCapture.capture 检查读取方法。CoopNexGroundOwnerActions.catalogue / execute 在动作执行前重算并写回目的地。此类只负责 MOVE，不能据此推定任意技能受支持。 | compat/CoopNexerelinGroundBattleCapture.java:16-42 · compat/CoopNexGroundOwnerActions.java:30-46,99-117 |
| K9 任务与剧情 | CareerMissionAdapters.register(SettingsAPI) 与 replacement(id,original) 只为特定任务和原类配对替换，含 nex_remBrawl、cpc、nex_cpcRem。需要为第三方另定义可观测阶段。 | career/CareerMissionAdapters.java:9-29 · career/CareerEntitlements.java:22-46 |
| K10 舰队交互与战后 | CoopBattleBridge.dispatchPursuit、runNativeEncounterCall、onSharedGuestSettlement 与委托结算回调可作衔接。新对话插件是否经过这些调用点未证实。 | combat/CoopBattleBridge.java:890-909,1201-1211,1812-1825,2732-2740,2796 |
| K11 保存与重连 | CoopSaveCheckpoint.acceptBound / announcePublishedCut / tick 处理编号、发布通知与自动保存。CoopReconnectCoordinator.evaluateResumeRequest / resume 处理会话恢复，第三方载荷仍需同代绑定。 | save/CoopSaveCheckpoint.java:114-124,171-182,217-227,286-299 · net/CoopReconnectCoordinator.java:235-249,336-374 |
| K12 资源、间谍与战略池 | CareerNexMining.authority / apply 由 NexMiningDepletion 实现。NexStrategicPools.cards 读取战略池，只读展示。CoopNexerelinCovertActionCapture.capture 提供特工观察点。 | career/CareerNexMining.java:8-24 · career/NexMiningDepletion.java:85-97,140-154,205-212 · career/NexStrategicPools.java:16-53 · compat/CoopNexerelinCovertActionCapture.java:34-47 |
| K13 佣兵合同 | NexMercenaryArchive.capture / restore 处理租约、舰船及军官身份。不能自动推定自定义佣兵的任务钩子也会恢复。 | save/NexMercenaryArchive.java:73-84,186-200,211-245 |
| K14 类型访问与降级 | CoopNexPublicAccess.invoke / field 对照 CoopNex122Signatures，缺少或歧义时拒绝。CoopNexerelinDomainRegistry 是覆盖清单，不能代替运行证据。 | compat/CoopNexPublicAccess.java:50-80 · compat/CoopNex122Signatures.java:5-32 · compat/CoopNexerelinDomainRegistry.java:9-40,65-82 · compat/CoopNexerelinCompat.java:12-26,45-88 |
| K15 地面战已有业务链 | NexGroundDeployment 延后加载与移除回合监听。NexGroundTurnListener 观察回合和战果，NexGroundLoot.settle 按贡献分项。NexGroundFireSupport 的 Mode 仅列火力支援、电子战、火雨天降、激励演说，未列 cataphractStrike。 | career/NexGroundDeployment.java:536-544,970-1006 · career/NexGroundTurnListener.java:21-24,37-77 · career/NexGroundLoot.java:21-40 · career/NexGroundFireSupport.java:24-29,272-284,336-359 · career/NexLegacyInvasion.java:69-86,137-144 |
| K16 易主与任务监听 | NexGuestInvasionCapture 实现易主和默认地面战两个接口并关联终局。NexPrivateMissions 注册瞬态监听，处理特工和市场转手，旧入侵三回调为空。不要将第三方和平返还当成入侵战利品。 | career/NexGuestInvasionCapture.java:23-69,87-95 · career/NexPrivateMissions.java:30,108-114,656-667,688-714 · career/NexAgentOrders.java:12-17,30-34 · career/NexDirectConquest.java:96-115,165-175 · career/NexColonyAdministration.java:47-73 |
| K17 联盟投票与外交 | NexAllianceVoteListener.reportAllianceVote 记录选票，建盟、入盟、退盟、合并和解散回调为空。NexCollectiveDiplomacy.topic / submit 可借用共同决策语义。 | career/NexAllianceVoteListener.java:9-24 · career/NexCollectiveDiplomacy.java:139-167,219-231 |
| K18 个人快照与工程 | CoopGuestSnapshotStore.publish(authenticatedPlayerId,snapshot) 验证身份与会话，按玩家存储。CareerFacilityConstruction 有材料、占位和 applySnapshot，但其类型表针对原有设施。 | save/CoopGuestSnapshotStore.java:27-31,53-88 · career/CareerFacilityConstruction.java:30-39,156-169,190-214 |
| K19 采矿周期与耗竭 | NexMiningDepletion.settleCycle 按操作者和周期去重，限制采矿强度，读取该玩家机械量并更新耗竭。SKIPPED 也可能结束请求，收到 miningAck 不能证明已收到矿物。 | career/NexMiningDepletion.java:140-193,205-212 |

## 开发顺序建议

先补通用资源和有效配置校验，用 17 与 22 分别检验纯表现资源和带战斗脚本的内容。再用 06、08 检验类别扩展。对 17 个专项候选，先用 14 的增减舰船、10 的非标准战后回返、15 的地面战技能核对三种写入边界。现有 CoopNexCommandLedger.java 第 54 行明确该审批通道使用主机原生资产，不能直接为客机执行个人扣付。

后续放行须另外确认客机可自然发起、H 只提交一次、所有者正确、丢回执后不重放、重新连接及冷读同代档后继续。02、03、04、05、06、09 缺入口源码，个别判断依赖配置与公开引用。05 声明 RC7，15 声明 RC6。版本不一致的结果不能外推为 RC8 通过。
