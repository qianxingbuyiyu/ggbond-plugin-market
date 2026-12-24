# GGBond 插件市场仓库

GGBond Launcher 插件市场的默认静态仓库：`qianxingbuyiyu/ggbond-plugin-market`（分支 `main`）。
仓库只包含静态文件，没有服务端接口、数据库或登录体系：启动器内的
`PluginMarketClient` 读取 `index.json`，再按其中的相对路径下载插件 JAR 到本地缓存。

当前仓库是空市场（`index.json` 中 `plugins` 为空数组），按下面「发布插件」的步骤加入第一个插件。

相关文档：

- [docs/PLUGIN_API.md](docs/PLUGIN_API.md)：插件开发接口（`LauncherPlugin`、UI 表单、事件订阅、DEX JAR 打包与安装约束）
- [docs/MARKET_API.md](docs/MARKET_API.md)：市场协议（目录 schema、镜像测速与回退、下载校验、缓存、错误处理、App 端接口）

## 目录结构

```text
.
├── index.json                       # 市场目录（唯一入口，客户端默认读取此文件）
├── plugins/
│   └── <id>/
│       ├── <id>-<version>.jar       # 插件 DEX JAR（必需，路径写入 index.json 的 jar）
│       └── icon.png                 # 插件图标（可选，路径写入 index.json 的 icon）
├── docs/
│   ├── PLUGIN_API.md
│   └── MARKET_API.md
├── scripts/
│   └── push-market.sh               # 通过 GitHub API 推送本仓库内容
└── README.md
```

约定：

- 所有路径都是**仓库内相对路径**（例如 `plugins/example.hello/example.hello-1.0.0.jar`），不能以 `/` 开头，不能包含 `..`、空白、反斜杠或反引号。
- 客户端只接受 `[A-Za-z0-9._/-]` 组成的路径，长度上限 256；插件 ID 必须匹配 `[A-Za-z0-9._-]{1,96}`，版本号必须匹配 `[A-Za-z0-9._+-]{1,64}`。建议全部使用小写。
- JAR 文件按版本各自独立保存，不覆盖旧版本：`plugins/<id>/<id>-<version>.jar`。
- `index.json` 上限 512 KiB；单个插件 JAR 上限 32 MiB（客户端下载限制）。

## 发布插件

### 1. 准备插件

插件必须是 **Android DEX JAR**：包含编译后的 `classes.dex` 和
`META-INF/services/com.ggbond.launcher.LauncherPlugin` 服务声明，且**每个 JAR 仅声明一个**
`LauncherPlugin` 实现。普通只含 `.class` 的 JVM JAR 无法被 Android `DexClassLoader` 加载。

不要把自己的 `plugin-api` 类打进 JAR：`com.ggbond.launcher.*` 由启动器在父 ClassLoader 中提供。
完整接口和示例见 [docs/PLUGIN_API.md](docs/PLUGIN_API.md)。

`index.json` 中的 `api_version` 目前固定为 `1`，对应 `LauncherPlugin.API_VERSION`。

### 2. 构建 DEX JAR

在 `ggbond-launcher/android-launcher` 工程中可参考 `plugin-template`：

```sh
cd ggbond-launcher/android-launcher
gradle :plugin-template:makePluginJar
# 输出：plugin-template/build/plugin/example-plugin.jar
```

自己的插件工程需保证：

- Java 8 源码/字节码，`d8 --min-api 23` 生成 `classes.dex`；
- `META-INF/services/com.ggbond.launcher.LauncherPlugin` 的内容是实现类的全限定名（每行一个，但建议只有一个）；
- JAR 内 `classes.dex` 在根目录，不要放进子目录；
- 插件 ID 在目录内唯一。

### 3. 放入仓库

```sh
mkdir -p plugins/example.hello
cp path/to/example-plugin.jar plugins/example.hello/example.hello-1.0.0.jar
cp path/to/icon.png plugins/example.hello/icon.png   # 可选
```

图标建议使用小尺寸 PNG（例如 192×192，压缩后尽量小）。没有图标时不要把 `icon` 写成不存在的路径，
留空字符串或省略该字段即可。

### 4. 计算 SHA-256 与文件大小

```sh
python3 - <<'PY'
import hashlib, os
p = 'plugins/example.hello/example.hello-1.0.0.jar'
raw = open(p, 'rb').read()
print('size:', len(raw))
print('sha256:', hashlib.sha256(raw).hexdigest())
PY
```

