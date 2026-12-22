# 21 个模组的兼容接入与适配检查

编号为 **P 优先批次**（P19 暂停），不是原始 26 项的序号。基准为候选 d45dddb。格式适合 GitHub 直接阅读；无须浏览器执行脚本。

先查[版本、来源与摘要](MOD_SOURCES.tsv)，再按 [B01–B43、K1–K19 与公开签名索引](EVIDENCE_INDEX.json)跟到具体证据。每项均为静态结论，不是联机通过。

## P01 · 泰兰船包 (tahlan)

- **识别方式：** 可选直调＋配置＋争霸反查。onNewGame 将 isModEnabled("nexerelin") 存入 HAS_NEX。。
- **原版环境：** 按 ENABLE_LETHIA / ENABLE_LEGIO 生成星系和关系。
- **势力争霸环境：** Corvus 走固定星系，随机图跳过对应生成。TahlanTrigger.reportEconomyMonthEnd 达阈值写 $tahlan_triggered，修改 NexConfig.getFactionConfig(LEGIO) 的 diplomacyTraits 及正负概率。争霸反向排除军团盟军分摊，并在历史学家对话识别两种核心。
- **证据范围：** 源码＋配置。泰兰还覆写 player 等既有势力。tahlan_legioelite 未单列于本包注册 CSV。 版本限制：仅声明 0.98a，未指定 RC。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B13, B16, B18, B27, B29, B30；专例：HAS_NEX 初值为 false，所见赋值在新建路径。冷读与同进程换档时全局外交表可能残留。
- **建议实现／复验：** 记录军团觉醒事件与已生效关系版本。房主从该档重算关系结果，核心交付单列资产凭据。 比较新档、冷读和再开未觉醒档的关系、固定星系数、外交 trait 重复数及核心扣减。
- **可复查位置示例：** ‘tahlan-shipworks/mod_info.json:1-22’；‘tahlan-shipworks/jars/src/org/niatahl/tahlan/plugins/TahlanModPlugin.kt:111-142,161,199-217,258-274,330-344’；‘tahlan-shipworks/jars/src/org/niatahl/tahlan/plugins/TahlanModPlugin.kt:425’；‘tahlan-shipworks/data/config/vayraRaiders/tahlan_legioinfernalis.json:18’

## P02 · Moci的随意之作 (moci_shippack)

- **识别方式：** 可选扩展类＋配置。入口未见直接探测。Moci_RiptideUnlock 同类有 nexerelin、isModEnabled 与 NexStart.addPrototype 符号。。
- **原版环境：** Moci_bounty_plugin 引用殖民地初始化、战利品和舰战监听。缺主入口源码，实际先后待核。
- **势力争霸环境：** 配置将 Moci_CustomStart 交给 CustomStart.execute，仅固定图。Moci_NewtypeBackground 在时间推进后有回调。NexStart 引用 getStartFleetSet(String)、addFleet(List)；雇佣公司 ATX 独立注册。
- **证据范围：** 已核实类与方法引用。解锁发生条件、重复注入防护待确认。 版本限制：包内仅标 0.98。两个 Moci 专用前置均声明 1.0.0。
- **共享机制：** B01, B02, B04, B05, B06, B08, B09, B10, B12, B14, B15, B16, B28, B29, B30；专例：个人原型解锁可能改变全局开局列表，背景未被共航内置归档覆盖。
- **建议实现／复验：** 将解锁、开局舰队和背景分别建档，按 playerId 与开局编号领取。 检查不同玩家解锁差异、同档二次读入、无争霸时普通入口与任务脚本的类加载。
- **可复查位置示例：** ‘Moci的随意之作/mod_info.json:1-40’；‘Moci的随意之作/data/config/exerelin/customStarts.json:8-15’；‘Moci的随意之作/data/config/exerelin/character_backgrounds.csv:1-4’；‘Moci的随意之作/data/config/exerelin/mercConfig.json:2-5’

## P03 · 让小飞机再次伟大 (MFGA)

