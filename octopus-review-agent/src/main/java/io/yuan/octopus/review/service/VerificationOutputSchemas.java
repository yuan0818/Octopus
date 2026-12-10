package io.yuan.octopus.review.service;

import java.util.*;
import static io.yuan.octopus.review.service.CaseOutputSchemas.*;

/** Typed generation contract; numeric or boolean oracles cannot fall through to string literal bindings. */
final class VerificationOutputSchemas {
    static final String NAME="verification_plan_v4";
    private static final Map<String,Object> NULL=type("null");
    private static final Map<String,Object> SCALAR=Map.of("type",List.of("string","number","boolean"));
    private VerificationOutputSchemas() {}

    static Map<String,Object> schema(Map<String,Object> context) {
        var variables=new TreeMap<String,String>();
        if(context.get("variables") instanceof Map<?,?> declarations)declarations.forEach((key,value)->{
            if(key instanceof String name && value instanceof String valueType)variables.put(name,valueType);
        });
        String kind=context.get("connection") instanceof Map<?,?> connection?Objects.toString(connection.get("kind"),""):"";
        var responseVariables=new TreeSet<String>();
        if(context.get("responseVariables") instanceof Map<?,?> outputs) outputs.forEach((key,value)->{
            if(key instanceof String name && Objects.equals(variables.get(name),value)) responseVariables.add(name);
        });
        var variants=new ArrayList<Map<String,Object>>();variants.add(NULL);
        if(kind.isEmpty() || Set.of("mysql","postgresql").contains(kind)) {
            variants.add(plan("SQL",sql(true,variables),NULL,NULL,numericExpectation(oneOf("$.rows[0].count"),variables)));
            variants.add(plan("SQL",sql(false,variables),NULL,NULL,responseExpectation(variables,responseVariables)));
        }
        if(kind.isEmpty() || "redis".equals(kind)) {
            variants.add(plan("REDIS",NULL,redis(oneOf("GET","HGET"),nullable("string"),variables),NULL,responseExpectation(variables,responseVariables)));
            variants.add(plan("REDIS",NULL,redis(oneOf("TTL"),NULL,variables),NULL,numericExpectation(oneOf("$.value"),variables)));
            variants.add(plan("REDIS",NULL,redis(oneOf("EXISTS"),NULL,variables),NULL,
                    object("path",oneOf("$.value"),"operator",oneOf("EQ","NE"),"value",binding("boolean",variables))));
        }
        if(kind.isEmpty() || "kafka".equals(kind))variants.add(plan("KAFKA",NULL,NULL,
                object("topic",string(),"key",binding("scalar",variables)),genericExpectation(variables)));
        return object("plan",union(variants),"questions",array(string()),"assumptions",array(string()));
    }

    private static Map<String,Object> plan(String kind,Map<String,Object> sql,Map<String,Object> redis,Map<String,Object> kafka,Map<String,Object> expect) {
        return object("kind",oneOf(kind),"connection",object("repositoryKey",string(),"modulePath",string(),"connectionId",string()),
                "description",string(),"sql",sql,"redis",redis,"kafka",kafka,"expect",expect,"timeoutMillis",type("integer"),
                "retry","KAFKA".equals(kind)?NULL:union(List.of(NULL,object("maxAttempts",type("integer"),"intervalMillis",type("integer"),"reason",string()))));
    }
    private static Map<String,Object> sql(boolean count,Map<String,String> variables) {
        return object("table",string(),"columns",array(string()),"count",Map.of("type","boolean","enum",List.of(count)),
                "where",array(union(List.of(
                        object("column",string(),"operator",oneOf("EQ","NE","GT","GE","LT","LE"),"value",binding("scalar",variables)),
                        object("column",string(),"operator",oneOf("IS_NULL","IS_NOT_NULL"),"value",NULL)))));
    }
    private static Map<String,Object> redis(Map<String,Object> command,Map<String,Object> field,Map<String,String> variables) {
        return object("command",command,"keyPrefix",string(),"key",binding("scalar",variables),"field",field);
    }
    private static Map<String,Object> numericExpectation(Map<String,Object> path,Map<String,String> variables) {
        return object("path",path,"operator",oneOf("EQ","NE","GT","GE","LT","LE"),"value",binding("number",variables));
    }
    private static Map<String,Object> genericExpectation(Map<String,String> variables) {
        return union(List.of(
                object("path",string(),"operator",oneOf("EQ","NE"),"value",binding("scalar",variables)),
                object("path",string(),"operator",oneOf("GT","GE","LT","LE"),"value",binding("number",variables)),
                object("path",string(),"operator",oneOf("EXISTS","IS_NULL","NOT_EXISTS"),"value",NULL)));
    }
    private static Map<String,Object> responseExpectation(Map<String,String> variables,Set<String> outputs) {
        if(outputs.isEmpty()) return genericExpectation(variables);
        return union(List.of(genericExpectation(variables),object("path",string(),"operator",oneOf("EQ"),
                "value",object("source",oneOf("response"),"value",Map.of("type","string","enum",List.copyOf(outputs))))));
    }
    private static Map<String,Object> binding(String expectedType,Map<String,String> variables) {
        var variants=new ArrayList<Map<String,Object>>();
        variants.add(object("source",oneOf("literal"),"value","scalar".equals(expectedType)?SCALAR:type(expectedType)));
        var allowed=variables.entrySet().stream().filter(e->"scalar".equals(expectedType)?Set.of("string","integer","number","boolean").contains(e.getValue())
                :"number".equals(expectedType)?Set.of("integer","number").contains(e.getValue()):expectedType.equals(e.getValue())).map(Map.Entry::getKey).toList();
        if(!allowed.isEmpty())variants.add(object("source",oneOf("context"),"value",Map.of("type","string","enum",allowed)));
        return union(variants);
    }
    private static Map<String,Object> union(List<Map<String,Object>> variants) {
        return variants.size()==1?variants.getFirst():Map.of("anyOf",List.copyOf(variants));
    }
}
