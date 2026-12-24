package com.ggbond.plugins.music;

import com.ggbond.launcher.LauncherPlugin;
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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** External Standard MIDI File player implemented without javax.sound.midi. */
public final class MidiMusicPlugin implements LauncherPlugin, LauncherPluginUi {
    public enum Mode { SEQUENCE, RANDOM, SINGLE_LOOP }

    private static final int MAX_MIDI_BYTES = 32 * 1024 * 1024;
    private static final int MAX_EVENTS = 120000;
    private static final long MAX_DURATION_MICROS = 4L * 60L * 60L * 1000000L;
    private static final Pattern SOUND_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final String STARTED = "已开始播放…";

    private static final ExecutorService PLAYER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ggbond-midi-player");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean STOP = new AtomicBoolean(false);
    private static final PluginUiDescriptor DESCRIPTOR = buildDescriptor();

    private static volatile PluginContext CONTEXT;
    private static volatile boolean playing;
    private static volatile String status = "就绪";

    @Override
    public String id() {
        return "ggbond.midi_music";
    }

    @Override
    public String[] subscriptions() {
        return new String[] { "ggbond.music.play", "ggbond.music.stop" };
    }

    @Override
    public void onEvent(NativeEvent event, PluginContext context) {
        if (event == null) return;
        if (context != null) CONTEXT = context;
        if ("ggbond.music.stop".equals(event.name())) {
            stop();
            return;
        }
        if (!"ggbond.music.play".equals(event.name())) return;
        try {
            PluginContext active = CONTEXT;
            JSONObject payload = new JSONObject(event.payloadJson());
            JSONArray files = payload.optJSONArray("files");
            ArrayList<File> tracks = new ArrayList<>();
            if (files != null && active != null) {
                for (int i = 0; i < files.length(); i++) {
                    File file = safeUserFile(active.filesDirectory(), files.optString(i, ""));
                    if (file != null) tracks.add(file);
                }
            }
            String mode = payload.optString("mode", "SEQUENCE");
            String sound = payload.optString("sound", "note.harp");
            String result = begin(tracks, parseMode(mode), sound);
            if (!STARTED.equals(result) && !"正在播放。".equals(result) && !playing) {
                status = result;
            }
        } catch (Exception error) {
            status = "音乐任务参数无效：" + error.getMessage();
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
        if ("play".equals(actionId)) {
            if (playing) return "正在播放。";
            PluginContext active = CONTEXT;
            if (active == null) return "插件上下文不可用。";
            if (active.engineState() != 3) return "游戏未启动。";
            List<File> tracks = parseTrackList(active.filesDirectory(),
                    values == null ? null : values.get("files"));
            String mode = values == null ? null : values.get("mode");
            String sound = values == null ? null : values.get("sound");
            return begin(tracks, parseMode(mode), sound);
        }
        if ("stop".equals(actionId)) {
            if (playing) {
                stop();
                return "正在停止播放…";
            }
            return "当前没有正在播放的音乐。";
        }
        return "未知操作。";
    }

    @Override
    public String uiStatus() {
        return status;
    }

    private static PluginUiDescriptor buildDescriptor() {
        List<PluginUiField> playFields = Arrays.asList(
                new PluginUiField("files", "MIDI 文件（可多选）", "可选择多个 .mid 文件",
                        "files", "", true, null),
                new PluginUiField("mode", "播放模式",
                        "SEQUENCE 顺序 / RANDOM 随机 / SINGLE_LOOP 单曲循环",
                        "select", "SEQUENCE", false,
                        Arrays.asList("SEQUENCE", "RANDOM", "SINGLE_LOOP")),
                new PluginUiField("sound", "音效 ID", "如 note.harp / block.note_block.harp",
                        "text", "note.harp", false, null));
        List<PluginUiAction> actions = Arrays.asList(
                new PluginUiAction("play", "播放 MIDI", "", playFields),
                new PluginUiAction("stop", "停止播放", "", null));
        return new PluginUiDescriptor("音乐播放", "解析 MIDI 文件并通过 playsound 播放。", actions);
    }

    private static List<File> parseTrackList(File filesDirectory, String filesValue) {
        ArrayList<File> tracks = new ArrayList<>();
        if (filesDirectory == null || filesValue == null) return tracks;
        String[] lines = filesValue.split("\\r?\\n");
        for (String line : lines) {
            if (line == null) continue;
            String relative = line.trim();
            if (relative.isEmpty()) continue;
            File file = safeUserFile(filesDirectory, relative);
            if (file != null) tracks.add(file);
        }
        return tracks;
    }

    /** Validates the request and queues the player. Returns a user-facing result. */
    private static synchronized String begin(List<File> tracks, Mode mode, String soundValue) {
        if (playing) return "正在播放。";
        PluginContext context = CONTEXT;
        if (context == null) return "插件上下文不可用。";
        if (context.engineState() != 3) return "游戏未启动。";
        ArrayList<File> checked = new ArrayList<>();
        if (tracks != null) {
            for (File file : tracks) {
                if (file != null && file.isFile() && file.canRead()
                        && isInsideUserFiles(file)) {
                    checked.add(file);
                }
            }
        }
        if (checked.isEmpty()) return "没有可播放的 MIDI 文件。";
        String sound = normalizeSound(soundValue);
        if (sound == null) return "音效 ID 无效。";
        playing = true;
        STOP.set(false);
        status = "正在解析 MIDI…";
        final Mode selectedMode = mode == null ? Mode.SEQUENCE : mode;
        final String selectedSound = sound;
        final List<File> selectedFiles = checked;
        final PluginContext selectedContext = context;
        PLAYER.execute(() -> play(selectedFiles, selectedMode, selectedSound, selectedContext));
        return STARTED;
    }

    private static void stop() {
        STOP.set(true);
        if (playing) status = "正在停止播放…";
    }

    public static boolean isPlaying() {
        return playing;
    }

    public static String status() {
        return status;
    }

    private static void play(List<File> files, Mode mode, String sound,
                             PluginContext context) {
        Random random = new Random();
        int index = 0;
        long cycle = 0;
        try {
            while (!STOP.get()) {
                File file = files.get(index);
                List<NoteEvent> notes = MidiParser.parse(file);
                if (notes.isEmpty()) {
                    throw new IOException("MIDI 没有可播放的 Note On 事件：" + file.getName());
                }
                long startedAt = System.nanoTime();
                update("正在播放：" + file.getName());
                for (int i = 0; i < notes.size(); i++) {
                    if (STOP.get()) break;
                    NoteEvent note = notes.get(i);
                    sleepUntil(startedAt + note.timeMicros * 1000L);
                    if (STOP.get()) break;
                    if (context.engineState() != 3) {
                        STOP.set(true);
                        update("游戏连接已停止，音乐播放结束。");
                        break;
                    }
                    double pitch = Math.pow(2.0, (note.note - 60) / 12.0);
                    String command = "playsound " + sound + " @a ~ ~ ~ 1 "
                            + String.format(Locale.ROOT, "%.5f", pitch) + " 0";
                    if (!context.sendCommand(command)) {
                        STOP.set(true);
                        update("第 " + (i + 1) + " 个音符未进入命令队列。");
                        break;
                    }
                    if (i == 0 || (i + 1) % 64 == 0) {
                        update("播放中：" + file.getName());
                    }
                }
                if (STOP.get()) break;
                cycle++;
                if (mode == Mode.SEQUENCE && index + 1 >= files.size()) break;
                if (mode == Mode.RANDOM) {
                    int next = files.size() <= 1 ? 0 : random.nextInt(files.size() - 1);
                    if (files.size() > 1 && next >= index) next++;
                    index = next;
                } else if (mode == Mode.SEQUENCE) {
                    index = (index + 1) % files.size();
                } else {
                    index = 0;
                }
                if (cycle > 100000) throw new IOException("循环次数超过保护上限");
            }
            update(STOP.get() ? "播放已停止。" : "播放队列已完成。");
        } catch (Exception error) {
            update("MIDI 播放失败：" + error.getMessage());
        } finally {
            playing = false;
            STOP.set(false);
        }
    }

    private static void sleepUntil(long targetNanos) throws InterruptedException {
        while (!STOP.get()) {
            long remaining = targetNanos - System.nanoTime();
            if (remaining <= 0) return;
            long millis = remaining / 1000000L;
            int nanos = (int) (remaining % 1000000L);
            if (millis > 0) {
                Thread.sleep(Math.min(millis, 250L));
            } else {
                Thread.sleep(0L, nanos);
            }
        }
    }

    private static Mode parseMode(String mode) {
        if (mode == null) return Mode.SEQUENCE;
        try {
            return Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (Exception ignored) {
            return Mode.SEQUENCE;
        }
    }

    private static String normalizeSound(String soundValue) {
        String sound = soundValue == null ? "" : soundValue.trim();
        if (sound.isEmpty()) sound = "note.harp";
        return SOUND_ID.matcher(sound).matches() ? sound : null;
    }

    private static boolean isInsideUserFiles(File file) {
        try {
            File root = file;
            while (root != null && !"user-files".equals(root.getName())) {
                root = root.getParentFile();
            }
            return root != null && isWithin(root.getCanonicalFile(), file) && file.isFile();
        } catch (IOException error) {
            return false;
        }
    }

    private static File safeUserFile(File filesDirectory, String relative) {
        if (filesDirectory == null || relative == null || relative.trim().isEmpty()) return null;
        try {
            File root = new File(filesDirectory, "user-files").getCanonicalFile();
            File file = new File(root, relative);
            return isWithin(root, file) && file.isFile() ? file : null;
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

    private static void update(String message) {
        status = message;
    }

    private static final class NoteEvent {
        final long timeMicros;
        final int note;

        NoteEvent(long timeMicros, int note) {
            this.timeMicros = timeMicros;
            this.note = note;
        }
    }

    private static final class RawEvent {
        final long tick;
        final long order;
        final int tempo;
        final int note;

        RawEvent(long tick, long order, int tempo, int note) {
            this.tick = tick;
            this.order = order;
            this.tempo = tempo;
            this.note = note;
        }
    }

    /** Minimal SMF parser: PPQ timing, tempo meta events, running status and Note On. */
    private static final class MidiParser {
        static List<NoteEvent> parse(File file) throws IOException {
            if (file.length() <= 0 || file.length() > MAX_MIDI_BYTES) {
                throw new IOException("MIDI 文件需小于 32 MiB");
            }
            byte[] data = new byte[(int) file.length()];
            try (FileInputStream input = new FileInputStream(file)) {
                int offset = 0;
                while (offset < data.length) {
                    int count = input.read(data, offset, data.length - offset);
                    if (count < 0) throw new IOException("MIDI 文件读取不完整");
                    offset += count;
                }
            }
            Cursor cursor = new Cursor(data);
            if (!"MThd".equals(cursor.ascii(4))) {
                throw new IOException("不是标准 MIDI 文件");
            }
            long headerLength = cursor.u32();
            if (headerLength < 6 || headerLength > cursor.remaining()) {
                throw new IOException("MIDI header 无效");
            }
            int format = cursor.u16();
            if (format > 1) {
                throw new IOException("暂不支持 MIDI format 2 分轨序列");
            }
            int trackCount = cursor.u16();
            int division = cursor.u16();
            if ((division & 0x8000) != 0 || division == 0) {
                throw new IOException("暂不支持 SMPTE/无效时间刻度");
            }
            cursor.skip((int) headerLength - 6);

            ArrayList<RawEvent> raw = new ArrayList<>();
            long order = 0;
            for (int track = 0; track < trackCount; track++) {
                if (!"MTrk".equals(cursor.ascii(4))) {
                    throw new IOException("MIDI track header 无效");
                }
                long length = cursor.u32();
                if (length > cursor.remaining()) {
                    throw new IOException("MIDI track 长度超出文件");
                }
                int end = cursor.position() + (int) length;
                cursor.setLimit(end);
                long tick = 0;
                int runningStatus = 0;
                while (cursor.position() < end) {
                    tick += cursor.variable();
                    int peek = cursor.peek() & 255;
                    int eventStatus;
                    int firstData = -1;
                    if (peek < 0x80) {
                        if (runningStatus == 0) {
                            throw new IOException("MIDI running status 无效");
                        }
                        eventStatus = runningStatus;
                        firstData = cursor.u8();
                    } else {
                        eventStatus = cursor.u8();
                        if (eventStatus >= 0x80 && eventStatus <= 0xef) {
                            runningStatus = eventStatus;
                        }
                    }
                    if (eventStatus == 0xff) {
                        int metaType = cursor.u8();
                        int metaLength = cursor.variable();
                        if (metaLength > cursor.remaining()) {
                            throw new IOException("MIDI meta event 超出文件");
                        }
                        if (metaType == 0x51 && metaLength == 3) {
                            int tempo = (cursor.u8() << 16) | (cursor.u8() << 8) | cursor.u8();
                            if (tempo > 0) raw.add(new RawEvent(tick, order++, tempo, -1));
                        } else {
                            cursor.skip(metaLength);
                        }
                        if (raw.size() > MAX_EVENTS) {
                            throw new IOException("MIDI 音符/tempo 事件过多");
                        }
                        continue;
                    }
                    if (eventStatus == 0xf0 || eventStatus == 0xf7) {
                        int size = cursor.variable();
                        if (size > cursor.remaining()) {
                            throw new IOException("MIDI sysex 超出文件");
                        }
                        cursor.skip(size);
                        runningStatus = 0;
                        continue;
                    }
                    if (eventStatus >= 0xf0) {
                        throw new IOException("不支持的 MIDI 系统事件");
                    }
                    int type = eventStatus & 0xf0;
                    int data1 = firstData >= 0 ? firstData : cursor.u8();
                    int data2 = (type == 0xc0 || type == 0xd0) ? 0 : cursor.u8();
                    if (type == 0x90 && data2 > 0) {
                        raw.add(new RawEvent(tick, order++, 0, data1));
                    }
                    if (raw.size() > MAX_EVENTS) {
                        throw new IOException("MIDI 音符/tempo 事件过多");
                    }
                }
                if (cursor.position() != end) {
                    throw new IOException("MIDI track 解析偏移无效");
                }
                cursor.setLimit(data.length);
            }
            Collections.sort(raw, new Comparator<RawEvent>() {
                @Override
                public int compare(RawEvent left, RawEvent right) {
                    if (left.tick != right.tick) {
                        return left.tick < right.tick ? -1 : 1;
                    }
                    int leftGroup = left.tempo > 0 ? 0 : 1;
                    int rightGroup = right.tempo > 0 ? 0 : 1;
                    if (leftGroup != rightGroup) return leftGroup < rightGroup ? -1 : 1;
                    if (left.order != right.order) {
                        return left.order < right.order ? -1 : 1;
                    }
                    return 0;
                }
            });
            ArrayList<NoteEvent> notes = new ArrayList<>();
            long currentTick = 0;
            double currentMicros = 0;
            int tempo = 500000;
            for (RawEvent event : raw) {
                long delta = event.tick - currentTick;
                currentMicros += (double) delta * tempo / division;
                currentTick = event.tick;
                if (event.tempo > 0) {
                    tempo = event.tempo;
                } else if (event.note >= 0) {
                    if (currentMicros > MAX_DURATION_MICROS) {
                        throw new IOException("MIDI 长度超过四小时保护上限");
                    }
                    notes.add(new NoteEvent((long) currentMicros, event.note));
                }
            }
            return notes;
        }
    }

    private static final class Cursor {
        final byte[] data;
        int position;
        int limit;

        Cursor(byte[] data) {
            this.data = data;
            this.limit = data.length;
        }

        int position() {
            return position;
        }

        int remaining() {
            return limit - position;
        }

        void setLimit(int value) throws IOException {
            if (value < position || value > data.length) {
                throw new IOException("MIDI track boundary invalid");
            }
            limit = value;
        }

        int peek() throws IOException {
            require(1);
            return data[position];
        }

        int u8() throws IOException {
            require(1);
            return data[position++] & 255;
        }

        int u16() throws IOException {
            return (u8() << 8) | u8();
        }

        long u32() throws IOException {
            return ((long) u16() << 16) | u16();
        }

        String ascii(int length) throws IOException {
            require(length);
            String value = new String(data, position, length, StandardCharsets.US_ASCII);
            position += length;
            return value;
        }

        int variable() throws IOException {
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int next = u8();
                value = (value << 7) | (next & 0x7f);
                if ((next & 0x80) == 0) return value;
            }
            throw new IOException("MIDI variable-length quantity 超过四字节");
        }

        void skip(int count) throws IOException {
            require(count);
            position += count;
        }

        void require(int count) throws IOException {
            if (count < 0 || count > remaining()) {
                throw new IOException("MIDI 数据截断");
            }
        }
    }
}
