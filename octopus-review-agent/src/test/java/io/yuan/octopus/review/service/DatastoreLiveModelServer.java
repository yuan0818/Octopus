package io.yuan.octopus.review.service;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import io.yuan.octopus.review.adapter.*;
import io.yuan.octopus.review.dto.LLMConfig;
import io.yuan.octopus.review.model.*;
import java.net.*;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Opt-in evaluation process: current production prompt and adapter, real provider, read-only registry snapshot. */
public final class DatastoreLiveModelServer {
    private static final Gson JSON=new com.google.gson.GsonBuilder().serializeNulls().create();
    public static void main(String[] args) throws Exception {
        Path out=Path.of(System.getenv("OCTOPUS_LIVE_OUTPUT"));Files.createDirectories(out.resolve("model-calls"));
        String selected=System.getenv("OCTOPUS_LIVE_MODEL");
        var model=new ModelConfig();
        try(var db=DriverManager.getConnection(System.getenv("OCTOPUS_LIVE_REGISTRY_URL"),System.getenv("OCTOPUS_LIVE_REGISTRY_USER"),System.getenv("OCTOPUS_LIVE_REGISTRY_PASSWORD"))) {
            db.setReadOnly(true);db.setAutoCommit(false);
            try(var query=db.prepareStatement("SELECT name,provider,api_format,structured_output,model_id,api_url,api_key,max_tokens,context_window_tokens,enabled FROM agent_model WHERE name=?")) {
                query.setString(1,selected);
                try(var row=query.executeQuery()) {
                    if(!row.next() || !row.getBoolean("enabled"))throw new IllegalStateException("Selected model is not enabled");
                    model.setName(row.getString("name"));model.setProvider(row.getString("provider"));model.setApiFormat(row.getString("api_format"));
                    model.setStructuredOutput(row.getString("structured_output"));model.setModelId(row.getString("model_id"));model.setApiUrl(row.getString("api_url"));
                    model.setApiKey(new SecretCipher(System.getenv("OCTOPUS_ENCRYPTION_KEY")).decrypt(row.getString("api_key")));
                    model.setMaxTokens(row.getObject("max_tokens",Integer.class));model.setContextWindowTokens(row.getObject("context_window_tokens",Integer.class));model.setEnabled(true);
                }
            } finally {db.rollback();}
        }
        var registry=new ModelRegistry(null,null) {
            @Override public Map<String,ModelConfig> getAllConfigs(){return Map.of(model.getName(),model);}
        };
        var calls=new AtomicInteger();var delegate=new HttpLLMAdapter();
        LLMAdapter observed=new LLMAdapter() {
            public String provider(){return delegate.provider();}
            public boolean isAvailable(){return true;}
            public LLMResponse call(String system,String user,LLMConfig config) {
                int sequence=calls.incrementAndGet();long started=System.nanoTime();
                var evidence=new LinkedHashMap<String,Object>();evidence.put("sequence",sequence);evidence.put("system",system);evidence.put("user",user);
                evidence.put("configuredModel",config.getModel());evidence.put("provider",config.getProvider());evidence.put("temperature",config.getTemperature());evidence.put("maxTokens",config.getMaxTokens());
                evidence.put("responseFormat",config.getResponseFormat());
                try {var response=delegate.call(system,user,config);evidence.put("response",response);return response;}
                catch(RuntimeException e){evidence.put("error",e instanceof ModelCallException m?m.code:"MODEL_CALL_FAILED");throw e;}
                finally {
                    evidence.put("latencyMillis",(System.nanoTime()-started)/1_000_000);
                    try {Files.writeString(out.resolve("model-calls/%02d.json".formatted(sequence)),JSON.toJson(evidence));}
                    catch(Exception e){throw new IllegalStateException("Cannot save model-call evidence",e);}
                }
            }
        };
        var service=new BusinessFlowSuggestionService(registry,new LLMIntegrationService(List.of(observed),registry));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/business-flow/models",exchange->{
            byte[] body=JSON.toJson(service.models()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/api/business-flow/verification",exchange->{
            int status=200;Object response;
            try {response=service.verification(JSON.fromJson(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),BusinessFlowSuggestionService.VerificationRequest.class));}
            catch(RuntimeException e){status=502;response=Map.of("code",e instanceof ModelCallException m?m.code:"MODEL_UNAVAILABLE");}
            byte[] body=JSON.toJson(response).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        // Full Agent journey uses the same production handlers and provider adapter.
        // Enabled only for the opt-in isolated scenario evaluation process.
        if("true".equals(System.getenv("OCTOPUS_NATIVE_JOURNEY"))) {
            var handlers=new LinkedHashMap<String,java.util.function.Function<BusinessFlowSuggestionService.VerificationRequest,Object>>();
            handlers.put("workspace-plan",service::workspacePlan);
            handlers.put("api-documentation-plan",service::apiDocumentationPlan);
            handlers.put("api-test-plan",service::apiTestPlan);
            handlers.put("plan-ordered",service::planOrdered);
            handlers.put("step-suggest",service::step);
            handlers.put("case-plan",service::casePlan);
            handlers.put("case-materialize",service::caseMaterialize);
            handlers.put("negative-cases",service::negativeCases);
            handlers.put("run-triage",service::runTriage);
            handlers.forEach((path,handler)->server.createContext("/api/business-flow/"+path,exchange->{
                int status=200;Object response;
                try {response=handler.apply(JSON.fromJson(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),BusinessFlowSuggestionService.VerificationRequest.class));}
                catch(RuntimeException e){status=502;response=Map.of("code",e instanceof ModelCallException m?m.code:"MODEL_UNAVAILABLE");}
                byte[] body=JSON.toJson(response).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);exchange.close();
            }));
            server.createContext("/api/business-flow/workspace-skills",exchange->{
                byte[] body=JSON.toJson(io.yuan.octopus.infra.common.BuiltinCapabilities.all()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
        }
        server.start();
        Files.writeString(out.resolve("model-server.json"),JSON.toJson(Map.of("url","http://127.0.0.1:"+server.getAddress().getPort(),"models",service.models(),"promptVersion","current-worktree","providerHost",URI.create(model.getApiUrl()).getHost())));
        try {while(!Files.exists(out.resolve("stop-model-server")))Thread.sleep(250);}finally {server.stop(0);}
    }
}
