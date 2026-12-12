import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.core.ContentLoader;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.power.ConsumeGenerator;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumePower;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实数值离线战局模拟：不启动游戏，但直接加载 Mindustry 的内容定义，
 * 用真实成本、钻速、熔炉配方、发电机耗煤和传送带吞吐跑 AI 的建造顺序。
 *
 * 对比两种矿线：
 * - 机械钻机：12 铜，2x2（4 格矿），drillTime 600
 * - 气动钻机：18 铜 + 10 石墨，同样 2x2（4 格矿），drillTime 400，约为机械的 1.5 倍
 *
 * 两者都可以用水 boost，这里按无水计算；warmup 起步阶段也忽略，取稳定速度。
 *
 * 施工时间用“3 台工程单位 + 建造成本”折算，不是逐格搬运模拟。
 */
public final class GameLogicSimulation {

    private static final float DT = 1f / 60f;
    private static final float SIM_SECONDS = 900f;
    private static final int BUILDERS = 3;
    private static final float BELT_SPACING = 0.4f;
    private static final float BUILD_RATE = 30f;

    private static final ObjectMap<Item, Double> pool = new ObjectMap<>();
    private static final Seq<Producer> producers = new Seq<>();
    private static final Seq<Step> plan = new Seq<>();

    private static float beltRate;

    public static void main(String[] args) {
        System.out.println("== Mindustry AI 真实数值战局模拟（不启动游戏进程）==");
        initContent();

        beltRate = ((Conveyor) Blocks.conveyor).speed * 60f / BELT_SPACING;

        printRealStats();

        Run mechanical = run(false);
        Run pneumatic = run(true);

        printComparison(mechanical, pneumatic);

        try {
            SimChart.write("reports", mechanical, pneumatic);
            System.out.println("\n图表：reports/sim-resources.png、reports/sim-milestones.png");
        } catch (Exception error) {
            System.out.println("图表输出失败：" + error.getMessage());
        }
    }

    private static void initContent() {
        Vars.headless = true;
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
    }

    private static void printRealStats() {
        System.out.println("\n-- 从游戏内容读取的真实数值 --");
        Drill drill = (Drill) Blocks.mechanicalDrill;
        int drillTiles = drill.size * drill.size;
        System.out.printf("机械钻机：成本 %s，%dx%d，钻速 %.2f 物品/秒（%d 格矿）%n",
                cost(Blocks.mechanicalDrill), drill.size, drill.size,
                60f / drill.getDrillTime(Items.copper) * drillTiles, drillTiles);

        Drill pneumatic = (Drill) Blocks.pneumaticDrill;
        int pneumaticTiles = pneumatic.size * pneumatic.size;
        System.out.printf("气动钻机：成本 %s，%dx%d，钻速 %.2f 物品/秒（%d 格矿）%n",
                cost(Blocks.pneumaticDrill), pneumatic.size, pneumatic.size,
                60f / pneumatic.getDrillTime(Items.copper) * pneumaticTiles, pneumaticTiles);

        GenericCrafter press = (GenericCrafter) Blocks.graphitePress;
        System.out.printf("石墨压机：成本 %s，配方 %s -> %s，%.2f 秒/次%n",
                cost(Blocks.graphitePress), inputText(press), outputText(press),
                press.craftTime / 60f);
        GenericCrafter smelter = (GenericCrafter) Blocks.siliconSmelter;
        System.out.printf("硅熔炉：成本 %s，配方 %s -> %s，%.2f 秒/次%n",
                cost(Blocks.siliconSmelter), inputText(smelter), outputText(smelter),
                smelter.craftTime / 60f);

        ConsumeGenerator generator = (ConsumeGenerator) Blocks.combustionGenerator;
        System.out.printf("燃烧发电机：成本 %s，发电 %.1f，烧煤 %.2f 秒/个%n",
                cost(Blocks.combustionGenerator), generator.powerProduction,
                generator.itemDuration / 60f);
        System.out.printf("传送带：%.2f 物品/秒；施工假设：%d 台工程单位，每台 %.0f 成本/秒%n",
                beltRate, BUILDERS, BUILD_RATE);
    }

