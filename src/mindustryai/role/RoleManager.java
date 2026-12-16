package mindustryai.role;

import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.ai.types.CommandAI;
import mindustry.content.UnitTypes;
import mindustry.game.Team;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustryai.AvatarManager;
import mindustryai.ModSettings;
import mindustryai.ai.AllyOrders;
import mindustryai.act.Actuator;
import mindustryai.ai.ArmyCommander;
import mindustryai.ai.CompanionAI;
import mindustryai.ai.CommandInput;
import mindustryai.ai.LlmBridge;
import mindustryai.ai.OrderExecutor;
import mindustryai.ai.SimpleBrain;
import mindustryai.log.JsonlLog;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.SquadManager;

import java.util.EnumSet;

/**
 * 角色总控：负责开关四种角色、绑定 AI 队伍、每帧调度。
 */
public final class RoleManager {

    private static final EnumSet<Role> enabled = EnumSet.noneOf(Role.class);
    private static final Interval timer = new Interval(2);
    private static final Team[] CANDIDATES = {Team.crux, Team.malis, Team.blue, Team.green, Team.sharded};
    /** 玩家队伍常驻的 AI 工程单位数量。 */
    private static final int ALLY_BUILDERS = 1;

    private static @Nullable Team enemyTeam;
    private static boolean wasInGame;
    private static boolean enemyOnNextGame;

    /** 双方托管开启前玩家队伍的规则快照，关闭时原样恢复。 */
    private static boolean duelRulesSaved;
    private static boolean playerRtsAi, playerBuildAi, playerAiCoreSpawn;
    /** 双方托管只自动开一次代打；玩家自己按 WASD 交还后不再抢回。 */
    private static boolean duelPilotTried;

    private RoleManager(){
    }

    /** 内置测试图下一局自动开启敌人角色。 */
    public static void requestEnemyOnNextGame(){
        enemyOnNextGame = true;
    }

    public static boolean isEnabled(Role role){
        return enabled.contains(role);
    }

    public static void toggle(Role role){
        if(role == Role.PILOT){
            AvatarManager.toggle();
            if(AvatarManager.enabled()){
                enabled.add(Role.PILOT);
            }else{
                enabled.remove(Role.PILOT);
            }
            return;
        }

        if(enabled.contains(role)){
            disable(role);
        }else{
            enable(role);
        }
    }

    private static void enable(Role role){
        if(!Vars.state.isGame()){
            return;
        }

        // 只允许单机/本地主机；连接他人服务器时客户端不能注入 AI。
        // 调试用途可以在主面板里打开“远程多人开 AI”，默认关闭。
        if(Vars.net.client() && !Vars.net.server() && !ModSettings.allowRemoteClients()){
            Log.warn("[mindustry-ai] 当前是远程多人客户端，不允许开启 AI 角色；可在主面板打开实验性开关");
            return;
        }

        enabled.add(role);
        JsonlLog.event("role-enable", "role", role.name());

        if(role == Role.ENEMY){
            Team team = enemyTeam();
            applyEnemyRules(team);

            Log.info("[mindustry-ai] 敌人角色开启：队伍 @", team.name);
            JsonlLog.event("enemy-rules", "team", team.name,
                    "rtsAi", true, "buildAi", false, "aiCoreSpawn", true);
        }

        if(role == Role.DUEL){
            Team enemy = enemyTeam();
            applyEnemyRules(enemy);

            // 玩家队：先保存原规则，关闭时装回去。
            Team player = playerTeam();
            if(player != null && player != enemy){
                savePlayerRules(player);
                applyEnemyRules(player);
            }

            duelPilotTried = false;
            tryDuelPilot();

            Log.info("[mindustry-ai] 双方托管开启：@ ↔ @", player == null ? "玩家队" : player.name, enemy.name);
            JsonlLog.event("duel-start", "player", player == null ? "none" : player.name,
                    "enemy", enemy.name);
        }
    }

