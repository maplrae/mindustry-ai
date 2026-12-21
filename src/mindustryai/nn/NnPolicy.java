package mindustryai.nn;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 运行时共享策略（0.6.12）：只做前向推理和门控，不在主循环里训练。
 *
 * 默认未就绪时直接返回规则；后台预训练完成且开关打开后再用网络输出，
 * 置信度不足/非法动作/局势剧变仍由 {@link PolicyGate} 回退规则。
 */
public final class NnPolicy {

    public static final long DEFAULT_SEED = 20261220L;
    public static final int HIDDEN1 = 32;
    public static final int HIDDEN2 = 20;

    private static volatile MultiHeadNetwork shared;
    private static volatile boolean ready;
    private static volatile boolean pretraining;
    private static final PolicyGate.State state = new PolicyGate.State();
    private static final PolicyGate.Config config = new PolicyGate.Config();

    private NnPolicy() {
    }

    /** 后台预训练共享模型（纯 Java，不阻塞主循环）；完成后置 ready。 */
    public static synchronized void pretrainShared(int trainCount, int epochs) {
        MultiHeadNetwork network = new MultiHeadNetwork(NnWorldView.FEATURES, HIDDEN1, HIDDEN2,
                ActionSpace.HEAD_SIZES, DEFAULT_SEED);
        BehaviorCloner.pretrain(network, trainCount, Math.max(64, trainCount / 5),
                epochs, 0.01f, DEFAULT_SEED);
        shared = network;
        ready = true;
    }

    /**
     * 运行时按需后台加载或预训练（例如聊天 `/ai nn on` 刚打开开关）：
     * 优先读取离线保存的权重文件（`mindustry-ai/nn-v2-human.bin`，没有则 `nn-v2.bin`），
     * 没有文件再后台预训练；只启动一次守护线程，主循环继续用规则兜底。
     */
    public static synchronized void loadOrPretrainAsync(Path modelPath, int trainCount, int epochs) {
        if (ready || pretraining) {
            return;
        }
        pretraining = true;
        Thread thread = new Thread(() -> {
            try {
                boolean loaded = false;
                try {
                    if (modelPath != null && Files.isRegularFile(modelPath)) {
                        shared = MultiHeadNetwork.load(modelPath);
                        ready = true;
                        loaded = true;
                    }
                } catch (Throwable ignored) {
                    // 权重文件损坏就回退到重新预训练。
                }
                if (!loaded) {
                    try {
                        pretrainShared(trainCount, epochs);
                    } catch (Throwable ignored) {
                        // 预训练失败时保持 ready=false，运行时会继续用规则。
                    }
                }
            } finally {
                pretraining = false;
            }
        }, "mindustry-ai-nn-v2");
        thread.setDaemon(true);
        thread.start();
    }

    public static void ensurePretrainAsync(int trainCount, int epochs) {
        loadOrPretrainAsync(null, trainCount, epochs);
    }

    /** 读取离线自学习/进化保存的权重；成功后就绪。 */
    public static synchronized boolean loadShared(Path modelPath) throws IOException {
        if (modelPath == null || !Files.isRegularFile(modelPath)) {
            return false;
        }
        shared = MultiHeadNetwork.load(modelPath);
        ready = true;
        return true;
    }

    /** 保存当前共享权重到二进制文件。 */
    public static synchronized void saveShared(Path modelPath) throws IOException {
        MultiHeadNetwork network = shared;
        if (network == null) {
            throw new IllegalStateException("还没有可保存的网络");
        }
        Path parent = modelPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        network.save(modelPath);
    }

    public static boolean pretraining() {
        return pretraining;
    }

    public static boolean ready() {
        return ready;
    }

    public static MultiHeadNetwork shared() {
        return shared;
    }

    public static PolicyGate.State state() {
        return state;
    }

    public static PolicyGate.Config config() {
        return config;
    }

    /** 门控决策；网络未就绪时返回规则动作并记一次回退。 */
    public static NnDecision decide(NnWorldView view, ActionSpace.Mask mask, int[] ruleActions) {
        MultiHeadNetwork network = ready ? shared : null;
        return PolicyGate.decide(network, view == null ? null : view.values(),
                mask, ruleActions, state, config);
    }

    public static void reset() {
        shared = null;
        ready = false;
        state.reset();
    }

    /** HUD/日志：当前实际来源标签（默认关闭或未就绪时显示 rule）。 */
    public static String brainLabel(boolean enabled) {
        if (!enabled || !ready) {
            return "rule";
        }
        return state.lastReason() == NnDecision.Reason.OK ? "nn" : "rule";
    }

    public static String statusText(boolean enabled) {
        if (!enabled) {
            return "NN：关闭（规则）";
        }
        if (!ready) {
            return "NN：加载/训练中（规则）";
        }
        return "NN：brain=" + brainLabel(true) + "，回退率 "
                + Math.round(state.fallbackRate() * 100f) + "%";
    }
}
