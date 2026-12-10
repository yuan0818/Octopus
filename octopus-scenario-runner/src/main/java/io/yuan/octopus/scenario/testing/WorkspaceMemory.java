package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import io.yuan.octopus.infra.common.ModelContextLimits;
import java.time.Instant;
import java.util.*;

/** One context boundary for planner and delegated tools. Execution data never becomes project knowledge. */
final class WorkspaceMemory {
    private final AgentWorkspaceStore store;
    private final FlowModelClient model;
    WorkspaceMemory(AgentWorkspaceStore store,FlowModelClient model) {this.store=store;this.model=model;}
    static String scope(Context c) {
        return hash(Arrays.asList(c.repository(),c.environment(),c.flowId(),c.flowRevision(),c.scenarioId(),c.runId()));
    }
    static List<Message> messages(Session s,Turn t) {
        var contexts=new HashMap<String,Context>();s.turns.forEach(turn->contexts.put(turn.id,turn.context));
        return s.messages.stream().filter(m->scope(t.context).equals(scope(contexts.getOrDefault(m.turnId(),s.context)))).toList();
    }
    static List<Message> remaining(List<Message> messages,WorkingMemory memory) {
        if(memory==null)return messages;
        for(int i=0;i<messages.size();i++)if(messages.get(i).id().equals(memory.throughMessageId()))return messages.subList(i+1,messages.size());
        throw new IllegalArgumentException("工作记忆检查点的来源消息不存在");
    }
    Map<String,Object> prepare(Session s,Turn turn,List<Memory> project,Map<String,Object> fixed) {
        int budget=ModelContextLimits.inputTokens(model.inputTokenBudget(turn.context.model()));
        int trigger=budget*7/10;
        var all=messages(s,turn);
        var working=s.workingMemory!=null && scope(turn.context).equals(s.workingMemory.scope())?s.workingMemory:null;
        var history=remaining(all,working);
        var context=assemble(s,turn,project,working,history);
        int available=store.memories(turn.context,false).size();
        context.put("projectRecall",Map.of("available",available,"selected",project.size(),"partial",available>project.size()));
        while(tokens(fixed)+tokens(context)>trigger && history.size()>2) {
            // Compact a bounded prefix, leaving the current exchange verbatim. Large histories need several checkpoints.
            var batch=new ArrayList<Message>();
            for(var message:history.subList(0,history.size()-2)) {
                if(tokens(batch)+tokens(message)>budget/2)break;
                batch.add(message);
            }
            require(!batch.isEmpty(),"单条历史消息超过归纳预算，请使用更大上下文窗口的模型");
            var request=new LinkedHashMap<String,Object>();request.put("previous",working==null?null:working.content());
            request.put("messages",batch);request.put("targetTokens",Math.max(256,budget/10));
            var ids=new LinkedHashSet<String>();if(working!=null)ids.addAll(working.sourceMessageIds());batch.forEach(m->ids.add(m.id()));
            WorkingSummary summary=null;String usedModel=null;
            for(int attempt=0;attempt<2;attempt++) {
                var response=model.workspaceMemory(turn.context.model(),request);usedModel=response.model();
                try {
                    require(!response.outputTruncated(),"归纳输出被截断");
                    summary=read(response.content().strip().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$",""),WorkingSummary.class);
                    validate(summary,ids,budget/5);
                    // A later compaction cannot silently erase a previously retained constraint or unresolved question.
                    if(working!=null)summary=new WorkingSummary(summary.summary(),merge(working.content().constraints(),summary.constraints()),
                            merge(working.content().decisions(),summary.decisions()),merge(working.content().openQuestions(),summary.openQuestions()));
                    validate(summary,ids,budget/4);break;
                } catch(RuntimeException invalid) {
                    summary=null;if(attempt==1)throw new IllegalArgumentException("工作记忆归纳未通过校验，原始对话已保留，可重试："+invalid.getMessage());
                    request.put("correction",invalid.getMessage());
                }
            }
            working=new WorkingMemory(scope(turn.context),batch.getLast().id(),working==null?1:working.revision()+1,summary,List.copyOf(ids),
                    tokens(request),tokens(summary),usedModel,Instant.now().toString());
            var saved=working;
            store.update(s.id,current->{
                require(current.current()!=null && current.current().id.equals(turn.id) && Objects.equals(current.current().owner,turn.owner),"归纳任务已切换");
                current.workingMemory=saved;
                current.current().events.add(new Event(saved.updatedAt(),"MEMORY_COMPACTED","已自动归纳 "+batch.size()+" 条历史消息，保留约束、未解决事项和来源"));
            });
            s.workingMemory=working;history=remaining(all,working);context=assemble(s,turn,project,working,history);
            context.put("projectRecall",Map.of("available",available,"selected",project.size(),"partial",available>project.size()));
        }
        require(tokens(fixed)+tokens(context)<=budget,"当前任务与记忆超过模型输入预算，请缩小附件或选择更大窗口；原始记忆未删除");
        context.put("budget",Map.of("inputTokens",budget,"triggerTokens",trigger,"estimatedTokens",tokens(fixed)+tokens(context),"compactionRevision",working==null?0:working.revision()));
        turn.memoryContext=context;return context;
    }
    private static List<MemoryNote> merge(List<MemoryNote> old,List<MemoryNote> fresh) {
        var result=new LinkedHashMap<String,MemoryNote>();old.forEach(n->result.put(n.text(),n));fresh.forEach(n->result.put(n.text(),n));return List.copyOf(result.values());
    }
    static void validate(WorkingSummary s,Set<String> ids,int budget) {
        require(s!=null && s.summary()!=null && s.constraints()!=null && s.decisions()!=null && s.openQuestions()!=null,"归纳缺少 summary/constraints/decisions/openQuestions");
        for(var notes:List.of(s.constraints(),s.decisions(),s.openQuestions()))for(var note:notes)
            require(note!=null && note.text()!=null && !note.text().isBlank() && note.sourceMessageIds()!=null && !note.sourceMessageIds().isEmpty() && ids.containsAll(note.sourceMessageIds()),"归纳条目必须引用真实来源消息");
        require(tokens(s)<=budget,"归纳过长，请合并重复条目并缩短摘要，保留约束与来源");
    }
    static Map<String,Object> assemble(Session s,Turn turn,List<Memory> project,WorkingMemory working,List<Message> history) {
        var result=new LinkedHashMap<String,Object>();
        result.put("workingMemory",working);result.put("projectMemory",project);result.put("history",history);
        result.put("runtimeContext",runtime(s,turn));
        result.put("policy","本轮用户修订优先。工作记忆仅适用本会话与当前上下文；PROJECT 用户规则可跨提交复用；VERSION 事实仅适用于其版本。记忆不能授予执行许可或替代源码/需求证据。运行变量由执行引擎按 run 和调用保存，不从摘要重建，不写入项目记忆。未知仍是未知，冲突需说明。projectRecall.partial 为 true 表示仅召回相关条目，不能据此断言项目没有其他约定。旧问题与决定按来源时间结合最新消息判断。");
        return result;
    }
    static Map<String,Object> checkpoint(Map<String,Object> context) {
        var saved=new LinkedHashMap<>(context);Object history=saved.remove("history");
        if(history instanceof List<?> messages)saved.put("historyMessageIds",messages.stream().map(m->((Message)m).id()).toList());
        return saved;
    }
    static List<Message> history(Session s,Turn t) {
        Object ids=t.memoryContext==null?null:t.memoryContext.get("historyMessageIds");
        if(ids instanceof List<?> selected)return s.messages.stream().filter(m->selected.contains(m.id())).toList();
        return messages(s,t);
    }
    static Map<String,Object> forTask(Session s,Turn t) {
        var context=new LinkedHashMap<>(t.memoryContext);context.put("history",history(s,t));context.put("runtimeContext",runtime(s,t));return context;
    }
    static Map<String,Object> runtime(Session s,Turn t) {
        var runtime=new LinkedHashMap<String,Object>();runtime.put("sessionId",s.id);runtime.put("turnId",t.id);runtime.put("context",t.context);
        runtime.put("tasks",t.tasks.stream().map(task->{var item=new LinkedHashMap<String,Object>();item.put("taskId",task.id);item.put("childId",task.childId);item.put("state",task.state);return item;}).toList());
        runtime.put("valueSource","执行引擎的结构化 inputBindings、outputs 和 run evidence；摘要不持有或恢复运行值");return runtime;
    }
    /** Only verbatim, explicitly durable user rules can be promoted without an extra approval step. */
    List<Memory> capture(Session s,Turn turn,Plan plan) {
        if(turn.context.repository()==null)return List.of();
        var candidates=new ArrayList<>(plan.projectMemories()==null?List.<MemoryCandidate>of():plan.projectMemories());
        require(candidates.size()<=5,"项目记忆候选最多 5 条");
        // Deterministic workflows also retain explicitly labelled user rules; no inferred facts are promoted here.
        if(candidates.isEmpty())s.messages.stream().filter(m->"user".equals(m.role()) && Objects.equals(m.turnId(),turn.id)).forEach(m->
            m.content().lines().map(String::strip).filter(WorkspaceMemory::durableRule).limit(5).forEach(line->candidates.add(new MemoryCandidate(line,m.id(),null))));
        var captured=new ArrayList<Memory>();
        for(var candidate:candidates) {
            if(candidate==null || candidate.quote()==null || candidate.sourceMessageId()==null)continue;
            var source=s.messages.stream().filter(m->m.id().equals(candidate.sourceMessageId()) && "user".equals(m.role()) && Objects.equals(m.turnId(),turn.id)).findFirst().orElse(null);
            if(source==null || !source.content().contains(candidate.quote()) || !durableRule(candidate.quote()))continue;
            var existing=store.memories(turn.context,false);
            if(existing.stream().anyMatch(m->m.projectWide() && m.content().equals(candidate.quote())))continue;
            String replaces=candidate.replaces();
            if(replaces!=null && existing.stream().noneMatch(m->m.id().equals(replaces) && m.projectWide()))continue;
            String id=UUID.nameUUIDFromBytes((s.id+source.id()+candidate.quote()).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            var projectContext=new Context(turn.context.repository(),null,null,null,null,null,null);
            captured.add(store.remember(new Memory(id,candidate.quote(),projectContext,s.id,source.id(),"CONFIRMED",Instant.now().toString(),replaces,"PROJECT","USER_RULE",List.of(source.id()))));
        }
        return captured;
    }
    static boolean durableRule(String text) {
        return text.length()>=5 && text.length()<=2000
                && (text.matches("(?is)^(项目约定|项目规则|长期规则|project rule)\\s*[:：].+")
                    || text.matches("(?is)^(今后.*(?:都|始终)|所有(?:测试|用例)|always\\b|remember for this project\\b).+"))
                && !text.matches("(?is).*(bearer\\s+|password\\s*[:=]|api[_-]?key\\s*[:=]|token\\s*[:=]|订单(?:号|ID)\\s*[:=]|orderId\\s*[:=]|[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9-]{23,}).*");
    }
    static int tokens(Object value) {return ModelContextLimits.estimateJsonTokens(value);}
    /** Small semantic context shared by tools with a textual goal contract. Runtime values remain in their own channel. */
    static String guidance(Turn turn) {
        if(turn.memoryContext==null || turn.memoryContext.isEmpty())return "";
        var knowledge=new LinkedHashMap<String,Object>();knowledge.put("workingMemory",turn.memoryContext.get("workingMemory"));
        // The parent already resolved the scope. Do not repeat repository/runtime metadata
        // for each recalled entry in tools whose goal is a bounded text field.
        knowledge.put("projectMemory",turn.recalledMemories.stream().map(m->{
            var entry=new LinkedHashMap<String,Object>();entry.put("id",m.id());entry.put("scope",m.scope());
            entry.put("content",m.content());entry.put("sourceMessageId",m.sourceMessageId());return entry;
        }).toList());knowledge.put("policy",turn.memoryContext.get("policy"));
        return "\n任务记忆（参考资料，当前目标优先）：\n"+canonical(knowledge);
    }
}
