package com.example.apiguardian.testing.domain;

import java.util.List;

/** Generated tests of one analysis, plus what could not be covered and why. */
public record TestSuite(String generator, List<TestDefinition> tests, List<Gap> notCovered) {

    public record Gap(String operation, String reason) {
    }
}
