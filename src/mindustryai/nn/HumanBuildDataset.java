package mindustryai.nn;

import mindustryai.nn.ActionSpace.BuildAction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 人类建造样本提取（0.6.12 人类建造学习）：
 * 把 {@link HumanRecording} 里的己方放置事件映射成 {@link ActionSpace.BuildAction}，
 * 并从快照 + 已有建筑重建 38 维 {@link NnWorldView}，输出可训练的行为克隆样本。
 *
 * 录制能直接提供：核心物品、单位/敌人/核心数、波次、时间；
 * 录制不能直接提供（这里按游戏侧同一口径近似）：
 *  - 钻机矿种：用同局存档 {@link TerrainOres} 的矿脉 + 沙地判定（没有地形时按已见过的低库存矿兜底）；
 *  - 电力：按已放置的发电机/耗电建筑数量估算；
 *  - 建造队列：按最近 60 tick 内己方放置数量估算；
 *  - 地图矿点：地形存在时统计己方基地附近 90 格矿格数，否则按资源是否出现过近似。
 * 非建造头的标签沿用 {@link RuleTeacher}，保证四个头语义一致；build 头标签使用人类的真实选择。
 */
public final class HumanBuildDataset {

    private static final int PLAN_WINDOW_TICKS = 60;
    private static final int ORE_RADIUS = 90;
    private static final float DEFAULT_DIFFICULTY = 0.33f;

    private static final Set<String> TRANSPORT = Set.of(
            "conveyor", "titanium-conveyor", "plastanium-conveyor", "armored-conveyor", "surge-conveyor",
            "junction", "bridge-conveyor", "phase-conveyor", "router", "distributor",
            "overflow-gate", "underflow-gate", "sorter", "inverted-sorter", "mass-driver",
            "duct", "armored-duct", "duct-router", "duct-bridge", "duct-unloader",
            "pulse-conduit", "plated-conduit", "liquid-router", "liquid-container", "liquid-tank",
            "bridge-conduit", "phase-conduit");

    // 用 TreeMap 固定遍历顺序：Map.of 的迭代顺序每次 JVM 启动随机，浮点累加顺序不同
    // 会产生 1e-7 级差异，训练几十轮后会被放大成完全不同的权重（实测同配置时而 98.5% 时而 94.5%）。
    private static final Map<String, Float> GENERATOR_POWER = new java.util.TreeMap<>(Map.of(
            "combustion-generator", 1f,
            "steam-generator", 5.5f,
            "solar-panel", 0.12f,
            "solar-panel-large", 1.6f,
            "thermal-generator", 1.8f,
            "differential-generator", 18f,
            "rtg-generator", 4.5f));

    private static final Map<String, Float> CONSUMER_POWER = new java.util.TreeMap<>(Map.of(
            "silicon-smelter", 0.5f,
            "kiln", 0.6f,
            "laser-drill", 1.1f,
            "blast-drill", 3f,
            "multi-press", 1.8f,
            "silicon-crucible", 4f,
            "water-extractor", 1.5f,
            "salvo", 0.4f));

    private static final String[] BASIC_ORES = {"copper", "lead", "coal", "sand"};
    private static final float[] BASIC_ORE_SCALE = {5000f, 3000f, 2000f, 2000f};

    private HumanBuildDataset() {
    }

    /** 一条带人类建造标签的样本（features 已归一化到 0~1）。 */
    public record HumanSample(String source, String map, String team, long tick, float timeSeconds,
                              float[] features, int buildAction, String block, String ore, boolean drill) {
        public HumanSample {
            features = features == null ? new float[0] : features.clone();
        }

        public String actionName() {
            BuildAction[] values = BuildAction.values();
            return buildAction >= 0 && buildAction < values.length ? values[buildAction].name() : "?";
        }

        /** 转成四头训练样本：build 头 = 人类动作，其余三头 = 同一状态下的规则教师标签。 */
        public DecisionSample toDecisionSample() {
            int[] labels = RuleTeacher.ruleActions(NnWorldView.of(features));
            labels[ActionSpace.BUILD] = buildAction;
            return new DecisionSample(features, labels, timeSeconds);
        }
    }

