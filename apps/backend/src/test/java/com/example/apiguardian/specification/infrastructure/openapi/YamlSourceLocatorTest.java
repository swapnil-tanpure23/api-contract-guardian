package com.example.apiguardian.specification.infrastructure.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.specification.domain.SourceLocator.SourceIndex;
import org.junit.jupiter.api.Test;

class YamlSourceLocatorTest {

    private final YamlSourceLocator locator = new YamlSourceLocator(ParserLimits.defaults());

    @Test
    void resolvesYamlPointersToLines() {
        String yaml = """
                openapi: 3.0.3
                info:
                  title: t
                  version: "1"
                paths:
                  /a/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                      responses:
                        "200":
                          description: ok
                """;
        SourceIndex index = locator.index(yaml);
        assertThat(index.line("/paths/~1a~1{id}/get")).isEqualTo(7);
        assertThat(index.line("/paths/~1a~1{id}/get/parameters/0")).isEqualTo(9);
        assertThat(index.line("/paths/~1a~1{id}/get/responses/200/description")).isEqualTo(13);
        assertThat(index.line("/paths/~1a~1{id}/get/responses/200/content/application~1json"))
                .as("falls back to nearest existing ancestor").isEqualTo(12);
        assertThat(index.line(null)).isNull();
    }

    @Test
    void resolvesJsonPointersToLines() {
        String json = "{\n  \"openapi\": \"3.1.0\",\n  \"components\": {\n    \"schemas\": {\n      \"P\": {}\n    }\n  }\n}";
        assertThat(locator.index(json).line("/components/schemas/P")).isEqualTo(5);
    }

    @Test
    void malformedInputYieldsEmptyIndexInsteadOfFailing() {
        assertThat(locator.index("a: [unclosed").line("/a")).isNull();
    }
}
