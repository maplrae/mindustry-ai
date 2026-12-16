package mindustryai.ai;

import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.act.Actuator;
import mindustryai.log.JsonlLog;

/**
 * 队友（ALLY）的采矿/维修指令。
 *
 * 这里不直接给队友单位发“去挖矿/去修”的动作，而是把指令翻译成真实建造：
 * 采矿 -> 在核心附近的矿上排队一台钻机；维修 -> 在受损建筑旁排队一台维修器。
 * 材料和施工都走玩家队伍自己的工程单位，核心物资只用于建造。
 */
public final class AllyOrders {

    /** 玩家队伍最多帮建几台钻机。 */
    private static final int MAX_DRILLS = 3;
    /** 玩家队伍最多帮建几台维修器。 */
    private static final int MAX_MENDERS = 2;
    /** 扫描半径（格）。 */
    private static final int SCAN_RADIUS = 18;
    /** 至少有几栋建筑受损才补维修器。 */
    private static final int DAMAGED_THRESHOLD = 2;

    private AllyOrders() {
    }

    public static void update(Team team, CoreBuild core) {
        if (team == null || core == null) {
            return;
        }

        int drills = 0;
        int menders = 0;
        int damaged = 0;

        for (Building building : team.data().buildings) {
            if (building.block == Blocks.mechanicalDrill || building.block == Blocks.pneumaticDrill) {
                drills++;
            } else if (building.block == Blocks.mender) {
                menders++;
            }
            if (building.health < building.block.health - 1f && building.within(core.x, core.y, SCAN_RADIUS * Vars.tilesize)) {
                damaged++;
            }
        }

        // 排队中的计划也算数量：只数已建成建筑时，每次调用都会再排一台，
        // 钻机还没建好就把核心铜和计划队列都预支出去了。
        for (mindustry.game.Teams.BlockPlan plan : team.data().plans) {
            if (plan.block == Blocks.mechanicalDrill || plan.block == Blocks.pneumaticDrill) {
                drills++;
            } else if (plan.block == Blocks.mender) {
                menders++;
            }
        }

        if (menders < MAX_MENDERS && damaged >= DAMAGED_THRESHOLD) {
            queueMender(team, core);
        }
        if (drills < MAX_DRILLS) {
            queueDrill(team, core);
        }
    }

    /** 在受损建筑最多的方向贴一台维修器。 */
    private static void queueMender(Team team, CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;
        int seen = 0;

        for (int radius = 2; radius <= SCAN_RADIUS && seen < 64; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != radius) {
                        continue;
                    }
                    int x = cx + dx, y = cy + dy;
                    Tile tile = Vars.world.tile(x, y);
                    if (tile == null || tile.block() != Blocks.air || tile.drop() != null) {
                        continue;
                    }
                    seen++;
                    if (Build.validPlaceIgnoreUnits(Blocks.mender, team, x, y, 0, true, true)
                            && Actuator.queue(team, Blocks.mender, x, y, 0)) {
                        JsonlLog.event("ally-repair", "team", team.name, "x", x, "y", y);
                        return;
                    }
                }
            }
        }
    }

    /** 在核心附近找一块矿，给玩家队伍补一台钻机。 */
    private static void queueDrill(Team team, CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;
        int seen = 0;

        for (int radius = 3; radius <= SCAN_RADIUS && seen < 96; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != radius) {
                        continue;
                    }
                    int x = cx + dx, y = cy + dy;
                    Tile tile = Vars.world.tile(x, y);
                    if (tile == null || tile.drop() == null || tile.block() != Blocks.air) {
                        continue;
                    }
                    seen++;
                    if (Build.validPlaceIgnoreUnits(Blocks.mechanicalDrill, team, x, y, 0, true, true)
                            && Actuator.queue(team, Blocks.mechanicalDrill, x, y, 0)) {
                        JsonlLog.event("ally-mine", "team", team.name, "item", tile.drop().name,
                                "x", x, "y", y);
                        return;
                    }
                }
            }
        }
    }
}