    private static void disable(Role role){
        enabled.remove(role);
        JsonlLog.event("role-disable", "role", role.name());

        if(role == Role.ENEMY){
            Team team = enemyTeam;
            if(team != null){
                clearEnemyRules(team);
                JsonlLog.event("enemy-rules", "team", team.name,
                        "rtsAi", false, "buildAi", false, "aiCoreSpawn", false);
            }
            Log.info("[mindustry-ai] 敌人角色关闭");
        }

        if(role == Role.DUEL){
            Team player = playerTeam();
            if(duelRulesSaved && player != null){
                restorePlayerRules(player);
                duelRulesSaved = false;
            }

            // 敌人角色还开着时保留它的规则，否则一并收尾。
            Team enemy = enemyTeam;
            if(enemy != null && !enabled.contains(Role.ENEMY)){
                clearEnemyRules(enemy);
            }

            if(player != null){
                SimpleBrain.reset(player);
                ArmyCommander.reset(player);
                OrderBus.clear(player.id);
                SquadManager.clearTeam(player.id);
            }
            if(enemy != null){
                SimpleBrain.reset(enemy);
                ArmyCommander.reset(enemy);
                OrderBus.clear(enemy.id);
                SquadManager.clearTeam(enemy.id);
            }
            OrderExecutor.reset();

            Log.info("[mindustry-ai] 双方托管关闭");
            JsonlLog.event("duel-stop");
        }
    }

    private static void applyEnemyRules(Team team){
        var rules = team.rules();
        // 0.6.4 纯挖矿：连原版 RTS AI / 核心出兵也关掉，避免它自己造兵进攻。
        if(!ModSettings.MILITARY_ENABLED){
            rules.rtsAi = false;
            rules.buildAi = false;
            rules.aiCoreSpawn = false;
            return;
        }
        rules.rtsAi = true;
        rules.buildAi = false;
        rules.aiCoreSpawn = true;
    }

    private static void clearEnemyRules(Team team){
        var rules = team.rules();
        rules.rtsAi = false;
        rules.buildAi = false;
        rules.aiCoreSpawn = false;
        Actuator.clear(team);
    }

    /** 每帧调用，失败或不在游戏内时自动收尾。 */
    public static void update(){
        if(!Vars.state.isGame()){
            if(wasInGame){
                reset();
            }
            return;
        }
        wasInGame = true;

        // 内置测试图开局后自动接管 AI 队伍。
        if(enemyOnNextGame){
            enemyOnNextGame = false;
            if(!enabled.contains(Role.ENEMY)){
                enable(Role.ENEMY);
            }
        }

        // 玩家用 WASD/开火接管后，代打控制器会自己关闭；从 M0 调试按钮开启时也要同步回来。
        if(AvatarManager.enabled()){
            enabled.add(Role.PILOT);
        }else{
            enabled.remove(Role.PILOT);
        }

        if(enabled.contains(Role.DUEL)){
            updateDuel();
        }else if(enabled.contains(Role.ENEMY)){
            updateEnemy();
        }
        if(enabled.contains(Role.ALLY)){
            updateAlly();

            // 队友模式下玩家队没有 ArmyCommander，编队指令仍然可以直接执行。
            if(!enabled.contains(Role.DUEL)){
                Team player = playerTeam();
                if(player != null && player.core() != null){
                    OrderExecutor.update(player);
                }
            }
        }

        // LLM 自动建议（默认关闭）：只对当前指挥对象，每 60 秒最多一次。
        Team suggestTeam = CommandInput.team();
        if(suggestTeam != null && suggestTeam.core() != null){
            LlmBridge.tick(suggestTeam);
        }
    }

    private static void updateEnemy(){
        Team team = enemyTeam();
        if(team.core() == null){
            return;
        }

        var rules = team.rules();
        if(!ModSettings.MILITARY_ENABLED){
            if(rules.rtsAi || rules.buildAi || rules.aiCoreSpawn){
                rules.rtsAi = false;
                rules.buildAi = false;
                rules.aiCoreSpawn = false;
            }
        }else if(!rules.rtsAi || rules.buildAi){
            rules.rtsAi = true;
            rules.buildAi = false;
            rules.aiCoreSpawn = true;
        }

        SimpleBrain.update(team);
        if(ModSettings.MILITARY_ENABLED){
            ArmyCommander.update(team);
            OrderExecutor.update(team);
        }
    }

    /** 双方托管：玩家队和敌方队各跑一份建造和军队状态。 */
    private static void updateDuel(){
        Team player = playerTeam();
        Team enemy = enemyTeam();

        tryDuelPilot();

        if(player != null){
            applyDuelTeam(player);
            if(player.core() != null){
                SimpleBrain.update(player);
                if(ModSettings.MILITARY_ENABLED){
                    ArmyCommander.update(player);
                    OrderExecutor.update(player);
                }
            }
        }

        if(enemy != null && enemy != player){
            applyDuelTeam(enemy);
            if(enemy.core() != null){
                SimpleBrain.update(enemy);
                if(ModSettings.MILITARY_ENABLED){
                    ArmyCommander.update(enemy);
                    OrderExecutor.update(enemy);
                }
            }
        }
    }

