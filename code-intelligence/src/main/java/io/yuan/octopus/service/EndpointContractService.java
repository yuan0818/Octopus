package io.yuan.octopus.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.type.*;
import com.google.gson.Gson;
import io.yuan.octopus.common.SignatureNormalizer;
import io.yuan.octopus.entity.*;
import io.yuan.octopus.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Reads a selected endpoint's contract from its exact analysed snapshot; never reads workspace HEAD. */
@Service
public class EndpointContractService {
    public record Port(String location, String name, String type, boolean required, String prefix) {}
    public record Contract(long projectId, String branch, String commitId, String signature, String httpMethod, String path,
                           Map<String, Port> inputs, Map<String, Object> requestSchema, Map<String, Object> responseSchema,
                           List<String> warnings) {}
    public record SourceEvidence(String id, long projectId, String commitId, String filePath, int lineStart, int lineEnd,
                                 String kind, String text, boolean truncated) {}
    public record SourceContext(Contract contract, List<SourceEvidence> sources, List<String> warnings) {}
    private final ClassInfoRepository classes;
    private final MethodInfoRepository methods;
    private final AnalyzedProjectRepository projects;
    private final GitMethodSourceClient source;
    private final QueryService query;
    public EndpointContractService(ClassInfoRepository classes, MethodInfoRepository methods, AnalyzedProjectRepository projects,
                                   GitMethodSourceClient source, QueryService query) {
        this.classes = classes; this.methods = methods; this.projects = projects; this.source = source; this.query = query;
    }

    @Transactional(readOnly = true)
    public Contract contract(long projectId, String branch, String commitId, String signature, String httpMethod, String path) {
        return readSnapshot(projectId, branch, commitId, signature, httpMethod, path, false).contract();
    }
    @Transactional(readOnly = true)
    public SourceContext sourceContext(long projectId, String branch, String commitId, String signature, String httpMethod, String path) {
        return readSnapshot(projectId, branch, commitId, signature, httpMethod, path, true);
    }
    private SourceContext readSnapshot(long projectId, String branch, String commitId, String signature, String httpMethod, String path, boolean includeSource) {
        if (projectId <= 0 || branch == null || branch.isBlank() || commitId == null || !commitId.matches("[a-fA-F0-9]{40}") || signature == null)
            throw new IllegalArgumentException("读取契约需要项目、分支、完整提交与方法签名");
        String canonical = SignatureNormalizer.canonical(signature);
        boolean endpoint = query.getEndpoints(projectId, branch, commitId).stream().anyMatch(e ->
                canonical.equals(SignatureNormalizer.canonical(e.signature())) && Objects.equals(path, e.path())
                        && (Objects.equals(httpMethod, e.httpMethod()) || "*".equals(e.httpMethod())));
        if (!endpoint) throw new IllegalArgumentException("所选版本中不存在该 API，不能用其他版本代替");
        var project = projects.findById(projectId).orElseThrow();
        Set<Long> members = new HashSet<>();
        projects.findAll().stream().filter(p -> RepositoryScopeService.key(project).equals(RepositoryScopeService.key(p)))
                .forEach(p -> members.add(p.getId()));
        List<ClassInfo> snapshot = new ArrayList<>();
        members.forEach(id -> snapshot.addAll(classes.findByProjectIdAndBranchAndCommitId(id, branch, commitId)));
        var owner = snapshot.stream().filter(c -> c.getProjectId() == projectId && canonical.startsWith(c.getQualifiedName() + "."))
                .max(Comparator.comparingInt(c -> c.getQualifiedName().length())).orElseThrow();
        var method = methods.findByClassInfoId(owner.getId()).stream()
                .filter(m -> canonical.equals(SignatureNormalizer.canonical(m.getMethodSignature()))).findFirst().orElseThrow();
        var reader = new Reader(snapshot, commitId, includeSource);
        var contract = reader.read(owner, method, httpMethod, path, branch);
        var warnings = new ArrayList<>(contract.warnings());
        if (includeSource) warnings.add("源码范围为当前入口、有限深度内可唯一解析的调用方法及字段和 DTO；未自动覆盖网关链路、动态配置或全部下游调用");
        warnings.addAll(reader.sourceWarnings);
        return new SourceContext(contract, List.copyOf(reader.evidence.values()), warnings);
    }

    final class Reader {
        private final List<ClassInfo> snapshot;
        private final String commit;
        private final JavaParser parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        private final Map<String, TypeDeclaration<?>> declarations = new HashMap<>();
        private final Set<String> loaded = new HashSet<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private int fields;
        private final boolean includeSource;
        private final Map<String, ClassInfo> origins = new HashMap<>();
        private final Map<String, SourceEvidence> evidence = new LinkedHashMap<>();
        private final Set<String> sourceWarnings = new LinkedHashSet<>();
        private int sourceChars;
        Reader(List<ClassInfo> snapshot, String commit) { this(snapshot, commit, false); }
        Reader(List<ClassInfo> snapshot, String commit, boolean includeSource) { this.snapshot = snapshot; this.commit = commit; this.includeSource = includeSource; }