- **识别方式：** 硬依赖＋直连符号＋配置。mod_info 同时要求 nexerelin 和 IndEvo。MFGA_ModPlugin.NEX、isModEnabled 和两套生成器存在。。
- **原版环境：** 缺争霸或工业革命不构成有效对照。普通生成器符号不能解除硬前置。
- **势力争霸环境：** 按全部前置分析。MFGA_NEXGenerate.generate 引用 isCorvusMode，MFGA_start 继承 CustomStart。MFGA_FactionShipExchange.execute 具势力清单读取线索。MagicSettings 提供武器采矿强度。
- **证据范围：** 配置及 JAR 引用。兑换筛选与移动殖民地执行顺序待确认。忽略 out/production 副本。 版本限制：附件名 11.23，内部 2026.11.22。RC8 声明一致。
- **共享机制：** B01, B02, B03, B04, B05, B07, B14, B19, B28, B31；专例：组合中同时有世界生成、移动经济实体和舰船所有权变化，无法把三者作为一次界面刷新。
- **建议实现／复验：** 硬前置握手拒绝缺项。兑换绑定旧舰实例和新舰回执，移动市场单设稳定 ID 与位置版本。 同一兑换重复提交，检查舰船、附属装备和原持有人。移动时保存再冷读，核对市场唯一性。
- **可复查位置示例：** ‘Make Fighters Great Again/mod_info.json:1-19’；‘Make Fighters Great Again/mod_info.json:8-18’；‘Make Fighters Great Again/data/config/exerelin/customStarts.json:2-9’；‘Make Fighters Great Again/data/config/modSettings.json:9-25’

## P04 · 工业革命 (IndEvo)

- **识别方式：** 可选监听＋配置＋争霸反查。indevo.utils.ModPlugin 同类含检测与 ManagedDemocracyNexerelinListenerPlugin.register 引用。。
- **原版环境：** 工业替换、市场处理和保存前后恢复有声明。无争霸时监听注册保护范围待确认。
- **势力争霸环境：** ManagedDemocracyNexerelinListenerPlugin 实现 InvasionListener。AmbassadorPersonManager 引用 DiplomacyManager.adjustRelations。争霸依据 requiredMod 加载工业生成器，直接识别 IndEvo_embassy、雷区与海盗港。
- **证据范围：** 字节码符号＋双侧配置＋争霸源码。未据接口实现推定每个回调都执行业务。 版本限制：仅声明 0.98a，未指定 RC。
- **共享机制：** B01, B02, B04, B05, B06, B24, B26, B27, B29, B31, B32, B36；专例：市场易主与工业副作用交织，保存移除实体后还可能失败。旧入侵监听无法证明默认地面战覆盖。
- **建议实现／复验：** 按市场拥有者版本观察权威前后差，工业实体建立恢复清单。保护保存成功与失败两条恢复路径。 对同市场执行和平移交、占领、保存失败后再读，核对设施、外交、监听数量和雷区。
- **可复查位置示例：** ‘Industrial.Evolution4.1.b/mod_info.json:1-28’；‘Industrial.Evolution4.1.b/data/campaign/rules.csv:387-394’；‘Industrial.Evolution4.1.b/data/config/exerelinFactionConfig/IndEvo_converters.json:1-8’

## P05 · 地貌改造 & 空间站建设 (Terraforming & Station Construction)

- **识别方式：** 原版市场 API，专用接入未确认。入口含 ModManagerAPI.isModEnabled，但未命中争霸 ID 或类型。。
- **原版环境：** BoggledTascPlugin 注册监听及脚本，引用 MarketAPI.addIndustry / addCondition，声明 beforeGameSave 和 afterGameSave。
- **势力争霸环境：** 未定位专用分支。争霸可通过原版经济对象接触同一市场，是否完整读取站点及地貌状态待确认。
- **证据范围：** 有效 JAR 符号及原版产业表。共用 ruins_* 条件名不计专用机制。 版本限制：内部 0.98a-RC7，与 RC8 不同。
- **共享机制：** B01, B31, B39；专例：新站点涉及轨道、市场绑定和条件变更，只有行业清单难以重建。
- **建议实现／复验：** 房主管理实体创建与工程阶段，按实体和市场双 ID 发快照，阻止客机补生成。 比较施工中、完工、易主、冷读后站点数、轨道、市场条件及付款。
- **可复查位置示例：** ‘tasc/mod_info.json:1-16’；‘tasc/data/campaign/industries.csv:1-4’；‘tasc/data/campaign/market_conditions.csv:1-4’；‘tasc/data/campaign/industries.csv:12’

