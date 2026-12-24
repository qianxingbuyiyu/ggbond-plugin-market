# GGBond Launcher 插件开发接口（Plugin API v1）

本文对应 `com.ggbond.launcher` 包中的公开插件接口，适用于 GGBond Launcher Android
（`minSdk 23`、Java 8、`LauncherPlugin.API_VERSION == 1`）。插件是**纯 Java** 代码，
运行在启动器进程内，由宿主通过 Android `DexClassLoader` 加载；宿主原生引擎负责网络、
协议解析与文件传输，插件通过 `PluginContext` 提交动作。Android 端不支持第三方 C++ 插件。

> 接口以 `plugin-api` 模块源码为准。本文描述的是当前实现的行为（包括线程、限制与失败处理）。

## 1. 加载模型与约束

- 插件的分发形态是 **Android DEX JAR**：根目录必须有 `classes.dex`，并且包含服务声明
  `META-INF/services/com.ggbond.launcher.LauncherPlugin`。
- 宿主用 `ServiceLoader.load(LauncherPlugin.class, dexClassLoader)` 发现实现类。**一个 JAR 必须且只能
  提供一个 `LauncherPlugin` 实现**：一个都没有、多于一个、或同一 JAR 内出现重复插件 ID，都会导致整个 JAR 加载失败。
- `com.ggbond.launcher.*` 公共 API 由启动器的父 ClassLoader 提供。**不要把这些类打进插件 JAR**；
  编译时以 `compileOnly` / 编译类路径引用，运行时从宿主加载。可以使用的类包括 Android 框架 API（API 23+）
  以及宿主自带的 `org.json` 等。
- 插件 ID 必须匹配 `[A-Za-z0-9._-]{1,96}`，并在插件生命周期内保持稳定。不同 JAR 使用相同 ID 时，
  后加载的实例会替换先加载的实例。
- 通过插件中心导入时，JAR 会被复制到应用私有目录 `files/plugins` 并设为**只读**；宿主加载前会检查
  `jarFile.canWrite()`，可写 JAR 会被拒绝。应用启动时会按文件名顺序加载 `files/plugins` 下所有
  `.jar` 文件（不区分大小写后缀）。
- 插件与启动器共享进程和权限，**没有沙箱**。只安装可信来源的插件。
- 所有事件回调、`performUiAction`、`onLoad`/`onUnload` 都在同一个**串行后台执行器**上运行
  （线程名 `launcher-plugin-events`）。一个插件阻塞会拖慢所有插件的事件处理，请保持回调短小。
- `uiDescriptor()` 和 `uiStatus()` 可能在 UI 线程被调用（见第 4 节），必须快速、线程安全、不做阻塞 I/O。

## 2. 最小示例

```java
package com.example.plugin;

import com.ggbond.launcher.LauncherPlugin;
import com.ggbond.launcher.LauncherPluginLifecycle;
import com.ggbond.launcher.LauncherPluginUi;
import com.ggbond.launcher.NativeEvent;
import com.ggbond.launcher.PluginContext;
import com.ggbond.launcher.PluginUiAction;
import com.ggbond.launcher.PluginUiDescriptor;
import com.ggbond.launcher.PluginUiField;

import java.util.Collections;
import java.util.Map;

public final class ExamplePlugin
        implements LauncherPlugin, LauncherPluginLifecycle, LauncherPluginUi {

    @Override
    public String id() {
        return "example.hello";
    }

    @Override
    public String[] subscriptions() {
        return new String[] { "native_smoke", "example.hello.ui" };
    }

    @Override
    public void onLoad(PluginContext context) {
        // 可选：初始化插件自己的状态，不能依赖凭空出现的 UI 调用。
    }

    @Override
    public void onUnload(PluginContext context) {
        // 可选：释放资源。卸载后不会再收到新事件。
    }

    @Override
    public void onEvent(NativeEvent event, PluginContext context) {
        if ("native_smoke".equals(event.name())) {
            context.emitEvent("example.hello.received", "{\"ok\":true}");
        }
    }

    @Override
    public PluginUiDescriptor uiDescriptor() {
        return new PluginUiDescriptor("示例插件", "演示插件面板。",
                Collections.singletonList(new PluginUiAction("send", "发送问候", "",
                        Collections.singletonList(new PluginUiField("message", "消息",
                                "输入消息", "text", "Hello from plugin", true, null)))));
    }

    @Override
    public String performUiAction(String actionId, Map<String, String> values,
                                  PluginContext context) {
        if (!"send".equals(actionId)) return "未知操作。";
        String message = values.get("message");
        if (message == null) message = "";
        org.json.JSONObject payload = new org.json.JSONObject();
        try {
            payload.put("message", message);
        } catch (org.json.JSONException error) {
            return "消息格式无效。";
        }
        return context.emitEvent("example.hello.ui", payload.toString())
                ? "已提交。" : "提交失败。";
    }

    @Override
    public String uiStatus() {
        return "示例插件已加载";
    }
}
```

