# GGBond Launcher 插件 API

插件使用 Lua 5.2（LuaJ）。只支持源码插件。

## 插件格式

目录：

```text
my.plugin/
├── plugin.json
└── main.lua        # 可附带其他同级 .lua 模块
```

也可以把同一目录的文件打包成 `.zip`（根目录直接放 `plugin.json` 和 `.lua`）。安装后位于应用私有目录 `files/lua-plugins/<id>/`。

### plugin.json

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | `[A-Za-z0-9._-]{1,96}`，与目录/压缩包内 id 一致 |
| `entry` | 是 | 主源码文件名，如 `main.lua` |
| `name` | 否 | 显示名 |
| `version` | 否 | 版本字符串 |
| `author` | 否 | 作者 |
| `summary` | 否 | 一行简介 |
| `description` | 否 | 展开后的说明 |
| `subscriptions` | 否 | 启动时订阅的事件名数组 |
| `actions` | 否 | 操作数组，最多 64 个 |
| `bundled` | 否 | 内置标记，第三方不要填写 |

`actions` 每项：`id`、`title`、`summary`、`quick`、`fields`。字段支持类型 `text`、`number`、`multiline`、`select`、`checkbox`、`file`、`files`、`slider`、`players`；字段属性 `id`、`label`、`hint`、`default`、`defaultValue`、`required`、`options`、`min`、`max`、`step`。值都以字符串传给 Lua。

文件字段返回不透明 token；`ctx.files` 和导入 job 使用该 token，不能传任意路径。

源码插件加载后，`.lua` 文件被修改会自动重载；`plugin.json` 修改需重新安装。

## 钩子

主源码必须返回一个 table，以下函数均可选：

```lua
return {
  on_load = function(ctx) end,
  on_unload = function(ctx) end,
  on_event = function(ctx, name, data) end,
  on_action = function(ctx, action_id, values) end,
  on_job = function(ctx, job_id, event, data) end,
}
```

- `on_load` / `on_unload`：插件启用、停用。
- `on_event`：收到订阅事件；`data` 是 table。
- `on_action`：执行操作，尽快返回；耗时任务用 `ctx.jobs`。
- `on_job`：`event` 为 `progress` 或 `finished`，`data` 含任务状态。

回调抛错或超过约 10 秒会停用当前插件。

## ctx API

### 状态、工具与存储

| 调用 | 说明 |
| --- | --- |
| `ctx.set_status({ text=..., progress=0..100, speed=..., unit=... })` | 更新插件卡片状态 |
| `ctx.log(level, message)` | 写入日志 |
| `ctx.emit(name, table)` | 向订阅该事件的插件广播 |
| `ctx.on(name, fn)` | 动态订阅事件；`fn(ctx, name, data)` |
| `ctx.off(name[, fn])` | 取消动态订阅 |
| `ctx.engine_state()` | 0 未启动、1 认证、2 连接、3 运行、4 停止、5 失败 |
| `ctx.now()` | 当前毫秒时间戳 |
| `ctx.api_call(method, table)` | 调用内置 NetEase API |
| `ctx.send_command(text)` | 发送游戏命令 |
| `ctx.send_packet(id, bytes_or_string)` | 发送原始 Bedrock 包 |
| `ctx.control(op, table)` | 调用原生控制接口 |
| `ctx.storage.get(key, default)` / `ctx.storage.set(key, value)` | 插件持久化；值仅支持字符串/数字/布尔，约 64KB；`nil` 删除 |
| `ctx.require(name)` | 加载同目录 `name.lua`；也可用全局 `require(name)` |
| `ctx.files.read(token[, max_bytes])` | 读取已授权文件字节；默认 8MB，最大 32MB |
| `ctx.files.name(token)` | 文件显示名 |

### 玩家与世界

