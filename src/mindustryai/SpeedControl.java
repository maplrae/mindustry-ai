package mindustryai;

import arc.Core;
import arc.math.Mathf;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;

/**
 * 游戏内加速。
 *
 * 只替换 Time 的 delta 提供器，把每帧推进的游戏时间按倍率放大；
 * 建造、生产、战斗仍然走原版逻辑，不会瞬间完成建筑或免费给资源。
 * 倍率越高，单帧 delta 越大，单位移动和碰撞的精度会下降，属于加速的正常代价。
 */
public final class SpeedControl {

    /** 可切换的倍率。 */
    private static final int[] SPEEDS = {1, 2, 4, 8};

    private static int index;
    private static boolean installed;

    private SpeedControl() {
    }

    /** 在客户端加载时安装一次；倍率切换不需要重新安装。 */
    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        Time.setDeltaProvider(() -> {
            float result = Core.graphics.getDeltaTime() * 60f;
            if(Float.isNaN(result) || Float.isInfinite(result)){
                return 1f;
            }
            int speed = speed();
            if(speed <= 1){
                // 1x 完全恢复原版公式（ClientLauncher 里的 delta 提供器）。
                return Mathf.clamp(result, 0.0001f, Vars.maxDeltaClient);
            }
            return Mathf.clamp(result * speed, 0.0001f, Vars.maxDeltaClient * speed);
        });
        Log.info("[mindustry-ai] 加速已安装：当前 @x", speed());
    }

    public static int speed() {
        return SPEEDS[index];
    }

    /** 按 1x → 2x → 4x → 8x → 1x 循环。 */
    public static int cycle() {
        index = (index + 1) % SPEEDS.length;
        Log.info("[mindustry-ai] 加速切换为 @x", speed());
        if (!Vars.headless && Vars.ui != null) {
            Vars.ui.showInfoToast("游戏速度 " + speed() + "x", 1.5f);
        }
        return speed();
    }

    public static void reset() {
        index = 0;
        // 提供器读取 speed()，切回 1x 后自动走原版分支，无需重新安装。
    }
}