服务声明文件 `META-INF/services/com.ggbond.launcher.LauncherPlugin`：

```text
com.example.plugin.ExamplePlugin
```

## 3. 接口参考

### 3.1 `LauncherPlugin`

```java
public interface LauncherPlugin {
    int API_VERSION = 1;
    String id();
    String[] subscriptions();
    void onEvent(NativeEvent event, PluginContext context);
}
```

| 成员 | 说明 |
| --- | --- |
| `API_VERSION` | 宿主插件接口版本，当前为 `1`。 |
| `id()` | 稳定 ID，规则 `[A-Za-z0-9._-]{1,96}`。加载时校验，不合法会导致注册失败。 |
| `subscriptions()` | 需要接收的事件名数组，大小写敏感、精确匹配；`"*"` 表示全部事件。数组可为 `null`/空（不接收事件），但**任何元素为 `null` 或空白字符串都会导致注册失败**。重复项会被去重。 |
| `onEvent(...)` | 在串行执行器上收到订阅的事件。异常会被宿主捕获并记录日志，不会导致宿主崩溃，但该次事件处理终止。 |

订阅会同步给原生引擎作为缓存，没有订阅者的原始/结构化数据包不会在原生侧解码。只在确实需要时
订阅 `"*"` 或高频数据包事件。

### 3.2 `LauncherPluginLifecycle`（可选）

```java
public interface LauncherPluginLifecycle {
    void onLoad(PluginContext context);
    void onUnload(PluginContext context);
}
```

- `onLoad` 在插件被激活前、于串行执行器上调用。若抛出 `RuntimeException`，该 JAR 加载失败，
  本次已经初始化成功的其他实例会回滚卸载。
- `onUnload` 在插件被替换、卸载或加载回滚时调用（替换或卸载时还会在回调结束后删除旧 JAR 源文件）。
  异常会被捕获记录，不影响宿主。`onUnload` 之后不会再收到新事件。
- **停用开关不会调用 `onUnload`**：停用只停止向该插件分发事件、拒绝其 UI 操作并显示“已停用”；
  重新启用后不需要重新加载，`onLoad` 也不会再次调用。
- 两个回调都不能假设插件已经出现在插件列表中（`onLoad` 时尚未注册进列表）。

### 3.3 `LauncherPluginUi`（可选）

```java
public interface LauncherPluginUi {
    PluginUiDescriptor uiDescriptor();
    String performUiAction(String actionId, Map<String, String> values, PluginContext context);
    String uiStatus();
}
```

- 实现该接口后，插件在插件中心拥有由宿主渲染的表单面板；不实现则显示为“事件插件 · 暂无操作面板”。
- `uiDescriptor()` 在插件中心刷新时**从 UI 线程调用**，也可能在任何读取插件信息的线程调用。
  必须快速、无阻塞、线程安全，最好返回不可变/缓存的描述对象。返回 `null` 会被当作空描述。
  抛出 `RuntimeException` 时插件仍保持加载，但面板显示“插件面板加载失败”。
- `performUiAction(...)` 在串行执行器上调用，`values` 是当前表单字段的不可变快照。
  返回的字符串会展示给用户；返回 `null` 时宿主显示“操作已提交。”。长时间工作应转入插件自己的线程，
  不要阻塞串行执行器。
