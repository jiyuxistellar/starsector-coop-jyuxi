# 源码架构：从一条请求跟到一份存档

本页说明现有实现，不是专用服务器已存在的证明。公开源码定位基于 `93b606f`；较新的行为对照 `d45dddb`。见[逐符号双版本路径和行号](status/SOURCE_MAP.tsv)。某项在公开树显示“无”时，不要复制一个同名类去替代尚未同步的开发代码。先核两个完整提交，差异见[状态页](DEVELOPMENT_STATUS.md)。

## 一次操作怎么走

1. **接入与会话。** `CoopModPlugin.onGameLoad(boolean)` 挂接游戏侧组件。握手用 `CoopHandshakeManifest.capture()` 采集版本/模组信息；会话由 `CoopSessionState` 管身份与生命周期，`CoopLobbyRoster.admit` 管席位。展示昵称、连接顺序不是玩家主键。握手不证明第三方游戏状态已适配；K1 的配置/签名边界见[兼容研究](research/mod-compatibility/COVERAGE.md)。
2. **传输与线程。** `CoopNetService` 上每个对端有 TCP 控制流，UDP 用于可丢弃的状态采样；`CoopPeerLink` 保留每席链路状态。`CoopMessages.encode/decode` 编解码控制消息。现有主通道由战役线程非阻塞推进，**不是每来一个包就起一个线程直接改游戏世界**。`CoopNetPump.advance` → `drainInbound`，通过 `CoopNetService.pollInboundEntry` 获取来源再分发。不要在网络收包/异步日志中调用会改变游戏对象的接口。可靠到达不等于业务提交，丢回执要查原操作结果。
3. **世界、任务与权威写入。** 客机表达意图，权威端按当前会话、版本、玩家及资源条件裁决，向各席分发结果；客户端展示不能代替资产账。`CoopWorldDelta` 负责表示世界差异；`CareerMissionAdapters.register`（候选）按任务 ID 和原类型匹配；已接入口不代表从接取到结算都能自行完成。基线区分世界共享事件、个人任务及全员永久能力，拒绝把主机的全局状态当作每个玩家的状态。
4. **战斗不是单一布尔。** 意向/邀请、接受、准备、共同入场、实际部署、战后许可和结算分别记录。`CoopSharedBattleSession.acceptJoin/markReady` 和 `authorityPlayerId()` 处理局部战斗状态；`CoopDelegatedBattleCoordinator.Binding` 绑定轮次、执行席及其范围；`CoopBattleBridge` 把战役与原生战场联系起来。委托某席执行战斗不等于把全战役、存档或别人的财产权交给该席。第 71 批 F38 明确说明“连接超期已记下”与“旧场已无法实际部署”不是一回事。
5. **资产与打捞。** 会话确认的 `playerId` 绑定个人快照；`CoopGuestSnapshotStore.publish(String authenticatedPlayerId, CoopGuestSnapshot)` 提供检查点。`CareerAssetCheckpoint.beginMutation/endMutation`、`CoopDebrisArchive.debit/manifest` 属候选侧的事务、扣料、货单轨迹。业务要区分备料、扣料、生成清单、实收、收到回执；用同一原单重连只能补交已确定的权益，不能重新生成一笔。账目闸门按所有者隔离；全局货舱、房主本地余额不是客机的余额。
6. **保存、冷读和退场。** `CoopSaveCheckpoint.onLocalGameSaved/onCheckpointReceived` 连接原生保存通知与跨席切点；候选 `CoopSaveExchange` 绑定请求/玩家/租约，`CoopReconnectCoordinator.beginHostWait` 跟踪宽限期。真正验收点是全席完全退出、同一代档各自冷读、按有效席位重建房间、核对资产、复存再冷读。仅写到磁盘、看见成功弹窗或 TCP 再连都不够。
7. **兼容边界。** `CoopNexPublicAccess.invoke/field`（候选）和 `CoopNex122Signatures` 用于核对明确的类型/成员；签名存在不能证明效果、权限或可恢复。已有代码对应 K1–K19，B01–B43 是研究识别机制，G01–G09 是**拟开发的业务接口**。插件贡献势力配置与插件把钱转给玩家，是两类不同同步任务。[研究目录](research/mod-compatibility/README.md)与[服务器提案](SERVER_DEVELOPMENT.md)使用同一组术语。

## 排查与交接

先查第一处不同：验身份 → 查会话/代次与战斗轮 → 查权威提交 → 查玩家账 → 查送达／回执 → 冷读。若卡于中途，记录最后成功阶段、各席动作、期望与实际、相关类/方法和线程（确实可得时）。不因类名相似就宣布根因。涉及专服所有权、跨场战斗并行、持久化模型等改变的，先走设计 PR。
