import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.InflaterInputStream;

/**
 * 离线地图体检：直接解析 .msav（不启动游戏、不加载游戏 jar）。
 *
 * 目的：把官方源码里的真实地图拿来检验内置 AI 的建造前提是否成立，
 * 只读解析，不做任何修改。检查项：
 *   1. 铜/铅/煤/沙/钛 的 2x2 满矿点数（钻机布点前提）
 *   2. 水面格数（抽水泵/蒸汽发电前提）
 *   3. 可建造空地
 *
 * 用法：java MapProbe <地图目录或 .msav 文件> [...]
 */
public final class MapProbe {

    /** AI 阶段表里每种矿石至少要几个 2x2 满矿点。 */
    private static final Map<String, Integer> NEEDS = new LinkedHashMap<>();

    static {
        NEEDS.put("copper", 2);
        NEEDS.put("lead", 2);
        NEEDS.put("coal", 2);
        NEEDS.put("sand", 2);
        NEEDS.put("titanium", 1);
    }

    private MapProbe() {
    }

    public static void main(String[] args) throws Exception {
        List<Path> files = new ArrayList<>();
        for (String arg : args) {
            collect(Paths.get(arg), files);
        }
        if (files.isEmpty()) {
            System.out.println("没有找到 .msav 地图");
            return;
        }

        StringBuilder report = new StringBuilder();
        report.append("地图").append('\t').append("尺寸").append('\t')
                .append("铜4格").append('\t').append("铅4格").append('\t')
                .append("煤4格").append('\t').append("沙4格").append('\t')
                .append("钛4格").append('\t').append("水格").append('\t')
                .append("可建").append('\t').append("结论").append('\n');

        int pass = 0, warn = 0, fail = 0, parseErrors = 0;
        List<String> failures = new ArrayList<>();

        for (Path file : files) {
            try {
                MapData map = read(file);
                Stats stats = analyze(map);

                List<String> missing = new ArrayList<>();
                List<String> weak = new ArrayList<>();
                for (Map.Entry<String, Integer> need : NEEDS.entrySet()) {
                    int have = stats.patches.getOrDefault(need.getKey(), 0);
                    if (have < need.getValue()) {
                        if (stats.pairs.getOrDefault(need.getKey(), 0) >= need.getValue()) {
                            weak.add(need.getKey());
                        } else {
                            missing.add(need.getKey());
                        }
                    }
                }

                String verdict;
                if (!missing.isEmpty()) {
                    verdict = "不足：" + String.join(",", missing);
                    fail++;
                    failures.add(file.getFileName() + " 缺 " + String.join(",", missing));
                } else if (!weak.isEmpty()) {
                    verdict = "勉强（只有 2 格矿）：" + String.join(",", weak);
                    warn++;
                } else {
                    verdict = "可跑";
                    pass++;
                }

                report.append(file.getFileName()).append('\t')
                        .append(map.width).append('x').append(map.height).append('\t')
                        .append(stats.patches.getOrDefault("copper", 0)).append('\t')
                        .append(stats.patches.getOrDefault("lead", 0)).append('\t')
                        .append(stats.patches.getOrDefault("coal", 0)).append('\t')
                        .append(stats.patches.getOrDefault("sand", 0)).append('\t')
                        .append(stats.patches.getOrDefault("titanium", 0)).append('\t')
                        .append(stats.water).append('\t')
                        .append(stats.buildable).append('\t')
                        .append(verdict).append('\n');
            } catch (Throwable error) {
                fail++;
                parseErrors++;
                failures.add(file.getFileName() + " 解析失败：" + error);
                error.printStackTrace();
                report.append(file.getFileName()).append("\t-\t-\t-\t-\t-\t-\t-\t-\t解析失败\n");
            }
        }

        System.out.print(report);
        System.out.println();

        // 诊断用：打印每张图出现最多的地板/矿脉名字，方便核对物品识别规则。
        if (System.getenv("PROBE_NAMES") != null) {
            for (Path file : files) {
                try {
                    dumpNames(file, read(file));
                } catch (Throwable ignored) {
                }
            }
        }
        System.out.println("合计 " + files.size() + " 张：可跑 " + pass + "，勉强 " + warn + "，不足 " + fail);
        if (!failures.isEmpty()) {
            System.out.println("问题地图：");
            for (String line : failures) {
                System.out.println("  - " + line);
            }
        }

        Path out = Paths.get("reports", "map-probe.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString());
        System.out.println("报告已写入 " + out);

        if (parseErrors > 0) {
            System.exit(1);
        }
    }

    private static void collect(Path path, List<Path> out) throws IOException {
        if (Files.isDirectory(path)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(path, "*.msav")) {
                for (Path file : stream) {
                    out.add(file);
                }
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(path)) {
                for (Path sub : stream) {
                    if (Files.isDirectory(sub)) {
                        collect(sub, out);
                    }
                }
            }
        } else if (path.toString().endsWith(".msav")) {
            out.add(path);
        }
    }

