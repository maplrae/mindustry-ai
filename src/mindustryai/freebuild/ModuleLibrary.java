package mindustryai.freebuild;

import arc.struct.Seq;
import mindustry.content.Blocks;
import mindustry.world.Block;

/**
 * 通用模块库：把“能独立摆放的一段产线/防御”定义成模块。
 *
 * 模块只描述“造什么、占多大”，具体摆在哪由 {@link FreeBuilder} 用合法位置搜索决定，
 * 连线和交叉由 {@link LayoutPlanner#route} 的 A* 负责，所以不再依赖固定坐标模板。
 */
public final class ModuleLibrary {

    /** 一个可自由摆放的模块。 */
    public static final class Module {
        public final String title;
        public final Block block;
        /** 占地边长（格）。 */
        public final int size;

        Module(String title, Block block) {
            this.title = title;
            this.block = block;
            this.size = block.size;
        }
    }

    public static final Module DRILL = new Module("钻机", Blocks.mechanicalDrill);
    public static final Module PRESS = new Module("石墨压机", Blocks.graphitePress);
    public static final Module SMELTER = new Module("硅熔炉", Blocks.siliconSmelter);
    public static final Module GENERATOR = new Module("燃烧发电机", Blocks.combustionGenerator);
    public static final Module SOLAR = new Module("太阳能板", Blocks.solarPanel);
    public static final Module MENDER = new Module("维修器", Blocks.mender);
    public static final Module TURRET = new Module("双管炮", Blocks.duo);
    public static final Module WALL = new Module("墙", Blocks.copperWall);

    private static final Seq<Module> all = Seq.with(DRILL, PRESS, SMELTER, GENERATOR, SOLAR, MENDER, TURRET, WALL);

    private ModuleLibrary() {
    }

    public static Seq<Module> all() {
        return all;
    }
}
