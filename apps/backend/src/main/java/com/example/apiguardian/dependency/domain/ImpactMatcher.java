package com.example.apiguardian.dependency.domain;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Decides deterministically whether a finding affects a consumer through one dependency.
 * Rules: docs/adr/0008-consumer-impact-analysis.md (decision 4).
 */
public final class ImpactMatcher {

    /** Why a dependency matched, for the evidence trail. */
    public record Match(Confidence confidence, String reason) {
    }

    /** {@code response 404}: a status code as a whole; adding or removing one reaches every caller. */
    private static final Pattern STATUS_LEVEL = Pattern.compile("response [0-9A-Za-z]+");
    private static final String BOUNDARY = ".[< ";

    private ImpactMatcher() {
    }

    public static Optional<Match> match(Dependency d, FindingRef f) {
        return switch (d.scope()) {
            case API -> Optional.of(new Match(Confidence.POSSIBLE, "depends on the whole API"));
            case OPERATION -> operation(d, f);
            case SCHEMA -> schema(d, f);
        };
    }

    private static Optional<Match> operation(Dependency d, FindingRef f) {
        Confidence c = confidence(d);
        if (f.global()) {
            return Optional.of(new Match(c, "API-wide change; calls " + d.operationDisplay()));
        }
        if (f.operationKey().filter(d.operation()::equals).isEmpty()) {
            return Optional.empty();
        }
        String calls = "calls " + d.operationDisplay();
        boolean fieldPrecise = !d.fields().isEmpty() || !d.openFields().isEmpty();
        String location = f.location() == null ? "" : f.location();
        if (!fieldPrecise || !"RESPONSE".equals(f.direction()) || location.isEmpty()
                || STATUS_LEVEL.matcher(location).matches()) {
            return Optional.of(new Match(c, calls));
        }
        for (String field : d.fields()) {
            if (field.equals(location)) {
                return Optional.of(new Match(c, calls + " and reads " + field));
            }
            if (isAncestor(location, field)) {
                return Optional.of(new Match(c, calls + " and reads " + field + ", inside the changed " + location));
            }
        }
        for (String open : d.openFields()) {
            if (open.equals(location) || isAncestor(open, location)) {
                return Optional.of(new Match(c, calls + " and reads all of " + open));
            }
        }
        return Optional.empty();
    }

    private static Optional<Match> schema(Dependency d, FindingRef f) {
        String target = d.schemaPointer();
        for (String pointer : new String[] {f.basePointer(), f.headPointer()}) {
            if (SchemaPointers.within(pointer, target) || SchemaPointers.within(target, pointer)) {
                return Optional.of(new Match(confidence(d), "uses " + SchemaPointers.display(target)));
            }
        }
        return Optional.empty();
    }

    private static Confidence confidence(Dependency d) {
        return d.verification() == VerificationStatus.CONFIRMED ? Confidence.CONFIRMED : Confidence.INFERRED;
    }

    /** True when {@code descendant} lies under {@code ancestor} in the engine's location syntax. */
    static boolean isAncestor(String ancestor, String descendant) {
        return descendant.length() > ancestor.length() && descendant.startsWith(ancestor)
                && BOUNDARY.indexOf(descendant.charAt(ancestor.length())) >= 0;
    }
}