        Contract read(ClassInfo owner, MethodInfo metadata, String httpMethod, String path, String branch) {
            var declaration = declaration(owner.getQualifiedName());
            MethodDeclaration method = null;
            if (declaration != null) {
                List<String> types = new Gson().fromJson(metadata.getParameterTypes(), new com.google.gson.reflect.TypeToken<List<String>>() {}.getType());
                var candidates = declaration.getMethodsByName(metadata.getMethodName()).stream()
                        .filter(m -> m.getParameters().size() == types.size())
                        .filter(m -> { for (int i = 0; i < types.size(); i++) if (!sameType(qualified(m.getParameter(i).getType(), declaration, Map.of()), types.get(i))) return false; return true; }).toList();
                if (candidates.size() == 1) method = candidates.getFirst();
            }
            // The stored method source belongs to this exact class/commit, but cannot supply missing DTO imports.
            if (method == null && metadata.getSourceCode() != null) {
                var parsed = parser.parseBodyDeclaration(metadata.getSourceCode()).getResult();
                if (parsed.isPresent() && parsed.get().isMethodDeclaration()) method = parsed.get().asMethodDeclaration();
                warnings.add("方法声明使用该提交的分析快照；无法从 Git 恢复的 DTO 不推测字段");
            }
            Map<String, Port> inputs = new LinkedHashMap<>();
            Map<String, Object> request = new LinkedHashMap<>();
            Map<String, Object> parameters = new LinkedHashMap<>();
            Map<String, Object> response = new LinkedHashMap<>();
            if (method == null) warnings.add("无法读取该方法的参数声明");
            else {
                capture(method, declaration, "ENTRY_METHOD");
                declaredErrorResponses(owner, declaration, response);
                if (includeSource && declaration != null) captureCalls(method, declaration);
                for (var parameter : method.getParameters()) {
                    String type = qualified(parameter.getType(), declaration, Map.of());
                    AnnotationExpr binding = annotation(parameter, "RequestBody", "RequestParam", "RequestHeader", "PathVariable");
                    if (binding == null) {
                        if (!type.matches(".*(HttpServletRequest|HttpServletResponse|Principal|BindingResult|Model|ModelMap)$")) {
                            warnings.add("参数 " + parameter.getNameAsString() + " 未声明 HTTP 绑定位置，需补充确认");
                            request.put("x-octopus-unresolved", true);
                        }
                        continue;
                    }
                    String location = switch (simple(binding.getNameAsString())) { case "RequestBody" -> "body"; case "RequestHeader" -> "header"; case "PathVariable" -> "path"; default -> "query"; };
                    String name = stringValue(binding, "name", stringValue(binding, "value", parameter.getNameAsString()));
                    var schema = schema(type, declaration, new HashSet<>(), 0, true);
                    declaredValidation(parameter, schema);
                    if (name.contains("${") || name.contains("#{")) {
                        // The declared expression is a fact; its evaluated header/parameter name is not.
                        @SuppressWarnings("unchecked") var unresolved = (List<Object>) request.computeIfAbsent("x-octopus-unresolved-parameters", key -> new ArrayList<>());
                        unresolved.add(Map.of("location",location,"nameExpression",name,"schema",schema,"required",
                                "path".equals(location) || !"false".equals(value(binding, "required")) && value(binding, "defaultValue") == null,
                                "x-octopus-unresolved",true));
                        warnings.add("参数 " + parameter.getNameAsString() + " 的 " + location + " 名称依赖配置表达式：" + name);
                        continue;
                    }
                    String defaultValue = stringValue(binding, "defaultValue", null);
                    if (defaultValue != null) {
                        if (defaultValue.contains("${") || defaultValue.contains("#{")) {
                            schema.put("x-octopus-default-expression", defaultValue);
                            warnings.add("参数 " + name + " 的默认值依赖运行环境表达式");
                        } else {
                            try {
                                Object literal = switch (Objects.toString(schema.get("type"), "")) {
                                    case "integer", "number" -> new java.math.BigDecimal(defaultValue);
                                    case "boolean" -> {
                                        if (!Set.of("true", "false").contains(defaultValue)) throw new IllegalArgumentException();
                                        yield Boolean.valueOf(defaultValue);
                                    }
                                    default -> defaultValue;
                                };
                                schema.put("default", literal);
                            } catch (IllegalArgumentException invalid) { schema.put("x-octopus-unresolved", true); warnings.add("参数 " + name + " 的声明默认值无法按类型解析"); }
                        }
                    }
                    boolean required = "path".equals(location) || !"false".equals(value(binding, "required")) && value(binding, "defaultValue") == null;
                    if (location.equals("body")) {
                        request.putAll(schema);
                        request.put("x-octopus-request-body-required", required);
                        // Field ports allow independent context bindings without inventing JSON templates.
                        if (schema.get("properties") instanceof Map<?, ?> properties && !properties.isEmpty()) {
                            for (var property : properties.entrySet()) {
                                String propertyName = String.valueOf(property.getKey());
                                if (property.getValue() instanceof Map<?, ?> p && p.get("type") instanceof String t) {
                                    var port = new Port("body", propertyName, t, required && required(schema, propertyName), null);
                                    String key = portKey("body", propertyName); inputs.put(key, port); parameters.put(key, property.getValue());
                                }
                            }
                        } else if (schema.get("type") instanceof String t) {
                            inputs.put("body", new Port("body", "$", t, required, null)); parameters.put("body", schema);
                        }
                    } else if (schema.get("type") instanceof String t && !Set.of("object", "array").contains(t)) {
                        String key = portKey(location, name); inputs.put(key, new Port(location, name, t, required, null)); parameters.put(key, schema);
                    } else { request.put("x-octopus-unresolved", true); warnings.add("参数 " + name + " 需要额外的结构化参数序列化规则"); }
                }
                String responseType = qualified(method.getType(), declaration, Map.of());
                if (!responseType.contains("<") && declaration != null) responseType = delegatedResponse(method, declaration, responseType);
                boolean responseEntity = responseType.matches("(?:org\\.springframework\\.http\\.)?ResponseEntity(?:<.*>)?");
                if (responseEntity && responseType.contains("<")) responseType = responseType.substring(responseType.indexOf('<') + 1, responseType.length() - 1);
                Map<String, Object> body = schema(responseType, declaration, new HashSet<>(), 0, false);
                var status = annotation(method, "ResponseStatus");
                if (status == null && declaration != null) status = annotation(declaration, "ResponseStatus");
                if (responseEntity) {
                    var target = method;
                    var returns = method.findAll(ReturnStmt.class).stream().filter(r -> r.findAncestor(MethodDeclaration.class).orElse(null) == target
                            && r.findAncestor(com.github.javaparser.ast.expr.LambdaExpr.class).isEmpty()).toList();
                    var codes = new LinkedHashSet<String>();
                    for (var returned : returns) codes.addAll(responseEntityCodes(returned.getExpression().orElse(null)));
                    if (codes.isEmpty()) codes.add("default");
                    for (String code : codes) {
                        var declared = new LinkedHashMap<String,Object>(code.equals("204") || code.equals("304") ? Map.of("type", "null") : body);
                        declared.put("x-octopus-response-origin", "RESPONSE_ENTITY_LITERAL");
                        if (code.equals("default")) {
                            declared.put("x-octopus-unresolved", true); declared.put("x-octopus-response-origin", "DYNAMIC_RESPONSE_STATUS");
                            warnings.add("ResponseEntity 存在无法静态解析的状态码，需沿返回逻辑继续取证");
                        }
                        response.put(code, declared);
                    }
                } else {
                    String code = status == null ? "200" : statusCode(value(status, "code") != null ? value(status, "code") : value(status, "value"));
                    if (code == null) { code = "default"; body.put("x-octopus-unresolved", true); warnings.add("响应状态码无法静态解析"); }
                    body.put("x-octopus-response-origin", status == null ? "SPRING_MVC_DEFAULT" : "RESPONSE_STATUS_ANNOTATION");
                    response.put(code, body);
                }
                if (annotation(method, "Decrypt", "Encrypt") != null || declaration != null && annotation(declaration, "Decrypt", "Encrypt") != null)
                    warnings.add("该接口声明了加解密处理；字段结构不等于线上的明密文格式，需要项目背景提供加解密与鉴权规则");
            }
            request.putIfAbsent("type", "object");
            request.put("x-octopus-parameters", parameters);
            if (!warnings.isEmpty()) request.put("x-octopus-contract-warnings", List.copyOf(warnings));
            return new Contract(owner.getProjectId(), branch, commit, metadata.getMethodSignature(), httpMethod, path,
                    inputs, request, response, List.copyOf(warnings));
        }

