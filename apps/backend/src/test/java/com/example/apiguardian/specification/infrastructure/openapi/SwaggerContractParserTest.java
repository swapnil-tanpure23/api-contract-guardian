package com.example.apiguardian.specification.infrastructure.openapi;

import com.example.apiguardian.support.Fixtures;

import com.example.apiguardian.specification.domain.ValidationIssue;

import static com.example.apiguardian.support.Fixtures.PARSER;
import static com.example.apiguardian.support.Fixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.domain.OperationKey;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.example.apiguardian.specification.domain.SpecificationValidationException;
import org.junit.jupiter.api.Test;

class SwaggerContractParserTest {

    @Test
    void parsesSampleIntoCanonicalOperations() {
        NormalizedContract contract = PARSER.parse(sample("openapi/payments-v1.yaml")).contract();

        assertThat(contract.openApiVersion()).isEqualTo("3.0.3");
        assertThat(contract.operations().keySet()).containsExactly(
                OperationKey.of("/payments", "GET"),
                OperationKey.of("/payments", "POST"),
                OperationKey.of("/payments/{paymentId}", "DELETE"),
                OperationKey.of("/payments/{paymentId}", "GET"));

        SchemaNode request = contract.operations().get(OperationKey.of("/payments", "POST"))
                .requestBody().content().get("application/json").schema();
        assertThat(request.refName()).isEqualTo("PaymentRequest");
        assertThat(request.pointer()).isEqualTo("/components/schemas/PaymentRequest");
        assertThat(request.properties().get("reference").pointer())
                .isEqualTo("/components/schemas/PaymentRequest/properties/reference");
        assertThat(request.required()).containsExactly("amount", "currency");
    }

    @Test
    void formattingKeyOrderAndMetadataDoNotChangeTheCanonicalModel() {
        NormalizedContract yaml = PARSER.parse(sample("openapi/payments-v1.yaml")).contract();
        NormalizedContract json = PARSER.parse(sample("openapi/payments-v1-reformatted.json")).contract();
        assertThat(json).isEqualTo(yaml);
    }

    @Test
    void pathParameterRenameMatchesSameOperation() {
        assertThat(OperationKey.of("/a/{id}/b/", "get")).isEqualTo(OperationKey.of("/a/{other}/b", "GET"));
    }

    @Test
    void rejectsRemoteReferencesWithoutFetchingThem() {
        String spec = """
                openapi: 3.0.3
                info: {title: t, version: '1'}
                paths:
                  /x:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema:
                                $ref: 'http://169.254.169.254/latest/meta-data#/Foo'
                """;
        assertThatThrownBy(() -> PARSER.parse(spec))
                .isInstanceOf(SpecificationValidationException.class)
                .satisfies(e -> assertThat(((SpecificationValidationException) e).issues().getFirst().code())
                        .isEqualTo("SPEC_REMOTE_REF_NOT_ALLOWED"));
    }

    @Test
    void rejectsUnsupportedVersionsAndEmptyAndOversizedDocuments() {
        assertThatThrownBy(() -> PARSER.parse("swagger: '2.0'\ninfo: {title: t, version: '1'}\npaths: {}"))
                .isInstanceOf(SpecificationValidationException.class);
        assertThatThrownBy(() -> PARSER.parse("  "))
                .isInstanceOf(SpecificationValidationException.class)
                .hasMessageContaining("empty");
        SwaggerContractParser tiny = new SwaggerContractParser(new ParserLimits(10, 64, 1000));
        assertThatThrownBy(() -> tiny.parse(sample("openapi/payments-v1.yaml")))
                .isInstanceOf(SpecificationValidationException.class)
                .satisfies(e -> assertThat(((SpecificationValidationException) e).issues().getFirst().code())
                        .isEqualTo("SPEC_TOO_LARGE"));
    }

    @Test
    void reportsDanglingReference() {
        String spec = """
                openapi: 3.0.3
                info: {title: t, version: '1'}
                paths:
                  /x:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema: {$ref: '#/components/schemas/Missing'}
                """;
        assertThatThrownBy(() -> PARSER.parse(spec))
                .satisfies(e -> assertThat(((SpecificationValidationException) e).issues().getFirst().code())
                        .isEqualTo("SPEC_UNRESOLVED_REF"));
    }

    @Test
    void handlesCircularSchemas() {
        String spec = """
                openapi: 3.0.3
                info: {title: t, version: '1'}
                paths:
                  /nodes:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema: {$ref: '#/components/schemas/Node'}
                components:
                  schemas:
                    Node:
                      type: object
                      properties:
                        name: {type: string}
                        children:
                          type: array
                          items: {$ref: '#/components/schemas/Node'}
                """;
        SchemaNode node = PARSER.parse(spec).contract().operations().get(OperationKey.of("/nodes", "GET"))
                .responses().get("200").content().get("application/json").schema();
        SchemaNode child = node.properties().get("children").items();
        assertThat(child.circularRef()).isTrue();
        assertThat(child.refName()).isEqualTo("Node");
    }

    @Test
    void openApi30NullableAndOpenApi31NullTypeNormalizeTheSame() {
        String v30 = """
                openapi: 3.0.3
                info: {title: t, version: '1'}
                paths:
                  /x:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema: {type: string, nullable: true}
                """;
        String v31 = """
                openapi: 3.1.0
                info: {title: t, version: '1'}
                paths:
                  /x:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema: {type: [string, 'null']}
                """;
        SchemaNode a = PARSER.parse(v30).contract().operations().values().iterator().next()
                .responses().get("200").content().get("application/json").schema();
        SchemaNode b = PARSER.parse(v31).contract().operations().values().iterator().next()
                .responses().get("200").content().get("application/json").schema();
        assertThat(a.types()).isEqualTo(b.types()).containsExactly("null", "string");
    }

    @Test
    void wronglyTypedStructureIsRejectedInsteadOfSilentlyDropped() {
        assertThatThrownBy(() -> Fixtures.PARSER.parse("openapi: 3.0.3\ninfo: {title: t, version: '1'}\npaths: [a, b]\n"))
                .isInstanceOf(SpecificationValidationException.class)
                .satisfies(e -> assertThat(((SpecificationValidationException) e).issues())
                        .extracting(ValidationIssue::code).contains("SPEC_INVALID_STRUCTURE"));
    }
}
