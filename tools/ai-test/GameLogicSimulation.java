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

/**
 * 真实数值离线战局模拟：不启动游戏，但直接加载 Mindustry 的内容定义，
 * 用真实成本、钻速、熔炉配方、发电机耗煤和传送带吞吐跑 AI 的建造顺序。
 *
 * 数据来源（全部从游戏内容读取）：
 * - Block.requirements：建造材料
 * - Drill.getDrillTime：钻速（含矿石硬度）
 * - GenericCrafter.craftTime / consumes / outputItems：熔炉配方
 * - ConsumeGenerator.powerProduction / itemDuration：发电与耗煤
 * - Conveyor.speed 与固定间距 0.4：单条传送带吞吐
 *
 * 施工时间用“3 台工程单位 + 建造成本”折算，不是逐格搬运模拟。
 */
public final class GameLogicSimulation {

    private static final float DT = 1f / 60f;
    private static final float SIM_SECONDS = 900f;
    private static final int BUILDERS = 3;
    private static final float BELT_SPACING = 0.4f;
    /** 施工速度假设：每台工程单位每秒完成多少建造成本。 */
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
        buildPlan();

        pool.put(Items.copper, 500d);
        pool.put(Items.lead, 500d);

        run();
    }

    private static void initContent() {
        // 只初始化内容定义，不创建窗口、不加载贴图、不进入游戏循环。
        Vars.headless = true;
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
    }

    private static void printRealStats() {
        System.out.println("\n-- 从游戏内容读取的真实数值 --");
        Drill drill = (Drill) Blocks.mechanicalDrill;
        System.out.printf("机械钻机：成本 %s，钻速 %.2f 物品/秒（4 格矿）%n",
                cost(Blocks.mechanicalDrill), 60f / drill.getDrillTime(Items.copper) * 4);
        Drill pneumatic = (Drill) Blocks.pneumaticDrill;
        System.out.printf("气动钻机：成本 %s，钻速 %.2f 物品/秒（9 格矿），耗电 %.2f%n",
                cost(Blocks.pneumaticDrill), 60f / pneumatic.getDrillTime(Items.copper) * 9,
                usage(Blocks.pneumaticDrill));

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
        System.out.printf("传送带：%.2f 物品/秒（速度 %.3f 格/tick）%n",
                beltRate, ((Conveyor) Blocks.conveyor).speed);
        System.out.printf("施工假设：%d 台工程单位，每台 %.0f 建造成本/秒%n",
                BUILDERS, BUILD_RATE);
    }

    private static void buildPlan() {
        plan.add(new Step("铜钻机", Blocks.mechanicalDrill, Items.copper, 1));
        plan.add(new Step("铅钻机", Blocks.mechanicalDrill, Items.lead, 1));
        plan.add(new Step("石墨压机", Blocks.graphitePress, null, 1));
        plan.add(new Step("压机煤线", Blocks.mechanicalDrill, Items.coal, 1));
        plan.add(new Step("硅熔炉", Blocks.siliconSmelter, null, 1));
        plan.add(new Step("熔炉沙线", Blocks.mechanicalDrill, Items.sand, 1));
        plan.add(new Step("熔炉煤线", Blocks.mechanicalDrill, Items.coal, 1));
        plan.add(new Step("燃烧发电机", Blocks.combustionGenerator, null, 2));
        plan.add(new Step("发电机煤线", Blocks.mechanicalDrill, Items.coal, 2));
        plan.add(new Step("电网节点", Blocks.powerNode, null, 2));
        plan.add(new Step("地面工厂", Blocks.groundFactory, null, 1));
        plan.add(new Step("第二沙钻机", Blocks.mechanicalDrill, Items.sand, 1));
        plan.add(new Step("第二铜钻机", Blocks.mechanicalDrill, Items.copper, 1));
        plan.add(new Step("第二铅钻机", Blocks.mechanicalDrill, Items.lead, 1));
        plan.add(new Step("散射炮", Blocks.scatter, null, 4));
        plan.add(new Step("双管炮", Blocks.duo, null, 2));
        plan.add(new Step("第二石墨压机", Blocks.graphitePress, null, 1));
        plan.add(new Step("第二硅熔炉", Blocks.siliconSmelter, null, 1));
        plan.add(new Step("第三沙钻机", Blocks.mechanicalDrill, Items.sand, 1));
        plan.add(new Step("第三煤钻机", Blocks.mechanicalDrill, Items.coal, 1));
        plan.add(new Step("气动钻机（铜）", Blocks.pneumaticDrill, Items.copper, 1));
        plan.add(new Step("气动钻机（铅）", Blocks.pneumaticDrill, Items.lead, 1));
    }

    private static void run() {
        int ticks = (int) (SIM_SECONDS * 60f);
        int stepIndex = 0;
        int builtInStep = 0;
        float builtProgress = 0f;
        float buildSeconds = 0f;
        boolean started = false;
        float lastReport = -60f;

        System.out.println("\n-- 建造与资源时间线 --");
        System.out.println(" 时间    铜    铅    煤    沙   石墨    硅   电力满足   当前目标");

        for (int tick = 0; tick < ticks; tick++) {
            float time = tick / 60f;

            updatePower();
            updateProduction();

            if (stepIndex < plan.size) {
                Step step = plan.get(stepIndex);

                if (!started && hasCost(step.block)) {
                    consumeCost(step.block);
                    started = true;
                    builtProgress = 0f;
                    buildSeconds = 2f + totalCost(step.block) / (BUILDERS * BUILD_RATE);
                }

                if (started) {
                    builtProgress += DT;
                    if (builtProgress >= buildSeconds) {
                        started = false;
                        builtInStep++;
                        System.out.printf("  [%4.0fs] 完成 %s（%d/%d）%n",
                                time, step.name, builtInStep, step.count);
                        install(step);

                        if (builtInStep >= step.count) {
                            builtInStep = 0;
                            stepIndex++;
                        }
                    }
                }
            }

            if (time - lastReport >= 60f) {
                lastReport = time;
                report(time, stepIndex);
            }
        }

        System.out.println("\n-- 结果 --");
        if (stepIndex >= plan.size) {
            System.out.println("全部阶段完成。");
        } else {
            System.out.printf("完成 %d/%d 个阶段，卡在：%s%n",
                    stepIndex, plan.size, plan.get(stepIndex).name);
        }
        System.out.printf("最终库存：铜 %.0f / 铅 %.0f / 煤 %.0f / 沙 %.0f / 石墨 %.0f / 硅 %.0f%n",
                get(Items.copper), get(Items.lead), get(Items.coal),
                get(Items.sand), get(Items.graphite), get(Items.silicon));
        System.out.printf("最终电力：供给 %.2f / 需求 %.2f%n", powerSupply(), powerDemand());
        System.out.printf("传送带单线吞吐上限：%.2f 物品/秒%n", beltRate);
    }

    private static void report(float time, int stepIndex) {
        String target = stepIndex >= plan.size ? "维护" : plan.get(stepIndex).name;
        System.out.printf("%5.0fs %5.0f %5.0f %5.0f %5.0f %5.0f %5.0f   %5.0f%%   %s%n",
                time, get(Items.copper), get(Items.lead), get(Items.coal),
                get(Items.sand), get(Items.graphite), get(Items.silicon),
                satisfaction() * 100f, target);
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

            // 输入不够就按最缺的材料等比缩减。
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

    private static void install(Step step) {
        if (step.block == Blocks.mechanicalDrill || step.block == Blocks.pneumaticDrill) {
            Drill drill = (Drill) step.block;
            int size = step.block.size;
            float rate = 60f / drill.getDrillTime(step.item) * (size * size);
            Kind kind = step.block == Blocks.pneumaticDrill ? Kind.POWERED_DRILL : Kind.DRILL;
            Producer producer = new Producer(kind, step.block, step.item, rate, 1);
            if (kind == Kind.POWERED_DRILL) {
                producer.powerUse = usage(step.block);
            }
            producers.add(producer);
        } else if (step.block == Blocks.graphitePress) {
            GenericCrafter crafter = (GenericCrafter) step.block;
            Producer producer = new Producer(Kind.CRAFTER, step.block, Items.graphite,
                    1f / (crafter.craftTime / 60f), 1);
            producer.inputs.put(Items.coal, 1f);
            producers.add(producer);
        } else if (step.block == Blocks.siliconSmelter) {
            GenericCrafter crafter = (GenericCrafter) step.block;
            Producer producer = new Producer(Kind.CRAFTER, step.block, Items.silicon,
                    1f / (crafter.craftTime / 60f), 1);
            producer.inputs.put(Items.sand, 2f);
            producer.inputs.put(Items.coal, 1f);
            producer.powerUse = usage(step.block);
            producers.add(producer);
        } else if (step.block == Blocks.combustionGenerator) {
            ConsumeGenerator generator = (ConsumeGenerator) step.block;
            Producer producer = new Producer(Kind.GENERATOR, step.block, null, 0f, 1);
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

        Step(String name, Block block, Item item, int count) {
            this.name = name;
            this.block = block;
            this.item = item;
            this.count = count;
        }
    }
}
