package com.schwab.orchestrator.clarification;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts the questions an agent wants answered from its markdown output.
 *
 * <p>Agents are instructed to emit an {@code ## Open Questions} section where each question is a
 * {@code - Q:} line optionally followed by a {@code WHY:} line, or the single word {@code NONE}.
 * The format is deliberately rigid: a question that cannot be parsed cannot block a stage, so
 * loose matching here would silently turn "I need an answer" back into "I assumed something".
 */
public final class ClarificationParser {

    private static final Pattern SECTION = Pattern.compile(
            "^##\\s+Open Questions\\s*$(.*?)(?=^##\\s|\\z)",
            Pattern.MULTILINE | Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern QUESTION_LINE = Pattern.compile(
            "^\\s*[-*]?\\s*Q:\\s*(.+?)\\s*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern WHY_LINE = Pattern.compile(
            "^\\s*[-*]?\\s*WHY:\\s*(.+?)\\s*$", Pattern.CASE_INSENSITIVE);

    private ClarificationParser() {
    }

    public static List<ClarificationQuestion> parse(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        Matcher section = SECTION.matcher(content);
        if (!section.find()) {
            return List.of();
        }
        String body = section.group(1);
        if (body.isBlank() || body.strip().equalsIgnoreCase("NONE")) {
            return List.of();
        }

        List<String> questions = new ArrayList<>();
        List<String> whys = new ArrayList<>();
        for (String line : body.split("\\R")) {
            Matcher questionMatcher = QUESTION_LINE.matcher(line);
            if (questionMatcher.matches()) {
                questions.add(questionMatcher.group(1));
                whys.add(null);
                continue;
            }
            Matcher whyMatcher = WHY_LINE.matcher(line);
            if (whyMatcher.matches() && !whys.isEmpty()) {
                whys.set(whys.size() - 1, whyMatcher.group(1));
            }
        }

        List<ClarificationQuestion> parsed = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            if (!"NONE".equalsIgnoreCase(questions.get(i).strip())) {
                parsed.add(new ClarificationQuestion(questions.get(i), whys.get(i)));
            }
        }
        return List.copyOf(parsed);
    }
}