        private TypeDeclaration<?> declaration(String name) {
            name = name.replace('$', '.');
            if (declarations.containsKey(name)) return declarations.get(name);
            final String target = name;
            var candidates = snapshot.stream().filter(c -> target.equals(c.getQualifiedName().replace('$', '.'))).toList();
            // Root and module analyses can both index the same file in this repository snapshot.
            // Only identical source coordinates may be coalesced; distinct definitions stay ambiguous.
            if (candidates.isEmpty() || candidates.stream().map(ClassInfo::getSourceFilePath).distinct().count() != 1) return null;
            var info = candidates.getFirst();
            String file = info.getProjectId() + ":" + info.getSourceFilePath();
            if (!loaded.add(file) || loaded.size() > 40) return null;
            var texts = source.fetchBatch(info.getProjectId(), commit, List.of(new GitMethodSourceClient.SourceItem(info.getSourceFilePath(), 1, 10000)));
            if (texts.isEmpty() || texts.getFirst() == null || texts.getFirst().length() > 350000) return null;
            parser.parse(texts.getFirst()).getResult().ifPresent(cu -> cu.findAll(TypeDeclaration.class).stream().map(t -> (TypeDeclaration<?>) t).forEach(t ->
                    t.getFullyQualifiedName().ifPresent(q -> { declarations.put(q.replace('$', '.'), t); origins.put(q.replace('$', '.'), info); })));
            return declarations.get(target);
        }
        private boolean known(String name) { return declarations.containsKey(name) || snapshot.stream().anyMatch(c -> name.equals(c.getQualifiedName().replace('$', '.'))); }
        private String resolve(String name, TypeDeclaration<?> owner) {
            if (known(name) || name.startsWith("java.")) return name;
            if (owner != null && owner.findCompilationUnit().isPresent()) {
                var cu = owner.findCompilationUnit().get();
                // Includes nested DTOs and imported nested type declarations.
                var local = cu.findAll(TypeDeclaration.class).stream().map(t -> (TypeDeclaration<?>) t).filter(t -> t.getNameAsString().equals(name) || t.getFullyQualifiedName().orElse("").endsWith("." + name)).toList();
                if (local.size() == 1) return local.getFirst().getFullyQualifiedName().orElse(name);
                var imported = cu.getImports().stream().map(i -> i.isAsterisk() ? i.getNameAsString() + "." + name : i.getNameAsString())
                        .filter(q -> (q.endsWith("." + name) || q.equals(name)) && known(q)).distinct().toList();
                if (imported.size() == 1) return imported.getFirst();
                String nearby = cu.getPackageDeclaration().map(p -> p.getNameAsString() + "." + name).orElse(name);
                if (known(nearby)) return nearby;
                // Preserve explicit external names even when their source was not analysed.
                var external = cu.getImports().stream().filter(i -> !i.isAsterisk() && i.getNameAsString().endsWith("." + name)).toList();
                if (external.size() == 1) return external.getFirst().getNameAsString();
            }
            return name;
        }
        private String qualified(Type type, TypeDeclaration<?> owner, Map<String, String> variables) {
            if (type.isArrayType()) return qualified(type.asArrayType().getComponentType(), owner, variables) + "[]";
            if (!type.isClassOrInterfaceType()) return type.asString();
            var object = type.asClassOrInterfaceType(); String name = object.getNameWithScope();
            if (variables.containsKey(name)) return variables.get(name);
            return resolve(name, owner) + object.getTypeArguments().map(args -> "<" + String.join(",", args.stream().map(t -> qualified(t, owner, variables)).toList()) + ">").orElse("");
        }
        private Map<String, Object> schema(String type, TypeDeclaration<?> owner, Set<String> stack, int depth, boolean input) {
            String primitive = switch (type) {
                case "String", "java.lang.String", "char", "Character", "java.lang.Character", "java.util.UUID", "UUID", "java.time.Instant", "java.time.LocalDate", "java.time.LocalDateTime", "java.time.OffsetDateTime", "java.util.Date" -> "string";
                case "boolean", "Boolean", "java.lang.Boolean" -> "boolean";
                case "byte", "short", "int", "long", "Byte", "Short", "Integer", "Long", "java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.Long", "java.math.BigInteger" -> "integer";
                case "float", "double", "Float", "Double", "java.lang.Float", "java.lang.Double", "java.math.BigDecimal" -> "number";
                default -> null;
            };
            if (primitive != null) {
                var result = new LinkedHashMap<String,Object>(); result.put("type",primitive); result.put("x-java-type",type);
                String format = switch (type) {
                    case "int", "Integer", "java.lang.Integer", "short", "Short", "java.lang.Short", "byte", "Byte", "java.lang.Byte" -> "int32";
                    case "long", "Long", "java.lang.Long" -> "int64";
                    case "float", "Float", "java.lang.Float" -> "float";
                    case "double", "Double", "java.lang.Double" -> "double";
                    case "UUID", "java.util.UUID" -> "uuid";
                    case "java.time.LocalDate" -> "date";
                    case "java.time.Instant", "java.time.OffsetDateTime" -> "date-time";
                    default -> null;
                };
                if (format != null) result.put("format",format);
                return result;
            }
            // Object is an explicitly unconstrained declaration, not a missing DTO definition.
            if (Set.of("Object", "java.lang.Object").contains(type)) return new LinkedHashMap<>(Map.of("x-java-type",type));
            if (Set.of("void", "Void", "java.lang.Void").contains(type)) return new LinkedHashMap<>(Map.of("type", "null"));
            if (depth > 7 || fields > 500 || !stack.add(type)) return unknown(type, "递归或规模限制");
            try {
                Type parsed = parser.parseType(type).getResult().orElse(null);
                if (parsed == null) return unknown(type, "未解析类型");
                if (parsed.isArrayType()) return new LinkedHashMap<>(Map.of("type", "array", "items", schema(parsed.asArrayType().getComponentType().asString(), owner, stack, depth + 1, input)));
                if (!parsed.isClassOrInterfaceType()) return unknown(type, "未绑定泛型");
                var object = parsed.asClassOrInterfaceType(); String raw = object.getNameWithScope();
                var args = object.getTypeArguments().map(a -> a.stream().map(Type::asString).toList()).orElse(List.of());
                if (Set.of("List", "Set", "Collection", "Iterable", "java.util.List", "java.util.Set", "java.util.Collection").contains(raw))
                    return new LinkedHashMap<>(Map.of("type", "array", "items", args.isEmpty() ? unknown(type, "缺少元素类型") : schema(args.getFirst(), owner, stack, depth + 1, input)));
                if (Set.of("Map", "java.util.Map").contains(raw)) return new LinkedHashMap<>(Map.of("type", "object", "additionalProperties", args.size() < 2 ? unknown(type, "缺少值类型") : schema(args.get(1), owner, stack, depth + 1, input)));
                if (Set.of("Optional", "java.util.Optional").contains(raw) && args.size() == 1) return schema(args.getFirst(), owner, stack, depth + 1, input);
                var decl = declaration(raw);
                if (decl == null) return unknown(type, "该分支提交没有可读取的类型声明");
                capture(decl, decl, "DTO");
                if (decl.isEnumDeclaration()) return new LinkedHashMap<>(Map.of("type", "string", "enum", decl.asEnumDeclaration().getEntries().stream().map(e -> e.getNameAsString()).toList()));
                Map<String, String> variables = new HashMap<>();
                var typeParams = decl instanceof ClassOrInterfaceDeclaration c ? c.getTypeParameters() : decl instanceof RecordDeclaration r ? r.getTypeParameters() : new com.github.javaparser.ast.NodeList<TypeParameter>();
                for (int i = 0; i < Math.min(typeParams.size(), args.size()); i++) variables.put(typeParams.get(i).getNameAsString(), args.get(i));
                Map<String, Object> properties = new LinkedHashMap<>(); List<String> required = new ArrayList<>();
                if (decl instanceof ClassOrInterfaceDeclaration c) for (var parent : c.getExtendedTypes()) {
                    var inherited = schema(qualified(parent, decl, variables), decl, stack, depth + 1, input);
                    if (inherited.get("properties") instanceof Map<?, ?> p) p.forEach((k, v) -> properties.put(String.valueOf(k), v));
                    if (inherited.get("required") instanceof List<?> r) r.forEach(k -> required.add(String.valueOf(k)));
                }
                for (var field : decl.getFields()) {
                    if (field.isStatic() || field.isTransient() || ignored(field, input)) continue;
                    for (var variable : field.getVariables()) {
                        fields++; String name = jsonName(field, variable.getNameAsString());
                        var property = schema(qualified(variable.getType(), decl, variables), decl, stack, depth + 1, input);
                        responseNullability(property, variable.getType(), field, input, false);
                        declaredValidation(field, property);
                        description(field, property); properties.put(name, property);
                        if (requiredByDeclaration(field)) required.add(name);
                    }
                }
                if (decl instanceof RecordDeclaration record) for (var p : record.getParameters()) {
                    if (ignored(p, input)) continue; fields++;
                    var property = schema(qualified(p.getType(), decl, variables), decl, stack, depth + 1, input);
                    responseNullability(property, p.getType(), p, input, rejectsNull(record,p.getNameAsString()));
                    declaredValidation(p, property);
                    if ("string".equals(property.get("type")) && rejects(record,p.getNameAsString(),e -> trueForEmptyString(e,p.getNameAsString(),false))) {
                        bound(property,"minLength",java.math.BigDecimal.ONE,true);
                        property.put("x-octopus-constraint-origin","RECORD_CONSTRUCTOR_GUARD");
                        if (rejects(record,p.getNameAsString(),e -> trueForEmptyString(e,p.getNameAsString(),true))) property.put("x-octopus-non-blank",true);
                    }
                    properties.put(jsonName(p, p.getNameAsString()), property);
                    if(input && (requiredByDeclaration(p) || rejectsNull(record,p.getNameAsString())))
                        required.add(jsonName(p,p.getNameAsString()));
                }
                Map<String, Object> result = new LinkedHashMap<>(); result.put("type", "object"); result.put("properties", properties);
                if (!required.isEmpty()) result.put("required", required.stream().distinct().toList());
                result.put("x-java-type", type); return result;
            } finally { stack.remove(type); }
        }
        private Map<String, Object> unknown(String type, String reason) {
            warnings.add(type + "：" + reason); return new LinkedHashMap<>(Map.of("x-java-type", type, "x-octopus-unresolved", true));
        }
        /** Only direct return calls with one unambiguous declared overload may refine a raw wrapper. */
        private String delegatedResponse(MethodDeclaration method, TypeDeclaration<?> owner, String fallback) {
            var returns = method.findAll(ReturnStmt.class).stream()
                    .filter(r -> r.findAncestor(MethodDeclaration.class).orElse(null) == method && r.findAncestor(LambdaExpr.class).isEmpty()).toList();
            boolean rawWrapperBranch = false;
            Set<String> result = new LinkedHashSet<>();
            for (var ret : returns) {
                if (ret.getExpression().isPresent() && ret.getExpression().get().isObjectCreationExpr()
                        && qualified(ret.getExpression().get().asObjectCreationExpr().getType(), owner, Map.of()).equals(fallback)) {
                    rawWrapperBranch = true; continue;
                }
                if (ret.getExpression().isEmpty() || !ret.getExpression().get().isMethodCallExpr()) return fallback;
                var call = ret.getExpression().get().asMethodCallExpr();
                if (call.getScope().isEmpty() || !call.getScope().get().isNameExpr()) return fallback;
                String fieldName = call.getScope().get().asNameExpr().getNameAsString();
                var field = owner.getFields().stream().flatMap(f -> f.getVariables().stream()).filter(v -> v.getNameAsString().equals(fieldName)).findFirst();
                if (field.isEmpty()) return fallback;
                var target = declaration(qualified(field.get().getType(), owner, Map.of())); if (target == null) return fallback;
                var matches = target.getMethodsByName(call.getNameAsString()).stream().filter(m -> m.getParameters().size() == call.getArguments().size()).filter(m -> {
                    for (int i = 0; i < call.getArguments().size(); i++) {
                        var arg = call.getArgument(i); if (!arg.isNameExpr()) continue;
                        var parameter = method.getParameters().stream().filter(p -> p.getNameAsString().equals(arg.asNameExpr().getNameAsString())).findFirst();
                        if (parameter.isPresent() && !sameType(qualified(parameter.get().getType(), owner, Map.of()), qualified(m.getParameter(i).getType(), target, Map.of()))) return false;
                    } return true;
                }).toList();
                if (matches.size() != 1) return fallback;
                capture(matches.getFirst(), target, "DIRECT_RETURN_METHOD");
                String type = qualified(matches.getFirst().getType(), target, Map.of());
                if (!type.startsWith(fallback + "<")) return fallback;
                result.add(type);
            }
            if (result.size() == 1 && rawWrapperBranch)
                warnings.add("响应包含未指定泛型的包装返回分支；已展开服务方法声明的响应字段，其他分支可能不包含这些字段");
            return result.size() == 1 ? result.iterator().next() : fallback;
        }
        /** Preserve each handler's declared body and applicability, without asserting endpoint reachability. */
        private void declaredErrorResponses(ClassInfo endpoint, TypeDeclaration<?> owner, Map<String, Object> response) {
            if (owner != null && owner.getMethods().stream().anyMatch(m -> annotation(m, "ExceptionHandler") != null)) return;
            for (var candidate : snapshot.stream().filter(c -> Objects.equals(c.getProjectId(), endpoint.getProjectId())
                    && c.getQualifiedName().matches(".*(?:Advice|ExceptionHandler)$")).limit(32).toList()) {
                var type = declaration(candidate.getQualifiedName()); if (type == null) continue;
                var advice = annotation(type, "RestControllerAdvice");
                if (advice == null || advice.isSingleMemberAnnotationExpr() || advice.isNormalAnnotationExpr() && !advice.asNormalAnnotationExpr().getPairs().isEmpty()) continue;
                if (type.getAnnotations().stream().anyMatch(a -> simple(a.getNameAsString()).startsWith("Conditional") || simple(a.getNameAsString()).equals("Profile"))) continue;
                for (var handler : type.getMethods()) {
                    if (annotation(handler, "ExceptionHandler") == null) continue;
                    var status = annotation(handler, "ResponseStatus"); if (status == null) continue;
                    String code = statusCode(value(status, "code") != null ? value(status, "code") : value(status, "value"));
                    if (code == null || Integer.parseInt(code) < 400) continue;
                    var body = schema(qualified(handler.getType(),type,Map.of()),type,new HashSet<>(),0,false);
                    String exception = annotation(handler,"ExceptionHandler").toString();
                    var prior = response.get(code);
                    if (prior instanceof Map<?,?> existing) {
                        var previousBody = new LinkedHashMap<>(existing);
                        previousBody.keySet().removeIf(k -> String.valueOf(k).startsWith("x-octopus-response-"));
                        if (!previousBody.equals(body)) {
                            body = new LinkedHashMap<>(Map.of("x-octopus-unresolved",true,
                                    "x-octopus-response-variants",List.of(previousBody,body)));
                        }
                    }
                    var exceptions = new ArrayList<String>();
                    if (prior instanceof Map<?,?> existing && existing.get("x-octopus-response-exceptions") instanceof List<?> declared)
                        declared.forEach(e -> exceptions.add(String.valueOf(e)));
                    exceptions.add(exception);
                    body.put("x-octopus-response-origin","DECLARED_GLOBAL_EXCEPTION_HANDLER");
                    body.put("x-octopus-response-exceptions",exceptions.stream().distinct().toList());
                    body.put("x-octopus-response-condition","仅当列出的异常由此处理器接管时使用该结构；不代表该接口必然触发，也不代表绑定错误等所有同状态响应均有相同结构");
                    response.put(code,body);
                    capture(handler, type, "EXCEPTION_HANDLER");
                }
            }
        }
        /** Evidence traversal is independent of response type inference, including wrapped returns and async lambdas. */
        private void captureCalls(MethodDeclaration entry, TypeDeclaration<?> owner) {
            record Pending(MethodDeclaration method, TypeDeclaration<?> owner, int depth) {}
            record ReferencedField(com.github.javaparser.ast.body.FieldDeclaration field, TypeDeclaration<?> owner) {}
            var queue = new ArrayDeque<Pending>(); queue.add(new Pending(entry, owner, 0));
            var visited = Collections.newSetFromMap(new IdentityHashMap<MethodDeclaration, Boolean>());
            var referencedFields = new LinkedHashMap<String, ReferencedField>();
            while (!queue.isEmpty() && visited.size() < 12 && sourceChars < 48000 && evidence.size() < 20) {
                var current = queue.removeFirst(); if (!visited.add(current.method())) continue;
                if (current.depth() > 0) capture(current.method(), current.owner(), "METHOD_CODE");
                var names = new HashSet<String>();
                current.method().findAll(com.github.javaparser.ast.expr.NameExpr.class).forEach(n -> names.add(n.getNameAsString()));
                current.method().findAll(com.github.javaparser.ast.expr.FieldAccessExpr.class).forEach(n -> names.add(n.getNameAsString()));
                current.owner().getFields().stream().filter(f -> f.getVariables().stream().anyMatch(v -> names.contains(v.getNameAsString())))
                        .forEach(f -> referencedFields.putIfAbsent(current.owner().getFullyQualifiedName().orElse("") + ":" + f.getRange(), new ReferencedField(f, current.owner())));
                if (current.depth() >= 3) continue;
                for (var call : current.method().findAll(com.github.javaparser.ast.expr.MethodCallExpr.class)) {
                    if (call.findAncestor(MethodDeclaration.class).orElse(null) != current.method()) continue;
                    TypeDeclaration<?> target = current.owner();
                    if (call.getScope().isPresent() && !call.getScope().get().isThisExpr()) {
                        var scope = call.getScope().get(); if (!scope.isNameExpr()) continue;
                        String fieldName = scope.asNameExpr().getNameAsString();
                        var field = current.owner().getFields().stream().flatMap(f -> f.getVariables().stream()).filter(v -> v.getNameAsString().equals(fieldName)).findFirst();
                        if (field.isEmpty()) continue;
                        target = declaration(qualified(field.get().getType(), current.owner(), Map.of()));
                        if (target == null) continue;
                    }
                    var resolvedOwner = target;
                    var matches = target.getMethodsByName(call.getNameAsString()).stream().filter(m -> m.getParameters().size() == call.getArguments().size())
                            .filter(m -> {
                                for (int i = 0; i < call.getArguments().size(); i++) {
                                    var arg = call.getArgument(i); if (!arg.isNameExpr()) continue;
                                    var parameter = current.method().getParameters().stream().filter(p -> p.getNameAsString().equals(arg.asNameExpr().getNameAsString())).findFirst();
                                    if (parameter.isPresent() && !sameType(qualified(parameter.get().getType(), current.owner(), Map.of()), qualified(m.getParameter(i).getType(), resolvedOwner, Map.of()))) return false;
                                }
                                return true;
                            }).toList();
                    if (matches.size() == 1) queue.addLast(new Pending(matches.getFirst(), target, current.depth() + 1));
                    else if (matches.size() > 1) sourceWarnings.add("调用方法存在无法唯一解析的重载，未作为实现证据：" + target.getNameAsString() + "." + call.getNameAsString());
                }
            }
            if (!queue.isEmpty()) sourceWarnings.add("调用源码达到深度或大小预算，未提供的方法不能视为已分析");
            // Dependency field declarations must not exhaust the evidence slots before the method bodies.
            referencedFields.values().stream().sorted(Comparator.comparingInt(f -> f.field().getVariables().stream().anyMatch(v -> v.getInitializer().isPresent())
                            || !f.field().getAnnotations().isEmpty() ? 0 : 1)).limit(6)
                    .forEach(f -> capture(f.field(), f.owner(), "FIELD_CODE"));
        }
        private void capture(Node node, TypeDeclaration<?> owner, String kind) {
            if (!includeSource || owner == null || node.getRange().isEmpty()) return;
            var origin = origins.get(owner.getFullyQualifiedName().orElse("").replace('$', '.'));
            if (origin == null) return;
            int start = node.getRange().get().begin.line, end = node.getRange().get().end.line;
            String id = sourceHash(origin.getSourceFilePath() + ":" + start + ":" + end + ":" + commit).substring(0, 24);
            if (evidence.containsKey(id)) return;
            if (evidence.size() >= 20 || sourceChars >= 48000) { sourceWarnings.add("源码片段达到大小限制，仅提供部分源码"); return; }
            Node excerpt = node.clone();
            if (kind.equals("DTO") && excerpt instanceof TypeDeclaration<?> dto) dto.getMethods().forEach(m -> m.removeBody());
            String text = ModelSourceSanitizer.sanitize(excerpt);
            int limit = Math.min(kind.equals("METHOD_CODE") ? 14000 : 10000, 48000 - sourceChars);
            boolean truncated = text.length() > limit;
            if (truncated) { text = text.substring(0, limit); sourceWarnings.add("部分源码片段已截断"); }
            sourceChars += text.length();
            evidence.put(id, new SourceEvidence(id, origin.getProjectId(), commit, origin.getSourceFilePath(), start, end, kind, text, truncated));
        }
    }
    private static String sourceHash(String value) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static boolean sameType(String a, String b) { return a.replace(" ", "").equals(b.replace(" ", "")) || !a.contains(".") && simple(a).equals(simple(b)) || !b.contains(".") && simple(a).equals(simple(b)); }
    private static String simple(String name) { return name.substring(name.lastIndexOf('.') + 1); }
    private static AnnotationExpr annotation(NodeWithAnnotations<?> node, String... names) { return node.getAnnotations().stream().filter(a -> Arrays.asList(names).contains(simple(a.getNameAsString()))).findFirst().orElse(null); }
    private static String value(AnnotationExpr a, String key) {
        var expression=annotationValue(a,key); return expression==null?null:expression.toString();
    }
    private static Expression annotationValue(AnnotationExpr a, String key) {
        if (a == null) return null;
        if (a.isSingleMemberAnnotationExpr() && key.equals("value")) return a.asSingleMemberAnnotationExpr().getMemberValue();
        if (a.isNormalAnnotationExpr()) return a.asNormalAnnotationExpr().getPairs().stream().filter(p -> p.getNameAsString().equals(key)).map(MemberValuePair::getValue).findFirst().orElse(null);
        return null;
    }
    private static String stringValue(AnnotationExpr a, String key, String fallback) {
        var expression=annotationValue(a,key);
        return expression!=null && expression.isStringLiteralExpr()?expression.asStringLiteralExpr().asString():fallback;
    }
    private static String jsonName(NodeWithAnnotations<?> node, String fallback) {
        var jackson = annotation(node, "JsonProperty"); if (jackson != null) return stringValue(jackson, "value", fallback);
        return stringValue(annotation(node, "JSONField"), "name", fallback);
    }
    private static boolean ignored(NodeWithAnnotations<?> node, boolean input) {
        var ignore = annotation(node, "JsonIgnore"); if (ignore != null && !"false".equals(value(ignore, "value"))) return true;
        var property = annotation(node, "JsonProperty"); String access = value(property, "access");
        if (access != null && access.endsWith(input ? "READ_ONLY" : "WRITE_ONLY")) return true;
        return "false".equals(value(annotation(node, "JSONField"), input ? "deserialize" : "serialize"));
    }
    private static void description(NodeWithAnnotations<?> node, Map<String, Object> schema) {
        String description = stringValue(annotation(node, "Schema"), "description", null);
        if (description != null) schema.put("description", description);
    }
    private static boolean required(Map<String, Object> schema, String key) { return schema.get("required") instanceof List<?> list && list.contains(key); }

