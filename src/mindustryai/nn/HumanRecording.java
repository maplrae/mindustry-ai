package mindustryai.nn;

import mindustryai.llm.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 人类游玩录制解析（0.6.12 人类建造学习）：
 * 读取 mindustry-recorder 写出的 JSONL，只保留建造决策需要的三类事件：
 * session_start（地图/队伍/尺寸）、snapshot（资源/单位/敌人/核心/波次）、block_place（放置建筑）。
 *
 * 纯 Java，不依赖游戏进程；录制里每个 block_place 都带 team，按 session_start 的 team 过滤即得到
 * “该玩家自己放的建筑”（同一局的两份录制分别对应两个队伍/两位玩家，不是重复样本）。
 */
public final class HumanRecording {

    /** 一次世界快照（约 0.1~0.2 秒一条，items 只包含该队伍核心里的物品）。 */
    public record Snapshot(long tick, int wave, Map<String, Integer> items, int units, int enemies,
                           int cores, float playerX, float playerY, String playerUnit, float health) {
        public Snapshot {
            items = items == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(items));
        }

        public int item(String name) {
            Integer value = items.get(name);
            return value == null ? 0 : Math.max(0, value);
        }

        public int totalItems() {
            int total = 0;
            for (int value : items.values()) {
                if (value > 0) {
                    total += value;
                }
            }
            return total;
        }
    }

    /** 一次建筑放置事件。 */
    public record Place(long tick, long timeMs, String block, String team, int x, int y, String builder) {
    }

    private final Path source;
    private final String mapName;
    private final int width;
    private final int height;
    private final String mode;
    private final String team;
    private final boolean pvp;
    private final List<Snapshot> snapshots;
    private final List<Place> places;
    private final int badLines;

    private HumanRecording(Path source, String mapName, int width, int height, String mode, String team,
                           boolean pvp, List<Snapshot> snapshots, List<Place> places, int badLines) {
        this.source = source;
        this.mapName = mapName;
        this.width = width;
        this.height = height;
        this.mode = mode;
        this.team = team;
        this.pvp = pvp;
        this.snapshots = Collections.unmodifiableList(snapshots);
        this.places = Collections.unmodifiableList(places);
        this.badLines = badLines;
    }

    public Path source() {
        return source;
    }

    public String mapName() {
        return mapName;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public String mode() {
        return mode;
    }

    public String team() {
        return team;
    }

    public boolean pvp() {
        return pvp;
    }

    public List<Snapshot> snapshots() {
        return snapshots;
    }

    public List<Place> places() {
        return places;
    }

    public int badLines() {
        return badLines;
    }

    /** 只保留该玩家所在队伍（session_start.team）的放置事件，保持时间顺序。 */
    public List<Place> ownPlaces() {
        if (team == null || team.isEmpty()) {
            return places;
        }
        List<Place> own = new ArrayList<>();
        for (Place place : places) {
            if (team.equals(place.team())) {
                own.add(place);
            }
        }
        return own;
    }

    /** 不晚于 {@code tick} 的最后一条快照；没有则返回 null。 */
    public Snapshot snapshotAt(long tick) {
        if (snapshots.isEmpty() || tick < snapshots.get(0).tick()) {
            return null;
        }
        int low = 0;
        int high = snapshots.size() - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (snapshots.get(mid).tick() <= tick) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return snapshots.get(low);
    }

    /** 解析单个 JSONL 录制文件；无法解析的行会跳过并计入 {@link #badLines()}。 */
    public static HumanRecording parse(Path file) throws IOException {
        String mapName = "unknown";
        int width = 0;
        int height = 0;
        String mode = "survival";
        String team = "";
        boolean pvp = false;
        List<Snapshot> snapshots = new ArrayList<>();
        List<Place> places = new ArrayList<>();
        int badLines = 0;

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                Map<String, Object> obj;
                try {
                    obj = Json.object(Json.parse(trimmed));
                } catch (RuntimeException error) {
                    badLines++;
                    continue;
                }
                String type = Json.string(obj, "type", "");
                long tick = (long) Json.number(obj, "tick", 0);
                switch (type) {
                    case "session_start" -> {
                        mapName = Json.string(obj, "map", "unknown");
                        width = Json.integer(obj, "width", 0);
                        height = Json.integer(obj, "height", 0);
                        mode = Json.string(obj, "mode", "survival");
                        team = Json.string(obj, "team", "");
                        pvp = Json.bool(obj, "pvp", false);
                    }
                    case "snapshot" -> {
                        Map<String, Integer> items = new HashMap<>();
                        Object rawItems = obj.get("items");
                        if (rawItems instanceof Map<?, ?> map) {
                            for (Map.Entry<?, ?> entry : map.entrySet()) {
                                if (entry.getKey() != null && entry.getValue() instanceof Number number) {
                                    items.put(String.valueOf(entry.getKey()), (int) Math.round(number.doubleValue()));
                                }
                            }
                        }
                        Object playerUnit = obj.get("playerUnit");
                        double healthValue = Json.number(obj, "health", 0);
                        snapshots.add(new Snapshot(
                                tick,
                                Json.integer(obj, "wave", 1),
                                items,
                                Json.integer(obj, "units", 0),
                                Json.integer(obj, "enemies", 0),
                                Json.integer(obj, "cores", 0),
                                (float) Json.number(obj, "playerX", 0),
                                (float) Json.number(obj, "playerY", 0),
                                playerUnit instanceof String text ? text : "",
                                (float) healthValue
                        ));
                    }
                    case "block_place" -> {
                        String block = Json.string(obj, "block", "");
                        if (block.isEmpty()) {
                            badLines++;
                            continue;
                        }
                        places.add(new Place(
                                tick,
                                (long) Json.number(obj, "t", 0),
                                block,
                                Json.string(obj, "team", team),
                                Json.integer(obj, "x", 0),
                                Json.integer(obj, "y", 0),
                                Json.string(obj, "builder", "")
                        ));
                    }
                    default -> {
                        // block_break / config / pause / resume / play / session_end 等与建造决策无关。
                    }
                }
            }
        }

        // 文件本身按时间顺序写；这里稳定排序兜底（同 tick 的连续拖拽放置保持原顺序）。
        snapshots.sort(Comparator.comparingLong(Snapshot::tick));
        places.sort(Comparator.comparingLong(Place::tick));
        return new HumanRecording(file, mapName, width, height, mode, team, pvp, snapshots, places, badLines);
    }
}