    // ---------------- 解析 ----------------

    private static final class MapData {
        int width, height;
        short[] floor, ore, block;
        List<String> blockNames = new ArrayList<>();
    }

    private static MapData read(Path file) throws IOException {
        try (InputStream is = new InflaterInputStream(Files.newInputStream(file));
             DataInputStream in = new DataInputStream(is)) {

            byte[] magic = new byte[4];
            in.readFully(magic);
            if (!new String(magic, "US-ASCII").equals("MSAV")) {
                throw new IOException("不是 MSAV 文件");
            }
            int version = in.readInt();

            // meta：包含 width/height 的字符串表
            int metaLength = in.readInt();
            byte[] meta = in.readNBytes(metaLength);
            int width = 0, height = 0;
            try (DataInputStream ms = new DataInputStream(new ByteArrayInputStream(meta))) {
                int size = ms.readUnsignedShort();
                for (int i = 0; i < size; i++) {
                    String key = ms.readUTF();
                    String value = ms.readUTF();
                    if (key.equals("width")) {
                        width = Integer.parseInt(value);
                    } else if (key.equals("height")) {
                        height = Integer.parseInt(value);
                    }
                }
            }

            // patches（version >= 12）
            if (version >= 12) {
                int patchLength = in.readInt();
                in.skipNBytes(patchLength);
            }

            // content：方块名字表（id 顺序即地图里用的 id）
            int contentLength = in.readInt();
            byte[] content = in.readNBytes(contentLength);
            List<String> blockNames = new ArrayList<>();
            try (DataInputStream cs = new DataInputStream(new ByteArrayInputStream(content))) {
                int mapped = cs.readUnsignedByte();
                for (int i = 0; i < mapped; i++) {
                    int type = cs.readByte();
                    int total = cs.readShort();
                    List<String> names = new ArrayList<>();
                    for (int j = 0; j < total; j++) {
                        names.add(cs.readUTF());
                    }
                    if (type == 1) {
                        blockNames = names;
                    }
                }
            }

            // 版本 11 的 patches 在 content 之后、map 之前，属于旧格式差异。
            if (version == 11) {
                int patchLength = in.readInt();
                in.skipNBytes(patchLength);
            }

            // map：地板/矿脉 + 方块
            int mapLength = in.readInt();
            if (System.getenv("PROBE_DEBUG") != null) {
                System.out.println("version=" + version + " meta=" + metaLength
                        + " content=" + contentLength + " blocks=" + blockNames.size()
                        + " mapChunk=" + mapLength);
            }
            int mapWidth = in.readUnsignedShort();
            int mapHeight = in.readUnsignedShort();
            int count = mapWidth * mapHeight;

            MapData data = new MapData();
            data.width = mapWidth > 0 ? mapWidth : width;
            data.height = mapHeight > 0 ? mapHeight : height;
            data.blockNames = blockNames;
            data.floor = new short[count];
            data.ore = new short[count];
            data.block = new short[count];

            for (int i = 0; i < count; i++) {
                data.floor[i] = in.readShort();
                data.ore[i] = in.readShort();
                int consecutive = in.readUnsignedByte();
                for (int j = i + 1; j <= i + consecutive && j < count; j++) {
                    data.floor[j] = data.floor[i];
                    data.ore[j] = data.ore[i];
                }
                i += consecutive;
            }

            // 方块段是旧版存档格式（建筑带短分块、空地按连续段压缩），我们只需要地板和矿脉，
            // 所以这里不再往下读；block 数组保持默认 0（空气），只在有建筑的位置略微高估可建造格。
            if (System.getenv("PROBE_DEBUG") != null) {
                System.out.println("version=" + version + " meta=" + metaLength
                        + " content=" + contentLength + " blocks=" + blockNames.size()
                        + " mapChunk=" + mapLength);
            }
            return data;
        }
    }

