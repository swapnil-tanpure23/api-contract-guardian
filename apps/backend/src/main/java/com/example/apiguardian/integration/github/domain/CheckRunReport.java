package com.example.apiguardian.integration.github.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders a pull-request check run from deterministic results. Pure function: no I/O.
 *
 * <p>Conclusion policy (fail safely, spec §2): breaking findings, an invalid or removed
 * specification and a failed analysis all conclude {@code failure}; potentially breaking or
 * unclassified findings conclude {@code neutral}; only a completed analysis without those
 * concludes {@code success}. A failure is never reported as "no issues".
 *
 * <p>Everything taken from the contract (paths, property names, values) is untrusted and is
 * rendered inside code spans, so it cannot inject markdown, HTML or {@code @mentions}.
 */
public final class CheckRunReport {

    public enum Outcome { ANALYSIS, SPEC_ADDED, SPEC_REMOVED, SPEC_INVALID, BASE_INVALID }

    /** Analysis state and counts; {@code status} is QUEUED, RUNNING, COMPLETED or FAILED. */
    public record AnalysisView(String status, int breaking, int potentiallyBreaking, int nonBreaking,
                               int informational, int unknown, String errorCode, String errorMessage) {
    }

    public record FindingView(String ruleId, String compatibility, String title, String operation, String location,
                              String baseValue, String headValue, Integer baseLine, Integer headLine,
                              String remediation, String rootCauseKey) {
    }

    /** Consumer impact (ADR 0008); {@code status} is one of ImpactService.Status. */
    public record ImpactView(String status, int registeredConsumers, List<ConsumerImpactView> consumers,
                             int transitiveConsumers, int findingsWithoutKnownConsumers) {
    }

    /** {@code confidence} is CONFIRMED, INFERRED or POSSIBLE. */
    public record ConsumerImpactView(String name, String serviceIdentifier, String confidence, int findings,
                                     int breaking) {
    }

    /**
     * AI stage (ADR 0009). {@code status}: NOT_REQUESTED, PENDING, RUNNING, COMPLETED, FALLBACK or FAILED.
     * {@code byRootCause}: the explanation for each root cause that has one. All text is untrusted model output.
     */
    public record AiView(String status, Map<String, ExplanationView> byRootCause) {
    }

    /** {@code evidenceStatus}: GROUNDED or INSUFFICIENT; {@code generatedBy}: MODEL or TEMPLATE. */
    public record ExplanationView(String summary, String consumerImpact, String evidenceStatus, String generatedBy,
                                  List<String> sources) {
    }

    /**
     * @param ai          AI explanations, or null when the stage is not used
     * @param impact      consumer impact, or null when it could not be computed (reported as unknown)
     * @param blobUrlBase {@code https://github.com/<owner>/<repo>/blob}, or null to omit source links
     */
    public record Input(String checkName, String specPath, String baseSha, String headSha, Outcome outcome,
                        String outcomeDetail, AnalysisView analysis, List<FindingView> findings, String blobUrlBase,
                        String detailsUrl, ImpactView impact, AiView ai) {

        public Input(String checkName, String specPath, String baseSha, String headSha, Outcome outcome,
                     String outcomeDetail, AnalysisView analysis, List<FindingView> findings, String blobUrlBase,
                     String detailsUrl, ImpactView impact) {
            this(checkName, specPath, baseSha, headSha, outcome, outcomeDetail, analysis, findings, blobUrlBase,
                    detailsUrl, impact, null);
        }
    }

    private static final List<String> ORDER = List.of("BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN", "NON_BREAKING",
            "INFORMATIONAL");
    private static final int MAX_GROUPS = 100;
    private static final int MAX_IMPACT_ROWS = 20;

    private CheckRunReport() {
    }

    public static CheckRun render(Input in) {
        String name = in.checkName() + " / " + in.specPath();
        return switch (in.outcome()) {
            case SPEC_ADDED -> completed(in, name, "success", "New API specification",
                    "`" + code(in.specPath()) + "` does not exist on the base branch, so there is no previous contract "
                            + "to compare against. Future changes to it will be analyzed.", "");
            case SPEC_REMOVED -> completed(in, name, "failure", "API specification removed",
                    "`" + code(in.specPath()) + "` exists on the base branch but not in this pull request. Removing a "
                            + "published contract removes every operation it defines.\n\n"
                            + "If the file was moved, update the specification path registered in API Contract Guardian.", "");
            case SPEC_INVALID -> completed(in, name, "failure", "API specification is invalid",
                    "The specification in this pull request could not be parsed or failed validation, so its "
                            + "compatibility cannot be assessed.\n\n" + quote(in.outcomeDetail()), "");
            case BASE_INVALID -> completed(in, name, "neutral", "Base specification is invalid",
                    "The specification on the base branch could not be parsed, so there is nothing reliable to "
                            + "compare against. The head version is valid.\n\n" + quote(in.outcomeDetail()), "");
            case ANALYSIS -> analysis(in, name);
        };
    }

