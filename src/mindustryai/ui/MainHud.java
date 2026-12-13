package mindustryai.ui;

import arc.Events;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Table;
import arc.util.Nullable;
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
import mindustryai.ai.SimpleBrain;
import mindustryai.map.SymmetricTestMap;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;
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

    private MainHud() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        Events.run(Trigger.update, MainHud::tick);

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
