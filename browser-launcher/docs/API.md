# 本地桥接 API v1

同源根为桥接显示的数字回环 HTTP 地址；默认 127.0.0.1:7766。所有 API 前缀 `/api/v1`。业务结果使用 JSON；错误返回非 2xx 和 `{error,apiVersion}`。没有文件路径读取、任意命令、远程管理或任意下载 URL 接口。

| 方法 | 路径 | 业务 |
| --- | --- | --- |
| POST | /session | `{code}` 配对，返回 csrf 并设置 HttpOnly Cookie；成功后轮换配对码 |
| GET | /session | 已配对页面刷新后恢复 csrf |
| GET | /status | 系统、实际进程、游戏、模组、待验收状态与当前业务 |
| POST | /game/detect | `{path}` 注册实际游戏根；空路径尝试发现 |
| GET | /game/verify | 版本、指纹、Classpath、安装完整性及 canLaunch |
| POST | /game/install、/game/repair | 随包模组事务安装或修复 |
| POST | /game/rollback | 幂等回滚最近未恢复事务 |
| POST | /game/launch | 独立原生游戏进程；started 不等于进入游戏 |
| GET | /room/status | 核对游戏进程与心跳的受限实时观察 |
| GET / POST | /room/config | 读取 / 保存原有联机选项与战役选择 |
| POST | /room/invite、/room/parse | 使用原有邀请编码与校验 |
| POST | /room/world-code、/room/seed | 世界设置校验码 / 新种子 |
| POST | /connection/diagnose | 原有 TCP/UDP 与房主预检；房主监听需要明确确认 |
| POST | /connection/public | 主动查询公网地址 |
| GET | /logs、/logs/launcher | 受限日志尾部 / 桥接即时状态说明 |
| POST | /logs/export | `{includeSave,confirm:true}` 生成诊断包，返回受鉴权下载 ID |
| POST | /logs/open-folder | 打开固定游戏日志目录 |
| GET | /download/固定随机ID | 仅下载本会话登记的受管导出文件 |
| GET | /guide | 随包使用说明文本，明确来源 |
| POST | /updates/check | 原作者上游发布信息，不自动安装 |
| WebSocket | /events | Cookie + 精确 Origin 鉴权；状态失效通知，前端重新 GET 真状态 |

除配对外，所有 API 需要 Cookie；POST 还需要 `X-Coop-CSRF`，精确 Origin，`application/json`。安装、修复、回滚、启动、配置保存及导出等需 `{confirm:true}`。页面的用户确认先于请求。

Host 只接受本次绑定的数字地址与端口；禁止公网绑定和不必要 CORS。令牌不放 URL，API 不接收查询参数。HTTP 头、请求体、连接数与 WS 帧有界；WS 只接受控制帧，不提供另一条命令通道。

`game.running` 是实际进程观测；`room.players=null` 代表没有可验证的游戏内实时人数；只读 IPC 不包含姓名、会话 ID、密码或令牌，超过 5 秒或 PID/开始时间不符立即失效。`engine.runtimeVerified=false` 与 `gameEntered=unverified` 保持独立。预览不产生虚假安装、启动或联机成功。

范围：保护本机服务免受网页跨站、DNS rebinding、常见路径穿越与误操作；未声称抵抗已经拥有同一用户权限并可并发修改游戏目录的本机攻击者。