    private static CheckRun analysis(Input in, String name) {
        AnalysisView a = in.analysis();
        switch (a.status()) {
            case "QUEUED", "RUNNING" -> {
                return new CheckRun(name, in.headSha(), "in_progress", null, "Analyzing contract changes",
                        "Comparing `" + code(in.specPath()) + "` between " + shortSha(in.baseSha()) + " and "
                                + shortSha(in.headSha()) + ".", null, in.detailsUrl());
            }
            case "FAILED" -> {
                return completed(in, name, "failure", "Contract analysis failed",
                        "The analysis could not be completed (`" + code(a.errorCode()) + "`). This check fails "
                                + "safely: a failed analysis is never reported as \"no issues\".\n\n"
                                + quote(a.errorMessage()) + "\n\nAn operator can re-run it from the dashboard or with "
                                + "`POST /api/v1/analyses/{id}/reprocess`.", "");
            }
            default -> {
                // COMPLETED / PARTIALLY_COMPLETED
            }
        }
        String conclusion = a.breaking() > 0 ? "failure"
                : a.potentiallyBreaking() > 0 || a.unknown() > 0 ? "neutral" : "success";
        int total = a.breaking() + a.potentiallyBreaking() + a.nonBreaking() + a.informational() + a.unknown();
        String title;
        if (total == 0) {
            title = "No contract changes";
        } else if (a.breaking() > 0) {
            title = plural(a.breaking(), "breaking change") + " (" + plural(total, "finding") + ")";
        } else if (a.potentiallyBreaking() + a.unknown() > 0) {
            title = plural(a.potentiallyBreaking() + a.unknown(), "change") + " need review (" + plural(total, "finding") + ")";
        } else {
            title = "Backward compatible (" + plural(total, "finding") + ")";
        }

        String summary = """
                | Breaking | Potentially breaking | Unknown | Non-breaking | Informational |
                |---:|---:|---:|---:|---:|
                | %d | %d | %d | %d | %d |
                """.formatted(a.breaking(), a.potentiallyBreaking(), a.unknown(), a.nonBreaking(), a.informational());
        if (total > 0) {
            summary += "\n" + impactText(in);
            String ai = aiText(in);
            if (!ai.isEmpty()) {
                summary += "\n" + ai;
            }
        }
        if (in.detailsUrl() != null) {
            summary += "\n[Open the full analysis](" + in.detailsUrl() + ")\n";
        }
        return completed(in, name, conclusion, title, summary, findingsText(in));
    }

    /** One line on the AI stage: it is advisory and never changes the result above. */
    static String aiText(Input in) {
        AiView ai = in.ai();
        if (ai == null || "NOT_REQUESTED".equals(ai.status())) {
            return "";
        }
        String line = switch (ai.status()) {
            case "PENDING", "RUNNING" -> "AI explanations are being generated; this check will update.";
            case "FAILED" -> "AI explanations are unavailable for this analysis. The findings above are complete "
                    + "without them.";
            default -> {
                long grounded = ai.byRootCause().values().stream()
                        .filter(e -> "GROUNDED".equals(e.evidenceStatus())).count();
                long insufficient = ai.byRootCause().size() - grounded;
                String text = plural((int) grounded, "explanation") + (grounded == 1 ? " cites" : " cite")
                        + " indexed specifications or policies";
                if (insufficient > 0) {
                    text += "; " + insufficient + " could not be grounded in indexed evidence";
                }
                if ("FALLBACK".equals(ai.status())) {
                    text += ". The AI model was unavailable, so these were built from the findings alone";
                }
                yield text + ".";
            }
        };
        return "#### AI explanations\n" + line + " AI text is advisory and never changes the result above.\n";
    }