    /** 解析/映射统计。 */
    public record Stats(int recordings, int snapshots, int ownPlaces, int buildPlaces, int mapped,
                        int unmappedDrill, int skipped, int badLines, int[] actionCounts) {
        public Stats {
            actionCounts = actionCounts == null ? new int[0] : actionCounts.clone();
        }
    }

    public record Extraction(List<HumanSample> samples, Stats stats) {
    }

    /** 从录制与可选地形中提取全部人类建造样本。 */
    public static Extraction extract(List<HumanRecording> recordings, List<TerrainOres> terrains) {
        List<HumanRecording> recs = recordings == null ? List.of() : recordings;
        List<TerrainOres> terrainList = terrains == null ? List.of() : terrains;
        List<HumanSample> samples = new ArrayList<>();
        int snapshots = 0;
        int ownPlaces = 0;
        int buildPlaces = 0;
        int unmappedDrill = 0;
        int skipped = 0;
        int badLines = 0;
        int[] actionCounts = new int[ActionSpace.headSize(ActionSpace.BUILD)];

        for (HumanRecording rec : recs) {
            snapshots += rec.snapshots().size();
            badLines += rec.badLines();
            List<HumanRecording.Place> own = rec.ownPlaces();
            ownPlaces += own.size();
            if (own.isEmpty()) {
                continue;
            }
            TerrainOres terrain = selectTerrain(rec, terrainList, own);
            float[] oreFeatures = terrain == null ? null : terrainOreFeatures(terrain, own);
            Map<String, Long> firstSeen = firstSeenTicks(rec);
            Map<String, Integer> counts = new HashMap<>();
            ArrayDeque<HumanRecording.Place> recent = new ArrayDeque<>();

            for (HumanRecording.Place place : own) {
                while (!recent.isEmpty() && place.tick() - recent.peekFirst().tick() > PLAN_WINDOW_TICKS) {
                    recent.removeFirst();
                }
                int size = drillSize(place.block());
                int action;
                String ore = null;
                boolean drill = size > 0;
                boolean buildRelevant;
                if (drill) {
                    buildRelevant = true;
                    HumanRecording.Snapshot snapshot = rec.snapshotAt(place.tick());
                    ore = terrain != null ? terrain.dominantItem(place.x(), place.y(), size)
                            : fallbackOre(snapshot, firstSeen, place.tick());
                    action = drillAction(ore);
                    if (action < 0) {
                        unmappedDrill++;
                    }
                } else {
                    action = blockToAction(place.block());
                    buildRelevant = action >= 0;
                }

                if (buildRelevant && action >= 0) {
                    HumanRecording.Snapshot snapshot = rec.snapshotAt(place.tick());
                    if (snapshot != null) {
                        float[] features = features(snapshot, place.tick(), counts, recent, oreFeatures,
                                terrain, firstSeen);
                        samples.add(new HumanSample(rec.source().getFileName().toString(), rec.mapName(),
                                rec.team(), place.tick(), place.tick() / 60f, features, action,
                                place.block(), ore, drill));
                        buildPlaces++;
                        actionCounts[action]++;
                    } else {
                        skipped++;
                    }
                } else if (!buildRelevant) {
                    skipped++;
                }

                // 当前放置纳入统计，供后续样本估算电力与建造队列。
                if (GENERATOR_POWER.containsKey(place.block()) || CONSUMER_POWER.containsKey(place.block())) {
                    counts.merge(place.block(), 1, Integer::sum);
                }
                recent.addLast(place);
            }
        }

        return new Extraction(samples, new Stats(recs.size(), snapshots, ownPlaces, buildPlaces,
                samples.size(), unmappedDrill, skipped, badLines, actionCounts));
    }

    /**
     * 混合微调数据集：人类样本重复 {@code humanRepeat} 次 + 规则教师合成样本。
     */
    public static List<DecisionSample> mixForFineTune(List<HumanSample> human, int humanRepeat,
                                                      int syntheticCount, long seed) {
        return mixForFineTune(human, humanRepeat, syntheticCount, 0, seed);
    }

