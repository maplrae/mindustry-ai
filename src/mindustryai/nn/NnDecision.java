package mindustryai.nn;

/**
 * 多头网络的一次联合决策：四个头的动作 + 置信度 + 是否真的来自网络。
 *
 * {@code network=false} 表示门控回退到了规则，{@link #reason()} 记录回退原因，
 * 方便日志、HUD 显示 {@code brain=nn/rule} 和离线统计回退率。
 */
public record NnDecision(int[] actions, float confidence, boolean network, Reason reason) {

    public enum Reason {
        OK("网络"),
        NO_NETWORK("无网络"),
        LOW_CONFIDENCE("置信度不足"),
        ILLEGAL_ACTION("非法动作"),
        SUDDEN_CHANGE("局势剧变");

        public final String title;

        Reason(String title) {
            this.title = title;
        }
    }

    public NnDecision {
        actions = actions == null ? new int[ActionSpace.HEADS] : actions.clone();
        if (actions.length != ActionSpace.HEADS) {
            throw new IllegalArgumentException("决策动作数应为 " + ActionSpace.HEADS + "，实际 " + actions.length);
        }
        confidence = Float.isNaN(confidence) ? 0f : Math.max(0f, Math.min(1f, confidence));
    }

    @Override
    public int[] actions() {
        return actions.clone();
    }

    public int action(int head) {
        return head >= 0 && head < actions.length ? actions[head] : 0;
    }

    public String describe() {
        StringBuilder out = new StringBuilder();
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            if (head > 0) {
                out.append(" / ");
            }
            out.append(ActionSpace.HEAD_NAMES[head]).append(':')
                    .append(ActionSpace.actionName(head, actions[head]));
        }
        out.append(" [").append(network ? "nn" : "rule").append("] ")
                .append(reason.title)
                .append(" 置信度 ").append(Math.round(confidence * 100f)).append('%');
        return out.toString();
    }
}
