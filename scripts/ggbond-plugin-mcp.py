#!/usr/bin/env python3
"""GGBond 插件开发 MCP 服务器（stdio，JSON-RPC 2.0，纯标准库）。

在支持 MCP 的客户端中配置 command=python3 args=[scripts/ggbond-plugin-mcp.py] 即可。
提供工具：scaffold_plugin、build_plugin、validate_plugin、list_sources、read_plugin_api。
"""
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

ROOT = os.path.realpath(os.environ.get("GGBOND_MARKET_ROOT")
                        or os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
SOURCES = os.path.join(ROOT, "sources")

TEMPLATE = '''package {package};

import com.ggbond.launcher.LauncherPlugin;
import com.ggbond.launcher.LauncherPluginUi;
import com.ggbond.launcher.NativeEvent;
import com.ggbond.launcher.PluginContext;
import com.ggbond.launcher.PluginUiAction;
import com.ggbond.launcher.PluginUiDescriptor;
import com.ggbond.launcher.PluginUiField;

import java.util.Collections;
import java.util.Map;

public final class {class_name} implements LauncherPlugin, LauncherPluginUi {{
    private static volatile String status = "就绪";

    @Override public String id() {{ return "{plugin_id}"; }}

    @Override public String[] subscriptions() {{ return new String[]{{"TextParsed"}}; }}

    @Override public void onEvent(NativeEvent event, PluginContext context) {{
        if ("TextParsed".equals(event.name())) {{
            status = "收到聊天事件";
        }}
    }}

    @Override public PluginUiDescriptor uiDescriptor() {{
        PluginUiField message = new PluginUiField("message", "消息", "输入要发送的命令或文本",
                "text", "", true, null);
        PluginUiAction action = new PluginUiAction("say", "发送到聊天", "示例操作",
                Collections.singletonList(message));
        return new PluginUiDescriptor("{name}", "由源码模板生成的插件。",
                Collections.singletonList(action));
    }}

    @Override public String performUiAction(String actionId, Map<String, String> values,
                                            PluginContext context) {{
        if (!"say".equals(actionId)) return "未知操作。";
        String message = values.get("message");
        if (message == null || message.trim().isEmpty()) return "请输入内容。";
        boolean ok = context.sendCommand("say " + message.trim());
        status = ok ? "已提交命令" : "游戏未启动";
        return status;
    }}

    @Override public String uiStatus() {{ return status; }}
}}
'''


def within(path, base):
    path = os.path.realpath(path)
    base = os.path.realpath(base)
    return path == base or path.startswith(base + os.sep)


def safe_slug(value, fallback):
    value = (value or "").strip()
    slug = re.sub(r"[^A-Za-z0-9._-]", "_", value)
    return slug[:80] or fallback


def text_result(text, is_error=False):
    return {"content": [{"type": "text", "text": text}], "isError": is_error}


def scaffold(args):
    plugin_id = safe_slug(args.get("id"), "example.myplugin").lower()
    name = (args.get("name") or "我的插件").strip()
    class_name = args.get("class_name") or "MyPlugin"
    if not re.match(r"^[A-Za-z_][A-Za-z0-9_]*$", class_name):
        return text_result("class_name 必须是合法 Java 类名", True)
    package = "com.ggbond.plugins." + re.sub(r"[^A-Za-z0-9_]", "_", plugin_id)
    folder = os.path.join(SOURCES, plugin_id)
    os.makedirs(folder, exist_ok=True)
    target = os.path.join(folder, class_name + ".java")
    if os.path.exists(target) and not args.get("overwrite"):
        return text_result("文件已存在：" + os.path.relpath(target, ROOT) + "（传 overwrite=true 覆盖）", True)
    with open(target, "w", encoding="utf-8") as handle:
        handle.write(TEMPLATE.format(package=package, class_name=class_name,
                                     plugin_id=plugin_id, name=name.replace('"', '\\"')))
    return text_result("已生成源码：%s\n下一步：build_plugin(source=\"%s\", output=\"plugins/%s/%s-1.0.0.jar\")"
                       % (os.path.relpath(target, ROOT), os.path.relpath(folder, ROOT),
                          plugin_id, plugin_id))


def build(args):
    source = args.get("source") or ""
    src_path = source if os.path.isabs(source) else os.path.join(ROOT, source)
    if not os.path.exists(src_path):
        return text_result("源码不存在：" + source, True)
    if not within(src_path, SOURCES) and not within(src_path, ROOT):
        return text_result("源码必须位于仓库内", True)
    output = args.get("output") or ""
    out_path = output if not output or os.path.isabs(output) else os.path.join(ROOT, output)
    if out_path and not within(out_path, ROOT) and not out_path.startswith("/tmp/"):
        return text_result("输出路径必须在仓库内或 /tmp/", True)
    cmd = ["bash", os.path.join(ROOT, "scripts", "build-plugin.sh"), os.path.realpath(src_path)]
    if out_path:
        cmd.append(out_path)
    env = dict(os.environ)
    try:
        run = subprocess.run(cmd, capture_output=True, text=True, timeout=180, env=env)
    except Exception as error:
        return text_result("构建失败：%s" % error, True)
    output_text = (run.stdout or "") + (run.stderr or "")
    if run.returncode != 0:
        return text_result(output_text.strip() or "构建失败", True)
    result = output_text.strip()
    if out_path and os.path.isfile(out_path):
        raw = open(out_path, "rb").read()
        result += "\nsha256: " + hashlib.sha256(raw).hexdigest() + "\nsize: " + str(len(raw))
    return text_result(result)


def validate(args):
    jar = args.get("jar") or ""
    path = jar if os.path.isabs(jar) else os.path.join(ROOT, jar)
    if not os.path.isfile(path):
        return text_result("JAR 不存在：" + jar, True)
    problems = []
    info = []
    try:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            if "classes.dex" not in names:
                problems.append("缺少 classes.dex")
            service_path = "META-INF/services/com.ggbond.launcher.LauncherPlugin"
            if service_path not in names:
                problems.append("缺少 ServiceLoader 声明文件")
            else:
                lines = [line.strip() for line in archive.read(service_path).decode("utf-8", "replace").splitlines() if line.strip()]
                if len(lines) != 1:
                    problems.append("ServiceLoader 必须且只能声明一个实现（当前 %d 个）" % len(lines))
                else:
                    info.append("impl: " + lines[0])
            bad = [name for name in names if name.startswith("com/ggbond/launcher/") or name.endswith(".java")]
            if bad:
                problems.append("JAR 不应包含 API 类或源码：" + ", ".join(bad[:3]))
            dex_names = [name for name in names if name.endswith(".dex")]
            if dex_names != ["classes.dex"]:
                problems.append("DEX 文件名异常：" + ", ".join(dex_names))
            if "classes.dex" in names:
                raw = archive.read("classes.dex")
                for needle in (b"Lcom/ggbond/launcher/NativeEngine;", b"Lcom/ggbond/launcher/PrivateFiles;"):
                    if needle in raw:
                        problems.append("DEX 引用了应用内部类：" + needle.decode())
                info.append("dex bytes: " + str(len(raw)))
        raw_jar = open(path, "rb").read()
        info.append("jar bytes: " + str(len(raw_jar)))
        info.append("sha256: " + hashlib.sha256(raw_jar).hexdigest())
    except Exception as error:
        return text_result("校验失败：%s" % error, True)
    if problems:
        return text_result("校验未通过：\n- " + "\n- ".join(problems) + "\n" + "\n".join(info), True)
    return text_result("校验通过：\n" + "\n".join(info))


def list_sources(_args):
    lines = []
    if os.path.isdir(SOURCES):
        for name in sorted(os.listdir(SOURCES)):
            folder = os.path.join(SOURCES, name)
            if os.path.isdir(folder):
                files = [f for f in sorted(os.listdir(folder)) if f.endswith(".java")]
                lines.append("- " + name + ": " + ", ".join(files))
    return text_result("\n".join(lines) or "sources/ 为空，可用 scaffold_plugin 创建")


def read_api(args):
    limit = int(args.get("max_chars") or 12000)
    path = os.path.join(ROOT, "docs", "PLUGIN_API.md")
    try:
        text = open(path, encoding="utf-8").read()
    except Exception as error:
        return text_result("读取文档失败：%s" % error, True)
    if len(text) > limit:
        text = text[:limit] + "\n...（已截断，max_chars 可调大）"
    return text_result(text)


TOOLS = [
    {"name": "scaffold_plugin", "description": "在 sources/<id>/ 下生成单文件 Java 插件源码模板",
     "inputSchema": {"type": "object", "properties": {
         "id": {"type": "string", "description": "插件 ID，如 ggbond.my_plugin"},
         "name": {"type": "string", "description": "插件显示名"},
         "class_name": {"type": "string", "description": "Java 类名，默认 MyPlugin"},
         "overwrite": {"type": "boolean"}}, "required": ["id"]}},
    {"name": "build_plugin", "description": "用 Android SDK 的 javac+d8 把纯 Java 源码编译成 DEX 插件 JAR",
     "inputSchema": {"type": "object", "properties": {
         "source": {"type": "string", "description": "源码目录或 .java 文件（仓库相对路径）"},
         "output": {"type": "string", "description": "输出 JAR，仓库相对路径；省略时输出到默认路径"}},
         "required": ["source"]}},
    {"name": "validate_plugin", "description": "校验插件 JAR 的 DEX、ServiceLoader 声明与是否误打包 API 类",
     "inputSchema": {"type": "object", "properties": {
         "jar": {"type": "string", "description": "JAR 路径"}}, "required": ["jar"]}},
    {"name": "list_sources", "description": "列出仓库里已有的 Java 插件源码",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "read_plugin_api", "description": "读取插件 API 文档（LauncherPlugin / UI / 事件 / 打包）",
     "inputSchema": {"type": "object", "properties": {
         "max_chars": {"type": "integer", "description": "最多返回字符数，默认 12000"}}}},
]

HANDLERS = {"scaffold_plugin": scaffold, "build_plugin": build, "validate_plugin": validate,
            "list_sources": list_sources, "read_plugin_api": read_api}


def respond(payload):
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            request = json.loads(line)
        except Exception:
            respond({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}})
            continue
        method = request.get("method")
        req_id = request.get("id")
        params = request.get("params") or {}
        if req_id is None:
            continue
        if method == "initialize":
            respond({"jsonrpc": "2.0", "id": req_id, "result": {
                "protocolVersion": params.get("protocolVersion") or "2024-11-05",
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "ggbond-plugin-dev", "version": "1.0.0"}}})
        elif method == "ping":
            respond({"jsonrpc": "2.0", "id": req_id, "result": {}})
        elif method == "tools/list":
            respond({"jsonrpc": "2.0", "id": req_id, "result": {"tools": TOOLS}})
        elif method == "tools/call":
            name = params.get("name")
            args = params.get("arguments") or {}
            handler = HANDLERS.get(name)
            if handler is None:
                respond({"jsonrpc": "2.0", "id": req_id,
                         "error": {"code": -32601, "message": "未知工具 " + str(name)}})
                continue
            try:
                result = handler(args)
            except Exception as error:
                result = text_result("工具执行失败：%s" % error, True)
            respond({"jsonrpc": "2.0", "id": req_id, "result": result})
        else:
            respond({"jsonrpc": "2.0", "id": req_id,
                     "error": {"code": -32601, "message": "Method not found: " + str(method)}})


if __name__ == "__main__":
    main()