## P06 · 更大的殖民地 (GrandColonies)

- **识别方式：** 原版市场与界面，专用接入未确认。有效 JAR 未命中争霸类型、ID 或标准配置。。
- **原版环境：** ModPlugin.onGameLoad、cleanupAll、PageMemory、PlayerOpenedMarketListener 与 IndustryPanelReplacer 关联分页及市场 Memory。
- **势力争霸环境：** 同一路径候选。哪一方先刷新市场面板、哪些分页值持久化均待确认。
- **证据范围：** 本包 14 个 class 的声明及外部引用，未取得入口源文件。 版本限制：仅声明 0.98a，未指定 RC。
- **共享机制：** B01, B39；专例：有市场 Memory 与清理符号，不能把全部状态直接断为纯显示。
- **建议实现／复验：** 先只在本地存页码，建造命令与行业版本沿用市场协议，逐项确认是否改变模型。 双席不同页查看同一殖民地，模拟业主变化与拆建，核对分页和实际行业独立。
- **可复查位置示例：** ‘Grand.Colonies2.1.b/mod_info.json:1-20’

## P07 · 重生 (ungp)

- **识别方式：** 争霸提供规则，重生反向加载。重生入口无须直接检测争霸。争霸提交 data/campaign/UNGP_rules.csv。。
- **原版环境：** UNGP_modPlugin 初始化规则与继承数据，onGameLoad 重建缓存和瞬态监听。
- **势力争霸环境：** UNGP_RuleInfoLoader.loadAllRuleInformation 合并 id 并实例化 effectPlugin。争霸提供 nex_diversity、nex_vengeance、nex_civilian。VengeanceBuff 写全局 Memory，VengeanceFleetIntel 读取。
- **证据范围：** 源码双向核实。#nex_agentDetection 已注释，不计有效规则。 版本限制：目标声明一致。
- **共享机制：** B01, B27, B33；专例：跨档解锁可能带入其他玩家或其他世界。复仇加成能影响全局生成。
- **建议实现／复验：** 区分个人继承清单与房规。仅房主提交世界规则集合和数值，未经授权的跨档增益默认隔离。 两位玩家继承不同蓝图，禁用和启用复仇规则后分支另存，核对资产和全局加成只生效一次。
- **可复查位置示例：** ‘mod_info.json:1-14’；‘src/ungp/scripts/UNGP_modPlugin.java:30-56’；‘src/ungp/scripts/campaign/specialist/rules/UNGP_RuleInfoLoader.java:16,111-155’；‘src/ungp/scripts/campaign/UNGP_SharedData.java:44-56’

## P08 · 布塔赫联盟 (ORK)

- **识别方式：** 可选直调＋配置。ork_ModPlugin.onNewGame 检测争霸。。
- **原版环境：** 直接 ork_Gen.generate，继续添加独立内容。
- **势力争霸环境：** Corvus 才生成原固定星区。murtachStart → bt_murtach_start.execute，注册初始舰船并寻找目标，写 $nex_startLocation，再进 ExerelinNGCStep4。
- **证据范围：** 源码和配置。randomSector=0 只表示该字段未限图。 版本限制：内部原文 1.1.7 release，索引及文件名省略 release。RC8 声明一致。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B14, B28, B30；专例：出生目标由搜索获得，循环未命中时后续调用 location.getId() 有空值风险。
- **建议实现／复验：** 由房主一次性选点并记录稳定实体 ID。无合法目标时中止授予，返回明确原因。 比较两种星图、候选全空和回档重入，核对最终位置、初始船和关系。
- **可复查位置示例：** ‘Bultach Coalition/mod_info.json:1-26’；‘Bultach Coalition/src/data/scripts/ork_ModPlugin.java:77-85’；‘Bultach Coalition/src/data/campaign/customstart/bt_murtach_start.java:30-45,47-88’；‘Bultach Coalition/data/config/exerelin/customStarts.json:2-10’

