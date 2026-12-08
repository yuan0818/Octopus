package io.yuan.octopus.infra.common;

import java.util.*;

/** Explicit model output shapes; source data cannot redefine tool parameters or reference sets. */
public final class SourceExplorationOutput {
    private SourceExplorationOutput() {}
    public static Map<String,Object> schema(boolean documentation,List<String> evidenceIds,List<String> operationRefs) {
        return schema(documentation,evidenceIds,operationRefs,null);
    }
    public static Map<String,Object> schema(boolean documentation,List<String> evidenceIds,List<String> operationRefs,List<String> inputPorts) {
        var options=options();var calls=calls();
        var references=references(evidenceIds);var operations=references(operationRefs);
        var port=inputPorts==null || inputPorts.isEmpty()?string():Map.<String,Object>of("type","string","enum",List.copyOf(inputPorts));
        var inputs=new LinkedHashMap<>(array(object("port",port,"source",Map.of("type","string","enum",List.of("literal","context","secret")),"valueJson",string())));
        if(inputPorts!=null && inputPorts.isEmpty())inputs.put("maxItems",0);
        if(documentation)return object("action",Map.of("type","string","enum",List.of("BATCH","LIST_TREE","SEARCH_TEXT","READ_FILE","LOOKUP_SYMBOL","FIND_REFERENCES","READ_API","DONE")),
                "exploration",options,"calls",calls,"reply",string(),"operationRefs",operations,
                "findings",array(object("title",string(),"description",string(),"condition",string(),"operationRefs",operations,"evidenceIds",references)),"questions",strings(),
                "checks",array(object("area",Map.of("type","string","enum",List.of("IMPLEMENTATION","REGISTRATION","ROUTING","ORDER","ACTIVATION","ERROR_HANDLING")),
                        "state",Map.of("type","string","enum",List.of("VERIFIED","NOT_APPLICABLE","UNKNOWN")),"explanation",string(),"evidenceIds",references,"gapKind",Map.of("type","string","enum",List.of("NONE","SOURCE_CONTINUATION","PRE_EXECUTION","BUSINESS_DECISION","EXTERNAL_UNAVAILABLE","TOOL_UNSUPPORTED","BUDGET_EXHAUSTED")),"continuationIds",strings())));
        return object("action",Map.of("type","string","enum",List.of("BATCH","LIST_TREE","SEARCH_TEXT","READ_FILE","LOOKUP_SYMBOL","FIND_REFERENCES","READ_API","SEARCH_FILES","READ_FILES","READ_METHODS","READ_DATASTORE_SCHEMA","SAVE_ITEMS","DONE")),
                "exploration",options,"calls",calls,"schemaRequests",array(object("modulePath",string(),"connectionId",string(),"tables",strings())),"operationRefs",operations,"files",strings(),"reply",string(),
                "testItems",array(object("id",string(),"title",string(),"category",Map.of("type","string","enum",List.of("NORMAL","ERROR","BOUNDARY","STATE","SECURITY")),
                        "preconditions",strings(),"steps",strings(),"expected",strings(),"evidenceIds",references,"automation",Map.of("type","string","enum",List.of("API","INTEGRATION","UNIT","MANUAL")),"missing",strings(),"gaps",array(object("kind",Map.of("type","string","enum",List.of("SOURCE_CONTINUATION","PRE_EXECUTION","BUSINESS_DECISION","EXTERNAL_UNAVAILABLE","TOOL_UNSUPPORTED","BUDGET_EXHAUSTED","OPTIONAL")),"description",string())),"execution",nullable(object("calls",array(object("id",string(),"operationRef",Map.of("type","string","enum",operationRefs),
                        "inputs",inputs,
                        "outputs",array(object("key",string(),"path",string(),"type",string(),"sensitive",Map.of("type","boolean"))),
                        "expectedStatus",integer(),"checks",array(object("id",string(),"kind",Map.of("type","string","enum",List.of("JSON_EQUALS","JSON_EXISTS","JSON_CONTAINS","JSON_EQUALS_CONTEXT","JSON_CONTAINS_CONTEXT","DATASTORE_VERIFY","DATASTORE_RESPONSE")),"path",nullable(string()),"expectedJson",string())),"evidenceIds",references)))))),"questions",strings());
    }
    public static Map<String,Object> options() {
        return nullable(object("path",nullable(string()),"depth",nullable(integer()),"offset",nullable(integer()),"limit",nullable(integer()),
                "query",nullable(string()),"regex",nullable(Map.of("type","boolean")),"caseSensitive",nullable(Map.of("type","boolean")),
                "glob",nullable(string()),"cursor",nullable(string()),"startLine",nullable(integer()),"endLine",nullable(integer())));
    }
    public static Map<String,Object> calls() {return array(object("action",Map.of("type","string","enum",List.of("LIST_TREE","SEARCH_TEXT","READ_FILE","LOOKUP_SYMBOL","FIND_REFERENCES")),"options",options()));}
    private static Map<String,Object> references(List<String> ids){return ids.isEmpty()?Map.of("type","array","items",string(),"maxItems",0):array(Map.of("type","string","enum",List.copyOf(ids)));}
    private static Map<String,Object> string(){return Map.of("type","string");}
    private static Map<String,Object> integer(){return Map.of("type","integer");}
    private static Map<String,Object> strings(){return array(string());}
    private static Map<String,Object> array(Map<String,Object> items){return Map.of("type","array","items",items);}
    private static Map<String,Object> nullable(Map<String,Object> schema){var copy=new LinkedHashMap<>(schema);copy.put("type",List.of(schema.get("type"),"null"));return copy;}
    private static Map<String,Object> object(Object... pairs){var props=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)props.put((String)pairs[i],pairs[i+1]);return Map.of("type","object","properties",props,"required",List.copyOf(props.keySet()),"additionalProperties",false);}
}