`sha256` 必须是 64 位小写十六进制字符串，`size` 是十进制字节数。客户端下载后会校验大小与 SHA-256。

### 5. 更新 `index.json`

在 `plugins` 数组中追加条目（示例）：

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
      "description": "在事件总线上发布 example.hello.ui 事件，用于验证安装与事件订阅。",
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

字段说明：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `id` | string | 是 | 插件唯一 ID，`[A-Za-z0-9._-]{1,96}`，与插件 `id()` 返回值一致 |
| `name` | string | 建议 | 显示名称；缺失时客户端回退为 `id` |
| `version` | string | 建议 | 版本号，`[A-Za-z0-9._+-]{1,64}`；建议 `1.0.0` 形式 |
| `summary` | string | 否 | 一行简介 |
| `description` | string | 否 | 详细说明，可含换行 |
| `author` | string | 否 | 作者或组织名 |
| `tags` | string[] | 否 | 标签数组 |
| `icon` | string | 否 | 仓库内相对路径，如 `plugins/example.hello/icon.png` |
| `jar` | string | 是（可下载） | 仓库内相对路径，如 `plugins/example.hello/example.hello-1.0.0.jar` |
| `sha256` | string | 强烈建议 | JAR 的小写 SHA-256；客户端在非空时强制校验 |
| `size` | integer | 建议 | JAR 字节数；>0 时用于显示进度并校验实际大小；缺失/0 表示未知 |
| `api_version` | integer | 建议 | 插件 API 版本，当前为 `1`；缺失按 `1` 处理 |
| `min_app_version` | string | 否 | 插件要求的最低启动器版本，例如 `0.1.0`；客户端仅保存并暴露，不自动拦截（由 UI/安装流程判断） |
| `updated_at` | string | 否 | 该插件条目的更新时间，建议 ISO 8601（带时区） |

更新完 `index.json` 后，把顶层的 `updated_at` 改成当前时间（ISO 8601，例如
`2026-12-24T22:38:19+08:00` 或 `2026-12-24T14:38:19Z`）。

字段缺失或为 `null` 时客户端不会崩溃：字符串字段按空串处理，`size` 按 0 处理，
`api_version` 按 1 处理，`tags` 缺失按空数组处理；`id` 缺失或不符合规则、或不是对象的条目会被跳过。
`plugins` 缺失或不是数组时按空市场处理。客户端会按 `name` 排序后返回。

### 6. 提交并推送

- 使用 Git 时：`git add . && git commit -m "publish: <id> <version>" && git push`。
- 使用 GitHub API 时：

  ```sh
  export GITHUB_TOKEN=...          # 只放在环境变量里，不要写进文件或命令历史
  bash scripts/push-market.sh      # 可选：DRY_RUN=1 bash scripts/push-market.sh 预览
  ```

  `GITHUB_TOKEN` 需要能读写 `qianxingbuyiyu/ggbond-plugin-market` 的 Contents 权限。
  脚本不会创建仓库：若仓库不存在，请先在 GitHub 创建 public 仓库
  `qianxingbuyiyu/ggbond-plugin-market`，再运行脚本（或用 `MARKET_OWNER` / `MARKET_REPO` / `MARKET_BRANCH`
  指向已有仓库/分支）。脚本会先校验 `index.json` 与本地 JAR 的 SHA-256/大小，再通过 GitHub Contents API
  逐个文件创建/更新，且**最后推送 `index.json`**，避免客户端在 JAR 尚未上传完成时读到新目录。

### 7. 安装验证

市场客户端只负责把 JAR 下载到应用私有目录 `files/market-cache/<id>-<version>.jar` 并校验完整性，
不会自动加载它。安装仍通过启动器的插件中心导入 DEX JAR：启动器会将 JAR 复制到
`files/plugins`，设为**只读**后再用 `DexClassLoader` 加载。重新导入相同插件 ID 的 JAR 会替换当前实例。
启动器启动时会按文件名顺序加载 `files/plugins` 下的所有 JAR。

## 镜像与下载机制

客户端默认仓库配置为 owner=`qianxingbuyiyu`、repo=`ggbond-plugin-market`、branch=`main`，
可在 SharedPreferences `ggbond_market` 中用 `owner`/`repo`/`branch` 覆盖。

默认镜像：

