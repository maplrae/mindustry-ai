package mindustryai.order;

/**
 * 编队队形；纯 Java，偏移计算可离线测试。
 *
 * 偏移以“目标点”为原点、以“目标方向”为主轴：
 * - 横线：垂直于前进方向排开；
 * - 纵队：沿前进方向前后排开；
 * - 楔形：队长在前，其余左右交替后撤。
 */
public enum Formation {
    NONE("无"),
    LINE("横线"),
    WEDGE("楔形"),
    COLUMN("纵队");

    public final String title;

    Formation(String title) {
        this.title = title;
    }

    /**
     * 计算第 index 个单位相对目标点的偏移。
     *
     * @param dirX    前进方向单位向量 x；为 0 时按 +x 处理
     * @param dirY    前进方向单位向量 y
     * @param spacing 单位之间的间距（像素）
     */
    public static float[] offset(Formation formation, int index, int count,
                                 float dirX, float dirY, float spacing) {
        if (formation == null || formation == NONE || index < 0) {
            return new float[]{0f, 0f};
        }

        float len = (float) Math.sqrt(dirX * dirX + dirY * dirY);
        if (len < 1e-4f) {
            dirX = 1f;
            dirY = 0f;
        } else {
            dirX /= len;
            dirY /= len;
        }

        // 垂直于前进方向
        float perpX = -dirY;
        float perpY = dirX;

        return switch (formation) {
            case LINE -> {
                float centered = index - (Math.max(1, count) - 1) / 2f;
                yield new float[]{perpX * centered * spacing, perpY * centered * spacing};
            }
            case COLUMN -> new float[]{
                    -dirX * index * spacing,
                    -dirY * index * spacing
            };
            case WEDGE -> {
                if (index == 0) {
                    yield new float[]{0f, 0f};
                }
                int row = (index + 1) / 2;
                float side = index % 2 == 1 ? 1f : -1f;
                yield new float[]{
                        perpX * side * row * spacing - dirX * row * spacing * 0.6f,
                        perpY * side * row * spacing - dirY * row * spacing * 0.6f
                };
            }
            default -> new float[]{0f, 0f};
        };
    }
}
