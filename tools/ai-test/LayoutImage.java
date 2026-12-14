import mindustryai.brain.LayoutPlanner;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

/**
 * 把布局棋盘渲染成 PNG，方便直接看布线结果。
 * 纯 Java2D，不依赖游戏和浏览器；颜色和箭头都按真实格子绘制。
 */
public final class LayoutImage {

    private static final int CELL = 26;
    private static final int PAD = 26;
    private static final int HEADER = 54;
    private static final int GAP = 18;
    private static final int LEGEND = 54;

    private static final Color BG = new Color(0x10141a);
    private static final Color PANEL = new Color(0x161b22);
    private static final Color GRID = new Color(0x232a33);
    private static final Color EMPTY = new Color(0x1a2029);
    private static final Color BLOCK = new Color(0x4b5563);
    private static final Color BELT = new Color(0xd98b3a);
    private static final Color JUNCTION = new Color(0x38b2ac);
    private static final Color ORE = new Color(0x7d92d6);
    private static final Color TEXT = new Color(0xe5e7eb);
    private static final Color MUTED = new Color(0x9aa4b2);

    private LayoutImage() {
    }

    /** 不同物品用不同颜色画，否则两条线看起来一模一样，没法判断有没有混线。 */
    private static Color itemColor(String item) {
        if (item == null) {
            return BELT;
        }
        return switch (item) {
            case "copper" -> new Color(0xd98b3a);
            case "lead" -> new Color(0x9b8fc4);
            case "graphite" -> new Color(0x8fa3b8);
            case "silicon" -> new Color(0x7c8797);
            case "coal" -> new Color(0x5b6472);
            case "sand" -> new Color(0xd9c08a);
            case "titanium" -> new Color(0x7d92d6);
            case "metaglass" -> new Color(0xa9c7c9);
            default -> {
                int hash = item.hashCode();
                yield new Color(
                        0x80 + Math.abs(hash % 0x60),
                        0x80 + Math.abs((hash / 7) % 0x60),
                        0x80 + Math.abs((hash / 53) % 0x60));
            }
        };
    }

    public record Panel(String title, String note, LayoutPlanner.Board board) {
    }

    /** 输出 PNG；columns 控制并排的面板数。 */
    public static void write(String path, List<Panel> panels, int columns) throws Exception {
        if (panels.isEmpty()) {
            return;
        }

        int boardWidth = panels.get(0).board().width;
        int boardHeight = panels.get(0).board().height;
        int panelWidth = boardWidth * CELL;
        int panelHeight = HEADER + boardHeight * CELL;

        int rows = (panels.size() + columns - 1) / columns;
        int width = PAD * 2 + panelWidth * columns + GAP * (columns - 1);
        int height = PAD * 2 + panelHeight * rows + GAP * (rows - 1) + LEGEND;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(BG);
        g.fillRect(0, 0, width, height);

        for (int i = 0; i < panels.size(); i++) {
            Panel panel = panels.get(i);
            int col = i % columns;
            int row = i / columns;
            int x = PAD + col * (panelWidth + GAP);
            int y = PAD + row * (panelHeight + GAP);
            drawPanel(g, panel, x, y, panelWidth, boardHeight);
        }

        drawLegend(g, PAD, height - LEGEND + 8, panels);

        File file = new File(path);
        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        ImageIO.write(image, "png", file);
        g.dispose();
    }

    private static void drawPanel(Graphics2D g, Panel panel, int x, int y,
                                  int width, int boardHeight) {
        g.setColor(PANEL);
        g.fillRoundRect(x, y, width, HEADER + boardHeight * CELL, 10, 10);

        g.setFont(font(Font.BOLD, 17));
        g.setColor(TEXT);
        g.drawString(panel.title(), x + 14, y + 24);

        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        g.drawString(panel.note(), x + 14, y + 43);

        LayoutPlanner.Board board = panel.board();
        int originX = x;
        int originY = y + HEADER;

        for (int ty = 0; ty < board.height; ty++) {
            for (int tx = 0; tx < board.width; tx++) {
                LayoutPlanner.Cell cell = board.at(board.minX + tx, board.minY + ty);
                int px = originX + tx * CELL;
                int py = originY + ty * CELL;

                g.setColor(cell == null ? EMPTY : color(cell));
                g.fillRect(px, py, CELL, CELL);

                g.setColor(GRID);
                g.drawRect(px, py, CELL, CELL);

                if (cell == null) {
                    continue;
                }
                if (cell.kind == LayoutPlanner.JUNCTION) {
                    drawJunction(g, px, py);
                } else if (cell.kind == LayoutPlanner.BELT) {
                    drawArrow(g, px, py, cell.rotation);
                } else if (cell.penalty > 0) {
                    // 有价矿：线路尽量绕开，用一个小圆点标出来。
                    g.setColor(ORE);
                    g.fillOval(px + CELL / 2 - 4, py + CELL / 2 - 4, 8, 8);
                }
            }
        }
    }

