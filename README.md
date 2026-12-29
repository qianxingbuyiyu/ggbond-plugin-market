# GGBond Launcher 插件仓库

插件使用 Lua 5.2，只支持源码：

- 源码压缩包：`plugins/<id>/<id>-<version>.zip`，解压后为 `plugin.json` + `main.lua`（可附带同级 `.lua` 模块）。
- 插件商店只读取 `index.json` 中列出的三个源码包。

接口见 [docs/PLUGIN_API.md](docs/PLUGIN_API.md)，市场格式见
[docs/MARKET_API.md](docs/MARKET_API.md)。

## 目录

```text
index.json                          插件商店目录
launcher-update.json                启动器版本清单
plugins/<id>/<id>-<version>.zip     可安装的源码包
docs/PLUGIN_API.md                  插件 API
docs/MARKET_API.md                  市场协议
```
