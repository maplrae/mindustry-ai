package mindustryai.role;

import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.content.UnitTypes;
import mindustry.game.Team;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustryai.AvatarManager;
import mindustryai.ModSettings;
import mindustryai.act.Actuator;
import mindustryai.ai.ArmyCommander;
import mindustryai.ai.CompanionAI;
import mindustryai.ai.SimpleBrain;
import mindustryai.log.JsonlLog;

import java.util.EnumSet;

/**
 * 角色总控：负责开关四种角色、绑定 AI 队伍、每帧调度。
 */
public final class RoleManager {

    private static final EnumSet<Role> enabled = EnumSet.noneOf(Role.class);
    private static final Interval timer = new Interval(2);
    private static final Team[] CANDIDATES = {Team.crux, Team.malis, Team.blue, Team.green, Team.sharded};

    private static @Nullable Team enemyTeam;
    private static boolean wasInGame;
    private static boolean enemyOnNextGame;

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
    }

    private static void applyEnemyRules(Team team){
        var rules = team.rules();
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

        if(enabled.contains(Role.ENEMY)){
            updateEnemy();
        }
        if(enabled.contains(Role.ALLY)){
            updateAlly();
        }
    }

    private static void updateEnemy(){
        Team team = enemyTeam();
        if(team.core() == null){
            return;
        }

        var rules = team.rules();
        if(!rules.rtsAi || rules.buildAi){
            rules.rtsAi = true;
            rules.buildAi = false;
            rules.aiCoreSpawn = true;
        }

        SimpleBrain.update(team);
        ArmyCommander.update(team);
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
        for(Unit unit : team.data().units){
            if(unit.isValid() && unit.controller() instanceof CompanionAI){
                return;
            }
        }

        Unit companion = UnitTypes.dagger.spawn(team, player.x + 32f, player.y + 16f);
        if(companion != null){
            CompanionAI ai = new CompanionAI(player.unit());
            ai.unit(companion);
            companion.controller(ai);
            Log.info("[mindustry-ai] 已为玩家生成护卫 @", companion.type.name);
            JsonlLog.event("ally-spawn", "team", team.name, "unit", companion.type.name);
        }
    }

    /** 新手/换图后重置，避免把上一局的控制器状态带进来。 */
    public static void reset(){
        if(enabled.contains(Role.PILOT)){
            AvatarManager.disable();
        }
        enabled.clear();
        enemyTeam = null;
        wasInGame = false;
        timer.clear();
        SimpleBrain.reset();
        ArmyCommander.reset();
        JsonlLog.event("role-reset");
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
        SimpleBrain.reset();
        ArmyCommander.reset();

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
