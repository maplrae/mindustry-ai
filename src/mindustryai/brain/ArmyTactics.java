package mindustryai.brain;

import java.util.Random;

/**
 * 军队战术的简易神经网络。
 *
 * 输入是 7 个归一化特征（兵力、威胁、敌方核心、平均血量、核心血量、铜、硅），
 * 输出是 3 种战术（集结 / 防守 / 进攻）。
 *
 * 核心状态用连续的核心血量表示，不再和二值的“核心受损”标志耦合；
 * “附近有没有敌人”由独立的威胁特征表达，避免两个信息互相干扰。
 *
 * 训练方式：用内置规则当“老师”生成一批确定性合成样本，离线训练一次小网络。
 * 这样既不需要外部数据，也不会联网；规则仍然是最终兜底，神经网络只在置信度足够、
 * 且不违反硬性约束时生效，保证 AI 不会因为网络输出异常而送兵。
 */
public final class ArmyTactics {

    public enum Decision {
        GATHER,
        DEFEND,
        ATTACK
    }

    public static final int FEATURES = 7;
    /** 发起进攻所需的最少战斗单位，与 ArmyCommander 保持一致。 */
    public static final int ATTACK_MIN_ARMY = 6;
    /** 低于这个置信度的网络输出直接回退到规则。 */
    public static final float MIN_CONFIDENCE = 0.55f;

    private static final long DEFAULT_SEED = 20261211L;
    private static final int TRAIN_SAMPLES = 800;
    private static final int TRAIN_EPOCHS = 240;
    private static final float TRAIN_RATE = 0.2f;
    /** 隐藏层宽度；7 个特征时 16 个隐藏单元比 12 个更容易学出“低核心血量→防守”。 */
    private static final int HIDDEN_UNITS = 16;

    private static TinyNetwork network;

    private ArmyTactics() {
    }

    /** 当前局势的原始输入，由 ArmyCommander 每轮填入。 */
    public record Situation(int army, int threat, boolean coreDamaged, boolean hasEnemyCore,
                            float avgHealth, float coreHealth, float copper, float silicon) {
    }

    /** 一次战术判断的结果，附带来源与置信度，方便日志和测试。 */
    public record Result(Decision decision, float confidence, boolean network) {
    }

    /** 合成数据集，测试里可以直接拿来算留出集准确率。 */
    public record Dataset(float[][] inputs, int[] labels) {
    }

    /** 惰性训练并缓存网络，第一次调用在游戏内只发生一次。 */
    public static synchronized TinyNetwork network() {
        if(network == null){
            network = train(DEFAULT_SEED);
        }
        return network;
    }

    /** 按固定种子训练一个网络，同一 seed 的结果完全可复现。 */
    public static TinyNetwork train(long seed) {
        Dataset data = dataset(seed ^ 0x5DEECE66DL, TRAIN_SAMPLES);
        TinyNetwork net = new TinyNetwork(FEATURES, HIDDEN_UNITS, Decision.values().length, seed);
        net.train(data.inputs(), data.labels(), TRAIN_EPOCHS, TRAIN_RATE);
        return net;
    }

    /** 生成确定性的合成局势与规则标签，不依赖游戏世界。 */
    public static Dataset dataset(long seed, int count) {
        Random random = new Random(seed);
        float[][] inputs = new float[count][];
        int[] labels = new int[count];

        for(int i = 0; i < count; i++){
            Situation situation = randomSituation(random);
            inputs[i] = features(situation);
            labels[i] = teacher(situation).ordinal();
        }

        return new Dataset(inputs, labels);
    }

    public static float[] features(Situation situation) {
        return new float[]{
                clamp01(situation.army() / 12f),
                clamp01(situation.threat() / 12f),
                situation.hasEnemyCore() ? 1f : 0f,
                clamp01(situation.avgHealth()),
                clamp01(situation.coreHealth()),
                clamp01(situation.copper() / 1000f),
                clamp01(situation.silicon() / 300f)
        };
    }

    /** 内置规则：作为训练标签，也作为异常/低置信度时的兜底。 */
    public static Decision teacher(Situation situation) {
        if(situation.coreDamaged() && situation.coreHealth() < 0.6f){
            return Decision.DEFEND;
        }
        if(situation.threat() > 0 && situation.threat() >= situation.army()){
            return Decision.DEFEND;
        }
        if(situation.army() >= ATTACK_MIN_ARMY && situation.hasEnemyCore()
                && situation.avgHealth() >= 0.5f && situation.threat() * 2 < situation.army()){
            return Decision.ATTACK;
        }
        return Decision.GATHER;
    }

    public static Result decide(Situation situation) {
        return decide(network(), situation);
    }

    /**
     * 神经网络决策：置信度不足，或输出会违反硬性约束（兵力不够就进攻、没有威胁却防守）时，
     * 回退到内置规则。这样 AI 行为有下限，同时保留网络学到的判断。
     */
    public static Result decide(TinyNetwork net, Situation situation) {
        float[] probs = net.predict(features(situation));

        int best = 0;
        for(int i = 1; i < probs.length; i++){
            if(probs[i] > probs[best]){
                best = i;
            }
        }

        Decision guess = Decision.values()[best];
        if(probs[best] < MIN_CONFIDENCE || !legal(guess, situation)){
            return new Result(teacher(situation), probs[best], false);
        }
        return new Result(guess, probs[best], true);
    }

    private static boolean legal(Decision decision, Situation situation) {
        return switch(decision){
            // 兵力不足、没有敌方核心、或被敌人压着打时不允许进攻。
            case ATTACK -> situation.army() >= ATTACK_MIN_ARMY
                    && situation.hasEnemyCore()
                    && situation.threat() < situation.army();
            // 没有威胁也没有核心受损时不允许原地防守。
            case DEFEND -> situation.coreDamaged() || situation.threat() > 0;
            case GATHER -> true;
        };
    }

    private static Situation randomSituation(Random random) {
        int army = random.nextInt(15);
        int threat = random.nextInt(15);
        boolean coreDamaged = random.nextFloat() < 0.12f;
        boolean hasEnemyCore = random.nextFloat() < 0.85f;
        float avgHealth = 0.35f + random.nextFloat() * 0.65f;
        float coreHealth = coreDamaged
                ? 0.25f + random.nextFloat() * 0.55f
                : 0.7f + random.nextFloat() * 0.3f;

        return new Situation(army, threat, coreDamaged, hasEnemyCore, avgHealth, coreHealth,
                random.nextFloat() * 1500f, random.nextFloat() * 400f);
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