- `uiStatus()` 返回插件卡片上的短状态文本，返回空串表示不显示额外状态。插件中心在可见时大约每
  1.5 秒刷新一次状态，且该调用可能发生在 **UI 线程**（首次渲染）或面板后台线程（轮询），所以必须
  立即返回，锁内不做 I/O。插件被停用或未实现 UI 接口时宿主不会调用它（分别显示“已停用”或事件插件状态）。

### 3.4 `NativeEvent`

不可变事件信封：

```java
public final class NativeEvent {
    public NativeEvent(String name, String payloadJson); // createdAtMillis = 当前时间
    public String name();
    public String payloadJson();
    public long createdAtMillis();
}
```

- `name()` 为事件名（`null` 归一化为 `""`）；`payloadJson()` 为载荷 JSON 文本（`null` 归一化为 `"{}"`），
  原样保留，不预先解析。
- 宿主通过公共构造函数创建事件；三参数构造函数（带时间戳）仅在包内使用。
- 事件载荷对象**不是线程安全的**；需要跨线程保存时请复制字符串或自行解析。

### 3.5 `PluginContext`

```java
public final class PluginContext {
    public File filesDirectory();
    public boolean sendCommand(String command);
    public boolean sendPacket(int packetId, byte[] payload);
    public boolean emitEvent(String name, String payloadJson);
    public int engineState();
    public long sendFileDescriptor(int fileDescriptor, long fileSize, int packetId);
    public boolean cancelFileTransfer(long transferId);
}
```

`PluginContext` 只能由宿主创建并传给回调；插件不要保存后跨进程/序列化使用。各方法：

| 方法 | 行为与注意 |
| --- | --- |
| `filesDirectory()` | 启动器应用私有 `Context.getFilesDir()`。**不是**插件专属目录：其中有 `plugins/`、`user-files/` 等宿主数据。请只在自己的子目录（例如 `plugin-data/<id>/`）读写，不要修改 `plugins/`、`user-files/plugin-imports/` 或登录数据。 |
| `sendCommand(String command)` | 通过当前原生连接排队发送一条命令。`null` 返回 `false`；返回值只表示是否提交到原生发送路径，不保证服务器执行或命令有权限。 |
| `sendPacket(int packetId, byte[] payload)` | 发送一个 Bedrock 包体，原生代码负责添加包 ID 的 varint 前缀。`payload` 为 `null` 返回 `false`。需自行保证包 ID/编码正确。 |
| `emitEvent(String name, String payloadJson)` | 把一个 JSON 事件发布给其他 Java 插件。`name`、`payloadJson` 均非 `null` 才尝试提交；`payloadJson` 应为 **JSON 对象文本**。这是异步投递（会回到 Java 插件事件队列），返回 `true` 只代表事件桥接接受调用，不代表已送达；发布者自身如果也订阅了同名事件，同样会收到。 |
| `engineState()` | 当前原生引擎状态：`0` STOPPED、`1` AUTHENTICATING、`2` CONNECTING、`3` RUNNING、`4` STOPPING、`5` FAILED。不要轮询该值替代事件订阅。 |
| `sendFileDescriptor(int fd, long fileSize, int packetId)` | 启动一次原生有界内存文件传输。**fd 的所有权在调用时即转交**（即使请求被拒绝也会被关闭）。`fd` 必须指向大小与 `fileSize` 完全一致的普通文件（原生会自行 `lseek` 到 0 再读取）；`fileSize` 上限 1 GiB，`packetId` 必须不超过 `0x1fffffff`；引擎状态必须为 CONNECTING 或 RUNNING；同一时间只允许一个传输。成功返回正整数 `transferId`，被拒绝返回 `0`。详见第 6 节。 |
| `cancelFileTransfer(long transferId)` | 取消已存在的传输；`transferId <= 0` 直接返回 `false`。取消是请求，结果以 `native.file_transfer` 事件为准。 |

### 3.6 `PluginHostApi`

`PluginHostApi` 是宿主实现的窄接口（`filesDirectory`、`sendCommand`、`sendPacket`、`emitEvent`、
`engineState`、`sendFileDescriptor`、`cancelFileTransfer`），启动器用原生适配器实现它并包装成
`PluginContext`。**插件不实现也不应依赖该接口**，只使用传给回调的 `PluginContext` 即可。

