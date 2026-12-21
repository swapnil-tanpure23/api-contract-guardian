package com.example.apiguardian.knowledge.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One chunk per heading section of a Markdown document (policies, migration guides). A section over
 * the budget is split at paragraph boundaries; its heading path is kept on every part.
 */
public final class MarkdownChunker {

    public static final int MAX_CHUNK_CHARS = 2500;
    public static final int MAX_CHUNKS = 2000;
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*\\s*$");

    public List<Chunk> chunk(String title, String markdown) {
        List<Chunk> chunks = new ArrayList<>();
        List<String> path = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        int startLine = 1;
        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        boolean fenced = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.strip().startsWith("```")) {
                fenced = !fenced;
            }
            Matcher m = fenced ? null : HEADING.matcher(line);
            if (m != null && m.matches()) {
                flush(chunks, title, path, body, startLine);
                int level = m.group(1).length();
                while (path.size() >= level) {
                    path.removeLast();
                }
                while (path.size() < level - 1) {
                    path.add("");
                }
                path.add(m.group(2).strip());
                body.setLength(0);
                body.append(line).append('\n');
                startLine = i + 1;
            } else {
                body.append(line).append('\n');
            }
        }
        flush(chunks, title, path, body, startLine);
        if (chunks.size() > MAX_CHUNKS) {
            throw new IllegalArgumentException("Document has more than " + MAX_CHUNKS + " sections");
        }
        return chunks;
    }

    private static void flush(List<Chunk> chunks, String title, List<String> path, StringBuilder body, int line) {
        String text = body.toString().strip();
        if (text.isEmpty() || text.matches("#{1,6}\\s+.*") && !text.contains("\n")) {
            return; // nothing but a heading: its content arrives with the subsections
        }
        String section = String.join(" > ", path.stream().filter(s -> !s.isEmpty()).toList());
        String baseKey = section.isEmpty() ? "(intro)" : section;
        List<String> parts = split(text);
        for (int i = 0; i < parts.size(); i++) {
            String key = parts.size() == 1 ? baseKey : baseKey + " #" + (i + 1);
            String prefix = title + (section.isEmpty() ? "" : " — " + section) + "\n";
            chunks.add(new Chunk(ChunkKind.DOCUMENT, key, null, null, null, null, null, null,
                    section.isEmpty() ? null : section, line, prefix + parts.get(i)));
        }
    }

    private static List<String> split(String text) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String paragraph : text.split("\n\\s*\n")) {
            if (current.length() > 0 && current.length() + paragraph.length() + 2 > MAX_CHUNK_CHARS) {
                parts.add(current.toString());
                current.setLength(0);
            }
            if (paragraph.length() > MAX_CHUNK_CHARS) {
                for (int i = 0; i < paragraph.length(); i += MAX_CHUNK_CHARS) {
                    parts.add(paragraph.substring(i, Math.min(paragraph.length(), i + MAX_CHUNK_CHARS)));
                }
                continue;
            }
            if (current.length() > 0) {
                current.append("\n\n");
            }
            current.append(paragraph);
        }
        if (current.length() > 0) {
            parts.add(current.toString());
        }
        return parts;
    }
}