    /** Never claims "no consumers affected" unless consumers are registered; unknown stays unknown. */
    static String impactText(Input in) {
        ImpactView impact = in.impact();
        StringBuilder sb = new StringBuilder("#### Consumer impact\n");
        if (impact == null) {
            return sb.append("Consumer impact could not be determined for this analysis.\n").toString();
        }
        switch (impact.status()) {
            case "NO_CONSUMERS_REGISTERED" -> {
                return sb.append("**Unknown.** No consumers are registered for this API, so affected consumers "
                        + "cannot be determined. Register consumers and their dependencies in API Contract "
                        + "Guardian to see who these changes affect.\n").toString();
            }
            case "NO_RELEVANT_FINDINGS" -> {
                return sb.append("No change in this analysis can break an existing consumer.\n").toString();
            }
            case "NO_KNOWN_IMPACT" -> {
                return sb.append("No registered consumer (").append(impact.registeredConsumers())
                        .append(" in total) uses the changed operations or fields. Consumers that are not "
                                + "registered are unknown.\n").toString();
            }
            default -> {
                // IMPACT_FOUND
            }
        }
        sb.append("| Consumer | Evidence | Matching changes | Breaking |\n|---|---|---:|---:|\n");
        int rows = 0;
        for (ConsumerImpactView c : impact.consumers()) {
            if (rows++ == MAX_IMPACT_ROWS) {
                break;
            }
            sb.append("| ").append(cell(c.name())).append(" (`").append(code(c.serviceIdentifier())).append("`) | ")
                    .append(confidenceLabel(c.confidence())).append(" | ").append(c.findings()).append(" | ")
                    .append(c.breaking()).append(" |\n");
        }
        if (impact.consumers().size() > MAX_IMPACT_ROWS) {
            sb.append("\n_").append(impact.consumers().size() - MAX_IMPACT_ROWS).append(" more affected consumer(s)._\n");
        }
        if (impact.transitiveConsumers() > 0) {
            sb.append("\n").append(plural(impact.transitiveConsumers(), "more consumer"))
                    .append(" may be affected transitively, through the APIs of the consumers above.\n");
        }
        if (impact.findingsWithoutKnownConsumers() > 0) {
            sb.append("\n").append(plural(impact.findingsWithoutKnownConsumers(), "change"))
                    .append(" did not match any registered dependency; their consumers are unknown.\n");
        }
        return sb.toString();
    }

    private static String confidenceLabel(String confidence) {
        return switch (confidence) {
            case "CONFIRMED" -> "Confirmed";
            case "INFERRED" -> "Inferred (consumer spec)";
            default -> "Possible (uses the API)";
        };
    }

    /** Untrusted text inside a table cell. */
    private static String cell(String value) {
        return code(value).replace("|", "\\|").replace("<", "&lt;").replace("[", "\\[");
    }

    private static String findingsText(Input in) {
        Map<String, List<FindingView>> groups = new LinkedHashMap<>();
        in.findings().stream()
                .sorted(Comparator.comparingInt((FindingView f) -> rank(f.compatibility())))
                .forEach(f -> groups.computeIfAbsent(f.rootCauseKey(), k -> new ArrayList<>()).add(f));

        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (List<FindingView> group : groups.values()) {
            if (shown == MAX_GROUPS) {
                break;
            }
            StringBuilder entry = new StringBuilder();
            FindingView f = group.getFirst();
            entry.append("### ").append(label(f.compatibility())).append(" · ").append(f.ruleId()).append(" · ")
                    .append(f.title()).append('\n');
            entry.append("- **Where:** `").append(code(f.location())).append("`\n");
            entry.append("- **Operations:** ");
            entry.append(String.join(", ", group.stream().map(g -> "`" + code(g.operation()) + "`").distinct().toList()));
            entry.append('\n');
            if (f.baseValue() != null || f.headValue() != null) {
                entry.append("- **Change:** `").append(code(orDash(f.baseValue()))).append("` → `")
                        .append(code(orDash(f.headValue()))).append("`\n");
            }
            String source = sourceLinks(in, f);
            if (!source.isEmpty()) {
                entry.append("- **Source:** ").append(source).append('\n');
            }
            if (f.remediation() != null && !f.remediation().isBlank()) {
                entry.append("- **Recommended action:** ").append(f.remediation()).append('\n');
            }
            ExplanationView explanation = in.ai() == null ? null : in.ai().byRootCause().get(f.rootCauseKey());
            if (explanation != null) {
                entry.append(explanationText(explanation));
            }
            entry.append('\n');
            if (sb.length() + entry.length() > CheckRun.MAX_TEXT - 400) {
                break;
            }
            sb.append(entry);
            shown++;
        }
        if (shown < groups.size()) {
            sb.append("_").append(groups.size() - shown).append(" more change(s) not shown")
                    .append(in.detailsUrl() != null ? "; see the full analysis" : "").append("._\n");
        }
        return sb.toString();
    }

