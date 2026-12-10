package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Optional user annotations on a versioned report; never an analysis/workflow gate. */
public final class RepositoryQuestions {
    private RepositoryQuestions() {}
    public record Reply(String answer,String updatedAt) {}
    public record Save(String answer,String expectedUpdatedAt) {}
    public record Question(String id,String question,List<String> relatedRules,Reply reply,String updatedAt) {}
    public static final String POLICY="待确认问题的回复完全可选，不得因此暂停任务或要求用户先回复。userReplies 是用户补充，不是源码验证结论，也不是运行时变量；只适用于当前仓库、分支和提交。回复不代表问题已完全解决，有冲突或不完整时保留不确定性。原报告保留归纳时的问题，unansweredQuestions 才是尚未回复的问题；不要重复索要已有回复。当前问题未回复时，不得从旧会话或摘要恢复已撤回的答案；当前回复优先于历史回复。";

    static List<Question> questions(RepositoryAnalysisService.Run run) {
        return questions(RepositoryAnalysisTasks.taskId(run),RepositoryAnalysisService.safeReport(run.report),run.questionReplies);
    }
    static List<Question> questions(String taskId,RepositoryAnalysisService.Report report,Map<String,Reply> replies) {
        if(report==null)return List.of();
        var entries=new LinkedHashMap<String,Set<String>>();
        if(report.questions()!=null)for(String text:report.questions())add(entries,text,null);
        if(report.rules()!=null)for(var rule:report.rules())if(rule.uncertainties()!=null)
            for(String text:rule.uncertainties())add(entries,text,rule.title());
        return entries.entrySet().stream().map(e->{
            String id=hash(List.of(Objects.toString(taskId,""),e.getKey()));
            var reply=replies==null?null:replies.get(id);
            return new Question(id,e.getKey(),List.copyOf(e.getValue()),reply==null || reply.answer().isBlank()?null:reply,reply==null?null:reply.updatedAt());
        }).toList();
    }
    private static void add(Map<String,Set<String>> entries,String text,String rule) {
        if(text==null || text.isBlank())return;
        var rules=entries.computeIfAbsent(text.strip(),k->new LinkedHashSet<>());
        if(rule!=null && !rule.isBlank())rules.add(rule);
    }
    static List<Question> questions(RepositoryAnalysisService.View view) {
        return view.questions()==null?questions(view.taskId(),view.report(),null):view.questions();
    }
    static Map<String,Object> context(RepositoryAnalysisService.View view) {
        var questions=questions(view);
        return Map.of("taskId",Objects.toString(view.taskId(),view.id()),"policy",POLICY,"revision",questions.stream().map(Question::updatedAt).filter(Objects::nonNull).max(String::compareTo).orElse("original"),
            "userReplies",questions.stream().filter(q->q.reply()!=null).map(q->Map.of(
                "questionId",q.id(),"question",q.question(),"answer",q.reply().answer(),
                "updatedAt",q.reply().updatedAt(),"source","USER_PROVIDED","relatedRules",q.relatedRules())).toList(),
            "unansweredQuestions",questions.stream().filter(q->q.reply()==null).map(Question::question).toList());
    }
}
