package io.yuan.octopus.scenario.testing;

import java.util.*;
import io.yuan.octopus.infra.common.SourceExploration.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Continuations are derived from tool responses, not the model's recollection of its reads. */
final class ExplorationAgenda {
    record Gap(String id,String kind,String action,Options options,String reason) {}
    static List<Gap> pending(List<ApiTestPlanningService.ReadEvent> reads) {
        var pending=new LinkedHashMap<String,Gap>();
        for(var event:reads) {
            if("BATCH".equals(event.action())) {
                var json=GSON.toJsonTree(event.result());
                if(json.isJsonObject() && json.getAsJsonObject().has("results"))for(var entry:json.getAsJsonObject().getAsJsonArray("results")) {
                    var row=entry.getAsJsonObject();var call=GSON.fromJson(row.get("call"),Call.class);
                    if(call!=null)update(pending,call.action(),call.options(),row.get("result"));
                }
            } else update(pending,event.action(),event.options(),event.result());
        }
        return List.copyOf(pending.values());
    }
    private static void update(Map<String,Gap> pending,String action,Options options,Object result) {
        if(options==null || !RepositoryExplorationTools.ACTIONS.contains(action) || result==null)return;
        var json=GSON.toJsonTree(result);if(!json.isJsonObject())return;var data=json.getAsJsonObject();
        // Remove only the continuation that was actually attempted. A failed attempt stays pending.
        String attempted=hash(List.of(action,options));
        if(data.has("status") && Set.of("UNRESOLVED","NO_PROGRESS").contains(data.get("status").getAsString()))return;
        pending.remove(attempted);Options next=null;String reason="";
        if(action.equals("SEARCH_TEXT") && data.has("complete") && !data.get("complete").getAsBoolean() && data.has("nextCursor") && !data.get("nextCursor").isJsonNull()) {
            next=new Options(options.path(),options.depth(),options.offset(),options.limit(),options.query(),options.regex(),options.caseSensitive(),options.glob(),data.get("nextCursor").getAsString(),options.startLine(),options.endLine());reason="相关搜索尚有未扫描文件";
        } else if(action.equals("READ_FILE") && data.has("nextLine") && !data.get("nextLine").isJsonNull()) {
            int start=data.get("nextLine").getAsInt();if(start>0){next=new Options(options.path(),null,null,null,null,null,null,null,null,start,start+199);reason="源码文件还有未读取行";}
        } else if(data.has("nextOffset") && !data.get("nextOffset").isJsonNull()) {
            int offset=data.get("nextOffset").getAsInt();if(offset>0){next=new Options(options.path(),options.depth(),offset,options.limit(),options.query(),options.regex(),options.caseSensitive(),options.glob(),null,null,null);reason="目录或符号结果尚有下一页";}
        }
        if(next!=null){String id=hash(List.of(action,next));pending.put(id,new Gap(id,"SOURCE_CONTINUATION",action,next,reason));}
    }
}
