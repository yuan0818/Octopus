package io.yuan.octopus.verification;

import static io.yuan.octopus.verification.VerificationPlan.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Closed query grammar: identifiers are quoted, values are bound, no executable model text. */
public final class VerificationRules {
    private VerificationRules() {}
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    public static final Set<String> SQL_OPERATORS = Set.of("EQ", "NE", "GT", "GE", "LT", "LE", "IS_NULL", "IS_NOT_NULL");
    public static final Set<String> UNARY = Set.of("EXISTS", "IS_NULL", "NOT_EXISTS");
    public static final Set<String> NULL_FILTERS = Set.of("IS_NULL", "IS_NOT_NULL");
    public static void require(boolean ok, String message) { if (!ok) throw new IllegalArgumentException(message); }
    public static void validate(VerificationPlan p) {
        require(p != null && Set.of("SQL", "REDIS", "KAFKA").contains(Objects.toString(p.kind(), "")), "请选择 SQL、Redis 或 Kafka 验证");
        var c = p.connection();
        require(c != null && c.repositoryKey() != null && !c.repositoryKey().isBlank() && c.repositoryKey().length() <= 1000
                && c.modulePath() != null && c.modulePath().length() <= 1000 && c.connectionId() != null
                && c.connectionId().matches("[A-Za-z_][A-Za-z0-9_.-]{0,99}"), "请选择项目、模块和已保存连接");
        require(p.description() != null && !p.description().isBlank() && p.description().length() <= 4000, "请说明要验证的业务结果");
        require(p.timeoutMillis() >= 1000 && p.timeoutMillis() <= 30000, "验证等待时间为 1–30 秒");
        if(p.retry()!=null) {
            require(!"KAFKA".equals(p.kind()),"Kafka 使用消息观察窗口，不配置存储重试");
            p.retry().validate(p.timeoutMillis());
        }
        require(p.expect() != null && Set.of("EQ", "NE", "EXISTS", "NOT_EXISTS", "IS_NULL", "GT", "GE", "LT", "LE").contains(Objects.toString(p.expect().operator(), "")), "请设置预期结果");
        path(p.expect().path());
        if (!UNARY.contains(p.expect().operator())) value(p.expect().value());
        else require(p.expect().value()==null,"存在性或空值检查不接受比较值");
        switch (p.kind()) {
            case "SQL" -> {
                require(p.redis() == null && p.kafka() == null && p.sql() != null, "SQL 检查只能包含 SQL 查询");
                Sql q = p.sql();
                require(q.table() != null && q.table().split("\\.", -1).length <= 2, "表名格式无效");
                for (String part : q.table().split("\\.", -1)) identifier(part);
                require(q.columns() != null && q.columns().size() <= 30 && (q.count() || !q.columns().isEmpty()), "请选择查询字段或计数");
                q.columns().forEach(VerificationRules::identifier);
                require(new HashSet<>(q.columns()).size() == q.columns().size(), "查询字段不能重复");
                require(q.where() != null && !q.where().isEmpty() && q.where().size() <= 10, "至少指定一个业务数据过滤条件");
                q.where().forEach(f -> { require(f != null, "查询条件不能为空"); identifier(f.column());
                    require(SQL_OPERATORS.contains(Objects.toString(f.operator(), "")), "不支持的 SQL 比较操作");
                    if(NULL_FILTERS.contains(f.operator()))require(f.value()==null,"SQL 空值过滤不绑定比较参数");else value(f.value()); });
                require(p.expect().path().equals("$.rowCount") || p.expect().path().startsWith("$.rows["), "SQL 结果字段使用 $.rows[0].字段名 或 $.rowCount");
                require(!q.count() || p.expect().path().equals("$.rows[0].count"),
                        "只统计匹配数量时，请使用 $.rows[0].count；$.rowCount 表示返回结果行数，COUNT(*) 始终返回一行");
                if(q.count() || p.expect().path().equals("$.rowCount")) numericExpectation(p.expect());
                if(!q.count() && p.expect().path().startsWith("$.rows[")) {
                    var path=Pattern.compile("\\$\\.rows\\[[0-9]{1,4}\\](?:\\.([A-Za-z_][A-Za-z0-9_]*))?").matcher(p.expect().path());
                    require(path.matches() && (path.group(1)==null || q.columns().contains(path.group(1))),"SQL 预期必须引用实际查询的字段");
                }
            }
            case "REDIS" -> {
                require(p.sql() == null && p.kafka() == null && p.redis() != null, "Redis 检查只能包含 Redis 查询");
                Redis q = p.redis();
                require(Set.of("GET", "HGET", "EXISTS", "TTL").contains(Objects.toString(q.command(), "")), "仅支持 GET、HGET、EXISTS、TTL");
                require(q.keyPrefix() != null && q.keyPrefix().length() <= 500, "Redis key 前缀过长"); value(q.key());
                require(!"HGET".equals(q.command()) || q.field() != null && !q.field().isBlank() && q.field().length() <= 200, "请填写 Hash 字段");
                require(p.expect().path().equals("$.value") || p.expect().path().startsWith("$.value."), "Redis 结果字段使用 $.value 或 $.value.字段名");
                require("HGET".equals(q.command()) || q.field()==null,"只有 HGET 可以配置 Hash 字段");
                if(Set.of("EXISTS","TTL").contains(q.command())) {
                    require("$.value".equals(p.expect().path()),"Redis EXISTS/TTL 返回标量，只能检查 $.value");
                    if("TTL".equals(q.command()))numericExpectation(p.expect());
                    else require(Set.of("EQ","NE").contains(p.expect().operator()) && ("context".equals(p.expect().value().source()) || p.expect().value().value() instanceof Boolean),"Redis EXISTS 需要比较布尔预期，不能检查返回值是否存在");
                }
            }
            case "KAFKA" -> {
                require(p.sql() == null && p.redis() == null && p.kafka() != null, "Kafka 检查只能包含 Kafka 查询");
                require(p.kafka().topic() != null && p.kafka().topic().matches("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,248}"), "请填写明确的 Kafka topic");
                value(p.kafka().key());
                require(p.expect().path().equals("$.value") || p.expect().path().startsWith("$.value."), "Kafka 检查字段使用 $.value 或 $.value.字段名");
            }
        }
        // A response comparison is a separate oracle, never an existence/count/TTL assertion.
        var parameters = new ArrayList<Value>();
        if (p.sql()!=null) p.sql().where().stream().filter(f->f.value()!=null).forEach(f->parameters.add(f.value()));
        if (p.redis()!=null) parameters.add(p.redis().key());
        if (p.kafka()!=null) parameters.add(p.kafka().key());
        require(parameters.stream().noneMatch(v->"response".equals(v.source())), "查询关联参数使用 context；response 仅用于比较本次 API 响应值");
        if (responseComparison(p)) {
            require("EQ".equals(p.expect().operator()), "API 与存储一致性必须比较相等");
            if ("SQL".equals(p.kind())) {
                require(!p.sql().count() && p.expect().path().matches("\\$\\.rows\\[0\\]\\.[A-Za-z_][A-Za-z0-9_]*"), "API 一致性必须读取业务字段，COUNT 或 rowCount 只能证明数量");
                String column=p.expect().path().substring("$.rows[0].".length());
                require(p.sql().where().stream().noneMatch(f->column.equals(f.column()) || f.value()!=null && reference(f.value()) && Objects.equals(f.value().value(),p.expect().value().value())),
                        "一致性查询不能用被比较字段或响应预期值过滤记录；请按业务 ID、租户等关联实体");
                require(p.sql().where().stream().anyMatch(f->"EQ".equals(f.operator()) && "context".equals(f.value().source())), "一致性查询必须按本次业务实体变量精确关联");
            } else require("REDIS".equals(p.kind()) && Set.of("GET","HGET").contains(p.redis().command())
                    && "context".equals(p.redis().key().source()) && !Objects.equals(p.redis().key().value(),p.expect().value().value()),
                    "API 一致性使用 GET/HGET 读取本次实体的业务值；EXISTS/TTL 不能证明字段一致");
        }
    }
    public static boolean reference(Value value) { return value!=null && ("context".equals(value.source()) || "response".equals(value.source())); }
    public static boolean responseComparison(VerificationPlan plan) { return plan.expect().value()!=null && "response".equals(plan.expect().value().source()); }
    private static void numericExpectation(Expectation expect) {
        require(!UNARY.contains(expect.operator()) && expect.value()!=null
                && ("context".equals(expect.value().source()) || expect.value().value() instanceof Number),"计数或 TTL 必须比较数值，存在性不能证明业务结果");
    }
    public static void identifier(String s) { require(s != null && IDENTIFIER.matcher(s).matches(), "表名和字段名仅支持字母、数字、下划线，且以字母或下划线开头"); }
    public static void path(String s) { require(s != null && s.length() <= 500 && s.matches("\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[[0-9]{1,4}\\])*"), "结果字段路径无效"); }
    public static void value(Value v) {
        require(v != null, "请设置测试值或流程变量");
        if (reference(v)) require(v.value() instanceof String s && s.matches("[A-Za-z_][A-Za-z0-9_.-]{0,199}"), "流程变量名无效");
        else require("literal".equals(v.source()) && (v.value() instanceof String s && s.length() <= 4000
                || v.value() instanceof Number n && Double.isFinite(n.doubleValue()) || v.value() instanceof Boolean), "验证参数只支持普通值或流程变量，不支持脚本和凭据");
    }
    public static List<Value> values(VerificationPlan p) {
        List<Value> values = new ArrayList<>();
        if (p.sql() != null) p.sql().where().stream().filter(f->!NULL_FILTERS.contains(f.operator())).forEach(f -> values.add(f.value()));
        if (p.redis() != null) values.add(p.redis().key());
        if (p.kafka() != null) values.add(p.kafka().key());
        if (!UNARY.contains(p.expect().operator())) values.add(p.expect().value());
        return values;
    }
    public static void variables(VerificationPlan p,Map<String,String> variables) {
        values(p).stream().filter(VerificationRules::reference).forEach(v->require(
                Set.of("string","integer","number","boolean").contains(Objects.toString(variables.get(v.value()),"")),"验证变量未声明或不是普通值："+v.value()));
        if(UNARY.contains(p.expect().operator()))return;
        var expected=p.expect().value();
        String type=reference(expected)?variables.get(expected.value()):expected.value() instanceof Number?"number":expected.value() instanceof Boolean?"boolean":"string";
        if(p.redis()!=null && "EXISTS".equals(p.redis().command()))require("boolean".equals(type),"Redis EXISTS 的预期变量必须是 boolean");
        if(p.sql()!=null && (p.sql().count() || "$.rowCount".equals(p.expect().path())) || p.redis()!=null && "TTL".equals(p.redis().command())
                || Set.of("GT","GE","LT","LE").contains(p.expect().operator()))require(Set.of("integer","number").contains(type),"数值比较需要 integer/number 预期变量");
    }
    public static Object resolve(Value v, Map<String, ?> context) {
        Object result = "literal".equals(v.source()) ? v.value() : context.get(String.valueOf(v.value()));
        require(result instanceof String || result instanceof Number || result instanceof Boolean, "验证所需的流程变量缺失或类型不正确");
        return result;
    }
    public static String sql(Sql q, String kind) {
        String quote = "mysql".equals(kind) ? "`" : "\"";
        java.util.function.Function<String, String> quoted = s -> quote + s + quote;
        String table = String.join(".", Arrays.stream(q.table().split("\\.")).map(quoted).toList());
        String columns = q.count() ? "COUNT(*) AS " + quoted.apply("count") : String.join(", ", q.columns().stream().map(quoted).toList());
        Map<String,String> operators = Map.of("EQ", "=", "NE", "<>", "GT", ">", "GE", ">=", "LT", "<", "LE", "<=");
        return "SELECT " + columns + " FROM " + table + " WHERE " + String.join(" AND ", q.where().stream()
                .map(f -> quoted.apply(f.column()) + (NULL_FILTERS.contains(f.operator()) ? "IS_NULL".equals(f.operator()) ? " IS NULL" : " IS NOT NULL" : " " + operators.get(f.operator()) + " ?")).toList()) + " LIMIT 101";
    }
    public static boolean matches(Expectation expect, Object document, Map<String, ?> context) {
        Object actual = document;
        var matcher = Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_]*)|\\[([0-9]+)\\]").matcher(expect.path().substring(1));
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                if (!(actual instanceof Map<?,?> m)) return false;
                if (!m.containsKey(matcher.group(1))) return "NOT_EXISTS".equals(expect.operator());
                actual = m.get(matcher.group(1));
            } else {
                int i = Integer.parseInt(matcher.group(2));
                if (!(actual instanceof List<?> l)) return false;
                if (i >= l.size()) return "NOT_EXISTS".equals(expect.operator());
                actual = l.get(i);
            }
        }
        if ("EXISTS".equals(expect.operator())) return actual != null;
        if ("IS_NULL".equals(expect.operator())) return actual == null;
        if ("NOT_EXISTS".equals(expect.operator())) return false;
        Object expected = resolve(expect.value(), context);
        if (actual instanceof Number a && expected instanceof Number b) {
            int compare = new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
            return switch (expect.operator()) { case "EQ" -> compare == 0; case "NE" -> compare != 0; case "GT" -> compare > 0; case "GE" -> compare >= 0; case "LT" -> compare < 0; case "LE" -> compare <= 0; default -> false; };
        }
        if("NE".equals(expect.operator()))return actual!=null && actual.getClass().equals(expected.getClass()) && !Objects.equals(actual,expected);
        return "EQ".equals(expect.operator()) && Objects.equals(actual, expected);
    }
    public static boolean matches(VerificationPlan plan, Object document, Map<String, ?> context) {
        if (responseComparison(plan) && plan.sql()!=null
                && (!(document instanceof Map<?,?> m) || !(m.get("rows") instanceof List<?> rows) || rows.size()!=1)) return false;
        return matches(plan.expect(),document,context);
    }
}
