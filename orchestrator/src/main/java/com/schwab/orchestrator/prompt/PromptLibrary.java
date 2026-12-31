package com.schwab.orchestrator.prompt;

import com.schwab.orchestrator.config.OrchestratorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads every prompt and canned response the orchestrator uses from markdown, so the engine
 * carries no knowledge of the system being built. Nothing about a URL shortener, Java, or Spring
 * appears in the orchestration code - that lives in editable {@code .md} files, and pointing the
 * orchestrator at a different project means editing markdown rather than recompiling.
 *
 * <p>Resolution order for {@code <name>.md}:
 * <ol>
 *   <li>{@code <orchestrator.prompt-dir>/<name>.md} on disk, when that directory is configured -
 *       lets an operator override a prompt without rebuilding, and without touching the jar</li>
 *   <li>the same path on the classpath, which is where the shipped defaults live</li>
 * </ol>
 *
 * <p>Placeholders are {@code {{name}}}. Values are supplied lazily, so a template that never
 * mentions {@code {{repoSummary}}} never pays for walking the repository. An unresolved
 * placeholder is an error rather than a silent gap: a prompt with a literal {@code {{design}}} in
 * it would otherwise reach the model and quietly produce nonsense.
 */
@Component
public class PromptLibrary {

    private static final Logger log = LoggerFactory.getLogger(PromptLibrary.class);

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}");

    private final OrchestratorProperties properties;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public PromptLibrary(OrchestratorProperties properties) {
        this.properties = properties;
    }

    /** The raw markdown for {@code <name>.md}, with placeholders left intact. */
    public String load(String name) {
        return cache.computeIfAbsent(name, this::read);
    }

    public boolean exists(String name) {
        try {
            load(name);
            return true;
        } catch (PromptNotFoundException e) {
            return false;
        }
    }

    /** Loads {@code <name>.md} and substitutes every {@code {{placeholder}}} it contains. */
    public String render(String name, Map<String, Supplier<String>> values) {
        String template = load(name);
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder rendered = new StringBuilder();
        Set<String> unresolved = new LinkedHashSet<>();

        while (matcher.find()) {
            String key = matcher.group(1);
            Supplier<String> supplier = values.get(key);
            if (supplier == null) {
                unresolved.add(key);
                matcher.appendReplacement(rendered, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            String value = supplier.get();
            matcher.appendReplacement(rendered,
                    Matcher.quoteReplacement(value == null ? "(not available)" : value));
        }
        matcher.appendTail(rendered);

        if (!unresolved.isEmpty()) {
            throw new IllegalStateException("Prompt '" + name + ".md' references unknown placeholder(s) "
                    + unresolved + "; known placeholders are " + new LinkedHashSet<>(values.keySet()));
        }
        return rendered.toString();
    }

    /** Placeholders a template actually uses - used at startup to validate required ones are present. */
    public Set<String> placeholdersIn(String name) {
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER.matcher(load(name));
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    private String read(String name) {
        String relativePath = name.endsWith(".md") ? name : name + ".md";

        String overrideDir = properties.promptDir();
        if (overrideDir != null && !overrideDir.isBlank()) {
            Path override = Paths.get(overrideDir).resolve(relativePath);
            if (Files.isRegularFile(override)) {
                log.debug("Loaded prompt {} from override directory {}", relativePath, overrideDir);
                try {
                    return Files.readString(override);
                } catch (IOException e) {
                    throw new UncheckedIOException("Could not read prompt " + override, e);
                }
            }
        }

        ClassPathResource resource = new ClassPathResource(relativePath);
        if (!resource.exists()) {
            throw new PromptNotFoundException(relativePath, overrideDir);
        }
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read prompt " + relativePath, e);
        }
    }
}
