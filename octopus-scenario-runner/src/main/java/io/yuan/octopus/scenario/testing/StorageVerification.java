package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Source-backed dependency inventory is separate from the assertions chosen by the model. */
public final class StorageVerification {
    public record Dependency(String id,String kind,String role,String access,String resource,
                             VerificationPlan.Source connection,List<String> responsePaths,String verification,
                             String condition,String explanation,List<String> evidenceIds) {}
    public record Review(String operationRef,String state,String explanation,List<String> evidenceIds,List<Dependency> dependencies) {}
    public record Obligation(String callId,String dependencyId,String decision,String reason,List<String> evidenceIds,List<String> checkIds) {}
    public record Entry(String callId,String dependencyId,String kind,String role,String resource,String state,String reason,List<String> checkIds) {}
    public record Report(boolean complete,List<Entry> entries) {}
    private StorageVerification() {}

    static void validateConnections(List<Review> reviews,DatastoreDesign.Context context) {
        if(reviews==null)return;
        for(var review:reviews)if(review!=null && review.dependencies()!=null)for(var dependency:review.dependencies())if(dependency!=null && dependency.connection()!=null)
            require(dependency.kind().equals(context.connections().get(dependency.connection())),"存储评估的连接与当前环境不匹配，请重新提交存储评估，原样使用已配置的仓库标识和连接信息，缺少连接时明确留空");
    }

