# 插件市场协议（Market API v1）

本文描述 GGBond Launcher **插件市场客户端**（`com.ggbond.launcher.PluginMarketClient`，Java 8 / minSdk 23）
与静态插件仓库 `qianxingbuyiyu/ggbond-plugin-market` 之间的约定：目录格式、镜像地址重写、测速与回退、
下载校验、缓存、错误处理、版本升级规则以及 App 端接口。

## 1. 概述

- 市场是**纯静态仓库**：没有服务端 API、数据库、登录或鉴权。客户端只做三类网络操作：
  1. `GET index.json`（目录）；
  2. 对 `index.json` 做延迟探测并对 `speedtest.bin` 做吞吐测速；
  3. `GET` 目录中声明的 JAR（及 UI 按需获取图标）。
- 客户端不发送任何 token、Cookie 或账号信息；默认镜像均支持匿名读取，因此仓库应为 public。
- 客户端不自动安装插件：下载结果只是应用私有缓存里的一个 JAR 文件。安装仍由启动器的插件中心导入流程完成。
- 默认仓库：`owner=qianxingbuyiyu`、`repo=ggbond-plugin-market`、`branch=main`。
- 客户端所有网络请求在后台线程执行，回调统一投递到 Android 主线程；同一时间只允许一个市场操作。

## 2. 仓库配置与本地偏好

配置保存在 SharedPreferences 文件 **`ggbond_market`**（`Context.MODE_PRIVATE`）：

| 键 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `owner` | string | `qianxingbuyiyu` | GitHub owner |
| `repo` | string | `ggbond-plugin-market` | GitHub 仓库名 |
| `branch` | string | `main` | 分支/标签；**不能包含斜杠**，匹配 `[A-Za-z0-9._-]{1,100}` |
| `selected_mirror` | string | `auto` | `auto` 或具体镜像 id（见第 4 节） |
| `last_fastest` | string | （无） | 最近一次实测下载速度最高的镜像 id |
| `last_speeds` | string | （无） | 最近一次实测吞吐 JSON：`{"jsdelivr":1350000,...}`，单位字节/秒；未实测或失败不写入 |
| `last_latencies` | string | （无） | 最近一次测速统计 JSON 文本：`{"direct":123,"jsdelivr":-1,...}`；成功为毫秒延迟，失败为 `-1` |

- 构造 `PluginMarketClient` 时读取 `owner`/`repo`/`branch`；无效值回退默认值，不抛异常。
- `setRepository(owner, repo, branch)`：三个值 trim 后校验；`branch` 为空使用 `main`；格式不合法抛
  `IllegalArgumentException`；成功后写入偏好并立即用于后续请求。
- `resetRepository()`：恢复默认并移除三个偏好键。
- `last_latencies` 是可选诊断缓存，客户端不会读取它做决策（决策只用 `last_fastest`）；UI 可以自行读取展示。
- 分支名限制为不含斜杠，是为了让 raw 与 jsDelivr 的 URL 重写没有歧义；需要斜杠分支时请改用不含斜杠
  的分支或标签，并通过 `branch` 覆盖。

## 3. `index.json` schema

UTF-8 编码的 JSON 对象，当前 schema 版本为 **1**：

```json
{
  "schema": 1,
  "updated_at": "2026-12-24T22:38:19+08:00",
  "plugins": [
    {
      "id": "example.hello",
      "name": "示例插件",
      "version": "1.0.0",
      "summary": "发送问候事件的最小示例。",
      "description": "在事件总线上发布 example.hello.ui 事件。",
      "author": "example",
      "tags": ["示例", "事件"],
      "icon": "plugins/example.hello/icon.png",
      "jar": "plugins/example.hello/example.hello-1.0.0.jar",
      "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "size": 12345,
      "api_version": 1,
      "min_app_version": "0.1.0",
      "updated_at": "2026-12-24T22:38:19+08:00"
    }
  ]
}
```

