package mindustryai.schedule;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工单 06：建造组件级运行时开关与预设档位（纯 Java，无游戏依赖，可离线测试）。
 *
 * 替代 {@code ModSettings.MINING_ONLY} / {@code MILITARY_ENABLED} 这两个编译期常量：
 * 每个建造组件有独立开关（持久化到 Core.settings 由 ModSettings 负责），预设档位是
 * 一组组件开关的具名组合；切换预设即时改写全部组件开关。
 *
 * 7 个正式组件（票 05 决议）：基础采矿、基础加工、电力、高级加工、单位工厂、防御维修、高级挖矿。
 * 4 个预设：
 * - economy-only：基础采矿 + 基础加工 + 电力 + 高级加工；
 * - industrial：economy-only + 防御维修；
 * - full-military（1.0 默认）：全部组件（高级挖矿默认关，由后续票 14 决定手动开启）；
 * - legacy-0.6：迁移期对照档（旧阶段表路径；Contract 阶段删除，留下删除标记）。
 */
public final class BuildPreset {

    /** 7 个建造组件 id。 */
    public enum ComponentId {
        BASIC_MINING("基础采矿"),
        BASIC_PROCESSING("基础加工"),
        POWER("电力"),
        ADVANCED_PROCESSING("高级加工"),
        UNIT_FACTORY("单位工厂"),
        DEFENSE("防御维修"),
        ADVANCED_MINING("高级挖矿");

        public final String title;

        ComponentId(String title) {
            this.title = title;
        }
    }

    /** 4 个预设档位。 */
    public enum Preset {
        ECONOMY_ONLY("economy-only"),
        INDUSTRIAL("industrial"),
        FULL_MILITARY("full-military"),
        LEGACY_0_6("legacy-0.6");

        public final String id;

        Preset(String id) {
            this.id = id;
        }
    }

    /** 正式默认档（1.0）。 */
    public static final Preset DEFAULT_PRESET = Preset.FULL_MILITARY;

    private BuildPreset() {
    }

    /** 预设的组件开关集合（每次返回新集合，调用方可安全修改）。 */
    public static Set<ComponentId> components(Preset preset) {
        Set<ComponentId> set = EnumSet.noneOf(ComponentId.class);
        switch (preset) {
            case ECONOMY_ONLY -> {
                set.add(ComponentId.BASIC_MINING);
                set.add(ComponentId.BASIC_PROCESSING);
                set.add(ComponentId.POWER);
                set.add(ComponentId.ADVANCED_PROCESSING);
            }
            case INDUSTRIAL -> {
                set.addAll(components(Preset.ECONOMY_ONLY));
                set.add(ComponentId.DEFENSE);
            }
            case FULL_MILITARY -> {
                set.addAll(components(Preset.INDUSTRIAL));
                set.add(ComponentId.UNIT_FACTORY);
                // 高级挖矿在 1.0 默认关（spec:101 票 14），full-military 不含它。
            }
            case LEGACY_0_6 -> {
                // 迁移期对照档：旧阶段表路径。组件开关沿用 0.6.12 编译期行为（只挖矿/加工/发电/窑炉）。
                set.addAll(components(Preset.ECONOMY_ONLY));
            }
        }
        return set;
    }

    /** 预设下某组件默认是否启用。 */
    public static boolean defaultEnabled(Preset preset, ComponentId id) {
        return components(preset).contains(id);
    }

    /** 预设的展示名（含中文）。 */
    public static String title(Preset preset) {
        return switch (preset) {
            case ECONOMY_ONLY -> "纯经济（economy-only）";
            case INDUSTRIAL -> "工业（industrial）";
            case FULL_MILITARY -> "全军工（full-military）";
            case LEGACY_0_6 -> "旧版对照（legacy-0.6）";
        };
    }

    /** 解析预设名（大小写/下划线/连字符宽松）；未知返回 null。 */
    public static Preset parse(String name) {
        if (name == null) {
            return null;
        }
        String n = name.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (n) {
            case "economy-only", "economy", "economyonly", "纯经济", "经济" -> Preset.ECONOMY_ONLY;
            case "industrial", "工业" -> Preset.INDUSTRIAL;
            case "full-military", "fullmilitary", "full", "military", "全军工", "军工" -> Preset.FULL_MILITARY;
            case "legacy-0.6", "legacy-06", "legacy", "旧版", "旧阶段" -> Preset.LEGACY_0_6;
            default -> null;
        };
    }

