package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.ProjectContextService.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.OptimisticLockingFailureException;

/** Reusable groups are scoped to a workspace and optionally one repository. */
@Service
public class VariableGroupService {
    public record Binding(String repositoryKey, String modulePath, String environment) {}
    public record Group(String id, Long version, String repositoryKey, String name, List<EnvironmentVariable> variables, List<Binding> bindings, String updatedAt) {}
    public record SaveGroup(String id, Long version, String repositoryKey, String name, List<EnvironmentVariable> variables) {}
    private record Payload(List<EnvironmentVariable> variables) {}
    private final EnvironmentVariableGroupRepository groups;
    private final ProjectContextRepository contexts;
    private final RepositoryCatalogClient catalog;
    private final ContextCredentialCipher cipher;
    @org.springframework.beans.factory.annotation.Value("${scenario.testing.workspace-id:default}")
    private String workspaceId = "default";
    public VariableGroupService(EnvironmentVariableGroupRepository groups, ProjectContextRepository contexts, RepositoryCatalogClient catalog, ContextCredentialCipher cipher) {
        this.groups=groups;this.contexts=contexts;this.catalog=catalog;this.cipher=cipher;
    }
    private String globalKey() { return "workspace:"+workspaceId; }
    private String scope(String repositoryKey) {
        if(repositoryKey==null || repositoryKey.isBlank())return globalKey();
        require(!repositoryKey.startsWith("workspace:"),"全局变量组请使用工作空间入口");catalog.scope(repositoryKey);return repositoryKey;
    }
    public List<Group> list(String repositoryKey) {
        String key=scope(repositoryKey);var rows=contexts.findAll();
        return groups.findByWorkspaceIdOrderByNameAsc(workspaceId).stream()
            .filter(g->g.repositoryKey.equals(globalKey()) || g.repositoryKey.equals(key)).map(g->view(g,rows)).toList();
    }
    private Group view(EnvironmentVariableGroup row,List<ProjectContext> rows) {
        return new Group(row.id,row.version,row.repositoryKey.equals(globalKey())?null:row.repositoryKey,row.name,variables(row),bindings(row.id,rows),row.updatedAt.toString());
    }
    private List<Binding> bindings(String id,List<ProjectContext> rows) {
        return rows.stream().filter(r->read(r.definitionJson,Definition.class).variableGroupIds().contains(id))
            .map(r->new Binding(r.repositoryKey.equals(globalKey())?null:r.repositoryKey,r.modulePath,r.environment)).toList();
    }
    private List<EnvironmentVariable> variables(EnvironmentVariableGroup row) { return read(cipher.decrypt(row.variablesEncrypted),Payload.class).variables(); }
    private EnvironmentVariableGroup owned(String id,boolean lock) {
        var row=(lock?groups.lockById(id):groups.findById(id)).orElseThrow(()->new IllegalArgumentException("变量组不存在，请刷新后重新绑定"));
        require(workspaceId.equals(row.workspaceId),"变量组不属于当前工作空间");return row;
    }
    /** Bindings are stored on the environment definition, in low-to-high priority order. */
    public List<EnvironmentVariable> resolve(String key,Definition definition,String origin,Map<String,String> origins) {
        return resolve(key,definition,origin,origins,null,null);
    }
    private List<EnvironmentVariable> resolve(String key,Definition definition,String origin,Map<String,String> origins,EnvironmentVariableGroup replacing,List<EnvironmentVariable> replacement) {
        var result=new LinkedHashMap<String,EnvironmentVariable>();
        for(String id:definition.variableGroupIds()) {
            var group=replacing!=null && id.equals(replacing.id)?replacing:owned(id,false);
            require(group.repositoryKey.equals(globalKey()) || group.repositoryKey.equals(key),"只能绑定工作空间或当前项目的变量组");
            var values=replacing!=null && id.equals(replacing.id)?replacement:variables(group);
            mergeVariables(result,values);values.forEach(v->origins.put(v.key(),origin+" · "+group.name));
        }
        mergeVariables(result,definition.variables());definition.variables().forEach(v->origins.put(v.key(),origin));
        return List.copyOf(result.values());
    }
    @Transactional
    public Group save(SaveGroup request) {
        require(request!=null && request.name()!=null && !request.name().isBlank() && request.name().trim().length()<=120,"请填写 1–120 字的变量组名称");
        require(request.variables()!=null,"请提供变量列表");validate(new Definition("","","",List.of(),request.variables()));
        String key=scope(request.repositoryKey());
        var row=request.id()==null?new EnvironmentVariableGroup():owned(request.id(),true);
        require(row.id==null || row.repositoryKey.equals(key),"变量组创建后不能更改所属范围");
        if(!Objects.equals(row.version,request.version()))throw new OptimisticLockingFailureException("变量组已更新，请刷新后重试");
        if(row.id==null) {row.id=UUID.randomUUID().toString();row.workspaceId=workspaceId;row.repositoryKey=key;}
        var peers=groups.findByWorkspaceIdOrderByNameAsc(workspaceId);
        require(peers.stream().noneMatch(g->!g.id.equals(row.id) && g.repositoryKey.equals(key) && g.name.equalsIgnoreCase(request.name().trim())),"当前范围已有同名变量组");
        require(request.id()!=null || peers.size()<500,"工作空间最多保存 500 个变量组");
        validateAffected(row,request.variables());
        row.name=request.name().trim();row.variablesEncrypted=cipher.encrypt(canonical(new Payload(request.variables())));row.updatedAt=Instant.now();
        groups.saveAndFlush(row);return view(row,contexts.findAll());
    }
    /** Validate descendants too: a group bound at project/global level can affect module overrides. */
    private void validateAffected(EnvironmentVariableGroup replacement,List<EnvironmentVariable> values) {
        var rows=contexts.findAll();var bound=rows.stream().filter(r->read(r.definitionJson,Definition.class).variableGroupIds().contains(replacement.id)).toList();
        var byId=new HashMap<String,ProjectContext>();rows.forEach(r->byId.put(r.id,r));
        for(var row:rows) {
            if(row.repositoryKey.startsWith("workspace:") && !row.repositoryKey.equals(globalKey()))continue;
            if(bound.stream().noneMatch(b->b.environment.equals(row.environment) && (b.repositoryKey.equals(globalKey()) || b.repositoryKey.equals(row.repositoryKey) && (b.modulePath.isEmpty() || b.modulePath.equals(row.modulePath)))))continue;
            var layers=new LinkedHashSet<String>();layers.add(id(globalKey(),"",row.environment));layers.add(id(row.repositoryKey,"",row.environment));layers.add(row.id);
            var merged=new LinkedHashMap<String,EnvironmentVariable>();
            for(var layer:layers) {var c=byId.get(layer);if(c!=null)mergeVariables(merged,resolve(c.repositoryKey,read(c.definitionJson,Definition.class),"",new HashMap<>(),replacement,values));}
        }
    }
    @Transactional
    public void delete(String id,Long version) {
        var row=owned(id,true);
        if(!Objects.equals(row.version,version))throw new OptimisticLockingFailureException("变量组已更新，请刷新后重试");
        require(bindings(id,contexts.findAll()).isEmpty(),"变量组仍被环境绑定，请先解除全部绑定");groups.delete(row);groups.flush();
    }
    /** Serialize deletion with a newly saved binding. */
    public void lockBindings(List<String> ids) { ids.stream().sorted().forEach(id->owned(id,true)); }
}
