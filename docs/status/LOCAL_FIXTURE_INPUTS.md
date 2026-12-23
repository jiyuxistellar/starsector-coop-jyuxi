# 缺失的本地回归输入
相对路径均位于 src/test/resources 下。原树 .gitignore 排除了历史私有投影与原版资源镜像；它们不是本包实际带入的 room33 28份和 B16 3份。没有原档、导出工具或合法授权副本时判阻塞，不造样本放宽断言。本轮没有重新执行以下测试。
|实际输入|使用类|合法来源及核对|
|---|---|---|
|coop301/structure/S4-H-structure.json、S4-G-structure.json|CoopTemporaryWorld301Test、GraphWorld301|由测试维护者授权提供同组 S4 主客投影，或用相同合法安装导出原场景的原生星区结构。检查别名、expectedFullV3Fingerprint、expectedPermanentV3Fingerprint 和243星系断言。不得将新 P0 档改名替代。|
|coop303/structure/S5-H-structure.json、S5-G-structure.json|CoopStaticNebula303Test、GraphWorld303|索取授权配对投影，或从原 S5 同代档用对应版本提取。检查别名、星云坐标、焦点/父体、指纹。GraphWorld303 可接收绝对目录；直接加载 resources 的测试仍需上列路径。没有相同自然场景则阻塞。|
|coop/d11dr/fleet.json|CoopD11DRStartTest|从经批准的历史性能开局获取有序舰队清单，或在合法同版本环境按相同开局导出 hull 与 variant。验证15艘、下标12 onslaught、8–12之间两艘eagle、各变体及维护标记。|
|coop/d11ds/expanded_cargo.png.base64.txt|CoopD11DSPreloadResourceTest|由本人合法RC8安装取得 graphics/hullmods/expanded_cargo.png，按标准Base64编码成本地文本；核对解码后字节与 expanded_cargo.sha256、ImageIO 尺寸，非 expanded_cargo_holds.png。|
|coop/d11dq/colossus3_Pirate.variant、prometheus_Super.variant、atlas_Standard.variant|CoopD11DQStartFlowTest.logisticsDoesNotCutNativeWeaponsOrFlux|从合法、未改的 RC8 原版数据按精确 variantId 取件。对照项目性能变体的武器组、通量排散/电容、货舱与燃料断言，勿用修改后变体冒充原版。|
记录输入 SHA256/来源、游戏与依赖版本。获取并核对后按类定向测试，例如 ./gradlew test --tests 'coop.seed.CoopTemporaryWorld301Test'。无法取得时不要伪造指纹或宣称能复跑整个离线套件。本轮不提供游戏原版图像/变体和历史私有存档的下载副本。
