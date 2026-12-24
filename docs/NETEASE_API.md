# 网易中国版 API 与协议参考（Android / GGBond Launcher）

本文整理 GGBond Launcher 已实现的网易登录、大厅、房间、购买与原生游戏协议能力，并补充公开参考仓库中的扩展接口、模组下载流程、ToolDelta 事件对照与后续扩展建议。仅面向 Android 端实现。

- 已实现部分以 `auth/src/com/ggbond/launcher/auth/`、`android-launcher/plugin-api`、`NTvector-main/application/Core` 当前源码为准。
- 扩展部分来自本机只读参考仓库 `WY-MC-API-Collection`、`WPFLauncher`、`ToolDelta`；抓包内容只保留 host、method、path 与 JSON 键名，不含任何 token、user-token、sead、账号、uid、device id、邮箱、角色名、设备型号或字段值。
- 扩展接口用于研究与后续实现参考；实际调用前必须重新抓包验证。当前启动器**没有**向插件暴露通用 HTTP 接口，`GameApi.post` 也是包内可见，不能由插件直接调用。

状态记号（第 2 节）：`直调` = host、鉴权头与现有 `GameApi.post` 一致，新增同包包装方法即可复用；`需改(GET)` = 现有 post 只支持 POST；`需改(host)` = 需要新增 host 常量；`需改(header)` = 需要额外请求头；`缺` = 抓包中没有实际动作请求。

## 1. 已实现 API 清单

### 1.1 主机、平台与鉴权

| 用途 | PC 平台 | PE 平台 |
| --- | --- | --- |
| 游戏网关 `GameApi.gateway(pe)` | `https://x19apigatewayobt.nie.netease.com` | `https://g79apigatewayobt.minecraft.cn` |
| 大厅/网页接口 `GameApi.PE_WEB` | — | `https://g79mclobt.minecraft.cn` |
| 服务器列表 | `https://x19.update.netease.com/serverlist/release.json` | `https://g79.update.netease.com/serverlist/adr_release.0.17.json` |
| MKey/认证核心 | 默认 `https://x19obtcore.nie.netease.com:8443`（可被 `CoreServerUrl` 覆盖） | 由服务器列表的 `CoreServerUrl` 指定；回退 `https://g79obtapigtcoregray.minecraft.cn` |
| 认证服务器 `AuthServerUrl` | 默认 `https://g79authobt.nie.netease.com` | 默认 `https://g79authobt.minecraft.cn` |
| 请求 UA | `HttpClient.UA_WPF`（启动器标识） | `HttpClient.UA_PE`（Android 4399 WebView 标识） |

普通网关请求的公共头与行为：

- `user-id`：当前游戏 UID。
- `user-token`：`X19Signer.computeDynamicToken(path, body, token)` 计算出的动态令牌；不是长期 token 本身。
- `Content-Type: application/json`；`GameApi.post` 按平台附加 `UA_WPF` 或 `UA_PE`。
- 抓包中常见但客户端**未发送**的可选头：`x_trace_id`；部分接口抓包带有 `server: home`（见 2.2 备注）。
- `GameApi.post` 只接受 POST，按 `host + path` 发起；响应必须是 JSON 且 `code == "0"`，否则抛 `ApiException` 或普通异常。
- 认证失败判定以 `GameSession.authFailure` 为准：HTTP 401、`code == "401"` 或 `"10"`、消息包含“请先登录/未登录/登录失效/登录过期/会话失效/令牌过期”等；失败时 `GameSession.rejected` 标记过期，可尝试自动续期并重试一次。
- 请求期间若平台或账号会话切换（`GameSession.key` / `accountKey` 变化），现有实现会拒绝继续并提示重新加载。

X19 动态签名（`X19Signer.computeDynamicToken`，PC/PE 共用）：

1. `inner = md5hex(rawToken) + body + "0eGsBkhl" + path去掉末尾连续的"?"`
2. `digest = md5hex(inner)` 的 32 个十六进制字符按 UTF-8 字节取 256 位。
3. 256 位循环左移 6 位，再与 `digest` 字节逐字节 XOR。
4. 结果 Base64（无换行），取前 16 个字符，`+` 替换为 `m`、`/` 替换为 `o`，末尾追加 `1`。
5. `body` 必须与实际发送的 UTF-8 字节串完全一致（含空格与键顺序）；签名前去掉的是路径末尾 `?`，不是 `/`。

### 1.2 X19 登录与 MKey

| 平台 | 方法 | 地址 | 请求字段（仅键名） | 说明 |
| --- | --- | --- | --- | --- |
| PC | POST | `{CoreServerUrl}/login-otp` | body 直接为 sauth JSON | 返回 `entity.aid`、`entity.otp_token`；HTTP 非 2xx 或 `code != 0` 失败 |
| PC | POST | `{CoreServerUrl}/authentication-otp` | `sa_data`（JSON 字符串，含 `app_ver`）、`sauth_json`、`version{version}`、`aid`、`otp_token` | body 先用 X19 PC 信封加密；响应二进制解密后为 JSON，取 `entity.entity_id`、`entity.token`；`code=29` 带 `details.ban_msg`/`ban_to_ts` 封禁信息 |
| PC | POST | `{gateway}/user-detail/query/other` | `entity_id`、`is_need_recharge_benefit` | 登录后补昵称与头像：`entity.nickname`、`entity.headImage` |
| PE | POST | `{CoreServerUrl}/pe-authentication` | `sa_data{...}`、`engine_version`、`patch_version`、`message`、`sauth_json`（登录前置 `platform="ad"`）、`seed`、`sign` | body 先 G79 v12 信封加密再转十六进制；响应解密后取 `entity.entity_id`、`entity.token`；`sa_data` 为设备字段对象（见源码，勿复制实际值） |
| PE | POST | `https://g79apigatewayobt.minecraft.cn/user-detail/query/other` | `entity_id`、`is_need_recharge_benefit` | 同上，取昵称与头像 |
| PC/PE | POST | `https://service.mkey.163.com/mpay/...` | 见 `MKeyClient.java` | 4399 手机号短信、二维码、账号票/设备注册等 MKey 服务；短信发送、验证码校验、二维码创建/图片/查询、ticket、qrcode exchange_token、设备 users 等 |

- `MKeyPc.login` 与 `MKeyPe.login` 成功后均返回并保存 `token`、`userId`、昵称、头像及归属账号的 auth 服务地址；`AuthManager` 的五种登录方式（4399 账号、Cookie、邮箱、短信、二维码）最终都会进入上面两条 MKey 链之一。
- PC 的登录请求使用 `WPFLauncher` UA；PE 的 MKey 请求在本机 `MKeyPe` 中按 Android 设备信息构造成 `PE_C++` 的 `sa_data`（`first_udid`/`udid` 等字段名保留，值是随机生成的本机标识）。
- `AuthStore` 保存的是 Base64 文本 `token`；原生侧通过 `AuthManager.SessionSnapshot` 只拿 `platform`、`userId`、`displayName`、`authServerUrl`、`engineVersion`、`patchVersion`、`systemId` 与 `tokenBase64`，不把 sauth、密码、短信码交给原生引擎。

