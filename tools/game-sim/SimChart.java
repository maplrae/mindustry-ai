import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

/** 把真实数值模拟的两组结果画成 PNG：资源曲线和里程碑对比。 */
public final class SimChart {

    private static final Color BG = new Color(0x10141a);
    private static final Color PANEL = new Color(0x161b22);
    private static final Color GRID = new Color(0x232a33);
    private static final Color TEXT = new Color(0xe5e7eb);
    private static final Color MUTED = new Color(0x9aa4b2);
    private static final Color MECH = new Color(0x9aa4b2);
    private static final Color PNEU = new Color(0xe0a34e);

    private SimChart() {
    }

    public static void write(String dir, GameLogicSimulation.Run mechanical,
                             GameLogicSimulation.Run pneumatic) throws Exception {
        new File(dir).mkdirs();
        writeResources(new File(dir, "sim-resources.png"), mechanical, pneumatic);
        writeMilestones(new File(dir, "sim-milestones.png"), mechanical, pneumatic);
    }

    private static void writeResources(File file, GameLogicSimulation.Run a,
                                       GameLogicSimulation.Run b) throws Exception {
        String[] titles = {"硅库存", "石墨库存", "铜库存", "电力满足率"};
        int width = 1080;
        int panelWidth = 500;
        int panelHeight = 270;
        int gap = 24;
        int pad = 28;
        int height = pad * 2 + panelHeight * 2 + gap + 44;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(BG);
        g.fillRect(0, 0, width, height);
        g.setFont(font(Font.BOLD, 18));
        g.setColor(TEXT);
        g.drawString("真实数值模拟：机械钻机 vs 气动钻机", pad, 30);

        for (int i = 0; i < 4; i++) {
            int col = i % 2;
            int row = i / 2;
            int x = pad + col * (panelWidth + gap);
            int y = 48 + row * (panelHeight + gap);
            drawSeriesPanel(g, titles[i], x, y, panelWidth, panelHeight, i, a, b);
        }

        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        g.drawString("机械钻机", pad, height - 16);
        g.setColor(MECH);
        g.fillRect(pad + 64, height - 26, 16, 10);

        g.setColor(MUTED);
        g.drawString("气动钻机", pad + 120, height - 16);
        g.setColor(PNEU);
        g.fillRect(pad + 184, height - 26, 16, 10);

        ImageIO.write(image, "png", file);
        g.dispose();
    }

    private static void drawSeriesPanel(Graphics2D g, String title, int x, int y,
                                        int width, int height, int metric,
                                        GameLogicSimulation.Run a, GameLogicSimulation.Run b) {
        int left = 52, right = 16, top = 36, bottom = 30;
        int plotW = width - left - right;
        int plotH = height - top - bottom;

        g.setColor(PANEL);
        g.fillRoundRect(x, y, width, height, 10, 10);
        g.setFont(font(Font.BOLD, 14));
        g.setColor(TEXT);
        g.drawString(title, x + left, y + 22);

        double max = 1d;
        for (GameLogicSimulation.Run run : List.of(a, b)) {
            for (GameLogicSimulation.Sample sample : run.samples) {
                max = Math.max(max, value(sample, metric));
            }
        }
        max = niceMax(max);

        g.setFont(font(Font.PLAIN, 10));
        g.setStroke(new BasicStroke(1f));
        for (int i = 0; i <= 4; i++) {
            int gy = y + top + plotH - plotH * i / 4;
            g.setColor(GRID);
            g.drawLine(x + left, gy, x + left + plotW, gy);
            g.setColor(MUTED);
            g.drawString(String.format("%.0f", max * i / 4), x + 8, gy + 4);
        }

        for (int i = 0; i <= 3; i++) {
            int gx = x + left + plotW * i / 3;
            g.setColor(MUTED);
            g.drawString((i * 300) + "s", gx - 8, y + height - 8);
        }

        drawLine(g, a, metric, max, x + left, y + top, plotW, plotH, MECH);
        drawLine(g, b, metric, max, x + left, y + top, plotW, plotH, PNEU);
    }

    private static void drawLine(Graphics2D g, GameLogicSimulation.Run run, int metric,
                                 double max, int left, int top, int width, int height, Color color) {
        g.setColor(color);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D path = new Path2D.Double();
        boolean first = true;

        for (GameLogicSimulation.Sample sample : run.samples) {
            double px = left + width * sample.time / 900d;
            double py = top + height - height * value(sample, metric) / max;
            if (first) {
                path.moveTo(px, py);
                first = false;
            } else {
                path.lineTo(px, py);
            }
        }
        g.draw(path);
        g.setStroke(new BasicStroke(1f));
    }

    private static double value(GameLogicSimulation.Sample sample, int metric) {
        return switch (metric) {
            case 0 -> sample.silicon;
            case 1 -> sample.graphite;
            case 2 -> sample.copper;
            default -> sample.power * 100d;
        };
    }

    private static double niceMax(double value) {
        if (value <= 10) {
            return 10;
        }
        double step = Math.pow(10, Math.floor(Math.log10(value)));
        return Math.ceil(value / step) * step;
    }

    private static void writeMilestones(File file, GameLogicSimulation.Run a,
                                        GameLogicSimulation.Run b) throws Exception {
        String[] names = {"硅熔炉", "地面工厂", "第二硅熔炉", "全部阶段"};
        int width = 900;
        int height = 120 + names.length * 64;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(BG);
        g.fillRect(0, 0, width, height);
        g.setFont(font(Font.BOLD, 18));
        g.setColor(TEXT);
        g.drawString("建造里程碑对比（越短越好）", 28, 32);

        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        g.drawString("机械钻机", 28, 58);
        g.setColor(MECH);
        g.fillRect(92, 48, 16, 10);
        g.setColor(MUTED);
        g.drawString("气动钻机", 150, 58);
        g.setColor(PNEU);
        g.fillRect(214, 48, 16, 10);

        float scaleMax = 900f;
        int left = 140;
        int barWidth = width - left - 90;

        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            Float t1 = a.milestones.get(name);
            Float t2 = b.milestones.get(name);
            int y = 92 + i * 64;

            g.setFont(font(Font.BOLD, 13));
            g.setColor(TEXT);
            g.drawString(name, 28, y + 20);

            drawBar(g, left, y, barWidth, 16, t1, scaleMax, MECH);
            drawBar(g, left, y + 24, barWidth, 16, t2, scaleMax, PNEU);
        }

        ImageIO.write(image, "png", file);
        g.dispose();
    }

    private static void drawBar(Graphics2D g, int x, int y, int width, int height,
                                Float time, float max, Color color) {
        if (time == null) {
            g.setColor(MUTED);
            g.drawString("未完成", x + 6, y + height - 3);
            return;
        }
        int w = Math.max(4, Math.round(width * time / max));
        g.setColor(color);
        g.fillRoundRect(x, y, w, height, 4, 4);
        g.setColor(TEXT);
        g.setFont(font(Font.PLAIN, 11));
        g.drawString(String.format("%.0fs", time), x + w + 8, y + height - 3);
    }

    private static Font font(int style, int size) {
        Font font = new Font("Microsoft YaHei", style, size);
        return font.getFamily().equalsIgnoreCase("Microsoft YaHei")
                ? font : new Font("SansSerif", style, size);
    }
}
