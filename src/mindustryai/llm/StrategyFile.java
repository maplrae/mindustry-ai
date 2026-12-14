package mindustryai.llm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 本地策略文件（借鉴 mindustry-ai-player 的 RAG 思路，简化为直接注入）。
 *
 * 玩家可以把自己偏好的打法写进 `mindustry-ai/strategy.md`，内容会附加到
 * LLM 的 system prompt 里；文件不存在、读不了或为空时直接忽略。
 *
 * 纯 Java，可离线测试。
 */
public final class StrategyFile {

    public static final int DEFAULT_LIMIT = 1200;

    private StrategyFile() {
    }

    public static String load(Path path, int maxChars) {
        if (path == null || maxChars <= 0) {
            return "";
        }
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            return "";
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                return "";
            }
            if (text.length() <= maxChars) {
                return text;
            }
            return text.substring(0, maxChars).trim() + "…";
        } catch (Exception ignored) {
            return "";
        }
    }

    public static String load(Path path) {
        return load(path, DEFAULT_LIMIT);
    }
}