### 1.3 大厅、房间、购买与玩家信息（`LobbyClient` / `RoomJoiner`）

| 功能 | 平台 | host | method + path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 专区列表 | PE | `g79apigatewayobt.minecraft.cn` | POST `/pe-user-item-purchase` | `channel_id`、`length`、`filter_my_favorite`、`first_type_id`、`order_flag`、`offset`、`asc_flag`、`filter_type`、`download_iids` | 响应 `entities[]`：`item_id`、`res_name`、`title_image_url`/`image_url`、`online_num` |
| 专区列表 | PC | `x19apigatewayobt.nie.netease.com` | POST `/user-item-purchase/query/search-by-user` 后 POST `/item-buy-list/query/search-mcgame-items` | 前者 `item_type`、`master_type_id`、`beginTime`、`endTime`、`offset`、`length`；后者 `item_ids`、`entity_ids` | 取已购专区；`includeCatalog` 或列表为空时合并内置推荐专区 ID；响应 `entities[]`：`iid`/`item_id`、`name`、`title_image_url`/`image_url`、`online_count`、`room_count` |
| 购买专区/组件 | PE | `g79mclobt.minecraft.cn` | POST `/pe-purchase-item/` | `item_id`、`expertcomment_info{item_id,expertcomment_id,video_url,expert_id,buy_path,coupon_ids,cdk_code}` | `buy_path` 形如“首页-联机大厅-详情页:<id>” |
| 购买专区/组件 | PC | `x19apigatewayobt.nie.netease.com` | POST `/user-item-purchase` | `entity_id`、`item_id`、`item_level`、`user_id`、`purchase_time`、`last_play_time`、`total_play_time`、`receiver_id`、`buy_path`、`coupon_ids`、`diamond`、`activity_name`、`batch_count` | `buy_path` 为固定业务串，见源码 |
| 房间搜索 | PC/PE | PC `x19apigatewayobt.nie.netease.com`；PE `g79mclobt.minecraft.cn` | POST `/online-lobby-room/query/search-by-name` | `room_name`、`res_id`、`version`、`offset`、`length` | 房间名/房间号搜索；`length` 限制 1–100；响应 `entities[]` |
| 专区房间列表 | PC/PE | 同上 | POST `/online-lobby-room/query/list-room-by-res-id` | `res_id`、`version`、`with_friend`、`offset`、`length` | `res_id` 即专区 ID；默认专区取 `systemId` 冒号前部分 |
| 进入大厅房间 | PC/PE | `GameApi.gateway(pe)` | POST `/online-lobby-room-enter` | `room_id`、`password`、`check_visibilily`；PE 额外 `lobby_manifest_version` | PE 的 `lobby_manifest_version` 来自进房参数；`check_visibilily` 为源码字段拼写 |
| 房间分配 | PC | `x19apigatewayobt.nie.netease.com` | POST `/online-lobby-game-enter` | body 为空字符串 `""` | 响应 `entity.server_host`、`entity.server_port`，供原生 RakNet 使用；当前实现按参考客户端发送空 body，调用前建议重新验证 schema |
| 房间分配 | PE | `g79apigatewayobt.minecraft.cn` | POST `/online-lobby-game-enter` | 同上 | 同上 |
| 退出大厅房间 | PC/PE | `GameApi.gateway(pe)` | POST `/online-lobby-room-enter/leave-room` | `room_id`；PE 额外 `team_quit` | 当前在拿到分配地址后调用一次，失败忽略 |
| 批量玩家资料 | PC/PE | PC `x19apigatewayobt.nie.netease.com`；PE `g79apigatewayobt.minecraft.cn` | POST `/user-else-detail-many` | `uids`（字符串，多个 UID 用 `;` 拼接） | 响应 `entities[]`：`id`、`nickname`、`headImage`、`avatar_image_url`、`avatar_url`、`static_url` |
| 当前玩家资料 | PC/PE | 同网关 | POST `/user-detail/query/other` | `entity_id`、`is_need_recharge_benefit` | 会話校验探针使用；响应 `entity.nickname`、`entity.headImage` |

- 房间列表响应 `Room` 解析字段：`entity_id`、`room_name`、`res_id`、`owner_id`、`version`、`lobby_manifest_version`、`member_uids[]`、`cur_num`（缺省时取成员数）、`max_count`、`password`（数字/布尔/字符串的 1/true 视为有密码）。
- `lobbyVersion` 常量：PE 为 `1.21.120`，PC 为 `1.21.130`（仅用于大厅接口 `version` 字段）。
- 加入房间时若网关返回业务码 `501`，且调用方提供了专区 `zoneItemId`，当前实现会先执行一次 `LobbyClient.purchaseComponentSync` 再重试 `online-lobby-room-enter` 一次；不会无限重试。
- 进房流程：`/online-lobby-room-enter` → `/online-lobby-game-enter` → 取 `server_host/server_port` → `/leave-room`；原生连接使用响应里的 RakNet 地址和 `systemId`（`NeteaseServerID`）。

### 1.4 原生 RakNet / 游戏协议能力

- 启动：`NativeEngine.start()` 校验认证快照后调用 `nativeStartRakNet`；Android 原生核心只支持 RakNet，NetherNet 未实现。
- 认证：`LoginAuth::Login` 生成 EC 密钥对，向 `{AuthServerUrl}/authentication-v2` 发送 encrypted body，头部为 `user-id` 与基于 token 的动态 `user-token`（原生侧对 token 先做 MD5 的变体，并输出大写十六进制，见 `LoginAuth.cpp`），UA 为 `libhttpclient/1.0.0.0`。
  - 请求字段：PC 为 `bit`、`clientKey`、`displayName`、`engineVersion`、`netease_sid`、`os_name`、`patchVersion`、`pcCheck`、`platform`、`uid`；PE 为 `bit`、`clientKey`、`displayName`、`engineVersion`、`netease_sid`、`os_name`、`patchVersion`、`uid`。
  - 响应 `chain[]` 被重新签发，`skin` 数据被签名；失败且本地模式可回退到 `LoginLocal`（`AuthenticationType=2`，P2P/LAN 自签链）。
- RakNet/握手：`NetworkSettings` 决定 zlib/zlib-stream/无压缩；发送 `LoginPacket`（chain + skin + 协议版本）；收到 `ServerToClientHandshake` 后解析 JWT 的 `x5u` 与 `salt`，ECDH 共享秘钥与 salt 做 SHA-256 得到会话密钥，初始化 AES，回 `ClientToServerHandshake`。
- `PlayStatus`：`0`（LoginSuccess）与 `3`（PlayerSpawn）继续；其它值断开并发出 `on_play_status`。
- `StartGame`：设置实体与玩家位置，发送 `NeteaseJson` 的 `LOGIN_UID`，按配置发送 `RequestChunkRadius`（6/12），发送加载界面包，启动 `runLoopAuthInput` 周期发送 `PlayerAuthInput`，并触发 `start_game`。
- 资源包：自动回复 `ResourcePackClientResponse`（Have all packs / Completed），发出 `on_resource_packs_info`。
- 原生事件与结构化解码见第 4 节；Java 插件可用 `PluginContext.sendCommand`、`sendPacket(packetId, payload)`、`emitEvent`、`engineState` 与 GFT1 文件发送。当前**没有** HTTP 调用桥接，扩展开关 API 必须在启动器 Java 侧新增实现。
- 大文件 GFT1 帧：`GFT1 | transfer_id:u64be | total_size:u64be | offset:u64be | final:u8 | bytes`；单次 32 KiB 分块、发送队列约 96 KiB 水位、单文件上限 1 GiB，事件 `native.file_transfer` 回报进度与取消结果。