### 3.1 顶层字段

| 字段 | 类型 | 必填 | 客户端默认 | 说明 |
| --- | --- | --- | --- | --- |
| `schema` | integer | 是（缺失按 1） | `1` | 协议版本。客户端只支持 `1`；出现其他整数值时报错“不支持的插件目录版本：N” |
| `updated_at` | string | 建议 | `""` | 目录更新时间，ISO 8601，带时区为佳 |
| `plugins` | array | 建议（缺失按空数组） | `[]` | 插件条目数组；不是数组时按空市场处理，不崩溃 |

### 3.2 插件条目字段

| 字段 | 类型 | 必填 | 缺失/非法时客户端行为 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | string | 是 | 条目被跳过 | 插件 ID，`[A-Za-z0-9._-]{1,96}` |
| `name` | string | 否 | 回退为 `id` | 显示名称 |
| `version` | string | 否 | `""`；下载时为空按 `0` | 版本号，下载时须匹配 `[A-Za-z0-9._+-]{1,64}` |
| `summary` | string | 否 | `""` | 一行简介 |
| `description` | string | 否 | `""` | 详细说明 |
| `author` | string | 否 | `""` | 作者/组织 |
| `tags` | string[] | 否 | 空列表 | 也兼容单个字符串（按 `,` 或 `，` 拆分）；非字符串元素会被转成字符串 |
| `icon` | string | 否 | `""` | 仓库内相对路径；客户端模型字段为 `iconPath`；本客户端不下载图标 |
| `jar` | string | 是（为了下载） | `""` | 仓库内相对路径；模型字段为 `jarPath`；下载前会做路径白名单校验 |
| `sha256` | string | 强烈建议 | 空串表示跳过校验；非空但格式非法则下载被拒绝 | 64 位十六进制；比较时统一转小写 |
| `size` | integer | 否 | `0` | 字节数；负数按 `0`；`>0` 时用于进度并校验实际下载大小 |
| `api_version` | integer | 否 | `1` | 插件 API 版本；当前宿主为 `1` |
| `min_app_version` | string | 否 | `""` | 最低启动器版本；客户端仅保存并暴露，不自动拦截 |
| `updated_at` | string | 否 | `""` | 条目更新时间；模型字段为 `updatedAt` |

### 3.3 解析与容错规则

- 响应体上限 **512 KiB**；超过上限的镜像响应直接判失败并尝试下一个镜像。
- UTF-8 解码后必须是合法 JSON 对象；否则报“插件目录格式无效。”并尝试下一个镜像。
- 非对象类型的 `plugins` 数组元素被跳过；`id` 缺失、为空字符串或不匹配 ID 规则的条目被跳过。
- 字符串字段为 `null` 或缺失时取空串/默认值；非字符串的简单值（数字、布尔）会转成字符串。
- `tags` 为数组时逐项转字符串并 trim；字符串形式按逗号（半角/全角）拆分；空标签被丢弃。
- 模型保留原始 JSON 文本（`MarketPlugin.rawJson`）以及标签列表（`tagList`），便于访问未来新增字段。
- 解析后按 `name` 不区分大小写排序，`name` 相同按 `id` 排序；`Catalog.plugins` 不可修改。
- 客户端绝不因为字段缺失/类型不符而崩溃；只有整个目录无法解析或 schema 不支持时才会整体失败。
- `api_version` 与 `min_app_version` 目前**不在**目录客户端中强制校验；是否显示/安装由启动器 UI/安装流程决定。

### 3.4 路径规则

`icon`、`jar` 均为仓库内相对路径，例如 `plugins/foo/foo-1.0.0.jar`。下载时的路径校验：

- 非空、长度 ≤ 256；
- 只允许 `[A-Za-z0-9._/-]`；
- 不能以 `/` 开头或结尾，不能包含 `//`、反斜杠、空白；
- 按 `/` 拆分后每段不能为空，不能是 `.` 或 `..`（防目录穿越）。

