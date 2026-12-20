package mindustryai.nn;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 规则教师（0.6.12）：给 v2 特征向量打四个头的标签，用来做行为克隆和 DAgger。
 *
 * 教师只依赖 {@link NnWorldView} 的特征做阈值判断，不依赖游戏对象；
 * 这样离线数据、游戏内兜底和 DAgger 采样可以共用同一套规则。
 */
public final class RuleTeacher {

    private RuleTeacher() {
    }

    /** 返回四个头的规则动作（顺序与 {@link ActionSpace} 一致）。 */
    public static int[] ruleActions(NnWorldView view) {
        if (view == null) {
            return new int[]{0, 0, 0, 0};
        }
        return new int[]{
                build(view).ordinal(),
                army(view).ordinal(),
                target(view).ordinal(),
                layout(view).ordinal()
        };
    }

    public static ActionSpace.BuildAction build(NnWorldView v) {
        if (v.get(NnWorldView.PLAN_COUNT) > 0.35f
                || v.get(NnWorldView.BUILDER_BUSY) > 0.85f) {
            return ActionSpace.BuildAction.HOLD;
        }
        // 燃料优先：发电机和压机/熔炉都吃煤，煤断了补多少电都没用。
        if (v.get(NnWorldView.COAL) < 0.18f) {
            return ActionSpace.BuildAction.MINE_COAL;
        }
        if (v.get(NnWorldView.POWER_SATISFACTION) < 0.5f) {
            return ActionSpace.BuildAction.POWER_COAL;
        }
        if (v.get(NnWorldView.COPPER) < 0.18f) {
            return ActionSpace.BuildAction.MINE_COPPER;
        }
        if (v.get(NnWorldView.SAND) < 0.18f) {
            return ActionSpace.BuildAction.MINE_SAND;
        }
        if (v.get(NnWorldView.LEAD) < 0.18f) {
            return ActionSpace.BuildAction.MINE_LEAD;
        }
        if (v.get(NnWorldView.GRAPHITE) < 0.15f) {
            return ActionSpace.BuildAction.PROCESS_GRAPHITE;
        }
        if (v.get(NnWorldView.SILICON) < 0.15f) {
            return ActionSpace.BuildAction.PROCESS_SILICON;
        }
        if (v.get(NnWorldView.METAGLASS) < 0.12f) {
            return ActionSpace.BuildAction.KILN_GLASS;
        }
        return ActionSpace.BuildAction.HOLD;
    }

    public static ActionSpace.ArmyAction army(NnWorldView v) {
        if (v.get(NnWorldView.CORE_HEALTH) < 0.2f
                && v.get(NnWorldView.THREAT) > 0.5f) {
            return ActionSpace.ArmyAction.RETREAT;
        }
        if (v.get(NnWorldView.THREAT) > 0.15f
                || v.get(NnWorldView.CORE_HEALTH) < 0.5f) {
            return ActionSpace.ArmyAction.DEFEND;
        }
        if (v.get(NnWorldView.ARMY_RATIO) > 0.7f) {
            return ActionSpace.ArmyAction.ATTACK;
        }
        return ActionSpace.ArmyAction.GATHER;
    }

    public static ActionSpace.TargetAction target(NnWorldView v) {
        if (v.get(NnWorldView.THREAT) > 0.25f) {
            return ActionSpace.TargetAction.NEAREST_THREAT;
        }
        if (v.get(NnWorldView.CORE_HEALTH) < 0.35f) {
            return ActionSpace.TargetAction.OWN_CORE;
        }
        if (v.get(NnWorldView.ARMY_RATIO) > 0.62f) {
            return ActionSpace.TargetAction.ENEMY_CORE;
        }
        if (v.get(NnWorldView.ORE_COPPER) < 0.08f) {
            return ActionSpace.TargetAction.ORE_FIELD;
        }
        if (v.get(NnWorldView.DIFFICULTY) > 0.66f) {
            return ActionSpace.TargetAction.EXPANSION;
        }
        return ActionSpace.TargetAction.NONE;
    }

    public static ActionSpace.LayoutAction layout(NnWorldView v) {
        if (v.get(NnWorldView.THREAT) > 0.5f) {
            return ActionSpace.LayoutAction.BRIDGE;
        }
        if (v.get(NnWorldView.PLAN_COUNT) > 0.45f) {
            return ActionSpace.LayoutAction.DETOUR;
        }
        if (v.get(NnWorldView.ORE_TITANIUM) > 0.4f) {
            return ActionSpace.LayoutAction.CROSS_JUNCTION;
        }
        if (v.get(NnWorldView.ECON_PHASE) > 0.55f) {
            return ActionSpace.LayoutAction.ROUTER_BRANCH;
        }
        return ActionSpace.LayoutAction.DIRECT;
    }