## P09 · 侵染威胁 (Hdbyunm)

- **识别方式：** 可选生成器＋监听替换线索＋配置。入口 HdbyunmAIAdminPlugin 继承 HdbyunmModPlugin，后者有 isNexerelinEnabled 和双生成器引用。。
- **原版环境：** 普通生成器、AI 管理员和资源脚本存在。普通分支的完整保护条件未确认。
- **势力争霸环境：** threat_NEXGenerate 引用 isCorvusMode，两个 CustomStart。ThreatFleetPoolFilter 继承 FleetPoolHelperListener；Installer 引用 removeListenerOfClass、addListener、getCurrentPool 及 modifyPool。
- **证据范围：** 已核实符号及注册。是否成功替换、过滤对象及实际扣减待确认。 版本限制：0.98a 未指明 RC。保留数值原文 0.60。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B14, B24, B28, B35；专例：threat_hq 只有争霸注册与配置，本包势力表仅有 threat_qr。过滤器和原监听同时在场可能导致重复扣返。
- **建议实现／复验：** 独立观察路线与资源池变更，先查实际势力对象和监听数。禁用共航侧第二套扣返。 同一路线生成、销毁、重载，检查 threat_qr 与对照势力的池差。报告 threat_hq 运行时存在性。
- **可复查位置示例：** ‘Hdbyunm/mod_info.json:1-16’；‘Hdbyunm/data/config/exerelinFactionConfig/mod_factions.csv:1-3’；‘Hdbyunm/data/world/factions/factions.csv:1-2’；‘Hdbyunm/data/config/exerelin/customStarts.json:2-15’

## P10 · 恶魔航电（原汁原味） (diableavionics)

- **识别方式：** 可选对话继承＋配置＋争霸反查。DAModPlugin 与 DACampaignPlugin 分别检查争霸。。
- **原版环境：** 新建走 DiableavionicsGen，特殊目标采用 DAVirtuousFleetInteractionDialogPluginImpl。
- **势力争霸环境：** 新建固定图才生成，但 onGameLoad 又无条件调用按星系判空的 generate。目标带 $virtuous 或守护舰队标记时改选 DANexVirtuousFleetInteractionDialogPluginImpl，覆写 backFromEngagement，并利用自动结算与保留 S 插标记。
- **证据范围：** 源码及配置。争霸另列该势力出生点与采矿船强度。 版本限制：目标声明 RC8。另有 originalGameVersion=0.97，仅作来源记录。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B13, B27, B30, B34；专例：特殊对话会改战后记录及旗舰。按普通战斗处理可能把模拟损失入账，随机图读档也可能补星系。
- **建议实现／复验：** 单独识别遭遇种类、对话插件和战后返回原因，先确定有效战果再允许个人结算。 对照普通、模拟、守护舰队与自动结算，核对船员、损失、旗舰、再入和读档后的星系列表。
- **可复查位置示例：** ‘Diable Avionics Original Flavor/mod_info.json:1-32’；‘Diable Avionics Original Flavor/src/data/scripts/DAModPlugin.java:56,85-90,108-123’；‘Diable Avionics Original Flavor/src/data/scripts/world/DiableavionicsGen.java:34-46’；‘Diable Avionics Original Flavor/src/data/campaign/DACampaignPlugin.java:53-65’

## P11 · 星际小卖部 (CjyToyBox)

