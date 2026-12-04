package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.neo4j.driver.Driver;
import org.springframework.stereotype.Repository;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Immutable source facts and documents. A new analyzer revision never replaces historical facts. */
@Repository
public class ApiContractSnapshotStore {
    // Bump whenever the extraction rules or persisted source packet format changes.
    public static final int ANALYZER_REVISION = 4;
    public record Snapshot(String key, int analyzerRevision, String digest, RepositoryCatalogClient.SourceContext context) {}
    private final Driver driver;
    private volatile boolean initialized;
    public ApiContractSnapshotStore(Driver driver) { this.driver = driver; }
    private synchronized void initialize() {
        if (initialized) return;
        try (var session = driver.session()) {
            session.run("CREATE CONSTRAINT bt_api_facts IF NOT EXISTS FOR (n:ApiContractSnapshot) REQUIRE n.key IS UNIQUE").consume();
            session.run("CREATE CONSTRAINT bt_api_document IF NOT EXISTS FOR (n:ApiDocumentSnapshot) REQUIRE n.digest IS UNIQUE").consume();
        }
        initialized = true;
    }
    static String key(TestingModel.Implementation impl, String method, String path) {
        return hash(List.of(ANALYZER_REVISION, impl.projectId(), impl.branch(), impl.commitId(),
                impl.signature().replaceAll("\\s+", ""), method, path));
    }
    public Optional<Snapshot> find(String key) {
        initialize();
        try (var session = driver.session()) {
            return session.run("MATCH (s:ApiContractSnapshot {key:$key}) RETURN s.definition AS json", Map.of("key", key))
                    .list(r -> read(r.get("json").asString(), Snapshot.class)).stream().findFirst().map(this::verify);
        }
    }
    public Snapshot save(String key, RepositoryCatalogClient.SourceContext context) {
        initialize();
        var incoming = new Snapshot(key, ANALYZER_REVISION, hash(context), context);
        try (var session = driver.session()) {
            // The first successful analysis wins, including concurrent/retried prerequisites.
            return verify(session.executeWrite(tx -> read(tx.run("""
                    MERGE (s:ApiContractSnapshot {key:$key})
                    ON CREATE SET s.definition=$json, s.createdAt=datetime()
                    RETURN s.definition AS json
                    """, Map.of("key", key, "json", canonical(incoming))).single().get("json").asString(), Snapshot.class)));
        }
    }
    private Snapshot verify(Snapshot snapshot) {
        require(snapshot.analyzerRevision() == ANALYZER_REVISION && hash(snapshot.context()).equals(snapshot.digest()), "API 契约快照校验失败");
        return snapshot;
    }
    public ApiDocumentationService.Generated saveDocument(ApiDocumentationService.Generated document) {
        initialize();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> read(tx.run("""
                    MERGE (s:ApiDocumentSnapshot {digest:$digest})
                    ON CREATE SET s.definition=$json, s.createdAt=datetime()
                    RETURN s.definition AS json
                    """, Map.of("digest", document.digest(), "json", canonical(document))).single().get("json").asString(), ApiDocumentationService.Generated.class));
        }
    }
    public ApiDocumentationService.Generated document(String digest) {
        require(digest != null && digest.matches("[a-f0-9]{64}"), "API 文档版本无效");
        initialize();
        try (var session = driver.session()) {
            var rows = session.run("MATCH (s:ApiDocumentSnapshot {digest:$digest}) RETURN s.definition AS json", Map.of("digest", digest)).list();
            require(rows.size() == 1, "API 文档版本不存在");
            var document = read(rows.getFirst().get("json").asString(), ApiDocumentationService.Generated.class);
            require(digest.equals(ApiDocumentationService.digest(document)), "API 文档快照校验失败");
            return document;
        }
    }
}
