package mindustryai.llm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * LLM 多轮对话历史（纯 Java，可离线测试）。
 *
 * 只保留最近若干条消息，避免上下文无限增长；裁剪时尽量成对移除
 * （user + assistant），保证历史从 user 消息开头。
 */
public final class LlmHistory {

    public record Message(String role, String content) {
    }

    private final int limit;
    private final ArrayDeque<Message> messages = new ArrayDeque<>();

    public LlmHistory(int limit) {
        this.limit = Math.max(0, limit);
    }

    public void add(String user, String assistant) {
        if (limit == 0) {
            return;
        }
        messages.addLast(new Message("user", user == null ? "" : user));
        messages.addLast(new Message("assistant", assistant == null ? "" : assistant));
        trim();
    }

    public List<Message> messages() {
        return new ArrayList<>(messages);
    }

    public void clear() {
        messages.clear();
    }

    public int size() {
        return messages.size();
    }

    private void trim() {
        while (messages.size() > limit) {
            messages.removeFirst();
        }
        // 裁剪后如果开头是 assistant，再移除一条，保证从 user 开始。
        if (!messages.isEmpty() && "assistant".equals(messages.peekFirst().role())) {
            messages.removeFirst();
        }
    }
}