## 4. UI 面板与表单

`LauncherPluginUi.uiDescriptor()` 返回的数据结构：

```java
public final class PluginUiDescriptor {
    public final String title;
    public final String summary;
    public final List<PluginUiAction> actions;
    public PluginUiDescriptor(String title, String summary, List<PluginUiAction> actions);
}

public final class PluginUiAction {
    public final String id;
    public final String title;
    public final String summary;
    public final List<PluginUiField> fields;
    public PluginUiAction(String id, String title, String summary, List<PluginUiField> fields);
}

public final class PluginUiField {
    public final String id;
    public final String label;
    public final String hint;
    public final String type;
    public final String defaultValue;
    public final boolean required;
    public final List<String> options;
    public PluginUiField(String id, String label, String hint, String type,
                         String defaultValue, boolean required, List<String> options);
}

public final class PluginUiInfo {
    public final String id;
    public final String title;
    public final String summary;
    public final PluginUiDescriptor ui; // 可能为 null
    public final boolean uninstallable;
    public PluginUiInfo(String id, String title, String summary, PluginUiDescriptor ui,
                        boolean uninstallable);
}
```

构造行为：

- `PluginUiDescriptor` / `PluginUiAction` / `PluginUiField` 会去除 `title`、`summary`、`id`、`label`、
  `hint` 两端空白，并把列表复制为不可修改列表；传入 `null` 列表按空列表处理。
- `PluginUiField.type` 为空时归一化为 `"text"`；`defaultValue` 为 `null` 时归一化为 `""`
  （`defaultValue` 不做 trim）。
- `PluginUiField.options` 只对 `select` 类型有意义。
- `PluginUiInfo` 由插件中心读取快照时生成：`title` 为空时回退为 `id`；外置 JAR 插件
  `uninstallable=true`，内置（内存注册）插件为 `false`。插件通常不需要自己构造它。

### 4.1 字段类型

| `type` | 宿主控件 | `performUiAction` 收到的值 |
| --- | --- | --- |
| `text` | 单行输入框 | 原始文本（建议插件 trim） |
| `multiline` | 多行输入框（至少 2 行高度） | 原始文本，保留换行 |
| `number` | 数字键盘输入框 | 文本；**宿主不校验数值格式**，空值/非法值需插件处理 |
| `checkbox` | 复选框，标签使用 `hint` | `"true"` 或 `"false"`（`defaultValue` 忽略大小写等于 `true` 时预勾选） |
| `select` | 下拉选择（`options`） | 选中项文本；`defaultValue` 匹配到某个选项时预选；没有选项时不创建控件，该字段不会出现在 `values` 中 |
| `file` | 只读输入框 + 「选择」按钮（单文件） | 相对路径 `plugin-imports/<文件名>` |
| `files` | 只读输入框 + 「选择」按钮（多选） | 多个相对路径，以 `\n` 连接 |

补充规则：

- **必填校验**：宿主在提交前按字段检查。值 trim 后为空即拦截；`checkbox` 类型 `required=true`
  时只有值 `"true"` 才通过。拦截时插件不会被调用，UI 提示填写某字段。
- **文件字段**：用户选中的文件会被导入（复制）到应用私有目录 `files/user-files/plugin-imports/<生成名>`，
  字段值只包含相对于 `files/user-files` 的路径，例如 `plugin-imports/1712345678901-config.txt`。
  插件解析时请按下列方式安全拼接并校验路径不越界：

  ```java
  File root = new File(context.filesDirectory(), "user-files").getCanonicalFile();
  File file = new File(root, relativePath).getCanonicalFile();
  if (!file.getPath().startsWith(root.getPath() + File.separator)) {
      return "文件路径无效。";
  }
  ```

  `files` 字段按换行拆分后再逐个处理；单次导入失败的文件会被跳过，全部失败时字段保持原值。
- **表单草稿**：插件中心会在内存/实例状态中保存当前表单值（包括文件字段的相对路径），页面重建后可恢复；
  但插件不能依赖这个机制作为持久化，长期配置请保存到自己的 `filesDirectory()` 子目录。
