package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.VerificationPlan;
import io.yuan.octopus.verification.VerificationRules;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Server-owned connection allowlist and variable declarations for generated datastore assertions. */
final class DatastoreDesign {
    record Context(Map<VerificationPlan.Source,String> connections, Map<String,Variable> variables) {
        static Context empty() { return new Context(Map.of(), Map.of()); }
    }
    static Context context(RepositoryPlanningContext.Scope scope, Map<String,Object> taskContext) {
        var connections=new LinkedHashMap<VerificationPlan.Source,String>();
        var variables=new LinkedHashMap<String,Variable>();
        Object configured=taskContext.get("configuredContexts");
        if(configured instanceof List<?> backgrounds) for(Object value:backgrounds) if(value instanceof Map<?,?> background) {
            String module=Objects.toString(background.get("modulePath"),"");
            if(!module.isEmpty() && scope.modulePaths()!=null && !scope.modulePaths().isEmpty())
                require(scope.modulePaths().contains(module),"验证连接模块不属于当前源码范围");
            if(background.get("connections") instanceof List<?> list) for(Object item:list) if(item instanceof Map<?,?> connection) {
                String kind=Objects.toString(connection.get("kind"),"");
                if(Set.of("mysql","postgresql","redis").contains(kind) && connection.get("id") instanceof String id)
                    connections.put(new VerificationPlan.Source(scope.repositoryKey(),module,id),VerificationController.kind(kind));
            }
            if(background.get("variables") instanceof List<?> list) for(Object item:list) if(item instanceof Map<?,?> variable
                    && variable.get("key") instanceof String key && variable.get("type") instanceof String type) {
                if(Set.of("string","integer","number","boolean").contains(type)) {
                    var old=variables.putIfAbsent(key,new Variable(type,false));
                    require(old==null || old.type().equals(type),"不同模块的验证变量类型冲突："+key);
                }
            }
        }
        return new Context(Map.copyOf(connections),Map.copyOf(variables));
    }
    static void validate(VerificationPlan plan,Context context,Map<String,Variable> available) {
        VerificationRules.validate(plan);
        require(Set.of("SQL","REDIS").contains(plan.kind()),"结构化用例设计目前支持 SQL 与 Redis 数据验证");
        require(plan.kind().equals(context.connections().get(plan.connection())),"数据验证必须引用当前环境已保存且类型匹配的连接");
        VerificationRules.values(plan).stream().filter(VerificationRules::reference).forEach(v->{
            var variable=available.get(String.valueOf(v.value()));
            require(variable!=null && !variable.sensitive() && Set.of("string","integer","number","boolean").contains(variable.type()),
                    "数据验证只能引用当前调用输出、已完成上游或已声明的普通环境变量："+v.value());
        });
        VerificationRules.variables(plan,available.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->e.getValue().type())));
    }
    static boolean completeResponseRequested(String goal) {
        if(goal==null)return false;
        return java.util.regex.Pattern.compile("(?is)(完整.{0,30}(响应|返回)|(响应|返回).{0,30}完整|(API|接口|响应|返回|SQL|Redis|数据库|存储|数据).{0,60}一致|full.{0,20}response|response.{0,30}consisten|consisten.{0,30}(api|response))").matcher(goal).find();
    }
    static boolean required(ApiTestPlanningService.Result design) {
        return design.testItems().stream().filter(i->i.execution()!=null).flatMap(i->i.execution().calls().stream())
                .flatMap(c->c.checks().stream()).anyMatch(c->DatastoreChecks.supports(c.kind()));
    }
}