## 1.5 已内置到 APK 的扩展 API（`NeteaseApi` / `PluginContext.apiCall`）

以下接口已在 APK 内实现并可直接使用（不再只是文档）：`friends.list`（`/user-allfriends-with-detail`）、`friends.requests`（`/user-addme-friends/`）、`friends.search`、`friends.add`、`friends.reply`、`friends.recommend`、`friends.multi`、`rental.my`、`rental.search`、`rental.rank`、`rental.update`、`rental.control`、`rental.world`、`mods.search`、`mods.detail`、`mods.keywords`、`lobby.rooms`、`lobby.invite`、`profile.bag`，以及任意网关路径的 `raw` 调用。插件通过 `PluginContext.apiCall(method, argumentsJson)` 使用；账号页也内置了“好友列表 / 好友申请 / 推荐好友 / 搜索玩家 / 我的租赁服 / 搜索模组”入口。下列抓包表格中其余接口仍为参考清单，可先用 `raw` 调用验证后再封装。

## 2. 扩展 API 清单（来自 `WY-MC-API-Collection`）

该仓库共 **81 个操作目录**、555 个 request 文件；排除 `drpf-g79.proxima.nie.netease.com`（行为/埋点上报）、`*.fp.ps.netease.com`（文件 review）、`salog`、`diagnostic-log`、`whoami`、`netlink-sigma`、`g79.update.netease.com` 等辅助请求后，保留 `g79apigatewayobt.minecraft.cn`、`g79mclobt.minecraft.cn` 与 `g79mcltransfer.minecraft.cn`，得到 **112 个去重网关端点**（`x19-apigateway` 在本集合中仅见 telemetry 的 `/diagnostic-log`，故未纳入）。下表按操作列出 1 条主请求，其他相关请求放在“配套”。

- 请求字段列只列 **JSON 顶层键名**；`server_properties`、`msg`、`expertcomment_info`、`sa_data` 等对象的内部键随操作变化，未展开，完整键名可在参考仓库的 request 文件中查看（抓包值一律不复制）。
- `实体` 响应普遍为 `{"code":"0","entities":[...]}`；`code` 可能是字符串或数字，调用方应兼容。
- 鉴权：抓包中网关接口基本都是 `user-id` + `x19 动态签名 user-token`（`md5(token) + body + "0eGsBkhl" + path`，算法见 1.1）；`x_trace_id` 为可选头，客户端当前未发送。
- 这些接口来自公开抓包整理，未在本机逐一在线上复验；实际实现前需要重新抓包验证字段、host、错误码与返回结构。**不要提交或硬编码任何 token、账号、uid、设备标识。**

分组：个人、好友、开发者、我的山头、我的租赁服、新鲜事、租赁服、组件/模组、群组、联机大厅、网络游戏。

<!--TABLES-->


### 2.1 个人

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 查看背包 | g79apigatewayobt.minecraft.cn | POST | `/user_bag/query_user_bag` | first_type_list, length, first_type, offset | 直调；配套：POST /home-get-user-pet-detail、POST /pe-item/query/search-by-type/ |

### 2.2 好友

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 发送消息 | g79apigatewayobt.minecraft.cn | POST | `/interconn/web/activtiy/record-user-action` | action_type | 直调；仅行为上报，未捕获真正发送消息请求 |
| 同意好友申请 | g79apigatewayobt.minecraft.cn | POST | `/user-reply-friend/` | accept_ui, accept, fid | 直调；配套：POST /user-addme-friends/、POST /friend-ship/intimacy-apply-list |
| 拒绝好友申请 | g79apigatewayobt.minecraft.cn | POST | `/user-reply-friend/` | accept_ui, accept, fid | 直调；配套：POST /user-addme-friends/、POST /friend-ship/intimacy-apply-list |
| 查看推荐好友 | g79apigatewayobt.minecraft.cn | POST | `/friend-ship/get-together-recent-player` | is_new, length, version, tab, offset, isYouthProtect | 直调 |
| 添加好友 | g79apigatewayobt.minecraft.cn | POST | `/user-apply-friend/` | comment, add_type, message, add_ui, fid | 直调；配套：POST /user-addme-friends/ |
| 添加好友（搜素玩家） | g79apigatewayobt.minecraft.cn | POST | `/user-search-friend/` | name_or_mail | 直调 |
| 申请亲密关系 | g79apigatewayobt.minecraft.cn | POST | `/friend-ship/intimacy-apply` | apply_uid, relation | 直调；配套：POST /friend-ship/intimacy-buildable |
| 解除亲密关系（主动解除） | g79apigatewayobt.minecraft.cn | POST | `/friend-ship/intimacy-apply` | apply_uid, relation | 直调；配套：POST /friend-ship/intimacy-list |
| 解除亲密关系（被邀请解除） | g79apigatewayobt.minecraft.cn | POST | `/friend-ship/intimacy-reply` | reply_uid, accept | 直调；配套：POST /friend-ship/intimacy-list、POST /user-addme-friends/、POST /friend-ship/intimacy-apply-list |

### 2.3 开发者

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 搜素开发者 | g79apigatewayobt.minecraft.cn | POST | `/pe-developer-homepage/search_developer_by_keyword` | length, keyword, offset | 直调；配套：POST /pe-developer-homepage/load_developer_homepage/get、POST /pe-developer-homepage/load_items_by_developer_info_id、POST /pe-developer-homepage/get-developer-upload |
| 给开发者留言 | g79apigatewayobt.minecraft.cn | POST | `/pe-developer-homepage-comment/commit_homepage_comment` | comment, developer_info_id | 直调 |
| 订阅 取消订阅 开发者 | g79apigatewayobt.minecraft.cn | POST | `/pe-developer-homepage/fellow_developer` | developer_info_id | 直调；配套：POST /pe-developer-homepage/cancel_fellow |