- **识别方式：** 可选直调＋规则转发＋配置。CTBModPlugin.onApplicationLoad 检测，调用 CTBModPluginNex。。
- **原版环境：** 本模组脚本和酒馆继续，Nex 命令包装器无争霸时返回 false。
- **势力争霸环境：** 扩展 Nex_IsBaseOfficial.ADMIN_POSTS 和 MiningHelperLegacy.OUTPUT_COMMODITIES。随机图由 isNexRandom 分流。exStart 检查玩家势力并写剧情和已知船插。rules.csv 经 CTB_NexCommands 转调镇压及救援。ctb_ore_growth 地面战条件带 cramped。
- **证据范围：** 源码＋规则。只计 CjyToyBox.jar 与 CTBAnimation.jar。备用 0.985、旧 HSI JAR 和 _ENG 文件不计。 版本限制：RC8。直接前置仅 lw_lazylib，MagicLib 与 shaderLib 在清单内被注释。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B12, B13, B14, B17, B19, B20, B21, B24, B28, B30, B37；专例：两行 ctb_trader 出生点同键，职业和矿物为全局集合，救援消耗个人资产。ctb_rebel 文件未在该 CSV 注册。
- **建议实现／复验：** 握手检查合并后的唯一出生点，救援做市场＋个人货舱事务。将角色外观和已知蓝图区分存储。 同时救援或重复确认，检查局势只变一次、发起者扣款、仓储和特殊矿产一致。
- **可复查位置示例：** ‘CjyToyBox/mod_info.json:1-15’；‘CjyToyBox/src/data/scripts/CTBModPlugin.java:176-186,320-321,384-386,866-873,1297-1298’；‘CjyToyBox/src/data/scripts/CTBModPluginNex.java:23,33-43,55-111’；‘CjyToyBox/src/com/fs/starfarer/api/impl/campaign/rulecmd/CTB_Nex_RebellionActions.java:11-17’

## P12 · 星际帝国 (Imperium)

- **识别方式：** 可选直调＋命名器＋争霸反查。IIModPlugin 设置 isExerelin 后通过 II_ModPluginAlt 分支。。
- **原版环境：** initII 生成 Thracia、Corsica、Ex Vis 与 Yma。没有争霸开局菜单。
- **势力争霸环境：** 随机图提前返回。adjustExerelin 把 ii_byzantium 加入 NO_MILITARY_MARKET。SpecialForcesIntel 反射调用 II_SpecialForcesNamer。yamatoStart 另需 swp。争霸主动识别 ii_olympus、帝国总部和市集。
- **证据范围：** 源码＋配置。ii_olympus 的 agent_steal_ship_mults=3 有读取，但 d 版写回局部表，查询用另一张表。 版本限制：目标声明一致。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B14, B17, B23, B27, B28, B30, B32, B37；专例：配置数值不保证生效。重复注册与争霸内置 interstellarimperium 同键，特种舰队命名可能依赖随机数。
- **建议实现／复验：** 记录实际费用、最终名称及舰队 ID，不在客机重新抽取。以 swp 条件隔离此开局。 有无 swp 检查开局可见性，核查实际偷船报价及计费表，核对总部和禁军市集。
- **可复查位置示例：** ‘Interstellar Imperium/mod_info.json:1-22’；‘Interstellar Imperium/data/scripts/IIModPlugin.java:315,338,379-380’；‘Interstellar Imperium/data/scripts/II_ModPluginAlt.java:15-23,32-35’；‘Interstellar Imperium/data/scripts/campaign/specialforces/II_SpecialForcesNamer.java:14,44’

## P13 · 边境秘闻 (secretsofthefrontier)

- **识别方式：** 可选直调＋规则＋争霸反查。SotfModPlugin 检测后向 Nex_TransferMarket.NO_TRANSFER_FACTIONS 追加 Dustkeepers。。
- **原版环境：** 走自身任务、角色与内疚计时，afterGameSave 将相应监听器计时归零。
- **势力争霸环境：** 三种 CustomStart、两种背景；Haunted 另受子模块开关限制。特遣队对话检查 $entity.nex_sfIntel。争霸 Nex_MiscCMD.hasSierra 检查船插与标签。
- **证据范围：** 双侧源码。NO_TRANSFER_FACTIONS 用于候选目录，未证明拦住其他移交入口。 版本限制：目标声明一致。
- **共享机制：** B01, B02, B04, B05, B06, B08, B09, B14, B15, B24, B27, B28, B30, B31, B37；专例：角色与船可能是唯一实例，剧情资格和特遣队权限不能用全局玩家对象推给所有席。
- **建议实现／复验：** 建立人物、船、任务三类稳定引用。按任务和解锁政策提交，房主复核转让白名单与特遣队指挥权。 无子模块、已有 Sierra、惰性标签、断线领取和冷读各核对人物唯一性、触发、权利和保存计时。
- **可复查位置示例：** ‘Secrets of the Frontier 0.15.1/mod_info.json:1-32’；‘Secrets of the Frontier 0.15.1/jars/src/data/scripts/SotfModPlugin.java:431-433,714-719’；‘Secrets of the Frontier 0.15.1/jars/src/data/scripts/campaign/customstart/SotfHauntedStart.java:42-56’；‘Secrets of the Frontier 0.15.1/jars/src/data/scripts/world/mia/SotfDustkeeperObjectiveShareScript.java:65-80’