    private static void buildPlan(boolean pneumatic) {
        plan.clear();
        Block coalDrill = pneumatic ? Blocks.pneumaticDrill : Blocks.mechanicalDrill;
        Block sandDrill = pneumatic ? Blocks.pneumaticDrill : Blocks.mechanicalDrill;
        boolean prefer = pneumatic;

        plan.add(new Step("铜钻机", Blocks.mechanicalDrill, Items.copper, 1, false));
        plan.add(new Step("铅钻机", Blocks.mechanicalDrill, Items.lead, 1, false));
        plan.add(new Step("石墨压机", Blocks.graphitePress, null, 1, false));
        // 第一条煤线必须先产出石墨，否则没有材料上气动钻机。
        plan.add(new Step("压机煤线", Blocks.mechanicalDrill, Items.coal, 2, false));
        plan.add(new Step("硅熔炉", Blocks.siliconSmelter, null, 1, false));
        plan.add(new Step("熔炉沙线", sandDrill, Items.sand, 3, prefer));
        plan.add(new Step("熔炉煤线", coalDrill, Items.coal, 2, prefer));
        plan.add(new Step("燃烧发电机", Blocks.combustionGenerator, null, 2, false));
        plan.add(new Step("发电机煤线", coalDrill, Items.coal, 2, prefer));
        plan.add(new Step("电网节点", Blocks.powerNode, null, 2, false));
        plan.add(new Step("地面工厂", Blocks.groundFactory, null, 1, false));
        plan.add(new Step("第二沙钻机", sandDrill, Items.sand, 1, prefer));
        plan.add(new Step("第二铜钻机", Blocks.mechanicalDrill, Items.copper, 1, false));
        plan.add(new Step("第二铅钻机", Blocks.mechanicalDrill, Items.lead, 1, false));
        plan.add(new Step("散射炮", Blocks.scatter, null, 4, false));
        plan.add(new Step("双管炮", Blocks.duo, null, 2, false));
        plan.add(new Step("第二石墨压机", Blocks.graphitePress, null, 1, false));
        plan.add(new Step("第二硅熔炉", Blocks.siliconSmelter, null, 1, false));
        plan.add(new Step("第三沙钻机", sandDrill, Items.sand, 1, prefer));
        plan.add(new Step("第三煤钻机", coalDrill, Items.coal, 1, prefer));
        plan.add(new Step("气动钻机（铜）", Blocks.pneumaticDrill, Items.copper, 1, false));
        plan.add(new Step("气动钻机（铅）", Blocks.pneumaticDrill, Items.lead, 1, false));
    }

    public static final class Sample {
        public final float time;
        public final double copper, lead, coal, sand, graphite, silicon;
        public final float power;

        Sample(float time, double copper, double lead, double coal, double sand,
               double graphite, double silicon, float power) {
            this.time = time;
            this.copper = copper;
            this.lead = lead;
            this.coal = coal;
            this.sand = sand;
            this.graphite = graphite;
            this.silicon = silicon;
            this.power = power;
        }
    }

    public static final class Run {
        public final String name;
        public final boolean pneumatic;
        public final List<Sample> samples = new ArrayList<>();
        public final Map<String, Float> milestones = new LinkedHashMap<>();
        public boolean complete;
        public float finishTime = SIM_SECONDS;
        public double finalCopper, finalLead, finalCoal, finalSand, finalGraphite, finalSilicon;
        public float minPower = 1f;

        Run(String name, boolean pneumatic) {
            this.name = name;
            this.pneumatic = pneumatic;
        }
    }

    private static Run run(boolean pneumatic) {
        reset();
        buildPlan(pneumatic);

        Run result = new Run(pneumatic ? "气动钻机" : "机械钻机", pneumatic);

        int ticks = (int) (SIM_SECONDS * 60f);
        int stepIndex = 0;
        int builtInStep = 0;
        float builtProgress = 0f;
        float buildSeconds = 0f;
        boolean started = false;
        Block building = null;
        float nextSample = 0f;

        for (int tick = 0; tick < ticks; tick++) {
            float time = tick / 60f;

            updatePower();
            updateProduction();

            if (stepIndex < plan.size) {
                Step step = plan.get(stepIndex);

                if (!started) {
                    // 气动钻机需要石墨：石墨不够时按真实逻辑退回机械钻机，避免死锁。
                    building = step.block;
                    if (step.preferPneumatic && get(Items.graphite) < 10d * step.count) {
                        building = Blocks.mechanicalDrill;
                    }
                    if (!hasCost(building)) {
                        building = null;
                    } else {
                        consumeCost(building);
                        started = true;
                        builtProgress = 0f;
                        buildSeconds = 2f + totalCost(building) / (BUILDERS * BUILD_RATE);
                    }
                }

                if (started) {
                    builtProgress += DT;
                    if (builtProgress >= buildSeconds) {
                        started = false;
                        builtInStep++;
                        install(step, building);

                        if (builtInStep >= step.count) {
                            result.milestones.putIfAbsent(step.name, time);
                            builtInStep = 0;
                            stepIndex++;
                        }
                    }
                }
            } else if (!result.complete) {
                result.complete = true;
                result.finishTime = time;
                result.milestones.put("全部阶段", time);
            }

            if (time >= nextSample) {
                nextSample += 5f;
                result.samples.add(new Sample(time, get(Items.copper), get(Items.lead),
                        get(Items.coal), get(Items.sand), get(Items.graphite),
                        get(Items.silicon), satisfaction()));
                if (time > 10f) {
                    result.minPower = Math.min(result.minPower, satisfaction());
                }
            }
        }

        result.finalCopper = get(Items.copper);
        result.finalLead = get(Items.lead);
        result.finalCoal = get(Items.coal);
        result.finalSand = get(Items.sand);
        result.finalGraphite = get(Items.graphite);
        result.finalSilicon = get(Items.silicon);

        System.out.printf("\n[%s] 完成 %d/%d 阶段，总耗时 %.0fs，最低电力 %.0f%%，最终硅 %.0f%n",
                result.name, Math.min(stepIndex, plan.size), plan.size,
                result.complete ? result.finishTime : SIM_SECONDS,
                result.minPower * 100f, result.finalSilicon);
        return result;
    }

