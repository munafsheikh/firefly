package ai.firefly.testdoc.postman;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PostmanCollectionBuilderTest {

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static RecordedExchange tokenCall() {
        return new RecordedExchange("POST", "/api/auth/token", "a=1&b",
                List.of(Map.entry("Content-Type", "application/json"), Map.entry("Host", "localhost:1234"),
                        Map.entry("Authorization", "Bearer abc")),
                "application/json", utf8("{\"username\":\"admin\"}"),
                200, List.of(Map.entry("Content-Type", "application/json")), "application/json",
                utf8("{\"access_token\":\"abc\",\"expires_in\":3600,\"roles\":[\"ADMIN\"],\"ok\":true,\"none\":null}"));
    }

    @Test
    void buildsV21CollectionWithSuiteTestAndRequestHierarchy() {
        var record = new PostmanCollectionBuilder.TestRecord("Security", "issuesToken", "issuesToken()", "PASS",
                List.of(tokenCall()));
        JsonNode root = PostmanCollectionBuilder.JSON.readTree(PostmanCollectionBuilder.toJson(
                PostmanCollectionBuilder.collection("firefly", Map.of("Security", List.of(record)))));

        assertThat(root.at("/info/schema").asString()).isEqualTo(PostmanCollectionBuilder.SCHEMA);
        assertThat(root.at("/item/0/name").asString()).isEqualTo("Security");
        assertThat(root.at("/item/0/item/0/name").asString()).isEqualTo("issuesToken");
        assertThat(root.at("/item/0/item/0/description").asString()).contains("Suite: Security", "Outcome: PASS");

        JsonNode request = root.at("/item/0/item/0/item/0/request");
        assertThat(request.at("/method").asString()).isEqualTo("POST");
        assertThat(request.at("/url/raw").asString()).isEqualTo("{{baseUrl}}/api/auth/token?a=1&b");
        assertThat(request.at("/url/path/2").asString()).isEqualTo("token");
        assertThat(request.at("/url/query/1/key").asString()).isEqualTo("b");
        assertThat(request.at("/body/options/raw/language").asString()).isEqualTo("json");
        assertThat(request.at("/body/raw").asString()).contains("\"username\" : \"admin\"");
        assertThat(request.at("/header").toString()).doesNotContain("Host").doesNotContain("Bearer abc")
                .contains("Bearer {{accessToken}}");

        JsonNode response = root.at("/item/0/item/0/item/0/response/0");
        assertThat(response.at("/code").asInt()).isEqualTo(200);
        assertThat(response.at("/body").asString()).contains("access_token");
        assertThat(root.at("/variable/0/key").asString()).isEqualTo("baseUrl");
    }

    @Test
    void bearerValuesNeverIssuedStayVerbatim() {
        var negative = new RecordedExchange("GET", "/api/auth/me", null,
                List.of(Map.entry("Authorization", "Bearer not.a.jwt")), null, new byte[0],
                401, List.of(), null, new byte[0]);
        var records = Map.of("S", List.of(
                new PostmanCollectionBuilder.TestRecord("S", "issue", "issue()", "PASS", List.of(tokenCall())),
                new PostmanCollectionBuilder.TestRecord("S", "negative", "negative()", "PASS", List.of(negative))));

        JsonNode root = PostmanCollectionBuilder.JSON.readTree(PostmanCollectionBuilder.toJson(
                PostmanCollectionBuilder.collection("c", records)));

        assertThat(root.at("/item/0/item/1/item/0/request/header/0/value").asString()).isEqualTo("Bearer not.a.jwt");
        assertThat(PostmanCollectionBuilder.issuedTokens(records)).containsExactly("abc");
    }

    @Test
    void assertionsMirrorObservedResponse() {
        String script = String.join("\n", PostmanCollectionBuilder.assertions(tokenCall()));

        assertThat(script)
                .contains("pm.response.to.have.status(200);")
                .contains(".to.include(\"application/json\")")
                .contains("pm.expect(body[\"access_token\"]).to.be.a(\"string\");")
                .contains("pm.expect(body[\"expires_in\"]).to.eql(3600);")
                .contains("pm.expect(body[\"roles\"]).to.have.lengthOf(1);")
                .contains("pm.expect(body[\"roles\"][0]).to.eql(\"ADMIN\");")
                .contains("pm.expect(body[\"ok\"]).to.eql(true);")
                .contains("pm.expect(body[\"none\"]).to.eql(null);")
                .contains("pm.collectionVariables.set(\"accessToken\", body.access_token);");
    }

    @Test
    void nonJsonAndEmptyBodiesStayRaw() {
        var html = new RecordedExchange("GET", "/", null, List.of(), null, new byte[0],
                404, List.of(), "text/html", utf8("<h1>x</h1>"));
        Map<String, Object> item = PostmanCollectionBuilder.requestItem(html, 1);

        assertThat(item.get("name")).isEqualTo("1. GET /");
        @SuppressWarnings("unchecked")
        Map<String, Object> request = (Map<String, Object>) item.get("request");
        assertThat(request).doesNotContainKey("body");
        assertThat(PostmanCollectionBuilder.assertions(html)).doesNotContain("const body = pm.response.json();");
        assertThat(PostmanCollectionBuilder.bodyText(utf8("{broken"), "application/json")).isEqualTo("{broken");
        assertThat(PostmanCollectionBuilder.bodyText(null, null)).isEmpty();
    }

    @Test
    void suiteNamesBecomeSafeFileNames() {
        assertThat(PostmanCollectionExtension.fileName("Security & Observability")).isEqualTo("Security-Observability");
        assertThat(PostmanCollectionExtension.fileName("&&")).isEqualTo("suite");
    }

    @Test
    void emptyTestIsStillListed() {
        Map<String, Object> folder = PostmanCollectionBuilder.testFolder(
                new PostmanCollectionBuilder.TestRecord("S", "t", "nice name", "FAIL", List.of()));
        assertThat((String) folder.get("description")).contains("Display name: nice name", "Outcome: FAIL",
                "no HTTP calls recorded");
    }
}
