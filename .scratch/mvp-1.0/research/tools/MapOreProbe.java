import arc.math.Mathf;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.core.ContentLoader;
import mindustry.core.GameState;
import mindustry.core.Logic;
import mindustry.core.World;
import mindustry.game.Team;
import mindustry.io.MapIO;
import mindustry.maps.Map;
import mindustry.maps.Maps;
import mindustry.maps.filters.GenerateFilter;
import mindustry.world.Tile;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.blocks.storage.CoreBlock;

import java.io.File;
import java.util.ArrayDeque;

/**
 * 只读地图矿距/可达性探针（放在 .scratch 下，不改仓库正式代码）。
 * 加载方式与 FileMapGenerator.generate 一致：SaveIO.load + FilterContext.end() -> applyFilters()。
 */
public class MapOreProbe {
    static final int[] BUCKET_MAX = {30, 60, 90, 130, Integer.MAX_VALUE};
    static final String[] BUCKET_NAME = {"0-30", "31-60", "61-90", "91-130", ">130"};

    public static void main(String[] args) throws Exception {
        Vars.headless = true;
        arc.Core.settings = new arc.Settings();
        arc.Core.app = (arc.Application) java.lang.reflect.Proxy.newProxyInstance(
            MapOreProbe.class.getClassLoader(),
            new Class<?>[]{arc.Application.class},
            (proxy, m, a) -> {
                if (m.getName().equals("getListeners")) return new arc.struct.Queue<arc.ApplicationListener>();
                if ((m.getName().equals("post") || m.getName().equals("runOnMainThread")) && a != null && a.length > 0 && a[0] instanceof Runnable r) {
                    r.run();
                    return null;
                }
                Class<?> rt = m.getReturnType();
                if (rt == boolean.class) return false;
                if (rt == int.class) return 0;
                if (rt == float.class) return 0f;
                return null;
            });
        java.util.Properties props = new java.util.Properties();
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        props.store(bos, "");
        java.nio.file.Path tmpProp = java.nio.file.Files.createTempFile("probe-bundle", ".properties");
        java.nio.file.Files.write(tmpProp, bos.toByteArray());
        arc.Core.bundle = new arc.util.I18NBundle();
        java.lang.reflect.Field pf = arc.util.I18NBundle.class.getDeclaredField("properties");
        pf.setAccessible(true);
        pf.set(arc.Core.bundle, new arc.struct.ObjectMap());
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.state = new GameState();
        Vars.world = new World();
        Vars.maps = new Maps();
        Vars.logic = new Logic();
        mindustry.gen.Groups.init();
        Vars.customMapDirectory = new arc.files.Fi(new File(System.getProperty("java.io.tmpdir"), "probe-custom-maps"));
        Vars.dataDirectory = Vars.customMapDirectory;

        long seed = args.length > 1 ? Long.parseLong(args[1]) : 42L;
        String[] files = args[0].split(",");
        for (String path : files) {
            runOne(path.trim(), seed);
        }
    }