### 2.4 我的山头

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 创建-删除 山头邀请链接 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/generate-invite-code` | expire_time, permission, sid | 直调；配套：POST /domain-server/remove-invite-code |
| 创建山头世界 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/init-server` | backup_id, mcserver_version, sid | 直调；配套：POST /domain-server/get-server-storage-list、POST /domain-server/get-server-detail、POST /domain-server/create-server-backup |
| 创建山头世界（采用山头地图模板） | g79apigatewayobt.minecraft.cn | POST | `/pe-user-item-purchase/` | channel_id, length, first_type_id, order_flag, filter_domain_server, offset, asc_flag, filter_type, download_iids | 直调 |
| 创建山头（购买山头） | g79apigatewayobt.minecraft.cn | POST | `/user-currency-new/query` | currency_list, currency_list[] | 直调；抓包仅见查询，修改/购买请求未捕获 |
| 删除山头世界 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/delete-server-storage-list` | backup_id, sid | 直调；配套：POST /domain-server/get-server-backup-list |
| 山头名字 描述 修改 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/update-server-basic-settings` | desc, mcserver_version, name, current_capacity, sid | 直调 |
| 山头备份覆盖 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/rebuild-world-by-storage` | storage_key, sid | 直调；配套：POST /domain-server/update-server-game-settings |
| 山头存档组件修改 | g79apigatewayobt.minecraft.cn | POST | `/pe-user-item-purchase/` | channel_id, length, first_type_id, order_flag, union_first_types, filter_domain_server, offset, asc_flag, filter_type, download_iids, keyword, my_favorite_id, my_favorite_flag, include_benefit_item | 直调；抓包仅见组件查询/购买，实际修改请求未捕获 |
| 山头恢复订阅 | g79apigatewayobt.minecraft.cn | POST | `/user-currency-new/query` | currency_list, currency_list[] | 直调；抓包仅见查询，修改/购买请求未捕获 |
| 山头最大人数修改 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/update-server-basic-settings` | desc, mcserver_version, name, current_capacity, sid | 直调 |
| 山头编辑世界各种参数 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/update-server-game-settings` | server_properties, backup_id, sid | 直调；配套：POST /domain-server/get-server-detail、POST /pe-user-item-purchase/ |
| 开关山头服 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/start-server` | sid | 直调；配套：POST /domain-server/get-server-detail、POST /domain-server/get-online-players、POST /domain-server/stop-server |
| 我的好友的山头-sid查看山头 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/get-server-detail` | sid | 直调 |
| 查看被邀请加入山头服记录（无人拉我所以为空） | g79apigatewayobt.minecraft.cn | POST | `/domain-server/get-invite-list` | ∅ | 直调 |
| 清除山头全部成员 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/remove-server-member` | remove_all, fid, sid | 直调；配套：POST /domain-server/get-server-members、POST /domain-server/get-owner-invitations |
| 移除山头成员 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/remove-server-member` | remove_all, fid, sid | 直调 |
| 调整山头邀请链接参数 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/update-invite-code` | expire_time, permission, code, sid | 直调 |
| 通过邀请码加入山头 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/join-server-with-invite-code` | code | 直调；配套：POST /domain-server/get-other-servers |
| 邀请好友进入山头服 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/invite-friend` | permission, invite_type, fid, sid | 直调 |

### 2.5 我的租赁服

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 创建世界-开启租赁服（重置后执行的操作） | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server/initialize` | official_mods, async, server_id, server_properties, server_version | 直调；配套：POST /rental-server-control/update、POST /rental-server-control/get-status、POST /my-rental-server/query/search-by-user |
| 备份-还原租赁服存档 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-backup-restore` | backup_id, world_id, sid | 直调；配套：POST /rental-server-backup/query/search-by-server、POST /rental-server-backup-upload/create-async、POST /my-rental-server-info/query/info |
| 开启-关闭租赁服 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-control/update` | status, server_id, version | 直调；配套：POST /rental-server-control/get-status、POST /my-rental-server/query/search-by-user |
| 我的租赁服信息 | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server/query/search-by-user` | length, offset | 直调；配套：POST /rental-server-world-settings/get、POST /rental-server-backup/query/search-by-server、POST /my-rental-server/update |
| 把玩家移出黑名单 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-player/update` | status, entity_id, is_online | 直调；配套：POST /rental-server-player/query/search-by-server |
| 拉黑玩家 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-player/update` | status, entity_id, is_online | 直调；配套：POST /rental-server-player/query/search-by-server |
| 查看租赁服历史加入 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-player/query/search-by-server` | status, server_id, order_type, is_online, length, offset | 直调 |
| 租赁服世界设置 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-world-settings/get` | server_id, world_id | 直调；配套：POST /get-currency-online/ |
| 租赁服升级续费 | g79apigatewayobt.minecraft.cn | POST | `/user-currency-new/query` | currency_list, currency_list[] | 直调；抓包仅见查询，修改/购买请求未捕获 |
| 租赁服头像修改-名字修改 | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server/update` | server_id, server_name, min_level, visibility, pwd, image_url | 直调；配套：POST /my-rental-server/query/search-by-user |
| 设置租赁服公开性 | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server-info/query/info` | server_id | 直调；抓包仅见查询，修改/购买请求未捕获 |
| 设置租赁服密码 | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server/update` | server_id, server_name, min_level, visibility, pwd, image_url | 直调；配套：POST /my-rental-server/query/search-by-user |
| 设置进入最低等级 | g79apigatewayobt.minecraft.cn | POST | `/my-rental-server/update` | server_id, server_name, min_level, visibility, pwd, image_url | 直调；配套：POST /my-rental-server/query/search-by-user |
| 重置租赁服 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-control/update` | status, server_id, version | 直调；配套：POST /rental-server-control/get-status、POST /my-rental-server/query/search-by-user |

### 2.6 新鲜事

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 新鲜事点赞 | g79apigatewayobt.minecraft.cn | POST | `/user-like-moment` | msg_id, push_uid | 直调 |
| 新鲜事热门话题 | g79apigatewayobt.minecraft.cn | POST | `/pe-get-user-setting-list` | settings | 直调；话题内容另见 x19-pyq.webcgi.163.com GET /message/apps/x19/client/hot_categories?uid=<uid> |
| 新鲜事评论 | g79apigatewayobt.minecraft.cn | POST | `/user-comment-moment` | content, push_uid, fid, commentid, image, msg_id, src_comment_id, commented_uid | 直调 |

### 2.7 租赁服

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 举报租赁服 | g79apigatewayobt.minecraft.cn | POST | `/user-moment-report` | msg, type | 直调 |
| 向租赁服点赞和取消点赞 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-like/update` | server_id, is_like | 直调 |
| 好友租赁服 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/available-friend-server` | sort_type, world_name_key, order_type, offset | 直调 |
| 我的收藏租赁服 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-favorite/get-all` | offset | 直调 |
| 搜素租赁服-查看服主信息 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/search-by-name` | server_name, offset | 直调；配套：POST /rental-server-like/get、POST /rental-server-favorite/query-status、POST /rental-server-player/query/search-by-server |
| 收藏和取消收藏租赁服 | g79apigatewayobt.minecraft.cn | POST | `/rental-server-favorite/update` | server_id, is_favorite | 直调 |
| 最近访问 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/recent-visit-server` | offset | 直调 |
| 租赁服在线人数榜 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/available-by-sort-type` | sort_type, order_type, offset | 直调 |
| 租赁服最受欢迎榜 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/available-by-sort-type` | sort_type, order_type, offset | 直调 |
| 租赁服最新榜 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/available-by-sort-type` | sort_type, order_type, offset | 直调 |
| 租赁服综合榜 | g79apigatewayobt.minecraft.cn | POST | `/rental-server/query/available-by-sort-type` | sort_type, order_type, offset | 直调 |
| 邀请好友至租赁服 | g79apigatewayobt.minecraft.cn | POST | `/user-allfriends-with-detail` | ∅ | 直调；仅见好友列表/上报；实际邀请请求未捕获 |