    static List<Review> reviews(List<ApiTestPlanningService.ReadEvent> reads) {
        var result=new LinkedHashMap<String,Review>();
        for(var r:reads)if("ASSESS_STORAGE".equals(r.action()) && r.result()!=null) {
            var review=read(r.result(),Review.class);result.put(review.operationRef(),review);
        }
        return List.copyOf(result.values());
    }
    static void validateReview(Review review,Set<String> operations,Set<String> evidence) {
        require(review!=null && operations.contains(review.operationRef()),"存储评估需要已读取契约的 API");
        require(Set.of("COMPLETE","PARTIAL").contains(review.state()),"存储评估状态无效");
        text(review.explanation(),"存储评估范围与结论");refs(review.evidenceIds(),evidence);
        require(review.dependencies()!=null && review.dependencies().size()<=24,"存储依赖清单无效；无依赖也必须明确提交空清单和源码依据");
        var ids=new HashSet<String>();
        for(var d:review.dependencies()) {
            require(d!=null,"存储依赖为空");IrValidator.identifier(d.id(),"storage dependency");require(ids.add(d.id()),"存储依赖编号重复");
            require(Set.of("SQL","REDIS","KAFKA","NEO4J","OTHER").contains(d.kind()),"存储类型无效");
            require(Set.of("SOURCE_OF_TRUTH","CACHE","LOCK","RATE_LIMIT","MESSAGE","GRAPH","SEARCH","AUXILIARY").contains(d.role()),"存储职责无效");
            require(Set.of("READ","WRITE","READ_WRITE").contains(d.access()),"存储访问行为无效");
            require(Set.of("RESPONSE","STATE","BEHAVIOR").contains(d.verification()),"验证责任无效");
            text(d.resource(),"表、缓存键模式或其他资源");text(d.condition(),"访问分支条件");text(d.explanation(),"存储验证依据");refs(d.evidenceIds(),evidence);
            require(d.responsePaths()!=null && d.responsePaths().size()<=100,"响应字段来源清单无效");
            d.responsePaths().forEach(p->require(p!=null && p.matches("\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[\\*\\])*"),"响应来源路径无效"));
            if("RESPONSE".equals(d.verification()))require(!d.responsePaths().isEmpty() && !Set.of("LOCK","RATE_LIMIT","MESSAGE").contains(d.role()),"完整响应比较需要业务字段来源，锁/限流/消息不能冒充响应数据");
            if(Set.of("SOURCE_OF_TRUTH","CACHE","GRAPH").contains(d.role()) && !d.responsePaths().isEmpty())require("RESPONSE".equals(d.verification()),"响应数据来源不能降级为存在性或行为检查");
            if(d.connection()!=null) {text(d.connection().repositoryKey(),"连接仓库");require(d.connection().modulePath()!=null,"连接模块缺失");text(d.connection().connectionId(),"连接编号");}
        }
    }
    static void save(List<Review> batch,List<ApiTestPlanningService.ReadEvent> reads,Set<String> operations,Set<String> evidence) {
        require(batch!=null && !batch.isEmpty() && batch.size()<=3,"每次评估 1–3 个 API 的存储依赖");
        var existing=new LinkedHashMap<String,Review>();reviews(reads).forEach(r->existing.put(r.operationRef(),r));
        var seen=new HashSet<String>();
        for(var review:batch) {
            validateReview(review,operations,evidence);require(seen.add(review.operationRef()),"重复 API 存储评估");
            var previous=existing.get(review.operationRef());
            if(previous!=null)for(var old:previous.dependencies())require(review.dependencies().stream().anyMatch(d->d.id().equals(old.id()) && d.kind().equals(old.kind()) && d.role().equals(old.role()) && d.resource().equals(old.resource())),"不能删除或替换已识别存储；按用例分支说明不适用原因");
        }
        for(var review:batch) {
            reads.removeIf(r->"ASSESS_STORAGE".equals(r.action()) && r.targets().equals(List.of(review.operationRef())));
            reads.add(new ApiTestPlanningService.ReadEvent("ASSESS_STORAGE",List.of(review.operationRef()),0,null,review));
        }
    }
    static ApiTestPlanningService.Item attach(ApiTestPlanningService.Item item,List<Review> inventory) {
        if(item.execution()==null)return item;
        var operations=item.execution().calls().stream().map(CaseDesign.Call::operationRef).collect(java.util.stream.Collectors.toSet());
        var reviews=inventory.stream().filter(r->operations.contains(r.operationRef())).toList();
        require(reviews.stream().map(Review::operationRef).collect(java.util.stream.Collectors.toSet()).equals(operations),"必须先 ASSESS_STORAGE：逐 API 读取实现后识别存储及职责，不能只根据已生成的断言推断存储已覆盖");
        require(reviews.stream().allMatch(r->"COMPLETE".equals(r.state())),"存储调用链仍有未查明范围，请补读源码或交付明确缺口，不生成完整可执行场景");
        var execution=new CaseDesign(item.execution().calls(),item.execution().storageChecks(),reviews,item.execution().requirementChecks(),item.execution().requirementSnapshot());
        return new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),execution,item.gaps());
    }
    static void validateEmbedded(CaseDesign design,Set<String> evidence) {
        var operations=design.calls().stream().map(CaseDesign.Call::operationRef).collect(java.util.stream.Collectors.toSet());
        require(design.storageReviews().stream().map(Review::operationRef).collect(java.util.stream.Collectors.toSet()).equals(operations) && design.storageReviews().size()==operations.size(),"存储评估未覆盖所有调用或存在重复");
        for(var r:design.storageReviews()) {validateReview(r,operations,evidence);require("COMPLETE".equals(r.state()),"存储评估尚未完成");}
        require(design.storageChecks()!=null,"逐调用列出每个已识别存储的验证或排除决策，不能省略 storageChecks");
        design.storageChecks().forEach(o->{require(o!=null,"存储验证决策为空");text(o.reason(),"用例分支的验证/排除理由");refs(o.evidenceIds(),evidence);require(o.checkIds()!=null,"存储检查编号列表缺失");});
    }
    static Report inspect(CaseDesign design,DatastoreDesign.Context context) {
        if(design.storageReviews()==null)return new Report(true,List.of()); // Frozen legacy designs keep their semantics.
        var rows=new ArrayList<Entry>();var consumed=new HashSet<Obligation>();
        for(var call:design.calls()) {
            var review=design.storageReviews().stream().filter(r->r.operationRef().equals(call.operationRef())).findFirst().orElseThrow();
            for(var d:review.dependencies()) {
                var matches=design.storageChecks().stream().filter(o->call.id().equals(o.callId()) && d.id().equals(o.dependencyId())).toList();
                require(matches.size()==1,"存储遗漏或重复："+call.id()+" / "+d.id()+"（"+d.kind()+" "+d.resource()+"）需要逐项决策");
                var o=matches.getFirst();consumed.add(o);require(Set.of("VERIFY","NOT_APPLICABLE","GAP").contains(o.decision()),"存储验证决策无效");
                if(!"VERIFY".equals(o.decision())) {
                    require(o.checkIds().isEmpty(),"排除或缺口不能关联已验证检查");
                    rows.add(new Entry(call.id(),d.id(),d.kind(),d.role(),d.resource(),o.decision(),o.reason(),o.checkIds()));continue;
                }
                require(!o.checkIds().isEmpty() && new HashSet<>(o.checkIds()).size()==o.checkIds().size(),"需要实际检查编号，不能仅用文字声称验证");
                var checks=call.checks().stream().filter(c->o.checkIds().contains(c.id())).toList();
                require(checks.size()==o.checkIds().size(),"存储检查必须属于同一次 API 调用");
                boolean covered;
                if("BEHAVIOR".equals(d.verification()))covered=checks.stream().anyMatch(c->Set.of("JSON_EQUALS","JSON_EQUALS_CONTEXT","JSON_CONTAINS","JSON_CONTAINS_CONTEXT").contains(c.kind()));
                else {
                    require(d.connection()!=null && d.kind().equals(context.connections().get(d.connection())),"必要存储缺少可用连接或执行能力："+d.id()+"；保留 GAP，不能跳过");
                    covered=checks.stream().anyMatch(c->covers(c,d));
                }
                require(covered,"存储验证遗漏："+d.id()+" 的 "+d.verification()+" 责任未被匹配的连接、资源和字段检查覆盖；其他存储、COUNT/EXISTS 不能代替响应数据比较");
                rows.add(new Entry(call.id(),d.id(),d.kind(),d.role(),d.resource(),"COVERED",o.reason(),o.checkIds()));
            }
        }
        require(consumed.size()==design.storageChecks().size(),"存储决策引用了未知依赖或其他调用");
        return new Report(rows.stream().noneMatch(r->"GAP".equals(r.state())),List.copyOf(rows));
    }
    private static boolean covers(CaseDesign.Check check,Dependency d) {
        if(!DatastoreChecks.supports(check.kind()))return false;
        var assertion=new TestingModel.Assertion(check.id(),check.kind(),check.path(),CaseDesign.value(check.expectedJson()));
        var reads=DatastoreChecks.reads(assertion).stream().filter(r->d.connection().equals(r.connection()) && d.kind().equals(r.kind()) && (r.sql()!=null?d.resource().equals(r.sql().table()):r.redis()!=null && d.resource().equals(Objects.toString(r.redis().keyPrefix(),"")))).toList();
        if(reads.isEmpty())return false;
        if("STATE".equals(d.verification()))return DatastoreChecks.KIND.equals(check.kind());
        if(!DatastoreChecks.RESPONSE.equals(check.kind()))return false;
        var plan=DatastoreChecks.response(assertion);
        var ids=plan.reads().stream().filter(r->reads.contains(r.query())).map(ResponseVerification.Read::id).collect(java.util.stream.Collectors.toSet());
        var mappings=ResponseVerification.provenance(plan).stream().filter(m->ids.contains(m.readId())).toList();
        return d.responsePaths().stream().allMatch(path->mappings.stream().anyMatch(m->path.equals(m.path()) || "JSON".equals(m.kind()) && (path.startsWith(m.path()+".") || path.startsWith(m.path()+"["))));
    }
    static void requireComplete(Report report) {require(report.complete(),"存储验证仍有明确 GAP，不能生成或执行完整场景");}
    private static void refs(List<String> ids,Set<String> evidence) {require(ids!=null && !ids.isEmpty() && evidence.containsAll(ids),"存储结论必须引用本轮实际读取的源码证据");}
    private static void text(String value,String label) {require(value!=null && !value.isBlank() && value.length()<=2000,label+"需要明确说明");}
}