| id | 显示名 | 地址模板 |
| --- | --- | --- |
| `akams` | akams 镜像（github.akams.cn 节点池 gh.dpik.top） | `https://gh.dpik.top/{direct}` |
| `akams_tbap` | akams 镜像（github.tbap.top） | `https://github.tbap.top/{direct}` |
| `ghproxy_com` | gh-proxy.com 镜像 | `https://gh-proxy.com/{direct}` |
| `direct` | GitHub 直连 | `https://raw.githubusercontent.com/{owner}/{repo}/{branch}/{path}` |
| `jsdelivr` | jsDelivr CDN | `https://cdn.jsdelivr.net/gh/{owner}/{repo}@{branch}/{path}` |
| `ghfast` | ghfast.top 镜像 | `https://ghfast.top/{direct}` |
| `ghproxy_net` | ghproxy.net 镜像 | `https://ghproxy.net/{direct}` |

`{direct}` 表示完整的 raw 直连地址。`path` 是 `index.json` 或 JAR 的仓库内相对路径。

- **测速**：先并发对 27 个镜像 GET `index.json` 测延迟（6 秒），再让延迟最快的 6 个镜像并发下载 `speedtest.bin`（512 KiB）测真实吞吐，按下载速度排序并缓存 `last_speeds`；**连接快不等于下载快**，以实测速度为准。
- 仓库根目录必须包含 `speedtest.bin`（512 KiB 即可，内容任意），用于吞吐测速；缺失时该镜像只保留延迟数据。
- **拉取目录**：所有镜像并发请求 `index.json`，先成功者胜出；全部失败时回退到 APK 内置的离线示例目录。每个镜像请求上限 8 秒、响应上限 512 KiB。
- **下载插件**：按上次实测速度排序，并发尝试前 4 个首选镜像（避免同时拉取几十份），谁先完成并通过大小与 SHA-256 校验就用谁；其余任务取消并清理临时文件；单个 JAR 上限 32 MiB。
- 镜像选择、测速细节、错误文案和缓存键的完整说明见 [docs/MARKET_API.md](docs/MARKET_API.md)。

## 说明

- 面向 Android 启动器外部插件（DEX JAR，`api_version` 1）。
- 先上传 JAR 与图标，最后更新 `index.json`。
- 社区投稿仓库：`qianxingbuyiyu/ggbond-plugin-community`（启动器内「仓库」→「社区仓库」）。
- 请勿把 GitHub Token 写入仓库或脚本；`scripts/push-market.sh` 只读取环境变量 `GITHUB_TOKEN`。

## 纯源码 Java 插件与 MCP

仓库自带 `plugin-api/` 接口源码、`sources/` 示例源码和构建脚本，写 Java 源码即可生成 DEX 插件，无需手动打包 ServiceLoader。

```bash
# 需要 ANDROID_HOME / ANDROID_SDK_ROOT（含 platforms/android-*/android.jar 与 build-tools/*/d8）
bash scripts/build-plugin.sh sources/ggbond.midi_music plugins/ggbond.midi_music/ggbond.midi_music-1.0.0.jar
```

脚本会自动编译 `plugin-api`、用 `javac` + `d8` 生成 `classes.dex`，写入 `META-INF/services/com.ggbond.launcher.LauncherPlugin`，并校验只包含一个实现。

### MCP 工具（AI 辅助开发）

`scripts/ggbond-plugin-mcp.py` 是一个标准输入输出的 MCP 服务器（JSON-RPC 2.0，仅用 Python 标准库），提供：

- `scaffold_plugin`：在 `sources/<id>/` 生成单文件 Java 插件模板
- `build_plugin`：把源码目录/文件编译为只读插件 JAR
- `validate_plugin`：检查 DEX、ServiceLoader、是否误打包 API 类
- `list_sources` / `read_plugin_api`：查看已有源码与插件 API 文档

MCP 客户端配置示例：

```json
{
  "mcpServers": {
    "ggbond-plugin-dev": {
      "command": "python3",
      "args": ["/path/to/plugin-market-repo/scripts/ggbond-plugin-mcp.py"],
      "env": {"GGBOND_MARKET_ROOT": "/path/to/plugin-market-repo", "ANDROID_SDK_ROOT": "/path/to/android-sdk"}
    }
  }
}
```

`sources/` 目录下的三个插件（批量命令/建筑、音乐播放、房间管理）就是纯 Java 源码示例。
