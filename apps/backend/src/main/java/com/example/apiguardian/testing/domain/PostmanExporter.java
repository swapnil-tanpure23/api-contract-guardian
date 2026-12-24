package com.example.apiguardian.testing.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * A suite as a Postman collection (v2.1), runnable with Newman outside this platform. Contract
 * values reach the scripts only as JSON literals, so they cannot add script code.
 */
public final class PostmanExporter {

    private final ObjectMapper json;

    public PostmanExporter(ObjectMapper json) {
        this.json = json;
    }

    public JsonNode export(String name, TestSuite suite) {
        ObjectNode out = json.createObjectNode();
        out.putObject("info").put("name", name)
                .put("schema", "https://schema.getpostman.com/json/collection/v2.1.0/collection.json");
        ArrayNode variables = out.putArray("variable");
        variables.addObject().put("key", "baseUrl").put("value", "");
        variables.addObject().put("key", "authorization").put("value", "");
        ArrayNode items = out.putArray("item");
        for (TestDefinition t : suite.tests()) {
            ObjectNode item = items.addObject().put("name",
                    literal(t.id() + " " + t.operation() + ": " + t.name()));
            ObjectNode request = item.putObject("request").put("method", t.request().method());
            ArrayNode headers = request.putArray("header");
            if (t.request().sendCredentials()) {
                headers.addObject().put("key", "Authorization").put("value", "{{authorization}}");
            }
            StringBuilder url = new StringBuilder("{{baseUrl}}").append(literal(t.request().path()));
            char separator = '?';
            for (TestDefinition.Param p : t.request().parameters()) {
                for (String v : p.values()) {
                    switch (p.in()) {
                        case "path" -> {
                            int at = url.indexOf("{" + p.name() + "}", "{{baseUrl}}".length());
                            if (at >= 0) {
                                url.replace(at, at + p.name().length() + 2, encode(v));
                            }
                        }
                        case "query" -> {
                            url.append(separator).append(encode(p.name())).append('=').append(encode(v));
                            separator = '&';
                        }
                        default -> headers.addObject().put("key", p.name()).put("value", literal(v));
                    }
                }
            }
            request.put("url", url.toString());
            if (t.request().body() != null) {
                headers.addObject().put("key", "Content-Type").put("value", t.request().contentType());
                request.putObject("body").put("mode", "raw").put("raw", literal(t.request().body().toString()));
            }
            ObjectNode script = item.putArray("event").addObject().put("listen", "test").putObject("script")
                    .put("type", "text/javascript");
            ArrayNode lines = script.putArray("exec");
            lines.add("const statuses = " + js(json.valueToTree(t.expect().statuses())) + ";");
            lines.add("pm.test('status', () => pm.expect(statuses.some((s) => s === String(pm.response.code) "
                    + "|| (/^[1-5]XX$/i.test(s) && s[0] === String(pm.response.code)[0]))).to.equal(true));");
            for (Map.Entry<String, TestDefinition.BodyCheck> b : t.expect().bodies().entrySet()) {
                lines.add("if (String(pm.response.code) === " + js(json.valueToTree(b.getKey())) + ") {");
                lines.add("  pm.test('body matches the base contract', () => pm.response.to.have.jsonSchema("
                        + js(b.getValue().schema()) + "));");
                lines.add("}");
            }
        }
        return out;
    }

    /** JSON is a JavaScript literal once these separators are escaped. */
    private static String js(JsonNode node) {
        return node.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    /** Postman would expand {@code {{name}}} from the user's environment, e.g. a secret. */
    private static String literal(String value) {
        return value.replaceAll("\\{(?=\\{)", "{ ");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
