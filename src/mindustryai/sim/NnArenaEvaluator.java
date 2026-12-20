package mindustryai.sim;

import mindustryai.nn.EvolutionTrainer;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.PolicyGate;

/**
 * 自博弈/进化评估适配器：把 {@link NnBattleArena} 接到 {@link EvolutionTrainer.Arena}。
 *
 * 对手池里的规则对手（network == null）走旧规则基线；旧网络快照走它自己的多头网络 + 门控。
 * 候选网络总是控制蓝方；返回多张训练地图上的平均得分（胜 1、平 0.5、负 0）。
 */
public final class NnArenaEvaluator implements EvolutionTrainer.Arena {

    private final int mapsPerMatchup;
    private final PolicyGate.Config gateConfig;

    public NnArenaEvaluator() {
        this(2, new PolicyGate.Config());
    }

    public NnArenaEvaluator(int mapsPerMatchup, PolicyGate.Config gateConfig) {
        this.mapsPerMatchup = Math.max(1, mapsPerMatchup);
        this.gateConfig = gateConfig == null ? new PolicyGate.Config() : gateConfig;
    }

    @Override
    public float score(MultiHeadNetwork candidate, EvolutionTrainer.Opponent opponent, long seed) {
        MultiHeadNetwork red = opponent == null || opponent.isRule() ? null : opponent.network();
        float total = 0f;
        for (int i = 0; i < mapsPerMatchup; i++) {
            NnBattleArena.MatchResult result = NnBattleArena.playMatch(
                    seed + i * 1009L, candidate, red, gateConfig);
            total += result.score();
        }
        return total / mapsPerMatchup;
    }
}
