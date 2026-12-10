package io.yuan.octopus.verification;

import com.google.gson.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import redis.clients.jedis.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import static io.yuan.octopus.verification.VerificationRules.*;

/** Loaded in JMeter's JVM by the compiler's fixed JSR223 templates. Never executes model scripts. */
public final class VerificationRuntime {
    public static final String VERSION = "8";
    private static final Gson JSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    public record ConnectionSettings(String kind, String host, int port, String database, String security,
                                     String username, String password) {
        @Override public String toString() { return "ConnectionSettings[redacted]"; }
    }
    public record Observation(String path, String operator, Object expected, Object actual, boolean actualPresent) {}
    public record Outcome(boolean success, String code, String message, Observation observation) {
        public Outcome(boolean success, String code, String message) { this(success, code, message, null); }
    }
    public record BatchOutcome(boolean success,String code,String message,List<Outcome> outcomes) {}
    record Read(Object document,Object raw) {}
    @FunctionalInterface interface Reader { Read read() throws Exception; }
    private VerificationRuntime() {}
    public static VerificationPlan plan(String json) { return VerificationJson.parse(json); }
    static ConnectionSettings settings(String file, String key) throws Exception {
        require(file != null, "验证连接未注入");
        var object = JsonParser.parseString(Files.readString(Path.of(file))).getAsJsonObject();
        require(object.has(key), "验证连接未注入");
        return JSON.fromJson(object.get(key), ConnectionSettings.class);
    }
    public static void validateConnection(ConnectionSettings c, String kind) {
        require(c != null && c.host() != null && !c.host().isBlank() && c.host().matches("[A-Za-z0-9_.:\\-\\[\\]]+")
                && c.port() >= 1 && c.port() <= 65535, "验证连接需要主机和端口");
        require(switch (kind) { case "SQL" -> Set.of("mysql", "postgresql").contains(c.kind()); case "REDIS" -> "redis".equals(c.kind()); case "KAFKA" -> "kafka".equals(c.kind()); default -> false; }, "验证类型和连接类型不匹配");
        String security = security(c);
        require(Set.of("plain", "tls", "sasl_ssl_plain", "sasl_ssl_scram256", "sasl_ssl_scram512").contains(security), "不支持的连接认证方式");
        if (!"KAFKA".equals(kind)) require(Set.of("plain", "tls").contains(security), "此连接只支持普通或 TLS 连接");
        if ("SQL".equals(kind)) require(c.database() != null && c.database().matches("[A-Za-z_][A-Za-z0-9_-]{0,63}"), "数据库名格式无效");
        if ("REDIS".equals(kind)) require(c.database() != null && (c.database().isBlank() || c.database().matches("[0-9]{1,2}") && Integer.parseInt(c.database()) <= 15), "Redis 数据库编号为 0–15");
        if ("KAFKA".equals(kind)) {
            if (security.startsWith("sasl_")) require(c.username() != null && !c.username().isBlank() && c.password() != null && !c.password().isEmpty(), "Kafka SASL 连接需要已保存的用户名和密码");
            else require((c.username() == null || c.username().isBlank()) && (c.password() == null || c.password().isEmpty()), "Kafka 已配置凭据，请选择对应的 SASL TLS 认证方式");
        }
    }
    private static String security(ConnectionSettings c) { return c.security() == null || c.security().isBlank() ? "plain" : c.security(); }
    private static String host(ConnectionSettings c) { return c.host().contains(":") && !c.host().startsWith("[") ? "[" + c.host() + "]" : c.host(); }
    public static Outcome capture(String planJson, String file, String key, Map<String,Object> markers, String markerKey) {
        try {
            var p = plan(planJson); var c = settings(file, key); validateConnection(c, p.kind());
            var captureProperties = kafkaProperties(c);
            captureProperties.setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_uncommitted");
            try (var consumer = new KafkaConsumer<String,String>(captureProperties)) {
                var partitions = consumer.partitionsFor(p.kafka().topic(), Duration.ofSeconds(5)).stream()
                        .map(i -> new TopicPartition(i.topic(), i.partition())).toList();
                require(!partitions.isEmpty() && partitions.size() <= 100, "Kafka topic 分区不可用或超出范围");
                // Snapshot before the HTTP operation: old messages can never prove a new event.
                markers.put(markerKey, consumer.endOffsets(partitions, Duration.ofSeconds(5)));
            }
            return new Outcome(true, "200", "Kafka observation boundary captured");
        } catch (Exception | LinkageError e) { return error(); }
    }
    public static Outcome verify(String planJson, String file, String key, Map<String,?> context, Map<String,Object> markers, String markerKey) {
        return verify(planJson,file,key,context,markers,markerKey,ignored->{});
    }
    public static Outcome verify(String planJson, String file, String key, Map<String,?> context, Map<String,Object> markers, String markerKey,
                                 java.util.function.Consumer<Map<String,Object>> evidence) {
        try {
            var p = plan(planJson); var c = settings(file, key); validateConnection(c, p.kind());
            values(p).forEach(v -> resolve(v, context));
            if ("KAFKA".equals(p.kind())) return kafka(p, c, context, markers.remove(markerKey));
            return readBatch(List.of(p),c,context,evidence).outcomes().getFirst();
        } catch (Exception | LinkageError e) { return error(); }
    }
    public static BatchOutcome verifyBatch(String plansJson,String file,String key,Map<String,?> context,
                                           java.util.function.Consumer<Map<String,Object>> evidence) {
        var plans=new ArrayList<VerificationPlan>();
        try {
            var array=JsonParser.parseString(plansJson).getAsJsonArray();
            require(!array.isEmpty() && array.size()<=30,"数据检查组大小无效");
            for(var item:array)plans.add(plan(item.toString()));
            var c=settings(file,key);validateConnection(c,plans.getFirst().kind());
            return readBatch(plans,c,context,evidence);
        } catch(Exception | LinkageError e) {return batchError(Math.max(1,plans.size()));}
    }
    private static BatchOutcome readBatch(List<VerificationPlan> plans,ConnectionSettings c,Map<String,?> context,
                                          java.util.function.Consumer<Map<String,Object>> evidence) {
        var query=VerificationBatch.query(plans);
        require(Set.of("SQL","REDIS").contains(query.kind()),"仅 SQL / Redis 支持共享查询");
        plans.forEach(p->values(p).forEach(v->resolve(v,context)));
        return observeBatch(plans,c,context,evidence,()->{
            if("SQL".equals(query.kind())) {var data=sql(query,c,context);return new Read(data,data);}
            var data=redisRead(query,c,context);return new Read(data.document(),data.raw());
        });
    }
    static BatchOutcome observeBatch(List<VerificationPlan> plans,ConnectionSettings c,Map<String,?> context,
                                     java.util.function.Consumer<Map<String,Object>> evidence,Reader reader) {
        try {
            var query=VerificationBatch.query(plans);
            long deadline = System.nanoTime() + Duration.ofMillis(query.timeoutMillis()).toNanos();
            int attempts=0;
            do {
                var attempt=new LinkedHashMap<String,Object>();
                var queryInfo=queryEvidence(query,c,context);
                queryInfo.put("observation",++attempts);
                queryInfo.put("comparisonCount",plans.size());
                if(plans.size()>1) {
                    queryInfo.remove("comparison");
                    queryInfo.put("comparisons",plans.stream().map(p->{
                        var comparison=new LinkedHashMap<String,Object>();comparison.put("path",p.expect().path());comparison.put("operator",p.expect().operator());
                        if(!UNARY.contains(p.expect().operator()))comparison.put("expected",resolve(p.expect().value(),context));
                        if(responseComparison(p)) {comparison.put("kind","API_RESPONSE");comparison.put("responseVariable",p.expect().value().value());comparison.put("requiresUniqueRow",p.sql()!=null);}
                        return comparison;
                    }).toList());
                }
                attempt.put("startedAt",java.time.Instant.now().toString());attempt.put("query",queryInfo);
                long started=System.nanoTime();Object document;
                try {
                    var read=reader.read();document=read.document();attempt.put("result",read.raw());
                    attempt.put("resultPresent",true);attempt.put("status","RETURNED");
                } catch(Exception | LinkageError failure) {
                    attempt.put("resultPresent",false);attempt.put("status","ERROR");
                    if(failure instanceof IllegalArgumentException && Set.of("验证结果过大","验证结果超过 100 行，请缩小查询范围").contains(Objects.toString(failure.getMessage(),"")))attempt.put("status","RESULT_LIMIT_EXCEEDED");
                    // Exception messages may include credentials or returned data.
                    attempt.put("errorType",failure.getClass().getSimpleName());throw failure;
                } finally {
                    attempt.put("elapsedMillis",(System.nanoTime()-started)/1_000_000);
                    try {evidence.accept(attempt);} catch(RuntimeException ignored) { /* Capture cannot change the verdict. */ }
                }
                // Every field is compared against this same read. Never accumulate passes across polls.
                var outcomes=plans.stream().map(p->observed(matches(p,document,context),p,document,context)).toList();
                boolean success=outcomes.stream().allMatch(Outcome::success);
                if(success || !VerificationRetry.awaitNext(query.retry(),attempts,deadline))return new BatchOutcome(success,success?"200":"VERIFY_MISMATCH",
                        success?"All datastore fields matched in one observation":"Datastore fields did not all match in the same observation",outcomes);
            } while (!Thread.currentThread().isInterrupted());
            return batchError(plans.size());
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return batchError(plans.size()); }
        catch (Exception | LinkageError e) { return batchError(plans.size()); }
    }
    private static BatchOutcome batchError(int count) {return new BatchOutcome(false,"VERIFY_ERROR",error().message(),java.util.stream.IntStream.range(0,count).mapToObj(i->error()).toList());}
    static Map<String,Object> queryEvidence(VerificationPlan p,ConnectionSettings c,Map<String,?> context) {
        var query=new LinkedHashMap<String,Object>();query.put("kind",p.kind());query.put("connectionId",p.connection().connectionId());query.put("database",c.database());
        if(responseComparison(p)) query.put("comparison",Map.of("kind","API_RESPONSE", "responseVariable",p.expect().value().value(),
                "expected",resolve(p.expect().value(),context),"path",p.expect().path(),"operator","EQ", "requiresUniqueRow",p.sql()!=null));
        if("SQL".equals(p.kind())) {
            query.put("dialect",c.kind());query.put("statement",VerificationRules.sql(p.sql(),c.kind()));
            var parameters=new ArrayList<Map<String,Object>>();int index=1;
            for(var filter:p.sql().where())if(!NULL_FILTERS.contains(filter.operator())) {
                Object value=resolve(filter.value(),context);var parameter=new LinkedHashMap<String,Object>();
                parameter.put("index",index++);parameter.put("column",filter.column());parameter.put("value",value);
                parameter.put("type",value==null?"null":value instanceof Number?"number":value instanceof Boolean?"boolean":"string");
                parameter.put("sensitive",ExecutionEvidence.sensitive(filter.column()));parameters.add(parameter);
            }
            query.put("parameters",parameters);
        } else {
            query.put("command",p.redis().command());query.put("key",p.redis().keyPrefix()+resolve(p.redis().key(),context));
            if(p.redis().field()!=null)query.put("field",p.redis().field());
        }
        return query;
    }
    static Object sql(VerificationPlan p, ConnectionSettings c, Map<String,?> context) throws Exception {
        try (var connection = openSqlConnection(c)) {
            try { return query(connection, p, c.kind(), context); }
            finally { connection.rollback(); }
        }
    }
    /** Shared read-only connection for execution and metadata inspection; credentials never leave the server. */
    public static java.sql.Connection openSqlConnection(ConnectionSettings c) throws Exception {
        validateConnection(c, "SQL");
        Class.forName("mysql".equals(c.kind()) ? "com.mysql.cj.jdbc.Driver" : "org.postgresql.Driver");
        var props = new Properties();
        props.setProperty("user", Objects.toString(c.username(), "")); props.setProperty("password", Objects.toString(c.password(), ""));
        if ("mysql".equals(c.kind())) {
            props.setProperty("connectTimeout", "5000"); props.setProperty("socketTimeout", "5000");
            props.setProperty("sslMode", "tls".equals(security(c)) ? "VERIFY_IDENTITY" : "DISABLED");
            props.setProperty("allowMultiQueries", "false"); props.setProperty("allowLoadLocalInfile", "false");
        } else {
            props.setProperty("connectTimeout", "5"); props.setProperty("socketTimeout", "5");
            props.setProperty("sslmode", "tls".equals(security(c)) ? "verify-full" : "disable");
        }
        String url = "jdbc:" + c.kind() + "://" + host(c) + ":" + c.port() + "/" + c.database();
        var connection = DriverManager.getConnection(url, props);
        try {
            connection.setReadOnly(true); connection.setAutoCommit(false);
            return connection;
        } catch (Exception error) { connection.close(); throw error; }
    }
    static Object query(java.sql.Connection connection, VerificationPlan p, String kind, Map<String,?> context) throws Exception {
        try (var statement = connection.prepareStatement(VerificationRules.sql(p.sql(), kind))) {
            statement.setQueryTimeout(5); statement.setMaxRows(101);
            int parameter=1;
            for(var filter:p.sql().where())if(!NULL_FILTERS.contains(filter.operator()))statement.setObject(parameter++,resolve(filter.value(),context));
            try (var result = statement.executeQuery()) {
                List<Map<String,Object>> rows = new ArrayList<>();
                int chars = 0;
                while (result.next()) {
                    require(rows.size() < 100, "验证结果超过 100 行，请缩小查询范围");
                    Map<String,Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                        Object value = jsonJdbcValue(result.getObject(i));
                        require(value == null || value instanceof Number || value instanceof Boolean || value instanceof String, "查询字段类型不受支持");
                        chars += value == null ? 0 : value.toString().length(); require(chars <= 1_000_000, "验证结果过大");
                        row.put(result.getMetaData().getColumnLabel(i), value);
                    }
                    rows.add(row);
                }
                return Map.of("rows", rows, "rowCount", rows.size());
            }
        }
    }
    static Object redis(VerificationPlan p, ConnectionSettings c, Map<String,?> context) {
        return redisRead(p,c,context).document();
    }
    static Object jsonJdbcValue(Object value) {
        if(value instanceof Timestamp t)return t.toLocalDateTime().toString();
        if(value instanceof java.sql.Date d)return d.toLocalDate().toString();
        if(value instanceof java.sql.Time t)return t.toLocalTime().toString();
        if(value instanceof java.time.temporal.TemporalAccessor)return value.toString();
        return value;
    }
    record RedisRead(Object document,Object raw) {}
    static RedisRead redisRead(VerificationPlan p, ConnectionSettings c, Map<String,?> context) {
        var config = DefaultJedisClientConfig.builder().connectionTimeoutMillis(5000).socketTimeoutMillis(5000)
                .ssl("tls".equals(security(c))).database(c.database().isBlank() ? 0 : Integer.parseInt(c.database()));
        if ("tls".equals(security(c))) {
            var ssl = new javax.net.ssl.SSLParameters(); ssl.setEndpointIdentificationAlgorithm("HTTPS"); config.sslParameters(ssl);
        }
        if (c.username() != null && !c.username().isEmpty()) config.user(c.username());
        if (c.password() != null && !c.password().isEmpty()) config.password(c.password());
        try (var client = new Jedis(new HostAndPort(c.host(), c.port()), config.build())) {
            String key = p.redis().keyPrefix() + resolve(p.redis().key(), context);
            require(!key.isEmpty() && key.length() <= 4096, "Redis key 为空或过长");
            Object raw = switch (p.redis().command()) {
                case "GET" -> client.get(key);
                case "HGET" -> client.hget(key, p.redis().field());
                case "EXISTS" -> client.exists(key);
                case "TTL" -> client.ttl(key);
                default -> throw new IllegalArgumentException("Unsupported Redis command");
            };
            Object value=raw instanceof String text?decode(text):raw;
            Map<String,Object> result = new HashMap<>(); result.put("value", value); return new RedisRead(result,raw);
        }
    }
    static Properties kafkaProperties(ConnectionSettings c) {
        var props = new Properties();
        props.setProperty(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, host(c) + ":" + c.port());
        props.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.setProperty(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "false");
        props.setProperty(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.setProperty(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
        props.setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        props.setProperty(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "5000");
        props.setProperty(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, "5000");
        props.setProperty(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "100");
        props.setProperty(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, "1048576");
        props.setProperty(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, "1048576");
        String mode = security(c);
        props.setProperty("security.protocol", mode.startsWith("sasl_") ? "SASL_SSL" : "tls".equals(mode) ? "SSL" : "PLAINTEXT");
        if (mode.startsWith("sasl_")) {
            String mechanism = switch (mode) { case "sasl_ssl_scram256" -> "SCRAM-SHA-256"; case "sasl_ssl_scram512" -> "SCRAM-SHA-512"; default -> "PLAIN"; };
            props.setProperty("sasl.mechanism", mechanism);
            String login = mechanism.equals("PLAIN") ? "org.apache.kafka.common.security.plain.PlainLoginModule" : "org.apache.kafka.common.security.scram.ScramLoginModule";
            props.setProperty("sasl.jaas.config", login + " required username=\"" + escape(c.username()) + "\" password=\"" + escape(c.password()) + "\";");
        }
        // assign(), never subscribe(): no group membership, no offset commits, no consumer-group interference.
        return props;
    }
    private static String escape(String s) { require(s != null && !s.contains("\n") && !s.contains("\r"), "SASL 凭据格式无效"); return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static KafkaConsumer<String,String> consumer(ConnectionSettings c) { return new KafkaConsumer<>(kafkaProperties(c)); }
    @SuppressWarnings("unchecked")
    private static Outcome kafka(VerificationPlan p, ConnectionSettings c, Map<String,?> context, Object marker) {
        require(marker instanceof Map<?,?> && !((Map<?,?>) marker).isEmpty(), "Kafka 验证缺少操作前的观察边界");
        try (var consumer = consumer(c)) { return observe(consumer, p, context, (Map<TopicPartition,Long>) marker); }
    }
    static Outcome observe(Consumer<String,String> consumer, VerificationPlan p, Map<String,?> context, Map<TopicPartition,Long> offsets) {
        consumer.assign(offsets.keySet()); offsets.forEach(consumer::seek);
        long deadline = System.nanoTime() + Duration.ofMillis(p.timeoutMillis()).toNanos();
        int scanned = 0;
        Object lastDocument = null;
        String key = String.valueOf(resolve(p.kafka().key(), context));
        require(!key.isBlank(), "Kafka 验证必须关联明确的消息 key");
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            var records = consumer.poll(Duration.ofMillis(Math.min(250, Math.max(1, (deadline - System.nanoTime()) / 1_000_000))));
            for (var record : records) {
                require(++scanned <= 1000, "Kafka 观察超过 1000 条消息，无法确定结果");
                if (record.offset() < offsets.getOrDefault(new TopicPartition(record.topic(), record.partition()), Long.MAX_VALUE)
                        || !key.equals(record.key())) continue;
                var document = new HashMap<String,Object>(); document.put("value", decode(record.value()));
                lastDocument = document;
                if (matches(p.expect(), document, context)) return observed(true, p, document, context);
            }
        }
        return observed(false, p, lastDocument, context);
    }
    static Outcome observed(boolean pass, VerificationPlan plan, Object document, Map<String, ?> context) {
        var expectation = plan.expect();
        Object actual = document;
        boolean present = document != null;
        var matcher = java.util.regex.Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_]*)|\\[([0-9]+)\\]").matcher(expectation.path().substring(1));
        while (present && matcher.find()) {
            if (matcher.group(1) != null) {
                present = actual instanceof Map<?, ?> map && map.containsKey(matcher.group(1));
                actual = present ? ((Map<?, ?>) actual).get(matcher.group(1)) : null;
            } else {
                int index = Integer.parseInt(matcher.group(2));
                present = actual instanceof List<?> list && index < list.size();
                actual = present ? ((List<?>) actual).get(index) : null;
            }
        }
        var observation = new Observation(expectation.path(), expectation.operator(),
                UNARY.contains(expectation.operator()) ? switch(expectation.operator()) {
                    case "IS_NULL" -> "字段存在且为 null"; case "NOT_EXISTS" -> "字段不存在"; default -> "字段存在且不为 null";
                } : resolve(expectation.value(), context), actual, present);
        String message=pass ? "Business datastore verification passed" : "Expected business state was not observed within the wait window";
        if(responseComparison(plan)) {
            message=pass ? "API response matches datastore value" : "API response does not match datastore value";
            if(plan.sql()!=null && document instanceof Map<?,?> m && m.get("rows") instanceof List<?> rows && rows.size()!=1)
                message="API consistency requires exactly one datastore row; observed " + rows.size();
        }
        return new Outcome(pass, pass ? "200" : "VERIFY_MISMATCH", message, observation);
    }
    private static Object decode(String value) {
        if (value == null) return null;
        require(value.length() <= 1_000_000, "验证结果过大");
        try { return JSON.fromJson(value, Object.class); } catch (JsonParseException e) { return value; }
    }
    private static Outcome pass() { return new Outcome(true, "200", "Business datastore verification passed"); }
    private static Outcome mismatch() { return new Outcome(false, "VERIFY_MISMATCH", "Expected business state was not observed within the wait window"); }
    private static Outcome error() { return new Outcome(false, "VERIFY_ERROR", "Verification unavailable: check connection, permissions, schema and observation limits"); }
}
