package io.yuan.octopus.scenario.testing;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.*;
import java.io.IOException;

/** Preserve presence at the HTTP boundary, before Jackson turns both absent and null into Java null. */
public final class AssertionDeserializer extends ValueDeserializer<TestingModel.Assertion> {
    @Override public TestingModel.Assertion deserialize(JsonParser parser,DeserializationContext context) {
        JsonNode node=context.readTree(parser);
        if(java.util.Set.of("JSON_EQUALS", "JSON_CONTAINS").contains(node.path("kind").asText()) && !node.has("expected"))
            return context.reportInputMismatch(TestingModel.Assertion.class,"值比较缺少 expected；显式 null 是有效预期");
        return new TestingModel.Assertion(text(node,"id"),text(node,"kind"),text(node,"path"),
                node.has("expected")?context.readTreeAsValue(node.get("expected"),Object.class):null);
    }
    private static String text(JsonNode node,String key) {return node.hasNonNull(key)?node.get(key).asText():null;}
}