| 调用 | 说明 |
| --- | --- |
| `ctx.player.state()` | 坐标、朝向、连接状态、实体 ID 等 |
| `ctx.player.press(name)` / `release(name)` / `release_all()` | 移动输入 |
| `ctx.player.walk(forward, strafe)` | 移动向量（-1..1） |
| `ctx.player.look(yaw, pitch)` / `turn(dyaw, dpitch)` / `look_at(x, y, z)` | 视角 |
| `ctx.player.teleport(x, y, z)` / `respawn()` | 传送 / 重生 |
| `ctx.player.attack()` | 攻击当前视角目标 |
| `ctx.player.start_break(x, y, z, face)` / `stop_break(...)` / `abort_break(...)` | 破坏方块 |
| `ctx.world.blocks({ x, y, z, radius, max_blocks })` | 读取子区块方块 |
| `ctx.world.open_container(x, y, z)` / `container(x, y, z)` | 打开 / 读取容器 |
| `ctx.world.block_actor(x, y, z)` | 方块实体与已解析 NBT |
| `ctx.world.runtime_id(x, y, z)` / `players()` | 实体运行时 ID / 玩家列表 |
| `ctx.world.runtime_ids({ filter, limit })` | 按方块名/状态查询运行时 ID |
| `ctx.world.command_block(table)` | 更新命令方块 |
| `ctx.inventory.slots()` / `stack_responses()` | 背包槽位 / 堆叠响应 |
| `ctx.engine.command(text)` / `command_direct(text)` / `chat(text)` | 命令 / 聊天 |
| `ctx.engine.state()` / `send_command` / `send_packet` | 同 `ctx` 对应接口 |

输入名：`forward`、`backward`、`left`、`right`、`forward_left`、`forward_right`、`jump`、`sneak`、`sprint`、`ascend`、`descend`。

### 定时器

| 调用 | 说明 |
| --- | --- |
| `ctx.timers.after(ms, fn)` | 单次定时器 |
| `ctx.timers.every(ms, fn)` | 周期定时器，最小 10ms，不重叠执行 |
| `ctx.timers.cancel(id)` | 取消 |

### 任务

| 调用 | 说明 |
| --- | --- |
| `ctx.jobs.start(kind, options)` | 启动任务，返回数字 id |
| `ctx.jobs.cancel(id)` | 取消任务 |
| `ctx.jobs.status(id)` / `info(id)` | 返回 `{ id, kind, state, data }` |

内置任务：

- `commands.import`：`file`（文件 token）、`rate`（1–1000）、`unlimited=true`、可选字符集/偏移；自动识别 TXT、mcfunction、nbt、mcstructure、schem、schematic。支持断点续传。
- `structure.export`：`x1, y1, z1, x2, y2, z2`，导出 mcstructure。
- `midi.play`：`files`（token，换行分隔）、`mode`（`SEQUENCE`/`RANDOM`/`SINGLE_LOOP`）、`sound`。

任务 `data` 字段：`name`、`state`、`message`、`line`、`sent`、`offset`、`total_bytes`、`percent`、`speed`、`rate`、`token`。状态：`preparing`、`running`、`paused`、`paused_manual`、`completed`、`failed`、`cancelled`。

### ctx.binary

`ctx.binary` 提供 Base64、hex 和 Bedrock 二进制读写：

- `base64_encode` / `base64_decode`、`hex_encode` / `hex_decode`
- 写：`write_byte`、`write_i8`、`write_bool`、`write_varint`、`write_svarint`、`write_string`、`write_u16`、`write_i16`、`write_u32`、`write_i32`、`write_f32`、`write_f64`
- 读：`read_byte`、`read_i8`、`read_bool`、`read_varint`、`read_svarint`、`read_string`、`read_u16`、`read_i16`、`read_u32`、`read_i32`、`read_f32`、`read_f64`、`read_bytes`
- `remaining(data, offset)`

读函数参数为 `(data, offset)`，返回 `value, next_offset`。固定整数为小端；varint/svarint 为 32 位。

### ctx.nbt

| 调用 | 说明 |
| --- | --- |
| `decode(data[, endian[, typed]])` | 解码；默认 big 端序、返回普通 Lua 值和根名称 |
| `decode_typed(data[, endian])` | 返回可再次编码的 typed tag |
| `encode(tag[, endian[, root_name]])` | 编码 typed tag，返回二进制字符串 |
| `to_plain(tag)` | typed tag 转普通 Lua 值 |

构造：`byte`、`short`、`int`、`long`、`float`、`double`、`string`、`byte_array`、`int_array`、`long_array`、`list(element_type, values)`、`compound(table)`。tag 格式为 `{ type = "int", value = 42 }`；compound 的 value 是 `名称 -> tag`；list 的 value 是 tag 数组。

`endian`：`big`、`big_endian`、`little`、`little_endian`、`network_little_endian`，或布尔值（true 为 little）。默认 big。long 用 Lua number 表示，超过 2^53 时可能丢精度。