建议仓库内所有 JAR 路径使用 `plugins/<id>/<id>-<version>.jar`，图标使用
`plugins/<id>/icon.png`。客户端只接受仓库内相对路径，不解析完整的 `http(s)://` 地址。

## 4. 镜像

### 4.1 默认镜像与 URL 重写

| id | 显示名 | URL 模板 |
| --- | --- | --- |
| `akams` | akams 镜像（github.akams.cn 节点池 gh.dpik.top） | `https://gh.dpik.top/{direct}` |
| `akams_tbap` | akams 镜像（github.tbap.top） | `https://github.tbap.top/{direct}` |
| `ghproxy_com` | gh-proxy.com 镜像 | `https://gh-proxy.com/{direct}` |
| `direct` | GitHub 直连 | `https://raw.githubusercontent.com/{owner}/{repo}/{branch}/{path}` |
| `jsdelivr` | jsDelivr CDN | `https://cdn.jsdelivr.net/gh/{owner}/{repo}@{branch}/{path}` |
| `ghfast` | ghfast.top 镜像 | `https://ghfast.top/{direct}` |
| `ghproxy_net` | ghproxy.net 镜像 | `https://ghproxy.net/{direct}` |

- `{direct}` 是完整的 raw.githubusercontent.com 直连 URL；`{path}` 是 `index.json` 或 JAR 的仓库相对路径。
- owner/repo/branch/path 各段会做 UTF-8 百分号编码（使用 Android `Uri.encode`，保留字母数字及
  `._-~`）；`path` 先按上文规则校验再逐段编码。
- owner/repo/branch 的当前值在每次构造 URL 时从配置快照读取。
- 当前内置 27 个镜像节点（来自 github.akams.cn 节点池及常用公共镜像、jsDelivr、直连）；镜像 id 与显示名列表由 `PluginMarketClient.availableMirrorIds()` / `displayNameForMirror(id)` 动态提供。

### 4.2 选择与回退顺序

`selected_mirror` 为具体镜像时（固定模式）：

1. 该固定镜像；
2. `last_fastest` 记录的镜像（若不同于固定镜像）；
3. 其余镜像按上表顺序。

`selected_mirror` 为 `auto` 时：

1. `last_fastest` 记录的镜像（如果有）；
2. 7 个默认镜像（`last_fastest` 若已尝试则跳过重复）。

- `selectMirror(id)`：接受 `"auto"` 或上表中的镜像 id；`null` 或未知 id 被忽略，不修改当前选择。
- `mirrorId()`：返回当前选择；偏好中的无效值回退为 `"auto"`（不自动改写偏好）。
- `mirrorLabel()`：固定模式返回镜像显示名；`auto` 且存在 `last_fastest` 时返回
  `自动（优先 <镜像显示名>）`，否则返回 `自动测速`。
- `auto` 只依据最近一次**成功测速**的 `last_fastest`，不会因为某次目录刷新/下载成功而改写它；
  固定镜像失败时会继续兜底其余镜像。

## 5. 镜像测速（`speedTest`）

分两阶段：先对全部镜像并发探测 `index.json`（6 秒）得到延迟和可用性；再从可用镜像里选延迟最快的前 6 个并发下载仓库根目录 `speedtest.bin`（512 KiB，限时 9 秒）计算真实吞吐（字节/秒）。最终优先按 `bytesPerSecond` 降序排列，没有吞吐数据的按延迟升序。`MirrorResult` 增加 `bytesPerSecond` 字段；`speedtest.bin` 缺失时该镜像 `bytesPerSecond=0`。

- 对全部镜像（当前 27 个）**并发**执行 `GET index.json`，使用独立线程池（守护线程）。
- 整体限时 **6 秒**（`invokeAll` 等待上限）；每个探测内部也有 6 秒硬期限与 connect/read 超时。
- 只读取响应前 4096 字节用于判断：HTTP 状态必须为 `200`，且跳过可选 UTF-8 BOM 与空白后第一个字符必须是 `{`。
  不要求完整的目录解析成功。
