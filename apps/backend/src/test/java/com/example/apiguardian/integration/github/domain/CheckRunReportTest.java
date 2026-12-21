package com.example.apiguardian.integration.github.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.integration.github.domain.CheckRunReport.AnalysisView;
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
                "https://github.com/acme/pay/blob", "https://dash/analyses/1");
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
}
