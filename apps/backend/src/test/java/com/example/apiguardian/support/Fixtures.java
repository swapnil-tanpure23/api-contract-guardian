package com.example.apiguardian.support;

import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.infrastructure.openapi.ParserLimits;
import com.example.apiguardian.specification.infrastructure.openapi.SwaggerContractParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

public final class Fixtures {

    public static final SwaggerContractParser PARSER = new SwaggerContractParser(ParserLimits.defaults());

    private Fixtures() {
    }

    /** Reads a file from the repo-level {@code samples/} folder (copied onto the test classpath). */
    public static String sample(String relativePath) {
        try (InputStream in = Fixtures.class.getResourceAsStream("/samples/" + relativePath)) {
            if (in == null) {
                throw new IllegalArgumentException("Missing fixture samples/" + relativePath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static NormalizedContract contract(String yaml) {
        return PARSER.parse(yaml).contract();
    }

    public static NormalizedContract sampleContract(String relativePath) {
        return contract(sample(relativePath));
    }
}