    private static String explanationText(ExplanationView e) {
        String label = "TEMPLATE".equals(e.generatedBy()) ? "Explanation (from the finding)" : "AI explanation";
        StringBuilder sb = new StringBuilder("- **").append(label).append(":** ").append(plain(e.summary(), 600));
        if (e.consumerImpact() != null && !e.consumerImpact().isBlank()) {
            sb.append(" ").append(plain(e.consumerImpact(), 600));
        }
        sb.append('\n');
        if ("GROUNDED".equals(e.evidenceStatus()) && !e.sources().isEmpty()) {
            sb.append("  - Evidence: ").append(String.join("; ", e.sources().stream().limit(4)
                    .map(x -> "`" + code(x) + "`").toList())).append('\n');
        } else {
            sb.append("  - Evidence: _no indexed documentation describes this element; only the finding itself "
                    + "supports this explanation._\n");
        }
        return sb.toString();
    }

    /**
     * Untrusted prose (model output) as inert Markdown: one line, no links, images, HTML, headings or
     * mentions. Markdown punctuation is escaped rather than removed so the text still reads naturally.
     */
    static String plain(String value, int max) {
        if (value == null) {
            return "";
        }
        String clean = value.replaceAll("[\\r\\n\\t]+", " ").strip();
        if (clean.length() > max) {
            clean = clean.substring(0, max) + "…";
        }
        StringBuilder sb = new StringBuilder(clean.length() + 16);
        for (char ch : clean.toCharArray()) {
            switch (ch) {
                case '\\', '`', '*', '_', '[', ']', '(', ')', '#', '|', '!', '~' -> sb.append('\\').append(ch);
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '@' -> sb.append("@\u200b");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String sourceLinks(Input in, FindingView f) {
        List<String> links = new ArrayList<>();
        if (f.headLine() != null) {
            links.add(link(in, in.headSha(), f.headLine(), "head line " + f.headLine()));
        }
        if (f.baseLine() != null) {
            links.add(link(in, in.baseSha(), f.baseLine(), "base line " + f.baseLine()));
        }
        return String.join(" · ", links);
    }

    private static String link(Input in, String sha, int line, String text) {
        if (in.blobUrlBase() == null || sha == null) {
            return text;
        }
        String path = in.specPath().replace(" ", "%20").replace(")", "%29");
        return "[" + text + "](" + in.blobUrlBase() + "/" + sha + "/" + path + "#L" + line + ")";
    }

    private static CheckRun completed(Input in, String name, String conclusion, String title, String summary, String text) {
        return new CheckRun(name, in.headSha(), "completed", conclusion, title, summary,
                text.length() > CheckRun.MAX_TEXT ? text.substring(0, CheckRun.MAX_TEXT) : text, in.detailsUrl());
    }

    private static int rank(String compatibility) {
        int i = ORDER.indexOf(compatibility);
        return i < 0 ? ORDER.size() : i;
    }

    private static String label(String compatibility) {
        return switch (compatibility) {
            case "BREAKING" -> "Breaking";
            case "POTENTIALLY_BREAKING" -> "Potentially breaking";
            case "NON_BREAKING" -> "Non-breaking";
            case "INFORMATIONAL" -> "Informational";
            default -> "Unknown";
        };
    }

    /** Untrusted text inside a code span: no backticks or line breaks, bounded length. */
    static String code(String value) {
        if (value == null) {
            return "";
        }
        String clean = value.replace('`', '\'').replaceAll("[\\r\\n]+", " ");
        return clean.length() > 200 ? clean.substring(0, 200) + "…" : clean;
    }

    /** Untrusted multi-line text as a fenced block. */
    private static String quote(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String clean = value.replace("```", "'''");
        return "```text\n" + (clean.length() > 2000 ? clean.substring(0, 2000) + "…" : clean) + "\n```";
    }

    private static String orDash(String value) {
        return value == null ? "—" : value;
    }

    private static String shortSha(String sha) {
        return sha == null ? "?" : "`" + code(sha.length() > 7 ? sha.substring(0, 7) : sha) + "`";
    }

    private static String plural(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }
}