    // ---------------- 统计 ----------------

    private static final class Stats {
        final Map<String, Integer> patches = new LinkedHashMap<>();
        final Map<String, Integer> pairs = new LinkedHashMap<>();
        int water;
        int buildable;
    }

    private static Stats analyze(MapData map) {
        Stats stats = new Stats();
        int w = map.width, h = map.height;

        // 2x2 满矿点（贪心，避免同一片矿被重复计数）
        boolean[] used = new boolean[w * h];
        for (int y = 0; y < h - 1; y++) {
            for (int x = 0; x < w - 1; x++) {
                String item = patchItem(map, x, y);
                if (item == null) {
                    continue;
                }
                boolean full = true;
                for (int dx = 0; dx < 2 && full; dx++) {
                    for (int dy = 0; dy < 2; dy++) {
                        int index = (y + dy) * w + (x + dx);
                        if (used[index] || !item.equals(itemAt(map, x + dx, y + dy))) {
                            full = false;
                            break;
                        }
                    }
                }
                if (!full) {
                    continue;
                }
                for (int dx = 0; dx < 2; dx++) {
                    for (int dy = 0; dy < 2; dy++) {
                        used[(y + dy) * w + (x + dx)] = true;
                    }
                }
                stats.patches.merge(item, 1, Integer::sum);
            }
        }

        // 2 格矿（钻机退化布点）
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w - 1; x++) {
                String a = itemAt(map, x, y);
                if (a != null && a.equals(itemAt(map, x + 1, y))) {
                    stats.pairs.merge(a, 1, Integer::sum);
                }
            }
        }

        // 水面与可建造空地
        for (int i = 0; i < w * h; i++) {
            String floor = name(map, map.floor[i]);
            if (floor != null && (floor.contains("water") || floor.equals("deepWater"))) {
                stats.water++;
            } else if (map.block[i] == 0) {
                stats.buildable++;
            }
        }

        return stats;
    }

    private static String patchItem(MapData map, int x, int y) {
        String item = itemAt(map, x, y);
        if (item == null) {
            return null;
        }
        return item.equals(itemAt(map, x + 1, y))
                && item.equals(itemAt(map, x, y + 1))
                && item.equals(itemAt(map, x + 1, y + 1)) ? item : null;
    }

    /** 该格能产出的矿种（矿脉优先，其次沙地），被建筑占住时返回 null。 */
    private static String itemAt(MapData map, int x, int y) {
        int index = y * map.width + x;
        if (map.block[index] != 0) {
            return null;
        }
        String ore = name(map, map.ore[index]);
        if (ore != null) {
            if (ore.contains("copper")) return "copper";
            if (ore.contains("lead")) return "lead";
            if (ore.contains("coal")) return "coal";
            if (ore.contains("titanium")) return "titanium";
            if (ore.contains("thorium")) return "thorium";
        }
        String floor = name(map, map.floor[index]);
        if (floor != null && floor.contains("sand") && !floor.contains("water")) {
            return "sand";
        }
        return null;
    }

    private static String name(MapData map, int id) {
        return id >= 0 && id < map.blockNames.size() ? map.blockNames.get(id) : null;
    }

    private static void dumpNames(Path file, MapData map) {
        Map<String, Integer> floors = new LinkedHashMap<>();
        Map<String, Integer> ores = new LinkedHashMap<>();
        for (int i = 0; i < map.width * map.height; i++) {
            String floor = name(map, map.floor[i]);
            if (floor != null) {
                floors.merge(floor, 1, Integer::sum);
            }
            String ore = name(map, map.ore[i]);
            if (ore != null && map.ore[i] != 0) {
                ores.merge(ore, 1, Integer::sum);
            }
        }
        System.out.println("  [" + file.getFileName() + "] 地板 " + top(floors) + " | 矿脉 " + top(ores));
    }

    private static String top(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(counts.entrySet());
        list.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(8, list.size()); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(list.get(i).getKey()).append('=').append(list.get(i).getValue());
        }
        return out.toString();
    }
}