    static void runOne(String path, long seed) {
        try {
            System.out.println("=== MAP " + path + " seed=" + seed + " ===");
            // 先重置世界
            Vars.world = new World();
            Vars.state = new GameState();
            Map map = MapIO.createMap(new arc.files.Fi(new File(path)), false);
            String gen = map.tags.get("genfilters", "");
            System.out.println("fileName=" + new File(path).getName()
                    + " mapName=" + map.plainName()
                    + " size=" + map.width + "x" + map.height
                    + " buildTag=" + map.tags.getInt("build", -1)
                    + " genfilters=" + (gen.isEmpty() ? "<empty(default)>" : gen));
            Seq<GenerateFilter> filters = map.filters();
            StringBuilder fb = new StringBuilder();
            for (GenerateFilter f : filters) {
                if (fb.length() > 0) fb.append(",");
                fb.append(f.simpleName());
            }
            System.out.println("filters(" + filters.size + ")=" + fb);

            // 与 FileMapGenerator 一致：world.setGenerating(false) 后用 FilterContext，end 时 applyFilters
            Vars.world.setGenerating(true);
            Mathf.rand.setSeed(seed);
            Vars.world.setGenerating(true);
            final World.FilterContext fc = (World.FilterContext) Vars.world.filterContext(map);
            Vars.state.rules.sector = null;
            // 用不创建 Building 的轻量 WorldContext 读 map 段，彻底避开 CoreBlock.created -> Core.app
            final int[] mw = new int[1], mh = new int[1];
            final short[] mf = new short[1], mb = new short[1];
            final int[] mbx = new int[1], mby = new int[1];
            final short[][] floors = new short[1][], ores = new short[1][];
            final int[] coreXY = {-1, -1};
            mindustry.world.WorldContext ctx = new mindustry.world.WorldContext() {
                Tile cur = new Tile(0, 0) {
                    @Override public void setBlock(mindustry.world.Block type) {
                        if (coreXY[0] < 0 && type instanceof CoreBlock && cur.x >= 0) {
                            coreXY[0] = cur.x; coreXY[1] = cur.y;
                            System.out.println("core block " + type.name + " at " + cur.x + "," + cur.y);
                        }
                    }
                };
                @Override public Tile tile(int index) {
                    int x = index % mw[0], y = index / mw[0];
                    cur.x = (short) x; cur.y = (short) y;
                    cur.setFloor((mindustry.world.blocks.environment.Floor) Vars.content.block(floors[0][index]));
                    return cur;
                }
                @Override public void resize(int width, int height) {
                    mw[0] = width; mh[0] = height;
                    floors[0] = new short[width * height];
                    ores[0] = new short[width * height];
                }
                @Override public Tile create(int x, int y, int floorID, int overlayID, int wallID) {
                    if (x >= 0 && y >= 0 && x < mw[0] && y < mh[0]) {
                        floors[0][y * mw[0] + x] = (short) floorID;
                        ores[0][y * mw[0] + x] = (short) overlayID;
                    }
                    mindustry.world.Block wb = Vars.content.block(wallID);
                    if (coreXY[0] < 0 && wb instanceof CoreBlock) {
                        coreXY[0] = x; coreXY[1] = y;
                    }
                    // 核心/墙在建块段被 setBlock 时若发生 IO 中断也不影响，墙用 solidifes 的 air 占位避免误挡
                    cur.setOverlay((mindustry.world.blocks.environment.Floor) Vars.content.block(overlayID));
                    cur.x = (short) x; cur.y = (short) y;
                    cur.setFloor((mindustry.world.blocks.environment.Floor) Vars.content.block(floorID));
                    return cur;
                }
                @Override public boolean isGenerating() { return true; }
                @Override public void begin() {}
                @Override public void end() {}
            };
            try (java.io.InputStream is = new java.util.zip.InflaterInputStream(map.file.read(8192));
                 arc.util.io.CounterInputStream counter = new arc.util.io.CounterInputStream(is);
                 java.io.DataInputStream in = new java.io.DataInputStream(counter)) {
                mindustry.io.SaveIO.readHeader(in);
                int version = in.readInt();
                mindustry.io.SaveVersion ver = mindustry.io.SaveIO.getSaveWriter(version);
                mindustry.io.SaveReadState read = new mindustry.io.SaveReadState(ctx);
                read.preview = true;
                ver.readRegion("meta", in, counter, data -> ver.readStringMap(data));
                if (version >= 12) ver.skipChunk(in);
                ver.readRegion("content", in, counter, ver::readContentHeader);
                try {
                    ver.readRegion("map", in, counter, data -> ver.readMap(data, read));
                } catch (Throwable stopped) {
                    System.out.println("stopped at building entity (expected): " + stopped.getMessage());
                }
            }
            // 写回 Vars.world.tiles（不触发 CoreBlock.created，因为 Tile 的构造/setBlock 在 world.setGenerating(true) 时仍可能触发，
            // 因此直接替换 Vars.world.tiles 为纯数据 Tile，block 用 Blocks.air 仅保留核心坐标标记）
            Vars.world = new World();
            Vars.world.resize(mw[0], mh[0]);
            for (int y = 0; y < mh[0]; y++) {
                for (int x = 0; x < mw[0]; x++) {
                    int idx = y * mw[0] + x;
                    Tile t = new Tile(x, y, floors[0][idx], ores[0][idx], Blocks.air.id);
                    Vars.world.tiles.set(x, y, t);
                }
            }
            // 把核心位置记入特殊查找：coreTile 后面直接从 coreXY 取
            final int recordedCoreX = coreXY[0], recordedCoreY = coreXY[1];
            Vars.world.setGenerating(false);
            fc.applyFilters();
            Vars.world.setGenerating(true);

            int w = Vars.world.width(), h = Vars.world.height();
            Tile coreTile = recordedCoreX >= 0 ? Vars.world.tile(recordedCoreX, recordedCoreY) : null;
            if (coreTile == null) {
                int cx2 = coreXY[0] >= 0 ? coreXY[0] : -1, cy2 = coreXY[1];
                for (Tile t : Vars.world.tiles) {
                    if (t.overlay() == Blocks.spawn) {
                        System.out.println("spawn overlay pos=" + t.x + "," + t.y);
                        if (cx2 < 0) { cx2 = t.x; cy2 = t.y; }
                    }
                }
                if (cx2 >= 0) {
                    System.out.println("using core record / spawn pos=" + cx2 + "," + cy2);
                    coreTile = Vars.world.tile(cx2, cy2);
                }
            }
            if (coreTile == null) {
                System.out.println("NO CORE BUILD FOUND");
                return;
            }
            int cx = coreTile.x, cy = coreTile.y;

            // 与 SimpleBrain:5991-6009 一致：核心外围一圈为起点，!tile.solid() && !tile.floor().isDeep()
            int size = coreTile.block().size, o = coreTile.block().sizeOffset;
            int x0 = cx - o, x1 = x0 + size - 1, y0 = cy - o, y1 = y0 + size - 1;
            boolean[] reach = new boolean[w * h];
            ArrayDeque<Integer> q = new ArrayDeque<>();
            for (int x = x0 - 1; x <= x1 + 1; x++) {
                for (int y = y0 - 1; y <= y1 + 1; y++) {
                    if (x >= x0 && x <= x1 && y >= y0 && y <= y1) continue;
                    Tile t = Vars.world.tile(x, y);
                    if (t != null && pass(t)) {
                        int idx = y * w + x;
                        if (!reach[idx]) { reach[idx] = true; q.add(idx); }
                    }
                }
            }
            int[] dxs = {1, -1, 0, 0}, dys = {0, 0, 1, -1};
            while (!q.isEmpty()) {
                int cur = q.poll();
                int x = cur % w, y = cur / w;
                for (int d = 0; d < 4; d++) {
                    int nx = x + dxs[d], ny = y + dys[d];
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                    int ni = ny * w + nx;
                    if (!reach[ni] && pass(Vars.world.tile(nx, ny))) {
                        reach[ni] = true;
                        q.add(ni);
                    }
                }
            }

            // 全图地形统计 + 核心 15x15 / 半径30 方块 地形
            int totalWater = 0, totalSolid = 0, totalDeep = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    Tile t = Vars.world.tile(x, y);
                    if (t.solid()) totalSolid++;
                    if (t.floor().isDeep()) totalDeep++;
                    if (t.floor().liquidDrop != null) totalWater++;
                }
            }
            System.out.println("terrain total: solid=" + totalSolid + "/" + (w * h)
                    + " deep=" + totalDeep + " liquidFloor=" + totalWater);