### 2.8 组件 模组

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 山头组件专区-最热-最新 | g79apigatewayobt.minecraft.cn | POST | `/domain-server/get-server-component-pool` | filter_iid_list, sort_type, first_type, length, offset | 直调 |
| 搜素模组 | g79apigatewayobt.minecraft.cn | POST | `/pe-item/query/search-by-keyword/` | second_type, official_skin, filter_domain_server_item, sort_type, first_type, offset, keyword, price_type, init, channel_id, length | 直调；配套：POST /pe-item/search-recommend-association-v2、POST /pe-item-detail-v2 |
| 模组秒杀 | g79apigatewayobt.minecraft.cn | POST | `/flash-sale/info` | need_order, sale_list | 直调；配套：POST /flash-sale/order |
| 组件码搜素 | g79apigatewayobt.minecraft.cn | POST | `/pe-item-detail-v2` | item_id, channel_id, need_record, source | 直调 |

### 2.9 群组

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 举报群组 | g79apigatewayobt.minecraft.cn | POST | `/user-moment-report` | msg, type | 直调 |
| 修改群组参数 | g79apigatewayobt.minecraft.cn | POST | `/change-group-invite-perm` | groupid, invite_perm | 直调；配套：POST /get-group-member、POST /update-group-top |
| 修改群组名字 | g79apigatewayobt.minecraft.cn | POST | `/change-group-name` | groupid, group_name | 直调；配套：POST /get-group-member |
| 创建群组 | g79apigatewayobt.minecraft.cn | POST | `/create-group` | group_name | 直调；配套：POST /get-all-groups/、POST /get-group-member、POST /group-invite |
| 邀请成员至群组 | g79apigatewayobt.minecraft.cn | POST | `/group-invite` | invite_list, groupid | 直调 |

### 2.10 联机大厅

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 举报联机房间 | g79apigatewayobt.minecraft.cn | POST | `/user-moment-report` | msg, type | 直调 |
| 关闭联机房间 | — | — | — | — | 抓包未包含关闭请求（仅 drpf 上报/文件 review） |
| 创建联机房间 | — | — | — | — | 抓包未包含创建请求；仅见 POST /online-lobby-room/query/get-slogan-config、POST /pe-cloud-save/get-vip（g79apigatewayobt.minecraft.cn）、POST /single-room-info（g79mcltransfer.minecraft.cn）等配套 |
| 加入房间 | g79mcltransfer.minecraft.cn | POST | `/single-room-info` | rid, hid | 需改(host)；实际进房见 RoomJoiner 的 /online-lobby-room-enter 与 /online-lobby-game-enter；抓包仅见 single-room-info 等；配套：POST /transfer-room/get-room-chat-group-id |
| 房间号搜素 | g79mcltransfer.minecraft.cn | POST | `/single-room-info` | rid, hid | 需改(host) |
| 房间大厅 | g79apigatewayobt.minecraft.cn | POST | `/query_lobby_room_list` | count, tag_id | 直调；配套：POST /online-lobby-room/get-multi-room-info、POST /online-lobby-room/query/friend-playing-room |
| 本地联机 | g79mcltransfer.minecraft.cn | POST | `/room-with-friend` | total, tag, uid | 需改(host)；配套：POST /room-related、POST /item/query/search-by-ids |
| 联机房间参数调整 | g79mcltransfer.minecraft.cn | POST | `/single-room-info` | rid, hid | 需改(host)；抓包仅见查询，修改/购买请求未捕获 |
| 联机玩法和房间关键词搜素 | g79apigatewayobt.minecraft.cn | POST | `/pe-item/query/search-lobby-res-by-keyword` | length, asc_flag, sort_type, keyword, offset | 直调；配套：POST /online-lobby-room/query/search-by-name-v2 |
| 邀请好友进入联机房间 | g79apigatewayobt.minecraft.cn | POST | `/send-lobby-invite-notice` | invite_uids, item_id, room_id, invite_type | 直调 |

### 2.11 网络游戏（想实现搜素需要自己抓id）

| 操作 | host | method | path | 请求字段（仅键名） | 备注 |
| --- | --- | --- | --- | --- | --- |
| 网络游戏（想实现搜素需要自己抓id） | g79apigatewayobt.minecraft.cn | POST | `/user-multi-friends-with-detail` | fids | 直调 |


## 3. WPFLauncher API

`WPFLauncher` 源码位于只读参考仓库 `WPFLauncher/`（C#，参考客户端）。以下流程和端点仅作资料记录；除 3.3 标注的 PC 登录类端点与当前启动器已有实现相近外，**模组搜索/下载/解密流程尚未在 GGBond Launcher 实现**。

### 3.1 模组下载流程（源码 `WPFLauncher.Pages/ItemDownloadProgress.cs` 等）

| 步骤 | 方法 | 地址 | 请求字段（仅键名） | 说明 |
| --- | --- | --- | --- | --- |
| 1 | POST | `https://x19mclobt.nie.netease.com/pe-item/query/search-lobby-by-id-list` | `item_ids[]` | `ProtocolOption.Normal`；响应 `entities[]` 含 `iid`、`res_name`、`lobby_res_url` 等下载信息 |
| 2 | POST | `https://x19obtcore.nie.netease.com:8443/pe-item/get-encryption-key-list-for-guests` | `device_id`（传空字符串）、`item_ids[]` | `ProtocolOption.CommonEncrypt`（X19 传输层加密信封）；响应 `entities[]` 含 `item_id`、`jwt` |
| 3 | — | 本地解析 JWT | — | 按 `.` 切分，取第二段做 Base64URL 解码；payload 中取 `contentKey`、`contentUuid`。源码不校验 JWT 签名 |
| 4 | — | 本地解包 `contentKey` | — | Base64 解码 `contentKey` 后，与“固定盐 + user_id + device_id”的 UTF-8 字节从尾到头按 `index % 16` XOR，得到明文 AES 密钥字符串；固定盐来自源码常量，本文不复制具体值 |
| 5 | — | 下载、解压、解密 | — | 下载 `lobby_res_url` 对应文件并解压；对目录内每个文件按 3.1.1 解密，再处理 `*.mczip` 与 `*.mergedmcs` |

#### 3.1.1 模组文件解密概要

- 文件头 64 字节：`[0..4)` 4 字节忽略；`[4..40)` 36 字节为 ASCII UUID，必须等于 JWT payload 的 `contentUuid`；`[40..64)` 24 字节忽略；`[64..)` 为密文。
- 算法：AES-128-CFB，密钥与 IV 均为步骤 4 解包出的密钥；CFB 按块处理时补零，但最终截断回原始密文长度。
- 解压后处理：`*.mczip` 解压到同名目录并删除；`*.mergedmcs` 去掉 `.mergedmcs` 后解压，再删除压缩包。文件遍历与错误处理见 `Function.UnzipModJsonPath`。

