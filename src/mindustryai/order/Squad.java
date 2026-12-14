package mindustryai.order;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 一个编队（1~4）：保存归属单位、队长和集结点。纯 Java，可离线测试。
 */
public final class Squad {

    public final int teamId;
    /** 1~4。 */
    public final int index;
    private final Set<Integer> units = new LinkedHashSet<>();
    private int leaderId = -1;
    private float rallyX = Float.NaN;
    private float rallyY = Float.NaN;
    private boolean hasRally;
    private Formation formation = Formation.NONE;

    Squad(int teamId, int index) {
        this.teamId = teamId;
        this.index = index;
    }

    public boolean add(int unitId) {
        if (unitId < 0) {
            return false;
        }
        boolean added = units.add(unitId);
        if (added && leaderId < 0) {
            leaderId = unitId;
        }
        return added;
    }

    public boolean remove(int unitId) {
        boolean removed = units.remove(unitId);
        if (removed && leaderId == unitId) {
            leaderId = units.isEmpty() ? -1 : units.iterator().next();
        }
        return removed;
    }

    public boolean contains(int unitId) {
        return units.contains(unitId);
    }

    public int size() {
        return units.size();
    }

    public boolean isEmpty() {
        return units.isEmpty();
    }

    public Iterable<Integer> units() {
        return units;
    }

    public int leaderId() {
        return leaderId;
    }

    public void leader(int unitId) {
        if (units.contains(unitId)) {
            leaderId = unitId;
        }
    }

    public void rally(float x, float y) {
        rallyX = x;
        rallyY = y;
        hasRally = true;
    }

    public boolean hasRally() {
        return hasRally;
    }

    public Formation formation() {
        return formation;
    }

    public void formation(Formation formation) {
        this.formation = formation == null ? Formation.NONE : formation;
    }

    public float rallyX() {
        return rallyX;
    }

    public float rallyY() {
        return rallyY;
    }

    public void clear() {
        units.clear();
        leaderId = -1;
        hasRally = false;
        rallyX = Float.NaN;
        rallyY = Float.NaN;
        formation = Formation.NONE;
    }
}
