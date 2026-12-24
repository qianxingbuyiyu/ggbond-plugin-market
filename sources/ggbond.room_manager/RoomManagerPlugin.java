package com.ggbond.plugins.room;

import com.ggbond.launcher.LauncherPlugin;
import com.ggbond.launcher.LauncherPluginLifecycle;
import com.ggbond.launcher.LauncherPluginUi;
import com.ggbond.launcher.NativeEvent;
import com.ggbond.launcher.PluginContext;
import com.ggbond.launcher.PluginUiAction;
import com.ggbond.launcher.PluginUiDescriptor;
import com.ggbond.launcher.PluginUiField;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 外部房间管理插件（id: ggbond.room_manager，版本: 1.0.0）。
 *
 * <p>由旧内置 RoomManagerPlugin 迁移而来，只依赖 plugin-api 与 Android 框架类：
 * 订阅 TextParsed / on_player_list / on_engine_state，检测聊天刷屏并踢出
 * 白名单外或黑名单内的玩家，配置持久化到 files/builtin-settings/room-manager.json。</p>
 */
public final class RoomManagerPlugin
        implements LauncherPlugin, LauncherPluginLifecycle, LauncherPluginUi {

    /** 与插件市场元数据保持一致的版本号。 */
    public static final String VERSION = "1.0.0";

    private static final String SETTINGS_DIR = "builtin-settings";
    private static final String SETTINGS_NAME = "room-manager.json";
    private static final int DEFAULT_MESSAGE_LIMIT = 6;
    private static final int DEFAULT_WINDOW_SECONDS = 10;
    private static final int MIN_MESSAGE_LIMIT = 2;
    private static final int MAX_MESSAGE_LIMIT = 100;
    private static final int MIN_WINDOW_SECONDS = 2;
    private static final int MAX_WINDOW_SECONDS = 3600;
    private static final long KICK_COOLDOWN_MILLIS = 60000L;
    private static final int MAX_CONFIG_BYTES = 1048576;
    private static final String DEFAULT_KICK_REASON = "blocked by room manager";

    private static final Object LOCK = new Object();
    private static final Map<String, ArrayDeque<Long>> CHAT_TIMES = new HashMap<String, ArrayDeque<Long>>();
    private static final Map<String, Long> LAST_KICK = new HashMap<String, Long>();
    private static volatile Config config = new Config();
    private static volatile String lastNotice = "房间管理待命";

    private File settingsFile;

    /** 房间管理配置；列表中的名字统一以小写 key 保存。 */
    public static final class Config {
        public boolean whitelistOnly;
        public boolean enabled = true;
        public int messageLimit = DEFAULT_MESSAGE_LIMIT;
        public int windowSeconds = DEFAULT_WINDOW_SECONDS;
        public Set<String> admins = new HashSet<String>();
        public Set<String> whitelist = new HashSet<String>();
        public Set<String> blacklist = new HashSet<String>();
    }

    @Override
    public String id() {
        return "ggbond.room_manager";
    }

    @Override
    public String[] subscriptions() {
        return new String[]{"TextParsed", "on_player_list", "on_engine_state"};
    }

    @Override
    public void onLoad(PluginContext context) {
        settingsFile = settingsFileFor(context);
        config = load(settingsFile);
        lastNotice = "房间管理待命";
    }

    @Override
    public void onUnload(PluginContext context) {
        // 无需释放资源；临时统计在引擎状态变化或重新保存配置时清空。
    }

    @Override
    public void onEvent(NativeEvent event, PluginContext context) {
        if (event == null || context == null) return;
        String name = event.name();
        if ("on_engine_state".equals(name)) {
            try {
                if (!"RUNNING".equals(new JSONObject(event.payloadJson()).optString("state", ""))) {
                    clearTransient();
                }
            } catch (Exception ignored) {
                // 状态事件解析失败时不改变现有统计。
            }
            return;
        }
        Config current = config;
        if (!current.enabled || context.engineState() != 3) return;
        try {
            JSONObject payload = new JSONObject(event.payloadJson());
            if ("TextParsed".equals(name)) {
                handleChat(payload, context, current);
            } else if ("on_player_list".equals(name)) {
                handlePlayers(payload, context, current);
            }
        } catch (Exception e) {
            lastNotice = "房间管理事件解析失败：" + e.getClass().getSimpleName();
        }
    }

    /** 返回当前配置的独立副本，供 UI 描述等读取。 */
    public static Config currentConfig() {
        Config source = config;
        Config copy = new Config();
        copy.enabled = source.enabled;
        copy.whitelistOnly = source.whitelistOnly;
        copy.messageLimit = source.messageLimit;
        copy.windowSeconds = source.windowSeconds;
        copy.admins = new HashSet<String>(source.admins);
        copy.whitelist = new HashSet<String>(source.whitelist);
        copy.blacklist = new HashSet<String>(source.blacklist);
        return copy;
    }

    public static String lastNotice() {
        return lastNotice;
    }

    /**
     * 把配置原子写入 filesDirectory/builtin-settings/room-manager.json。
     * 先写临时文件并 sync，再把旧文件改名为 .bak、临时文件改名为目标文件；
     * 失败时尽量用 .bak 恢复。成功后替换内存配置并清空临时统计。
     *
     * @param filesDirectory PluginContext.filesDirectory()
     */
    public static boolean saveConfig(File filesDirectory, Config source) {
        if (filesDirectory == null || source == null) return false;
        source.messageLimit = clamp(source.messageLimit, MIN_MESSAGE_LIMIT, MAX_MESSAGE_LIMIT);
        source.windowSeconds = clamp(source.windowSeconds, MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS);

        File temp = null;
        File target = null;
        File backup = null;
        try {
            File base = filesDirectory.getCanonicalFile();
            File settingsDir = new File(base, SETTINGS_DIR);
            if (!settingsDir.isDirectory() && !settingsDir.mkdirs()) return false;
            if (!isWithin(base, settingsDir)) return false;
            target = new File(settingsDir, SETTINGS_NAME);
            if (!isWithin(settingsDir, target)) return false;
            backup = new File(settingsDir, SETTINGS_NAME + ".bak");

            JSONObject json = new JSONObject();
            json.put("enabled", source.enabled);
            json.put("whitelist_only", source.whitelistOnly);
            json.put("message_limit", source.messageLimit);
            json.put("window_seconds", source.windowSeconds);
            json.put("admins", new JSONArray(source.admins));
            json.put("whitelist", new JSONArray(source.whitelist));
            json.put("blacklist", new JSONArray(source.blacklist));
            byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);

            temp = File.createTempFile(".room-manager-", ".part", settingsDir);
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (backup.exists() && !backup.delete()) return false;
            if (target.exists() && !target.renameTo(backup)) return false;
            if (!temp.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target);
                return false;
            }
            backup.delete();
            config = copyOf(source);
            clearTransient();
            return true;
        } catch (Exception e) {
            try {
                if (target != null && !target.exists() && backup != null && backup.exists()) {
                    backup.renameTo(target);
                }
            } catch (Exception ignored) {
                // 恢复失败时保留 .bak 供人工处理。
            }
            return false;
        } finally {
            if (temp != null && temp.exists()) temp.delete();
        }
    }

    // ---------------------------------------------------------------------
    // 事件处理
    // ---------------------------------------------------------------------

    private void handleChat(JSONObject payload, PluginContext context, Config current) throws Exception {
        JSONArray args = payload.optJSONArray("args");
        if (args == null || args.length() < 3) return;
        int parameter = args.optInt(0, -1);
        if (parameter != 1 && parameter != 7 && parameter != 8) return;
        String name = normalizeName(args.optString(1, ""));
        String message = args.optString(2, "");
        if (name.isEmpty() || message.trim().isEmpty() || isAdmin(current, name)) return;
        if (current.whitelistOnly && !current.whitelist.contains(key(name))) {
            requestKick(name, "not on allowlist", context);
            return;
        }
        if (current.blacklist.contains(key(name))) {
            requestKick(name, DEFAULT_KICK_REASON, context);
            return;
        }
        long now = System.currentTimeMillis();
        boolean kick = false;
        synchronized (LOCK) {
            String nameKey = key(name);
            ArrayDeque<Long> times = CHAT_TIMES.get(nameKey);
            if (times == null) {
                times = new ArrayDeque<Long>();
                CHAT_TIMES.put(nameKey, times);
            }
            long cutoff = now - (current.windowSeconds * 1000L);
            while (!times.isEmpty() && times.peekFirst().longValue() < cutoff) {
                times.removeFirst();
            }
            times.addLast(Long.valueOf(now));
            if (times.size() > current.messageLimit) {
                Long previous = LAST_KICK.get(nameKey);
                if (previous == null || now - previous.longValue() > KICK_COOLDOWN_MILLIS) {
                    LAST_KICK.put(nameKey, Long.valueOf(now));
                    kick = true;
                }
                times.clear();
            }
        }
        if (kick) {
            requestKick(name, "chat frequency limit", context);
        }
    }

    private void handlePlayers(JSONObject payload, PluginContext context, Config current) throws Exception {
        JSONArray args = payload.optJSONArray("args");
        if (args == null || args.length() == 0) return;
        JSONObject list = args.optJSONObject(0);
        if (list == null) return;
        JSONArray entries = list.optJSONArray("entries");
        if (entries == null) return;
        int actionType = list.optInt("action_type", 0);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            String name = normalizeName(entry.optString("username", ""));
            if (name.isEmpty() || isAdmin(current, name)) continue;
            if (actionType == 1) {
                synchronized (LOCK) {
                    CHAT_TIMES.remove(key(name));
                    LAST_KICK.remove(key(name));
                }
            } else if (current.blacklist.contains(key(name))) {
                requestKick(name, DEFAULT_KICK_REASON, context);
            } else if (current.whitelistOnly && !current.whitelist.contains(key(name))) {
                requestKick(name, "not on allowlist", context);
            }
        }
    }

    private static String requestKick(String name, String reason, PluginContext context) {
        String escaped = name.replace("\\", "\\\\").replace("\"", "\\\"");
        boolean queued = context != null
                && context.sendCommand("kick \"" + escaped + "\" " + reason);
        lastNotice = queued ? "已提交踢出指令：" + name : "踢出指令未进入引擎队列：" + name;
        return lastNotice;
    }

    private static boolean isAdmin(Config current, String name) {
        return current.admins.contains(key(name));
    }

    private static String normalizeName(String name) {
        return name == null ? "" : name.trim();
    }

    private static String key(String name) {
        return normalizeName(name).toLowerCase(Locale.ROOT);
    }

    private static Set<String> normalizeSet(Set<String> values) {
        Set<String> normalized = new HashSet<String>();
        if (values == null) return normalized;
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                normalized.add(key(value));
            }
        }
        return normalized;
    }

    private static Config copyOf(Config source) {
        Config copy = new Config();
        copy.enabled = source.enabled;
        copy.whitelistOnly = source.whitelistOnly;
        copy.messageLimit = source.messageLimit;
        copy.windowSeconds = source.windowSeconds;
        copy.admins = normalizeSet(source.admins);
        copy.whitelist = normalizeSet(source.whitelist);
        copy.blacklist = normalizeSet(source.blacklist);
        return copy;
    }

    private static void clearTransient() {
        synchronized (LOCK) {
            CHAT_TIMES.clear();
            LAST_KICK.clear();
        }
    }

    // ---------------------------------------------------------------------
    // 配置加载 / 路径校验
    // ---------------------------------------------------------------------

    private static Config load(File file) {
        Config result = new Config();
        if (file == null || !file.isFile()) return result;
        try (FileInputStream in = new FileInputStream(file)) {
            int limit = (int) Math.min(file.length(), MAX_CONFIG_BYTES);
            byte[] data = new byte[limit];
            int read = 0;
            while (read < limit) {
                int count = in.read(data, read, limit - read);
                if (count < 0) break;
                read += count;
            }
            if (read <= 0) return result;
            JSONObject json = new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
            result.enabled = json.optBoolean("enabled", true);
            result.whitelistOnly = json.optBoolean("whitelist_only", false);
            result.messageLimit = clamp(json.optInt("message_limit", DEFAULT_MESSAGE_LIMIT),
                    MIN_MESSAGE_LIMIT, MAX_MESSAGE_LIMIT);
            result.windowSeconds = clamp(json.optInt("window_seconds", DEFAULT_WINDOW_SECONDS),
                    MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS);
            result.admins = readSet(json.optJSONArray("admins"));
            result.whitelist = readSet(json.optJSONArray("whitelist"));
            result.blacklist = readSet(json.optJSONArray("blacklist"));
            return result;
        } catch (Exception e) {
            return new Config();
        }
    }

    private static Set<String> readSet(JSONArray array) {
        Set<String> result = new HashSet<String>();
        if (array == null) return result;
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "").trim();
            if (!value.isEmpty()) result.add(key(value));
        }
        return result;
    }

    /** 基于 PluginContext.filesDirectory() 计算并校验配置文件路径。 */
    private static File settingsFileFor(PluginContext context) {
        if (context == null) return null;
        return settingsFileFor(context.filesDirectory());
    }

    private static File settingsFileFor(File filesDirectory) {
        if (filesDirectory == null) return null;
        try {
            File base = filesDirectory.getCanonicalFile();
            File file = new File(new File(base, SETTINGS_DIR), SETTINGS_NAME);
            return isWithin(base, file) ? file : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 判断 child 的规范路径是否位于 parent 目录之内（替代旧内置 PrivateFiles）。 */
    static boolean isWithin(File parent, File child) {
        if (parent == null || child == null) return false;
        try {
            String parentPath = parent.getCanonicalPath();
            String childPath = child.getCanonicalPath();
            String prefix = parentPath.endsWith(File.separator)
                    ? parentPath : parentPath + File.separator;
            return childPath.startsWith(prefix);
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------------
    // UI 面板
    // ---------------------------------------------------------------------

    @Override
    public PluginUiDescriptor uiDescriptor() {
        Config current = currentConfig();
        List<PluginUiField> saveFields = new ArrayList<PluginUiField>();
        saveFields.add(field("enabled", "启用房间管理", "", "checkbox", "true", false));
        saveFields.add(field("whitelist_only", "仅白名单允许发言", "", "checkbox", "false", false));
        saveFields.add(field("message_limit", "刷屏判定条数", "", "number", "6", false));
        saveFields.add(field("window_seconds", "统计窗口(秒)", "", "number", "10", false));
        saveFields.add(field("admins", "管理员名单", "逗号/换行分隔", "text",
                joinNames(current.admins), false));
        saveFields.add(field("whitelist", "白名单", "逗号/换行分隔", "text",
                joinNames(current.whitelist), false));
        saveFields.add(field("blacklist", "黑名单", "逗号/换行分隔", "text",
                joinNames(current.blacklist), false));

        List<PluginUiAction> actions = new ArrayList<PluginUiAction>();
        actions.add(new PluginUiAction("save", "保存管理设置", "", saveFields));

        List<PluginUiField> kickFields = new ArrayList<PluginUiField>();
        kickFields.add(field("player", "玩家名", "", "text", "", true));
        kickFields.add(field("reason", "原因", "", "text", DEFAULT_KICK_REASON, false));
        actions.add(new PluginUiAction("kick", "手动踢出玩家", "", kickFields));

        actions.add(new PluginUiAction("reload", "重新读取配置", "",
                Collections.<PluginUiField>emptyList()));

        return new PluginUiDescriptor("房间管理",
                "自动处理聊天刷屏、白名单/黑名单并踢出玩家。", actions);
    }

    @Override
    public String performUiAction(String actionId, Map<String, String> values,
                                  PluginContext context) {
        Map<String, String> input = values == null
                ? Collections.<String, String>emptyMap() : values;
        if ("save".equals(actionId)) {
            return saveAction(input, context);
        }
        if ("kick".equals(actionId)) {
            return kickAction(input, context);
        }
        if ("reload".equals(actionId)) {
            return reloadAction(context);
        }
        return "未知操作。";
    }

    @Override
    public String uiStatus() {
        String notice = lastNotice;
        return notice == null ? "" : notice;
    }

    private String saveAction(Map<String, String> values, PluginContext context) {
        Config next = currentConfig();
        next.enabled = parseBoolean(values.get("enabled"), true);
        next.whitelistOnly = parseBoolean(values.get("whitelist_only"), false);
        next.messageLimit = clamp(parseInteger(values.get("message_limit"),
                DEFAULT_MESSAGE_LIMIT), MIN_MESSAGE_LIMIT, MAX_MESSAGE_LIMIT);
        next.windowSeconds = clamp(parseInteger(values.get("window_seconds"),
                DEFAULT_WINDOW_SECONDS), MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS);
        next.admins = parseNameSet(values.get("admins"));
        next.whitelist = parseNameSet(values.get("whitelist"));
        next.blacklist = parseNameSet(values.get("blacklist"));

        File directory = context == null ? null : context.filesDirectory();
        File file = settingsFileFor(directory);
        if (directory == null || file == null) {
            lastNotice = "保存失败：配置路径无效。";
            return lastNotice;
        }
        if (!saveConfig(directory, next)) {
            lastNotice = "保存失败：无法写入配置文件。";
            return lastNotice;
        }
        settingsFile = file;
        lastNotice = "房间管理设置已保存。";
        return lastNotice;
    }

    private String kickAction(Map<String, String> values, PluginContext context) {
        String player = singleLine(values.get("player"));
        if (player.isEmpty()) {
            lastNotice = "玩家名不能为空。";
            return lastNotice;
        }
        String reason = singleLine(values.get("reason"));
        if (reason.isEmpty()) reason = DEFAULT_KICK_REASON;
        return requestKick(player, reason, context);
    }

    private String reloadAction(PluginContext context) {
        File file = settingsFileFor(context);
        if (file == null) {
            lastNotice = "重新读取配置失败：配置路径无效。";
            return lastNotice;
        }
        settingsFile = file;
        config = load(file);
        clearTransient();
        lastNotice = file.isFile() ? "已重新读取房间管理配置。" : "未找到配置，已使用默认配置。";
        return lastNotice;
    }

    private static PluginUiField field(String id, String label, String hint, String type,
                                       String defaultValue, boolean required) {
        return new PluginUiField(id, label, hint, type, defaultValue, required, null);
    }

    // ---------------------------------------------------------------------
    // 解析辅助
    // ---------------------------------------------------------------------

    private static boolean parseBoolean(String value, boolean fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text)
                || "yes".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)
                || "no".equalsIgnoreCase(text) || "off".equalsIgnoreCase(text)) {
            return false;
        }
        return fallback;
    }

    private static int parseInteger(String value, int fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        if (text.isEmpty()) return fallback;
        try {
            long parsed = Long.parseLong(text);
            if (parsed > Integer.MAX_VALUE) return Integer.MAX_VALUE;
            if (parsed < Integer.MIN_VALUE) return Integer.MIN_VALUE;
            return (int) parsed;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 名单分隔符：中英文逗号、中英文分号、空白（含换行）；去空去重并统一为小写 key。 */
    private static Set<String> parseNameSet(String raw) {
        Set<String> names = new HashSet<String>();
        if (raw == null) return names;
        String[] parts = raw.split("[\\s,，;；]+");
        for (String part : parts) {
            String name = key(part);
            if (!name.isEmpty()) names.add(name);
        }
        return names;
    }

    /** UI 默认值中的名单顺序按字典序输出，逗号拼接。 */
    private static String joinNames(Set<String> names) {
        if (names == null || names.isEmpty()) return "";
        List<String> sorted = new ArrayList<String>(names);
        Collections.sort(sorted);
        StringBuilder builder = new StringBuilder();
        for (String name : sorted) {
            if (name == null || name.isEmpty()) continue;
            if (builder.length() > 0) builder.append(',');
            builder.append(name);
        }
        return builder.toString();
    }

    /** 手动输入的单行文本：换行替换为空格、去掉 NUL，再交给原 normalize 逻辑 trim。 */
    private static String singleLine(String value) {
        if (value == null) return "";
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n') {
                builder.append(' ');
            } else if (c != '\0') {
                builder.append(c);
            }
        }
        return normalizeName(builder.toString());
    }
}