    /** 双方托管时两支队伍都用 RTS 规则，原版建造 AI 关闭。 */
    private static void applyDuelTeam(Team team){
        var rules = team.rules();
        if(!ModSettings.MILITARY_ENABLED){
            if(rules.rtsAi || rules.buildAi || rules.aiCoreSpawn){
                rules.rtsAi = false;
                rules.buildAi = false;
                rules.aiCoreSpawn = false;
            }
        }else if(!rules.rtsAi || rules.buildAi || !rules.aiCoreSpawn){
            rules.rtsAi = true;
            rules.buildAi = false;
            rules.aiCoreSpawn = true;
        }
    }

    /** 双方托管开启后接管玩家单位；玩家自己按 WASD 交还后不再抢回。 */
    private static void tryDuelPilot(){
        if(!ModSettings.MILITARY_ENABLED){
            return;
        }
        if(duelPilotTried || AvatarManager.enabled()){
            duelPilotTried = true;
            return;
        }

        Player player = Vars.player;
        if(player == null || player.dead() || player.unit() == null){
            return;
        }

        duelPilotTried = true;
        AvatarManager.enable();
    }

    /** 记住玩家队伍的原版规则，关闭双方托管时恢复。 */
    private static void savePlayerRules(Team team){
        if(duelRulesSaved){
            return;
        }
        var rules = team.rules();
        playerRtsAi = rules.rtsAi;
        playerBuildAi = rules.buildAi;
        playerAiCoreSpawn = rules.aiCoreSpawn;
        duelRulesSaved = true;
    }

    private static void restorePlayerRules(Team team){
        var rules = team.rules();
        rules.rtsAi = playerRtsAi;
        rules.buildAi = playerBuildAi;
        rules.aiCoreSpawn = playerAiCoreSpawn;
        Actuator.clear(team);
        JsonlLog.event("duel-rules", "team", team.name, "restored", true);
    }

    private static void updateAlly(){
        if(!timer.get(0, 240f)){
            return;
        }

        Player player = Vars.player;
        if(player == null || player.dead() || player.unit() == null){
            return;
        }

        Team team = player.team();

        // AI 队友：给玩家队伍常驻一台 Poly 工程兵，帮玩家一起建造。
        var core = team.core();
        if(core != null){
            Actuator.ensureBuilders(team, core, ALLY_BUILDERS);
            // 采矿/维修指令直接翻译成真实建造：补钻机、补维修器。
            if(ModSettings.MILITARY_ENABLED){
                AllyOrders.update(team, core);
            }
        }

        if(!ModSettings.MILITARY_ENABLED){
            return;
        }

        for(Unit unit : team.data().units){
            if(unit.isValid() && unit.controller() instanceof CompanionAI){
                return;
            }
        }

        // 护卫不再免费生成战斗单位：接管一台已经在场的友军 Dagger（由工厂真实生产或地图原有），
        // 玩家/LLM 正在指挥的单位不动。
        Unit companion = null;
        float now = Time.time;
        for(Unit unit : team.data().units){
            if(!unit.isValid() || unit.isPlayer() || unit == player.unit()){
                continue;
            }
            if(unit.type != UnitTypes.dagger || !(unit.controller() instanceof CommandAI)){
                continue;
            }
            int squad = SquadManager.squadIndex(unit.id);
            Order order = OrderBus.current(team.id, squad, now);
            if(order != null && order.source != Order.Source.AI
                    && order.type != Order.Type.STANCE){
                continue;
            }
            companion = unit;
            break;
        }

        if(companion != null){
            CompanionAI ai = new CompanionAI(player.unit());
            ai.unit(companion);
            companion.controller(ai);
            Log.info("[mindustry-ai] 已接管友军 @ 作为护卫", companion.type.name);
            JsonlLog.event("ally-companion", "team", team.name, "unit", companion.type.name);
        }
    }

