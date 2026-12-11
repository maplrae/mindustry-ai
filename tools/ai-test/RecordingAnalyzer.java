import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.InflaterInputStream;

/**
 * 0.4.7 离线回放分析：不启动 Mindustry 进程。
 *
 * 输入：
 *   1. 录制模组（D:\xiaorui\mindustry\mindustry-recorder）的 *.jsonl；
 *   2. 存档（D:\xiaorui\mindustry\saves）的 *.msav。
 *
 * 用途：
 *   - 看清真实录制里“先造什么、造了多少、资源怎么涨、打了多久”；
 *   - 用同一套指标对照内置 AI 的建造顺序，决定下一版该补什么；
 *   - 存档只做只读解析（zlib + MSAV 头 + 规则串），不会改动任何文件。
 *
 * 由 analyze-recordings.ps1 编译执行；纯 JDK，无第三方依赖。
 */
public final class RecordingAnalyzer {

    private static final String[] CURVE_ITEMS = {"copper", "lead", "graphite", "silicon", "coal", "titanium"};

    private static final String[] TURRETS = {
            "duo", "scatter", "arc", "lancer", "wave", "fuse", "cyclone", "spectre",
            "meltdown", "breach", "diffuse", "titan", "disperse", "afflict", "malign"
    };
    private static final String[] DRILLS = {
            "mechanical-drill", "pneumatic-drill", "laser-drill", "blast-drill",
            "water-extractor", "cultivator", "oil-extractor"
    };
    private static final String[] POWER = {
            "combustion-generator", "steam-generator", "solar-panel", "thorium-reactor",
            "differential-generator", "impact-reactor", "battery", "power-node",
            "large-power-node", "power-source"
    };

    private static int totalRecordings;
    private static int totalSaves;

    private RecordingAnalyzer() {
    }

    public static void main(String[] args) throws Exception {
        Path recordings = Paths.get(args.length > 0 ? args[0]
                : "D:\\xiaorui\\mindustry\\mindustry-recorder");
        Path saves = Paths.get(args.length > 1 ? args[1]
                : "D:\\xiaorui\\mindustry\\saves");

        System.out.println("== Mindustry AI 0.4.7 录制与存档离线分析（不启动游戏进程）==");
        System.out.println("录制目录：" + recordings);
        System.out.println("存档目录：" + saves);

        if (Files.isDirectory(recordings)) {
            analyzeRecordings(recordings);
        } else {
            System.out.println("录制目录不存在，跳过：" + recordings);
        }

        if (Files.isDirectory(saves)) {
            analyzeSaves(saves);
        } else {
            System.out.println("存档目录不存在，跳过：" + saves);
        }

        System.out.println();
        System.out.println("结论汇总：");
        System.out.println("  - 共分析 " + totalRecordings + " 份录制、" + totalSaves + " 份存档。");
        System.out.println("  - 录制直接反映真实对局的建造顺序与资源曲线，用来校准 SimpleBrain 的阶段表。");
        System.out.println("  - 存档只读解析成功，可用于双方托管复测；本工具不会修改录制或存档。");
    }

    // ---------------- 录制 ----------------