### 3.2 其他明确可读的端点

| 类别 | 方法 | 地址 | 请求字段（仅键名） | 记录状态 |
| --- | --- | --- | --- | --- |
| 服务器列表 | GET | `https://x19.update.netease.com/serverlist/release.json` | — | 读取 `CoreServerUrl`、`ApiGatewayUrl` 等，动态决定认证/网关 host |
| 登录 OTP | POST | `{CoreServerUrl}/login-otp` | `sauth_json` | PC 参考客户端使用；当前 GGBond `MKeyPc` 已有同类调用 |
| 登录认证 | POST | `{CoreServerUrl}/authentication-otp` | `sa_data`、`sauth_json`、`version{version,launcher_md5,updater_md5}`、`aid`、`otp_token`、`otp_pwd` | `ProtocolOption.Authentication`；当前 GGBond `MKeyPc` 已实现相近流程，字段略有差异 |
| 用户资料 | POST | `{ApiGatewayUrl}/user-detail/` | body 为空 | 返回 `UserDetailEntity` 字段（`account`、`name`、`avatar_image_url`、`level` 等）；当前启动器使用的是 `/user-detail/query/other` |
| 用户资料（API 中心） | — | `/user-detail-for-apicenter` | — | 源码常量，未找到调用点 |
| 修改昵称 | POST | `{ApiGatewayUrl}/nickname-setting` | `entity_id`、`name` | 未实现 |
| 账号心跳更新 | PATCH | `{ApiGatewayUrl}/authentication/{userId}` | `entity_id` | 未实现 |
| 账号更新 | POST | `{ApiGatewayUrl}/authentication/update` | `entity_id` | `ProtocolOption.Authentication`；未实现 |
| 账号登出 | POST | `{ApiGatewayUrl}/authentication/delete` | `user_id`、`logout_type` | 未实现 |
| 可用模组列表 | POST | `https://x19mclobt.nie.netease.com/item/query/available` | `item_type`、`master_type_id`、`secondary_type_id`、`sort_type`、`order`、`offset`、`length`、`is_has`、`year`、`is_sync`、`price_type`、`available_mc_versions[]` | PC 参考客户端；未实现 |
| 模组关键词搜索 | POST | `https://x19mclobt.nie.netease.com/item/query/search-by-keyword` | `item_type`、`keyword`、`master_type_id`、`secondary_type_id`、`sort_type`、`order`、`offset`、`length`、`is_has`、`year`、`is_sync`、`price_type` | 未实现 |
| 按 ID 查模组 | POST | `https://x19mclobt.nie.netease.com/item/query/search-by-ids` | `entity_ids[]`、`with_price`、`with_title_image`、`channel_id`、`is_has` | 未实现 |
| PE 模组分类搜索 | POST | `https://g79apigatewayobt.minecraft.cn/pe-item/query/search-by-type/` | `channel_id`、`length`、`first_type`、`is_unofficial`、`offset`、`mod_second_type`、`asc_flag`、`sort_type`、`filter_type` | PE 参考客户端；未实现 |
| PE 按 ID 查模组 | POST | `https://g79apigatewayobt.minecraft.cn/pe-item/query/search-by-ids` | `entity_ids[]`、`with_price`、`with_title_image`、`channel_id`、`is_has` | 未实现 |

- 参考客户端的 HTTP 层有 `ProtocolOption.Normal`、`CommonEncrypt`、`Authentication` 三种模式；`CommonEncrypt` 对应 X19 二进制加密封封（选择字节 + IV + 密文），不是本文第 1 节的 `GameApi.post` 明文 JSON 协议。
- `X19Http` 默认 `WebServerUrl` 为 `https://x19mclobt.nie.netease.com`，登录用 `CoreServerUrl` 默认为 `https://x19exprcore.nie.netease.com:8443`；服务器列表会覆盖这两个默认值。模块下载的第 2 步显式指定 `https://x19obtcore.nie.netease.com:8443`。
- 与启动器现有 PC 登录流程的差异：当前 `MKeyPc` 的 `login-otp`/`authentication-otp` 使用 `x19obtcore.nie.netease.com:8443`，`authentication-otp` 的 body 只有 `sa_data`、`sauth_json`、`version`、`aid`、`otp_token`，未发送 `otp_pwd`。

### 3.3 实现状态

- 已实现（当前源码）：PC MKey 登录的 `/login-otp`、`/authentication-otp`、`/user-detail/query/other`；PE MKey 的 `/pe-authentication` 与 `/user-detail/query/other`。
- 仅文档记录、未实现：`search-lobby-by-id-list`、`get-encryption-key-list-for-guests`、JWT 解析、模组解密/解压、`item/query/*` 与 `pe-item/query/search-*` 模组搜索、昵称修改、账号 update/delete。

## 4. ToolDelta 参考与原生事件

### 4.1 ToolDelta 插件事件与协议能力

ToolDelta 源码中的回调表在 `tooldelta/plugin_load/classic_plugin/event_cbs.py`，事件注册在 `plugin_cls.py`，事件类型在 `tooldelta/internal/types/`。

| ToolDelta 事件/接口 | 触发条件 | 回调参数 | GGBond 当前对应 |
| --- | --- | --- | --- |
| `on_preload` / `ListenPreload` | 插件读取后、建立游戏连接前一次 | 无 | `LauncherPluginLifecycle.onLoad`（插件加载），语义接近但不完全相同 |
| `on_active` / `ListenActive` | 与游戏完全连接后一次 | 无 | `on_engine_state` 的 `RUNNING` 或 `start_game`；无同名回调 |
| `on_player_pre_join` / `ListenPlayerPreJoin` | PlayerList 判定玩家预加入 | `Player` | `on_player_list`（`action=add`） |
| `on_player_join` / `ListenPlayerJoin` | 收到玩家加入黄色提示文案 | `Player` | 只能从 `TextParsed` 文本判断；无专用事件 |
| `on_player_leave` / `ListenPlayerLeave` | 收到玩家退出黄色提示文案 | `Player` | `TextParsed` 或 `on_player_list`（`remove`）；无专用事件 |
| `on_chat` / `ListenChat` | 玩家聊天栏发言 | `Chat{player,msg}` | `TextParsed`（聊天类 type 1/7/8，见原生 `Text` 解码） |
| `on_death` / `ListenDeath` | 玩家死亡 | `Death{player,death_type}` | 无专用事件，需 packet 监听或后续扩展 |
| `on_attack` / `ListenAttack` | 玩家击杀玩家 | `Attack{origin_player,target_player,weapon_name}` | 无专用事件，需 packet 监听或后续扩展 |
| `on_sleep` / `ListenSleep` | 玩家睡觉 | `Player` | 无专用事件 |
| `on_weather` / `ListenWeather` | 天气更新；1 下雨、2 雷暴、3 停雨、4 停雷暴 | `event_type:int` | 无专用事件，需 packet 监听或后续扩展 |
| `on_frame_exit` / `ListenFrameExit` | 框架退出/插件重载前 | `FrameExit{signal,reason}` | 可近似用 `on_engine_state` 的 `STOPPING`/`FAILED`/`STOPPED`；插件卸载走 `onUnload` |
| `on_reloaded` | 回调表存在，当前 `plugin_cls` 未见公开 `ListenReloaded` 注册方法 | 无 | 插件被替换时宿主先 `onUnload` 再 `onLoad` |
| `ListenPacket` / `dict_packet_funcs` | 监听字典型数据包；回调返回 `True` 可拦截 | `dict` | `protocol.structured.<packet_id>`（仅部分包解码） |
| `ListenBytesPacket` / `bytes_packet_funcs` | 监听二进制数据包；回调返回 `True` 可拦截 | `BaseBytesPacket` | `protocol.raw.<packet_id>` |
| `ListenInternalBroadcast` / `BroadcastEvent` | 插件间广播 | `InternalBroadcast{evt_name,data}` | `PluginContext.emitEvent` + 事件订阅（无内置广播命名空间） |
| `GetPluginAPI` | 获取其他插件 API | — | 无对应接口；当前宿主不提供跨插件直接调用 |

