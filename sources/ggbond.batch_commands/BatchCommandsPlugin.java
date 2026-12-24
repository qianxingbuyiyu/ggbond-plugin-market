package com.ggbond.plugins.batch;

import com.ggbond.launcher.LauncherPlugin;
import com.ggbond.launcher.LauncherPluginUi;
import com.ggbond.launcher.NativeEvent;
import com.ggbond.launcher.PluginContext;
import com.ggbond.launcher.PluginUiAction;
import com.ggbond.launcher.PluginUiDescriptor;
import com.ggbond.launcher.PluginUiField;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** External streaming line-command sender for large TXT building plans. */
public final class BatchCommandsPlugin implements LauncherPlugin, LauncherPluginUi {
    private static final long MAX_COMMAND_UTF8_BYTES = 32768L;
    private static final int MAX_LINE_CHARS = 32768;
    private static final String STARTED = "已开始发送命令…";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ggbond-batch-commands");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean CANCEL = new AtomicBoolean(false);
    private static final PluginUiDescriptor DESCRIPTOR = buildDescriptor();

    private static volatile PluginContext CONTEXT;
    private static volatile boolean running;
    private static volatile String status = "就绪";
    private static volatile long sentLines;
    private static volatile long totalLines;

    @Override
    public String id() {
        return "ggbond.batch_commands";
    }

    @Override
    public String[] subscriptions() {
        return new String[] { "ggbond.batch.run", "ggbond.batch.cancel" };
    }

    @Override
    public void onEvent(NativeEvent event, PluginContext context) {
        if (event == null) return;
        if (context != null) CONTEXT = context;
        if ("ggbond.batch.cancel".equals(event.name())) {
            cancel();
            return;
        }
        if (!"ggbond.batch.run".equals(event.name())) return;
        try {
            JSONObject payload = new JSONObject(event.payloadJson());
            String relative = payload.optString("file", "");
            String charsetName = payload.optString("charset", "UTF-8");
            int rate = payload.has("rate") ? payload.optInt("rate", 100)
                    : payload.has("rate_per_second") ? payload.optInt("rate_per_second", 100)
                    : payload.has("cps") ? payload.optInt("cps", 100)
                    : payload.has("delay_ms") ? Math.max(1, 1000 / Math.max(1, payload.optInt("delay_ms", 50)))
                    : 100;
            String result = startRequest(relative, charsetName, rate);
            if (!STARTED.equals(result) && !"正在运行。".equals(result) && !running) {
                status = result;
            }
        } catch (Exception error) {
            status = "命令任务参数无效：" + error.getMessage();
        }
    }

    @Override
    public PluginUiDescriptor uiDescriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String performUiAction(String actionId, Map<String, String> values,
                                  PluginContext context) {
        if (context != null) CONTEXT = context;
        if ("run".equals(actionId)) {
            String relative = values == null ? null : values.get("file");
            String charsetName = values == null ? null : values.get("charset");
            String rateText = values == null ? null : values.get("rate");
            if (rateText == null && values != null) rateText = values.get("cps");
            return startRequest(relative, charsetName == null ? "AUTO" : charsetName,
                    parseRate(rateText));
        }
        if ("cancel".equals(actionId)) {
            if (running) {
                cancel();
                return "正在取消…";
            }
            return "当前没有正在运行的命令任务。";
        }
        return "未知操作。";
    }

    @Override
    public String uiStatus() {
        return status;
    }

    private static PluginUiDescriptor buildDescriptor() {
        List<PluginUiField> runFields = Arrays.asList(
                new PluginUiField("file", "命令文件",
                        "从文件管理器选择 .txt/.mcfunction", "file", "", true, null),
                new PluginUiField("charset", "字符编码", "AUTO 自动识别 BOM",
                        "select", "AUTO", false,
                        Arrays.asList("AUTO", "UTF-8", "GBK", "UTF-16LE", "UTF-16BE")),
                new PluginUiField("rate", "每秒命令数", "1 秒发送多少条，例如 100",
                        "number", "100", false, null));
        List<PluginUiAction> actions = Arrays.asList(
                new PluginUiAction("run", "发送命令文件", "", runFields),
                new PluginUiAction("cancel", "取消发送", "", null));
        return new PluginUiDescriptor("建筑 · 批量命令",
                "从 user-files 导入命令文件，逐行发送命令，可用于快速建筑。", actions);
    }

    /** Checks the request, resolves the file and starts the worker. Returns a user-facing result. */
    private static synchronized String startRequest(String relative, String charsetName,
                                                   int commandsPerSecond) {
        if (running) return "正在运行。";
        PluginContext context = CONTEXT;
        if (context == null) return "插件上下文不可用。";
        if (context.engineState() != 3) return "游戏未启动。";
        File file = safeUserFile(context.filesDirectory(), relative);
        if (file == null) return "文件不存在。";
        if (!file.canRead()) return "文件不可读。";
        String normalizedCharset = normalizeCharset(charsetName);
        if (normalizedCharset == null) {
            return "不支持的编码：" + (charsetName == null ? "" : charsetName.trim());
        }
        if (!start(file, normalizedCharset, commandsPerSecond, context)) {
            if (running) return "正在运行。";
            if (context.engineState() != 3) return "游戏未启动。";
            return "文件不存在。";
        }
        return STARTED;
    }

