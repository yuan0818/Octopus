package io.yuan.octopus.verification;

import com.google.gson.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static io.yuan.octopus.verification.VerificationRules.require;

/** Closed, declarative full-response oracle. No SQL text, scripts or response-derived query parameters. */
public final class ResponseVerification {
    private static final Gson JSON = new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    public record Read(String id,String kind,VerificationPlan.Source connection,VerificationPlan.Sql sql,VerificationPlan.Redis redis) {
        public VerificationPlan query() { return new VerificationPlan(kind,connection,"Full response read: "+id,sql,redis,null,
                new VerificationPlan.Expectation(sql!=null?"$.rows[0]":"$.value","EXISTS",null),1000); }
    }
    public record ArrayRule(String path,List<String> keys,boolean ordered) {}
    /** Local DATETIME is never implicitly interpreted as UTC. Zone is required to compare it as an instant. */
    public record TimeRule(String path,String kind,String precision,String zone) {}
    public record NullEquivalence(String path,String reason) {}
    public record Plan(List<Read> reads,Object expected,List<ArrayRule> arrays,List<TimeRule> times,int timeoutMillis,VerificationRetry retry,List<NullEquivalence> nullEquivalences) {
        public Plan { nullEquivalences=nullEquivalences==null?List.of():List.copyOf(nullEquivalences); }
        public Plan(List<Read> reads,Object expected,List<ArrayRule> arrays,List<TimeRule> times,int timeoutMillis) {
            this(reads,expected,arrays,times,timeoutMillis,null,List.of());
        }
        public Plan(List<Read> reads,Object expected,List<ArrayRule> arrays,List<TimeRule> times,int timeoutMillis,VerificationRetry retry) {
            this(reads,expected,arrays,times,timeoutMillis,retry,List.of());
        }
    }
    public record Difference(String path,String reason,Object expected,Object actual,boolean expectedPresent,boolean actualPresent) {}
    public record Comparison(List<Difference> differences,List<Difference> equivalences) {}
    public record Result(boolean success,String code,String message,Object expected,Object actual,List<Difference> differences,List<Difference> equivalences) {
        public Result(boolean success,String code,String message,Object expected,Object actual,List<Difference> differences) {
            this(success,code,message,expected,actual,differences,List.of());
        }
    }
    private ResponseVerification() {}
    public static Plan parse(String text) {
        require(text!=null && text.length()<=200_000,"完整响应计划过大");
        JsonElement root;
        try {var reader=new com.google.gson.stream.JsonReader(new java.io.StringReader(text));reader.setStrictness(Strictness.STRICT);root=JsonParser.parseReader(reader);require(reader.peek()==com.google.gson.stream.JsonToken.END_DOCUMENT,"完整响应计划存在尾随内容");}
        catch(java.io.IOException e){throw new IllegalArgumentException("完整响应 JSON 无效",e);}
        var p=object(root,Set.of("reads","expected","arrays","times","timeoutMillis","retry","nullEquivalences"));
        VerificationRetry.validateJson(p.get("retry"));
        require(p.has("expected") && p.get("reads") instanceof JsonArray && p.get("arrays") instanceof JsonArray && p.get("times") instanceof JsonArray,"完整响应计划需要 reads/expected/arrays/times");
        for(var item:p.getAsJsonArray("reads")) {
            var r=object(item,Set.of("id","kind","connection","sql","redis"));
            var query=r.deepCopy();query.remove("id");query.addProperty("description","Full response read");query.addProperty("timeoutMillis",1000);
            query.add("expect",JsonParser.parseString(r.has("sql") && !r.get("sql").isJsonNull()?"{\"path\":\"$.rows[0]\",\"operator\":\"EXISTS\"}":"{\"path\":\"$.value\",\"operator\":\"EXISTS\"}"));
            VerificationJson.parse(query.toString());
        }
        for(var item:p.getAsJsonArray("arrays"))object(item,Set.of("path","keys","ordered"));
        for(var item:p.getAsJsonArray("times"))object(item,Set.of("path","kind","precision","zone"));
        if(p.has("nullEquivalences") && !p.get("nullEquivalences").isJsonNull()) {
            require(p.get("nullEquivalences").isJsonArray(),"空字段兼容规则必须是数组");
            for(var item:p.getAsJsonArray("nullEquivalences")) {
                var rule=object(item,Set.of("path","reason"));
                for(var key:List.of("path","reason"))require(rule.has(key) && rule.get(key).isJsonPrimitive() && rule.getAsJsonPrimitive(key).isString(),"空字段兼容规则需要文本字段路径和依据");
            }
        }
        require(p.has("timeoutMillis") && p.get("timeoutMillis").getAsBigDecimal().stripTrailingZeros().scale()<=0,"timeoutMillis 必须是整数");
        require(p.get("timeoutMillis").getAsBigDecimal().compareTo(BigDecimal.valueOf(1000))>=0 && p.get("timeoutMillis").getAsBigDecimal().compareTo(BigDecimal.valueOf(30000))<=0,"等待时间范围无效");
        var plan=JSON.fromJson(p,Plan.class);validate(plan);return plan;
    }
    private static JsonObject object(JsonElement value,Set<String> keys) {
        require(value!=null && value.isJsonObject(),"完整响应计划需要对象");var o=value.getAsJsonObject();
        require(keys.containsAll(o.keySet()),"完整响应计划包含未知字段");return o;
    }
    public static void validate(Plan p) {
        require(p.reads()!=null && !p.reads().isEmpty() && p.reads().size()<=12,"完整响应需要 1–12 个批量读取");
        require(p.timeoutMillis()>=1000 && p.timeoutMillis()<=30000,"完整响应等待时间为 1000–30000 毫秒");
        if(p.retry()!=null)p.retry().validate(p.timeoutMillis());
        var reads=new LinkedHashMap<String,Read>();
        for(var r:p.reads()) {
            VerificationRules.identifier(r.id());require(reads.put(r.id(),r)==null,"重复读取 ID");VerificationRules.validate(r.query());
            require(Set.of("SQL","REDIS").contains(r.kind()),"完整响应仅支持 SQL/Redis");
            if(r.sql()!=null)require(!r.sql().count() && r.sql().where().stream().anyMatch(f->"EQ".equals(f.operator()) && f.value()!=null && "context".equals(f.value().source())),"完整响应 SQL 必须按请求范围变量关联，不能使用 COUNT");
            else require(Set.of("GET","HGET").contains(r.redis().command()) && "context".equals(r.redis().key().source()),"完整响应 Redis 需要按请求变量 GET/HGET");
        }
        require(p.arrays()!=null && p.times()!=null && p.arrays().size()<=50 && p.times().size()<=100,"数组和时间规则无效");
        var paths=new HashSet<String>();
        for(var a:p.arrays()) {
            rulePath(a.path());require(paths.add(a.path()),"重复数组规则");
            require(a.keys()!=null && a.keys().size()<=8 && (a.ordered() || !a.keys().isEmpty()),"数组需要身份键或明确按顺序比较");
            require(new HashSet<>(a.keys()).size()==a.keys().size(),"重复数组身份键");a.keys().forEach(VerificationRules::identifier);
        }
        paths.clear();
        for(var t:p.times()) {
            rulePath(t.path());require(paths.add(t.path()),"重复时间规则");
            require(Set.of("local_datetime","instant","date","time").contains(t.kind()),"时间语义无效");
            require(t.precision()==null || Set.of("NANOS","MICROS","MILLIS","SECONDS").contains(t.precision()),"时间精度无效");
            if(t.zone()!=null)ZoneId.of(t.zone());
        }
        var used=new HashSet<String>();validateTemplate(p.expected(),null,reads,used,0);
        require(used.equals(reads.keySet()),"完整响应计划包含未使用的读取");
        require(p.nullEquivalences().size()<=100,"空字段兼容规则过多");paths.clear();
        var covered=coverage(p);
        for(var rule:p.nullEquivalences()) {
            rulePath(rule.path());
            require(rule.path().matches(".*\\.[A-Za-z_][A-Za-z0-9_]*$") && paths.add(rule.path()),"空字段兼容规则需要唯一的具体字段路径，不能使用根或数组元素");
            require(rule.reason()!=null && !rule.reason().isBlank() && rule.reason().length()<=500,"请说明契约或序列化允许省略空字段的依据");
            require(covered.containsKey(rule.path()) || covered.entrySet().stream().anyMatch(e->"JSON".equals(e.getValue()) && (rule.path().startsWith(e.getKey()+".") || rule.path().startsWith(e.getKey()+"[*]."))),"空字段兼容规则必须位于已映射的响应范围");
            require(p.arrays().stream().noneMatch(a->a.keys().stream().anyMatch(k->rule.path().equals(a.path()+"[*]."+k))),"数组身份字段不能兼容缺失或空值");
        }
    }
    private static void rulePath(String path) {require(path!=null && path.matches("\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[\\*\\])*"),"完整响应规则路径无效");}
    private static void validateTemplate(Object node,Read row,Map<String,Read> reads,Set<String> used,int depth) {
        require(depth<=24,"响应组装过深");
        if(!(node instanceof Map<?,?> m)) {require(!(node instanceof List<?>),"预期数组必须来自 $rows 或 $json");return;}
        if(m.containsKey("$column")) {
            require(m.size()==1 && row!=null && m.get("$column") instanceof String && row.sql().columns().contains(m.get("$column")),"$column 必须引用当前行已选择的列");return;
        }
        if(m.containsKey("$json")) {
            require(m.size()==1 && m.get("$json") instanceof Map<?,?>,"$json 结构无效");var spec=(Map<?,?>)m.get("$json");
            require(Set.of("read","path").containsAll(spec.keySet()),"$json 包含未知字段");var read=reads.get(spec.get("read"));
            require(read!=null && read.redis()!=null,"$json 必须引用 Redis JSON 读取");VerificationRules.path((String)spec.get("path"));used.add(read.id());return;
        }
        if(m.containsKey("$row") || m.containsKey("$rows")) {
            require(m.size()==1,"行映射不能混用其他字段");var spec=(Map<?,?>)m.values().iterator().next();
            require(spec!=null && Set.of("read","fields","match","onEmpty").containsAll(spec.keySet()),"行映射字段无效");
            var read=reads.get(spec.get("read"));require(read!=null && read.sql()!=null,"行映射必须引用 SQL 读取");used.add(read.id());
            require(spec.get("fields") instanceof Map<?,?> fields && !fields.isEmpty(),"行映射需要 fields");
            if(spec.containsKey("onEmpty"))require(m.containsKey("$row") && "null".equals(spec.get("onEmpty")),"onEmpty 仅支持单行缺失映射为 null");
            if(spec.containsKey("match")) {
                require(row!=null && spec.get("match") instanceof Map<?,?> match && !match.isEmpty(),"match 需要父行");
                ((Map<?,?>)spec.get("match")).forEach((child,parent)->require(read.sql().columns().contains(child) && row.sql().columns().contains(parent),"match 必须引用已选择的父子列"));
            }
            validateTemplate(spec.get("fields"),read,reads,used,depth+1);return;
        }
        require(m.keySet().stream().allMatch(k->k instanceof String s && !s.startsWith("$")),"未知响应组装指令");
        m.values().forEach(v->validateTemplate(v,row,reads,used,depth+1));
    }
    public static Object assemble(Plan p,Map<String,Object> documents) {return assemble(p.expected(),null,documents);}
    private static Object assemble(Object node,Map<?,?> row,Map<String,Object> documents) {
        if(!(node instanceof Map<?,?> m))return node;
        if(m.containsKey("$column")) {require(row!=null && row.containsKey(m.get("$column")),"读取结果缺少列");return row.get(m.get("$column"));}
        if(m.containsKey("$json")) {var s=(Map<?,?>)m.get("$json");Object value=JsonAssertionPaths.select(documents.get(s.get("read")),(String)s.get("path"));if(value==null)throw new Cardinality("Redis JSON value is absent or null");return value;}
        if(m.containsKey("$row") || m.containsKey("$rows")) {
            var s=(Map<?,?>)m.values().iterator().next();var document=(Map<?,?>)documents.get(s.get("read"));require(document!=null && document.get("rows") instanceof List<?>,"SQL 结果缺少 rows");
            var rows=((List<?>)document.get("rows")).stream().map(v->(Map<?,?>)v).filter(r->!(s.get("match") instanceof Map<?,?> match) || match.entrySet().stream().allMatch(e->scalarEqual(r.get(e.getKey()),row.get(e.getValue())))).toList();
            if(m.containsKey("$rows"))return rows.stream().map(r->assemble(s.get("fields"),r,documents)).toList();
            if(rows.isEmpty() && "null".equals(s.get("onEmpty")))return null;
            if(rows.size()!=1)throw new Cardinality("Expected one row in "+s.get("read")+", observed "+rows.size());
            return assemble(s.get("fields"),rows.getFirst(),documents);
        }
        var result=new LinkedHashMap<String,Object>();m.forEach((k,v)->result.put((String)k,assemble(v,row,documents)));return result;
    }
    static final class Cardinality extends IllegalArgumentException {Cardinality(String m){super(m);}}
    public static List<Difference> compare(Plan p,Object expected,Object actual) {
        return compareDetailed(p,expected,actual).differences();
    }
    public static Comparison compareDetailed(Plan p,Object expected,Object actual) {
        var differences=new ArrayList<Difference>();var equivalences=new ArrayList<Difference>();
        compare(p,"$","$",expected,actual,differences,equivalences,0);
        return new Comparison(List.copyOf(differences),List.copyOf(equivalences));
    }
    private static void diff(List<Difference> out,String path,String why,Object e,Object a,boolean ep,boolean ap) {
        require(out.size()<500,"完整响应差异超过 500 项，结果不完整");out.add(new Difference(path,why,e,a,ep,ap));
    }
    private static void compare(Plan p,String path,String rulePath,Object e,Object a,List<Difference> out,List<Difference> equivalences,int depth) {
        require(depth<=32,"响应层级过深");
        if(e==null || a==null) {if(e!=a)diff(out,path,"NULL_MISMATCH",e,a,true,true);return;}
        var time=p.times().stream().filter(t->t.path().equals(rulePath)).findFirst();
        if(time.isPresent()) {
            Object expectedTime=normalizeTime(e,time.get());
            try {
                Object actualTime=normalizeTime(a,time.get());
                var rule=time.get();
                if(!actualTime.equals(normalizeTime(a,new TimeRule(rule.path(),rule.kind(),"NANOS",rule.zone()))))
                    diff(out,path,"TIME_PRECISION",e,a,true,true);
                else if(!expectedTime.equals(actualTime))diff(out,path,"TIME_MISMATCH",e,a,true,true);
            }
            catch(java.time.DateTimeException | ClassCastException ex){diff(out,path,"TIME_FORMAT",e,a,true,true);}return;
        }
        if(e instanceof Map<?,?> em && a instanceof Map<?,?> am) {
            var keys=new LinkedHashSet<Object>(em.keySet());keys.addAll(am.keySet());
            for(var key:keys) {
                String child=path+"."+key;
                if(!em.containsKey(key) || !am.containsKey(key)) {
                    var rule=p.nullEquivalences().stream().filter(r->r.path().equals(rulePath+"."+key)).findFirst();
                    if(em.get(key)==null && am.get(key)==null && rule.isPresent())
                        diff(equivalences,child,rule.get().reason(),em.get(key),am.get(key),em.containsKey(key),am.containsKey(key));
                    else diff(out,child,!am.containsKey(key)?"MISSING_FIELD":"EXTRA_FIELD",em.get(key),am.get(key),em.containsKey(key),am.containsKey(key));
                }
                else compare(p,child,rulePath+"."+key,em.get(key),am.get(key),out,equivalences,depth+1);
            }return;
        }
        if(e instanceof List<?> el && a instanceof List<?> al) {
            var rule=p.arrays().stream().filter(r->r.path().equals(rulePath)).findFirst().orElseThrow(()->new IllegalArgumentException("数组缺少关联/顺序规则："+rulePath));
            if(!rule.keys().isEmpty()) {
                var ei=index(el,rule,path,true,out);var ai=index(al,rule,path,false,out);
                for(var key:ei.keySet()) {
                    if(!ai.containsKey(key))diff(out,path,"MISSING_ITEM",ei.get(key),null,true,false);
                    else compare(p,path+"[key="+key+"]",rulePath+"[*]",ei.get(key),ai.get(key),out,equivalences,depth+1);
                }
                for(var key:ai.keySet())if(!ei.containsKey(key))diff(out,path,"EXTRA_ITEM",null,ai.get(key),false,true);
                if(rule.ordered() && !new ArrayList<>(ei.keySet()).equals(new ArrayList<>(ai.keySet())))diff(out,path,"ORDER_MISMATCH",new ArrayList<>(ei.keySet()),new ArrayList<>(ai.keySet()),true,true);
            } else {
                for(int i=0;i<Math.max(el.size(),al.size());i++) {
                    if(i>=el.size() || i>=al.size())diff(out,path+"["+i+"]",i>=el.size()?"EXTRA_ITEM":"MISSING_ITEM",i<el.size()?el.get(i):null,i<al.size()?al.get(i):null,i<el.size(),i<al.size());
                    else compare(p,path+"["+i+"]",rulePath+"[*]",el.get(i),al.get(i),out,equivalences,depth+1);
                }
            }return;
        }
        if(!scalarEqual(e,a))diff(out,path,"VALUE_MISMATCH",e,a,true,true);
    }
    private static Map<List<Object>,Object> index(List<?> list,ArrayRule rule,String path,boolean expected,List<Difference> out) {
        var result=new LinkedHashMap<List<Object>,Object>();
        for(int i=0;i<list.size();i++) {
            Object item=list.get(i);
            if(!(item instanceof Map<?,?> m) || rule.keys().stream().anyMatch(k->!m.containsKey(k) || m.get(k)==null || m.get(k) instanceof Map || m.get(k) instanceof List)) {
                diff(out,path+"["+i+"]","MISSING_IDENTITY",expected?item:null,expected?null:item,expected,!expected);continue;
            }
            var key=rule.keys().stream().map(k->{Object v=m.get(k);return v instanceof Number n?(Object)new BigDecimal(n.toString()).stripTrailingZeros():v;}).toList();
            if(result.containsKey(key))diff(out,path+"["+i+"]","DUPLICATE_IDENTITY",expected?item:null,expected?null:item,expected,!expected);
            else result.put(key,item);
        }return result;
    }
    private static boolean scalarEqual(Object a,Object b) {return a instanceof Number x && b instanceof Number y?new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()))==0:Objects.equals(a,b);}
    private static Object normalizeTime(Object value,TimeRule rule) {
        String text=((String)value).replace(' ','T');ChronoUnit precision=rule.precision()==null?ChronoUnit.NANOS:ChronoUnit.valueOf(rule.precision());
        return switch(rule.kind()) {
            case "date" -> LocalDate.parse(text);
            case "time" -> LocalTime.parse(text).truncatedTo(precision);
            case "local_datetime" -> LocalDateTime.parse(text).truncatedTo(precision);
            case "instant" -> {
                try {yield OffsetDateTime.parse(text).toInstant().truncatedTo(precision);}
                catch(java.time.format.DateTimeParseException ex) {
                    if(rule.zone()==null)throw ex;
                    var local=LocalDateTime.parse(text);var zone=ZoneId.of(rule.zone());var offsets=zone.getRules().getValidOffsets(local);
                    require(offsets.size()==1,"时间存在 DST 歧义，不能自动换算");yield local.toInstant(offsets.getFirst()).truncatedTo(precision);
                }
            }
            default -> throw new IllegalArgumentException("Invalid time rule");
        };
    }
    /** Contract coverage paths backed by actual storage, including descendant fields of a complete Redis JSON. */
    public static Map<String,String> coverage(Plan p) {var result=new LinkedHashMap<String,String>();coverage(p.expected(),"$",result);return result;}
    public record FieldSource(String path,String readId,String kind) {}
    /** Track the actual read behind each mapped field; another read in the same plan is not coverage. */
    public static List<FieldSource> provenance(Plan p) {var out=new ArrayList<FieldSource>();provenance(p.expected(),"$",null,out);return List.copyOf(out);}
    private static void provenance(Object node,String path,String row,List<FieldSource> out) {
        if(!(node instanceof Map<?,?> m))return;
        if(m.containsKey("$column")) {out.add(new FieldSource(path,row,"COLUMN"));return;}
        if(m.containsKey("$json")) {out.add(new FieldSource(path,(String)((Map<?,?>)m.get("$json")).get("read"),"JSON"));return;}
        if(m.containsKey("$row") || m.containsKey("$rows")) {
            var spec=(Map<?,?>)m.values().iterator().next();String read=(String)spec.get("read");
            out.add(new FieldSource(path,read,m.containsKey("$rows")?"ARRAY":"ROW"));
            provenance(spec.get("fields"),path+(m.containsKey("$rows")?"[*]":""),read,out);return;
        }
        m.forEach((k,v)->provenance(v,path+"."+k,row,out));
    }
    private static void coverage(Object node,String path,Map<String,String> out) {
        if(!(node instanceof Map<?,?> m)) {out.put(path,"LITERAL");return;}
        if(m.containsKey("$column")) {out.put(path,"COLUMN");return;}
        if(m.containsKey("$json")) {out.put(path,"JSON");return;}
        if(m.containsKey("$row") || m.containsKey("$rows")) {
            out.put(path,m.containsKey("$rows")?"ARRAY":"ROW");coverage(((Map<?,?>)m.values().iterator().next()).get("fields"),path+(m.containsKey("$rows")?"[*]":""),out);return;
        }
        m.forEach((k,v)->coverage(v,path+"."+k,out));
    }
}
