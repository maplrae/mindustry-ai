package mindustryai.debug;

import arc.Events;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Table;
import mindustry.Vars;
import mindustry.game.EventType.Trigger;
import mindustry.ui.Styles;
import mindustryai.AvatarManager;

/**
 * M0 游戏内调试入口：右上角一个按钮，点开是技术验证动作列表。
 *
 * 面板内容放进滚动区，并额外提供固定在底部的“关闭菜单”，
 * 这样在小窗口或高 UI 缩放下也不会因为内容超出屏幕而找不到退出入口。
 */
public final class DebugHud {

    /** 是否显示右上角的“AI 调试”入口；临时构建可以关掉，代打和 M0 清理仍会运行。 */
    private static final boolean SHOW_PANEL = true;

    private static boolean installed;

    private DebugHud() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        Events.run(Trigger.update, AvatarManager::update);
        Events.run(Trigger.update, M0Tests::update);

        if(!SHOW_PANEL){
            return;
        }

        TextButton button = new TextButton("AI 调试", Styles.defaultt);
        button.clicked(DebugHud::showDialog);

        Table root = new Table();
        root.setFillParent(true);
        root.top().right();
        root.touchable = Touchable.childrenOnly;
        root.add(button).size(104f, 42f).padTop(140f).padRight(10f);

        Vars.ui.hudGroup.addChild(root);
    }

    private static void showDialog() {
        Dialog dialog = new Dialog("Mindustry AI · M0 调试", Styles.defaultDialog);

        Table content = new Table();
        content.defaults().width(380f).pad(4f);

        content.add("目标版本：v8 build 160.8").left().row();
        content.add("M0 只验证底层能力，不是最终玩法。").left().row();
        content.image().color(Color.gray).height(1f).pad(8f).row();

        // 每个测试项执行后自动收起面板，避免挡住游戏画面。
        content.button(AvatarManager.enabled() ? "代打：开启中（点击关闭）" : "代打：自主作战 + 辅助建造",
                Styles.defaultt, () -> {
                    AvatarManager.toggle();
                    dialog.hide();
                }).size(380f, 44f).row();

        content.button("生成友军 Dagger（跟随/自动攻击）", Styles.defaultt, () -> {
            M0Tests.spawnAlly();
            dialog.hide();
        }).size(380f, 44f).row();

        content.button("生成敌军 Dagger（鼠标位置）", Styles.defaultt, () -> {
            M0Tests.spawnEnemy();
            dialog.hide();
        }).size(380f, 44f).row();

        content.button("Crux RTS AI：只读状态（接管队伍固定关闭）", Styles.defaultt, () -> {
            M0Tests.toggleCruxRts();
            dialog.hide();
        }).size(380f, 44f).row();

        content.button("测试真实建造（铜墙 + Poly）", Styles.defaultt, () -> {
            M0Tests.testBuild();
            dialog.hide();
        }).size(380f, 44f).row();

        content.button("测试工厂生产（地面工厂 → Dagger）", Styles.defaultt, () -> {
            M0Tests.testFactory();
            dialog.hide();
        }).size(380f, 44f).row();

        Label hint = new Label("提示：代打开启后自动作战、帮你施工排队的建筑；"
                + "按 WASD 或鼠标开火会立即交还控制。", Styles.defaultLabel);
        hint.setWrap(true);
        content.add(hint).width(380f).left().padTop(8f).row();

        ScrollPane pane = new ScrollPane(content);
        pane.setScrollingDisabled(true, false);
        pane.setFadeScrollBars(false);

        dialog.cont.add(pane).width(400f).maxHeight(360f).row();
        dialog.cont.button("关闭菜单", Styles.defaultt, dialog::hide)
                .size(380f, 46f).padTop(6f).row();

        dialog.addCloseButton();
        dialog.keyDown(KeyCode.escape, dialog::hide);
        dialog.show();
    }
}