## P14 · 黑石船坞 (blackrock_driveyards)

- **识别方式：** 可选直调＋争霸反查。BRModPlugin 保存 isExerelin；initBR 及 onGameLoad 都检查 Corvus。。
- **原版环境：** BRGen 生成星区，注册 Dusty 库存和两类酒馆事件。
- **势力争霸环境：** 随机图早退，固定图保留入口。争霸按 blackrock_driveyards 添加 brdy_defhq，另列出生点、采矿船和复仇参数。
- **证据范围：** 源码＋配置。注册库存调用实际位于早退之后，不能按相邻注释断定必定执行。 版本限制：文件名后缀 fiix1 未写入内部 0.9.5_cn0.4.5。目标 RC8。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B10, B12, B27；专例：同一任务和库存入口可能因星图模式不存在，不能按固定图强行恢复。
- **建议实现／复验：** 按房主市场存在性发布酒馆能力，实体缺失返回明确不可用状态。 随机图与固定图分别核对 Gneiss、总部设施和两个酒馆创建者，冷读检查库存是否重复。
- **可复查位置示例：** ‘Blackrock Drive Yards/mod_info.json:1-24’；‘Blackrock Drive Yards/jars/src/data/scripts/BRModPlugin.java:40-46,66,74,101-119’；‘Blackrock Drive Yards/data/config/exerelinFactionConfig/mod_factions.csv:1-4’

## P15 · 骤雨军事公司 (armaa)

- **识别方式：** 可选直调＋地面战插件＋规则。MechaModPlugin 检测存在，但 onNewGame 仍直接生成。经济就绪后再检查 $nex_startingFactionId。。
- **原版环境：** ARMAAWorldGen 运行，自有脚本保存前移除、成功后重挂。部分剧情命令的无争霸防护待确认。
- **势力争霸环境：** groundBattleDefs.abilities.cataphractStrike 加载第三方 AbilityPlugin。activate 处理伤害、停产和舰船 CR。剧情与远征调用 transferMarket，另有佣兵和悬赏相关标记。
- **证据范围：** 源码＋规则。插件放在 exerelin 命名空间，实际来源为 armaa.jar。另附 zzarmaa_anime 1.2，未单计。 版本限制：内部 0.98a-RC6。附加头像包同为 RC6，独立启用状态需纳入握手。
- **共享机制：** B01, B02, B04, B05, B06, B08, B09, B10, B11, B13, B16, B19, B21, B24, B25, B30, B31, B38；专例：远征接管先 setFactionId，再给 transferMarket 两个相同势力参数。只靠回调可能丢失前主。技能同时改变个人舰与世界战局。
- **建议实现／复验：** 专用地面战动作封装。锁定回合、部队、舰船、工业及 CR，保存旧主快照。失败后不重放伤害。 同回合并发技能、掉线、存档失败再恢复。核对 CR、伤害、停产、旧主与新主、佣兵回执。
- **可复查位置示例：** ‘armaa/mod_info.json:1-23’；‘armaa/src/data/scripts/MechaModPlugin.java:131-133,233-250,469-474,567’；‘armaa/data/config/exerelin/groundBattleDefs.json:2-11’；‘armaa/src/exerelin/campaign/intel/groundbattle/plugins/CataphractStrikeAbilityPlugin.java:50,77-118,136,402’

## P16 · 卢德骑士团 (knights_of_ludd)