    /**
     * 生成确定性的合成训练集。
     *
     * 建造动作按 9 个类别轮转采样：纯随机特征下 KILN/石墨等动作样本极少，
     * 网络会把它们全猜成多数类；这里显式构造触发目标动作的世界状态，其余特征保持随机，
     * 保证每个建造动作都有足够样本，同时不破坏四个头之间的相关性。
     */
    public static List<DecisionSample> dataset(int count, long seed) {
        Random random = new Random(seed);
        List<DecisionSample> samples = new ArrayList<>(Math.max(0, count));
        ActionSpace.BuildAction[] buildActions = ActionSpace.BuildAction.values();
        for (int i = 0; i < count; i++) {
            NnWorldView view = randomWorldForBuild(buildActions[i % buildActions.length], random);
            samples.add(DecisionSample.of(view, ruleActions(view), i * 0.5f));
        }
        return samples;
    }

    private static NnWorldView randomWorldForBuild(ActionSpace.BuildAction action, Random random) {
        float[] f = randomWorld(random).values();
        // 只固定与本动作相关的优先级前置条件，其余特征保持随机：
        // 让网络见到“多个资源同时偏低”的状态，学会 coal → power → copper → sand → lead → ... 的优先级，
        // 而不是只见过“除目标外其它资源都很高”的简单样本。
        f[NnWorldView.PLAN_COUNT] = 0f;
        f[NnWorldView.BUILDER_BUSY] = 0f;
        switch (action) {
            case HOLD -> f[NnWorldView.PLAN_COUNT] = 0.6f;
            case MINE_COAL -> f[NnWorldView.COAL] = 0.05f;
            case POWER_COAL -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.2f;
            }
            case MINE_COPPER -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.05f;
            }
            case MINE_SAND -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SAND] = 0.05f;
            }
            case MINE_LEAD -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SAND] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.LEAD] = 0.05f;
            }
            case PROCESS_GRAPHITE -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SAND] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.LEAD] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.GRAPHITE] = 0.05f;
            }
            case PROCESS_SILICON -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SAND] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.LEAD] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SILICON] = 0.05f;
            }
            case KILN_GLASS -> {
                f[NnWorldView.COAL] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.POWER_SATISFACTION] = 0.6f + random.nextFloat() * 0.3f;
                f[NnWorldView.COPPER] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SAND] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.LEAD] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.GRAPHITE] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.SILICON] = 0.3f + random.nextFloat() * 0.5f;
                f[NnWorldView.METAGLASS] = 0.05f;
            }
        }
        return NnWorldView.of(f);
    }

    /** 随机一个归一化世界状态（用于离线预训练和测试，不依赖游戏进程）。 */
    public static NnWorldView randomWorld(Random random) {
        float[] f = new float[NnWorldView.FEATURES];
        for (int i = 0; i < f.length; i++) {
            f[i] = random.nextFloat();
        }

        int army = random.nextInt(21);
        int enemy = random.nextInt(21);
        f[NnWorldView.ARMY] = NnWorldView.clamp01(army / 20f);
        f[NnWorldView.ENEMY] = NnWorldView.clamp01(enemy / 20f);
        f[NnWorldView.ARMY_RATIO] = NnWorldView.ratio(army, enemy);
        f[NnWorldView.GROUND] = NnWorldView.clamp01(army / 20f);
        f[NnWorldView.AIR] = NnWorldView.clamp01(random.nextInt(6) / 5f);
        f[NnWorldView.ARMY_HEALTH] = 0.35f + random.nextFloat() * 0.65f;
        f[NnWorldView.ENEMY_CORE] = random.nextFloat() < 0.7f ? 1f : 0f;

        float coreHealth = random.nextFloat();
        f[NnWorldView.CORE_HEALTH] = coreHealth;
        f[NnWorldView.CORE_DAMAGED] = coreHealth < 0.6f && random.nextFloat() < 0.5f ? 1f : 0f;
        f[NnWorldView.THREAT] = random.nextFloat();
        f[NnWorldView.THREAT_PRESSURE] = NnWorldView.clamp01(
                f[NnWorldView.THREAT] / Math.max(0.25f, f[NnWorldView.ARMY] + 0.25f));

        float coalOre = random.nextFloat();
        f[NnWorldView.ORE_COPPER] = random.nextFloat();
        f[NnWorldView.ORE_LEAD] = random.nextFloat();
        f[NnWorldView.ORE_COAL] = coalOre;
        f[NnWorldView.ORE_SAND] = random.nextFloat();
        f[NnWorldView.ORE_TITANIUM] = random.nextFloat();

        f[NnWorldView.MATCH_TIME] = random.nextFloat();
        f[NnWorldView.DIFFICULTY] = random.nextFloat();
        f[NnWorldView.WAVE] = random.nextFloat();
        return NnWorldView.of(f);
    }
}