            String[] names = {"cu", "pb", "coal", "sand"};
            mindustry.type.Item[] items = {Items.copper, Items.lead, Items.coal, Items.sand};
            int[][] allCnt = new int[4][5], buildCnt = new int[4][5], reachCnt = new int[4][5];
            int[] totAll = new int[4], totReach = new int[4], totBuild = new int[4];
            float[] minD = new float[4], minReachD = new float[4];
            java.util.Arrays.fill(minD, 9999); java.util.Arrays.fill(minReachD, 9999);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    Tile t = Vars.world.tile(x, y);
                    mindustry.type.Item drop = t.drop();
                    if (drop == null) continue;
                    for (int i = 0; i < 4; i++) {
                        if (drop != items[i]) continue;
                        totAll[i]++;
                        int dCheb = Math.max(Math.abs(x - cx), Math.abs(y - cy));
                        float dEuc = (float) Math.hypot(x - cx, y - cy);
                        if (dEuc < minD[i]) minD[i] = dEuc;
                        boolean okBuild = !t.solid();
                        boolean okReach = reach[y * w + x] && !t.solid() && !t.floor().isDeep();
                        if (okBuild) totBuild[i]++;
                        if (okReach) { totReach[i]++; if (dEuc < minReachD[i]) minReachD[i] = dEuc; }
                        for (int b = 0; b < 5; b++) {
                            if (dCheb <= BUCKET_MAX[b]) {
                                allCnt[i][b]++;
                                if (okBuild) buildCnt[i][b]++;
                                if (okReach) reachCnt[i][b]++;
                                break;
                            }
                        }
                        break;
                    }
                }
            }
            System.out.println("buckets (Chebyshev from core center " + cx + "," + cy + "):");
            for (int i = 0; i < 4; i++) {
                System.out.printf(java.util.Locale.ROOT, "%s total=%d minEucAll=%.1f minEucReach=%.1f | ",
                        names[i], totAll[i], minD[i], minReachD[i]);
                StringBuilder sb = new StringBuilder();
                for (int b = 0; b < 5; b++) {
                    sb.append(BUCKET_NAME[b]).append(": all=").append(allCnt[i][b])
                      .append(" nonSolid=").append(buildCnt[i][b])
                      .append(" reach=").append(reachCnt[i][b]).append(" | ");
                }
                System.out.println(sb);
            }
            System.out.println("reachable within Cheb radius (non-core land tiles):");
            for (int r : new int[]{30, 60, 90, 130}) {
                int land = 0, water = 0, solid = 0, reachN = 0;
                for (int y = Math.max(0, cy - r); y <= Math.min(h - 1, cy + r); y++) {
                    for (int x = Math.max(0, cx - r); x <= Math.min(w - 1, cx + r); x++) {
                        if (Math.max(Math.abs(x - cx), Math.abs(y - cy)) != r) continue;
                        Tile t = Vars.world.tile(x, y);
                        if (t.solid()) solid++;
                        else if (t.floor().isDeep()) water++;
                        else land++;
                        if (reach[y * w + x]) reachN++;
                    }
                }
                System.out.printf("ring r=%d: solid=%d deepWater=%d land=%d reachable=%d%n", r, solid, water, land, reachN);
            }
        } catch (Throwable t) {
            System.out.println("ERROR " + t);
            t.printStackTrace(System.out);
        }
    }

    static boolean pass(Tile t) {
        return t != null && !t.solid() && !t.floor().isDeep();
    }
}