- 延迟使用单调时钟（`SystemClock.elapsedRealtime()`）从探测开始到结束测量，单位毫秒。
- 超时/被取消/抛错的探测记为 `ok=false`，`latencyMs` 记为测速上限 6000（或已测得耗时）。
- 结果列表顺序：`ok=true` 在前，按 `latencyMs` 升序；相同延迟按 id 字典序；失败项排在成功项之后。
- 结果通过 `MirrorsCallback.onSuccess(results, selectedId)` 返回（结果为不可修改列表）。
- 缓存：
  - 有可用镜像时：`last_fastest` = 最快可用镜像 id；`last_latencies` = 所有镜像的延迟（失败为 `-1`）。
  - 没有可用镜像时：移除 `last_fastest`，`last_latencies` 中全部记 `-1`，并回调
    `onError("所有镜像均无法访问，请检查网络后重试。")`。
- `selectedId` 取值：
  - 固定模式且固定镜像本次 `ok=true`：固定镜像 id；
  - 固定模式但固定镜像不可用：最快可用镜像 id（**不改变**用户固定的配置，后续请求仍会先尝试固定镜像）；
  - `auto`：最快可用镜像 id。
- 测速不会修改 `selected_mirror`；它只更新 `last_fastest`/`last_latencies`。

## 6. 目录刷新（`refreshCatalog`）

1. 按第 4.2 节得到镜像顺序，**并发**对全部 27 个镜像 `GET index.json`，取第一个解析成功的结果。
2. 每个镜像请求：
   - 硬性总限时 **8 秒**（超时后断开连接）；
   - 只接受 HTTP `200`；
   - 响应体最多读取 **512 KiB**，超出判失败；
   - 使用 `Accept-Encoding: identity`、`Cache-Control: no-cache`，跟随重定向。
3. 成功读取后按第 3 节解析；解析失败（JSON 无效、schema 不支持等）同样视为该镜像失败，继续下一个。
4. 第一个成功的镜像即结果：`Catalog.mirrorUsed` 为该镜像 id，`Catalog.mirrorLabel` 为其显示名，
   `Catalog.updatedAt` 为顶层 `updated_at`。
5. 全部镜像失败：读取 APK `assets/market/index.json` 作为离线示例目录并回调 `onSuccess`（`mirrorUsed="bundled"`、`mirrorLabel="本地示例"`）；离线目录也不可用时才回调 `onError("无法获取插件目录，请检查网络或镜像设置。（最后错误）")`。
   错误文案只包含用户可读原因（例如“镜像返回 HTTP 404”“请求超时。”），**不包含完整 URL、token 或日志**。

## 7. 插件下载（`downloadPlugin`）

### 7.1 下载前校验

| 检查 | 规则 | 失败回调示例 |
| --- | --- | --- |
| 插件对象 | 非 `null` | `插件信息无效。` |
| `id` | trim 后匹配 `[A-Za-z0-9._-]{1,96}` | `插件 ID 不合法，已拒绝下载。` |
| `version` | trim；空则按 `0`；须匹配 `[A-Za-z0-9._+-]{1,64}` | `插件版本号不合法，已拒绝下载。` |
| `jarPath` | 见 3.4 路径规则 | `插件文件路径不合法。` / `插件文件路径缺失。` |
| `size` | `> 32 MiB` 直接拒绝；`<=0` 视为未知 | `插件文件超过 32 MiB 限制，无法下载。` |
| `sha256` | 空串跳过校验；非空须为 64 位十六进制（转小写后） | `插件 SHA-256 格式无效，已拒绝下载。` |

### 7.2 缓存路径与命名

```text
<Context.getFilesDir()>/market-cache/<id>-<version>.jar
```

