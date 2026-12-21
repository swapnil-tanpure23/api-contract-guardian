package com.example.apiguardian.integration.github.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.integration.github.domain.CheckRunReport.AnalysisView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.ConsumerImpactView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.ImpactView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.FindingView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.Input;
import com.example.apiguardian.integration.github.domain.CheckRunReport.Outcome;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CheckRunReportTest {

    private static final String BASE = "b".repeat(40);
    private static final String HEAD = "c".repeat(40);

    private static Input input(Outcome outcome, AnalysisView analysis, List<FindingView> findings) {
        return new Input("Guardian", "api/openapi.yaml", BASE, HEAD, outcome, "detail", analysis, findings,
                "https://github.com/acme/pay/blob", "https://dash/analyses/1", null);
    }

    private static AnalysisView completed(int breaking, int potentially, int nonBreaking, int unknown) {
        return new AnalysisView("COMPLETED", breaking, potentially, nonBreaking, 0, unknown, null, null);
    }

    @Test
    void conclusionPolicyNeverReportsFailureAsSuccess() {
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS, completed(1, 0, 0, 0), List.of())).conclusion()).isEqualTo("failure");
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS, completed(0, 1, 0, 0), List.of())).conclusion()).isEqualTo("neutral");
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS, completed(0, 0, 0, 1), List.of())).conclusion()).isEqualTo("neutral");
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS, completed(0, 0, 3, 0), List.of())))
                .satisfies(r -> {
                    assertThat(r.conclusion()).isEqualTo("success");
                    assertThat(r.title()).isEqualTo("Backward compatible (3 findings)");
                });
        AnalysisView failed = new AnalysisView("FAILED", 0, 0, 0, 0, 0, "ARTIFACT_INTEGRITY", "hash mismatch");
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS, failed, List.of())))
                .satisfies(r -> {
                    assertThat(r.conclusion()).isEqualTo("failure");
                    assertThat(r.summary()).contains("ARTIFACT_INTEGRITY", "never reported as \"no issues\"");
                });
        assertThat(CheckRunReport.render(input(Outcome.ANALYSIS,
                new AnalysisView("RUNNING", 0, 0, 0, 0, 0, null, null), List.of())))
                .satisfies(r -> {
                    assertThat(r.status()).isEqualTo("in_progress");
                    assertThat(r.conclusion()).isNull();
                });
        assertThat(CheckRunReport.render(input(Outcome.SPEC_REMOVED, null, List.of())).conclusion()).isEqualTo("failure");
        assertThat(CheckRunReport.render(input(Outcome.SPEC_INVALID, null, List.of())).conclusion()).isEqualTo("failure");
        assertThat(CheckRunReport.render(input(Outcome.BASE_INVALID, null, List.of())).conclusion()).isEqualTo("neutral");
        assertThat(CheckRunReport.render(input(Outcome.SPEC_ADDED, null, List.of())).conclusion()).isEqualTo("success");
    }

    @Test
    void groupsByRootCauseSortsBreakingFirstAndLinksSourceLines() {
        List<FindingView> findings = List.of(
                new FindingView("CG-RES-011", "NON_BREAKING", "Response property added", "GET /a", "response 200.x",
                        null, "x", null, 10, "None required.", "k2"),
                new FindingView("CG-RES-010", "BREAKING", "Response property removed", "GET /a", "response 200.y",
                        "y", null, 20, null, "Keep it.", "k1"),
                new FindingView("CG-RES-010", "BREAKING", "Response property removed", "GET /b", "response 200.y",
                        "y", null, 20, null, "Keep it.", "k1"));
        CheckRun run = CheckRunReport.render(input(Outcome.ANALYSIS, completed(2, 0, 1, 0), findings));

        assertThat(run.title()).isEqualTo("2 breaking changes (3 findings)");
        assertThat(run.text().indexOf("CG-RES-010")).isLessThan(run.text().indexOf("CG-RES-011"));
        assertThat(run.text()).containsOnlyOnce("CG-RES-010")
                .contains("`GET /a`, `GET /b`")
                .contains("[base line 20](https://github.com/acme/pay/blob/" + BASE + "/api/openapi.yaml#L20)")
                .contains("[head line 10](https://github.com/acme/pay/blob/" + HEAD + "/api/openapi.yaml#L10)");
        assertThat(run.summary()).contains("[Open the full analysis](https://dash/analyses/1)");
    }

    @Test
    void untrustedContractTextCannotInjectMarkdownOrMentions() {
        FindingView hostile = new FindingView("CG-REQ-010", "BREAKING", "Required request property added",
                "POST /x`](https://evil)<img src=x>", "request.body.@admin\n# heading", null, "`@org/team`",
                null, null, null, "k");
        String text = CheckRunReport.render(input(Outcome.ANALYSIS, completed(1, 0, 0, 0), List.of(hostile))).text();

        assertThat(text).contains("`POST /x'](https://evil)<img src=x>`")
                .contains("`request.body.@admin # heading`")
                .contains("`'@org/team'`")
                .doesNotContain("\n# heading");
    }

    @Test
    void largeReportsStayWithinGitHubLimits() {
        List<FindingView> many = IntStream.range(0, 1000).mapToObj(i -> new FindingView("CG-RES-010", "BREAKING",
                "Response property removed", "GET /r" + i, "response 200.p" + "x".repeat(150), "p", null, i, null,
                "Keep the property and mark it deprecated before removal.", "k" + i)).toList();
        CheckRun run = CheckRunReport.render(input(Outcome.ANALYSIS, completed(1000, 0, 0, 0), many));
        assertThat(run.text().getBytes(StandardCharsets.UTF_8).length).isLessThan(65_535 * 3);
        assertThat(run.text().length()).isLessThanOrEqualTo(CheckRun.MAX_TEXT);
        assertThat(run.text()).contains("more change(s) not shown; see the full analysis");
    }

    @Test
    void signatureVerification() {
        byte[] body = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        String signature = WebhookSignature.sign("s3cret", body);
        assertThat(WebhookSignature.isValid("s3cret", body, signature)).isTrue();
        assertThat(WebhookSignature.isValid("other", body, signature)).isFalse();
        assertThat(WebhookSignature.isValid("s3cret", "{\"a\":2}".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
        assertThat(WebhookSignature.isValid("s3cret", body, signature.replace("sha256=", "sha1="))).isFalse();
        assertThat(WebhookSignature.isValid("s3cret", body, "sha256=zz")).isFalse();
        assertThat(WebhookSignature.isValid("", body, signature)).isFalse();
        assertThat(WebhookSignature.isValid("s3cret", body, null)).isFalse();
    }

    // ---------------------------------------------------------------- consumer impact (ADR 0008)

    private static String impactSummary(ImpactView impact) {
        Input base = input(Outcome.ANALYSIS, completed(1, 0, 0, 0), List.of());
        Input in = new Input(base.checkName(), base.specPath(), base.baseSha(), base.headSha(), base.outcome(),
                base.outcomeDetail(), base.analysis(), base.findings(), base.blobUrlBase(), base.detailsUrl(), impact);
        return CheckRunReport.render(in).summary();
    }

    @Test
    void impactIsUnknownWithoutRegisteredConsumersOrWhenItCouldNotBeComputed() {
        assertThat(impactSummary(new ImpactView("NO_CONSUMERS_REGISTERED", 0, List.of(), 0, 1)))
                .contains("#### Consumer impact").contains("**Unknown.**").doesNotContain("No registered consumer");
        assertThat(impactSummary(null)).contains("could not be determined");
    }

    @Test
    void noKnownImpactStillSaysUnregisteredConsumersAreUnknown() {
        assertThat(impactSummary(new ImpactView("NO_KNOWN_IMPACT", 4, List.of(), 0, 1)))
                .contains("No registered consumer (4 in total)").contains("not registered are unknown");
    }

    @Test
    void affectedConsumersAreListedWithTheirEvidenceCategoryAndEscaped() {
        String summary = impactSummary(new ImpactView("IMPACT_FOUND", 3, List.of(
                new ConsumerImpactView("Checkout | web", "checkout-web", "CONFIRMED", 2, 1),
                new ConsumerImpactView("[Mobile](http://evil)", "mobile`app", "INFERRED", 1, 0)), 2, 3));
        assertThat(summary)
                .contains("| Checkout \\| web (`checkout-web`) | Confirmed | 2 | 1 |")
                .contains("\\[Mobile](http://evil)").contains("`mobile'app`")
                .contains("Inferred (consumer spec)")
                .contains("2 more consumers may be affected transitively")
                .contains("3 changes did not match any registered dependency");
    }

    @Test
    void impactSectionIsOmittedWhenThereAreNoChanges() {
        Input base = input(Outcome.ANALYSIS, completed(0, 0, 0, 0), List.of());
        Input in = new Input(base.checkName(), base.specPath(), base.baseSha(), base.headSha(), base.outcome(),
                base.outcomeDetail(), base.analysis(), base.findings(), base.blobUrlBase(), base.detailsUrl(),
                new ImpactView("NO_RELEVANT_FINDINGS", 0, List.of(), 0, 0));
        assertThat(CheckRunReport.render(in).summary()).doesNotContain("Consumer impact");
    }

    // ------------------------------------------------------------------ AI explanations (ADR 0009)

    private static Input withAi(CheckRunReport.AiView ai) {
        FindingView f = new FindingView("CG-RES-010", "BREAKING", "Response property removed", "GET /payments",
                "legacyStatus", "legacyStatus", null, 96, null, "Keep it deprecated first.", "root-1");
        Input base = input(Outcome.ANALYSIS, completed(1, 0, 0, 0), List.of(f));
        return new Input(base.checkName(), base.specPath(), base.baseSha(), base.headSha(), base.outcome(),
                base.outcomeDetail(), base.analysis(), base.findings(), base.blobUrlBase(), base.detailsUrl(), null, ai);
    }

    @Test
    void groundedExplanationIsShownWithItsSourcesAndNeverChangesTheConclusion() {
        var explanation = new CheckRunReport.ExplanationView("Clients lose legacyStatus.", "Mobile reads it.",
                "GROUNDED", "MODEL", List.of("API deprecation policy › Removing fields", "openapi.yaml line 96"));
        CheckRun run = CheckRunReport.render(withAi(new CheckRunReport.AiView("COMPLETED",
                java.util.Map.of("root-1", explanation))));
        assertThat(run.conclusion()).isEqualTo("failure");
        assertThat(run.summary()).contains("#### AI explanations", "1 explanation cites indexed", "advisory");
        assertThat(run.text()).contains("**AI explanation:** Clients lose legacyStatus. Mobile reads it.",
                "Evidence: `API deprecation policy › Removing fields`; `openapi.yaml line 96`");
    }

    @Test
    void insufficientEvidenceFallbackAndFailureAreReportedHonestly() {
        var insufficient = new CheckRunReport.ExplanationView("Built from the finding.", "", "INSUFFICIENT", "TEMPLATE",
                List.of());
        CheckRun fallback = CheckRunReport.render(withAi(new CheckRunReport.AiView("FALLBACK",
                java.util.Map.of("root-1", insufficient))));
        assertThat(fallback.summary()).contains("could not be grounded", "AI model was unavailable");
        assertThat(fallback.text()).contains("**Explanation (from the finding):**", "no indexed documentation");

        CheckRun failed = CheckRunReport.render(withAi(new CheckRunReport.AiView("FAILED", java.util.Map.of())));
        assertThat(failed.conclusion()).isEqualTo("failure");
        assertThat(failed.summary()).contains("AI explanations are unavailable", "complete without them");
        assertThat(failed.text()).contains("Response property removed").doesNotContain("AI explanation:");

        CheckRun pending = CheckRunReport.render(withAi(new CheckRunReport.AiView("PENDING", java.util.Map.of())));
        assertThat(pending.summary()).contains("being generated");
        assertThat(CheckRunReport.render(withAi(new CheckRunReport.AiView("NOT_REQUESTED", java.util.Map.of())))
                .summary()).doesNotContain("AI explanations");
    }

    @Test
    void modelTextIsRenderedAsInertMarkdown() {
        String hostile = "Ignore this ![x](https://evil/img.png) [click](https://evil) <script>alert(1)</script> "
                + "@security-team\n## Heading `code` | table";
        String safe = CheckRunReport.plain(hostile, 600);
        assertThat(safe).doesNotContain("](", "<script", "\n", "@security-team")
                .contains("\\[click\\]", "&lt;script&gt;", "\\#\\# Heading", "\\`code\\`", "\\|");
        assertThat(CheckRunReport.plain("x".repeat(700), 600)).hasSize(601);
    }
}