    /** 解析组件 id（英文 id 或中文名，大小写宽松）；未知返回 null。 */
    public static ComponentId parseComponent(String name) {
        if (name == null) {
            return null;
        }
        String n = name.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (ComponentId id : ComponentId.values()) {
            if (id.name().toLowerCase(Locale.ROOT).replace('_', '-').equals(n)
                    || id.title.equals(name.trim())) {
                return id;
            }
        }
        return switch (n) {
            case "mining", "挖矿", "采矿" -> ComponentId.BASIC_MINING;
            case "processing", "加工", "基础加工" -> ComponentId.BASIC_PROCESSING;
            case "power", "发电" -> ComponentId.POWER;
            case "advanced-processing", "advancedprocessing", "advanced", "窑炉", "高级加工" -> ComponentId.ADVANCED_PROCESSING;
            case "unit-factory", "factory", "unitfactory", "工厂", "单位工厂" -> ComponentId.UNIT_FACTORY;
            case "defense", "defence", "防御", "防御维修", "维修" -> ComponentId.DEFENSE;
            case "advanced-mining", "advancedmining", "钛矿", "高级挖矿" -> ComponentId.ADVANCED_MINING;
            default -> null;
        };
    }

    /**
     * 纯状态：当前预设 + 各组件显式开关。ModSettings 只负责把这份状态读写到 Core.settings。
     *
     * 语义：
     * - 切换预设 → 把所有组件开关重写为该预设的默认值（持久化由调用方完成）；
     * - 单组件切换 → 只改该组件（预设 id 保留，展示为"自定义"由调用方判断）；
     * - 查询开关 → 优先读显式值，缺失时回落到当前预设默认值。
     */
    public static final class State {
        private Preset preset = DEFAULT_PRESET;
        private final Map<ComponentId, Boolean> explicit = new EnumMap<>(ComponentId.class);

        public Preset preset() {
            return preset;
        }

        /** 组件当前是否启用（显式值优先，否则预设默认）。 */
        public boolean enabled(ComponentId id) {
            Boolean v = explicit.get(id);
            return v != null ? v : defaultEnabled(preset, id);
        }

        /** 某组件是否被单独改过（与预设默认不同）。 */
        public boolean overridden(ComponentId id) {
            return explicit.containsKey(id) && !explicit.get(id).equals(defaultEnabled(preset, id));
        }

        /** 切换预设：清空全部显式覆盖并套用预设默认值。 */
        public void applyPreset(Preset next) {
            if (next == null) {
                return;
            }
            preset = next;
            explicit.clear();
            for (ComponentId id : ComponentId.values()) {
                explicit.put(id, defaultEnabled(next, id));
            }
        }

        /** 单组件开关（只改这一个；不影响其他组件与预设 id）。 */
        public void setEnabled(ComponentId id, boolean value) {
            if (id == null) {
                return;
            }
            explicit.put(id, value);
        }

        /** 旧版对照档：是否走旧阶段表路径（仅 legacy-0.6 为 true）。 */
        public boolean legacyPipeline() {
            return preset == Preset.LEGACY_0_6;
        }

        /** 预设是否被单组件覆盖过（展示用：切换过单组件后预设 id 仍保留，但视为自定义）。 */
        public boolean customized() {
            for (ComponentId id : ComponentId.values()) {
                if (overridden(id)) {
                    return true;
                }
            }
            return false;
        }

        /** 是否任何军事组件（单位工厂或防御维修）启用。 */
        public boolean militaryEnabled() {
            return enabled(ComponentId.UNIT_FACTORY) || enabled(ComponentId.DEFENSE);
        }

        /** 从持久化值恢复：预设 + 每个组件的显式布尔（缺省用预设默认）。 */
        public void load(Preset savedPreset, Map<ComponentId, Boolean> savedComponents) {
            preset = savedPreset != null ? savedPreset : DEFAULT_PRESET;
            explicit.clear();
            if (savedComponents != null) {
                for (ComponentId id : ComponentId.values()) {
                    Boolean v = savedComponents.get(id);
                    if (v != null) {
                        explicit.put(id, v);
                    }
                }
            }
            // 补齐缺失项为预设默认（让 enabled() 语义明确，也便于持久化回写）。
            for (ComponentId id : ComponentId.values()) {
                explicit.putIfAbsent(id, defaultEnabled(preset, id));
            }
        }

        /** 导出显式开关表（持久化用）。 */
        public Map<ComponentId, Boolean> export() {
            return new EnumMap<>(explicit);
        }
    }

    /**
     * 旧版对照档的删除标记（票 24 Contract 阶段删除整个 legacy-0.6 执行路径）。
     * 保留在此处作为显式清单，避免遗忘。
     */
    @Deprecated
    public static final String LEGACY_PRESET_REMOVAL_NOTE =
            "legacy-0.6 仅 0.7-0.8 迁移期对照；票 24 Contract 阶段删除（含 State.legacyPipeline 分支）";
}