- 缓存目录不存在时自动创建；同一目录下先写入 `<文件名>.part`，完整校验通过后才改名为目标文件。
- `id`/`version` 已通过白名单校验，并额外校验规范化父目录，杜绝目录穿越。
- 下载成功但同名目标已存在时，会替换目标文件（先尝试直接改名；若系统不允许覆盖则删除旧文件后再改名）。
  只有新文件完整校验通过后才会触碰旧文件。
- 下载失败不会留下 `.part`；旧的目标文件在失败时不会被删除（除非改名阶段需要替换且最终仍然失败）。

### 7.3 镜像尝试与超时

- 按第 4.2 节镜像顺序选取前 4 个首选/上次最快镜像**并发**下载；每个镜像最多一次，先完成并通过校验的任务获胜，
  其余任务取消并删除各自的临时文件。
- 每个镜像的 HTTP 设置：连接超时 15 秒、读超时 30 秒、单镜像总时限 10 分钟（每块读取前检查期限），
  跟随重定向，`Accept-Encoding: identity`，`Cache-Control: no-cache`。
- 仅接受 HTTP `200`；`Content-Length` 可读且大于 32 MiB 时提前拒绝。
- 流式写入（32 KiB 缓冲区），边写边更新 SHA-256；任何时刻累计字节数超过 **32 MiB**（33,554,432 字节）
  立即失败。
- 任一镜像失败（HTTP 非 200、网络异常、超限、大小不符、SHA-256 不符、写文件失败）只丢弃该镜像的临时文件，
  其它镜像继续。全部失败回调
  `onError("所有镜像均下载失败：<最后一次失败原因>。")`。
- 不支持断点续传、Range 请求、取消或暂停；再次调用会重新开始。

### 7.4 完整性校验与改名

1. 若目录 `size > 0`：下载结束后的实际字节数必须与 `size` 完全相等，否则失败（不检查 Content-Length 本身）。
2. 若 `sha256` 非空：计算下载内容的 SHA-256 十六进制**小写**字符串，与期望值小写比较；不符则失败。
3. 校验通过后把 `.part` 改名为 `<id>-<version>.jar`；失败则删除 `.part`。
4. 成功回调 `onSuccess(File)`，参数是缓存中的 JAR 绝对路径。
5. `sha256` 与 `size` 建议发布时务必填写；空 `sha256` 只表示客户端无法校验，并不代表完整性有保障。

### 7.5 进度回调

- `size > 0`：`onProgress(0)` 开始；按 `已读字节 * 100 / size` 计算，仅在百分比变化时回调；成功前保证
  收到 `100`（若中途失败则不会收到 100）。
- `size <= 0`（缺失或 0）：该次尝试开始时回调一次 `onProgress(-1)`，表示不确定进度，不提供百分比。
- 多镜像并发时只向外转发已见的最大百分比，进度不会回退；未知大小时只发送一次 `-1`。
- 所有回调都在主线程；`onProgress` 抛出的 `RuntimeException` 会被忽略，不影响下载。
- 回调顺序：进度在主线程队列中先于最终 `onSuccess`/`onError`。

## 8. 线程模型与并发保护

- 所有网络操作在新建的后台守护线程中执行；测速探测和 HTTP 读取使用独立线程池。
- 所有回调（`onSuccess`/`onError`/`onProgress`）通过主线程 `Handler` 投递，不会在后台线程直接调用。
- **同一时间只允许一个操作**（`refreshCatalog`、`speedTest`、`downloadPlugin` 三者互斥）。已有操作进行中时，
  新的调用会在主线程回调 `onError("插件市场正在处理其他请求，请稍后再试。")`，不会发起网络请求。
- 回调参数为 `null` 时直接忽略调用。
- `selectMirror`、`setRepository`、`resetRepository` 是同步本地操作，可在主线程调用；它们不参与互斥标记。
  请求在开始时读取配置/镜像选择快照。
