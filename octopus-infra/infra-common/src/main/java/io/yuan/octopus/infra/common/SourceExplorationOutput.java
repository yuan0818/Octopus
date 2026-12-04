package io.yuan.octopus.infra.common;

import java.util.*;

/** Explicit model output shapes; source data cannot redefine tool parameters or reference sets. */
public final class SourceExplorationOutput {
    private SourceExplorationOutput() {}
    public static Map<String,Object> schema(boolean documentation,List<String> evidenceIds,List<String> operationRefs) {
        var options=nullable(object("path",nullable(string()),"depth",nullable(integer()),"offset",nullable(integer()),"limit",nullable(integer()),
                "query",nullable(string()),"regex",nullable(Map.of("type","boolean")),"caseSensitive",nullable(Map.of("type","boolean")),
                "glob",nullable(string()),"cursor",nullable(string()),"startLine",nullable(integer()),"endLine",nullable(integer())));
        var references=references(evidenceIds);var operations=references(operationRefs);
        if(documentation)return object("action",Map.of("type","string","enum",List.of("LIST_TREE","SEARCH_TEXT","READ_FILE","DONE")),
                "exploration",options,"reply",string(),"findings",array(object("title",string(),"description",string(),"condition",string(),"operationRefs",operations,"evidenceIds",references)),"questions",strings());
        return object("action",Map.of("type","string","enum",List.of("LIST_TREE","SEARCH_TEXT","READ_FILE","READ_API","SEARCH_FILES","READ_FILES","READ_METHODS","DONE")),
                "exploration",options,"operationRefs",operations,"files",strings(),"reply",string(),
                "testItems",array(object("id",string(),"title",string(),"category",Map.of("type","string","enum",List.of("NORMAL","ERROR","BOUNDARY","STATE","SECURITY")),
                        "preconditions",strings(),"steps",strings(),"expected",strings(),"evidenceIds",references,"automation",Map.of("type","string","enum",List.of("API","INTEGRATION","UNIT","MANUAL")),"missing",strings())),"questions",strings());
    }
    private static Map<String,Object> references(List<String> ids){return ids.isEmpty()?Map.of("type","array","items",string(),"maxItems",0):array(Map.of("type","string","enum",List.copyOf(ids)));}
    private static Map<String,Object> string(){return Map.of("type","string");}
    private static Map<String,Object> integer(){return Map.of("type","integer");}
    private static Map<String,Object> strings(){return array(string());}
    private static Map<String,Object> array(Map<String,Object> items){return Map.of("type","array","items",items);}
    private static Map<String,Object> nullable(Map<String,Object> schema){var copy=new LinkedHashMap<>(schema);copy.put("type",List.of(schema.get("type"),"null"));return copy;}
    private static Map<String,Object> object(Object... pairs){var props=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)props.put((String)pairs[i],pairs[i+1]);return Map.of("type","object","properties",props,"required",List.copyOf(props.keySet()),"additionalProperties",false);}
}