    private static void reset() {
        pool.clear();
        producers.clear();
        pool.put(Items.copper, 500d);
        pool.put(Items.lead, 500d);
    }

    private static void printComparison(Run mechanical, Run pneumatic) {
        System.out.println("\n-- 机械钻机 vs 气动钻机（同一建造顺序）--");
        System.out.printf("%-12s %-10s %-10s%n", "指标", "机械", "气动");

        milestoneRow(mechanical, pneumatic, "硅熔炉");
        milestoneRow(mechanical, pneumatic, "地面工厂");
        milestoneRow(mechanical, pneumatic, "第二硅熔炉");
        milestoneRow(mechanical, pneumatic, "全部阶段");

        System.out.printf("%-12s %-10.0f %-10.0f%n", "最终硅",
                mechanical.finalSilicon, pneumatic.finalSilicon);
        System.out.printf("%-12s %-10.0f %-10.0f%n", "最低电力%",
                mechanical.minPower * 100f, pneumatic.minPower * 100f);
    }

    private static void milestoneRow(Run a, Run b, String name) {
        Float first = a.milestones.get(name);
        Float second = b.milestones.get(name);
        System.out.printf("%-12s %-10s %-10s%n", name,
                first == null ? "-" : String.format("%.0fs", first),
                second == null ? "-" : String.format("%.0fs", second));
    }

    private static void updatePower() {
        for (Producer producer : producers) {
            if (producer.kind != Kind.GENERATOR) {
                continue;
            }
            double want = producer.count * DT / producer.craftSeconds;
            double got = Math.min(want, get(Items.coal));
            pool.put(Items.coal, Math.max(0d, get(Items.coal) - got));
            producer.efficiency = want <= 0d ? 0f : (float) (got / want);
        }
    }

    private static void updateProduction() {
        float sat = satisfaction();

        for (Producer producer : producers) {
            if (producer.kind == Kind.GENERATOR) {
                continue;
            }

            float efficiency = producer.kind == Kind.DRILL ? 1f : sat;
            if (efficiency <= 0f) {
                continue;
            }

            float rate = Math.min(producer.rate * producer.count, beltRate);
            double output = rate * DT * efficiency;

            for (ObjectMap.Entry<Item, Float> need : producer.inputs) {
                float perOutput = need.value;
                if (perOutput <= 0f) {
                    continue;
                }
                double available = get(need.key);
                double required = output * perOutput;
                if (available < required) {
                    output = available / perOutput;
                }
            }

            if (output <= 0d) {
                continue;
            }

            for (ObjectMap.Entry<Item, Float> need : producer.inputs) {
                pool.put(need.key, Math.max(0d, get(need.key) - output * need.value));
            }
            pool.put(producer.output, get(producer.output) + output);
        }
    }

