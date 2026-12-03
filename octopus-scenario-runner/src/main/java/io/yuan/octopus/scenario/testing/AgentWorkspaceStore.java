package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentWorkspaceStore {
    private final JdbcTemplate jdbc;
    private final ContextCredentialCipher cipher;
    public AgentWorkspaceStore(JdbcTemplate jdbc,ContextCredentialCipher cipher) { this.jdbc=jdbc;this.cipher=cipher; }
    @Transactional public Session create(Session session) {
        jdbc.update("insert ignore into agent_workspace_session(id,revision,archived,state,updated_at,payload) values(?,0,false,'IDLE',?,?)",
                session.id,session.updatedAt,encode(session));
        return get(session.id);
    }
    public Session get(String id) { return readRow(id,false); }
    @Transactional public Session update(String id,Consumer<Session> change) {
        var session=readRow(id,true);change.accept(session);session.updatedAt=Instant.now().toString();
        jdbc.update("update agent_workspace_session set revision=?,archived=?,state=?,updated_at=?,payload=? where id=?",
                session.revision,session.archived,state(session),session.updatedAt,encode(session),id);
        return session;
    }
    public List<Summary> list(boolean archived,int page) {
        require(page>=0 && page<10000,"会话页码无效");
        return jdbc.query("select payload from agent_workspace_session where archived=? order by updated_at desc,id desc limit 50 offset ?",
                (rs,i)->{var s=decode(rs.getString(1));return new Summary(s.id,s.title,s.updatedAt,state(s),s.archived,s.context);},archived,page*50);
    }
    public List<String> pending() {
        return jdbc.queryForList("select id from agent_workspace_session where state in ('QUEUED','RUNNING') and archived=false order by updated_at limit 100",String.class);
    }
    List<Session> recentForEvidence() {
        return jdbc.query("select payload from agent_workspace_session order by updated_at desc,id desc limit 50", (rs,i)->decode(rs.getString(1)));
    }
    private Session readRow(String id,boolean lock) {
        var rows=jdbc.query("select payload from agent_workspace_session where id=?"+(lock?" for update":""),(rs,i)->decode(rs.getString(1)),id);
        require(!rows.isEmpty(),"会话不存在");return rows.getFirst();
    }
    public static String state(Session s) { return s.current()==null?"IDLE":s.current().state; }
    private String encode(Object value) {
        require(cipher.available(),"请先配置工作台存储加密密钥");
        String text=canonical(value);require(text.length()<=8_000_000,"会话达到存储上限，请新建会话继续");return cipher.encrypt(text);
    }
    private Session decode(String value) {
        try { var s=read(cipher.decrypt(value),Session.class);require(s.formatVersion==1,"会话数据版本不支持");return s; }
        catch(RuntimeException e) { throw new FlowFailure(FlowFailure.Code.STORAGE_UNAVAILABLE,null,"会话暂不可读取，请检查存储密钥与数据版本"); }
    }
    static String memoryScope(Context c) {
        require(c!=null && c.repository()!=null,"请选择仓库版本后保存长期记忆");
        var r=c.repository();require(r.repositoryKey()!=null && !r.repositoryKey().isBlank() && r.branch()!=null && !r.branch().isBlank()
                && r.commitId()!=null && r.commitId().matches("[a-fA-F0-9]{40}"),"记忆需要确定的仓库、分支和提交");
        return hash(List.of(r.repositoryKey(),r.branch(),r.commitId()));
    }
    public List<Memory> memories(Context context,boolean includeRetired) {
        if(context==null || context.repository()==null || context.repository().commitId()==null || context.repository().commitId().isBlank())return List.of();
        return jdbc.query("select payload from agent_workspace_memory where scope_hash=?"+(includeRetired?"":" and state='CONFIRMED'")+" order by created_at desc,id desc limit 200",
                (rs,i)->read(cipher.decrypt(rs.getString(1)),Memory.class),memoryScope(context)).stream()
                .filter(m->m.context().flowId()==null || Objects.equals(m.context().flowId(),context.flowId())).toList();
    }
    @Transactional public Memory remember(Memory memory) {
        String scope=memoryScope(memory.context());
        if(memory.supersedes()!=null) {
            var prior=memory(memory.supersedes(),true);
            require(scope.equals(memoryScope(prior.context())) && (prior.context().flowId()==null || Objects.equals(memory.context().flowId(),prior.context().flowId())),"只能修订同一范围的记忆");
            retire(prior,"SUPERSEDED");
            memory=new Memory(memory.id(),memory.content(),prior.context(),memory.sourceSessionId(),memory.sourceMessageId(),memory.state(),memory.createdAt(),memory.supersedes());
        }
        jdbc.update("insert into agent_workspace_memory(id,scope_hash,state,created_at,payload) values(?,?,'CONFIRMED',?,?)",
                memory.id(),scope,memory.createdAt(),encode(memory));return memory;
    }
    @Transactional public void forget(String id,Context context) {
        var prior=memory(id,true);require(memoryScope(prior.context()).equals(memoryScope(context))
                && (prior.context().flowId()==null || Objects.equals(prior.context().flowId(),context.flowId())),"记忆不属于当前上下文");retire(prior,"RETIRED");
    }
    private Memory memory(String id,boolean locked) {
        var rows=jdbc.query("select payload from agent_workspace_memory where id=?"+(locked?" for update":""),(rs,i)->read(cipher.decrypt(rs.getString(1)),Memory.class),id);
        require(!rows.isEmpty(),"记忆不存在");return rows.getFirst();
    }
    private void retire(Memory m,String state) {
        var retired=new Memory(m.id(),m.content(),m.context(),m.sourceSessionId(),m.sourceMessageId(),state,m.createdAt(),m.supersedes());
        jdbc.update("update agent_workspace_memory set state=?,payload=? where id=?",state,encode(retired),m.id());
    }
}
