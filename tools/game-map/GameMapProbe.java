import arc.util.Nullable;
import arc.util.io.CounterInputStream;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.core.ContentLoader;
import mindustry.core.GameState;
import mindustry.core.World;
import mindustry.io.SaveIO;
import mindustry.io.SaveReadState;
import mindustry.io.SaveVersion;
import mindustry.world.WorldContext;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.environment.Floor;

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
 * 用游戏源码里的读取逻辑离线体检地图（不启动游戏进程）。
 *
 * 不再手写 .msav 格式：直接调用 SaveIO / SaveVersion / readContentHeader 读地图，
 * 矿种用 Blocks/Items/Liquids 判断，和 mod 在游戏里看到的对象一致。
 *
 * 说明：只取“地板 + 矿脉”段（每张图的地板数据在建筑段之前），
 * 旧版本地图的建筑段需要真实运行时才能读，这里读到地板就停；
 * 因此“可建造格”不扣除建筑占位，会略高于实际。
 */
public final class GameMapProbe {

    private static final Map<String, Integer> NEEDS = new LinkedHashMap<>();
    private static final Map<String, Item> ITEMS = new LinkedHashMap<>();

    static {
        NEEDS.put("copper", 2);
        NEEDS.put("lead", 2);
        NEEDS.put("coal", 2);
        NEEDS.put("sand", 2);
        NEEDS.put("titanium", 1);
    }

    /** 物品对象要等内容加载完才能取，类初始化时 Items 还是 null。 */
    private static void bindItems() {
        ITEMS.clear();
        ITEMS.put("copper", Items.copper);
        ITEMS.put("lead", Items.lead);
        ITEMS.put("coal", Items.coal);
        ITEMS.put("sand", Items.sand);
        ITEMS.put("titanium", Items.titanium);
    }