    private static void install(Step step, Block block) {
        if (block == Blocks.mechanicalDrill || block == Blocks.pneumaticDrill) {
            Drill drill = (Drill) block;
            int size = block.size;
            float rate = 60f / drill.getDrillTime(step.item) * (size * size);
            Kind kind = block == Blocks.pneumaticDrill ? Kind.POWERED_DRILL : Kind.DRILL;
            Producer producer = new Producer(kind, block, step.item, rate, 1);
            if (kind == Kind.POWERED_DRILL) {
                producer.powerUse = usage(block);
            }
            producers.add(producer);
        } else if (block == Blocks.graphitePress) {
            GenericCrafter crafter = (GenericCrafter) block;
            Producer producer = new Producer(Kind.CRAFTER, block, Items.graphite,
                    1f / (crafter.craftTime / 60f), 1);
            producer.inputs.put(Items.coal, 1f);
            producers.add(producer);
        } else if (block == Blocks.siliconSmelter) {
            GenericCrafter crafter = (GenericCrafter) block;
            Producer producer = new Producer(Kind.CRAFTER, block, Items.silicon,
                    1f / (crafter.craftTime / 60f), 1);
            producer.inputs.put(Items.sand, 2f);
            producer.inputs.put(Items.coal, 1f);
            producer.powerUse = usage(block);
            producers.add(producer);
        } else if (block == Blocks.combustionGenerator) {
            ConsumeGenerator generator = (ConsumeGenerator) block;
            Producer producer = new Producer(Kind.GENERATOR, block, null, 0f, 1);
            producer.craftSeconds = generator.itemDuration / 60f;
            producer.power = generator.powerProduction;
            producers.add(producer);
        }
    }

    private static boolean hasCost(Block block) {
        for (ItemStack stack : block.requirements) {
            if (get(stack.item) < stack.amount) {
                return false;
            }
        }
        return true;
    }

    private static float totalCost(Block block) {
        float total = 0f;
        for (ItemStack stack : block.requirements) {
            total += stack.amount;
        }
        return total;
    }

    private static void consumeCost(Block block) {
        for (ItemStack stack : block.requirements) {
            pool.put(stack.item, Math.max(0d, get(stack.item) - stack.amount));
        }
    }

    private static double get(Item item) {
        return pool.get(item, 0d);
    }

    private static float powerSupply() {
        float supply = 0f;
        for (Producer producer : producers) {
            if (producer.kind == Kind.GENERATOR) {
                supply += producer.power * producer.count * producer.efficiency;
            }
        }
        return supply;
    }

    private static float powerDemand() {
        float demand = 0f;
        for (Producer producer : producers) {
            if (producer.kind != Kind.GENERATOR) {
                demand += producer.powerUse * producer.count;
            }
        }
        return demand;
    }

    private static float satisfaction() {
        float demand = powerDemand();
        return demand <= 0f ? 1f : Math.min(1f, powerSupply() / demand);
    }

    private static String cost(Block block) {
        StringBuilder builder = new StringBuilder();
        for (ItemStack stack : block.requirements) {
            if (builder.length() > 0) {
                builder.append(" + ");
            }
            builder.append(stack.amount).append(' ').append(stack.item.name);
        }
        return builder.toString();
    }

    private static String inputText(GenericCrafter crafter) {
        if (!(crafter.findConsumer(c -> c instanceof ConsumeItems) instanceof ConsumeItems items)) {
            return "-";
        }
        StringBuilder builder = new StringBuilder();
        for (ItemStack stack : items.items) {
            if (builder.length() > 0) {
                builder.append(" + ");
            }
            builder.append(stack.amount).append(' ').append(stack.item.name);
        }
        return builder.toString();
    }

    private static String outputText(GenericCrafter crafter) {
        if (crafter.outputItems == null) {
            return crafter.outputItem == null ? "-"
                    : crafter.outputItem.amount + " " + crafter.outputItem.item.name;
        }
        StringBuilder builder = new StringBuilder();
        for (ItemStack stack : crafter.outputItems) {
            if (builder.length() > 0) {
                builder.append(" + ");
            }
            builder.append(stack.amount).append(' ').append(stack.item.name);
        }
        return builder.toString();
    }

    private static float usage(Block block) {
        ConsumePower power = block.consPower;
        return power == null ? 0f : power.usage;
    }

    private enum Kind {
        DRILL, POWERED_DRILL, CRAFTER, GENERATOR
    }

    private static final class Producer {
        final Kind kind;
        final Block block;
        final Item output;
        final float rate;
        final int count;
        float powerUse;
        float power;
        float craftSeconds;
        float efficiency = 1f;
        final ObjectMap<Item, Float> inputs = new ObjectMap<>();

        Producer(Kind kind, Block block, Item output, float rate, int count) {
            this.kind = kind;
            this.block = block;
            this.output = output;
            this.rate = rate;
            this.count = count;
        }
    }

    private static final class Step {
        final String name;
        final Block block;
        final Item item;
        final int count;
        final boolean preferPneumatic;

        Step(String name, Block block, Item item, int count, boolean preferPneumatic) {
            this.name = name;
            this.block = block;
            this.item = item;
            this.count = count;
            this.preferPneumatic = preferPneumatic;
        }
    }
}
