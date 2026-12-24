#!/usr/bin/env bash
# Push GGBond plugin market repository files to GitHub using the GitHub REST API.
#
# 用法：
#   export GITHUB_TOKEN=...          # 必需；只从环境变量读取，切勿写进文件/脚本/提交历史
#   bash scripts/push-market.sh
#
# 可选环境变量：
#   MARKET_OWNER           默认 qianxingbuyiyu
#   MARKET_REPO            默认 ggbond-plugin-market
#   MARKET_BRANCH          默认 main（仓库中必须已存在该分支）
#   MARKET_ROOT            默认本脚本所在目录的上一级（仓库根目录）
#   MARKET_COMMIT_PREFIX   默认 "chore(market): publish"
#   GITHUB_API_URL         默认 https://api.github.com
#   DRY_RUN=1              仅校验 index.json/JAR 并列出待推送文件，不联网、不需要 token
#
# 说明：
# - 本脚本不会创建 GitHub 仓库。仓库不存在时请先在 GitHub 创建 public 仓库
#   qianxingbuyiyu/ggbond-plugin-market（或通过 MARKET_OWNER/MARKET_REPO 指定已有仓库）。
# - 仓库必须已存在至少一个提交/默认分支（新建的空仓库请先在网页添加 README 初始化，
#   或先用 git push 推一次）；分支不存在时脚本会直接退出。
# - GITHUB_TOKEN 需要能读写目标仓库的 Contents 权限。脚本只通过 Authorization 头使用它，
#   不打印令牌，也不把令牌写入任何仓库文件；它在内存中读取本地文件并逐个调用 Contents API。
# - 推送顺序：除 index.json 外的所有文件（按路径排序）先推送，最后推送 index.json，
#   避免客户端在 JAR 尚未上传完成时读到新目录。
# - 等价的 git 方式：
#     git remote add origin https://github.com/qianxingbuyiyu/ggbond-plugin-market.git
#     git add -A && git commit -m "publish market" && git push -u origin main
#
# 依赖：bash、python3（脚本只用 Python 标准库，不需要 curl/jq）。
set -euo pipefail

if ! command -v python3 >/dev/null 2>&1; then
    echo "error: python3 is required" >&2
    exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export MARKET_ROOT="${MARKET_ROOT:-$(cd "$SCRIPT_DIR/.." && pwd)}"

exec python3 - <<'PY'
import base64
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

OWNER = os.environ.get("MARKET_OWNER", "qianxingbuyiyu").strip()
REPO = os.environ.get("MARKET_REPO", "ggbond-plugin-market").strip()
BRANCH = os.environ.get("MARKET_BRANCH", "main").strip()
ROOT = os.path.realpath(os.environ.get("MARKET_ROOT", "."))
API = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
COMMIT_PREFIX = os.environ.get("MARKET_COMMIT_PREFIX", "chore(market): publish")
DRY_RUN = os.environ.get("DRY_RUN", "") not in ("", "0", "false", "no")
TOKEN = os.environ.get("GITHUB_TOKEN", "")

MAX_INDEX_BYTES = 512 * 1024
MAX_JAR_BYTES = 32 * 1024 * 1024