- **数值**：`number` 输入框只提供数字键盘，插件仍需处理空串、溢出和前导零等输入。
- 同一 `PluginUiAction` 内的字段 `id` 必须唯一；`PluginUiAction` 的 `id` 在插件内必须唯一，
  `performUiAction` 按它分发。`values` 的键是字段 `id`，缺失字段不会自动补 `defaultValue`。
- `performUiAction` 的 `values` 是调用时的不可变副本，不要保存引用；需要修改请复制到自己的 Map。
- 宿主在插件被停用时不会执行操作，并提示“插件已停用，请先在插件列表中启用。”

## 5. 事件

### 5.1 订阅规则

- `subscriptions()` 返回的事件名精确匹配（区分大小写），例如 `"protocol.structured.2"`。
- 返回 `"*"` 可接收所有事件（包括原始数据包、玩家列表等大事件），仅在确实需要时使用。
- 返回 `null` 或空数组表示不接收事件；数组里出现 `null`/空白元素会导致插件注册失败。
- 事件由原生引擎或 Java 插件（`emitEvent`）发布，经 `NativeEngine.dispatchNativeEvent` 进入宿主队列，
  再在串行执行器上分发给订阅者。所有插件共用一个事件执行器，**单个插件的慢回调会阻塞其他插件**。
- 待处理事件总数超过 **1024** 时，新事件会被丢弃并记录计数日志；插件不会收到“丢弃”通知。
- `onEvent` 抛出 `RuntimeException` 会被记录并吞掉，不会导致宿主崩溃。

### 5.2 载荷格式

原生 `EmitArgs` 类事件的 `payloadJson()` 形如 `{"args":[...]}`。常见事件（名称与字段来自当前原生实现）：

| 事件名 | 载荷 |
| --- | --- |
| `native_smoke` | 诊断用：`{"source":"jni"}` |
| `on_engine_state` | `{"state":"RUNNING","state_code":3}`，可选 `"message"`；状态字符串为 `AUTHENTICATING`/`CONNECTING`/`RUNNING`/`STOPPING`/`FAILED`/`STOPPED` |
| `on_play_status` | `{"args":[status]}`，`status` 为整数 |
| `on_resource_packs_info` | `{"args":[0]}` |
| `start_game` | `{"args":[0]}` |
| `on_rpc` | `{"args":[{"encoding":"base64","data":"..."}]}`，`data` 为 PyRpc 原始字节的 Base64 |
| `on_disconnect` | `{"args":["原因文本"]}`（同时引擎进入 FAILED） |
| `on_disconnect_event` | `{"args":["原因文本"]}` |
| `TextParsed` | `{"args":[type, sourceName, message, parameters[], xuid, platformChatId, filteredMessage, needsTranslation]}` |
| `on_player_list` | `{"args":[{"action_type":int,"action":"add|remove","action_type_name":"add|remove","entries":[...],"count":int,"verified":[bool...]}]}`；每个 entry 含 `uuid`、`entity_unique_id`、`username`、`xuid`、`platform_chat_id`、`build_platform`、`skin`（含 Base64 皮肤/披风图片等大字段）、`teacher`、`host`、`sub_client`、`player_color` |
| `CommandOutputParsed` | `{"args":[[{"success":bool,"message":"...","parameters":[...]}...], {"encoding":"base64","data":"uuid字节"}, outputType, successCount, dataSet]}` |
| `on_move_player` | `{"args":[x, y, z]}`（仅本地玩家移动时触发） |
| `on_respawn` | `{"args":[state, entityRuntimeId]}` |
| `on_authentication_result` | `{"args":[status, body]}`，`status` 为整数、`body` 为字符串 |
| `native.file_transfer` | `{"transfer_id":u64,"state":"started|sending|queued|cancelled|failed","bytes_queued":u64,"total_bytes":u64,"message":"可选"}` |
| `protocol.raw.<packet_id>` | `{"packet_id":int,"size":int,"payload":{"encoding":"base64","data":"..."}}` |
| `protocol.structured.<packet_id>` | `{"packet_id":int,"packet_name":"...","payload":{"encoding":"base64","data":"..."},"size":int,"parsed":bool,"data":object|null,"error":string|null}` |