    public static void main(String[] args) throws Exception {
        Vars.headless = true;
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        bindItems();
        Vars.world = new World();
        Vars.state = new GameState();

        List<Path> files = new ArrayList<>();
        for (String arg : args) {
            collect(Paths.get(arg), files);
        }
        if (files.isEmpty()) {
            System.out.println("没有找到 .msav 地图");
            return;
        }

        StringBuilder report = new StringBuilder();
        report.append("地图\t尺寸\t铜\t铅\t煤\t沙\t钛\t水格\t空地\t结论\n");

        int pass = 0, fail = 0, errors = 0;
        List<String> problems = new ArrayList<>();

        for (Path file : files) {
            try {
                ProbeContext map = load(file);
                Stats stats = analyze(map);

                List<String> missing = new ArrayList<>();
                for (Map.Entry<String, Integer> need : NEEDS.entrySet()) {
                    if (stats.patches.getOrDefault(need.getKey(), 0) < need.getValue()) {
                        missing.add(need.getKey());
                    }
                }

                String verdict;
                if (missing.isEmpty()) {
                    verdict = "可跑";
                    pass++;
                } else {
                    verdict = "不足：" + String.join(",", missing);
                    fail++;
                    problems.add(file.getFileName() + " 缺 " + String.join(",", missing));
                }

                report.append(file.getFileName()).append('\t')
                        .append(map.width).append('x').append(map.height).append('\t')
                        .append(stats.patches.getOrDefault("copper", 0)).append('\t')
                        .append(stats.patches.getOrDefault("lead", 0)).append('\t')
                        .append(stats.patches.getOrDefault("coal", 0)).append('\t')
                        .append(stats.patches.getOrDefault("sand", 0)).append('\t')
                        .append(stats.patches.getOrDefault("titanium", 0)).append('\t')
                        .append(stats.water).append('\t')
                        .append(stats.empty).append('\t')
                        .append(verdict).append('\n');
            } catch (Throwable error) {
                errors++;
                problems.add(file.getFileName() + " 读取失败：" + error);
                error.printStackTrace();
                report.append(file.getFileName()).append("\t-\t-\t-\t-\t-\t-\t-\t-\t读取失败\n");
            }
        }

        System.out.print(report);
        System.out.println();
        System.out.println("合计 " + files.size() + " 张：可跑 " + pass + "，不足 " + fail + "，读取失败 " + errors);
        if (!problems.isEmpty()) {
            System.out.println("问题地图：");
            for (String line : problems) {
                System.out.println("  - " + line);
            }
        }

        Path out = Paths.get("reports", "map-probe-game.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString());
        System.out.println("报告已写入 " + out);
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

    /** 用游戏自己的 SaveVersion 读地图；建筑段读到就停，地板数据已经完整。 */
    private static ProbeContext load(Path file) throws IOException {
        ProbeContext context = new ProbeContext();

        try (InputStream is = new InflaterInputStream(Files.newInputStream(file));
             CounterInputStream counter = new CounterInputStream(is);
             DataInputStream in = new DataInputStream(counter)) {

            SaveIO.readHeader(in);
            int version = in.readInt();
            SaveVersion ver = SaveIO.getSaveWriter(version);
            if (ver == null) {
                throw new IOException("未知的存档版本 " + version);
            }

            SaveReadState read = new SaveReadState(context);
            read.preview = true;

            ver.readRegion("meta", in, counter, data -> ver.readStringMap(data));
            if (version >= 12) {
                ver.skipChunk(in);
            }
            ver.readRegion("content", in, counter, ver::readContentHeader);
            if (version == 11) {
                ver.skipChunk(in);
            }

            try {
                ver.readRegion("map", in, counter, data -> ver.readMap(data, read));
            } catch (Throwable stopped) {
                // 旧版地图的建筑段需要真实 Building 运行时；地板数据已经在这之前读完。
                if (context.floor == null || context.read == 0) {
                    throw stopped;
                }
            }
        }

        if (context.floor == null || context.read < context.width * context.height) {
            throw new IOException("地板数据不完整");
        }
        return context;
    }

    /** 只记录地板/矿脉的地图上下文；建筑段不创建真实建筑。 */
    private static final class ProbeContext implements WorldContext {
        int width, height;
        short[] floor, ore;
        int read;
        final Tile tile = new Tile(0, 0, 0, 0, 0) {
            @Override
            public void setBlock(Block type) {
                this.block = type;
            }
        };

        @Override
        public Tile tile(int index) {
            tile.x = (short) (index % width);
            tile.y = (short) (index / width);
            return tile;
        }

        @Override
        public void resize(int width, int height) {
            this.width = width;
            this.height = height;
            this.floor = new short[width * height];
            this.ore = new short[width * height];
            this.read = 0;
        }

        @Override
        public Tile create(int x, int y, int floorID, int overlayID, int wallID) {
            int index = y * width + x;
            if (index >= 0 && index < floor.length) {
                floor[index] = (short) floorID;
                ore[index] = (short) overlayID;
                read = Math.max(read, index + 1);
            }
            tile.x = (short) x;
            tile.y = (short) y;
            return tile;
        }

        @Override
        public boolean isGenerating() {
            return true;
        }

        @Override
        public void begin() {
        }

        @Override
        public void end() {
        }
    }

    private static final class Stats {
        final Map<String, Integer> patches = new LinkedHashMap<>();
        int water;
        int empty;
    }

    private static Stats analyze(ProbeContext map) {
        Stats stats = new Stats();
        int size = Blocks.mechanicalDrill.size;
        int w = map.width, h = map.height;

        boolean[] used = new boolean[w * h];
        for (int y = 0; y <= h - size; y++) {
            for (int x = 0; x <= w - size; x++) {
                String item = patchItem(map, x, y, size);
                if (item == null) {
                    continue;
                }
                boolean free = true;
                for (int dx = 0; dx < size && free; dx++) {
                    for (int dy = 0; dy < size; dy++) {
                        if (used[(y + dy) * w + (x + dx)]) {
                            free = false;
                            break;
                        }
                    }
                }
                if (!free) {
                    continue;
                }
                for (int dx = 0; dx < size; dx++) {
                    for (int dy = 0; dy < size; dy++) {
                        used[(y + dy) * w + (x + dx)] = true;
                    }
                }
                stats.patches.merge(item, 1, Integer::sum);
            }
        }

        for (int i = 0; i < w * h; i++) {
            Block floor = Vars.content.block(map.floor[i]);
            if (floor instanceof Floor f && f.liquidDrop == Liquids.water) {
                stats.water++;
            } else if (dropAt(map, i) == null) {
                stats.empty++;
            }
        }
        if (System.getenv("PROBE_DEBUG") != null) {
            java.util.Map<Integer, Integer> ids = new java.util.LinkedHashMap<>();
            for (short id : map.ore) if (id != 0) ids.merge((int) id, 1, Integer::sum);
            ids.entrySet().stream().limit(6).forEach(e -> {
                Block b = Vars.content.block(e.getKey());
                System.out.println("  oreId=" + e.getKey() + " count=" + e.getValue()
                        + " block=" + (b == null ? "null" : b.name));
            });
        }
        return stats;
    }

    private static String patchItem(ProbeContext map, int x, int y, int size) {
        Item item = null;
        for (int dx = 0; dx < size; dx++) {
            for (int dy = 0; dy < size; dy++) {
                Item drop = dropAt(map, (y + dy) * map.width + (x + dx));
                if (drop == null || (item != null && drop != item)) {
                    return null;
                }
                item = drop;
            }
        }
        return item == null ? null : nameOf(item);
    }

    /** 与 Tile#drop 同序：矿脉优先，其次地板自带产出。 */
    private static @Nullable Item dropAt(ProbeContext map, int index) {
        Block ore = map.ore == null ? null : Vars.content.block(map.ore[index]);
        if (ore != null && ore.itemDrop != null) {
            return ore.itemDrop;
        }
        Block floor = Vars.content.block(map.floor[index]);
        return floor != null ? floor.itemDrop : null;
    }

    private static String nameOf(Item item) {
        for (Map.Entry<String, Item> entry : ITEMS.entrySet()) {
            if (entry.getValue() == item) {
                return entry.getKey();
            }
        }
        return null;
    }
}









