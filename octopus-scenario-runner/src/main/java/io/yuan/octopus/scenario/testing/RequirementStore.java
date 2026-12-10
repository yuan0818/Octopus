package io.yuan.octopus.scenario.testing;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static io.yuan.octopus.scenario.testing.Requirements.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

@Service
public class RequirementStore {
    private final JdbcTemplate jdbc;private final ContextCredentialCipher cipher;
    public RequirementStore(JdbcTemplate jdbc,ContextCredentialCipher cipher){this.jdbc=jdbc;this.cipher=cipher;}
    public Version get(String id,Integer revision) {
        var values=revision==null?jdbc.query("select v.payload from business_requirement_version v join business_requirement_head h on v.requirement_id=h.id and v.revision=h.revision where h.id=?",(r,i)->decode(r.getString(1)),id)
            :jdbc.query("select payload from business_requirement_version where requirement_id=? and revision=?",(r,i)->decode(r.getString(1)),id,revision);
        require(values.size()==1,"需求版本不存在");return values.getFirst();
    }
    public List<Version> list(String repositoryKey) {
        return jdbc.query("select v.payload from business_requirement_head h join business_requirement_version v on v.requirement_id=h.id and v.revision=h.revision where h.repository_hash=? order by h.id",(r,i)->decode(r.getString(1)),hash(repositoryKey));
    }
    @Transactional public Version save(Save request) {
        validate(request);String id=request.id()==null || request.id().isBlank()?"REQ-"+UUID.randomUUID():request.id();
        int revision=1;
        if(request.id()!=null && !request.id().isBlank()) {
            var heads=jdbc.queryForList("select revision from business_requirement_head where id=? for update",Integer.class,id);
            require(heads.size()==1 && Objects.equals(request.expectedRevision(),heads.getFirst()),"需求已更新，请刷新后再保存");
            require(get(id,heads.getFirst()).repositoryKey().equals(request.repositoryKey()),"需求不能移动到其他仓库");revision=heads.getFirst()+1;
        } else {
            require(request.expectedRevision()==null,"新需求不应指定旧版本");
            require(list(request.repositoryKey()).size()<500,"当前仓库最多保存 500 项需求");
            jdbc.update("insert into business_requirement_head(id,repository_hash,revision) values(?,?,0)",id,hash(request.repositoryKey()));
        }
        var unsigned=new Version(id,revision,request.repositoryKey(),request.title().strip(),request.sourceType(),request.sourceKey(),request.sourceUrl(),request.originalText(),request.state(),List.copyOf(request.clauses()),List.copyOf(request.links()),Instant.now().toString(),null);
        var value=new Version(id,revision,unsigned.repositoryKey(),unsigned.title(),unsigned.sourceType(),unsigned.sourceKey(),unsigned.sourceUrl(),unsigned.originalText(),unsigned.state(),unsigned.clauses(),unsigned.links(),unsigned.createdAt(),hash(unsigned));
        require(cipher.available(),"需求存储加密不可用");
        jdbc.update("insert into business_requirement_version(requirement_id,revision,payload) values(?,?,?)",id,revision,cipher.encrypt(canonical(value)));
        jdbc.update("update business_requirement_head set revision=? where id=?",revision,id);return value;
    }
    private Version decode(String payload){return read(cipher.decrypt(payload),Version.class);}
    static void validate(Save r) {
        require(r!=null && r.repositoryKey()!=null && !r.repositoryKey().isBlank() && r.repositoryKey().length()<=1000,"需求需要仓库范围");
        require(r.id()==null || r.id().isBlank() || r.id().matches("[A-Za-z0-9_-]{1,64}"),"需求编号无效");
        require(r.title()!=null && !r.title().isBlank() && r.title().length()<=300,"需求标题为 1–300 字符");
        require(Set.of("ACTIVE","RETIRED").contains(Objects.toString(r.state(),"")),"需求状态无效");
        require(r.originalText()!=null && !r.originalText().isBlank() && r.originalText().length()<=30000,"请保留需求原文，最多 30000 字符");
        require(r.sourceType()!=null && r.sourceType().matches("[A-Z_]{1,30}") && r.sourceKey()!=null && r.sourceKey().length()<=200 && r.sourceUrl()!=null && r.sourceUrl().length()<=2000,"需求来源无效");
        require(r.sourceUrl().isBlank() || r.sourceUrl().matches("https?://[^\\s]+"),"需求来源链接应为 HTTP(S) URL");
        require(r.clauses()!=null && !r.clauses().isEmpty() && r.clauses().size()<=100,"每项需求包含 1–100 条验收条款");
        var ids=new HashSet<String>();for(var c:r.clauses())require(c!=null && c.id()!=null && c.id().matches("[A-Za-z0-9_-]{1,64}") && ids.add(c.id()) && c.text()!=null && !c.text().isBlank() && c.text().length()<=4000,"条款需要唯一编号与有效正文");
        require(r.links()!=null && r.links().size()<=200,"需求关联最多 200 个 API");
        var links=new HashSet<String>();for(var link:r.links()) {
            require(link!=null && link.scope()!=null && r.repositoryKey().equals(link.scope().repositoryKey()) && link.scope().branch()!=null && !link.scope().branch().isBlank() && link.scope().commitId()!=null && link.scope().commitId().matches("[a-fA-F0-9]{40}"),"关联需要同一仓库的固定代码版本");
            require(link.operationRef()!=null && !link.operationRef().isBlank() && links.add(hash(List.of(link.scope().branch(),link.scope().commitId(),link.operationRef()))),"API 关联重复或为空");
            require(link.clauseIds()!=null && !link.clauseIds().isEmpty() && ids.containsAll(link.clauseIds()) && new HashSet<>(link.clauseIds()).size()==link.clauseIds().size(),"关联引用了未知或重复条款");
            require(Set.of("CONFIRMED","CANDIDATE").contains(Objects.toString(link.state(),"")) && link.reason()!=null && link.reason().length()<=2000,"关联状态或依据无效");
        }
        require(canonical(r).length()<=150000,"需求及关联总内容超过保存上限");
    }
    public Snapshot snapshot(RepositoryPlanningContext.Scope scope,Set<String> operations) {
        var clauses=new ArrayList<ClauseEvidence>();
        for(var v:list(scope.repositoryKey()))if(v.state().equals("ACTIVE"))for(var clause:v.clauses()) {
            var refs=v.links().stream().filter(l->l.state().equals("CONFIRMED") && l.scope().branch().equals(scope.branch()) && l.scope().commitId().equals(scope.commitId()) && operations.contains(l.operationRef()) && l.clauseIds().contains(clause.id())).map(Link::operationRef).distinct().toList();
            if(!refs.isEmpty())clauses.add(new ClauseEvidence(v.id()+"@"+v.revision()+":"+clause.id(),v.id(),v.revision(),v.title(),clause.id(),clause.text(),v.sourceType(),v.sourceKey(),v.sourceUrl(),v.digest(),refs));
        }
        return new Snapshot(scope,clauses.isEmpty()?"NOT_LINKED":"LINKED",List.copyOf(clauses));
    }
}