    private static Color color(LayoutPlanner.Cell cell) {
        return switch (cell.kind) {
            case LayoutPlanner.BLOCKED -> BLOCK;
            case LayoutPlanner.BELT -> itemColor(cell.item);
            case LayoutPlanner.JUNCTION -> JUNCTION;
            default -> EMPTY;
        };
    }

    private static void drawArrow(Graphics2D g, int px, int py, int rotation) {
        double cx = px + CELL / 2.0;
        double cy = py + CELL / 2.0;
        double angle = switch (rotation) {
            case 0 -> 0;
            case 1 -> Math.PI / 2;
            case 2 -> Math.PI;
            default -> -Math.PI / 2;
        };
        double dx = Math.cos(angle);
        double dy = Math.sin(angle);

        g.setColor(new Color(0x14181f));
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine((int)(cx - dx * 7), (int)(cy - dy * 7),
                (int)(cx + dx * 6), (int)(cy + dy * 6));

        Path2D head = new Path2D.Double();
        double size = 5.5;
        double tipX = cx + dx * 9;
        double tipY = cy + dy * 9;
        head.moveTo(tipX, tipY);
        head.lineTo(tipX - dx * size - dy * size * 0.7, tipY - dy * size + dx * size * 0.7);
        head.lineTo(tipX - dx * size + dy * size * 0.7, tipY - dy * size - dx * size * 0.7);
        head.closePath();
        g.fill(head);
        g.setStroke(new BasicStroke(1f));
    }

    private static void drawJunction(Graphics2D g, int px, int py) {
        g.setColor(new Color(0x0d2f2c));
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        int cx = px + CELL / 2;
        int cy = py + CELL / 2;
        g.drawLine(px + 5, cy, px + CELL - 5, cy);
        g.drawLine(cx, py + 5, cx, py + CELL - 5);
        g.setStroke(new BasicStroke(1f));
    }

    private static void drawLegend(Graphics2D g, int x, int y, List<Panel> panels) {
        g.setFont(font(Font.PLAIN, 13));
        int cursor = x;

        // 图例按实际出现的物品逐个列出，两种线颜色不同才看得出有没有混线。
        java.util.LinkedHashSet<String> items = new java.util.LinkedHashSet<>();
        for (Panel panel : panels) {
            LayoutPlanner.Board board = panel.board();
            for (int ty = 0; ty < board.height; ty++) {
                for (int tx = 0; tx < board.width; tx++) {
                    LayoutPlanner.Cell cell = board.at(board.minX + tx, board.minY + ty);
                    if (cell != null && cell.kind == LayoutPlanner.BELT && cell.item != null) {
                        items.add(cell.item);
                    }
                }
            }
        }
        for (String item : items) {
            cursor = legendItem(g, cursor, y, itemColor(item), "传送带：" + item);
        }
        cursor = legendItem(g, cursor, y, BELT, "未标物品的带");
        cursor = legendItem(g, cursor, y, JUNCTION, "交叉器（只用于同物品直行）");
        cursor = legendItem(g, cursor, y, BLOCK, "建筑 / 障碍");
        cursor = legendItem(g, cursor, y, ORE, "有价矿（尽量绕开）");
        legendItem(g, cursor, y, EMPTY, "空地");
    }

    private static int legendItem(Graphics2D g, int x, int y, Color color, String label) {
        g.setColor(color);
        g.fillRoundRect(x, y - 10, 14, 14, 3, 3);
        g.setColor(MUTED);
        g.drawString(label, x + 20, y + 2);
        return x + 30 + g.getFontMetrics().stringWidth(label);
    }

    private static Font font(int style, int size) {
        Font font = new Font("Microsoft YaHei", style, size);
        if (!font.getFamily().equalsIgnoreCase("Microsoft YaHei")) {
            font = new Font("SansSerif", style, size);
        }
        return font;
    }
}
