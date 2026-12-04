package io.yuan.octopus.scenario.testing;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;

class ApiContractSnapshotTest {
    final Implementation impl = new Implementation(1, "main", "a".repeat(40), "app.Api.get():String");
    RepositoryCatalogClient.SourceContext packet(Implementation version) {
        return new RepositoryCatalogClient.SourceContext(new RepositoryCatalogClient.Contract(version.projectId(),version.branch(),version.commitId(),version.signature(),"GET","/test",
                Map.of(),Map.of("type","object"),Map.of("200",Map.of("type","string")),List.of()),
                List.of(new RepositoryCatalogClient.SourceEvidence("source",version.projectId(),version.commitId(),"Api.java",2,5,"ENTRY_METHOD","String get() { return value; }",false)),List.of());
    }
    @Test void sourceAndContractReadsReusePersistedFactsAcrossClientsButNeverAcrossVersions() throws Exception {
        var persisted = new HashMap<String,ApiContractSnapshotStore.Snapshot>(); var store = mock(ApiContractSnapshotStore.class);
        when(store.find(anyString())).thenAnswer(i -> Optional.ofNullable(persisted.get(i.getArgument(0))));
        when(store.save(anyString(),any())).thenAnswer(i -> {
            String key=i.getArgument(0); RepositoryCatalogClient.SourceContext context=i.getArgument(1);
            return persisted.computeIfAbsent(key,k -> new ApiContractSnapshotStore.Snapshot(k,ApiContractSnapshotStore.ANALYZER_REVISION,hash(context),context));
        });
        var calls=new AtomicInteger(); var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/query/endpoint-contract/source-context", exchange -> {
            calls.incrementAndGet();
            var version=exchange.getRequestURI().getQuery().contains("commitId="+"b".repeat(40)) ? new Implementation(1,"main","b".repeat(40),impl.signature()) : impl;
            byte[] bytes=canonical(Map.of("data",packet(version))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        }); server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort();
            var first=new RepositoryCatalogClient(url,store); var saved=first.contractSnapshot(impl,"GET","/test");
            assertEquals(packet(impl).contract(),first.contract(impl,"GET","/test"));
            var restarted=new RepositoryCatalogClient(url,store);
            assertEquals(saved.context(),restarted.sourceContext(impl,"GET","/test")); assertEquals(1,calls.get());
            var other=new Implementation(1,"main","b".repeat(40),impl.signature());
            assertNotEquals(saved.key(),restarted.contractSnapshot(other,"GET","/test").key()); assertEquals(2,calls.get());
            var endpoint=new RepositoryCatalogClient.Endpoint(1,impl.branch(),impl.commitId(),impl.signature(),"GET","/test");
            var documented=restarted.documented(CodeOperationFactory.create(endpoint,"app","api"));
            assertEquals(saved.context().contract().responseSchema(),documented.responseSchema());
            assertEquals(documented,CodeOperationFactory.withContract(documented,saved.context().contract()));
        } finally { server.stop(0); }
    }
    @Test void cacheIdentityAndValidationIncludeEndpointImplementationBranchAndFullCommit() {
        String key=ApiContractSnapshotStore.key(impl,"GET","/test");
        for (var different : List.of(new Implementation(2,impl.branch(),impl.commitId(),impl.signature()),
                new Implementation(1,"feature",impl.commitId(),impl.signature()),new Implementation(1,impl.branch(),"b".repeat(40),impl.signature()),
                new Implementation(1,impl.branch(),impl.commitId(),"other"))) {
            assertNotEquals(key,ApiContractSnapshotStore.key(different,"GET","/test"));
            assertThrows(IllegalArgumentException.class,()->RepositoryCatalogClient.validateContract(packet(impl).contract(),different,"GET","/test"));
        }
        assertNotEquals(key,ApiContractSnapshotStore.key(impl,"POST","/test"));
        assertNotEquals(key,ApiContractSnapshotStore.key(impl,"GET","/other"));
    }
}
