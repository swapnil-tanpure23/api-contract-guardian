package com.example.apiguardian.dependency.domain;

import java.util.ArrayList;
import java.util.List;

/** Converts between {@code Schema.prop.sub} references and component JSON Pointers. */
public final class SchemaPointers {

    private static final String PREFIX = "/components/schemas/";

    private SchemaPointers() {
    }

    /** {@code ("Payment", ["legacyStatus"])} → {@code /components/schemas/Payment/properties/legacyStatus}. */
    public static String pointer(String schemaName, List<String> propertyPath) {
        StringBuilder sb = new StringBuilder(PREFIX).append(escape(schemaName));
        for (String p : propertyPath == null ? List.<String>of() : propertyPath) {
            sb.append("/properties/").append(escape(p));
        }
        return sb.toString();
    }

    /** The reverse, for display: {@code Payment.legacyStatus}. */
    public static String display(String pointer) {
        if (pointer == null || !pointer.startsWith(PREFIX)) {
            return pointer;
        }
        String[] parts = pointer.substring(PREFIX.length()).split("/");
        List<String> out = new ArrayList<>();
        out.add(unescape(parts[0]));
        for (int i = 1; i + 1 < parts.length; i += 2) {
            if (parts[i].equals("properties")) {
                out.add(unescape(parts[i + 1]));
            }
        }
        return String.join(".", out);
    }

    /** True when {@code pointer} is {@code ancestor} or inside it (JSON Pointer segment boundary). */
    public static boolean within(String pointer, String ancestor) {
        return pointer != null && ancestor != null
                && (pointer.equals(ancestor) || pointer.startsWith(ancestor + "/"));
    }

    private static String escape(String s) {
        return s.replace("~", "~0").replace("/", "~1");
    }

    private static String unescape(String s) {
        return s.replace("~1", "/").replace("~0", "~");
    }
}
