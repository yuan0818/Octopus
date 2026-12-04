package io.yuan.octopus.scenario.testing;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

class FlowModelClientTest {
    @Test void inputBudgetUsesSelectedModelMetadataAndLegacyDefaults() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/business-flow/models", exchange -> {
            var body = "[{\"name\":\"large\",\"contextWindowTokens\":1000000,\"maxTokens\":32768},{\"name\":\"legacy\"}]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        }); server.start();
        try {
            var client = new FlowModelClient("http://127.0.0.1:" + server.getAddress().getPort());
            assertEquals(867232, client.inputTokenBudget("large"));
            assertEquals(867232, client.inputTokenBudget(null));
            assertEquals(214016, client.inputTokenBudget("legacy"));
            assertEquals(FlowFailure.Code.MODEL_CONFIG, assertThrows(FlowFailure.class, () -> client.inputTokenBudget("missing")).code);
        } finally { server.stop(0); }
    }
    @Test void rejectedPlanningContextIsNotReportedAsConnectionFailure() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/business-flow/plan-ordered",exchange->{var b="{\"message\":\"private request contents\"}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(400,b.length);exchange.getResponseBody().write(b);exchange.close();});server.start();
        try {
            var client=new FlowModelClient("http://127.0.0.1:"+server.getAddress().getPort());
            var error=assertThrows(FlowFailure.class,()->client.planOrdered("fixture",Map.of()));
            assertEquals(FlowFailure.Code.MODEL_REQUEST_INVALID,error.code);assertEquals(400,error.upstreamStatus);
            assertFalse(error.detail("PLANNING",null).retryable());
            assertFalse(TestingJson.canonical(error.detail("PLANNING",null)).contains("private request contents"));
        } finally {server.stop(0);}
    }
    @Test void structuredUpstreamStatusIsPreservedWithoutCopyingProviderBodies() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/business-flow/step-suggest",exchange->{var b="{\"code\":\"MODEL_AUTH\",\"upstreamStatus\":401,\"message\":\"password=do-not-display\"}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(503,b.length);exchange.getResponseBody().write(b);exchange.close();});server.start();
        try {
            var client=new FlowModelClient("http://127.0.0.1:"+server.getAddress().getPort());var error=assertThrows(FlowFailure.class,()->client.step("fixture",Map.of()));
            assertEquals(FlowFailure.Code.MODEL_AUTH,error.code);assertEquals(401,error.upstreamStatus);assertFalse(TestingJson.canonical(error.detail("GENERATING","first")).contains("do-not-display"));
        } finally {server.stop(0);}
    }
    @Test void timeoutIsDistinctFromMalformedSuccessfulResponse() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/business-flow/step-suggest",exchange->{try{Thread.sleep(200);}catch(InterruptedException e){Thread.currentThread().interrupt();}var b="not-json-fixture".getBytes(StandardCharsets.UTF_8);try{exchange.sendResponseHeaders(200,b.length);exchange.getResponseBody().write(b);}finally{exchange.close();}});server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort();
            var slow=new FlowModelClient(url,Duration.ofMillis(50));assertEquals(FlowFailure.Code.MODEL_TIMEOUT,assertThrows(FlowFailure.class,()->slow.step("fixture",Map.of())).code);
            var malformed=new FlowModelClient(url,Duration.ofSeconds(3));assertEquals(FlowFailure.Code.MODEL_RESPONSE_INVALID,assertThrows(FlowFailure.class,()->malformed.step("fixture",Map.of())).code);
        } finally {server.stop(0);}
    }
}