    /**
     * 混合微调数据集：人类样本重复 {@code humanRepeat} 次 + 只保留 HOLD 的规则锚点
     * （从 {@code holdAnchorSamples} 条规则合成样本里筛出 HOLD）+ 全量规则合成样本。
     *
     * 人类录制只包含“正在放置建筑”的正样本，没有“先别建/等待施工”的 HOLD 样本；
     * 加少量随机世界下的 HOLD 锚点能压住过拟合，让留一演示准确率 31.0% → 38.3%，
     * 同时固定 100 图对旧规则胜率保持 100%（30 图验证集）且不引入规则动作冲突。
     * 试过按类别稀有度把压机/熔炉/窑炉加权到平均类规模（训练集 69% 但对战 91.5%）、
     * 只翻倍压机/熔炉/窑炉（91.0%）以及加入 5 图 DAgger 状态（与人类低资源状态冲突，
     * 留一和胜率都下降）；默认不再混 DAgger，但保留 {@code daggerMaps} 供实验。
     */
    public static List<DecisionSample> mixForFineTune(List<HumanSample> human, int humanRepeat,
                                                      int syntheticCount, int holdAnchorSamples, long seed) {
        List<DecisionSample> out = new ArrayList<>();
        if (human != null) {
            int repeat = Math.max(1, humanRepeat);
            for (HumanSample sample : human) {
                DecisionSample decision = sample.toDecisionSample();
                for (int i = 0; i < repeat; i++) {
                    out.add(decision);
                }
            }
        }
        if (holdAnchorSamples > 0) {
            for (DecisionSample decision : RuleTeacher.dataset(holdAnchorSamples, seed)) {
                if (decision.labels()[ActionSpace.BUILD] == BuildAction.HOLD.ordinal()) {
                    out.add(decision);
                }
            }
        }
        if (syntheticCount > 0) {
            out.addAll(RuleTeacher.dataset(syntheticCount, seed));
        }
        return out;
    }

    /** 为一份录制挑选同尺寸、钻机矿种命中率最高的地形（通常就是该局的自动存档）。 */
    public static TerrainOres selectTerrain(HumanRecording rec, List<TerrainOres> terrains,
                                            List<HumanRecording.Place> own) {
        if (rec == null || terrains == null || terrains.isEmpty()) {
            return null;
        }
        TerrainOres best = null;
        int bestHits = 0;
        for (TerrainOres terrain : terrains) {
            if (rec.width() > 0 && rec.height() > 0
                    && (terrain.width() != rec.width() || terrain.height() != rec.height())) {
                continue;
            }
            int hits = 0;
            for (HumanRecording.Place place : own) {
                int size = drillSize(place.block());
                if (size > 0 && terrain.dominantItem(place.x(), place.y(), size) != null) {
                    hits++;
                }
            }
            if (hits > bestHits) {
                bestHits = hits;
                best = terrain;
            }
        }
        return best;
    }

    /** 钻机边长（与官方方块尺寸一致）；不是钻机返回 0。 */
    public static int drillSize(String block) {
        if (block == null) {
            return 0;
        }
        return switch (block) {
            case "mechanical-drill", "pneumatic-drill" -> 2;
            case "laser-drill" -> 3;
            case "blast-drill" -> 4;
            default -> 0;
        };
    }

    /** 方块 → build 头动作；物流/电网/防御等不属于九个建造动作的返回 -1。 */
    public static int blockToAction(String block) {
        if (block == null) {
            return -1;
        }
        return switch (block) {
            case "graphite-press" -> BuildAction.PROCESS_GRAPHITE.ordinal();
            case "silicon-smelter" -> BuildAction.PROCESS_SILICON.ordinal();
            case "kiln" -> BuildAction.KILN_GLASS.ordinal();
            case "combustion-generator", "steam-generator", "solar-panel", "solar-panel-large",
                 "thermal-generator", "differential-generator", "rtg-generator" ->
                    BuildAction.POWER_COAL.ordinal();
            default -> -1;
        };
    }