说明：ToolDelta 的 `on_player_join`/`on_player_leave` 依赖文本颜色/内容判据，稳定性有限；`packet_funcs` 在部分旧示例中是对 `ListenPacket` 监听表的俗称，当前源码实际分为 `dict_packet_funcs` 与 `bytes_packet_funcs`。

### 4.2 GGBond 已支持的协议事件名

以下事件名与载荷来自当前原生源码（`AndroidPluginEvent.h`、`CallbackManger.cpp`、`AndroidNativeController.cpp`、`AndroidStructuredProtocol.cpp`、`LoginAuth.cpp`）与 `native-lib.cpp`。

| 事件名 | 载荷 | 触发/说明 |
| --- | --- | --- |
| `native_smoke` | `{"source":"jni"}` | JNI 冒烟测试 |
| `on_engine_state` | `{"state":..., "state_code":..., "message"?:...}` | 状态：`AUTHENTICATING`(1)、`CONNECTING`(2)、`RUNNING`(3)、`STOPPING`(4)、`FAILED`(5)、`STOPPED`(0) |
| `on_authentication_result` | `{"args":[status, body]}` | 原生认证 HTTP 结果；`status` 为 HTTP 状态或 0（无响应），`body` 为解密后的文本（可能为空） |
| `on_play_status` | `{"args":[status]}` | `PlayStatus` 状态值；非 0/3 时还会断开 |
| `on_resource_packs_info` | `{"args":[0]}` | 收到资源包信息后 |
| `start_game` | `{"args":[0]}` | `StartGame` 处理完成 |
| `on_rpc` | `{"args":[{"encoding":"base64","data":"..."}]}` | `PyRpc` 字节数据；仅在有订阅者时发出 |
| `on_disconnect` | `{"args":["原因"]}` | `Disconnect`，同时请求断开并标记失败 |
| `on_disconnect_event` | `{"args":["原因"]}` | 另一条 `Disconnect` 处理路径，随后调用 `Disconnect()` |
| `TextParsed` | `{"args":[type, sourceName, message, parameters[], xuid, platformChatId, filteredMessage, needsTranslation]}` | `Text` 包；type 1/7/8 时第二参数 `sourceName` 为来源名、第三参数 `message` 为消息正文 |
| `on_player_list` | `{"args":[{action_type,action,action_type_name,entries[],count,verified[]}]}` | `PlayerList`；仅在有订阅者时解析并发事件 |
| `CommandOutputParsed` | `{"args":[[{success,message,parameters[]}...], uuid(base64), outputType, successCount, dataSet]}` | `CommandOutput`；仅在有订阅者时发出 |
| `on_move_player` | `{"args":[x, y, z]}` | `MovePlayer` 且 `EntityRuntimeID` 为本地玩家时 |
| `on_respawn` | `{"args":[state, entityRuntimeId]}` | `Respawn` |
| `native.file_transfer` | `{"transfer_id":..., "state":..., "bytes_queued":..., "total_bytes":..., "message"?:...}` | GFT1 文件发送进度；仅在有订阅者时发出 |
| `protocol.raw.<packet_id>` | `{"packet_id":int,"size":int,"payload":{"encoding":"base64","data":"..."}}` | 任意 RakNet 批内包；仅在有订阅者时构造 |
| `protocol.structured.<packet_id>` | `{"packet_id":int,"packet_name":"...","payload":{"encoding":"base64","data":"..."},"size":int,"parsed":bool,"data":object\uff5cnull,"error":string\uff5cnull}` | 任意包；有解码器时 `parsed=true`，否则 `parsed=false` 且 `error` 说明无解码器 |

### 4.3 `AndroidStructuredProtocol.cpp` 包 ID、名称与字段

`protocol.structured.<id>` 的名称来自 `packetName()`，解码来自 `decode()`；两者支持范围不同：

| ID | `packetName` | 是否有解码器 | `data` 字段概要 |
| --- | --- | --- | --- |
| 1 | `Login` | 否 | —（仅原始 Base64） |
| 2 | `PlayStatus` | 是 | `status` |
| 5 | `Disconnect` | 否 | — |
| 9 | `Unknown`（名称表未列 `IDText`） | 是 | `type`、`data`、`data2`、`system_message`、`needs_translation`、`parameters[]`、`xuid`、`platform_chat_id` |
| 11 | `StartGame` | 否 | — |
| 19 | `MovePlayer` | 是 | `entity_runtime_id`、`position{x,y,z}`、`pitch`、`yaw`、`head_yaw` |
| 46 | `ContainerOpen` | 是 | `window_id`、`window_type`、`position{x,y,z}`、`entity_unique_id` |
| 49 | `InventoryContent` | 是 | `window_id`、`slots[]`、`container_id`、`dynamic_container_id`、`storage_item`；槽位字段 `network_id`、`count`、`metadata`、`stack_id`、`block_runtime_id`、`extra`（Base64） |
| 56 | `BlockActorData` | 是 | `position`、`raw_nbt`（Base64）、`root_name`、`nbt`、`nbt_parsed`；NBT 解析失败时 `error` 非空 |
| 63 | `PlayerList` | 是 | `action`、`verified[]`、`entries[]`（含 `uuid`、`entity_unique_id`、`username`、`xuid`、`platform_chat_id`、`build_platform`、`skin`、`teacher`、`host`、`sub_client`、`player_color` 等） |
| 77 | `CommandRequest` | 否 | — |
| 79 | `CommandOutput` | 是 | `origin`、`origin_uuid`、`request_id`、`player_unique_id`、`output_type`、`success_count`、`messages[]`、`data_set` |
| 144 | `PlayerAuthInput` | 否 | — |
| 174 | `SubChunk` | 否 | — |
| 200 | `PyRpc` | 否 | — |

补充：

