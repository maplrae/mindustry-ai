package mindustryai.ui;

import arc.Events;
import arc.Core;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Table;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.game.EventType.Trigger;
import mindustry.game.Team;
import mindustry.ui.Styles;
import mindustryai.ModInfo;
import mindustryai.ModSettings;
import mindustryai.Difficulty;
import mindustryai.SpeedControl;
import mindustryai.act.Actuator;
import mindustryai.ai.ArmyCommander;
import mindustryai.ai.CommandInput;
import mindustryai.ai.LlmBridge;
import mindustryai.ai.OrderExecutor;
import mindustryai.ai.SimpleBrain;
import mindustryai.map.SymmetricTestMap;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;
import mindustryai.order.Formation;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.Squad;
import mindustryai.order.SquadManager;
import mindustryai.role.Role;
import mindustryai.role.RoleManager;

import java.util.EnumMap;
import java.util.Map;

/**
 * M1 主面板：版本、四角色开关、AI 队伍状态、核心资源、威胁和建造队列。
 *
 * 辅助角色开启时，屏幕左上角还会显示一个精简状态条。
 */
public final class MainHud {

    private static boolean installed;
    private static int tickCounter;

    private static Dialog dialog;
    private static final Map<Role, TextButton> roleButtons = new EnumMap<>(Role.class);
    private static Label statusLabel;
    private static TextButton remoteButton;
    private static TextButton speedButton;
    private static TextButton difficultyButton;
    private static Table overlayRoot;
    private static Label overlayLabel;
    private static TextButton commandTargetButton;
    private static TextButton llmButton;
    private static TextButton llmAutoButton;
    private static Label llmSuggestionLabel;
    private static final TextButton[] squadButtons = new TextButton[5];
    private static final Map<Order.Stance, TextButton> stanceButtons =
            new EnumMap<>(Order.Stance.class);
    private static final Map<Formation, TextButton> formationButtons =
            new EnumMap<>(Formation.class);
    private static Label commandStatusLabel;

    private MainHud() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        Events.run(Trigger.update, MainHud::tick);
        Events.run(Trigger.update, MainHud::hotkeys);

        TextButton button = new TextButton("AI 面板", Styles.defaultt);
        button.clicked(MainHud::showDialog);

        Table root = new Table();
        root.setFillParent(true);
        root.top().right();
        root.touchable = Touchable.childrenOnly;
        root.add(button).size(104f, 42f).padTop(140f).padRight(120f);

        Vars.ui.hudGroup.addChild(root);

        overlayRoot = new Table();
        overlayRoot.setFillParent(true);
        overlayRoot.top().left();
        overlayRoot.touchable = Touchable.childrenOnly;

        Table box = new Table();
        box.background(Styles.black6);
        overlayLabel = new Label("", Styles.defaultLabel);
        box.add(overlayLabel).pad(10f).left();
        overlayRoot.add(box).padTop(96f).padLeft(10f);
        overlayRoot.visible = false;

