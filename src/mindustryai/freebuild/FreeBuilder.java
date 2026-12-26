package mindustryai.freebuild;

import mindustry.Vars;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.act.Actuator;
import mindustryai.log.JsonlLog;
import mindustryai.ModSettings;

/**
 * 通用自由建造：不依赖固定坐标模板，在任意合法位置摆模块。
 *
 * 摆放搜索是逐圈的候选点筛选：先用 {@link Build#validPlace} 校验整块占地，
 * 再排除和已排队计划重叠的点，最后交给 {@link Actuator#queue} 走真实施工。
 * 模块之间的连线仍然交给 {@link LayoutPlanner#route} 的 A*。
 */
public final class FreeBuilder {

    /** 从目标点向外扫多少格。 */
    private static final int MAX_SCAN = 24;
    /** 一次最多摆几个，避免一帧排队太多。 */
    private static final int PER_CALL = 2;

    private static final int SOLAR_TARGET = 8;
    private static final int MENDER_TARGET = 2;

    private FreeBuilder() {
    }

    /** 维护期用自由建造补齐太阳能板与维修器，位置每局随地图变化。 */
    public static void ensure(Team team, CoreBuild core) {
        if (team == null || core == null) {
            return;
        }

        int solar = 0;
        int mender = 0;
        for (Building building : team.data().buildings) {
            if (building.block == ModuleLibrary.SOLAR.block) {
                solar++;
            } else if (building.block == ModuleLibrary.MENDER.block) {
                mender++;
            }
        }

        // 已排队但还没建完的模块也要算进目标，否则工程单位一慢，
        // 每次维护都会再排一台，最后满基地都是维修器。
        for (BlockPlan plan : team.data().plans) {
            if (plan.block == ModuleLibrary.SOLAR.block) {
                solar++;
            } else if (plan.block == ModuleLibrary.MENDER.block) {
                mender++;
            }
        }

        // 队列已经很满时不再加模块，避免和主线建造抢工程单位。
        if (team.data().plans.size >= 32) {
            return;
        }

        if (solar < SOLAR_TARGET) {
            place(team, ModuleLibrary.SOLAR, core.tile.x, core.tile.y, MAX_SCAN);
        }
        if (ModSettings.militaryEnabled() && mender < MENDER_TARGET) {
            place(team, ModuleLibrary.MENDER, core.tile.x, core.tile.y, MAX_SCAN);
        }
    }

    /**
     * 在目标点附近找一个合法位置摆模块。
     *
     * @return 是否成功排队
     */
    public static boolean place(Team team, ModuleLibrary.Module module, int cx, int cy, int maxRadius) {
        int size = module.size;
        boolean oreOk = module == ModuleLibrary.DRILL;

        for (int radius = 2; radius <= maxRadius; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != radius) {
                        continue;
                    }

                    int x = cx + dx;
                    int y = cy + dy;
                    if (!valid(team, module, x, y, size, oreOk)) {
                        continue;
                    }
                    if (Actuator.queue(team, module.block, x, y, 0)) {
                        JsonlLog.event("free-build", "team", team.name, "module", module.title,
                                "x", x, "y", y);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean valid(Team team, ModuleLibrary.Module module, int x, int y, int size, boolean oreOk) {
        if (x < 0 || y < 0 || x + size > Vars.world.width() || y + size > Vars.world.height()) {
            return false;
        }

        for (int tx = x; tx < x + size; tx++) {
            for (int ty = y; ty < y + size; ty++) {
                Tile tile = Vars.world.tile(tx, ty);
                if (tile == null || tile.block() != mindustry.content.Blocks.air) {
                    return false;
                }
                if (!oreOk && tile.drop() != null) {
                    return false;
                }
            }
        }

        if (overlapsPlans(team, x, y, size)) {
            return false;
        }

        return Build.validPlaceIgnoreUnits(module.block, team, x, y, 0, true, true);
    }

    private static boolean overlapsPlans(Team team, int x, int y, int size) {
        for (BlockPlan plan : team.data().plans) {
            int other = plan.block.size;
            if (x < plan.x + other && x + size > plan.x && y < plan.y + other && y + size > plan.y) {
                return true;
            }
        }
        return false;
    }
}
