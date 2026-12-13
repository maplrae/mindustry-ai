package mindustryai.order;

import java.util.HashMap;
import java.util.Map;

/**
 * 编队管理：单位归属、换队、阵亡清理。纯 Java，可离线测试。
 *
 * 编队号固定 1~4；`unitId` 使用游戏内的单位 id（同一时刻全局唯一）。
 */
public final class SquadManager {

    public static final int SQUADS = 4;
    private static final int TEAMS = 256;
    /** 集结半径（格），队形和跟随时用。 */
    public static final float RALLY_RADIUS = 6f;

    private static Squad[][] squads = new Squad[TEAMS][SQUADS + 1];
    private static final Map<Integer, Squad> byUnit = new HashMap<>();

    private SquadManager() {
    }

    /** 把单位放进指定编队；会自动从原编队移除。 */
    public static Squad assign(int teamId, int squadIndex, int unitId) {
        if (teamId < 0 || teamId >= TEAMS || unitId < 0) {
            return null;
        }
        int index = clampSquad(squadIndex);
        Squad target = squad(teamId, index);

        Squad previous = byUnit.get(unitId);
        if (previous != null && previous != target) {
            previous.remove(unitId);
        }

        target.add(unitId);
        byUnit.put(unitId, target);
        return target;
    }

    /** 单位阵亡/离开队伍时清理。 */
    public static void release(int unitId) {
        Squad squad = byUnit.remove(unitId);
        if (squad != null) {
            squad.remove(unitId);
        }
    }

    public static Squad squadOf(int unitId) {
        return byUnit.get(unitId);
    }

    public static int squadIndex(int unitId) {
        Squad squad = byUnit.get(unitId);
        return squad == null ? 0 : squad.index;
    }

    /** 取（或创建）某队某编队。 */
    public static Squad squad(int teamId, int squadIndex) {
        int index = clampSquad(squadIndex);
        if (teamId < 0 || teamId >= TEAMS) {
            return null;
        }
        Squad squad = squads[teamId][index];
        if (squad == null) {
            squad = new Squad(teamId, index);
            squads[teamId][index] = squad;
        }
        return squad;
    }

    /** 不创建，只查询。 */
    public static Squad peek(int teamId, int squadIndex) {
        if (teamId < 0 || teamId >= TEAMS) {
            return null;
        }
        return squads[teamId][clampSquad(squadIndex)];
    }

    /** 队伍当前有单位的编队数量。 */
    public static int activeSquads(int teamId) {
        int count = 0;
        for (int i = 1; i <= SQUADS; i++) {
            Squad squad = peek(teamId, i);
            if (squad != null && !squad.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    public static int total(int teamId) {
        int sum = 0;
        for (int i = 1; i <= SQUADS; i++) {
            Squad squad = peek(teamId, i);
            if (squad != null) {
                sum += squad.size();
            }
        }
        return sum;
    }

    public static void clearTeam(int teamId) {
        if (teamId < 0 || teamId >= TEAMS) {
            return;
        }
        for (int i = 1; i <= SQUADS; i++) {
            Squad squad = squads[teamId][i];
            if (squad != null) {
                for (Integer unit : collect(squad)) {
                    byUnit.remove(unit);
                }
                squad.clear();
            }
        }
    }

    public static void resetAll() {
        squads = new Squad[TEAMS][SQUADS + 1];
        byUnit.clear();
    }

    private static java.util.List<Integer> collect(Squad squad) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (Integer unit : squad.units()) {
            out.add(unit);
        }
        return out;
    }

    private static int clampSquad(int index) {
        return Math.max(1, Math.min(SQUADS, index));
    }
}
