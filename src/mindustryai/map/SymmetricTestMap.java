package mindustryai.map;

import arc.struct.StringMap;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Gamemode;
import mindustry.game.Rules;
import mindustry.game.Team;
import mindustry.maps.Map;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.Tiles;
import mindustryai.role.RoleManager;

/**
 * 内置对称测试图：运行时生成一张点对称地图，双方各有两个核心区，
 * 一键开局后自动开启 AI 敌人，方便对比经济和军队表现。
 *
 * 地图不写入磁盘，通过 World.addMapLoader 注册生成器，再由 Control.playMap 启动。
 */
public final class SymmetricTestMap {

    private static final int SIZE = 120;

    private static Map map;

    private SymmetricTestMap() {
    }

    public static void play() {
        if(Vars.net.client() && !Vars.net.server()){
            Vars.ui.showErrorMessage("多人客户端无法生成内置测试图，请在单机或本地主机使用。");
            return;
        }

        Map testMap = map();
        Rules rules = new Rules();
        Gamemode.attack.apply(rules);

        // 公平模式：AI 队伍不享受无限资源，双方使用同一套开局物资。
        rules.waveTeam.rules().infiniteResources = false;
        rules.waveTeam.rules().fillItems = false;
        rules.canGameOver = true;
        rules.loadout = ItemStack.list(Items.copper, 600, Items.lead, 500,
                Items.silicon, 200, Items.graphite, 150);

        // 直接 playMap 不会经过主菜单，手动重置上一局的角色和 AI 状态。
        RoleManager.reset();
        RoleManager.requestEnemyOnNextGame();
        if(Vars.player != null){
            Vars.player.team(Team.sharded);
        }
        Vars.control.playMap(testMap, rules);
    }

    private static Map map() {
        if(map == null){
            StringMap tags = new StringMap();
            tags.put("name", "AI 对称测试图");
            tags.put("author", "mindustry-ai");
            tags.put("description", "内置对称攻防测试图：双方各两个核心区，中央矿区争夺。");
            tags.put("width", String.valueOf(SIZE));
            tags.put("height", String.valueOf(SIZE));

            map = new Map(tags);
            map.width = SIZE;
            map.height = SIZE;
            map.spawns = 1;
            map.teams.add(Team.sharded.id);
            map.teams.add(Team.crux.id);

            Vars.world.addMapLoader(map, SymmetricTestMap::generate);
        }
        return map;
    }

    private static void generate() {
        Vars.world.beginMapLoad();
        Tiles tiles = Vars.world.resize(SIZE, SIZE);
        tiles.fill();

        for(Tile tile : tiles){
            tile.setFloor(Blocks.stone.asFloor());
        }

        // 两格厚的石墙边界，防止单位跑出地图。
        for(int x = 0; x < SIZE; x++){
            for(int y = 0; y < SIZE; y++){
                if(x < 2 || y < 2 || x >= SIZE - 2 || y >= SIZE - 2){
                    tiles.getn(x, y).setBlock(Blocks.stoneWall);
                }
            }
        }

        // 主基地与备用基地：点对称，双方公平。
        base(tiles, 20, 20, Team.sharded);
        base(tiles, SIZE - 1 - 20, SIZE - 1 - 20, Team.crux);
        expansionZone(tiles, 46, 34);
        expansionZone(tiles, SIZE - 1 - 46, SIZE - 1 - 34);

        // 主基地附近的基础矿，保证 M2 阶段能跑起来。
        mirroredOre(tiles, 13, 13, 3, Blocks.oreCopper);
        mirroredOre(tiles, 30, 10, 3, Blocks.oreCopper);
        mirroredOre(tiles, 10, 28, 3, Blocks.oreLead);
        mirroredOre(tiles, 30, 30, 3, Blocks.oreLead);
        mirroredOre(tiles, 28, 8, 2, Blocks.oreCoal);
        mirroredOre(tiles, 8, 18, 2, Blocks.oreCoal);
        mirroredOre(tiles, 20, 8, 2, Blocks.sand.asFloor());

        // 钛矿线测试：主基地附近的钛矿，需要气动钻机。
        mirroredOre(tiles, 26, 14, 2, Blocks.oreTitanium);

        // 水线测试：主基地旁的小水塘，给抽水泵和蒸汽发电机供水。
        mirroredPond(tiles, 32, 24, 2);

        // 备用基地附近的远距离铜矿，给分矿阶段使用。
        mirroredOre(tiles, 56, 26, 3, Blocks.oreCopper);

        // 中央争议矿区。
        mirroredOre(tiles, 60, 60, 5, Blocks.oreCopper);
        mirroredOre(tiles, 52, 66, 4, Blocks.oreLead);
        mirroredOre(tiles, 66, 53, 3, Blocks.oreCoal);

        // 少量岩石障碍，避免地图太空旷。
        mirroredWall(tiles, 60, 18, 4);
        mirroredWall(tiles, 18, 60, 4);
        mirroredWall(tiles, 60, 44, 3);

        Vars.state.map = map;
        Vars.world.endMapLoad();
    }

