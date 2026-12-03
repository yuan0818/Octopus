package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** The library uses stable point IDs inside immutable flow revisions. */
public final class CaseLibraryPolicy {
    private CaseLibraryPolicy() {}
    public record Match(String action,String pointId,String title) {}
    public static String category(TestPoint point) {
        var g=point.generatedFrom();
        if(g!=null && g.category()!=null) return "BASELINE".equals(g.category())?"NORMAL":g.category();
        return point.assertions().values().stream().flatMap(List::stream)
                .anyMatch(a->"STATUS_EQUALS".equals(a.kind()) && a.expected() instanceof Number n && n.intValue()>=400)?"NEGATIVE":"NORMAL";
    }
    public static String contentHash(TestPoint p) {
        var value=new LinkedHashMap<String,Object>();
        var assertions=new TreeMap<String,List<String>>();
        p.assertions().forEach((call,list)->assertions.put(call,list.stream().map(a->{
            var item=new LinkedHashMap<String,Object>();item.put("kind",a.kind());
            // $.body is only an alias at runtime when the response has no actual body field.
            item.put("path",a.path());item.put("expected",a.expected());return canonical(normalized(GSON.toJsonTree(item)));
        }).distinct().sorted().toList()));
        value.put("assertions",assertions);value.put("inputs",p.inputOverrides());value.put("covers",p.covers().stream().sorted().toList());
        value.put("end",p.endAtStepRef());value.put("suppressed",p.suppressedOutputCalls()==null?List.of():p.suppressedOutputCalls());value.put("rule",p.intentionallyViolatedRule());
        return semanticHash(value);
    }
    /** Normalize numbers only for case matching; persisted flow/IR hashes must keep their original encoding. */
    public static String semanticHash(Object value) { return hash(normalized(GSON.toJsonTree(value))); }
    private static com.google.gson.JsonElement normalized(com.google.gson.JsonElement value) {
        if(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber())return new com.google.gson.JsonPrimitive(value.getAsBigDecimal().stripTrailingZeros());
        if(value.isJsonObject()) { var result=new com.google.gson.JsonObject();value.getAsJsonObject().entrySet().forEach(e->result.add(e.getKey(),normalized(e.getValue())));return result; }
        if(value.isJsonArray()) { var result=new com.google.gson.JsonArray();value.getAsJsonArray().forEach(e->result.add(normalized(e)));return result; }
        return value;
    }
    public static Match match(Flow flow,TestPoint incoming) {
        String content=contentHash(incoming);
        var identical=flow.testPoints().stream().filter(p->contentHash(p).equals(content)).findFirst();
        if(identical.isPresent())return new Match("DUPLICATE",identical.get().id(),identical.get().title());
        String key=incoming.generatedFrom()==null?null:incoming.generatedFrom().caseKey();
        var same=flow.testPoints().stream().filter(p->p.id().equals(incoming.id()) || key!=null && p.generatedFrom()!=null && key.equals(p.generatedFrom().caseKey())).toList();
        // Do not guess which historical case to replace when multiple cases share a condition.
        if(same.size()>1)return new Match("CONFLICT",null,"多个用例匹配同一条件，请人工选择");
        return same.isEmpty()?new Match("NEW",null,null):new Match("UPDATE",same.getFirst().id(),same.getFirst().title());
    }
    public static TestPoint withId(TestPoint p,String id) {
        return new TestPoint(id,p.title(),p.covers(),p.assertions(),p.inputOverrides(),p.intentionallyViolatedRule(),p.endAtStepRef(),p.suppressedOutputCalls(),p.generatedFrom());
    }
    public static String templateHash(Flow f) {
        return hash(new Flow(f.flowId(),0,"",f.initialContext(),f.nodes(),f.dependencies(),f.stateModels(),List.of(),f.steps(),f.cleanup()));
    }
}