    private static void analyzeRecordings(Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path file : stream) {
                files.add(file);
            }
        }
        files.sort(Comparator.comparing(path -> path.getFileName().toString()));

        for (Path file : files) {
            if (Files.size(file) < 2048) {
                System.out.println();
                System.out.println("=== " + file.getFileName() + "（" + Files.size(file) + " 字节，样本太小，跳过） ===");
                continue;
            }
            try {
                analyzeRecording(file);
                totalRecordings++;
            } catch (IOException error) {
                System.out.println("  读取失败：" + error.getMessage());
            }
        }
    }

    private static void analyzeRecording(Path file) throws IOException {
        Session session = new Session();
        Map<String, Integer> types = new LinkedHashMap<>();
        Map<String, Integer> blocks = new LinkedHashMap<>();
        Map<String, Integer> blockTeams = new LinkedHashMap<>();
        List<Place> places = new ArrayList<>();
        List<Snapshot> snapshots = new ArrayList<>();

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                Map<String, Object> event = Json.parseObject(line);
                if (event == null) {
                    continue;
                }

                String type = text(event, "type");
                if (type == null) {
                    continue;
                }
                types.merge(type, 1, Integer::sum);

                int tick = number(event, "tick");
                session.firstTick = Math.min(session.firstTick, tick);
                session.lastTick = Math.max(session.lastTick, tick);

                switch (type) {
                    case "session_start" -> {
                        session.map = text(event, "map");
                        session.mode = text(event, "mode");
                        session.team = text(event, "team");
                        session.width = number(event, "width");
                        session.height = number(event, "height");
                        session.pvp = bool(event, "pvp");
                        session.attackMode = bool(event, "attackMode");
                        session.waves = bool(event, "waves");
                    }
                    case "block_place", "block_break" -> {
                        String block = text(event, "block");
                        if (block == null) {
                            continue;
                        }
                        if ("block_place".equals(type)) {
                            blocks.merge(block, 1, Integer::sum);
                            String team = text(event, "team");
                            blockTeams.merge(team == null ? "?" : team, 1, Integer::sum);
                            places.add(new Place(tick, block, team == null ? "?" : team,
                                    number(event, "x"), number(event, "y")));
                        }
                    }
                    case "snapshot" -> {
                        Map<String, Object> items = object(event, "items");
                        Snapshot snapshot = new Snapshot(tick);
                        if (items != null) {
                            for (String item : CURVE_ITEMS) {
                                snapshot.items.put(item, number(items, item));
                            }
                        }
                        snapshot.units = number(event, "units");
                        snapshot.cores = number(event, "cores");
                        snapshot.enemies = number(event, "enemies");
                        snapshot.playerX = number(event, "playerX");
                        snapshot.playerY = number(event, "playerY");
                        snapshots.add(snapshot);
                    }
                    case "wave_start" -> session.wavesSeen++;
                    case "game_over" -> {
                        session.winner = text(event, "winner");
                        session.playerWon = bool(event, "playerWon");
                        session.unitsCreated = number(event, "unitsCreated");
                    }
                    case "session_end" -> {
                        session.endReason = text(event, "reason");
                        session.durationMs = number(event, "durationMs");
                        session.built = number(event, "buildingsBuilt");
                        session.destroyed = number(event, "buildingsDestroyed");
                        session.unitsCreated = number(event, "unitsCreated");
                    }
                    default -> {
                    }
                }
            }
        }

        System.out.println();
        System.out.println("=== " + file.getFileName() + "（" + Files.size(file) + " 字节） ===");
        System.out.printf(Locale.ROOT, "地图 %s · %s · %dx%d · 玩家队 %s · pvp %s · attackMode %s%n",
                session.map, session.mode, session.width, session.height, session.team,
                session.pvp, session.attackMode);

        if (session.lastTick > 0) {
            double minutes = session.lastTick / 60.0 / 60.0;
            System.out.printf(Locale.ROOT, "tick %d → %d（约 %.1f 分钟）%n",
                    session.firstTick, session.lastTick, minutes);
        }
        if (session.durationMs > 0) {
            System.out.printf(Locale.ROOT, "录制时长 %.1f 分钟 · 结束时建 %d 台、拆 %d 台、出兵 %d · 原因 %s%n",
                    session.durationMs / 60000.0, session.built, session.destroyed,
                    session.unitsCreated, session.endReason);
        }

        System.out.println("事件：" + joinCounts(types));

        if (!blocks.isEmpty()) {
            System.out.println("建造（记录 " + places.size() + " 次放置，"
                    + blocks.size() + " 种建筑）：" + joinTop(blocks, 10));
            System.out.println("队伍分布：" + joinCounts(blockTeams));
            System.out.println("首次建造顺序：" + firstOrder(places, 12));
            printPlacementSpread(places);
            System.out.println("分类：炮塔 " + sum(blocks, TURRETS)
                    + " · 钻头/抽水 " + sum(blocks, DRILLS)
                    + " · 电力 " + sum(blocks, POWER));
        }

        printCurves(snapshots, session.lastTick);
        printRecordingConclusion(session, blocks, places, snapshots);
    }

    private static void printPlacementSpread(List<Place> places) {
        Map<String, Place> origins = new LinkedHashMap<>();
        Map<String, double[]> spreads = new LinkedHashMap<>();

        for (Place place : places) {
            Place origin = origins.computeIfAbsent(place.team, key -> place);
            double dx = place.x - origin.x;
            double dy = place.y - origin.y;
            double distance = Math.sqrt(dx * dx + dy * dy);

            double[] spread = spreads.computeIfAbsent(place.team, key -> new double[3]);
            spread[0] += distance;
            spread[1] = Math.max(spread[1], distance);
            spread[2]++;
        }

        StringBuilder out = new StringBuilder();
        spreads.forEach((team, spread) -> {
            if (out.length() > 0) {
                out.append(" · ");
            }
            out.append(team).append(" 平均 ")
                    .append(String.format(Locale.ROOT, "%.1f", spread[0] / spread[2]))
                    .append(" 格、最远 ")
                    .append(String.format(Locale.ROOT, "%.1f", spread[1]))
                    .append(" 格");
        });
        if (out.length() > 0) {
            System.out.println("放置范围（以各队首个放置点为原点）：" + out);
        }
    }

    private static void printCurves(List<Snapshot> snapshots, int lastTick) {
        if (snapshots.isEmpty() || lastTick <= 0) {
            return;
        }

        System.out.println("资源曲线（tick → 铜/铅/石墨/硅/煤/钛 · 单位/核心/敌人）：");
        double[] fractions = {0.25, 0.50, 0.75, 1.0};
        for (double fraction : fractions) {
            int target = (int) Math.round(lastTick * fraction);
            Snapshot nearest = nearest(snapshots, target);
            StringBuilder items = new StringBuilder();
            for (String item : CURVE_ITEMS) {
                items.append(items.length() == 0 ? "" : "/").append(nearest.items.getOrDefault(item, 0));
            }
            System.out.printf(Locale.ROOT, "  %3d%% tick %6d → %s · %d/%d/%d%n",
                    Math.round(fraction * 100), nearest.tick, items,
                    nearest.units, nearest.cores, nearest.enemies);
        }
    }

    private static Snapshot nearest(List<Snapshot> snapshots, int tick) {
        Snapshot best = snapshots.get(0);
        for (Snapshot snapshot : snapshots) {
            if (Math.abs(snapshot.tick - tick) < Math.abs(best.tick - tick)) {
                best = snapshot;
            }
        }
        return best;
    }

    private static void printRecordingConclusion(Session session, Map<String, Integer> blocks,
                                                 List<Place> places, List<Snapshot> snapshots) {
        if (places.isEmpty() || snapshots.isEmpty()) {
            return;
        }

        double minutes = Math.max(1.0, session.lastTick / 60.0 / 60.0);
        double perMinute = places.size() / minutes;
        Snapshot first = snapshots.get(0);
        Snapshot last = snapshots.get(snapshots.size() - 1);

        StringBuilder out = new StringBuilder();
        out.append(String.format(Locale.ROOT, "真实对局每分钟放置 %.1f 台建筑", perMinute));

        if (first.items.getOrDefault("copper", 0) < last.items.getOrDefault("copper", 0)) {
            out.append("，铜库存整体上升");
        } else {
            out.append("，铜库存没有净增长（材料基本被建造吃掉）");
        }

        int turrets = sum(blocks, TURRETS);
        int drills = sum(blocks, DRILLS);
        out.append("；炮塔 ").append(turrets).append(" 台、钻头 ").append(drills).append(" 台");
        if (turrets > drills) {
            out.append("，防御投入高于采矿");
        } else {
            out.append("，采矿投入不低于防御");
        }

        out.append("；单位 ").append(first.units).append(" → ").append(last.units)
                .append("，敌人 ").append(first.enemies).append(" → ").append(last.enemies);
        System.out.println("结论：" + out + "。");
    }

    // ---------------- 存档 ----------------

    private static void analyzeSaves(Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.msav")) {
            for (Path file : stream) {
                files.add(file);
            }
        }
        files.sort(Comparator.comparing(path -> path.getFileName().toString()));

        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.contains("backup")) {
                continue;
            }
            try {
                analyzeSave(file);
                totalSaves++;
            } catch (IOException error) {
                System.out.println("  读取失败：" + name + "：" + error.getMessage());
            }
        }

        int backups = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.msav")) {
            for (Path file : stream) {
                if (file.getFileName().toString().contains("backup")) {
                    backups++;
                }
            }
        }
        if (backups > 0) {
            System.out.println("另有 " + backups + " 份自动备份存档未展开。");
        }
    }

    private static void analyzeSave(Path file) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (raw.length < 8) {
            return;
        }

        byte[] inflated;
        try (InputStream in = new InflaterInputStream(Files.newInputStream(file))) {
            inflated = in.readAllBytes();
        }

        int version = -1;
        if (inflated.length >= 8 && ascii(inflated, 0, 4).equals("MSAV")) {
            // MSAV 头用 DataOutputStream 写入，整数是大端。
            version = ((inflated[4] & 0xFF) << 24)
                    | ((inflated[5] & 0xFF) << 16)
                    | ((inflated[6] & 0xFF) << 8)
                    | (inflated[7] & 0xFF);
        }

        String all = ascii(inflated, 0, inflated.length);
        System.out.println();
        System.out.println("=== " + file.getFileName() + "（" + raw.length + " 字节） ===");
        System.out.println("压缩：zlib · MSAV 版本 " + version + " · 解压 " + inflated.length + " 字节");
        System.out.println("规则：" + rulesSnippet(all));
        String stats = saveStats(all);
        if (!stats.isEmpty()) {
            System.out.println("状态：" + stats);
        }
        System.out.println("结论：存档是 " + (all.contains("pvp:true") ? "PvP " : "")
                + (all.contains("attackMode:true") ? "attackMode " : "")
                + "战局，可作为双方托管的复测样本。");
    }

    private static String rulesSnippet(String text) {
        // 存档里的键值用长度前缀的字符串写入，不是 "rules:"，从 teams 开始截取。
        int start = text.indexOf("teams:");
        if (start < 0) {
            start = text.indexOf("rules");
        }
        if (start < 0) {
            return "未找到规则串";
        }
        int end = text.indexOf("objectives:", start);
        int limit = end > start ? Math.min(end + 14, text.length()) : Math.min(start + 320, text.length());
        String snippet = text.substring(start, limit).replace('\n', ' ');
        if (snippet.length() > 320) {
            snippet = snippet.substring(0, 320) + "…";
        }
        return snippet;
    }

    private static String saveStats(String text) {
        String[] keys = {"playtime", "tick", "build", "viewpos"};
        StringBuilder out = new StringBuilder();
        for (String key : keys) {
            int index = text.indexOf(key);
            if (index < 0) {
                continue;
            }
            String tail = text.substring(index + key.length(), Math.min(text.length(), index + key.length() + 40));
            String value = firstValue(tail);
            if (value != null) {
                out.append(out.length() == 0 ? "" : " · ").append(key).append(' ').append(value);
            }
        }
        return out.toString();
    }

    private static String firstValue(String text) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9' || c == '.' || c == '-') {
                value.append(c);
            } else if (value.length() > 0) {
                break;
            }
        }
        return value.length() == 0 ? null : value.toString();
    }

    private static String ascii(byte[] data, int from, int to) {
        StringBuilder out = new StringBuilder(Math.max(0, to - from));
        for (int i = from; i < to; i++) {
            int value = data[i] & 0xFF;
            out.append(value >= 0x20 && value <= 0x7E ? (char) value : '\n');
        }
        return out.toString();
    }

    // ---------------- 工具 ----------------

    private static String joinCounts(Map<String, Integer> counts) {
        StringBuilder out = new StringBuilder();
        counts.forEach((key, value) -> {
            if (out.length() > 0) {
                out.append(" · ");
            }
            out.append(key).append(' ').append(value);
        });
        return out.length() == 0 ? "无" : out.toString();
    }

    private static String joinTop(Map<String, Integer> counts, int limit) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(limit, entries.size()); i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            if (out.length() > 0) {
                out.append(" · ");
            }
            out.append(entry.getKey()).append(' ').append(entry.getValue());
        }
        return out.toString();
    }

    private static String firstOrder(List<Place> places, int limit) {
        LinkedHashMap<String, Integer> first = new LinkedHashMap<>();
        for (Place place : places) {
            first.putIfAbsent(place.block, place.tick);
        }

        StringBuilder out = new StringBuilder();
        int index = 0;
        for (String block : first.keySet()) {
            if (index++ >= limit) {
                break;
            }
            if (out.length() > 0) {
                out.append(" → ");
            }
            out.append(block);
        }
        return out.toString();
    }

    private static int sum(Map<String, Integer> counts, String[] names) {
        int total = 0;
        for (String name : names) {
            total += counts.getOrDefault(name, 0);
        }
        return total;
    }

    private static String text(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value == null ? null : value.toString();
    }

    private static int number(Map<String, Object> object, String key) {
        Object value = object.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return 0;
    }

    private static boolean bool(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof Boolean flag && flag;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    // ---------------- 数据 ----------------

    private static final class Session {
        String map = "?";
        String mode = "?";
        String team = "?";
        int width;
        int height;
        boolean pvp;
        boolean attackMode;
        boolean waves;
        int firstTick = Integer.MAX_VALUE;
        int lastTick;
        int wavesSeen;
        String winner;
        boolean playerWon;
        String endReason = "?";
        long durationMs;
        int built;
        int destroyed;
        int unitsCreated;
    }

    private static final class Place {
        final int tick;
        final String block;
        final String team;
        final int x;
        final int y;

        Place(int tick, String block, String team, int x, int y) {
            this.tick = tick;
            this.block = block;
            this.team = team;
            this.x = x;
            this.y = y;
        }
    }

    private static final class Snapshot {
        final int tick;
        final Map<String, Integer> items = new LinkedHashMap<>();
        int units;
        int cores;
        int enemies;
        int playerX;
        int playerY;

        Snapshot(int tick) {
            this.tick = tick;
        }
    }

    /**
     * 极简 JSON 解析：只处理录制模组写出的扁平对象和 items 子对象，
     * 不引入第三方库，也不追求完整 JSON 规范。
     */
    private static final class Json {
        private final String text;
        private int index;

        private Json(String text) {
            this.text = text;
        }

        static Map<String, Object> parseObject(String line) {
            if (line == null || line.isEmpty()) {
                return null;
            }
            try {
                Json json = new Json(line);
                return json.readObject();
            } catch (RuntimeException error) {
                return null;
            }
        }

        private Map<String, Object> readObject() {
            Map<String, Object> out = new LinkedHashMap<>();
            skipSpace();
            expect('{');

            while (true) {
                skipSpace();
                if (peek() == '}') {
                    index++;
                    return out;
                }

                String key = readString();
                skipSpace();
                expect(':');
                skipSpace();
                out.put(key, readValue());
                skipSpace();
                char next = peek();
                if (next == ',') {
                    index++;
                } else if (next == '}') {
                    index++;
                    return out;
                } else {
                    throw new IllegalStateException("bad object");
                }
            }
        }

        private Object readValue() {
            char c = peek();
            if (c == '"') {
                return readString();
            }
            if (c == '{') {
                return readObject();
            }
            if (c == '[') {
                return skipArray();
            }
            if (text.startsWith("true", index)) {
                index += 4;
                return Boolean.TRUE;
            }
            if (text.startsWith("false", index)) {
                index += 5;
                return Boolean.FALSE;
            }
            if (text.startsWith("null", index)) {
                index += 4;
                return null;
            }
            return readNumber();
        }

        private double readNumber() {
            int start = index;
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E'
                        || c >= '0' && c <= '9') {
                    index++;
                } else {
                    break;
                }
            }
            return Double.parseDouble(text.substring(start, index));
        }

        private String readString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\' && index < text.length()) {
                    char escape = text.charAt(index++);
                    switch (escape) {
                        case 'n' -> out.append('\n');
                        case 't' -> out.append('\t');
                        case 'r' -> out.append('\r');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (index + 4 <= text.length()) {
                                out.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                                index += 4;
                            }
                        }
                        default -> out.append(escape);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalStateException("unterminated string");
        }

        private Object skipArray() {
            expect('[');
            int depth = 1;
            while (index < text.length() && depth > 0) {
                char c = text.charAt(index++);
                if (c == '[') {
                    depth++;
                } else if (c == ']') {
                    depth--;
                }
            }
            return null;
        }

        private void skipSpace() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
        }

        private char peek() {
            if (index >= text.length()) {
                throw new IllegalStateException("eof");
            }
            return text.charAt(index);
        }

        private void expect(char expected) {
            if (peek() != expected) {
                throw new IllegalStateException("expect " + expected);
            }
            index++;
        }
    }
}
