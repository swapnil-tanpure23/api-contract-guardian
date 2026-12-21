package com.example.apiguardian.specification.domain;

/** Maps JSON Pointers to 1-based line numbers in the original document text. */
public interface SourceLocator {

    SourceIndex index(String document);

    @FunctionalInterface
    interface SourceIndex {
        /**
         * Line of the element at {@code pointer}; if it does not exist (e.g. a pointer into a resolved
         * reference), the line of its nearest existing ancestor. {@code null} if nothing matches.
         */
        Integer line(String pointer);

        SourceIndex EMPTY = pointer -> null;
    }
}