VALID_OWNER_REPO = re.compile(r"^[A-Za-z0-9._-]{1,100}$")
VALID_PLUGIN_ID = re.compile(r"^[A-Za-z0-9._-]{1,96}$")
VALID_REPO_PATH = re.compile(r"^[A-Za-z0-9._/-]{1,256}$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


def fail(message):
    print("error: " + message, file=sys.stderr)
    sys.exit(1)


def validate_repo_path(path):
    if not isinstance(path, str) or not path:
        return False
    if not VALID_REPO_PATH.match(path):
        return False
    if path.startswith("/") or path.endswith("/") or "//" in path:
        return False
    return all(part not in ("", ".", "..") for part in path.split("/"))


def local_path(rel):
    full = os.path.realpath(os.path.join(ROOT, rel))
    if not (full == ROOT or full.startswith(ROOT + os.sep)):
        fail("路径越界（不允许指向仓库外）: " + rel)
    return full


def validate_index():
    index_path = os.path.join(ROOT, "index.json")
    if not os.path.isfile(index_path):
        fail("index.json not found under " + ROOT)
    if os.path.getsize(index_path) > MAX_INDEX_BYTES:
        fail("index.json 超过 512 KiB 上限")
    try:
        with open(index_path, "r", encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError) as error:
        fail("index.json 不是合法 JSON: " + str(error))
    if not isinstance(data, dict):
        fail("index.json 顶层必须是对象")
    if data.get("schema") != 1:
        fail("index.json schema 必须为整数 1")
    plugins = data.get("plugins", [])
    if not isinstance(plugins, list):
        fail("index.json 的 plugins 必须是数组")

    seen_ids = set()
    for position, plugin in enumerate(plugins):
        label = "plugins[%d]" % position
        if not isinstance(plugin, dict):
            fail(label + " 必须是对象")
        plugin_id = plugin.get("id")
        if not isinstance(plugin_id, str) or not VALID_PLUGIN_ID.match(plugin_id):
            fail(label + ".id 缺失或不合法（需匹配 [A-Za-z0-9._-]{1,96}）")
        if plugin_id in seen_ids:
            fail("插件 ID 重复: " + plugin_id)
        seen_ids.add(plugin_id)

        jar = plugin.get("jar")
        if not jar:
            jar = "plugins/%s/%s-%s.jar" % (plugin_id, plugin_id, plugin.get("version") or "0")
        if not validate_repo_path(jar):
            fail(label + ".jar 路径不合法或缺失")
        jar_full = local_path(jar)
        if not os.path.isfile(jar_full):
            fail(label + ".jar 文件不存在: " + jar)
        jar_size = os.path.getsize(jar_full)
        if jar_size > MAX_JAR_BYTES:
            fail("%s 超过 32 MiB 限制（%d 字节）" % (jar, jar_size))

        declared_size = plugin.get("size")
        if isinstance(declared_size, bool):
            declared_size = None
        if isinstance(declared_size, int) and declared_size > 0:
            if declared_size != jar_size:
                fail("%s 的 size 与实际字节数不一致（声明 %d，实际 %d）"
                     % (jar, declared_size, jar_size))

        declared_sha = plugin.get("sha256", "")
        if declared_sha is None:
            declared_sha = ""
        if not isinstance(declared_sha, str):
            fail(label + ".sha256 必须是字符串")
        declared_sha = declared_sha.strip()
        if declared_sha:
            if not SHA256_RE.match(declared_sha):
                fail("%s 的 sha256 必须是 64 位小写十六进制" % jar)
            digest = hashlib.sha256()
            with open(jar_full, "rb") as handle:
                for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                    digest.update(chunk)
            if digest.hexdigest() != declared_sha:
                fail("%s 的 sha256 与本地文件不一致" % jar)

        icon = plugin.get("icon", "")
        if icon is not None and icon != "":
            if not validate_repo_path(icon):
                fail(label + ".icon 路径不合法: " + repr(icon))
            icon_full = local_path(icon)
            if not os.path.isfile(icon_full):
                fail(label + ".icon 文件不存在: " + icon)

    print("index.json OK: %d plugin(s)" % len(plugins))


def collect_files():
    files = []
    for directory, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = sorted(d for d in dirnames if d != ".git")
        for filename in sorted(filenames):
            if filename == ".DS_Store":
                continue
            full = os.path.join(directory, filename)
            if os.path.islink(full) or not os.path.isfile(full):
                continue
            rel = os.path.relpath(full, ROOT).replace(os.sep, "/")
            files.append(rel)
    files.sort()
    ordered = [rel for rel in files if rel != "index.json"]
    if "index.json" in files:
        ordered.append("index.json")
    return ordered


def request(method, url, payload=None, timeout=300):
    data = None
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "ggbond-plugin-market-publisher/1.0",
    }
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if TOKEN:
        headers["Authorization"] = "Bearer " + TOKEN
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.read()
    except urllib.error.URLError as error:
        fail("无法连接 GitHub API: " + str(error.reason))


def api_message(body):
    try:
        parsed = json.loads(body.decode("utf-8", "replace"))
        if isinstance(parsed, dict):
            message = parsed.get("message")
            if isinstance(message, str) and message:
                return message
    except Exception:
        pass
    return "(no JSON error message)"


