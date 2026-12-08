package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatastoreSchemaServiceTest {
    static DatastoreSchemaService.Snapshot fixture(VerificationPlan.Source source,String environment) {
        var tables=List.of(new DatastoreSchemaService.Table("orders","CREATE TABLE orders (id varchar(32), status varchar(32))","FIXTURE",
                List.of(new DatastoreSchemaService.Column("id","VARCHAR",false,1),new DatastoreSchemaService.Column("status","VARCHAR",true,2)),List.of("id"),List.of()));
        return new DatastoreSchemaService.Snapshot(source,environment,"mysql","2026-12-07T00:00:00Z",List.of("orders"),tables,TestingJson.hash(tables));
    }
    @Test void metadataIncludesEveryColumnKeysAndNullabilityWithoutBusinessRows() throws Exception {
        try(var connection=DriverManager.getConnection("jdbc:h2:mem:ddl;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE")) {
            try(var statement=connection.createStatement()) {
                statement.execute("create table parent (id bigint primary key)");
                statement.execute("create table child_row (id bigint primary key, parent_id bigint references parent(id), title varchar(40) not null, optional_value varchar(40))");
                statement.execute("create table childXrow (decoy varchar(40))");
            }
            var snapshot=DatastoreSchemaService.inspect(connection,new VerificationPlan.Source("r","m","db"),"test","postgresql",List.of("child_row"));
            var table=snapshot.tables().getFirst();
            assertEquals(List.of("id","parent_id","title","optional_value"),table.columns().stream().map(DatastoreSchemaService.Column::name).toList());
            assertEquals(List.of("id"),table.primaryKey());assertEquals("parent",table.foreignKeys().getFirst().targetTable());
            assertFalse(table.columns().get(2).nullable());assertTrue(table.columns().get(3).nullable());
            assertEquals("JDBC_METADATA_PROJECTION",table.ddlSource());assertFalse(table.ddl().contains("decoy"));
            assertThrows(IllegalArgumentException.class,()->DatastoreSchemaService.inspect(connection,snapshot.source(),"test","postgresql",List.of("absent")));
        }
    }
    @Test void planMustHaveExactConnectionTableColumnsAndEnvironmentEvidence() {
        var plan=DatastoreChecksTest.check("SQL","order.id");var snapshot=fixture(plan.connection(),"test");
        assertDoesNotThrow(()->DatastoreSchemaService.validate(plan,List.of(snapshot)));
        assertThrows(IllegalArgumentException.class,()->DatastoreSchemaService.validate(plan,List.of()));
        var wrong=fixture(new VerificationPlan.Source("other","module","connection"),"test");
        assertThrows(IllegalArgumentException.class,()->DatastoreSchemaService.validate(plan,List.of(wrong)));
        var bad=new VerificationPlan("SQL",plan.connection(),plan.description(),new VerificationPlan.Sql("orders",List.of("invented"),false,plan.sql().where()),null,null,plan.expect(),1000);
        assertThrows(IllegalArgumentException.class,()->DatastoreSchemaService.validate(bad,List.of(snapshot)));
        var reads=List.of(new ApiTestPlanningService.ReadEvent("READ_DATASTORE_SCHEMA",List.of("orders"),0,null,snapshot));
        assertEquals(1,DatastoreSchemaService.snapshots(reads,"test").size());assertTrue(DatastoreSchemaService.snapshots(reads,"prod").isEmpty());
    }
    @Test void injectedIdentifiersStopBeforeResolvingCredentials() {
        var contexts=mock(ProjectContextService.class);var service=new DatastoreSchemaService(contexts);
        assertThrows(IllegalArgumentException.class,()->service.read(new VerificationPlan.Source("r","m","db"),"test",List.of("orders; DELETE FROM orders")));
        verifyNoInteractions(contexts);
    }
}
