package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.springframework.stereotype.Service;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Metadata-only tool. It accepts identifiers, never SQL, and never reads business rows. */
@Service
public class DatastoreSchemaService {
    public record Request(String modulePath,String connectionId,List<String> tables) {}
    public record Column(String name,String type,boolean nullable,int ordinal) {}
    public record Relation(String column,String targetTable,String targetColumn,int sequence) {}
    public record Table(String name,String ddl,String ddlSource,List<Column> columns,List<String> primaryKey,List<Relation> foreignKeys) {}
    public record Snapshot(VerificationPlan.Source source,String environment,String kind,String capturedAt,
                           List<String> availableTables,List<Table> tables,String digest) {}
    private final ProjectContextService contexts;
    public DatastoreSchemaService(ProjectContextService contexts) {this.contexts=contexts;}

    public Snapshot read(VerificationPlan.Source source,String environment,List<String> requested) {
        require(environment!=null && !environment.isBlank(),"读取 DDL 需要选择已配置环境");
        require(requested!=null && requested.size()<=12 && new HashSet<>(requested).size()==requested.size(),"每次读取最多 12 张不同表；空数组列出表名");
        requested.forEach(DatastoreSchemaService::identifier);
        var settings=contexts.runtimeConnection(source,environment,"SQL");
        try(var connection=VerificationRuntime.openSqlConnection(settings)) {
            try {return inspect(connection,source,environment,settings.kind(),requested);}
            finally {connection.rollback();}
        } catch(IllegalArgumentException error) {throw error;}
        catch(Exception error) {throw new IllegalArgumentException("DDL 读取失败；请检查连接、元数据权限或超时，尚未生成验证查询");}
    }
    static Snapshot inspect(java.sql.Connection connection,VerificationPlan.Source source,String environment,String kind,List<String> requested) throws SQLException {
        var meta=connection.getMetaData();
        String catalog=connection.getCatalog(),schema="mysql".equals(kind)?null:connection.getSchema();
        var available=new TreeSet<String>();
        try(var rows=meta.getTables(catalog,schema,"%",new String[]{"TABLE"})) {
            while(rows.next()) {
                require(available.size()<500,"目标库超过 500 张表，需要缩小连接的数据库/Schema 范围；未截断结构");
                available.add(rows.getString("TABLE_NAME"));
            }
        }
        var tables=new ArrayList<Table>();
        for(String name:requested) {
            identifier(name);require(available.contains(name),"DDL 中不存在表："+name);
            var columns=new ArrayList<Column>();
            String escape=meta.getSearchStringEscape();
            String exact=name.replace(escape,escape+escape).replace("_",escape+"_").replace("%",escape+"%");
            try(var rows=meta.getColumns(catalog,schema,exact,"%")) {
                while(rows.next()) if(name.equals(rows.getString("TABLE_NAME"))) {
                    require(columns.size()<256,"目标表超过 256 列，未截断结构："+name);
                    columns.add(new Column(rows.getString("COLUMN_NAME"),rows.getString("TYPE_NAME"),rows.getInt("NULLABLE")!=DatabaseMetaData.columnNoNulls,rows.getInt("ORDINAL_POSITION")));
                }
            }
            require(!columns.isEmpty(),"无法读取完整字段："+name);
            columns.sort(Comparator.comparingInt(Column::ordinal));
            var primary=new TreeMap<Integer,String>();
            try(var rows=meta.getPrimaryKeys(catalog,schema,name)) {while(rows.next())primary.put(rows.getInt("KEY_SEQ"),rows.getString("COLUMN_NAME"));}
            var relations=new ArrayList<Relation>();
            try(var rows=meta.getImportedKeys(catalog,schema,name)) {while(rows.next())relations.add(new Relation(rows.getString("FKCOLUMN_NAME"),rows.getString("PKTABLE_NAME"),rows.getString("PKCOLUMN_NAME"),rows.getInt("KEY_SEQ")));}
            String ddl,origin;
            if("mysql".equals(kind)) {
                try(var statement=connection.createStatement()) {
                    statement.setQueryTimeout(5);
                    try(var rows=statement.executeQuery("SHOW CREATE TABLE `"+name+"`")) {require(rows.next(),"DDL 结果为空："+name);ddl=rows.getString(2);}
                }
                origin="SHOW_CREATE_TABLE";
            } else {
                // PostgreSQL has no SHOW CREATE TABLE. Keep the provenance explicit: structural projection, not original migration text.
                ddl="CREATE TABLE \""+name+"\" (\n"+String.join(",\n",columns.stream().map(c->"  \""+c.name().replace("\"","\"\"")+"\" "+c.type()+(c.nullable()?"":" NOT NULL")).toList())+"\n);";
                origin="JDBC_METADATA_PROJECTION";
            }
            require(ddl.length()<=64000,"DDL 超过读取上限，未截断结构："+name);
            tables.add(new Table(name,ddl,origin,List.copyOf(columns),List.copyOf(primary.values()),List.copyOf(relations)));
        }
        require(canonical(tables).length()<=180000,"本批 DDL 过大，请拆分表读取，未截断结构");
        return new Snapshot(source,environment,kind,Instant.now().toString(),List.copyOf(available),List.copyOf(tables),hash(tables));
    }
    static void identifier(String value) {require(value!=null && value.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"),"DDL 只接受当前数据库中的表标识符");}
    static List<Snapshot> snapshots(List<ApiTestPlanningService.ReadEvent> reads,String environment) {
        return reads.stream().filter(r->"READ_DATASTORE_SCHEMA".equals(r.action()) && r.result()!=null)
                .map(r->TestingJson.read(canonical(r.result()),Snapshot.class)).filter(s->Objects.equals(environment,s.environment())).toList();
    }
    static void validate(VerificationPlan plan,List<Snapshot> snapshots) {
        if(!"SQL".equals(plan.kind()))return;
        var table=snapshots.stream().filter(s->s.source().equals(plan.connection()) && hash(s.tables()).equals(s.digest()))
                .flatMap(s->s.tables().stream()).filter(t->t.name().equals(plan.sql().table())).reduce((a,b)->b)
                .orElseThrow(()->new IllegalArgumentException("必须先 READ_DATASTORE_SCHEMA 读取目标表 DDL，再生成查询："+plan.sql().table()));
        var columns=table.columns().stream().map(Column::name).collect(java.util.stream.Collectors.toSet());
        require(columns.containsAll(plan.sql().columns()) && plan.sql().where().stream().allMatch(f->columns.contains(f.column())),"验证查询包含 DDL 中不存在的字段："+plan.sql().table());
    }
}