    /** Java reference fields can serialize as null unless the source establishes a non-null contract.
     * Presence (required) is independent of nullability; request validation keeps its existing rules. */
    private static void responseNullability(Map<String,Object> schema, Type type, NodeWithAnnotations<?> node,
                                            boolean input, boolean rejectsNull) {
        if (input || type.isPrimitiveType() || rejectsNull
                || annotation(node,"NotNull","NotBlank","NotEmpty","NonNull","Nonnull") != null
                || "false".equals(value(annotation(node,"Schema"),"nullable"))) return;
        schema.put("nullable",true);
        // Enum membership still applies to nullable values in the supported JSON Schema subset.
        if (schema.get("enum") instanceof List<?> choices && choices.stream().noneMatch(Objects::isNull)) {
            var nullableChoices = new ArrayList<Object>(choices); nullableChoices.add(null); schema.put("enum",nullableChoices);
        }
    }
    /** Only unconditional top-level null-rejecting guards, before any normalization of this component. */
    private static boolean rejectsNull(RecordDeclaration record,String name) {
        return rejects(record,name,e -> trueWhenNull(e,name));
    }
    private static boolean rejects(RecordDeclaration record,String name,java.util.function.Predicate<Expression> rejectsValue) {
        for(var member:record.getMembers())if(member instanceof CompactConstructorDeclaration constructor) {
            for(var statement:constructor.getBody().getStatements()) {
                if(statement.findAll(AssignExpr.class).stream().anyMatch(a->a.getTarget().isNameExpr() && a.getTarget().asNameExpr().getNameAsString().equals(name)))break;
                if(!statement.isIfStmt())continue;
                var guard=statement.asIfStmt();var then=guard.getThenStmt();
                boolean throwsDirectly=then.isThrowStmt() || then.isBlockStmt() && then.asBlockStmt().getStatements().size()==1 && then.asBlockStmt().getStatement(0).isThrowStmt();
                if(throwsDirectly && rejectsValue.test(guard.getCondition()))return true;
            }
        }
        return false;
    }
    private static boolean trueForEmptyString(Expression expression,String name,boolean whitespace) {
        if(expression.isEnclosedExpr())return trueForEmptyString(expression.asEnclosedExpr().getInner(),name,whitespace);
        if(expression instanceof MethodCallExpr call) return call.getArguments().isEmpty()
                && call.getScope().filter(s -> s.isNameExpr() && s.asNameExpr().getNameAsString().equals(name)).isPresent()
                && (call.getNameAsString().equals("isBlank") || !whitespace && call.getNameAsString().equals("isEmpty"));
        if(expression instanceof BinaryExpr binary) return switch(binary.getOperator()) {
            case OR -> trueForEmptyString(binary.getLeft(),name,whitespace) || trueForEmptyString(binary.getRight(),name,whitespace);
            case AND -> trueForEmptyString(binary.getLeft(),name,whitespace) && trueForEmptyString(binary.getRight(),name,whitespace);
            default -> false;
        };
        return false;
    }
    private static boolean trueWhenNull(Expression expression,String name) {
        if(expression.isEnclosedExpr())return trueWhenNull(expression.asEnclosedExpr().getInner(),name);
        if(!expression.isBinaryExpr())return false;
        var binary=expression.asBinaryExpr();var left=binary.getLeft();var right=binary.getRight();
        return switch(binary.getOperator()) {
            case EQUALS -> left.isNameExpr() && left.asNameExpr().getNameAsString().equals(name) && right.isNullLiteralExpr()
                    || right.isNameExpr() && right.asNameExpr().getNameAsString().equals(name) && left.isNullLiteralExpr();
            case OR -> trueWhenNull(left,name) || trueWhenNull(right,name);
            case AND -> trueWhenNull(left,name) && trueWhenNull(right,name);
            default -> false;
        };
    }
    private static String portKey(String location, String name) { return location + "." + name.replaceAll("[^A-Za-z0-9_.-]", "_"); }
    private static void declaredValidation(NodeWithAnnotations<?> node, Map<String,Object> schema) {
        var constraints = node.getAnnotations().stream().filter(a -> Set.of("NotNull", "NotBlank", "NotEmpty", "Null", "Min", "Max",
                "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero", "Size", "Length", "Pattern", "Email", "Digits")
                .contains(simple(a.getNameAsString()))).toList();
        if (!constraints.isEmpty()) schema.put("x-octopus-validation-annotations", constraints.stream().map(Object::toString).toList());
        String type = Objects.toString(schema.get("type"), "");
        String minSize = switch(type) { case "string" -> "minLength"; case "array" -> "minItems"; case "object" -> "minProperties"; default -> null; };
        String maxSize = switch(type) { case "string" -> "maxLength"; case "array" -> "maxItems"; case "object" -> "maxProperties"; default -> null; };
        for (var a : constraints) {
            // Grouped validation is conditional, so retain the declaration without asserting universal bounds.
            if (conditionalValidation(a)) continue;
            switch(simple(a.getNameAsString())) {
                case "Size", "Length" -> { bound(schema,minSize,literalNumber(a,"min"),true); bound(schema,maxSize,literalNumber(a,"max"),false); }
                case "NotEmpty" -> bound(schema,minSize,java.math.BigDecimal.ONE,true);
                case "NotBlank" -> { bound(schema,minSize,java.math.BigDecimal.ONE,true); schema.put("x-octopus-non-blank",true); }
                case "Min" -> bound(schema,"minimum",literalNumber(a,"value"),true);
                case "Max" -> bound(schema,"maximum",literalNumber(a,"value"),false);
                case "DecimalMin" -> bound(schema,"false".equals(value(a,"inclusive")) ? "exclusiveMinimum" : "minimum",literalNumber(a,"value"),true);
                case "DecimalMax" -> bound(schema,"false".equals(value(a,"inclusive")) ? "exclusiveMaximum" : "maximum",literalNumber(a,"value"),false);
                case "Positive" -> bound(schema,"exclusiveMinimum",java.math.BigDecimal.ZERO,true);
                case "PositiveOrZero" -> bound(schema,"minimum",java.math.BigDecimal.ZERO,true);
                case "Negative" -> bound(schema,"exclusiveMaximum",java.math.BigDecimal.ZERO,false);
                case "NegativeOrZero" -> bound(schema,"maximum",java.math.BigDecimal.ZERO,false);
                case "Pattern" -> {
                    String pattern=stringValue(a,"regexp",null);
                    if (pattern != null && value(a,"flags") == null) schema.put("pattern",pattern);
                }
                case "Email" -> schema.put("format","email");
                default -> { }
            }
        }
        var documented = annotation(node,"Schema");
        if (documented != null) {
            description(node,schema);
            for (String key : List.of("format","pattern")) {
                String text=stringValue(documented,key,null); if (text!=null && !text.isEmpty()) schema.putIfAbsent(key,text);
            }
            for (String key : List.of("minLength","minimum","minItems","minProperties")) bound(schema,key,literalNumber(documented,key),true);
            for (String key : List.of("maxLength","maximum","maxItems","maxProperties")) bound(schema,key,literalNumber(documented,key),false);
            var values=annotationValue(documented,"allowableValues");
            if (values!=null && "string".equals(type)) {
                var expressions=values.isArrayInitializerExpr()?values.asArrayInitializerExpr().getValues():List.of(values);
                if (!expressions.isEmpty() && expressions.stream().allMatch(Expression::isStringLiteralExpr))
                    schema.putIfAbsent("enum",expressions.stream().map(e->e.asStringLiteralExpr().asString()).toList());
            }
        }
    }
    private static boolean conditionalValidation(AnnotationExpr annotation) {
        String groups=value(annotation,"groups"); return groups!=null && !groups.replaceAll("\\s+", "").equals("{}");
    }
    private static boolean requiredByDeclaration(NodeWithAnnotations<?> node) {
        var documentation=annotation(node,"Schema");
        return "true".equals(value(documentation,"required")) || "REQUIRED".equals(simple(Objects.toString(value(documentation,"requiredMode"),"")))
                || node.getAnnotations().stream().anyMatch(a -> Set.of("NotNull","NotBlank","NotEmpty").contains(simple(a.getNameAsString())) && !conditionalValidation(a));
    }
    private static java.math.BigDecimal literalNumber(AnnotationExpr annotation,String key) {
        String expression=value(annotation,key); if(expression==null)return null;
        String literal=stringValue(annotation,key,expression).replace("_","").replaceFirst("[lLfFdD]$","");
        try { return new java.math.BigDecimal(literal); } catch(NumberFormatException ignored) { return null; }
    }
    private static void bound(Map<String,Object> schema,String key,java.math.BigDecimal value,boolean lower) {
        if(key==null || value==null)return;
        if(schema.get(key) instanceof Number prior) {
            var existing=new java.math.BigDecimal(prior.toString()); value=lower?existing.max(value):existing.min(value);
        }
        schema.put(key,value);
    }
    private static Set<String> responseEntityCodes(Expression expression) {
        if (expression instanceof EnclosedExpr e) return responseEntityCodes(e.getInner());
        if (expression instanceof ConditionalExpr c) {
            var codes = new LinkedHashSet<>(responseEntityCodes(c.getThenExpr())); codes.addAll(responseEntityCodes(c.getElseExpr())); return codes;
        }
        if (expression instanceof ObjectCreationExpr creation && creation.getType().getNameAsString().equals("ResponseEntity") && !creation.getArguments().isEmpty()) {
            String code = statusCode(creation.getArguments().getLast().toString()); return Set.of(code == null ? "default" : code);
        }
        if (expression instanceof MethodCallExpr call) {
            var scope = call.getScope().orElse(null);
            if (scope instanceof MethodCallExpr) return responseEntityCodes(scope);
            if (scope != null && Set.of("ResponseEntity", "org.springframework.http.ResponseEntity").contains(scope.toString())) {
                String code = switch (call.getNameAsString()) {
                    case "ok" -> "200"; case "created" -> "201"; case "accepted" -> "202"; case "noContent" -> "204";
                    case "badRequest" -> "400"; case "notFound" -> "404"; case "unprocessableEntity", "unprocessableContent" -> "422";
                    case "internalServerError" -> "500";
                    case "status" -> call.getArguments().size() == 1 ? statusCode(call.getArgument(0).toString()) : null;
                    default -> null;
                };
                return Set.of(code == null ? "default" : code);
            }
        }
        return Set.of("default");
    }
    private static String statusCode(String value) {
        if (value == null) return null;
        if (value.matches("[1-5][0-9]{2}")) return value;
        return switch (simple(value)) {
            case "OK" -> "200"; case "CREATED" -> "201"; case "ACCEPTED" -> "202"; case "NO_CONTENT" -> "204";
            case "BAD_REQUEST" -> "400"; case "UNAUTHORIZED" -> "401"; case "FORBIDDEN" -> "403"; case "NOT_FOUND" -> "404";
            case "METHOD_NOT_ALLOWED" -> "405"; case "CONFLICT" -> "409"; case "UNPROCESSABLE_ENTITY" -> "422";
            case "TOO_MANY_REQUESTS" -> "429"; case "INTERNAL_SERVER_ERROR" -> "500"; case "SERVICE_UNAVAILABLE" -> "503";
            default -> null;
        };
    }
}
