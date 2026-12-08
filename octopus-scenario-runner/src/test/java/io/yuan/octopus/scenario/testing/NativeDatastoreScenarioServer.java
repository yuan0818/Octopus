package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.scenario.ScenarioRunnerApplication;
import org.neo4j.harness.Neo4jBuilders;
import org.springframework.boot.builder.SpringApplicationBuilder;
import java.nio.file.*;
import java.util.*;

/** Real Spring controllers, Agent workflow, repositories and execution, with isolated metadata. */
public final class NativeDatastoreScenarioServer {
    public static void main(String[] args) throws Exception {
        Path out=Path.of(System.getenv("OCTOPUS_LIVE_OUTPUT"));
        Path temporary=Path.of(System.getenv("OCTOPUS_LIVE_BOOTSTRAP"));
        Path schema=temporary.resolve("business-schema.sql");
        try(var input=NativeDatastoreScenarioServer.class.getResourceAsStream("/db/business-testing.sql")) {
            Files.writeString(schema,new String(Objects.requireNonNull(input).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).replace("path(191)","path"));
        }
        try(var graph=Neo4jBuilders.newInProcessBuilder().withDisabledServer().build();
            var application=new SpringApplicationBuilder(ScenarioRunnerApplication.class).run(
                "--server.address=127.0.0.1","--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:native_journey;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "--spring.datasource.driver-class-name=org.h2.Driver","--spring.datasource.username=sa","--spring.datasource.password=",
                "--spring.jpa.hibernate.ddl-auto=none","--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
                "--spring.sql.init.mode=always","--spring.sql.init.schema-locations="+schema.toUri(),
                "--octopus.neo4j.uri="+graph.boltURI(),"--octopus.neo4j.username=evaluation","--octopus.neo4j.password=evaluation",
                "--scenario.testing.query-url=http://127.0.0.1:8080","--scenario.testing.review-url="+System.getenv("OCTOPUS_LIVE_MODEL_URL"),
                "--scenario.testing.reviewer=authorized-local-evaluation",
                "--scenario.testing.artifact-dir="+out.resolve("native-artifacts"),
                "--scenario.jmeter.home="+System.getenv("JMETER_HOME"),
                "--scenario.jmeter.plugin-dir="+temporary.resolve("plugins"),
                "--scenario.extensions.storage-dir="+temporary.resolve("extensions"),"--logging.level.root=WARN")) {
            Path ready=out.resolve("scenario-server.pending.json");
            Files.writeString(ready,TestingJson.canonical(Map.of("url","http://127.0.0.1:"+application.getEnvironment().getProperty("local.server.port")+"/api/business-testing","metadata","isolated H2 and Neo4j","seededFlows",0)));
            Files.move(ready,out.resolve("scenario-server.json"),StandardCopyOption.ATOMIC_MOVE);
            while(!Files.exists(out.resolve("stop-scenario-server")))Thread.sleep(250);
        }
    }
}