- **识别方式：** 可选直调＋联盟配置＋争霸反查。KOL_ModPlugin 通过 KolStaticStrings.NEXERELIN 检测。。
- **原版环境：** 固定星区生成骑士团设施，关系逻辑走原版，归还市场使用 setFactionId。
- **势力争霸环境：** 固定图分支之外还有 genAlways → startupRelations。创建联盟并设永久成员，非随机关系时重设 minRelationships。returnKOLMarkets 在指定旧主条件下用八参 transferMarket。争霸救赎任务检测模组 ID。
- **证据范围：** 双侧源码。knights_of_ludd 是模组 ID，本包注册势力为 knights_of_selkie 等。 版本限制：仅声明 0.98a，未指定 RC。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B17, B25, B27, B29, B36, B37；专例：联盟创建、永久席位和市场返还可能连续回调，模组 ID 与既有势力名近似。
- **建议实现／复验：** 单独保存建盟因果编号、关系表版本与易主前态。采用势力 ID，禁止用模组 ID 查所有权。 关系随机开关、两处市场归还及中途掉线后，检查永久成员、外交下限、市场主与黑市状态。
- **可复查位置示例：** ‘Knights of Ludd/mod_info.json:1-28’；‘Knights of Ludd/src/org/selkie/kol/helpers/KolStaticStrings.java:36’；‘Knights of Ludd/src/org/selkie/kol/plugins/KOL_ModPlugin.java:37,82-115’；‘Knights of Ludd/src/org/selkie/kol/world/GenerateKnights.java:44-63,84-96,136,192’

## P17 · 少女星域 (shojo_sector)

- **识别方式：** 原版资源覆盖，专用接入未确认。无 modPlugin、JAR 或争霸注册配置。。
- **原版环境：** 31 个 .faction 文件提供 portraits 等资源，按实际启用势力合并。
- **势力争霸环境：** 未发现专用调用。某些覆盖对象属于其他包，同名文件不会自动创建该势力。
- **证据范围：** 原包目录及资源键。未把头像覆盖计成势力注册。 版本限制：目标声明一致。
- **共享机制：** B39；专例：不同资源集合或加载次序可能使肖像路径失效，不代表外交或任务状态有变化。
- **建议实现／复验：** 只核对资源标识与替代路径，身份绑定加稳定人物 ID。避免传输贴图。 检查无目标势力时的加载、缺图回退，以及同人跨席显示和存读档。
- **可复查位置示例：** ‘ShojoSector/mod_info.json:1-8’；‘ShojoSector/data/world/factions/asm_relic.faction:1-5’

## P18 · 光环动力 (HaloDynamicsShipIndustry)

- **识别方式：** 配置注册＋争霸调用扩展类。HSIModPlugin 未见直接争霸探测，通过 customStarts.json 指向 HSIStalkerStart。。
- **原版环境：** onNewGame 调 HSIGen。onGameLoad 注册脚本与月监听，找不到 HSI_SpaceBridge_Market 会重入初始化。
- **势力争霸环境：** HSI_StalkerStart 仅固定图，写玩家势力、舰队、关系及 $HSISS_Start。agentConfig 为 HSI_GF3_HQ 与 HPSID 设成功率和侦测修正。
- **证据范围：** 源码＋配置。randomSector=-1 限制指定开局，不足以约束整个模组生成器。 版本限制：仅声明 0.98a，未指定 RC。
- **共享机制：** B01, B04, B05, B06, B08, B09, B10, B11, B12, B13, B14, B22, B28；专例：市场被合法销毁与初次缺失容易混淆，重复初始化可能带回实体或重置剧情。
- **建议实现／复验：** 单独保存市场创建与销毁记录，开局阶段和个人发舰分账。特工按市场设施版本结算。 随机图禁用该开局，固定图执行并移除桥头市场后冷读，核查重建、发舰和特工概率。
- **可复查位置示例：** ‘HaloDynamicsShipIndustry/mod_info.json:1-19’；‘HaloDynamicsShipIndustry/src/org/ajimu/HaloDynamics/scripts/HSIModPlugin.java:125-139,151-165’；‘HaloDynamicsShipIndustry/src/org/ajimu/HaloDynamics/campaign/customstart/HSIStalkerStart.java:21-48’；‘HaloDynamicsShipIndustry/data/config/exerelin/customStarts.json:2-10’

## P20 · 风险矿业 (HMI)

