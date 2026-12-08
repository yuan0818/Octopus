package io.yuan.octopus.scenario.testing;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.lang.reflect.*;
import java.util.*;
import io.yuan.octopus.infra.common.RepositoryAnalysisOutput;

/** Structural diagnostics contain only schema vocabulary, field positions and types, never model values. */
final class RepositoryModelJson {
    private RepositoryModelJson() {}
    static FlowFailure invalid(String reason) { return new FlowFailure(FlowFailure.Code.MODEL_RESPONSE_INVALID,null,reason); }
    static <T> T parse(FlowModelClient.Response response,Class<T> type) {
        if(response!=null && response.outputTruncated())throw invalid("OUTPUT_TRUNCATED：模型达到单次输出上限，返回内容未完成；应压缩报告或调整输出预算后重试，不能接纳截断结果");
        if(response==null || response.content()==null || response.content().isBlank())throw invalid("EMPTY_RESPONSE：模型返回为空");
        if(response.content().length()>100000)throw invalid("OUTPUT_TOO_LARGE：返回超过十万字符限制");
        String text=response.content().strip().replaceFirst("(?i)^```json\\s*","").replaceFirst("^```\\s*","").replaceFirst("\\s*```$","");
        JsonElement json;
        try {
            var reader=new JsonReader(new StringReader(text));reader.setStrictness(Strictness.STRICT);
            json=JsonParser.parseReader(reader);
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw invalid("JSON_SYNTAX：只能返回一个完整 JSON 对象");
        } catch(FlowFailure error) {throw error;}
        catch(Exception error) {throw invalid("JSON_SYNTAX：JSON 语法无效"+closingDiagnostic(text)+(!text.endsWith("}")?"，返回可能未完整输出":"")+"；请重新生成完整对象，不要拼接说明或多个对象");}
        if(!json.isJsonObject())throw invalid("SCHEMA_TYPE：根节点应为对象，实际为"+kind(json));
        shape(json,type,type.getSimpleName());
        try { return TestingJson.read(json,type); }
        catch(RuntimeException error) {throw invalid("SCHEMA_TYPE：字段类型或数值范围不符合约定");}
    }
    /** Report only structural characters and offsets, never copy keys or data into diagnostics. */
    private static String closingDiagnostic(String text) {
        var stack=new ArrayDeque<Character>();boolean quoted=false,escaped=false;
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if(escaped) {escaped=false;continue;}
            if(quoted && c=='\\') {escaped=true;continue;}
            if(c=='"') {quoted=!quoted;continue;}
            if(quoted)continue;
            if(c=='{' || c=='[')stack.push(c);
            if(c=='}' || c==']') {
                if(stack.isEmpty())return "；第 "+(i+1)+" 字符存在多余的 "+c;
                char expected=stack.peek()=='{'?'}':']';
                if(c!=expected)return "；第 "+(i+1)+" 字符出现 "+c+"，此处应先闭合 "+expected+"（每层对象/数组须分别闭合）";
                stack.pop();
            }
        }
        return !quoted && !stack.isEmpty()?"；末尾仍有未闭合的对象/数组":"";
    }
    private static String kind(JsonElement value) {
        if(value.isJsonNull())return "null";if(value.isJsonArray())return "数组";if(value.isJsonObject())return "对象";
        if(value.getAsJsonPrimitive().isBoolean())return "布尔值";
        return value.getAsJsonPrimitive().isNumber()?"数字":"字符串";
    }
    /** Persist a bounded, value-free outline so repairs and checkpoint recovery can locate the rejected shape. */
    static Map<String,Object> diagnostic(FlowModelClient.Response response,Class<?> type,FlowFailure error) {
        String content=response==null || response.content()==null?"":response.content();
        var result=new LinkedHashMap<String,Object>();
        result.put("schemaVersion",RepositoryAnalysisOutput.VERSION);
        result.put("expectedRoot",type.getSimpleName());result.put("issue",error.getMessage());
        result.put("responseCharacters",content.length());result.put("responseHash",TestingJson.hash(content));
        if(response!=null) {
            if(response.finishReason()!=null)result.put("finishReason",Set.of("stop","length","max_tokens","end_turn","stop_sequence","tool_calls","tool_use","content_filter","refusal","pause_turn").contains(response.finishReason())?response.finishReason():"unknown");
            if(response.completionTokens()!=null)result.put("completionTokens",response.completionTokens());
            if(response.maxOutputTokens()!=null)result.put("maxOutputTokens",response.maxOutputTokens());
        }
        if(content.length()<=100000) {
            try {
                String text=content.strip().replaceFirst("(?i)^```json\\s*","").replaceFirst("^```\\s*","").replaceFirst("\\s*```$","");
                var reader=new JsonReader(new StringReader(text));reader.setStrictness(Strictness.STRICT);
                var json=JsonParser.parseReader(reader);
                if(reader.peek()==JsonToken.END_DOCUMENT)result.put("responseShape",outline(json,type,vocabulary(type),new int[]{80}));
            } catch(Exception ignored) { /* Syntax failures carry a fingerprint and size, never raw fragments. */ }
        }
        return result;
    }
    private static Set<String> vocabulary(Type type) {
        var names=new HashSet<String>();
        if(type instanceof ParameterizedType p)for(var argument:p.getActualTypeArguments())names.addAll(vocabulary(argument));
        else if(type instanceof Class<?> c && c.isRecord())for(var field:c.getRecordComponents()) {
            names.add(field.getName());names.addAll(vocabulary(field.getGenericType()));
        }
        return names;
    }
    private static Object outline(JsonElement value,Type type,Set<String> names,int[] budget) {
        if(--budget[0]<0)return "结构摘要已截断";
        if(value.isJsonObject() && type instanceof Class<?> c && c.isRecord()) {
            var fields=new LinkedHashMap<String,Type>();for(var f:c.getRecordComponents())fields.put(f.getName(),f.getGenericType());
            var shape=new LinkedHashMap<String,Object>();int position=0;
            for(var entry:value.getAsJsonObject().entrySet()) {
                if(budget[0]<0)break;
                String key="field#"+(++position)+":"+(names.contains(entry.getKey())?entry.getKey():"<unknown>");
                shape.put(key,fields.containsKey(entry.getKey())?outline(entry.getValue(),fields.get(entry.getKey()),names,budget):kind(entry.getValue()));
            }
            return shape;
        }
        if(value.isJsonArray() && type instanceof ParameterizedType p && p.getRawType()==List.class) {
            var examples=new ArrayList<Object>();var array=value.getAsJsonArray();
            for(int i=0;i<Math.min(2,array.size());i++)examples.add(outline(array.get(i),p.getActualTypeArguments()[0],names,budget));
            return Map.of("type","数组","length",array.size(),"firstItems",examples);
        }
        return kind(value);
    }
    private static void expected(boolean match,String path,String expected,JsonElement value) {
        if(!match)throw invalid("SCHEMA_TYPE："+path+" 应为"+expected+"，实际为"+kind(value));
    }
    private static void shape(JsonElement value,Type type,String path) {
        if(value.isJsonNull())return; // Required/non-null constraints are enforced by stage validators.
        if(type instanceof ParameterizedType p && p.getRawType()==List.class) {
            expected(value.isJsonArray(),path,"数组",value);
            int i=0;for(var item:value.getAsJsonArray())shape(item,p.getActualTypeArguments()[0],path+"["+(i++)+"]");
        } else if(type instanceof ParameterizedType p && p.getRawType()==Map.class) {
            expected(value.isJsonObject(),path,"对象",value);
            // Map keys may contain model-generated data. Only expose the schema location.
            for(var entry:value.getAsJsonObject().entrySet())shape(entry.getValue(),p.getActualTypeArguments()[1],path+"[*]");
        } else if(type instanceof Class<?> c && c.isRecord()) {
            expected(value.isJsonObject(),path,"对象",value);
            var fields=new LinkedHashMap<String,Type>();for(var f:c.getRecordComponents())fields.put(f.getName(),f.getGenericType());
            int position=0;
            for(var entry:value.getAsJsonObject().entrySet()) {
                position++;
                if(!fields.containsKey(entry.getKey()))throw invalid("SCHEMA_FIELD："+path+" 的 field#"+position
                        +(vocabulary(c).contains(entry.getKey())?"（"+entry.getKey()+"）":"")+" 未约定；此对象只允许字段："+String.join("、",fields.keySet()));
                shape(entry.getValue(),fields.get(entry.getKey()),path+"."+entry.getKey());
            }
        } else if(type==String.class)expected(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(),path,"字符串",value);
        else if(type==Boolean.class || type==boolean.class)expected(value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(),path,"布尔值",value);
        else if(type==Integer.class || type==int.class) {
            expected(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber(),path,"整数",value);
            try {value.getAsBigDecimal().intValueExact();}catch(ArithmeticException error){throw invalid("SCHEMA_TYPE："+path+" 应为有效范围内的整数");}
        }
    }
}
