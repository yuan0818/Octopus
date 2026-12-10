package io.yuan.octopus.verification;

import java.util.*;
import static io.yuan.octopus.verification.VerificationRules.*;

/** Combine compatible reads without rewriting any reviewed field oracle or identity predicate. */
public final class VerificationBatch {
    private VerificationBatch() {}
    public static boolean compatible(VerificationPlan a,VerificationPlan b) {
        // Legacy state checks may deliberately wait for successive states. Only explicit
        // response consistency oracles promise that their values belong to one snapshot.
        if(!responseComparison(a) || !responseComparison(b))return false;
        if(!Objects.equals(a.connection(),b.connection()) || !a.kind().equals(b.kind()) || a.timeoutMillis()!=b.timeoutMillis() || !Objects.equals(a.retry(),b.retry()))return false;
        if("SQL".equals(a.kind()))return !a.sql().count() && !b.sql().count()
                && a.sql().table().equals(b.sql().table()) && a.sql().where().equals(b.sql().where());
        return "REDIS".equals(a.kind()) && a.redis().equals(b.redis());
    }
    public static VerificationPlan query(List<VerificationPlan> plans) {
        require(plans!=null && !plans.isEmpty() && plans.size()<=30,"每组需要 1–30 个数据检查");
        plans.forEach(VerificationRules::validate);
        var first=plans.getFirst();
        require(plans.size()==1 || plans.stream().allMatch(p->compatible(first,p)),"仅合并相同连接、实体条件、读取方式和等待时间的检查");
        if(!"SQL".equals(first.kind()) || first.sql().count())return first;
        var columns=new LinkedHashSet<String>();plans.forEach(p->columns.addAll(p.sql().columns()));
        require(columns.size()<=30,"合并查询最多读取 30 列");
        return new VerificationPlan(first.kind(),first.connection(),first.description(),
                new VerificationPlan.Sql(first.sql().table(),List.copyOf(columns),false,first.sql().where()),
                null,null,first.expect(),first.timeoutMillis(),first.retry());
    }
    /** Stable first-seen grouping. Different calls, predicates, windows or Redis commands never share a read. */
    public static List<List<Integer>> groups(List<VerificationPlan> plans) {
        var groups=new ArrayList<List<Integer>>();
        int windowStart=0;
        for(int i=0;i<plans.size();i++) {
            var plan=plans.get(i);validate(plan);List<Integer> selected=null;
            for(var group:groups.subList(windowStart,groups.size()))if(compatible(plans.get(group.getFirst()),plan)) {
                var columns=new HashSet<String>();
                if(plan.sql()!=null) {columns.addAll(plan.sql().columns());group.forEach(n->columns.addAll(plans.get(n).sql().columns()));}
                if(columns.size()<=30 && group.size()<30) {selected=group;break;}
            }
            if(selected==null) {selected=new ArrayList<>();groups.add(selected);}
            selected.add(i);
            if(!responseComparison(plan))windowStart=groups.size();
        }
        return groups.stream().map(List::copyOf).toList();
    }
}
