package mindustryai.ai;

import arc.Core;
import arc.util.Log;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.llm.Json;
import mindustryai.llm.LlmIntent;
import mindustryai.llm.LlmPrompts;
import mindustryai.llm.SuggestionLog;
import mindustryai.llm.StrategyFile;
import mindustryai.log.JsonlLog;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;
import mindustryai.order.Formation;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.Squad;
import mindustryai.order.SquadManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LLM 桥接（0.5.x，默认关闭）。
 *
 * 设计约束：
 * - 模型只输出一条高层意图 JSON，解析/校验通过后才转成 {@link Order} 交给 {@link OrderBus}；
 * - 请求在后台单线程执行，超时或失败只记日志，绝不阻塞主循环；
 * - 建造、采矿、维修仍由内置规则和真实建造体系处理，LLM 不能免费刷资源；
 * - 结果通过 {@link Core#app} 切回主线程再改游戏状态。
 *
 * 触发方式：聊天输入 `/llm 帮我守住核心`。
 */
public final class LlmBridge {

    private static final ExecutorService pool = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mindustry-ai-llm");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static final mindustryai.llm.LlmHistory history =
            new mindustryai.llm.LlmHistory(6);
    private static final SuggestionLog suggestions = new SuggestionLog(20);
    private static volatile LlmIntent.Result lastSuggestion;
    private static float nextSuggestAt;

    private LlmBridge() {
    }

    /** 提交一条自然语言指令；没有配置或正在处理时直接提示并返回。 */
    public static void ask(@Nullable Team team, String text) {
        if (team == null) {
            toast("没有可指挥的队伍");
            return;
        }
        if (text == null || text.isBlank()) {
            toast("用法：/llm 帮我守住核心");
            return;
        }
        if (!ModSettings.llmEnabled()) {
            toast("LLM 未开启：在面板打开 LLM 开关");
            return;
        }
        if (ModSettings.llmKey().isEmpty()) {
            toast("缺少 LLM key：设置环境变量 " + ModSettings.LLM_KEY_ENV);
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            toast("上一条 LLM 指令还在处理");
            return;
        }

        String request = buildRequest(team, text, false);
        toast("LLM 处理中…");

        pool.submit(() -> {
            try {
                String content = post(request);
                LlmIntent.Result intent = LlmIntent.parse(content);
                Core.app.post(() -> {
                    history.add(text, content);
                    apply(team, intent);
                });
            } catch (Throwable error) {
                Log.warn("[mindustry-ai] LLM 请求失败: @", error.toString());
                JsonlLog.event("llm-error", "reason", shortMessage(error));
                Core.app.post(() -> toast("LLM 失败，保持规则 AI：" + shortMessage(error)));
            } finally {
                busy.set(false);
            }
        });
    }

    public static void resetHistory() {
        history.clear();
    }

    public static @Nullable LlmIntent.Result lastSuggestion() {
        return lastSuggestion;
    }

    /** 应用最近一次自动建议（HUD 按钮）；执行逻辑与手动指令完全一致。 */
    public static void applySuggestion(Team team) {
        SuggestionLog.Entry pending = suggestions.lastPending();
        if (pending == null || team == null) {
            return;
        }
        suggestions.markApplied(pending.id());
        apply(team, pending.intent());
        lastSuggestion = null;
    }

    /** 拒绝最近一次建议，计入拒绝统计。 */
    public static void rejectSuggestion() {
        SuggestionLog.Entry pending = suggestions.lastPending();
        if (pending == null) {
            return;
        }
        suggestions.markRejected(pending.id());
        lastSuggestion = null;
        toast("已拒绝 LLM 建议");
    }

    /** `/llm history`：最近 3 条建议及状态。 */
    public static String historyText() {
        var recent = suggestions.recent(3);
        if (recent.isEmpty()) {
            return "还没有 LLM 建议";
        }
        StringBuilder out = new StringBuilder("最近建议：");
        for (int i = 0; i < recent.size(); i++) {
            if (i > 0) {
                out.append("；");
            }
            SuggestionLog.Entry entry = recent.get(i);
            out.append("#").append(entry.id()).append(" ")
                    .append(entry.intent().action().name());
            if (!entry.intent().reason().isEmpty()) {
                out.append("（").append(entry.intent().reason()).append("）");
            }
            out.append("，").append(switch (entry.status()) {
                case APPLIED -> "已采纳";
                case REJECTED -> "已拒绝";
                case PENDING -> "待处理";
            });
        }
        return out.toString();
    }

    public static String suggestionSummary() {
        return "采纳 " + suggestions.appliedCount() + "/" + suggestions.total();
    }

    /** 每 60 tick 调用：开启自动建议时，每 60 秒最多请求一次，只存不执行。 */
    public static void tick(Team team) {
        if (team == null || team.core() == null) {
            return;
        }
        if (!ModSettings.llmAutoSuggest() || !ModSettings.llmEnabled()
                || ModSettings.llmKey().isEmpty()) {
            return;
        }
        if (Time.time < nextSuggestAt) {
            return;
        }
        nextSuggestAt = Time.time + 60f;
        suggest(team);
    }

    private static void suggest(Team team) {
        if (!busy.compareAndSet(false, true)) {
            return;
        }

        String request = buildRequest(team, "根据当前局势给出一条最关键的下一步指令", true);

        pool.submit(() -> {
            try {
                String content = post(request);
                LlmIntent.Result intent = LlmIntent.parse(content);
                suggestions.add(intent, System.currentTimeMillis() / 1000f);
                lastSuggestion = intent;
                JsonlLog.event("llm-suggest", "reason",
                        intent.ok() ? intent.reason() : intent.error());
            } catch (Throwable error) {
                Log.warn("[mindustry-ai] LLM 建议失败: @", error.toString());
            } finally {
                busy.set(false);
            }
        });
    }

    /** 主线程：把校验过的意图落到 OrderBus / 编队 / 状态查询。 */
    private static void apply(Team team, LlmIntent.Result intent) {
        if (!intent.ok()) {
            JsonlLog.event("llm-reject", "error", intent.error());
            toast("LLM 输出无效，保持规则 AI：" + intent.error());
            return;
        }

        if (intent.action() == LlmIntent.Action.STATUS) {
            toast(CommandInput.statusText());
            return;
        }
        if (intent.action() == LlmIntent.Action.NOOP) {
            toast("LLM：不执行动作" + (intent.reason().isEmpty() ? "" : "（" + intent.reason() + "）"));
            return;
        }
        if (team.core() == null) {
            toast("核心已经不存在，忽略 LLM 指令");
            return;
        }

        float now = Time.time;
        int squad = intent.squad();

        switch (intent.action()) {
            case STANCE -> OrderBus.submit(team.id, new Order(Order.Type.STANCE,
                    Order.ALL_SQUADS, Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                    intent.stance(), Order.Source.LLM, OrderBus.LLM_TTL, now));
            case FORMATION -> {
                Squad target = SquadManager.squad(team.id, squad == 0 ? CommandInput.squad() : squad);
                if (target != null) {
                    target.formation(intent.formation() == null ? Formation.NONE : intent.formation());
                }
            }
            case CANCEL -> OrderBus.submit(team.id, new Order(Order.Type.CANCEL,
                    squad, Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                    Order.Stance.BALANCED, Order.Source.LLM, OrderBus.LLM_TTL, now));
            case MINE -> OrderBus.submit(team.id, new Order(Order.Type.MINE,
                    Order.ALL_SQUADS, Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                    Order.Stance.BALANCED, Order.Source.LLM, OrderBus.LLM_TTL, now));
            case REPAIR -> OrderBus.submit(team.id, new Order(Order.Type.REPAIR,
                    Order.ALL_SQUADS, Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                    Order.Stance.BALANCED, Order.Source.LLM, OrderBus.LLM_TTL, now));
            default -> {
                float[] point = resolvePoint(team, intent);
                if (point == null) {
                    toast("LLM 指令缺少有效目标");
                    return;
                }
                int targetUnit = resolveTarget(intent);
                Order.Type type = orderType(intent.action());
                if (type == null) {
                    toast("LLM 动作暂不支持：" + intent.action());
                    return;
                }
                boolean submitted = OrderBus.submit(team.id, new Order(type, squad,
                        point[0], point[1], targetUnit,
                        Order.Stance.BALANCED, Order.Source.LLM, OrderBus.LLM_TTL, now));
                if (!submitted) {
                    toast("指令被玩家指令挡下（人类优先）");
                    return;
                }
            }
        }

        JsonlLog.event("llm-order", "team", team.name, "action", intent.action().name(),
                "squad", squad, "reason", intent.reason());
        toast("LLM：" + intent.action().name() + (intent.reason().isEmpty() ? "" : "（" + intent.reason() + "）"));
    }

    private static @Nullable Order.Type orderType(LlmIntent.Action action) {
        return switch (action) {
            case ATTACK_MOVE -> Order.Type.ATTACK_MOVE;
            case ATTACK_TARGET -> Order.Type.ATTACK_TARGET;
            case HOLD -> Order.Type.HOLD;
            case FOLLOW -> Order.Type.FOLLOW;
            case RETREAT -> Order.Type.RETREAT;
            case RALLY -> Order.Type.RALLY;
            case MOVE -> Order.Type.MOVE;
            default -> null;
        };
    }

    /** 模型没给坐标时补一个合理默认目标（敌方核心/玩家位置/自家核心）；无可用目标返回 null。 */
    private static float[] resolvePoint(Team team, LlmIntent.Result intent) {
        if (intent.hasPosition()) {
            return new float[]{intent.x(), intent.y()};
        }

        CoreBuild core = team.core();
        Unit player = Vars.player == null ? null : Vars.player.unit();

        return switch (intent.action()) {
            case HOLD, RETREAT -> core == null ? null : new float[]{core.x, core.y};
            case ATTACK_MOVE, ATTACK_TARGET -> {
                Building enemy = OrderExecutor.nearestEnemyCore(team);
                if (enemy != null) {
                    yield new float[]{enemy.x, enemy.y};
                }
                yield core == null ? null : new float[]{core.x + 160f, core.y};
            }
            case RALLY, MOVE -> {
                if (player != null && player.isValid()) {
                    yield new float[]{player.x, player.y};
                }
                yield core == null ? null : new float[]{core.x, core.y};
            }
            default -> null;
        };
    }

    private static int resolveTarget(LlmIntent.Result intent) {
        if (intent.action() != LlmIntent.Action.FOLLOW) {
            return Order.NO_UNIT;
        }
        Unit player = Vars.player == null ? null : Vars.player.unit();
        return player != null && player.isValid() ? player.id : Order.NO_UNIT;
    }

    // ---------------- HTTP ----------------

    private static String buildRequest(Team team, String text, boolean suggestion) {
        String language = ModSettings.llmLanguage();
        String system = LlmPrompts.system(language);
        if (suggestion) {
            system += LlmPrompts.suggestionSuffix(language);
        }

        String user = suggestion
                ? LlmPrompts.suggestionUser(language, situationText(team))
                : LlmPrompts.user(language, situationText(team), text);

        // 玩家可以把偏好写进 strategy.md，内容只作为 system prompt 的补充。
        system += LlmPrompts.strategySuffix(language, strategyText());

        StringBuilder messages = new StringBuilder();
        messages.append("{\"role\":\"system\",\"content\":\"").append(escape(system)).append("\"}");
        for (mindustryai.llm.LlmHistory.Message message : history.messages()) {
            messages.append(",{\"role\":\"").append(message.role())
                    .append("\",\"content\":\"").append(escape(message.content())).append("\"}");
        }
        messages.append(",{\"role\":\"user\",\"content\":\"").append(escape(user)).append("\"}");

        return "{"
                + "\"model\":\"" + escape(ModSettings.llmModel()) + "\","
                + "\"temperature\":0.2,"
                + "\"max_tokens\":200,"
                + "\"messages\":[" + messages + "]"
                + "}";
    }

    /**
     * 读取玩家自定义策略文件 `%APPDATA%/Mindustry/mindustry-ai/strategy.md`。
     * 文件不存在或读不了时返回空串，LLM 行为不受影响。
     */
    private static String strategyText() {
        try {
            return StrategyFile.load(Core.settings.getDataDirectory()
                    .child("mindustry-ai").child("strategy.md").file().toPath());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String situationText(Team team) {
        TeamSnapshot snapshot = Observer.snapshot(team);
        String core = snapshot.core == null ? "无核心"
                : Math.round(snapshot.core.health / snapshot.core.maxHealth * 100f) + "%";

        StringBuilder out = new StringBuilder();
        out.append("队伍=").append(team.name)
                .append("，核心血量=").append(core)
                .append("，威胁=").append((int) snapshot.threat)
                .append("，单位=").append(snapshot.units)
                .append("，铜=").append(snapshot.item(Items.copper))
                .append("，铅=").append(snapshot.item(Items.lead))
                .append("，硅=").append(snapshot.item(Items.silicon))
                .append("，").append(OrderExecutor.status(team))
                .append("，姿态=").append(OrderBus.stance(team.id, Time.time).title);

        for (int i = 1; i <= SquadManager.SQUADS; i++) {
            Squad squad = SquadManager.peek(team.id, i);
            if (squad != null && !squad.isEmpty()) {
                out.append("，编队").append(i).append("=").append(squad.size()).append("人");
            }
        }
        return out.toString();
    }

    private static String post(String body) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(ModSettings.llmEndpoint()).openConnection();
        int timeout = ModSettings.llmTimeoutSeconds() * 1000;
        connection.setConnectTimeout(Math.min(timeout, 8000));
        connection.setReadTimeout(timeout);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("Authorization", "Bearer " + ModSettings.llmKey());
        connection.setDoOutput(true);

        try (OutputStream out = connection.getOutputStream()) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }

        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
        String response = readAll(stream);

        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + "：" + shortMessage(response));
        }
        return extractContent(response);
    }

    /** 从 OpenAI 兼容响应里取出 choices[0].message.content。 */
    private static String extractContent(String response) {
        Map<String, Object> root = Json.object(Json.parse(response));
        Object choicesValue = root.get("choices");
        if (!(choicesValue instanceof List<?> choices) || choices.isEmpty()) {
            throw new IllegalArgumentException("响应缺少 choices");
        }
        Map<String, Object> first = Json.object(choices.get(0));
        Map<String, Object> message = Json.object(first.get("message"));
        String content = Json.string(message, "content", "");
        if (content.isBlank()) {
            throw new IllegalArgumentException("响应内容为空");
        }
        return content;
    }

    private static String readAll(@Nullable InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String shortMessage(Throwable error) {
        String message = error.getMessage();
        return shortMessage(message == null ? error.getClass().getSimpleName() : message);
    }

    private static String shortMessage(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.replace('\n', ' ').trim();
        return trimmed.length() <= 120 ? trimmed : trimmed.substring(0, 120) + "…";
    }

    private static void toast(String text) {
        if (!Vars.headless && Vars.ui != null) {
            Vars.ui.showInfoToast(text, 4f);
        }
    }
}
