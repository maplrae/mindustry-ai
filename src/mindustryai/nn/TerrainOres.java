package mindustryai.nn;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.InflaterInputStream;

/**
 * 只读解析 .msav 地形矿脉（存档 / 地图文件，纯 Java，不加载游戏 jar）。
 *
 * 人类录制里的钻机放置只有坐标，没有“下面是什么矿”；同一局的 Mindustry 存档里保留了
 * 地图生成后的矿脉表（version >= 12），用它就能把每个钻机精确映射到
 * 铜/铅/煤/沙/钛/钍（沙来自可采沙地地板），供 {@link HumanBuildDataset} 打标签。
 *
 * 只读地板 + 矿脉两段，不创建建筑、不修改文件。
 */
public final class TerrainOres {

    private static final String[] ITEM_ORDER = {"copper", "lead", "coal", "sand", "titanium", "thorium"};
    private static final int MAX_CHUNK = 64 * 1024 * 1024;

    private final Path source;
    private final int width;
    private final int height;
    private final short[] floor;
    private final short[] ore;
    private final List<String> names;
    private final Map<String, String> itemCache = new HashMap<>();

    private TerrainOres(Path source, int width, int height, short[] floor, short[] ore, List<String> names) {
        this.source = source;
        this.width = width;
        this.height = height;
        this.floor = floor;
        this.ore = ore;
        this.names = names;
    }

    public Path source() {
        return source;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** 该格能采到的物品名（copper/lead/coal/sand/titanium/thorium），没有矿或不可采返回 null。 */
    public String itemAt(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            return null;
        }
        int index = y * width + x;
        String oreName = name(ore[index]);
        String mapped = mapOre(oreName);
        if (mapped != null) {
            return mapped;
        }
        String floorName = name(floor[index]);
        if (floorName != null && floorName.contains("sand") && !floorName.contains("water")) {
            return "sand";
        }
        return null;
    }

    /**
     * 钻机占地 {@code size x size} 格内的主力矿种（覆盖格数最多的那种）。
     * 录制坐标是方块左下角格子，与游戏放置一致。
     */
    public String dominantItem(int x, int y, int size) {
        if (size <= 0) {
            return null;
        }
        int[] counts = new int[ITEM_ORDER.length];
        for (int dx = 0; dx < size; dx++) {
            for (int dy = 0; dy < size; dy++) {
                String item = itemAt(x + dx, y + dy);
                if (item == null) {
                    continue;
                }
                for (int i = 0; i < ITEM_ORDER.length; i++) {
                    if (ITEM_ORDER[i].equals(item)) {
                        counts[i]++;
                        break;
                    }
                }
            }
        }
        int best = -1;
        int bestCount = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > bestCount) {
                best = i;
                bestCount = counts[i];
            }
        }
        return best < 0 ? null : ITEM_ORDER[best];
    }

    /** 以 (cx,cy) 为中心、半径 radius 的正方形范围内某种矿的格数（与游戏侧矿点特征统计口径一致）。 */
    public int countNear(String item, int cx, int cy, int radius) {
        if (item == null || radius < 0) {
            return 0;
        }
        int count = 0;
        int x0 = Math.max(0, cx - radius);
        int x1 = Math.min(width - 1, cx + radius);
        int y0 = Math.max(0, cy - radius);
        int y1 = Math.min(height - 1, cy + radius);
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                if (item.equals(itemAt(x, y))) {
                    count++;
                }
            }
        }
        return count;
    }

    public static TerrainOres read(Path file) throws IOException {
        try (InputStream raw = Files.newInputStream(file);
             InflaterInputStream inflater = new InflaterInputStream(raw);
             DataInputStream in = new DataInputStream(inflater)) {

            byte[] magic = new byte[4];
            in.readFully(magic);
            if (!new String(magic, StandardCharsets.US_ASCII).equals("MSAV")) {
                throw new IOException("不是 MSAV 文件：" + file.getFileName());
            }
            int version = in.readInt();
            if (version <= 0 || version > 100) {
                throw new IOException("不支持的存档版本：" + version);
            }

            // meta（宽高/地图名等字符串表）：这里不需要，直接跳过。
            int metaLength = readLength(in, "meta");
            in.skipNBytes(metaLength);

            if (version >= 12) {
                skipChunk(in);
            }

            int contentLength = readLength(in, "content");
            byte[] content = in.readNBytes(contentLength);
            if (content.length != contentLength) {
                throw new IOException("content 段不完整：" + file.getFileName());
            }
            List<String> names = readContentNames(content);

            if (version == 11) {
                skipChunk(in);
            }

            int mapLength = readLength(in, "map");
            if (mapLength < 4) {
                throw new IOException("map 段长度非法：" + mapLength);
            }
            int mapWidth = in.readUnsignedShort();
            int mapHeight = in.readUnsignedShort();
            if (mapWidth <= 0 || mapHeight <= 0 || mapWidth > 4096 || mapHeight > 4096) {
                throw new IOException("地图尺寸非法：" + mapWidth + "x" + mapHeight);
            }
            int count = mapWidth * mapHeight;
            short[] floor = new short[count];
            short[] ore = new short[count];
            int index = 0;
            while (index < count) {
                short floorId = in.readShort();
                short oreId = in.readShort();
                int consecutive = in.readUnsignedByte();
                int next = index + consecutive + 1;
                int end = Math.min(count, next);
                for (int i = index; i < end; i++) {
                    floor[i] = floorId;
                    ore[i] = oreId;
                }
                index = next;
            }
            return new TerrainOres(file, mapWidth, mapHeight, floor, ore, names);
        }
    }

    private static int readLength(DataInputStream in, String name) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_CHUNK) {
            throw new IOException(name + " 段长度非法：" + length);
        }
        return length;
    }

    private static void skipChunk(DataInputStream in) throws IOException {
        int length = readLength(in, "chunk");
        in.skipNBytes(length);
    }

    private static List<String> readContentNames(byte[] content) throws IOException {
        List<String> blockNames = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(content))) {
            int mapped = in.readUnsignedByte();
            for (int i = 0; i < mapped; i++) {
                int type = in.readByte();
                int total = in.readShort();
                if (total < 0) {
                    throw new IOException("内容表长度非法");
                }
                List<String> names = new ArrayList<>(total);
                for (int j = 0; j < total; j++) {
                    names.add(in.readUTF());
                }
                if (type == 1) {
                    blockNames = names;
                }
            }
        }
        return blockNames;
    }

    private String name(short id) {
        int index = id & 0xFFFF;
        return index >= 0 && index < names.size() ? names.get(index) : null;
    }

    private String mapOre(String oreName) {
        if (oreName == null || oreName.isEmpty()) {
            return null;
        }
        String cached = itemCache.get(oreName);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String mapped = "";
        if (oreName.contains("copper")) {
            mapped = "copper";
        } else if (oreName.contains("lead")) {
            mapped = "lead";
        } else if (oreName.contains("coal")) {
            mapped = "coal";
        } else if (oreName.contains("titanium")) {
            mapped = "titanium";
        } else if (oreName.contains("thorium")) {
            mapped = "thorium";
        }
        itemCache.put(oreName, mapped);
        return mapped.isEmpty() ? null : mapped;
    }
}