- 完成回调发出前互斥标记已被释放，因此回调内可以立即发起下一次市场操作。

## 9. 错误处理

- 错误消息均为面向用户的中文短句；**不包含完整 URL、token、Authorization 头或服务端响应体**。
- 常见消息：

| 场景 | 消息 |
| --- | --- |
| 已有操作 | `插件市场正在处理其他请求，请稍后再试。` |
| 无可用镜像（测速） | `所有镜像均无法访问，请检查网络后重试。` |
| HTTP 非 200 | `镜像返回 HTTP 404` 等（外层可能再包一层） |
| 超时 | `请求超时。` / `下载超时。` |
| 域名/连接/TLS | `无法解析镜像域名。` / `无法连接镜像服务器。` / `TLS 握手失败。` |
| 目录过大/JSON 无效/schema 不支持 | `返回数据超过大小限制。` / `插件目录格式无效。` / `不支持的插件目录版本：N` |
| 路径/校验失败 | `插件文件路径不合法。` / `SHA-256 校验失败。` / `下载文件大小与目录声明不一致。` |
| 全部镜像失败 | `所有镜像均下载失败：<最后一次原因>。` |

- 网络层异常只暴露异常类型名（如 `网络请求失败（SocketException）。`），不拼接可能含 URL 的异常消息。
- `refreshCatalog`/`speedTest`/`downloadPlugin` 不会同步抛出异常；错误一律走回调。

## 10. 版本升级规则

### 10.1 目录 schema

- **兼容性新增**：给顶层或插件条目增加可选字段、给枚举增加新值等向后兼容变化，保持 `schema: 1`。
  旧客户端会忽略未知字段（并保留原始 JSON 文本），新客户端对新字段提供默认值。
- **破坏性变化**：字段语义改变、必填字段变化、路径/镜像规则不兼容等，必须提升为 `schema: 2`。
  本客户端对 `schema != 1` 直接报错“不支持的插件目录版本：N”，不会尝试猜测解析。
- 不要删除旧客户端依赖的关键字段（`id`、`jar`、`sha256`、`size`）；如需迁移，先发布兼容版本。

### 10.2 插件版本

- 更新插件：提升 `version`，上传新的 JAR 路径（如 `plugins/<id>/<id>-1.1.0.jar`），保留旧 JAR 一段时间，
  更新条目中的 `version`、`jar`、`sha256`、`size`、`updated_at`，最后更新顶层 `updated_at`。
- **同一版本号对应内容不可变**（即使客户端会覆盖缓存，已安装/缓存的其他设备可能仍持有旧文件）。
- 同 ID 的“新版本”是否替换旧版本由插件中心的安装逻辑决定（重新导入相同插件 ID 的 JAR 会替换活动实例）。
- `api_version` 表示插件编译所依据的插件接口版本，当前为 `1`；插件的目标宿主能力通过 `min_app_version` 声明。
  `min_app_version` 使用语义化版本字符串（如 `0.1.0`），由启动器 UI/安装流程按自身版本比较；目录客户端只透传。
- 发布顺序：先上传新 JAR 与图标，再提交 `index.json`（及 `scripts/push-market.sh` 的顺序）。客户端随时可能拉取目录，
  目录不能引用尚未上传的文件。
- 回滚：把 `index.json` 指回旧版本条目即可；不要删除旧 JAR，直到确认没有客户端/安装缓存依赖它。

## 11. App 端接口

包名 `com.ggbond.launcher`，类 `public final class PluginMarketClient`；仅依赖 Android SDK 与自带的
`org.json`，无第三方库，`compileSdk 35`、`minSdk 23`、Java 8 源码兼容。

### 11.1 构造与配置

```java
public PluginMarketClient(Context context)

public String repositoryOwner()
public String repositoryRepo()
public String repositoryBranch()
public void setRepository(String owner, String repo, String branch)
public void resetRepository()

public String mirrorId()       // "auto" 或镜像 id
public String mirrorLabel()    // 中文显示名
public void selectMirror(String id)
```