- **识别方式：** 可选直调＋配置＋争霸反查。HMI_modPlugin.onNewGameAfterProcGen 使用局部 haveNexerelin，同名静态字段另初始化为 false。。
- **原版环境：** 生成 HMI_gen，并按设置选附加生成器。特殊任务与蓝图入口是否隔离争霸类需核对。
- **势力争霸环境：** 固定图才调用 HMI_gen，后续经济回调读类字段。HMI_MaxSwap.getBlueprintPointValue 调 PrismMarket.getBlueprintValue。Kurita 的 complete2 构造 SpecialContactIntel。争霸警务识别 HMI_market。
- **证据范围：** 源码及符号。已找到方法体，未确认正常规则一定触发兑换或 complete2。hmi.faction 内 ID 为 HMI。 版本限制：目标声明一致。
- **共享机制：** B01, B02, B04, B05, B06, B07, B08, B09, B10, B11, B12, B13, B18, B19, B27, B30；专例：两处检测可能分歧。若无争霸仍进入引用 Prism 或特殊联系人类的分支，存在链接风险，未经运行确认。
- **建议实现／复验：** 为联系人和兑换各做能力探测。保存点数、蓝图、联系人状态，失败隔离到该入口。 两组合分别追踪酒馆接取到 complete 与 complete2 的可达性、报价和兑换。随机图核查经济回调。
- **可复查位置示例：** ‘HMI/mod_info.json:1-22’；‘HMI/src/data/scripts/HMI_modPlugin.java:38,110-145’；‘HMI/src/com/fs/starfarer/api/impl/campaign/rulecmd/HMI_MaxSwap.java:511-518’；‘HMI/src/data/campaign/intel/missions/kurita/hmi_KuritaM1.java:260-276’

## P21 · 远行之路 (yxz)

- **识别方式：** 原版生涯脚本与战斗 API，专用接入未确认。未发现 nexerelin 检测、争霸类型或配置。。
- **原版环境：** onGameLoad 通过 hasScript 去重后挂 yxz_jg。advance 扫描玩家舰队，移除带标记军官并解除舰长。
- **势力争霸环境：** 静态上沿用原版对象。OwnerGuard 还有战斗 ship.setOwner 路径，未发现受争霸控制。
- **证据范围：** 源码。未核实特定战斗一定触发守卫，也未看到专用争霸调用。 版本限制：目标声明一致。
- **共享机制：** B01, B39；专例：本地 playerFleet 清理与战斗 owner 变化都可能越过多人归属边界。
- **建议实现／复验：** 个人军官仅由所属 playerId 的授权变更生效。战斗阵营与产权分离，冲突时冻结调拨。 对照有无技能、客席军官、临时换边、撤退和重连，审计军官去向与战后船主。
- **可复查位置示例：** ‘yxzl/mod_info.json:1-24’；‘yxzl/jars/src/scripts/YxzModPlugin.java:10-13’；‘yxzl/jars/src/characters/skills/yxz_jg.java:26-41,77-121,159-181,191-209,300-309’

## P22 · 大豆船包 (BSC)

- **识别方式：** 纯配置接入＋原版舰船数据。无 modPlugin 和 JAR。modSettings.json 使用 nexerelin 命名空间。。
- **原版环境：** 原版 knownShips、舰船角色及武器数据生效，战斗脚本由内容引用。
- **势力争霸环境：** MiningHelperLegacy 经 MagicSettings.getFloatMap 读取 mining_weapon_strengths，BSC_Double_Mining_Laser 配置值为 3，武器表存在同 ID。
- **证据范围：** 配置＋争霸消费侧源码。单件强度不等于最终产量。 版本限制：目标声明一致。
- **共享机制：** B05, B19；专例：无入口类仍改变经济数值，按 JAR 数筛选会漏检。
- **建议实现／复验：** 按有效装备 ID 归并采矿参数，复用房主采矿结果，不建专用联网插件。 单件装备、拆除和重复请求时核对强度差、资源枯竭与货舱回执。
- **可复查位置示例：** ‘BSC 0.1.98.85/mod_info.json:1-14’；‘BSC 0.1.98.85/data/config/modSettings.json:2-5’；‘BSC 0.1.98.85/data/weapons/weapon_data.csv:1-3’；‘BSC 0.1.98.85/data/world/factions/hegemony.faction:1-7’
