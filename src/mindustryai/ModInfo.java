package mindustryai;

import arc.util.Log;

import java.io.InputStream;
import java.util.Properties;

/**
 * 运行时版本信息。构建时由 Gradle 写入 mindustryai-version.properties。
 */
public final class ModInfo {

    public static final String VERSION;
    public static final String BUILD_TIME;

    static {
        String version = "dev";
        String buildTime = "unknown";

        try(InputStream in = ModInfo.class.getResourceAsStream("/mindustryai-version.properties")){
            if(in != null){
                Properties props = new Properties();
                props.load(in);
                version = props.getProperty("version", version);
                buildTime = props.getProperty("buildTime", buildTime);
            }
        }catch(Throwable error){
            Log.warn("[mindustry-ai] 读取版本信息失败: @", error.toString());
        }

        VERSION = version;
        BUILD_TIME = buildTime;
    }

    private ModInfo(){
    }

    public static String label(){
        return VERSION + " · " + BUILD_TIME;
    }
}