    /**
     * 读档/读图后重新挂载控制器。
     *
     * AI controller 是 transient 的，读档后单位上的控制器会丢；这里清掉上一局的
     * 经济与军队状态，下一拍 {@link #update()} 会按仍然开启的角色重新接管玩家单位、
     * 重新挂上场内友军并继续建造，不会带着旧地图的坐标乱跑。
     */
    public static void reattachAfterLoad(){
        if(!Vars.state.isGame()){
            return;
        }
        AvatarManager.disable();
        SimpleBrain.reset();
        ArmyCommander.reset();
        OrderBus.resetAll();
        SquadManager.resetAll();
        OrderExecutor.reset();
        // 旧地图的队伍/代打快照与规则快照都失效，按新读入的地图重新判定。
        enemyTeam = null;
        duelPilotTried = false;
        duelRulesSaved = false;
        // 单位 id 读档后已变，编队由 OrderExecutor 重新分配；这里恢复玩家选过的编队号/姿态。
        CommandInput.restore();
        CommandInput.validateTarget();
        timer.clear();
        wasInGame = true;
        Log.info("[mindustry-ai] 读档完成：AI 控制器已重挂，经济与军队状态重置");
        JsonlLog.event("controller-reattach");
    }

    /** 新手/换图后重置，避免把上一局的控制器状态带进来。 */
    public static void reset(){
        if(enabled.contains(Role.PILOT)){
            AvatarManager.disable();
        }
        enabled.clear();
        enemyTeam = null;
        wasInGame = false;
        duelRulesSaved = false;
        duelPilotTried = false;
        timer.clear();
        SimpleBrain.reset();
        ArmyCommander.reset();
        OrderBus.resetAll();
        SquadManager.resetAll();
        OrderExecutor.reset();
        JsonlLog.event("role-reset");
    }

    /** 玩家队伍；没有玩家时退回地图默认队伍。 */
    public static @Nullable Team playerTeam(){
        if(Vars.player != null){
            return Vars.player.team();
        }
        return Vars.state.rules.defaultTeam;
    }

    public static Team enemyTeam(){
        if(enemyTeam == null){
            Team playerTeam = Vars.player == null ? Vars.state.rules.defaultTeam : Vars.player.team();
            Team preferred = Vars.state.rules.waves || Vars.state.rules.attackMode
                    ? Vars.state.rules.waveTeam : Team.crux;

            // 生存模式的 waveTeam 通常没有核心；优先挑一个真的有核心的队伍。
            if(preferred != playerTeam && preferred.core() != null){
                enemyTeam = preferred;
            }else{
                for(Team candidate : CANDIDATES){
                    if(candidate != playerTeam && candidate.core() != null){
                        enemyTeam = candidate;
                        break;
                    }
                }
                if(enemyTeam == null){
                    enemyTeam = preferred;
                }
            }
        }
        return enemyTeam;
    }

    public static void cycleEnemyTeam(){
        Team current = enemyTeam();
        Team playerTeam = Vars.player == null ? Vars.state.rules.defaultTeam : Vars.player.team();

        int start = 0;
        for(int i = 0; i < CANDIDATES.length; i++){
            if(CANDIDATES[i] == current){
                start = i;
                break;
            }
        }

        Team next = null;

        // 第一轮只挑有核心的队伍，避免切过去后 AI 因为没有核心而闲置。
        for(int i = 1; i <= CANDIDATES.length; i++){
            Team candidate = CANDIDATES[(start + i) % CANDIDATES.length];
            if(candidate != playerTeam && candidate != current && candidate.core() != null){
                next = candidate;
                break;
            }
        }
        // 实在没有带核心的队伍，就允许切到空队，等它以后有核心再接管。
        for(int i = 1; next == null && i <= CANDIDATES.length; i++){
            Team candidate = CANDIDATES[(start + i) % CANDIDATES.length];
            if(candidate != playerTeam && candidate != current){
                next = candidate;
                break;
            }
        }

        if(next == null){
            Log.info("[mindustry-ai] 没有可切换的 AI 队伍");
            return;
        }

        boolean on = enabled.contains(Role.ENEMY);
        if(on){
            // 先把旧队伍的 RTS/核心生成关掉并清理未完成计划，避免两个 AI 队伍同时开工。
            clearEnemyRules(current);
        }

        enemyTeam = next;
        SimpleBrain.reset(current);
        SimpleBrain.reset(next);
        ArmyCommander.reset(current);
        ArmyCommander.reset(next);

        if(on){
            applyEnemyRules(next);
        }

        boolean hasCore = next.core() != null;
        JsonlLog.event("enemy-team", "team", next.name, "core", hasCore);
        Log.info("[mindustry-ai] AI 队伍切换为 @（有核心：@）", next.name, hasCore);
    }

    public static String teamName(){
        return enemyTeam().name;
    }

    public static String status(Role role){
        return isEnabled(role) ? "开" : "关";
    }
}
