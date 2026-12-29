# 插件市场协议

启动器插件商店读取仓库根目录的 `index.json`，按条目的 `source` 路径下载源码 `.zip`，交给 `LuaPluginManager.installSourceZipFile()` 安装。

## index.json

```json
{
  "schema": 1,
  "updated_at": "2026-12-28T00:36:00+08:00",
  "plugins": [
    {
      "id": "ggbond.batch_commands",
      "name": "导入导出",
      "version": "1.1.0",
      "author": "GGBond",
      "summary": ".txt、.mcfunction、.nbt、.mcstructure、.schem、.schematic",
      "description": "",
      "source": "plugins/ggbond.batch_commands/ggbond.batch_commands-1.1.0.zip"
    }
  ]
}
```

- `id`：`[A-Za-z0-9._-]{1,96}`。
- `version`：更新插件时递增。
- `source`：仓库内 `.zip` 相对路径。
- `summary` / `description`：可选；`description` 为空时不显示。
- `sha256` / `size` 可附带；客户端当前只使用 `source` 路径。

## 源码包

`.zip` 根目录包含：

- `plugin.json`
- `entry` 指定的 Lua 主源码
- 可选的同级 `.lua` 模块

不允许目录、路径穿越、其他扩展名。源码最多 32 个 `.lua`，单个 4MB，合计 8MB；压缩包不超过 16MB。

## 更新

先上传新的 `.zip`，最后更新 `index.json`。`launcher-update.json` 独立：

```json
{
  "versionCode": 92,
  "versionName": "1.1.2",
  "downloadUrl": "https://github.com/qianxingbuyiyu/ggbond-plugin-market/releases/download/launcher-v1.1.2/ggbond-launcher-1.1.2-release.apk"
}
```