- `context` 为 `null` 抛 `IllegalArgumentException`；内部使用 `getApplicationContext()`。
- 偏好文件为 `ggbond_market`（见第 2 节）。

### 11.2 数据模型

```java
public static final class MarketPlugin {
    public final String id, name, version, summary, description, author;
    public final String tags;          // 逗号分隔文本
    public final String iconPath;      // 对应目录 "icon"
    public final String jarPath;       // 对应目录 "jar"
    public final String sha256;
    public final long size;
    public final int apiVersion;
    public final String minAppVersion;
    public final String updatedAt;     // 对应目录条目 "updated_at"
    public final List<String> tagList; // 只读标签列表
    public final String rawJson;       // 原始条目 JSON 文本
    // 13 参数公开构造（不含 updatedAt/rawJson）；14 参数公开构造（含 updatedAt）；
    // rawJson 由解析器填充。
}

public static final class Catalog {
    public final List<MarketPlugin> plugins; // 不可修改，按名称排序
    public final String updatedAt;
    public final String mirrorUsed;          // 成功镜像 id
    public final String mirrorLabel;         // 成功镜像显示名
    public Catalog(List<MarketPlugin> plugins, String updatedAt, String mirrorUsed);
    public Catalog(List<MarketPlugin> plugins, String updatedAt, String mirrorUsed,
                   String mirrorLabel);
}

public static final class MirrorResult {
    public final String id, label;
    public final long latencyMs;
    public final boolean ok;
    public MirrorResult(String id, String label, long latencyMs, boolean ok);
}

public interface CatalogCallback {
    void onSuccess(Catalog catalog);
    void onError(String message);
}

public interface MirrorsCallback {
    void onSuccess(List<MirrorResult> results, String selectedId);
    void onError(String message);
}

public interface DownloadCallback {
    void onProgress(int percent); // 0-100；-1 表示不确定进度
    void onSuccess(java.io.File jar);
    void onError(String message);
}
```

`rawJson` 为 `""` 表示通过公开构造函数创建（没有解析来源）；解析得到的条目保留完整原始对象文本。
字符串字段永不为 `null`，`size` 永不为负。

### 11.3 操作

```java
public void refreshCatalog(CatalogCallback callback);
public void speedTest(MirrorsCallback callback);
public void downloadPlugin(MarketPlugin plugin, DownloadCallback callback);
```

行为细节见第 5、6、7 节；线程与互斥见第 8 节。

### 11.4 使用示例

```java
PluginMarketClient market = new PluginMarketClient(context);

// 示例 A：刷新目录（自动/固定镜像的回退由客户端处理），成功后下载第一个插件。
// 注意：市场同一时间只允许一个操作；下面在 onSuccess 回调里发起下载是安全的，
// 因为回调发出时上一个操作已经释放了互斥标记。
market.refreshCatalog(new PluginMarketClient.CatalogCallback() {
    @Override public void onSuccess(PluginMarketClient.Catalog catalog) {
        // 主线程；catalog.plugins 已按名称排序
        // catalog.mirrorLabel 可用于显示“来源：GitHub 直连”
        if (!catalog.plugins.isEmpty()) {
            downloadFirst(market, catalog.plugins.get(0));
        }
    }

    @Override public void onError(String message) {
        // 主线程；message 可直接展示
    }
});

private static void downloadFirst(PluginMarketClient market,
                                  PluginMarketClient.MarketPlugin plugin) {
    market.downloadPlugin(plugin, new PluginMarketClient.DownloadCallback() {
        @Override public void onProgress(int percent) {
            // percent：0-100，或 -1 表示不确定进度
        }

        @Override public void onSuccess(java.io.File jar) {
            // 主线程；jar 为已通过大小/SHA-256 校验的缓存文件
            // 安装仍需走插件中心导入（复制到 files/plugins 并设为只读）
        }

        @Override public void onError(String message) { }
    });
}

// 示例 B：在没有其他市场操作进行时测速并选择镜像
market.speedTest(new PluginMarketClient.MirrorsCallback() {
    @Override public void onSuccess(java.util.List<PluginMarketClient.MirrorResult> results,
                                   String selectedId) {
        // results 已按“可用优先 + 延迟升序”排序；selectedId 为本轮建议镜像
        // 如果用户想固定某个镜像：market.selectMirror(id)；想保持自动：market.selectMirror("auto")
    }

    @Override public void onError(String message) { }
});
```