说明：

- `protocol.raw.<packet_id>` 和 `protocol.structured.<packet_id>` 的事件名内嵌数字包 ID。
  结构化事件当前只对部分包提供解码器（`ContainerOpen`、`InventoryContent`、`BlockActorData`、
  `MovePlayer`、`PlayStatus`、`Text`、`CommandOutput`、`PlayerList`）；其余包 `parsed=false`，
  `error` 说明没有解码器，原始字节仍在 `payload` 中（Base64）。`Text`、`on_player_list` 等
  名称与字段以原生实现为准。
- 只有存在订阅者时，原生侧才会构造对应事件/解码载荷；`protocol.raw.*` 与 `protocol.structured.*`
  尤其会做订阅者检查。
- 插件通过 `emitEvent(name, payloadJson)` 发布的事件使用同一事件队列。载荷应为 JSON 对象文本；
  接收方用 `event.payloadJson()` 取原文，自行用 `org.json.JSONObject` 解析。不要跨插件假设载荷 schema，
  建议在事件名或 JSON 中带版本号并容忍未知字段。

## 6. 大文件传输

原生引擎提供一个有界内存、按块读取的文件发送通道，用于把插件产生的大文件交给
**能够理解自定义协议的接收端**。它不是通用上传/下载接口，也不代表服务器已确认收到。

```java
File source = new File(pluginContext.filesDirectory(), "plugin-data/example/large.txt");
try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(
        source, ParcelFileDescriptor.MODE_READ_ONLY)) {
    long size = pfd.getStatSize();
    int fd = pfd.detachFd(); // 从这里开始 fd 归原生所有，即使请求被拒绝也会被关闭。
    long transferId = pluginContext.sendFileDescriptor(fd, size, CUSTOM_FILE_PACKET_ID);
    if (transferId <= 0) {
        // 请求被拒绝（状态、文件类型/大小、同一时间仅一个传输等原因）。
    }
}
```

- 文件必须来自可读的普通文件；建议放在自己 `filesDirectory()` 子目录下的常规文件（不要是管道/目录）。
  `fileSize` 必须与 `fstat` 得到的大小完全一致（空文件也可发送）。
- 限制：单次最大 **1 GiB**；一次只能有一个传输；`packetId` 必须在 `[0, 0x1fffffff]`；
  引擎状态必须为 CONNECTING 或 RUNNING。
- 原生侧按 **32 KiB** 分块读取，并在 RakNet 发送队列超过约 96 KiB 时等待；不把整个文件复制进 Java/JSON。
- 订阅 `native.file_transfer` 可获取进度与结果状态（`started`、`sending`、`queued`、
  `cancelled`、`failed`）；`bytes_queued` 表示已入队字节数，不代表对端已收到/已落盘。
- 每个分块包体格式：

  ```text
  GFT1 | transfer_id:u64be | total_size:u64be | offset:u64be | final:u8 | bytes
  ```

  `packetId` 与上述帧格式需要接收端配套实现；`cancelFileTransfer(transferId)` 请求取消。
- 调用成功后文件描述符所有权已转交原生，插件不要再使用或关闭该 fd。

## 7. 构建与打包

### 7.1 使用模板工程

`ggbond-launcher/android-launcher` 中的 `plugin-template` 是完整示例。复制它、修改插件 ID 与代码后：

```sh
cd ggbond-launcher/android-launcher
gradle :plugin-template:makePluginJar
# 输出 plugin-template/build/plugin/example-plugin.jar
```

模板的 `makePluginJar` 任务会：

1. 以 Java 8 编译（`compileOnly project(':plugin-api')`，不把 API 打进 JAR）；
2. 找到 Android SDK 的 `build-tools` 中最新的 `d8` 和 `platforms` 中的 `android.jar`；
3. 执行 `d8 --min-api 23 --lib android.jar --classpath plugin-api/classes ...` 生成 `classes*.dex`；
4. 用 `jar` 打包 `classes*.dex` 和 `META-INF/services/com.ggbond.launcher.LauncherPlugin` 资源。

### 7.2 手工打包要点

