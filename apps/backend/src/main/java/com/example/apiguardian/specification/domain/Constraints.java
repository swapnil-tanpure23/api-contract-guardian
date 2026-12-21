package com.example.apiguardian.specification.domain;

import java.math.BigDecimal;

/**
 * Value constraints of a schema. {@code null} means "not constrained".
 * Numeric bounds are normalized ({@code stripTrailingZeros}) so {@code 1.0} equals {@code 1}.
 */
public record Constraints(
        Bound minimum,
        Bound maximum,
        Integer minLength,
        Integer maxLength,
        String pattern,
        Integer minItems,
        Integer maxItems,
        Boolean uniqueItems,
        Integer minProperties,
        Integer maxProperties) {

    public static final Constraints NONE = new Constraints(null, null, null, null, null, null, null, null, null, null);

    /** A numeric bound; {@code exclusive} covers 3.0 boolean and 3.1 numeric exclusive forms. */
    public record Bound(BigDecimal value, boolean exclusive) {

        public Bound {
            value = value.stripTrailingZeros();
        }

        public static Bound of(BigDecimal value, boolean exclusive) {
            return value == null ? null : new Bound(value, exclusive);
        }

        /** True if this lower bound admits strictly fewer values than {@code other}. */
        public boolean isTighterLowerThan(Bound other) {
            int cmp = value.compareTo(other.value);
            return cmp > 0 || (cmp == 0 && exclusive && !other.exclusive);
        }

        /** True if this upper bound admits strictly fewer values than {@code other}. */
        public boolean isTighterUpperThan(Bound other) {
            int cmp = value.compareTo(other.value);
            return cmp < 0 || (cmp == 0 && exclusive && !other.exclusive);
        }

        @Override
        public String toString() {
            return (exclusive ? "exclusive " : "") + value.toPlainString();
        }
    }
}
