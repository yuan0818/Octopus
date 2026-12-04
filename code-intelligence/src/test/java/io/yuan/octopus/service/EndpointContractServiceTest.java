package io.yuan.octopus.service;
import io.yuan.octopus.entity.*;
import io.yuan.octopus.repository.*;
import io.yuan.octopus.dto.response.EndpointDTO;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EndpointContractServiceTest {
    @Test void parameterContractsPreserveHeadersLiteralBoundsNestedValidationAndOptionalBodyPresence() {
        var api=add("app.Api", """
                package app;
                class Api {
                  String create(@RequestHeader("X-Token") @NotBlank @Size(min=3,max=20) @Pattern(regexp="\\\\d+") String token,
                    @RequestParam(defaultValue="0") @Min(0) @Max(50) int limit, @RequestBody(required=false) Req req) { return null; }
                }
                """);
        add("app.Req", """
                package app; import java.util.List;
                record Req(@NotNull @Size(min=1,max=3) List<Item> items,
                  @Schema(minLength=2,maxLength=12,description="显示名称") String name,
                  @DecimalMin(value="0.01",inclusive=false) java.math.BigDecimal price,
                  @Schema(allowableValues={"small","large"}) String size) {}
                """);
        add("app.Item","package app; record Item(@NotBlank @Size(max=10) String code) {}"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("create").methodSignature("sig").parameterTypes("[\"String\",\"int\",\"app.Req\"]").build(),"POST","/test","feature");
        var parameters=(Map<?,?>)result.requestSchema().get("x-octopus-parameters");
        var header=(Map<?,?>)parameters.get("header.X-Token");
        assertTrue(result.inputs().get("header.X-Token").required());
        assertEquals(new java.math.BigDecimal("3"),header.get("minLength"));
        assertEquals(new java.math.BigDecimal("20"),header.get("maxLength"));
        assertEquals("\\d+",header.get("pattern"));
        var query=(Map<?,?>)parameters.get("query.limit"); assertEquals("int32",query.get("format"));
        assertEquals(new java.math.BigDecimal("50"),query.get("maximum"));
        assertEquals(false,result.requestSchema().get("x-octopus-request-body-required"));
        assertFalse(result.inputs().get("body.items").required());
        assertTrue(((List<?>)result.requestSchema().get("required")).contains("items"));
        var props=(Map<?,?>)result.requestSchema().get("properties");
        assertEquals(new java.math.BigDecimal("3"),((Map<?,?>)props.get("items")).get("maxItems"));
        assertEquals(new java.math.BigDecimal("12"),((Map<?,?>)props.get("name")).get("maxLength"));
        assertEquals("显示名称",((Map<?,?>)props.get("name")).get("description"));
        assertEquals(new java.math.BigDecimal("0.01"),((Map<?,?>)props.get("price")).get("exclusiveMinimum"));
        assertEquals(List.of("small","large"),((Map<?,?>)props.get("size")).get("enum"));
    }
    @Test void groupedConstraintsAndNotRequiredDocumentationDoNotInventUnconditionalRequiredFields() {
        var api=add("app.Api","package app; class Api { String create(@RequestBody Req req){return null;} }");
        add("app.Req","package app; record Req(@NotNull(groups=Strict.class) @Size(min=10,groups=Strict.class) String name, @Schema(requiredMode=Schema.RequiredMode.NOT_REQUIRED) String optional) {}"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("create").methodSignature("sig").parameterTypes("[\"app.Req\"]").build(),"POST","/test","feature");
        assertEquals(true,result.requestSchema().get("x-octopus-request-body-required"));
        assertFalse(result.inputs().get("body.name").required()); assertFalse(result.inputs().get("body.optional").required());
        var name=(Map<?,?>)((Map<?,?>)result.requestSchema().get("properties")).get("name");
        assertFalse(name.containsKey("minLength")); assertTrue(name.containsKey("x-octopus-validation-annotations"));
    }
    @Test void explicitObjectContractsAndTypedExceptionHandlersDoNotBecomeArtificialMissingDtos() {
        var api=add("app.Api", "package app; class Api { Object get() { return null; } }");
        add("app.ErrorBody","package app; record ErrorBody(int code, String message) {}");
        add("app.GlobalExceptionHandler", """
                package app; @RestControllerAdvice class GlobalExceptionHandler {
                  @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) ErrorBody bad(){return null;}
                  @ExceptionHandler(ValidationException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) ErrorBody invalid(){return null;}
                }
                """); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("get").methodSignature("sig").parameterTypes("[]").build(),"GET","/test","feature");
        var body=(Map<?,?>)result.responseSchema().get("200"); assertFalse(body.containsKey("x-octopus-unresolved"));
        var error=(Map<?,?>)result.responseSchema().get("400"); assertFalse(error.containsKey("x-octopus-unresolved"));
        assertEquals(Set.of("code","message"),((Map<?,?>)error.get("properties")).keySet());
        assertEquals(2,((List<?>)error.get("x-octopus-response-exceptions")).size());
    }
    @Test void configuredHeaderNamesRemainExplicitUnresolvedDeclarationsInsteadOfInvalidLiteralHeaders() {
        var api=add("app.Api", "package app; class Api { String get(@RequestHeader(value=\"${app.header:X-Token}\",required=false) String token) { return null; } }"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("get").methodSignature("sig").parameterTypes("[\"String\"]").build(),"GET","/test","feature");
        assertTrue(result.inputs().isEmpty());
        assertTrue(result.requestSchema().containsKey("x-octopus-unresolved-parameters"));
        assertTrue(result.warnings().stream().anyMatch(w->w.contains("名称依赖配置表达式")));
    }
    @Test void responseEntityLiteralStatusesAreFactsAndDynamicStatusNeverFallsBackTo200() {
        var api=add("app.Api", """
                package app; import org.springframework.http.ResponseEntity;
                class Api {
                  ResponseEntity<String> create(@RequestParam(defaultValue="5") @Min(1) int limit) {
                    if (limit == 1) return ResponseEntity.status(201).body("created");
                    if (limit == 2) return ResponseEntity.accepted().body("pending");
                    return ResponseEntity.status(runtimeStatus()).body("dynamic");
                  }
                }
                """); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("create").methodSignature("sig").parameterTypes("[\"int\"]").build(),"POST","/test","feature");
        assertEquals(Set.of("201","202","default"),result.responseSchema().keySet());
        assertEquals(true,((Map<?,?>)result.responseSchema().get("default")).get("x-octopus-unresolved"));
        assertFalse(result.inputs().get("query.limit").required());
        var parameter=(Map<?,?>)((Map<?,?>)result.requestSchema().get("x-octopus-parameters")).get("query.limit");
        assertEquals(new java.math.BigDecimal("5"),parameter.get("default"));
        assertEquals(List.of("@Min(1)"),parameter.get("x-octopus-validation-annotations"));
    }
    @Test void emptyBodyAndClassLevelStatusAreDocumentedWithoutInventingJsonBodies() {
        var api=add("app.Api", "package app; @ResponseStatus(HttpStatus.NO_CONTENT) class Api { void delete() {} }"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(api,MethodInfo.builder().methodName("delete").methodSignature("sig").parameterTypes("[]").build(),"DELETE","/test","feature");
        assertEquals(Set.of("204"),result.responseSchema().keySet());
        assertEquals("null",((Map<?,?>)result.responseSchema().get("204")).get("type"));
    }
    @Test void unscopedSameModuleAdviceDeclaresErrorsWithoutInventingUniformErrorBodies() {
        var api = add("app.Api", "package app; class Api { String get() { return null; } }");
        add("app.GlobalExceptionHandler", """
                package app; @RestControllerAdvice class GlobalExceptionHandler {
                  @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) String bad() { return null; }
                  @ExceptionHandler(NotFound.class) @ResponseStatus(HttpStatus.NOT_FOUND) String missing() { return null; }
                }
                """);
        add("app.ScopedAdvice", "package app; @RestControllerAdvice(basePackages=\"elsewhere\") class ScopedAdvice { @ExceptionHandler(Exception.class) @ResponseStatus(HttpStatus.FORBIDDEN) String forbidden(){return null;} }");
        add("app.ConditionalAdvice", "package app; @Profile(\"special\") @RestControllerAdvice class ConditionalAdvice { @ExceptionHandler(Exception.class) @ResponseStatus(HttpStatus.CONFLICT) String conflict(){return null;} }");
        var foreign = add("other.RemoteAdvice", "package other; @RestControllerAdvice class RemoteAdvice { @ExceptionHandler(Exception.class) @ResponseStatus(HttpStatus.UNAUTHORIZED) String auth(){return null;} }");
        foreign.setProjectId(2L); sources();
        var result = service.new Reader(snapshot, COMMIT).read(api, MethodInfo.builder().methodName("get").methodSignature("sig").parameterTypes("[]").build(), "GET", "/test", "feature");
        assertEquals(Set.of("200", "400", "404"), result.responseSchema().keySet());
        var error = (Map<?, ?>) result.responseSchema().get("400");
        assertEquals("string", error.get("type")); assertFalse(error.containsKey("properties"));
        assertTrue(String.valueOf(error.get("x-octopus-response-condition")).contains("不代表该接口必然触发"));
    }
    @Test void typedResponsesIncludeCalledServiceAsyncStateUpdatesAndConstantsWithoutGuessingOverloads() {
        var c = add("app.Api", "package app; class Api { Service service; Task get() { Task result = service.start(); return result; } }");
        add("app.Service", """
                package app; class Service {
                  private static final int MAX_DEPTH = 30;
                  Task task; Executor executor;
                  Task start() { executor.execute(() -> finish()); choose(null); return task; }
                  void finish() { if(MAX_DEPTH == 30) task.setStatus("COMPLETED"); }
                  void choose(String value) { ambiguousString(); }
                  void choose(Integer value) { ambiguousInteger(); }
                  void unrelated() { destroy(); }
                }
                """);
        add("app.Task", "package app; class Task { String status; void setStatus(String status) { this.status = status; } }"); sources();
        var p = AnalyzedProjectEntity.builder().id(1L).repoConfigId(10L).build();
        when(projects.findById(1L)).thenReturn(Optional.of(p)); when(projects.findAll()).thenReturn(List.of(p));
        when(classes.findByProjectIdAndBranchAndCommitId(1L, "feature", COMMIT)).thenReturn(snapshot);
        when(query.getEndpoints(1L, "feature", COMMIT)).thenReturn(List.of(new EndpointDTO("GET", "/task", "get", "app.Api", "Api", "app.Api.get():app.Task", 1L, "app", "feature", COMMIT)));
        when(methods.findByClassInfoId(c.getId())).thenReturn(List.of(MethodInfo.builder().methodName("get").methodSignature("app.Api.get():app.Task").parameterTypes("[]").build()));
        var result = service.sourceContext(1, "feature", COMMIT, "app.Api.get():app.Task", "GET", "/task");
        String text = result.sources().toString();
        assertTrue(text.contains("METHOD_CODE")); assertTrue(text.contains("FIELD_CODE"));
        assertTrue(text.contains("setStatus(\"COMPLETED\")")); assertTrue(text.contains("MAX_DEPTH = 30"));
        assertFalse(text.contains("ambiguousString()")); assertFalse(text.contains("ambiguousInteger()")); assertFalse(text.contains("destroy()"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("重载")));
        assertTrue(result.sources().stream().allMatch(s -> COMMIT.equals(s.commitId()) && s.lineStart() > 0));
    }
    @Test void recordRequiredFieldsComeFromAnnotationsAndUnconditionalConstructorGuardsOnly() {
        var c=add("app.Api","package app; class Api { Req create(@RequestBody Req req){return req;} }");
        add("app.Req","""
                package app; record Req(String projectPath, String projectName, String conditional, @NotBlank String annotated) {
                  public Req {
                    if(projectPath==null || projectPath.isBlank()) throw new IllegalArgumentException();
                    if(projectName==null) projectName="default";
                    if(projectName==null) throw new IllegalArgumentException();
                    if(strict() && conditional==null) throw new IllegalArgumentException();
                  }
                }
                """);sources();
        var result=service.new Reader(snapshot,COMMIT).read(c,MethodInfo.builder().methodName("create").methodSignature("sig").parameterTypes("[\"app.Req\"]").build(),"POST","/local","feature");
        assertTrue(result.inputs().get("body.projectPath").required());
        assertTrue(result.inputs().get("body.annotated").required());
        assertFalse(result.inputs().get("body.projectName").required());
        assertFalse(result.inputs().get("body.conditional").required());
        var props=(Map<?,?>)result.requestSchema().get("properties");
        assertEquals(java.math.BigDecimal.ONE,((Map<?,?>)props.get("projectPath")).get("minLength"));
        assertEquals(true,((Map<?,?>)props.get("projectPath")).get("x-octopus-non-blank"));
        assertFalse(((Map<?,?>)props.get("conditional")).containsKey("minLength"));
    }
    static final String COMMIT = "a".repeat(40);
    @Test void responseReferencesAreNullableButPrimitivesAndProvenNonNullMembersStayStrict() {
        var c=add("app.Api","package app; class Api { Task get(){return null;} }");
        add("app.Task","""
                package app; record Task(Long repoConfigId, String errorMessage, java.util.List<Step> steps,
                  int count, boolean success, @NotNull String requiredName, @NonNull String token,
                  @Schema(nullable=false) String strict, String guarded, State state, Step[] retries) {
                  public Task { if(guarded==null) throw new IllegalArgumentException(); }
                }
                """);
        add("app.Step","package app; class Step extends Base { String errorMessage; @NotBlank String name; long duration; }");
        add("app.Base","package app; class Base { java.time.LocalDateTime completedAt; }");
        add("app.State","package app; enum State { PENDING, DONE }");sources();
        var result=service.new Reader(snapshot,COMMIT).read(c,MethodInfo.builder().methodName("get").methodSignature("sig").parameterTypes("[]").build(),"GET","/tasks","feature");
        var properties=(Map<?,?>)((Map<?,?>)result.responseSchema().get("200")).get("properties");
        for(var key:List.of("repoConfigId","errorMessage","steps","state","retries"))
            assertEquals(true,((Map<?,?>)properties.get(key)).get("nullable"),key);
        for(var key:List.of("count","success","requiredName","token","strict","guarded"))
            assertNotEquals(true,((Map<?,?>)properties.get(key)).get("nullable"),key);
        assertEquals("integer",((Map<?,?>)properties.get("repoConfigId")).get("type"));
        var step=(Map<?,?>)((Map<?,?>)((Map<?,?>)properties.get("steps")).get("items")).get("properties");
        assertEquals(true,((Map<?,?>)step.get("errorMessage")).get("nullable"));
        assertEquals(true,((Map<?,?>)step.get("completedAt")).get("nullable"));
        assertNotEquals(true,((Map<?,?>)step.get("name")).get("nullable"));
        assertNotEquals(true,((Map<?,?>)step.get("duration")).get("nullable"));
        assertEquals(Arrays.asList("PENDING","DONE",null),((Map<?,?>)properties.get("state")).get("enum"));
    }
    @Test void responseNullabilityDoesNotRelaxRequestFieldsOrRequiredInputRules() {
        var c=add("app.Api","package app; class Api { Req create(@RequestBody Req req){return req;} }");
        add("app.Req","package app; record Req(String name, @NotNull Long id) {}");sources();
        var result=service.new Reader(snapshot,COMMIT).read(c,MethodInfo.builder().methodName("create").methodSignature("sig").parameterTypes("[\"app.Req\"]").build(),"POST","/tasks","feature");
        var request=(Map<?,?>)result.requestSchema().get("properties");
        var response=(Map<?,?>)((Map<?,?>)result.responseSchema().get("200")).get("properties");
        assertNotEquals(true,((Map<?,?>)request.get("name")).get("nullable"));
        assertEquals(true,((Map<?,?>)response.get("name")).get("nullable"));
        assertTrue(result.inputs().get("body.id").required());
        assertNotEquals(true,((Map<?,?>)response.get("id")).get("nullable"));
    }
    final ClassInfoRepository classes = mock(ClassInfoRepository.class);
    final MethodInfoRepository methods = mock(MethodInfoRepository.class);
    final AnalyzedProjectRepository projects = mock(AnalyzedProjectRepository.class);
    final GitMethodSourceClient source = mock(GitMethodSourceClient.class);
    final QueryService query = mock(QueryService.class);
    final EndpointContractService service = new EndpointContractService(classes, methods, projects, source, query);
    final List<ClassInfo> snapshot = new ArrayList<>();
    final Map<String,String> files = new HashMap<>();
    ClassInfo add(String name, String text) {
        var c = ClassInfo.builder().id((long)snapshot.size()+10).projectId(1L).branch("feature").commitId(COMMIT)
                .qualifiedName(name).sourceFilePath(name+".java").build(); snapshot.add(c); files.put(c.getSourceFilePath(),text); return c;
    }
    void sources() {
        when(source.fetchBatch(eq(1L),eq(COMMIT),anyList())).thenAnswer(i -> ((List<GitMethodSourceClient.SourceItem>)i.getArgument(2))
                .stream().map(item -> files.get(item.filePath())).toList());
    }
    @Test void extractsBindingsInheritedGenericDtosAndSerializationNamesFromExactSource() {
        var c = add("app.Api", """
                package app;
                class Api {
                  @PostMapping("/items/{id}") @ResponseStatus(HttpStatus.CREATED)
                  Result<Item> create(@PathVariable("id") long id, @RequestHeader(name="X-Trace",required=false) String trace,
                    @RequestParam(defaultValue="1") int page, @RequestBody Request req, HttpServletRequest servlet) { return null; }
                }
                """);
        add("app.Request", "package app; class Request extends Envelope<java.util.List<Item>> { @JsonProperty(\"display_name\") @NotBlank String name; @JsonIgnore String hidden; static int constant; }");
        add("app.Envelope", "package app; class Envelope<T> { T content; }");
        add("app.Item", "package app; class Item { String id; @JsonProperty(access=JsonProperty.Access.WRITE_ONLY) String password; }");
        add("app.Result", "package app; class Result<T> { int code; T data; }");
        sources();
        var m = MethodInfo.builder().methodName("create").methodSignature("app.Api.create(long,String,int,app.Request,HttpServletRequest):app.Result<app.Item>")
                .parameterTypes("[\"long\",\"String\",\"int\",\"app.Request\",\"HttpServletRequest\"]").build();
        var result = service.new Reader(snapshot,COMMIT).read(c,m,"POST","/items/{id}","feature");
        assertEquals("integer",result.inputs().get("path.id").type());
        assertFalse(result.inputs().get("query.page").required());
        assertFalse(result.inputs().get("header.X-Trace").required());
        assertTrue(result.inputs().get("body.display_name").required());
        assertEquals("array",result.inputs().get("body.content").type());
        assertFalse(result.inputs().containsKey("body.hidden")); assertFalse(result.inputs().containsKey("body.constant"));
        var body = (Map<?,?>)result.responseSchema().get("201"); var props = (Map<?,?>)body.get("properties");
        var data = (Map<?,?>)((Map<?,?>)props.get("data")).get("properties");
        assertEquals("string",((Map<?,?>)data.get("id")).get("type")); assertFalse(data.containsKey("password"));
        assertTrue(result.warnings().isEmpty(), result.warnings().toString());
        verify(source,atLeastOnce()).fetchBatch(eq(1L),eq(COMMIT),anyList());
    }
    @Test void resolvesOnlyTheMatchingDirectDelegatedOverloadAndKeepsUnknownTypesExplicit() {
        var c=add("app.Api", "package app; class Api { Service service; Result login(@RequestBody Req req) { if(req==null) return new Result(400); return service.login(req); } }");
        add("app.Service", "package app; class Service { Result<Login> login(Req req){return null;} Result<Other> login(String value){return null;} }");
        add("app.Req", "package app; class Req { Unknown value; }");
        var login=add("app.Login", "package app; class Login { String token; }");
        snapshot.add(ClassInfo.builder().id(99L).projectId(2L).branch("feature").commitId(COMMIT)
                .qualifiedName(login.getQualifiedName()).sourceFilePath(login.getSourceFilePath()).build());
        add("app.Result", "package app; class Result<T> { T data; }"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(c,MethodInfo.builder().methodName("login").methodSignature("sig")
                .parameterTypes("[\"app.Req\"]").build(),"POST","/login","feature");
        var schema=(Map<?,?>)result.responseSchema().get("200");
        var data=(Map<?,?>)((Map<?,?>)schema.get("properties")).get("data");
        assertEquals("string",((Map<?,?>)((Map<?,?>)data.get("properties")).get("token")).get("type"));
        assertFalse(result.inputs().containsKey("body.value"));
        assertTrue(result.warnings().stream().anyMatch(w->w.contains("Unknown")));
        assertTrue(result.warnings().stream().anyMatch(w->w.contains("其他分支")));
    }
    @Test void multipleReturnPathsDoNotBorrowTheContractOfOnlyOneBranch() {
        var c=add("app.Api", "package app; class Api { Service service; Result login(@RequestBody Req req) { if(req==null) return unknown(); return service.login(req); } }");
        add("app.Service", "package app; class Service { Result<Login> login(Req req){return null;} }");
        add("app.Req", "package app; class Req { String name; }");
        add("app.Login", "package app; class Login { String token; }");
        add("app.Result", "package app; class Result<T> { T data; }"); sources();
        var result=service.new Reader(snapshot,COMMIT).read(c,MethodInfo.builder().methodName("login").methodSignature("sig")
                .parameterTypes("[\"app.Req\"]").build(),"POST","/login","feature");
        assertFalse(result.responseSchema().toString().contains("token"));
        assertTrue(result.responseSchema().toString().contains("x-octopus-unresolved=true"));
    }
    @Test void lookupExcludesOtherRepositoriesAndNeverFallsBackToHead() {
        var c=add("app.Api", "package app; class Api { String get(){return null;} }"); sources();
        var p=AnalyzedProjectEntity.builder().id(1L).repoConfigId(10L).build();
        var other=AnalyzedProjectEntity.builder().id(2L).repoConfigId(20L).build();
        when(projects.findById(1L)).thenReturn(Optional.of(p)); when(projects.findAll()).thenReturn(List.of(p,other));
        when(classes.findByProjectIdAndBranchAndCommitId(1L,"feature",COMMIT)).thenReturn(snapshot);
        when(query.getEndpoints(1L,"feature",COMMIT)).thenReturn(List.of(new EndpointDTO("GET","/x","get","app.Api","Api","app.Api.get():String",1L,"app","feature",COMMIT)));
        when(methods.findByClassInfoId(c.getId())).thenReturn(List.of(MethodInfo.builder().methodName("get").methodSignature("app.Api.get():String").parameterTypes("[]").build()));
        assertEquals("feature",service.contract(1,"feature",COMMIT,"app.Api.get():String","GET","/x").branch());
        verify(classes,never()).findByProjectIdAndBranchAndCommitId(eq(2L),any(),any());
        verify(classes,never()).findByProjectIdAndBranchAndIsHeadTrue(any(),any());
        assertThrows(IllegalArgumentException.class,()->service.contract(1,"feature","HEAD","app.Api.get():String","GET","/x"));
        assertThrows(IllegalArgumentException.class,()->service.contract(1,"feature","b".repeat(40),"app.Api.get():String","GET","/x"));
    }
    @Test void sourceContextUsesPinnedEntryAndDtoEvidenceWithSanitizedLiterals() {
        var c=add("app.Api", "package app; class Api { @PostMapping(\"/x\") Req get(@RequestBody Req req) { String password=\"fixture-password\"; return req; } void unrelated() { destroy(); } }");
        add("app.Req", "package app; class Req { String name; String hiddenDefault=\"fixture-secret\"; void debug(){ System.out.println(\"secret-log\"); } }"); sources();
        var p=AnalyzedProjectEntity.builder().id(1L).repoConfigId(10L).build();
        when(projects.findById(1L)).thenReturn(Optional.of(p)); when(projects.findAll()).thenReturn(List.of(p));
        when(classes.findByProjectIdAndBranchAndCommitId(1L,"feature",COMMIT)).thenReturn(snapshot);
        when(query.getEndpoints(1L,"feature",COMMIT)).thenReturn(List.of(new EndpointDTO("POST","/x","get","app.Api","Api","app.Api.get(app.Req):app.Req",1L,"app","feature",COMMIT)));
        when(methods.findByClassInfoId(c.getId())).thenReturn(List.of(MethodInfo.builder().methodName("get").methodSignature("app.Api.get(app.Req):app.Req").parameterTypes("[\"app.Req\"]").build()));
        var context=service.sourceContext(1,"feature",COMMIT,"app.Api.get(app.Req):app.Req","POST","/x");
        assertTrue(context.sources().size()>=2); assertTrue(context.sources().stream().allMatch(e->COMMIT.equals(e.commitId())&&e.lineStart()>0));
        var text=context.sources().toString(); assertTrue(text.contains("ENTRY_METHOD")); assertTrue(text.contains("return req")); assertTrue(text.contains("String name"));
        for(String excluded:List.of("fixture-password","fixture-secret","secret-log","destroy()")) assertFalse(text.contains(excluded),excluded);
        assertTrue(context.warnings().stream().anyMatch(w->w.contains("网关")));
        verify(source,atLeastOnce()).fetchBatch(eq(1L),eq(COMMIT),anyList());
    }
}