若使用自己的构建脚本：

```sh
# 1) 编译（不要包含 plugin-api 的 .class 到最终 JAR）
javac -source 8 -target 8 \
  -cp "$ANDROID_HOME/platforms/android-35/android.jar:path/to/plugin-api-classes" \
  -d build/classes $(find src/main/java -name '*.java')

# 2) 生成 DEX（示例使用单个输出）
"$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 23 \
  --lib "$ANDROID_HOME/platforms/android-35/android.jar" \
  --classpath path/to/plugin-api-classes \
  --output build/dex $(find build/classes -name '*.class')

# 3) 提供 ServiceLoader 声明
mkdir -p build/resources/META-INF/services
printf '%s\n' 'com.example.plugin.ExamplePlugin' \
  > build/resources/META-INF/services/com.ggbond.launcher.LauncherPlugin

# 4) 打包（classes.dex 必须在 JAR 根目录）
jar cf build/example.hello-1.0.0.jar \
  -C build/dex classes.dex \
  -C build/resources META-INF/services/com.ggbond.launcher.LauncherPlugin
```

检查：

```sh
jar tf build/example.hello-1.0.0.jar
# 应能看到：
# classes.dex
# META-INF/services/com.ggbond.launcher.LauncherPlugin
# META-INF/MANIFEST.MF
```

- 必须用 `d8 --min-api 23`；普通 `javac` 产出的 `.class` 不能直接被 `DexClassLoader` 加载。
- 插件依赖的库若不是 Android 框架/宿主已有类，也必须一并 dex 进这个 JAR（并注意 DEX 方法数限制）。
  `com.ggbond.launcher.*` 一律交给宿主。
- 不要把 `plugin-api` 类或它的源码打进插件 JAR，否则会与宿主类冲突。
- 在 Android API 23 上不存在的 API（例如 `java.time`、`java.nio.file`、部分 Java 8 库 API）不要使用，
  除非自行做兼容或 desugaring。

## 8. 安装、升级、卸载

- **安装**：在启动器“插件中心”点击“安装 JAR”，通过系统文件选择器选择 `.jar`。宿主会把它复制到
  `files/plugins`（先写临时 `.part`，设置只读后改名），随后立即尝试加载。手工导入上限 64 MiB；
  通过插件市场下载的 JAR 上限为 32 MiB。
- **加载失败**：JAR 中没有有效的 `LauncherPlugin` 服务声明、声明数量不为 1、ID 不合法、订阅数组含空项、
  类初始化/实例化抛出异常（`RuntimeException`/`LinkageError`）等，都会导致加载失败。文件选择器导入失败时
  会删除刚复制的 JAR 并提示检查 DEX 与服务声明。
- **安装后启动**：应用启动时按文件名升序加载 `files/plugins/*.jar`，同一 ID 后加载者替换先加载者。
  为避免版本替换顺序不确定，建议每个插件 ID 只保留一个已安装 JAR。
- **升级**：重复导入相同插件 ID 的 JAR。新实例加载成功后替换旧实例；旧实例在已排队回调执行完后收到
  `onUnload`，其旧 JAR 源文件会被删除。插件状态如果需要跨升级保留，请写入 `PluginContext.filesDirectory()`
  下自己的数据目录，而不要依赖 JAR 文件本身。
- **卸载**：只有外置 JAR 插件可卸载（内置插件 `uninstallable=false`）。卸载会调用 `onUnload` 并删除
  `files/plugins` 中的源 JAR，但**不会**自动删除你在 `filesDirectory()` 里创建的数据。
- **停用/启用**：插件中心的开关按插件 ID 持久化停用状态（SharedPreferences `ggbond_plugin_state`，
  键 `disabled_ids`，按换行分隔）。停用后插件不再收到事件，UI 操作被拒绝，状态显示“已停用”；
  重新启用即恢复。该状态跨启动保留；停用/启用不会触发 `onLoad`/`onUnload`。
- **进程重启**：插件实例不会持久化，重启后重新按 JAR 加载。不要把运行时状态只放在内存里。

## 9. 最佳实践与限制

