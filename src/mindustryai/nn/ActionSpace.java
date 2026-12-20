package mindustryai.nn;

/**
 * 多头网络的离散动作空间（0.6.12）：建造 / 军队 / 目标 / 布局四个头。
 *
 * 同时提供动作掩码（{@link Mask}）：每个头在当前局势下哪些动作合法由规则或执行层给出，
 * 网络只负责在合法动作里打分；门控会拒绝选中非法动作的输出并回退规则。
 */
public final class ActionSpace {

    public enum BuildAction {
        HOLD("保持"),
        MINE_COPPER("采铜"),
        MINE_LEAD("采铅"),
        MINE_COAL("采煤"),
        MINE_SAND("采沙"),
        PROCESS_GRAPHITE("石墨压机"),
        PROCESS_SILICON("硅熔炉"),
        POWER_COAL("燃煤发电"),
        KILN_GLASS("玻璃窑炉");

        public final String title;

        BuildAction(String title) {
            this.title = title;
        }
    }

    public enum ArmyAction {
        GATHER("集结"),
        DEFEND("防守"),
        ATTACK("进攻"),
        RETREAT("撤退");

        public final String title;

        ArmyAction(String title) {
            this.title = title;
        }
    }

    public enum TargetAction {
        NONE("无目标"),
        NEAREST_THREAT("最近威胁"),
        ENEMY_CORE("敌方核心"),
        OWN_CORE("我方核心"),
        ORE_FIELD("矿区"),
        EXPANSION("扩张点");

        public final String title;

        TargetAction(String title) {
            this.title = title;
        }
    }

    public enum LayoutAction {
        DIRECT("直达"),
        CROSS_JUNCTION("交叉器"),
        DETOUR("绕行"),
        ROUTER_BRANCH("路由器分线"),
        BRIDGE("传送带桥");

        public final String title;

        LayoutAction(String title) {
            this.title = title;
        }
    }

    public static final int HEADS = 4;
    public static final int BUILD = 0;
    public static final int ARMY = 1;
    public static final int TARGET = 2;
    public static final int LAYOUT = 3;

    public static final String[] HEAD_NAMES = {"build", "army", "target", "layout"};
    public static final int[] HEAD_SIZES = {
            BuildAction.values().length,
            ArmyAction.values().length,
            TargetAction.values().length,
            LayoutAction.values().length
    };

    private ActionSpace() {
    }

    public static int headSize(int head) {
        return head >= 0 && head < HEADS ? HEAD_SIZES[head] : 0;
    }

    public static int totalActions() {
        int total = 0;
        for (int size : HEAD_SIZES) {
            total += size;
        }
        return total;
    }

    public static String actionName(int head, int action) {
        if (action < 0 || action >= headSize(head)) {
            return "?";
        }
        return switch (head) {
            case BUILD -> BuildAction.values()[action].title;
            case ARMY -> ArmyAction.values()[action].title;
            case TARGET -> TargetAction.values()[action].title;
            case LAYOUT -> LayoutAction.values()[action].title;
            default -> "?";
        };
    }

    /**
     * 每个头的合法动作掩码。
     *
     * 数组维度固定为 [HEADS][headSize]，越界查询按不允许处理。
     */
    public static final class Mask {

        private final boolean[][] allowed = new boolean[HEADS][];

        public Mask() {
            for (int head = 0; head < HEADS; head++) {
                allowed[head] = new boolean[HEAD_SIZES[head]];
            }
        }

        public static Mask all() {
            Mask mask = new Mask();
            for (int head = 0; head < HEADS; head++) {
                for (int action = 0; action < HEAD_SIZES[head]; action++) {
                    mask.allowed[head][action] = true;
                }
            }
            return mask;
        }

        public static Mask none() {
            return new Mask();
        }

        public static Mask of(boolean[][] source) {
            Mask mask = new Mask();
            if (source != null) {
                for (int head = 0; head < Math.min(HEADS, source.length); head++) {
                    if (source[head] == null) {
                        continue;
                    }
                    for (int action = 0; action < Math.min(HEAD_SIZES[head], source[head].length); action++) {
                        mask.allowed[head][action] = source[head][action];
                    }
                }
            }
            return mask;
        }

        public Mask copy() {
            return of(allowed);
        }

        public Mask allow(int head, int action, boolean value) {
            if (head >= 0 && head < HEADS && action >= 0 && action < HEAD_SIZES[head]) {
                allowed[head][action] = value;
            }
            return this;
        }

        public Mask allowOnly(int head, int... actions) {
            if (head < 0 || head >= HEADS) {
                return this;
            }
            for (int action = 0; action < HEAD_SIZES[head]; action++) {
                allowed[head][action] = false;
            }
            if (actions != null) {
                for (int action : actions) {
                    if (action >= 0 && action < HEAD_SIZES[head]) {
                        allowed[head][action] = true;
                    }
                }
            }
            return this;
        }

        public boolean isAllowed(int head, int action) {
            return head >= 0 && head < HEADS
                    && action >= 0 && action < HEAD_SIZES[head]
                    && allowed[head][action];
        }

        public int allowedCount(int head) {
            if (head < 0 || head >= HEADS) {
                return 0;
            }
            int count = 0;
            for (boolean value : allowed[head]) {
                if (value) {
                    count++;
                }
            }
            return count;
        }

        public boolean hasAllowed(int head) {
            return allowedCount(head) > 0;
        }

        public int firstAllowed(int head) {
            if (head < 0 || head >= HEADS) {
                return 0;
            }
            for (int action = 0; action < HEAD_SIZES[head]; action++) {
                if (allowed[head][action]) {
                    return action;
                }
            }
            return 0;
        }

        /**
         * 在合法动作里取概率最大的一个；没有合法动作或概率为空时返回 fallback
         * （fallback 本身不合法时退到第一个合法动作）。
         */
        public int sanitize(int head, float[] probs, int fallback) {
            if (head < 0 || head >= HEADS) {
                return 0;
            }
            if (!hasAllowed(head)) {
                return fallback;
            }
            if (probs == null || probs.length == 0) {
                return isAllowed(head, fallback) ? fallback : firstAllowed(head);
            }
            int best = -1;
            float bestValue = Float.NEGATIVE_INFINITY;
            for (int action = 0; action < HEAD_SIZES[head] && action < probs.length; action++) {
                if (allowed[head][action] && probs[action] > bestValue) {
                    bestValue = probs[action];
                    best = action;
                }
            }
            if (best >= 0) {
                return best;
            }
            return isAllowed(head, fallback) ? fallback : firstAllowed(head);
        }

        /** 把每个头的掩码压成一个整数位集（每个头最多 32 个动作）。 */
        public int encode(int head) {
            if (head < 0 || head >= HEADS) {
                return 0;
            }
            int bits = 0;
            for (int action = 0; action < HEAD_SIZES[head] && action < 32; action++) {
                if (allowed[head][action]) {
                    bits |= 1 << action;
                }
            }
            return bits;
        }

        public static Mask decode(int[] bitmasks) {
            Mask mask = new Mask();
            if (bitmasks != null) {
                for (int head = 0; head < Math.min(HEADS, bitmasks.length); head++) {
                    for (int action = 0; action < HEAD_SIZES[head] && action < 32; action++) {
                        if ((bitmasks[head] & (1 << action)) != 0) {
                            mask.allowed[head][action] = true;
                        }
                    }
                }
            }
            return mask;
        }
    }
}