def preflight():
    if not VALID_OWNER_REPO.match(OWNER):
        fail("MARKET_OWNER 不合法: " + repr(OWNER))
    if not VALID_OWNER_REPO.match(REPO):
        fail("MARKET_REPO 不合法: " + repr(REPO))
    if not BRANCH:
        fail("MARKET_BRANCH 不能为空")

    status, body = request("GET", "%s/repos/%s/%s" % (API, OWNER, REPO), timeout=60)
    if status == 404:
        fail(
            "仓库不存在或无权访问：%s/%s\n"
            "请先在 GitHub 创建 public 仓库 https://github.com/new （owner=%s, repo=%s），"
            "再重新运行本脚本。本脚本不会自动创建仓库。\n"
            "创建后若仓库为空，请先初始化一个提交/分支（例如在网页添加 README，"
            "或先 git push 一次），并确认 GITHUB_TOKEN 有 Contents 读写权限。"
            % (OWNER, REPO, OWNER, REPO)
        )
    if status in (401, 403):
        fail("访问仓库被拒绝（HTTP %d：%s）。请确认 GITHUB_TOKEN 有效且有该仓库 Contents 读写权限。"
             % (status, api_message(body)))
    if status != 200:
        fail("读取仓库信息失败（HTTP %d：%s）" % (status, api_message(body)))
    try:
        repo_info = json.loads(body.decode("utf-8", "replace"))
    except ValueError:
        repo_info = {}
    if isinstance(repo_info, dict) and repo_info.get("private") is True:
        print("warning: 仓库是 private，默认 raw/jsDelivr 匿名镜像无法读取插件市场；请将仓库设为 public。",
              file=sys.stderr)

    encoded_branch = urllib.parse.quote(BRANCH, safe="")
    status, body = request(
        "GET", "%s/repos/%s/%s/branches/%s" % (API, OWNER, REPO, encoded_branch), timeout=60)
    if status == 404:
        fail("分支不存在：%s。请先在 GitHub 创建该分支（或初始化仓库），或通过 MARKET_BRANCH 指定已有分支。"
             % BRANCH)
    if status in (401, 403):
        fail("读取分支被拒绝（HTTP %d：%s）。请检查 GITHUB_TOKEN 权限。"
             % (status, api_message(body)))
    if status != 200:
        fail("读取分支失败（HTTP %d：%s）" % (status, api_message(body)))


def push_file(rel, encoded_branch):
    encoded_path = urllib.parse.quote(rel, safe="/")
    contents_url = "%s/repos/%s/%s/contents/%s" % (API, OWNER, REPO, encoded_path)
    full = os.path.join(ROOT, rel)

    sha = None
    status, body = request("GET", contents_url + "?ref=" + encoded_branch, timeout=120)
    if status == 200:
        try:
            existing = json.loads(body.decode("utf-8", "replace"))
            if isinstance(existing, dict) and isinstance(existing.get("sha"), str):
                sha = existing["sha"]
        except ValueError:
            sha = None
    elif status != 404:
        fail("读取远端文件 %s 失败（HTTP %d：%s）" % (rel, status, api_message(body)))

    with open(full, "rb") as handle:
        encoded = base64.b64encode(handle.read()).decode("ascii")
    payload = {
        "message": "%s: %s" % (COMMIT_PREFIX, rel),
        "content": encoded,
        "branch": BRANCH,
    }
    if sha:
        payload["sha"] = sha

    status, body = request("PUT", contents_url, payload=payload, timeout=600)
    if status not in (200, 201):
        fail("推送 %s 失败（HTTP %d：%s）" % (rel, status, api_message(body)))
    print("pushed %s" % rel)


def main():
    if not os.path.isdir(ROOT):
        fail("MARKET_ROOT 不存在: " + ROOT)
    validate_index()
    files = collect_files()
    if not files:
        fail("没有可推送的文件")

    if DRY_RUN:
        print("DRY_RUN=1，跳过 GitHub API 调用。待推送文件（按顺序）:")
        for rel in files:
            print("  " + rel)
        return

    if not TOKEN:
        fail("GITHUB_TOKEN 环境变量未设置。请先 export GITHUB_TOKEN=...（不要写进文件或提交历史）。")

    preflight()
    encoded_branch = urllib.parse.quote(BRANCH, safe="")
    for rel in files:
        push_file(rel, encoded_branch)
    print("done: https://github.com/%s/%s/tree/%s" % (OWNER, REPO, urllib.parse.quote(BRANCH, safe="/")))


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        fail("已中断")
PY
