package mindustryai.log;

import arc.files.Fi;
import arc.util.Log;
import mindustry.Vars;

/**
 * 轻量 JSONL 事件日志，写到游戏数据目录下的 mindustry-ai/events.jsonl。
 *
 * 每一行一个 JSON 对象，方便以后用脚本分析 AI 行为。
 */
public final class JsonlLog {

    private static boolean failed;

    private JsonlLog(){
    }

    public static synchronized void event(String type, Object... kv){
        if(failed || Vars.dataDirectory == null){
            return;
        }

        try{
            Fi file = Vars.dataDirectory.child("mindustry-ai").child("events.jsonl");

            StringBuilder line = new StringBuilder(128);
            line.append('{');
            line.append("\"tick\":").append(Vars.state == null ? -1 : Vars.state.tick);
            line.append(",\"type\":").append(quote(type));

            for(int i = 0; i + 1 < kv.length; i += 2){
                line.append(',');
                line.append(quote(String.valueOf(kv[i])));
                line.append(':');
                line.append(value(kv[i + 1]));
            }

            line.append("}\n");
            file.writeString(line.toString(), true);
        }catch(Throwable error){
            // 日志失败不能影响游戏主循环。
            failed = true;
            Log.warn("[mindustry-ai] JSONL 日志写入失败，后续不再尝试: @", error.toString());
        }
    }

    private static String value(Object object){
        if(object == null){
            return "null";
        }
        if(object instanceof Number || object instanceof Boolean){
            return String.valueOf(object);
        }
        return quote(String.valueOf(object));
    }

    private static String quote(String text){
        StringBuilder out = new StringBuilder(text.length() + 2);
        out.append('"');
        for(int i = 0; i < text.length(); i++){
            char c = text.charAt(i);
            switch(c){
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if(c < 0x20){
                        out.append(String.format("\\u%04x", (int)c));
                    }else{
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }
}