    private static void base(Tiles tiles, int cx, int cy, Team team) {
        zone(tiles, cx, cy);
        tiles.getn(cx, cy).setBlock(Blocks.coreShard, team);
    }

    private static void expansionZone(Tiles tiles, int cx, int cy) {
        zone(tiles, cx, cy);
    }

    /** 5x5 核心区，中间 3x3 足够放下 coreShard。 */
    private static void zone(Tiles tiles, int cx, int cy) {
        for(int dx = -2; dx <= 2; dx++){
            for(int dy = -2; dy <= 2; dy++){
                Tile tile = tiles.get(cx + dx, cy + dy);
                if(tile != null){
                    tile.setFloor(Blocks.coreZone.asFloor());
                }
            }
        }
    }

    private static void mirroredOre(Tiles tiles, int cx, int cy, int radius, Block block) {
        ore(tiles, cx, cy, radius, block);
        ore(tiles, SIZE - 1 - cx, SIZE - 1 - cy, radius, block);
    }

    private static void ore(Tiles tiles, int cx, int cy, int radius, Block block) {
        for(int dx = -radius; dx <= radius; dx++){
            for(int dy = -radius; dy <= radius; dy++){
                if(dx * dx + dy * dy > radius * radius){
                    continue;
                }
                Tile tile = tiles.get(cx + dx, cy + dy);
                if(tile != null && tile.block() == Blocks.air){
                    tile.setOverlay(block);
                }
            }
        }
    }

    private static void mirroredWall(Tiles tiles, int cx, int cy, int radius) {
        wall(tiles, cx, cy, radius);
        wall(tiles, SIZE - 1 - cx, SIZE - 1 - cy, radius);
    }

    private static void mirroredPond(Tiles tiles, int cx, int cy, int radius) {
        pond(tiles, cx, cy, radius);
        pond(tiles, SIZE - 1 - cx, SIZE - 1 - cy, radius);
    }

    /** 挖一小片浅水，抽水泵必须建在水面上。 */
    private static void pond(Tiles tiles, int cx, int cy, int radius) {
        for(int dx = -radius; dx <= radius; dx++){
            for(int dy = -radius; dy <= radius; dy++){
                if(dx * dx + dy * dy > radius * radius){
                    continue;
                }
                Tile tile = tiles.get(cx + dx, cy + dy);
                if(tile != null && tile.block() == Blocks.air && !tile.floor().allowCorePlacement){
                    tile.setFloor(Blocks.water.asFloor());
                }
            }
        }
    }

    private static void wall(Tiles tiles, int cx, int cy, int radius) {
        for(int dx = -radius; dx <= radius; dx++){
            for(int dy = -radius; dy <= radius; dy++){
                if(dx * dx + dy * dy > radius * radius){
                    continue;
                }
                Tile tile = tiles.get(cx + dx, cy + dy);
                if(tile != null && tile.block() == Blocks.air && !tile.floor().allowCorePlacement){
                    tile.setBlock(Blocks.stoneWall);
                }
            }
        }
    }
}
