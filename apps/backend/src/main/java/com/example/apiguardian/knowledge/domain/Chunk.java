package com.example.apiguardian.knowledge.domain;

import java.util.Objects;

/**
 * One semantic chunk, before storage.
 *
 * @param key           stable identity inside its source: a JSON Pointer (plus {@code #partN} when a large
 *                      schema is split) or a document section path
 * @param pointer       JSON Pointer of the entity in the specification; null for documents
 * @param operationKey  normalized operation identity ({@code GET /payments/{p0}}) for operation chunks
 * @param text          the content sent as context, already bounded
 */
public record Chunk(ChunkKind kind, String key, String pointer, String httpMethod, String operationPath,
                    String operationKey, String operationId, String schemaName, String section, Integer line,
                    String text) {

    public Chunk {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(text, "text");
    }

    /** Text indexed for keyword search: identifiers and names first, then the body. */
    public String searchText() {
        StringBuilder sb = new StringBuilder();
        for (String s : new String[] {httpMethod, operationPath, operationId, schemaName, section}) {
            if (s != null) {
                sb.append(s).append(' ');
            }
        }
        return Tokenizer.normalizedText(sb.append(text).toString());
    }
}
