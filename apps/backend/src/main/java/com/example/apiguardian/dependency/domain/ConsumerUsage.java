package com.example.apiguardian.dependency.domain;

import com.example.apiguardian.specification.domain.Header;
import com.example.apiguardian.specification.domain.MediaType;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.domain.Operation;
import com.example.apiguardian.specification.domain.OperationKey;
import com.example.apiguardian.specification.domain.Response;
import com.example.apiguardian.specification.domain.SchemaNode;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What a consumer's copy of a provider API says it uses: per operation, the response field
 * locations it declares, written exactly as the diff engine writes finding locations.
 */
public final class ConsumerUsage {

    /** Locations above this are rejected: a consumer copy is a subset, not an unbounded document. */
    public static final int MAX_FIELDS = 20_000;
    private static final int MAX_DEPTH = 32;

    public record OperationUsage(String display, SortedSet<String> fields, SortedSet<String> openFields) {
    }

    private ConsumerUsage() {
    }

    public static Map<OperationKey, OperationUsage> extract(NormalizedContract contract) {
        Map<OperationKey, OperationUsage> result = new TreeMap<>();
        int[] budget = {MAX_FIELDS};
        for (Map.Entry<OperationKey, Operation> e : contract.operations().entrySet()) {
            SortedSet<String> fields = new TreeSet<>();
            SortedSet<String> open = new TreeSet<>();
            for (Map.Entry<String, Response> r : e.getValue().responses().entrySet()) {
                // Same key the diff engine uses, so locations compare as plain strings.
                Response response = r.getValue();
                String location = "response " + r.getKey();
                add(fields, location, budget);
                for (Map.Entry<String, MediaType> media : response.content().entrySet()) {
                    walk(media.getValue().schema(), location + "[" + media.getKey() + "]", fields, open, budget, 0);
                }
                for (Map.Entry<String, Header> h : response.headers().entrySet()) {
                    add(fields, location + " header " + h.getKey(), budget);
                }
            }
            result.put(e.getKey(), new OperationUsage(e.getValue().displayName(), fields, open));
        }
        return result;
    }

    private static void walk(SchemaNode node, String location, SortedSet<String> fields, SortedSet<String> open,
                             int[] budget, int depth) {
        add(fields, location, budget);
        if (node == null || node.circularRef() || depth >= MAX_DEPTH) {
            open.add(location); // read as a whole: anything below it counts as used
            return;
        }
        boolean hasChildren = !node.properties().isEmpty() || node.items() != null || !node.variants().isEmpty();
        boolean freeForm = (node.types().isEmpty() || node.types().contains("object"))
                && !"false".equals(node.additionalProperties());
        if (!hasChildren && freeForm) {
            open.add(location);
            return;
        }
        for (Map.Entry<String, SchemaNode> p : node.properties().entrySet()) {
            if (!p.getValue().isWriteOnly()) {
                walk(p.getValue(), location + "." + p.getKey(), fields, open, budget, depth + 1);
            }
        }
        if (node.items() != null) {
            walk(node.items(), location + "[]", fields, open, budget, depth + 1);
        }
        for (Map.Entry<String, List<SchemaNode>> v : node.variants().entrySet()) {
            int inline = 0;
            for (SchemaNode member : v.getValue()) {
                String memberLocation = member.refName() != null
                        ? location + "<" + v.getKey() + ":" + member.refName() + ">"
                        : location + "<" + v.getKey() + "#" + inline++ + ">";
                walk(member, memberLocation, fields, open, budget, depth + 1);
            }
        }
    }

    private static void add(SortedSet<String> fields, String location, int[] budget) {
        if (fields.add(location) && --budget[0] < 0) {
            throw new IllegalArgumentException("The consumer specification declares more than " + MAX_FIELDS
                    + " response fields; import only the operations the consumer calls");
        }
    }
}