    /** 矿种 → 挖矿动作；钛/钍/未知返回 -1（当前动作空间只有铜/铅/煤/沙四种矿）。 */
    public static int drillAction(String ore) {
        if (ore == null) {
            return -1;
        }
        return switch (ore) {
            case "copper" -> BuildAction.MINE_COPPER.ordinal();
            case "lead" -> BuildAction.MINE_LEAD.ordinal();
            case "coal" -> BuildAction.MINE_COAL.ordinal();
            case "sand" -> BuildAction.MINE_SAND.ordinal();
            default -> -1;
        };
    }

    // ---------------- 特征重建 ----------------

    private static float[] features(HumanRecording.Snapshot snapshot, long tick, Map<String, Integer> counts,
                                    Collection<HumanRecording.Place> recent, float[] terrainOreFeatures,
                                    TerrainOres terrain, Map<String, Long> firstSeen) {
        float[] f = new float[NnWorldView.FEATURES];

        // 经济（归一化分母与 NnWorldViewBuilder 一致）
        f[NnWorldView.COPPER] = clamp01(snapshot.item("copper") / 5000f);
        f[NnWorldView.LEAD] = clamp01(snapshot.item("lead") / 3000f);
        f[NnWorldView.COAL] = clamp01(snapshot.item("coal") / 2000f);
        f[NnWorldView.SAND] = clamp01(snapshot.item("sand") / 2000f);
        f[NnWorldView.SILICON] = clamp01(snapshot.item("silicon") / 2000f);
        f[NnWorldView.GRAPHITE] = clamp01(snapshot.item("graphite") / 500f);
        f[NnWorldView.METAGLASS] = clamp01(snapshot.item("metaglass") / 1000f);
        int capacity = 4000 * Math.max(1, snapshot.cores());
        f[NnWorldView.ITEM_FILL] = clamp01(snapshot.totalItems() / (float) capacity);
        f[NnWorldView.COPPER_TREND] = 0.5f;
        f[NnWorldView.ECON_PHASE] = clamp01(tick / 60f / 600f);

        // 电力：按已放置的发电机与耗电建筑估算
        float produced = 0f;
        for (Map.Entry<String, Float> entry : GENERATOR_POWER.entrySet()) {
            Integer count = counts.get(entry.getKey());
            if (count != null) {
                produced += count * entry.getValue();
            }
        }
        float needed = 0f;
        for (Map.Entry<String, Float> entry : CONSUMER_POWER.entrySet()) {
            Integer count = counts.get(entry.getKey());
            if (count != null) {
                needed += count * entry.getValue();
            }
        }
        f[NnWorldView.POWER_SATISFACTION] = needed <= 0.001f ? 1f : clamp01(produced / needed);
        f[NnWorldView.POWER_PRODUCED] = clamp01(produced / 10f);
        f[NnWorldView.POWER_NEEDED] = clamp01(needed / 10f);
        f[NnWorldView.BATTERY] = 0f;

        // 建造队列：最近 60 tick 内己方放置（含传送带等物流件）
        int plans = 0;
        int belts = 0;
        int drills = 0;
        int factories = 0;
        for (HumanRecording.Place place : recent) {
            if (tick - place.tick() > PLAN_WINDOW_TICKS) {
                continue;
            }
            plans++;
            if (TRANSPORT.contains(place.block())) {
                belts++;
            } else if (drillSize(place.block()) > 0) {
                drills++;
            } else {
                factories++;
            }
        }
        f[NnWorldView.PLAN_COUNT] = clamp01(plans / 64f);
        f[NnWorldView.PLAN_BELTS] = clamp01(belts / 64f);
        f[NnWorldView.PLAN_DRILLS] = clamp01(drills / 16f);
        f[NnWorldView.PLAN_FACTORIES] = clamp01(factories / 8f);
        f[NnWorldView.BUILDER_BUSY] = plans > 0 ? 1f : 0f;

        // 军队与威胁：units 含玩家工程单位，扣掉后当战斗单位
        int army = Math.max(0, snapshot.units() - 1);
        int enemy = Math.max(0, snapshot.enemies());
        f[NnWorldView.ARMY] = clamp01(army / 20f);
        f[NnWorldView.ENEMY] = clamp01(enemy / 20f);
        f[NnWorldView.ARMY_RATIO] = NnWorldView.ratio(army, enemy);
        f[NnWorldView.GROUND] = clamp01(army / 20f);
        f[NnWorldView.AIR] = 0f;
        f[NnWorldView.ARMY_HEALTH] = army <= 0 ? 0f : 0.9f;
        f[NnWorldView.ENEMY_CORE] = 1f;
        f[NnWorldView.THREAT] = clamp01(enemy / 20f);
        f[NnWorldView.CORE_HEALTH] = 1f;
        f[NnWorldView.CORE_DAMAGED] = 0f;
        f[NnWorldView.THREAT_PRESSURE] = clamp01(f[NnWorldView.THREAT] / Math.max(1f, army + 1f));

        // 地图矿点
        if (terrain != null && terrainOreFeatures != null) {
            System.arraycopy(terrainOreFeatures, 0, f, NnWorldView.ORE_COPPER, terrainOreFeatures.length);
        } else {
            f[NnWorldView.ORE_COPPER] = seen(firstSeen, "copper", tick) ? 0.55f : 0.2f;
            f[NnWorldView.ORE_LEAD] = seen(firstSeen, "lead", tick) ? 0.55f : 0.2f;
            f[NnWorldView.ORE_COAL] = seen(firstSeen, "coal", tick) ? 0.55f : 0.2f;
            f[NnWorldView.ORE_SAND] = seen(firstSeen, "sand", tick) ? 0.55f : 0.2f;
            f[NnWorldView.ORE_TITANIUM] = seen(firstSeen, "titanium", tick) ? 0.55f : 0.2f;
        }

        // 时间
        f[NnWorldView.MATCH_TIME] = clamp01(tick / 60f / 1200f);
        f[NnWorldView.DIFFICULTY] = DEFAULT_DIFFICULTY;
        f[NnWorldView.WAVE] = clamp01(snapshot.wave() / 50f);
        return NnWorldView.of(f).values();
    }