### 聊天

| 调用 | 说明 |
| --- | --- |
| `ctx.chat.send(text)` | 以玩家身份发送聊天文本 |
| `ctx.chat.on(fn)` | 接收聊天，回调 `fn(ctx, msg)`；自动订阅 `TextParsed` |
| `ctx.chat.off([fn])` | 移除聊天回调；省略参数时移除全部 |

`msg` 字段：`kind`（`chat`/`system`/`command`/`other`）、`type`、`source`、`message`、`parameters`、`xuid`、`platform_chat_id`、`filtered_message`、`needs_translation`。

### HTTP

| 调用 | 说明 |
| --- | --- |
| `ctx.http.request({ method, url, headers, body, timeout_ms })` | 同步 HTTP 请求；返回 `{ status, body, headers }` |
| `ctx.http.get(url[, headers])` / `ctx.http.post(url[, body, headers])` | 便捷方法 |

`body` 可为字符串、二进制或 table（table 按 JSON 发送）；响应 `body` 是二进制字符串。`timeout_ms` 上限 8000，响应上限 2MB。

### JSON、账号与加密

| 调用 | 说明 |
| --- | --- |
| `ctx.json.encode(value)` / `ctx.json.decode(text)` | Lua table 与 JSON 互转 |
| `ctx.account.info()` | 账号摘要：`user_id`、`display_name`、`platform`、`engine_version`、`patch_version`、`server`（不含 token/密码） |
| `ctx.crypto.hash(algo, data)` | md5 / sha1 / sha256 / sha512，返回二进制字符串 |
| `ctx.crypto.hmac_sha256(key, data)` | HMAC-SHA256 |
| `ctx.crypto.random_bytes(n)` / `ctx.crypto.uuid()` | 随机字节 / UUID |
| `ctx.crypto.aes_gcm_encrypt(key, plaintext[, aad])` | AES-GCM；返回 nonce+密文+tag |
| `ctx.crypto.aes_gcm_decrypt(key, blob[, aad])` | AES-GCM 解密 |

### NetEase API

`ctx.api_call(method, table)` 通用调用；`ctx.netease` 提供对应便捷方法：

`raw`、`friends_list`、`friends_multi`、`friends_search`、`friends_recommend`、`friends_requests`、`friends_add`、`friends_reply`、`friends_delete`、`friends_mark`、`rental_my`、`rental_search`、`rental_rank`、`rental_update`、`rental_control`、`rental_world`、`rental_address`、`domain_list`、`domain_address`、`domain_join`、`mods_search`、`mods_detail`、`mods_keywords`、`lobby_rooms`、`lobby_invite`、`profile_bag`。

例如 `ctx.netease.friends_list({})` 等价于 `ctx.api_call("friends.list", {})`。

## 事件

### 静态与动态订阅

`plugin.json` 的 `subscriptions`、钩子表 `subscriptions` 或 `ctx.on` 都可增加订阅；总上限 64。`ctx.off` 可移除动态回调。`"*"` 监听全部事件。

原生事件载荷通常为 `{ args = { ... } }`，部分事件为 `{ state, ... }`。可用事件：

`start_game`、`TextParsed`、`CommandOutputParsed`、`on_player_list`、`on_move_player`、`on_respawn`、`on_play_status`、`on_disconnect`、`on_disconnect_event`、`on_rpc`、`on_engine_state`、`on_resource_packs_info`、`on_authentication_result`、`native.file_transfer`。

### 任意协议包

- `protocol.raw.<packet_id>`：`{ packet_id, size, payload = { encoding="base64", data=... } }`
- `protocol.structured.<packet_id>`：`{ packet_id, packet_name, size, payload, parsed, data, error }`

有结构化解码器的包：PlayStatus、Text、MovePlayer、ContainerOpen、InventoryContent、BlockActorData、PlayerList、CommandOutput。其他包只有原始负载。事件不能拦截或吞掉数据包。

## 限制

- 只能使用 Base/String/Table/Math/Bit32/Coroutine 和 `ctx`；没有 `io`、`os`、`package`、`debug`、`luajava`、`loadfile`、`dofile`。`require` 只加载插件目录内的同级 `.lua` 模块。
- 每个回调约 10 秒预算；超时或抛错停用插件。
- 源码最多 32 个 `.lua` 文件，单个 4MB，合计 8MB；`.zip` 不超过 16MB。
