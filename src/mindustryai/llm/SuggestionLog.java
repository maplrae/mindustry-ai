package mindustryai.llm;

import java.util.ArrayList;
import java.util.List;

/**
 * LLM 建议历史与采纳统计（纯 Java，可离线测试）。
 *
 * 只保留最近若干条；每条记录动作、理由、时间和状态（待处理/已采纳/已拒绝），
 * 用于 HUD 显示“采纳 x/y”和 `/llm history` 回放。
 */
public final class SuggestionLog {

    public enum Status {
        PENDING, APPLIED, REJECTED
    }

    public record Entry(int id, LlmIntent.Result intent, float time, Status status) {
    }

    private final int limit;
    private final List<Entry> entries = new ArrayList<>();
    private int nextId = 1;
    private int applied;
    private int rejected;

    public SuggestionLog(int limit) {
        this.limit = Math.max(1, limit);
    }

    public synchronized Entry add(LlmIntent.Result intent, float time) {
        Entry entry = new Entry(nextId++, intent, time, Status.PENDING);
        entries.add(entry);
        while (entries.size() > limit) {
            entries.remove(0);
        }
        return entry;
    }

    public synchronized Entry last() {
        return entries.isEmpty() ? null : entries.get(entries.size() - 1);
    }

    /** 最近一条仍是待处理的建议，没有则返回 null。 */
    public synchronized Entry lastPending() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (entry.status() == Status.PENDING) {
                return entry;
            }
        }
        return null;
    }

    public synchronized boolean markApplied(int id) {
        return mark(id, Status.APPLIED);
    }

    public synchronized boolean markRejected(int id) {
        return mark(id, Status.REJECTED);
    }

    public synchronized int appliedCount() {
        return applied;
    }

    public synchronized int rejectedCount() {
        return rejected;
    }

    public synchronized int total() {
        return applied + rejected;
    }

    /** 最近 count 条，按时间从旧到新。 */
    public synchronized List<Entry> recent(int count) {
        int from = Math.max(0, entries.size() - Math.max(0, count));
        return new ArrayList<>(entries.subList(from, entries.size()));
    }

    public synchronized void clear() {
        entries.clear();
        applied = 0;
        rejected = 0;
    }

    private boolean mark(int id, Status status) {
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.id() != id || entry.status() != Status.PENDING) {
                continue;
            }
            entries.set(i, new Entry(entry.id(), entry.intent(), entry.time(), status));
            if (status == Status.APPLIED) {
                applied++;
            } else if (status == Status.REJECTED) {
                rejected++;
            }
            return true;
        }
        return false;
    }
}