### 11.5 镜像 id 常量

```java
PluginMarketClient.MIRROR_AUTO          // "auto"
PluginMarketClient.MIRROR_DIRECT        // "direct"
PluginMarketClient.MIRROR_JSDELIVR      // "jsdelivr"
PluginMarketClient.MIRROR_GHFAST        // "ghfast"
PluginMarketClient.MIRROR_GHPROXY_NET   // "ghproxy_net"
PluginMarketClient.PREF_NAME            // "ggbond_market"
PluginMarketClient.DEFAULT_OWNER        // "qianxingbuyiyu"
PluginMarketClient.DEFAULT_REPO         // "ggbond-plugin-market"
PluginMarketClient.DEFAULT_BRANCH       // "main"
```

## 12. 与启动器安装流程的关系

- 市场客户端只负责**下载与校验**；缓存 JAR 位于 `files/market-cache/`，不会被宿主自动扫描加载。
- 插件中心现有的 JAR 导入流程会把 JAR 复制到 `files/plugins`、设为只读并通过 `DexClassLoader` 加载。
  加载前宿主会拒绝可写的 JAR。安装/升级/卸载语义见 [PLUGIN_API.md](PLUGIN_API.md) 第 8 节。
- 安装流程在把市场缓存 JAR 交给导入逻辑前，可再次校验插件 ID 与 `api_version`/`min_app_version`；
  本客户端不代替宿主做这些策略判断。

## 13. 限制汇总

| 项目 | 限制 |
| --- | --- |
| 目录响应 | 512 KiB（524,288 字节），每镜像 12 秒硬期限 |
| 镜像测速 | 27 镜像并发延迟探测 6 秒；最快 6 个并发下载 512 KiB 测吞吐 |
| 插件 JAR | 32 MiB（33,554,432 字节） |
| 下载连接/读/总时限 | 15 秒 / 30 秒 / 每镜像 10 分钟 |
| 并发 | 同一客户端同一时间 1 个市场操作 |
| 仓库/分支字段 | `[A-Za-z0-9._-]{1,100}`，branch 不含斜杠 |
| 插件 ID / 版本 / 路径 | `[A-Za-z0-9._-]{1,96}` / `[A-Za-z0-9._+-]{1,64}` / `[A-Za-z0-9._/-]{1,256}` |
| 缓存目录 | `<filesDir>/market-cache/` |
| 偏好文件 | `ggbond_market` |

## 14. 发布检查清单

- [ ] `index.json` 是合法 JSON，`schema` 为 `1`，顶层 `updated_at` 已更新。
- [ ] 每个插件条目 `id`、`jar` 合法且 JAR 已上传到对应路径；`icon`（如填写）也存在。
- [ ] `size` 与 JAR 实际字节数一致，`sha256` 为 64 位小写十六进制且与实际文件一致。
- [ ] 插件 JAR 为 DEX JAR（根目录 `classes.dex`），服务声明正确且只有一个 provider。
- [ ] `version` 已提升且 JAR 路径未复用旧版本。
- [ ] 先上传 JAR/图标，再更新 `index.json`；没有把任何 token/PAT 写入仓库或提交历史。
- [ ] 通过 `PluginMarketClient` 做一次测速、目录刷新和下载验证（至少覆盖一个镜像；全部失败时应有可读错误）。
