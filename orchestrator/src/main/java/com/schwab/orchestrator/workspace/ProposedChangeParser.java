package com.schwab.orchestrator.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns an agent's markdown into actual files. This is the step that makes the orchestrator able to
 * produce a system rather than only describe one: agents are instructed to emit
 * {@code ### FILE: <path>} followed by a fenced block holding the file's complete contents, and this
 * extracts them.
 *
 * <p>The format is rigid, and a stage whose output yields no files fails its exit gate. That is
 * deliberate - prose explaining what the code would look like is exactly the failure mode this
 * replaces, so it must not be allowed to pass as a change.
 */
public final class ProposedChangeParser {

    private static final Pattern FILE_BLOCK = Pattern.compile(
            // ### FILE: <path>  ... then the next fenced block, whatever its language tag
            "^###\\s+FILE:\\s*(?<path>\\S+)\\s*$\\R+^```[A-Za-z0-9+#-]*\\s*$\\R(?<body>.*?)^```\\s*$",
            Pattern.MULTILINE | Pattern.DOTALL);

    private ProposedChangeParser() {
    }

    public static List<ProposedFile> parse(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        List<ProposedFile> files = new ArrayList<>();
        Matcher matcher = FILE_BLOCK.matcher(content);
        while (matcher.find()) {
            String path = matcher.group("path").trim();
            String body = matcher.group("body");
            if (!path.isEmpty() && !body.isBlank()) {
                files.add(new ProposedFile(normalize(path), body));
            }
        }
        return List.copyOf(files);
    }

    /** Strips decoration agents tend to add around paths (backticks, quotes, a leading "./"). */
    private static String normalize(String path) {
        String normalized = path.replaceAll("^[`'\"]+|[`'\"]+$", "");
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }
}
