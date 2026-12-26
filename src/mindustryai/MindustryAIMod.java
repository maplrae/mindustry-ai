package mindustryai;

import arc.Events;
import arc.util.Log;
import arc.util.Threads;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.game.EventType.PlayerChatEvent;
import mindustry.game.EventType.SaveLoadEvent;
import mindustry.game.EventType.Trigger;
import mindustry.mod.Mod;
import mindustryai.ai.ChatDispatch;
import mindustryai.brain.ArmyTactics;
import mindustryai.brain.LayoutTactics;
import mindustryai.debug.DebugHud;
import mindustryai.role.RoleManager;
import mindustryai.server.ServerMiningTest;
import mindustryai.ui.MainHud;

/**
 * Mindustry AI 指挥官 - mod 入口。
 *
 * M3：四角色开关、队伍观察、真实建造、分矿与维护、军队指挥、内置对称测试图。
 */
public class MindustryAIMod extends Mod {

    public MindustryAIMod() {
        // 专用服务器测试入口：只有 -Dmindustryai.serverTest=true 时才注册。
        ServerMiningTest.install();

        // ClientLoadEvent 只在客户端触发；专用服务器不会加载 UI 相关类。
        Events.on(ClientLoadEvent.class, event -> {
            Log.info("[mindustry-ai] 已加载版本 @", ModInfo.VERSION);

            DebugHud.install();
            MainHud.install();
            SpeedControl.install();

            // 角色调度和代打更新都走 Trigger.update；代打先注册，保证交还状态先同步。
            Events.run(Trigger.update, RoleManager::update);

            // 0.6.0：世界状态评估网络在后台预训练，完成前不干预决策。
            // 0.6.4 临时：纯挖矿阶段不训练军队网络，省下启动 CPU。
            if (ModSettings.militaryEnabled()) {
                Thread worldThread = new Thread(
                        () -> mindustryai.brain.WorldModel.pretrainShared(1200, 250),
                        "mindustry-ai-world");
                worldThread.setDaemon(true);
                worldThread.start();
            }

            // 读档后 controller 是 transient 的，重新挂载并重建上一局的状态。
            Events.on(SaveLoadEvent.class, loaded -> RoleManager.reattachAfterLoad());

            // 聊天指令：/ai attack、/ai 防守、/ai stance 保守、/ai status …
            Events.on(PlayerChatEvent.class, chat -> ChatDispatch.handle(chat.player, chat.message));

            // 神经网络训练是纯 Java 的，放后台预热，避免第一次决策时卡帧。
            if (ModSettings.militaryEnabled()) {
                Threads.daemon("mindustry-ai-nn", ArmyTactics::network);
            }
            Threads.daemon("mindustry-ai-layout-nn", LayoutTactics::trainIfNeeded);

            // 0.6.12：多头网络 v2 默认关闭；打开后后台预训练，主循环只推理。
            if (ModSettings.nnEnabled()) {
                mindustryai.nn.NnPolicy.loadOrPretrainAsync(ModSettings.nnModelPath(), 1200, 120);
            }
        });
    }
}
