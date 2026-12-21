package com.example.apiguardian.specification.infrastructure.openapi;

import com.example.apiguardian.specification.domain.SourceLocator;
import java.io.StringReader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/**
 * Builds a pointer → line index by composing the document into SnakeYAML nodes, which keep source
 * marks. JSON is valid YAML, so both formats work. Locating is best-effort evidence: any failure
 * yields an empty index rather than failing the analysis.
 */
public class YamlSourceLocator implements SourceLocator {

    private final ParserLimits limits;

    public YamlSourceLocator(ParserLimits limits) {
        this.limits = limits;
    }

    @Override
    public SourceIndex index(String document) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(50);
            options.setCodePointLimit(Math.max(limits.maxDocumentChars(), 1));
            Node root = new Yaml(options).compose(new StringReader(document));
            if (root == null) {
                return SourceIndex.EMPTY;
            }
            Map<String, Integer> lines = new HashMap<>();
            walk(root, "", lines, 0);
            return pointer -> lookup(lines, pointer);
        } catch (RuntimeException e) {
            return SourceIndex.EMPTY;
        }
    }

    private void walk(Node node, String pointer, Map<String, Integer> lines, int depth) {
        if (depth > limits.maxSchemaDepth() * 4 || lines.size() > limits.maxSchemaNodes() * 4) {
            return;
        }
        if (node instanceof MappingNode mapping) {
            for (NodeTuple tuple : mapping.getValue()) {
                if (tuple.getKeyNode() instanceof ScalarNode key) {
                    String child = pointer + "/" + escape(key.getValue());
                    lines.putIfAbsent(child, key.getStartMark().getLine() + 1);
                    walk(tuple.getValueNode(), child, lines, depth + 1);
                }
            }
        } else if (node instanceof SequenceNode sequence) {
            List<Node> items = sequence.getValue();
            for (int i = 0; i < items.size(); i++) {
                String child = pointer + "/" + i;
                lines.putIfAbsent(child, items.get(i).getStartMark().getLine() + 1);
                walk(items.get(i), child, lines, depth + 1);
            }
        }
    }

    private static Integer lookup(Map<String, Integer> lines, String pointer) {
        if (pointer == null) {
            return null;
        }
        String current = pointer;
        while (!current.isEmpty()) {
            Integer line = lines.get(current);
            if (line != null) {
                return line;
            }
            current = current.substring(0, current.lastIndexOf('/'));
        }
        return null;
    }

    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
