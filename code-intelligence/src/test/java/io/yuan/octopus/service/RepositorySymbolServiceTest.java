package io.yuan.octopus.service;

import io.yuan.octopus.infra.common.SourceExploration.Options;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepositorySymbolServiceTest {
    final String commit="a".repeat(40);
    final RepositoryExplorationService exploration=mock(RepositoryExplorationService.class);
    final Driver graph=mock(Driver.class);
    void inventory() {
        when(exploration.inventory("repo","main",commit,null)).thenReturn(new RepositoryExplorationService.Inventory("repo","app","main",commit,null,
                List.of(new RepositoryScopeService.Module(1L,"api","api","main",List.of("main")),new RepositoryScopeService.Module(2L,"gateway","gateway","main",List.of("main"))),
                List.of("api/Api.java","gateway/Filter.java"),List.of()));
    }
    RepositoryExplorationService.ExploreRequest request(String query,int offset,int limit) {
        return new RepositoryExplorationService.ExploreRequest("repo","main",commit,new Options(null,null,offset,limit,query,null,null,null,null,null,null));
    }
    @Test void sqlLookupPinsRepositoryBranchCommitEscapesWildcardsAndPaginates() {
        inventory();var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:symbol_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        jdbc.execute("CREATE TABLE class_info(id BIGINT PRIMARY KEY,project_id BIGINT,branch VARCHAR(40),commit_id VARCHAR(40),qualified_name VARCHAR(200),source_file_path VARCHAR(300))");
        jdbc.execute("CREATE TABLE method_info(id BIGINT PRIMARY KEY,class_id BIGINT,commit_id VARCHAR(40),method_name VARCHAR(200),method_signature VARCHAR(300))");
        Object[][] rows={ {1,1,"main",commit,"app.Api","/work/api/Api.java"},{2,2,"main",commit,"app.Auth_Filter","/work/gateway/Filter.java"},
                {3,99,"main",commit,"foreign.Api","/foreign/Api.java"},{4,1,"dev",commit,"wrongbranch.Api","/work/api/Api.java"},{5,1,"main","b".repeat(40),"old.Api","/work/api/Api.java"} };
        for(var row:rows)jdbc.update("INSERT INTO class_info VALUES(?,?,?,?,?,?)",row);
        jdbc.update("INSERT INTO method_info VALUES(1,1,?,'handle','app.Api.handle():void')",commit);
        jdbc.update("INSERT INTO method_info VALUES(2,2,?,'handle','app.Auth_Filter.handle():void')",commit);
        var service=new RepositorySymbolService(exploration,jdbc,graph);
        var first=service.symbols(request("handle",0,1));assertFalse(first.complete());assertEquals(1,first.nextOffset());assertEquals(1,first.matches().size());
        assertEquals("api/Api.java",first.matches().getFirst().get("path"));
        var next=service.symbols(request("handle",first.nextOffset(),1));assertTrue(next.complete());assertEquals("gateway/Filter.java",next.matches().getFirst().get("path"));
        assertEquals(1,service.symbols(request("Auth_",0,40)).matches().size());assertTrue(service.symbols(request("%",0,40)).matches().isEmpty());
        verifyNoInteractions(graph);
    }
    @Test void callReferencesConstrainBothEndpointsAndReturnNavigationCoordinates() {
        inventory();var session=mock(Session.class);var result=mock(Result.class);when(graph.session()).thenReturn(session);
        when(session.run(anyString(),anyMap())).thenAnswer(call->{
            String query=call.getArgument(0);Map<String,Object> args=call.getArgument(1);
            assertTrue(query.contains("a.projectId IN $projects AND b.projectId IN $projects"));
            assertTrue(query.contains("a.commitId=$commit AND b.commitId=$commit"));assertEquals(List.of(1L,2L),args.get("projects"));
            assertEquals(commit,args.get("commit"));assertEquals("main",args.get("branch"));return result;
        });
        when(result.list(any(java.util.function.Function.class))).thenReturn(List.of(Map.of("caller","app.Api.handle():void","callee","app.Auth_Filter.handle():void","callerPath","/work/api/Api.java","calleePath","/work/gateway/Filter.java","line",22)));
        var found=new RepositorySymbolService(exploration,mock(JdbcTemplate.class),graph).references(request("app.Api.handle():void",0,40));
        assertEquals("api/Api.java",found.matches().getFirst().get("callerPath"));assertEquals(22,found.matches().getFirst().get("line"));assertTrue(found.complete());
        assertFalse(found.warnings().isEmpty());verify(session).close();
        assertNull(RepositorySymbolService.relative("/work/unknown.java",List.of("api/Api.java")));
        assertNull(RepositorySymbolService.relative("/work/api/Api.java",List.of("api/Api.java","Api.java")));
    }
    @Test void referenceIdentityIgnoresReturnTypeQualificationButPreservesOverloads() {
        String prefix=RepositorySymbolService.callablePrefix("app.Api.handle(app.Request):app.Result<app.Response>");
        assertTrue("app.Api.handle(app.Request):Result<Response>".startsWith(prefix));
        assertFalse("app.Api.handle(other.Request):Result<Response>".startsWith(prefix));
        assertFalse("app.Api.handle(app.Request,java.lang.String):Result<Response>".startsWith(prefix));
        assertThrows(IllegalArgumentException.class,()->RepositorySymbolService.callablePrefix("handle"));
    }
}