- 回调和 UI 方法内不做阻塞 I/O、不长时间持有锁；`uiDescriptor`/`uiStatus` 可能从 UI 线程调用。
- 事件订阅尽量精确，避免不必要地订阅原始包、结构化包或 `"*"`，防止 1024 队列被大事件挤满。
- 校验所有外部输入（包括 UI 字段、文件相对路径、事件 JSON）：它们都可能来自不可信服务器或用户。
- 写文件只使用自己的子目录，采用“临时文件写完再改名”的方式；不要写 `files/plugins`、`files/user-files/plugin-imports` 或认证数据目录。
- 插件 ID 具有稳定含义；升级保持 ID 不变，展示名称可以修改。
- 不假设 `filesDirectory()` 路径固定或可被其他应用访问；使用传入的 `PluginContext`。
- 大文件传输需要接收端理解 `GFT1` 帧格式；不要把 `bytes_queued` 当成服务端已确认。
- 不提供：插件的独立进程/权限隔离、原生 C++ 插件、动态权限申请、跨插件直接调用（请用事件总线）。

## 10. 兼容性

- `LauncherPlugin.API_VERSION` 当前为 `1`。市场目录中的 `api_version` 应与插件编译时的接口版本一致（当前填写 `1`）。
- 宿主未来若增加新接口，会以新增接口/默认空实现的方式保持二进制兼容；插件升级时请同步检查
  `docs/PLUGIN_API.md` 与启动器版本。
- `min_app_version` 是市场目录中的声明字段，由启动器 UI/安装流程决定是否拦截；插件自身应在运行时
  对缺失的宿主能力做防御（例如可选接口用 `instanceof` 判断）。

## 11. 内置网易 API（`PluginContext.apiCall`）

APK 内置 `NeteaseApi`，插件可以用当前登录账号直接调用，不需要自己实现签名/HTTP：

```java
String json = context.apiCall("friends.list", "{}");
// {"ok":true,"data":[{...好友原始字段...}]} 或 {"ok":false,"error":"..."}
```

该方法**同步执行**，运行在插件串行执行线程上，会阻塞插件事件直到请求结束，请避免高频调用。
可用方法：

| method | 参数 | 说明 |
| --- | --- | --- |
| `friends.list` | `{}` | 好友列表 |
| `friends.multi` | `{"uids":["..."]}` | 批量好友详情 |
| `friends.search` | `{"keyword":"昵称或邮箱"}` | 搜索玩家 |
| `friends.recommend` | `{"offset":0,"length":6}` | 推荐好友 |
| `friends.requests` | `{"offset":0,"length":30}` | 好友申请列表 |
| `friends.add` | `{"uid":"...","message":"..."}` | 发送好友申请 |
| `friends.reply` | `{"uid":"...","accept":true}` | 同意/拒绝好友申请 |
| `rental.my` | `{"offset":0,"length":10}` | 我的租赁服 |
| `rental.search` | `{"name":"..."}` | 搜索租赁服 |
| `rental.rank` | `{"sort_type":0,"order_type":0,"offset":0}` | 租赁服榜单 |
| `rental.update` | `server_id/name/visibility/password/image_url/min_level` | 修改租赁服 |
| `rental.control` | `{"server_id":"...","status":0/1,"version":0}` | 开启/关闭/重置 |
| `rental.world` | `{"server_id":"...","world_id":"..."}` | 租赁服世界设置 |
| `mods.search` | `{"keyword":"...","offset":0,"length":10}` | 搜索模组 |
| `mods.detail` | `{"item_id":"..."}` | 模组详情 |
| `mods.keywords` | `{"keyword":"..."}` | 模组关键词联想 |
| `lobby.rooms` | `{"count":20,"tag_id":0}` | 大厅房间 |
| `lobby.invite` | `{"invite_uids":["..."],"item_id":"","room_id":"","invite_type":0}` | 邀请进入房间 |
| `profile.bag` | `{"offset":0,"length":20,"first_type":0}` | 查看背包 |
| `raw` | `{"path":"/...","body":{...}}` | 调用任意当前平台网关接口 |

账号未登录、令牌失效或服务器返回错误时返回 `{"ok":false,"error":"..."}`，不会抛出到插件。