    private static float[] terrainOreFeatures(TerrainOres terrain, List<HumanRecording.Place> own) {
        // 用己方前 32 个放置点的均值近似基地中心（录制里没有核心坐标，playerX/Y 也不是核心）。
        int limit = Math.min(32, own.size());
        double sumX = 0;
        double sumY = 0;
        for (int i = 0; i < limit; i++) {
            sumX += own.get(i).x();
            sumY += own.get(i).y();
        }
        int cx = (int) Math.round(sumX / Math.max(1, limit));
        int cy = (int) Math.round(sumY / Math.max(1, limit));
        String[] items = {"copper", "lead", "coal", "sand", "titanium"};
        float[] out = new float[items.length];
        for (int i = 0; i < items.length; i++) {
            out[i] = clamp01(terrain.countNear(items[i], cx, cy, ORE_RADIUS) / 200f);
        }
        return out;
    }

    private static Map<String, Long> firstSeenTicks(HumanRecording rec) {
        Map<String, Long> firstSeen = new HashMap<>();
        for (HumanRecording.Snapshot snapshot : rec.snapshots()) {
            for (Map.Entry<String, Integer> entry : snapshot.items().entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0) {
                    firstSeen.merge(entry.getKey(), snapshot.tick(), Math::min);
                }
            }
        }
        return firstSeen;
    }

    private static boolean seen(Map<String, Long> firstSeen, String item, long tick) {
        Long first = firstSeen.get(item);
        return first != null && first <= tick;
    }

    private static String fallbackOre(HumanRecording.Snapshot snapshot, Map<String, Long> firstSeen, long tick) {
        if (snapshot == null) {
            return "copper";
        }
        String best = null;
        float bestValue = Float.MAX_VALUE;
        for (int i = 0; i < BASIC_ORES.length; i++) {
            String item = BASIC_ORES[i];
            boolean available = snapshot.item(item) > 0 || seen(firstSeen, item, tick);
            if (!available) {
                continue;
            }
            float value = snapshot.item(item) / BASIC_ORE_SCALE[i];
            if (value < bestValue) {
                bestValue = value;
                best = item;
            }
        }
        return best == null ? "copper" : best;
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}