- `packetName` 还覆盖 `ContainerOpen`、`InventoryContent`、`BlockActorData`、`CommandRequest`、`PlayerAuthInput`、`SubChunk`、`PyRpc` 等名称，但 `decode()` 没有对应分支，因此这些 ID 的 `parsed=false`，`error="no structured decoder is registered for this packet ID"`。
- `IDText`（9）有解码器但名称表漏列，导致名称为 `Unknown`；消费方应以 `packet_id` 为准。
- 每个包均先发 `protocol.raw.<id>`（若有订阅），再发 `protocol.structured.<id>`（若有订阅）；两者都在 `ConnectInstance` 处理批包时触发。
- 结构化事件中的 `payload` 始终是原始包字节的 Base64；`data` 只包含解码后的字段，不会复制 token 等认证信息（认证不在游戏包内）。

### 4.4 后续可扩展 API 建议（均为规划，当前未实现）

| 方向 | 建议利用的现有/参考接口 | 备注 |
| --- | --- | --- |
| 好友与社交 | 第 2 节好友组的 `/user-apply-friend/`、`/user-reply-friend/`、`/user-search-friend/`、`/friend-ship/*`、`/user-like-moment`、`/user-comment-moment` | 需要在 Java 宿主新增受控 API 与 UI 授权；插件当前不能发 HTTP |
| 租赁服/山头管理 | `/rental-server-control/update`、`/rental-server-player/*`、`/my-rental-server/update`、`/domain-server/*` | 购买/续费/重置等有付费或破坏性风险，必须显式用户确认；现有 `GameApi` 注释也强调不做隐式组件购买 |
| 模组搜索与下载 | 第 3.1 节 WPF 下载链、`/pe-item/query/search-by-keyword/`、`/pe-item-detail-v2` | 需实现 JWT 解析、AES 解密与安全解压（防目录穿越） |
| 世界设置 | `/domain-server/update-server-game-settings`、`/rental-server-world-settings/get`、`/my-rental-server/initialize` | 字段较多，建议先只读查询；`server_properties` 需白名单校验 |
| 联机大厅 | `/query_lobby_room_list`、`/online-lobby-room/query/search-by-name-v2`、`/online-lobby-room/query/get-multi-room-info`、`/single-room-info` | 部分接口在 g79mcltransfer host，需扩展 host 常量 |
| 事件扩展 | 从 `TextParsed` 解析玩家进出；为 `Disconnect`/`StartGame`/`Login`/`CommandRequest`/`PlayerAuthInput`/`SubChunk`/`PyRpc` 补结构化解码；监听对应 packet ID 实现死亡/击杀/睡觉/天气 | `on_player_list`、`TextParsed` 已可用；专用事件尚未实现 |
| 插件 HTTP 桥 | 基于 `GameApi.post` 增加宿主受控调用与白名单/审计 | 当前 `PluginContext` 只有命令、包、事件、文件与状态接口 |

## 5. 字段/鉴权约定与注意点

### 5.1 通用约定

- 所有游戏网关请求使用 UTF-8 JSON body；`GameApi.post` 不处理查询串，也不自动发送 `x_trace_id`。若要实现 `GET`（如 `/server-time`），必须新增传输方法，且 GET 的签名 body 为空串。
- 动态签名覆盖完整 body 文本；修改 JSON 键顺序、空格或数值格式都会导致签名不一致。路径末尾连续 `?` 会被忽略，但路径中的 `?` 查询串与 `/` 尾斜杠不会被忽略。
- 平台和 host 必须匹配：`GameApi.post` 会拒绝 PC 配置访问 g79 host、PE 配置访问 x19 host（`PE_WEB` 仅 PE 可用）。
- 返回体统一先看 HTTP 状态，再看 JSON `code`；`GameApi.post` 只接受字符串 `"0"`。扩展接口抓包中存在数字/字符串混用，接入时注意兼容。
- 房间列表、专区列表等响应依赖 `entities` 数组；缺少 `entities` 时 `LobbyClient` 会抛异常。
- 原生认证与网关签名不是同一套完整流程：网关动态 token 是 17 字符短 token；原生 `/authentication-v2` 对 token 先做 MD5 并输出大写十六进制，且 body 为 X19 信封加密。

### 5.2 错误码/注意点（简短）

- 认证失败：HTTP 401、JSON `code` 为 `401` 或 `10`，或消息含“请先登录/登录失效/令牌过期”等；`GameSession` 会标记失效并最多自动续期重试一次。字段 `message`/`reason`/`msg` 都可能承载错误文案。
- 封禁：PC `authentication-otp` 返回 `code=29` 时带 `details.ban_msg`、`details.ban_to_ts`。
- 购买重试：进房 `code=501` 且调用方提供专区 item id 时，现有实现先买一次再重试一次；不要扩大为自动循环购买。
- 响应端口/ID：`server_port` 等字段在抓包中可能是字符串，`RoomJoiner` 会先 `trim` 再解析；扩展实现需容忍数字/字符串。
- 抓包中 `home-get-user-pet-detail` 带 `server: home` 头；当前 `GameApi.post` 不能附加该头，接入时需扩展。
- 第 2/3 节接口尚未在真机重新抓包验证；字段值、业务码、是否需要新 header 与实际实现可能有差异。文档中不含任何真实 token、账号、uid、设备信息或密钥值，调试日志也不要打印这些内容。

### 5.3 本文来源与核验

- 已实现 API：逐文件阅读 `GameApi.java`、`LobbyClient.java`、`RoomJoiner.java`、`MKeyPc.java`、`MKeyPe.java`、`MKeyClient.java`、`X19Signer.java`、`GameSession.java`、`HttpClient.java`、`AuthManager.java`，以及 `android-launcher/plugin-api`、`NativeEngine.java`、`AndroidStructuredProtocol.cpp`、`AndroidPluginEvent.h`、`CallbackManger.cpp`、`AndroidNativeController.cpp`、`LoginAuth.cpp`、`packets/PacketBase.h`。
- 扩展 API：对 `WY-MC-API-Collection` 的 81 个操作目录、555 个 request 文件做本地脚本抽取，按 `host + method + path` 去重并提取 JSON 顶层键；已去除 `drpf`、`salog`、`diagnostic-log`、文件 review 与设备/网络辅助请求，最终得到 112 个去重网关端点、81 条操作主行。脚本只保留字段名与结构，未复制字段值。
- WPFLauncher：阅读 `WPFLauncher.Pages/ItemDownloadProgress.cs`、`Function.cs`（`GetDecryptionKey`/`UnzipModJsonPath`）、`Mark/x19Crypt.cs`、`WPFLauncher.Network.Http/X19Http.cs`、`X19HttpLogin.cs`、`X19Crypto.cs`、`WPFLauncher.Modules.Login/LoginProtocolWeb.cs`、`ItemList.cs` 及数据模型文件。
- ToolDelta：阅读 `plugin_load/classic_plugin/event_cbs.py`、`plugin_cls.py`、`plugin_load/plugins.py`、`internal/types/event_type.py`、`internal/types/player.py`，并对照当前 Android 原生事件与结构化解码实现。
- 本次整理未联网、未使用 adb、未修改任何代码；扩展 API 与 WPFLauncher 模组流程均为文档记录，不代表当前启动器已支持。