    private static synchronized boolean start(File file, String charsetName, int commandsPerSecond,
                                              PluginContext context) {
        if (running || file == null || !file.isFile() || !file.canRead()) return false;
        if (!isInsideUserFiles(file)) return false;
        if (context == null || context.engineState() != 3) return false;
        running = true;
        CANCEL.set(false);
        sentLines = 0;
        totalLines = 0;
        status = "正在读取命令文件…";
        final int rate = Math.max(1, Math.min(1000, commandsPerSecond));
        final String encoding = charsetName == null || charsetName.trim().isEmpty()
                ? "AUTO" : charsetName.trim();
        WORKER.execute(() -> sendLines(file, encoding, rate));
        return true;
    }

    public static synchronized void cancel() {
        CANCEL.set(true);
        if (running) status = "正在取消…";
    }

    public static boolean isRunning() {
        return running;
    }

    public static String status() {
        return status;
    }

    public static long sentLines() {
        return sentLines;
    }

    private static void sendLines(File file, String encoding, int commandsPerSecond) {
        long lineNumber = 0;
        long sent = 0;
        final PluginContext context = CONTEXT;
        final long startedAt = System.nanoTime();
        final long intervalNanos = 1_000_000_000L / Math.max(1, commandsPerSecond);
        try {
            totalLines = countCommands(file, encoding);
            long nextAt = startedAt;
            try (PushbackInputStream input = new PushbackInputStream(new FileInputStream(file), 4)) {
                Charset charset = chooseCharset(input, encoding);
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(input,
                        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT)), 64 * 1024)) {
                    String line;
                    while ((line = readBoundedLine(reader, MAX_LINE_CHARS)) != null) {
                        lineNumber++;
                        if (CANCEL.get()) {
                            finishStatus("已取消；已发送 " + sent + " 条命令。", sent, progress(sent),
                                    speed(sent, startedAt), lineNumber, false);
                            return;
                        }
                        String command = line.trim();
                        if (command.startsWith("\uFEFF")) command = command.substring(1).trim();
                        if (command.isEmpty() || command.startsWith("#")) continue;
                        if (command.startsWith("/")) command = command.substring(1).trim();
                        int byteLength = command.getBytes(StandardCharsets.UTF_8).length;
                        if (byteLength == 0) continue;
                        if (byteLength > MAX_COMMAND_UTF8_BYTES) {
                            finishStatus("第 " + lineNumber + " 行超过 32 KiB 原生命令限制，已停止。",
                                    sent, progress(sent), speed(sent, startedAt), lineNumber, false);
                            return;
                        }
                        long now = System.nanoTime();
                        long waitNanos = nextAt - now;
                        if (waitNanos > 0) {
                            try {
                                Thread.sleep(waitNanos / 1_000_000L, (int) (waitNanos % 1_000_000L));
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                finishStatus("任务已中断；已发送 " + sent + " 条命令。", sent,
                                        progress(sent), speed(sent, startedAt), lineNumber, false);
                                return;
                            }
                        }
                        nextAt += intervalNanos;
                        if (CANCEL.get()) {
                            finishStatus("已取消；已发送 " + sent + " 条命令。", sent, progress(sent),
                                    speed(sent, startedAt), lineNumber, false);
                            return;
                        }
                        if (context == null || !context.sendCommand(command)) {
                            finishStatus("第 " + lineNumber + " 行未进入引擎队列；已发送 " + sent + " 条命令。",
                                    sent, progress(sent), speed(sent, startedAt), lineNumber, false);
                            return;
                        }
                        sent++;
                        sentLines = sent;
                        if (sent == 1 || sent % 10 == 0) {
                            status = statusPayload(progress(sent), speed(sent, startedAt),
                                    "已发送 " + sent + (totalLines > 0 ? "/" + totalLines : "") + " 条命令");
                        }
                    }
                }
            }
            int progress = progress(sent);
            finishStatus("发送完成：" + sent + " 条命令。", sent, progress, speed(sent, startedAt),
                    lineNumber, true);
        } catch (Exception error) {
            finishStatus("读取/发送失败（第 " + Math.max(1, lineNumber) + " 行）：" + error.getMessage(),
                    sent, progress(sent), speed(sent, startedAt), lineNumber, false);
        }
    }

    private static long countCommands(File file, String encoding) {
        long count = 0;
        try (PushbackInputStream input = new PushbackInputStream(new FileInputStream(file), 4)) {
            Charset charset = chooseCharset(input, encoding);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input,
                    charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)), 64 * 1024)) {
                String line;
                while ((line = readBoundedLine(reader, MAX_LINE_CHARS)) != null) {
                    String command = line.trim();
                    if (command.startsWith("\uFEFF")) command = command.substring(1).trim();
                    if (command.isEmpty() || command.startsWith("#")) continue;
                    if (command.startsWith("/")) command = command.substring(1).trim();
                    if (!command.isEmpty()) count++;
                }
            }
        } catch (Exception ignored) {
            return 0;
        }
        return count;
    }

    private static int progress(long sent) {
        long total = totalLines;
        if (total <= 0) return 0;
        return (int) Math.max(0, Math.min(100, sent * 100L / total));
    }

    private static double speed(long sent, long startedAtNanos) {
        long elapsed = System.nanoTime() - startedAtNanos;
        if (elapsed <= 0 || sent <= 0) return 0.0;
        return sent * 1_000_000_000.0 / elapsed;
    }

    private static String statusPayload(int progress, double commandsPerSecond, String text) {
        return String.format(Locale.ROOT, "GGBOND_STATUS|progress=%d|speed=%.1f|text=%s",
                progress, commandsPerSecond, text == null ? "" : text);
    }

    private static synchronized void finishStatus(String message, long sent, int progress,
                                                  double commandsPerSecond, long line,
                                                  boolean success) {
        if (success && CANCEL.get()) {
            message = "已取消；已发送 " + sent + " 条命令。";
            success = false;
        }
        running = false;
        status = statusPayload(progress, commandsPerSecond, message);
        CANCEL.set(false);
    }

    private static String readBoundedLine(BufferedReader reader, int maxChars) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        boolean sawAny = false;
        while ((c = reader.read()) != -1) {
            sawAny = true;
            if (c == '\n') break;
            if (c != '\r') line.append((char) c);
            if (line.length() > maxChars) {
                throw new IOException("单行过长（超过 " + maxChars + " 个字符）");
            }
        }
        return !sawAny && line.length() == 0 ? null : line.toString();
    }

    private static Charset chooseCharset(PushbackInputStream input, String requested)
            throws IOException {
        byte[] prefix = new byte[3];
        int count = 0;
        while (count < prefix.length) {
            int n = input.read(prefix, count, prefix.length - count);
            if (n < 0) break;
            count += n;
        }
        int bomBytes = 0;
        Charset charset = null;
        if (count >= 3 && (prefix[0] & 255) == 0xef && (prefix[1] & 255) == 0xbb
                && (prefix[2] & 255) == 0xbf) {
            charset = StandardCharsets.UTF_8;
            bomBytes = 3;
        } else if (count >= 2 && (prefix[0] & 255) == 0xff && (prefix[1] & 255) == 0xfe) {
            charset = StandardCharsets.UTF_16LE;
            bomBytes = 2;
        } else if (count >= 2 && (prefix[0] & 255) == 0xfe && (prefix[1] & 255) == 0xff) {
            charset = StandardCharsets.UTF_16BE;
            bomBytes = 2;
        }
        if (count > bomBytes) {
            input.unread(prefix, bomBytes, count - bomBytes);
        } else if (bomBytes == 0) {
            input.unread(prefix, 0, count);
        }
        if (charset == null) {
            if ("AUTO".equalsIgnoreCase(requested) || "UTF-8".equalsIgnoreCase(requested)) {
                charset = StandardCharsets.UTF_8;
            } else {
                charset = Charset.forName(requested);
            }
        }
        return charset;
    }

    private static boolean isInsideUserFiles(File file) {
        try {
            File current = file;
            while (current != null && !"user-files".equals(current.getName())) {
                current = current.getParentFile();
            }
            if (current == null) return false;
            File canonicalRoot = current.getCanonicalFile();
            return isWithin(canonicalRoot, file) && file.isFile();
        } catch (IOException error) {
            return false;
        }
    }

    private static File safeUserFile(File filesDirectory, String relative) {
        if (filesDirectory == null || relative == null || relative.trim().isEmpty()) return null;
        try {
            File root = new File(filesDirectory, "user-files").getCanonicalFile();
            File candidate = new File(root, relative);
            return isWithin(root, candidate) && candidate.isFile() ? candidate : null;
        } catch (IOException error) {
            return null;
        }
    }

    /** Canonical path prefix check, replacing the built-in PrivateFiles helper. */
    private static boolean isWithin(File parent, File child) {
        if (parent == null || child == null) return false;
        try {
            String parentPath = parent.getCanonicalPath();
            String childPath = child.getCanonicalPath();
            if (childPath.equals(parentPath)) return true;
            String prefix = parentPath.endsWith(File.separator)
                    ? parentPath : parentPath + File.separator;
            return childPath.startsWith(prefix);
        } catch (IOException error) {
            return false;
        }
    }

    private static String normalizeCharset(String charsetName) {
        String trimmed = charsetName == null ? "" : charsetName.trim();
        if (trimmed.isEmpty() || "AUTO".equalsIgnoreCase(trimmed)) return "AUTO";
        try {
            Charset.forName(trimmed);
            return trimmed;
        } catch (Exception error) {
            return null;
        }
    }

    private static int parseRate(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) return 100;
        try {
            long value = Long.parseLong(trimmed);
            return (int) Math.max(1L, Math.min(1000L, value));
        } catch (NumberFormatException error) {
            return 100;
        }
    }


}