        Vars.ui.hudGroup.addChild(overlayRoot);
    }

    private static void showDialog() {
        if (dialog == null) {
            buildDialog();
        }

        refreshDialog();
        dialog.show();
    }

    private static void buildDialog() {
        Dialog out = new Dialog("Mindustry AI · M3 指挥面板", Styles.defaultDialog);
        out.cont.defaults().pad(4f);

        out.cont.add("版本 " + ModInfo.VERSION + " · " + ModInfo.BUILD_TIME).left().row();
        out.cont.add("目标 Mindustry v8 build 160.8").left().row();
        out.cont.image().color(arc.graphics.Color.gray).height(1f).growX().pad(8f).row();

        Table roles = new Table();
        int index = 0;
        for (Role role : Role.values()) {
            TextButton button = new TextButton("", Styles.defaultt);
            button.clicked(() -> {
                RoleManager.toggle(role);
                refreshDialog();
            });
            roleButtons.put(role, button);
            roles.add(button).size(270f, 42f).pad(3f);
            if (++index % 2 == 0) {
                roles.row();
            }
        }
        out.cont.add(roles).row();

        out.cont.button("内置对称测试图（一键开局）", Styles.defaultt, () -> {
            out.hide();
            Vars.ui.showConfirm("内置对称测试图",
                    "会结束当前游戏，进入内置对称测试图，并自动开启敌人 AI。\n"
                            + "双方各有两个核心区，AI 不开无限资源。",
                    SymmetricTestMap::play);
        }).size(548f, 42f).padTop(6f).row();

        out.cont.button("切换 AI 队伍", Styles.defaultt, () -> {
            RoleManager.cycleEnemyTeam();
            refreshDialog();
        }).size(270f, 40f).padTop(6f).row();

        remoteButton = new TextButton("", Styles.defaultt);
        remoteButton.clicked(() -> {
            ModSettings.setAllowRemoteClients(!ModSettings.allowRemoteClients());
            refreshDialog();
        });
        out.cont.add(remoteButton).size(270f, 40f).padTop(4f).row();

        speedButton = new TextButton("", Styles.defaultt);
        speedButton.clicked(() -> {
            SpeedControl.cycle();
            refreshDialog();
        });
        out.cont.add(speedButton).size(270f, 40f).padTop(4f).row();

        difficultyButton = new TextButton("", Styles.defaultt);
        difficultyButton.clicked(() -> {
            Difficulty next = Difficulty.next();
            ModSettings.setDifficulty(next.ordinal());
            refreshDialog();
        });
        out.cont.add(difficultyButton).size(270f, 40f).padTop(4f).row();

        out.cont.image().color(arc.graphics.Color.gray).height(1f).growX().pad(8f).row();

        Table command = new Table();
        command.add(new Label("指挥（编队 1–4，快捷键 1–4）", Styles.defaultLabel))
                .left().colspan(2).row();

        commandTargetButton = new TextButton("", Styles.defaultt);
        commandTargetButton.clicked(() -> {
            CommandInput.toggleTargetTeam();
            refreshDialog();
        });
        command.add(commandTargetButton).size(548f, 38f).pad(3f).colspan(2).row();

        llmButton = new TextButton("", Styles.defaultt);
        llmButton.clicked(() -> {
            ModSettings.setLlmEnabled(!ModSettings.llmEnabled());
            refreshDialog();
        });
        command.add(llmButton).size(404f, 38f).pad(3f);

        TextButton llmSettings = new TextButton("LLM 设置", Styles.defaultt);
        llmSettings.clicked(MainHud::showLlmSettings);
        command.add(llmSettings).size(140f, 38f).pad(3f).row();

        llmSuggestionLabel = new Label("", Styles.defaultLabel);
        llmSuggestionLabel.setWrap(true);
        command.add(llmSuggestionLabel).width(404f).left().pad(3f);

        TextButton applySuggestion = new TextButton("采纳", Styles.defaultt);
        applySuggestion.clicked(() -> {
            LlmBridge.applySuggestion(CommandInput.team());
            refreshDialog();
        });
        command.add(applySuggestion).size(66f, 38f).pad(3f);

        TextButton rejectSuggestion = new TextButton("拒绝", Styles.defaultt);
        rejectSuggestion.clicked(() -> {
            LlmBridge.rejectSuggestion();
            refreshDialog();
        });
        command.add(rejectSuggestion).size(66f, 38f).pad(3f).row();

        llmAutoButton = new TextButton("", Styles.defaultt);
        llmAutoButton.clicked(() -> {
            ModSettings.setLlmAutoSuggest(!ModSettings.llmAutoSuggest());
            refreshDialog();
        });
        command.add(llmAutoButton).size(548f, 34f).pad(3f).colspan(2).row();

        for (int i = 1; i <= 4; i++) {
            int squadIndex = i;
            TextButton button = new TextButton("", Styles.defaultt);
            button.clicked(() -> {
                CommandInput.selectSquad(squadIndex);
                refreshDialog();
            });
            squadButtons[i] = button;
            command.add(button).size(134f, 36f).pad(3f);
            if (i % 4 == 0) {
                command.row();
            }
        }

        int stanceIndex = 0;
        for (Order.Stance stance : Order.Stance.values()) {
            TextButton button = new TextButton("", Styles.defaultt);
            button.clicked(() -> {
                CommandInput.stance(stance);
                refreshDialog();
            });
            stanceButtons.put(stance, button);
            command.add(button).size(134f, 36f).pad(3f);
            if (++stanceIndex % 4 == 0) {
                command.row();
            }
        }

        int formationIndex = 0;
        for (Formation formation : Formation.values()) {
            TextButton button = new TextButton("", Styles.defaultt);
            button.clicked(() -> {
                CommandInput.formation(formation);
                refreshDialog();
            });
            formationButtons.put(formation, button);
            command.add(button).size(134f, 36f).pad(3f);
            if (++formationIndex % 4 == 0) {
                command.row();
            }
        }

        command.button("集结", Styles.defaultt, CommandInput::rally).size(134f, 36f).pad(3f);
        command.button("进攻", Styles.defaultt, CommandInput::attack).size(134f, 36f).pad(3f);
        command.button("防守", Styles.defaultt, CommandInput::defend).size(134f, 36f).pad(3f);
        command.button("跟随", Styles.defaultt, CommandInput::follow).size(134f, 36f).pad(3f);
        command.row();
        command.button("移动", Styles.defaultt, CommandInput::moveToPlayer).size(134f, 36f).pad(3f);
        command.button("采矿", Styles.defaultt, CommandInput::mine).size(134f, 36f).pad(3f);
        command.button("维修", Styles.defaultt, CommandInput::repair).size(134f, 36f).pad(3f);
        command.button("取消", Styles.defaultt, CommandInput::cancel).size(134f, 36f).pad(3f);
        command.row();

        commandStatusLabel = new Label("", Styles.defaultLabel);
        commandStatusLabel.setWrap(true);
        command.add(commandStatusLabel).width(548f).left().colspan(2).padTop(4f).row();
        out.cont.add(command).row();

        statusLabel = new Label("", Styles.defaultLabel);
        statusLabel.setWrap(true);
        out.cont.add(statusLabel).width(560f).left().padTop(8f).row();

        Label hint = new Label("提示：敌人/双方托管会接管对应队伍的经济和建造，只使用真实材料和真实施工时间；"
                + "加速只放大每帧推进的游戏时间。", Styles.defaultLabel);
        hint.setWrap(true);
        out.cont.add(hint).width(560f).left().padTop(6f).row();

        out.addCloseButton();
        out.keyDown(KeyCode.escape, out::hide);
        dialog = out;
    }

    private static void tick() {
        if (++tickCounter < 15) {
            return;
        }
        tickCounter = 0;

        if (dialog != null) {
            refreshDialog();
        }
        refreshOverlay();
    }

    /** 刷新指挥页：编队人数、当前指令、姿态高亮。 */
    private static void refreshCommand() {
        if (commandTargetButton == null) {
            return;
        }
        if (!Vars.state.isGame()) {
            commandTargetButton.setText("指挥：未进入游戏");
            return;
        }

        Team target = CommandInput.team();
        if (target == null) {
            commandTargetButton.setText("指挥对象：无");
            return;
        }

        boolean playerTeam = target == RoleManager.playerTeam();
        commandTargetButton.setText("指挥对象：" + target.name
                + (playerTeam ? "（玩家队）" : "（AI 队伍）") + " · 点击切换");

        if (llmButton != null) {
            String key = ModSettings.llmKey();
            llmButton.setText("LLM：" + (ModSettings.llmEnabled() ? "开" : "关")
                    + (key.isEmpty() ? "（缺少 key，设置环境变量 " + ModSettings.LLM_KEY_ENV + "）"
                    : "（聊天 /llm 帮我守住核心）"));
        }

        if (llmSuggestionLabel != null) {
            var suggestion = LlmBridge.lastSuggestion();
            llmSuggestionLabel.setText(suggestion == null || !suggestion.ok() ? ""
                    : "LLM 建议：" + suggestion.action().name()
                    + (suggestion.reason().isEmpty() ? "" : "（" + suggestion.reason() + "）"));
        }

        if (llmAutoButton != null) {
            llmAutoButton.setText("自动建议：" + (ModSettings.llmAutoSuggest() ? "开（每 60 秒）" : "关")
                    + " · " + LlmBridge.suggestionSummary());
        }

        float now = Time.time;
        for (int i = 1; i <= 4; i++) {
            TextButton button = squadButtons[i];
            if (button == null) {
                continue;
            }
            Squad squad = SquadManager.peek(target.id, i);
            int size = squad == null ? 0 : squad.size();
            Order order = OrderBus.exact(target.id, i, now);
            String mark = CommandInput.squad() == i ? "▶ " : "";
            String type = order == null ? "" : " · " + order.type.title;
            button.setText(mark + "编队 " + i + "（" + size + type + "）");
        }

        Order.Stance stance = OrderBus.stance(target.id);
        for (Map.Entry<Order.Stance, TextButton> entry : stanceButtons.entrySet()) {
            boolean active = entry.getKey() == stance;
            entry.getValue().setText((active ? "● " : "") + entry.getKey().title);
        }

        Squad current = SquadManager.peek(target.id, CommandInput.squad());
        Formation formation = current == null ? Formation.NONE : current.formation();
        for (Map.Entry<Formation, TextButton> entry : formationButtons.entrySet()) {
            boolean active = entry.getKey() == formation;
            entry.getValue().setText((active ? "● " : "") + "队形 " + entry.getKey().title);
        }

        Order order = OrderBus.current(target.id, CommandInput.squad(), now);
        commandStatusLabel.setText("当前指令："
                + (order == null ? "无（自动决策）" : order.describe())
                + "  ·  " + OrderExecutor.status(target));
    }

    /** LLM 配置：依次填写 endpoint、model、key（留空则用环境变量）。 */
    private static void showLlmSettings() {
        Vars.ui.showTextInput("LLM Endpoint", "OpenAI 兼容接口，例如 https://api.openai.com/v1/chat/completions",
                200, ModSettings.llmEndpoint(), endpoint -> {
                    ModSettings.setLlmEndpoint(endpoint.isBlank()
                            ? ModSettings.DEFAULT_LLM_ENDPOINT : endpoint.trim());
                    Vars.ui.showTextInput("LLM Model", "例如 gpt-4o-mini", 80,
                            ModSettings.llmModel(), model -> {
                                ModSettings.setLlmModel(model.isBlank()
                                        ? ModSettings.DEFAULT_LLM_MODEL : model.trim());
                                Vars.ui.showTextInput("LLM Key",
                                        "留空则使用环境变量 " + ModSettings.LLM_KEY_ENV,
                                        200, "", key -> {
                                            ModSettings.setLlmKey(key.trim());
                                            refreshDialog();
                                        });
                            });
                });
    }

    /** 快捷键 1–4 选编队；聊天框打开时不抢按键。 */
    private static void hotkeys() {
        if (!Vars.state.isGame() || Vars.ui == null) {
            return;
        }
        if (Vars.ui.chatfrag != null && Vars.ui.chatfrag.shown()) {
            return;
        }

        if (Core.input.keyTap(KeyCode.num1)) {
            selectSquad(1);
        } else if (Core.input.keyTap(KeyCode.num2)) {
            selectSquad(2);
        } else if (Core.input.keyTap(KeyCode.num3)) {
            selectSquad(3);
        } else if (Core.input.keyTap(KeyCode.num4)) {
            selectSquad(4);
        }
    }

    private static void selectSquad(int index) {
        CommandInput.selectSquad(index);
        if (dialog != null && dialog.isShown()) {
            refreshDialog();
        }
    }

    private static void refreshDialog() {
        for (Role role : Role.values()) {
            TextButton button = roleButtons.get(role);
            if (button != null) {
                button.setText(role.title + "：" + (RoleManager.isEnabled(role) ? "开" : "关"));
            }
        }

        if (remoteButton != null) {
            remoteButton.setText("远程多人开 AI：" + (ModSettings.allowRemoteClients() ? "开" : "关") + "（实验性）");
        }
        if (speedButton != null) {
            speedButton.setText("游戏速度：" + SpeedControl.speed() + "x");
        }
        if (difficultyButton != null) {
            difficultyButton.setText("AI 难度：" + Difficulty.current().title);
        }

        refreshCommand();

        if (statusLabel == null) {
            return;
        }

        if (!Vars.state.isGame()) {
            statusLabel.setText("未进入游戏。进入存档或自定义地图后再开启角色。");
            return;
        }

        Team team = RoleManager.enemyTeam();

        if (RoleManager.isEnabled(Role.DUEL)) {
            statusLabel.setText("双方托管\n"
                    + teamLine(RoleManager.playerTeam()) + "\n"
                    + teamLine(team));
            return;
        }

        TeamSnapshot snapshot = Observer.snapshot(team);

        statusLabel.setText(
                "AI 队伍：" + team.name + "\n"
                        + snapshot.itemSummary() + "\n"
                        + snapshot.shortStatus() + "\n"
                        + ArmyCommander.status(team) + "\n"
                        + "建造队列：" + team.data().plans.size + "  ·  工程单位："
                        + Actuator.countBuilders(team)
                        + "  ·  状态：" + SimpleBrain.phaseName(team)
                        + "/" + SimpleBrain.stageName(team)
                        + "  ·  布局：" + SimpleBrain.layoutName(team)
                        + "  ·  局势：" + SimpleBrain.situationName(team));
    }

    /** 一支队伍在双方托管面板里的简要状态。 */
    private static String teamLine(@Nullable Team team) {
        if (team == null) {
            return "无队伍";
        }
        return team.name + " · " + Observer.snapshot(team).itemSummary()
                + "\n  " + ArmyCommander.status(team)
                + " · 阶段 " + SimpleBrain.stageName(team)
                + " · 布局 " + SimpleBrain.layoutName(team)
                + " · 局势 " + SimpleBrain.situationName(team)
                + " · 队列 " + team.data().plans.size
                + " · 工程 " + Actuator.countBuilders(team);
    }

    private static void refreshOverlay() {
        if (overlayRoot == null) {
            return;
        }

        boolean show = Vars.state.isGame() && RoleManager.isEnabled(Role.ASSIST);
        overlayRoot.visible = show;
        if (!show) {
            return;
        }

        Team team = RoleManager.enemyTeam();
        TeamSnapshot snapshot = Observer.snapshot(team);
        overlayLabel.setText("AI " + team.name + " · " + snapshot.itemSummary()
                + "\n" + snapshot.shortStatus() + " · 阶段 " + SimpleBrain.stageName(team)
                + " · 布局 " + SimpleBrain.layoutName(team)
                + " · 局势 " + SimpleBrain.situationName(team)
                + "\n" + ArmyCommander.status(team)
                + " · 速度 " + SpeedControl.speed() + "x");
    }
}
