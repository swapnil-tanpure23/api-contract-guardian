package com.example.apiguardian.knowledge.domain;

import static com.example.apiguardian.support.Fixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.apiguardian.specification.domain.SourceLocator.SourceIndex;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class KnowledgeDomainTest {

    private final SpecChunker specChunker = new SpecChunker(5_000_000);

    @Test
    void tokenizerSplitsIdentifiersAndDropsNoise() {
        assertThat(Tokenizer.tokens("legacyStatus legacy_status GET /payments/{paymentId} HTTPServer"))
                .contains("legacystatus", "legacy", "status", "get", "payments", "paymentid", "payment", "id",
                        "httpserver", "http", "server")
                .doesNotContain("the", "{", "/");
        assertThat(Tokenizer.tokens("a'); DROP TABLE x; --")).allMatch(t -> t.matches("[a-z0-9]+"));
    }

    @Test
    void hashingEmbedderIsDeterministicNormalizedAndLexicallyMeaningful() {
        HashingEmbedder e = new HashingEmbedder();
        float[] a = e.embed("legacyStatus removed from Payment response");
        assertThat(a).hasSize(HashingEmbedder.DIMENSIONS).containsExactly(e.embed("legacyStatus removed from Payment response"));
        double norm = 0;
        for (float x : a) {
            norm += x * x;
        }
        assertThat(norm).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
        double related = Vectors.cosine(a, e.embed("Payment legacy status field deprecation"));
        double unrelated = Vectors.cosine(a, e.embed("JSON logs retention thirty days"));
        assertThat(related).isGreaterThan(unrelated);
        assertThat(Vectors.cosine(a, new float[3])).isZero();
    }

    @Test
    void rankFusionRewardsAgreementAndWeights() {
        var fused = RankFusion.fuse(List.of(List.of("s"), List.of("k", "x", "s"), List.of("x", "k")),
                List.of(3.0, 1.0, 1.0));
        assertThat(fused).extracting(RankFusion.Ranked::item).containsExactly("s", "k", "x");
    }

    @Test
    void specChunkerEmitsOneChunkPerOperationAndSchemaWithLinesAndIdentity() {
        String doc = sample("openapi/payments-v1.yaml");
        List<Chunk> chunks = specChunker.chunk(doc, pointer -> pointer.length());
        Map<String, Chunk> byKey = chunks.stream().collect(Collectors.toMap(Chunk::key, Function.identity()));
        assertThat(byKey).containsKeys("/paths/~1payments/get", "/paths/~1payments/post",
                "/paths/~1payments~1{paymentId}/get", "/paths/~1payments~1{paymentId}/delete",
                "/components/schemas/Payment", "/components/schemas/PaymentRequest");
        Chunk delete = byKey.get("/paths/~1payments~1{paymentId}/delete");
        assertThat(delete.kind()).isEqualTo(ChunkKind.OPERATION);
        assertThat(delete.operationId()).isEqualTo("cancelPayment");
        assertThat(delete.operationKey()).isEqualTo("DELETE /payments/{p0}");
        assertThat(delete.text()).startsWith("DELETE /payments/{paymentId}").contains("paymentId"); // shared path parameter kept
        assertThat(delete.line()).isEqualTo(delete.pointer().length());
        Chunk payment = byKey.get("/components/schemas/Payment");
        assertThat(payment.schemaName()).isEqualTo("Payment");
        assertThat(payment.text()).contains("legacyStatus");
        assertThat(payment.searchText()).contains("legacystatus").contains("legacy");
    }

    @Test
    void specChunkerSplitsLargeSchemasIntoPropertyGroupsWithinBudget() {
        StringBuilder props = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            props.append("        field").append(i).append(":\n          type: string\n          description: \"")
                    .append("x".repeat(60)).append("\"\n");
        }
        String doc = "openapi: 3.0.3\ninfo: {title: t, version: '1'}\npaths: {}\ncomponents:\n  schemas:\n"
                + "    Big:\n      type: object\n      required: [field0]\n      properties:\n" + props;
        List<Chunk> chunks = specChunker.chunk(doc, SourceIndex.EMPTY);
        assertThat(chunks).hasSizeGreaterThan(2)
                .allMatch(c -> c.text().length() <= SpecChunker.MAX_CHUNK_CHARS)
                .allMatch(c -> c.pointer().equals("/components/schemas/Big"))
                .allMatch(c -> c.text().contains("required"));
        assertThat(chunks).extracting(Chunk::key).doesNotHaveDuplicates();
        assertThat(String.join("", chunks.stream().map(Chunk::text).toList())).contains("field0:", "field119:");
    }

    @Test
    void specChunkerRejectsUnreadableDocuments() {
        assertThatThrownBy(() -> specChunker.chunk("{ not: [valid", SourceIndex.EMPTY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void markdownChunkerSplitsByHeadingKeepsPathAndIgnoresFencedHeadings() {
        String md = """
                # Policy

                Intro text.

                ## Removing fields

                Wait two releases.

                ```
                # not a heading
                ```

                ### Exceptions

                Security fixes.

                ## Enums
                Document values.
                """;
        List<Chunk> chunks = new MarkdownChunker().chunk("Deprecation", md);
        assertThat(chunks).extracting(Chunk::key)
                .containsExactly("Policy", "Policy > Removing fields", "Policy > Removing fields > Exceptions", "Policy > Enums");
        assertThat(chunks.get(1).text()).startsWith("Deprecation — Policy > Removing fields").contains("# not a heading");
        assertThat(chunks.get(1).line()).isEqualTo(5);
    }

    @Test
    void markdownChunkerSplitsLongSectionsAtParagraphs() {
        String paragraph = "word ".repeat(300).strip();
        String md = "## Long\n\n" + String.join("\n\n", List.of(paragraph, paragraph, paragraph, paragraph));
        List<Chunk> chunks = new MarkdownChunker().chunk("Doc", md);
        assertThat(chunks).hasSizeGreaterThan(1).allMatch(c -> c.text().length() <= MarkdownChunker.MAX_CHUNK_CHARS + 40);
        assertThat(chunks).extracting(Chunk::key).doesNotHaveDuplicates();
    }
}
