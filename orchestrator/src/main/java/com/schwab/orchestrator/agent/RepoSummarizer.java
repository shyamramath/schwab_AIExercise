package com.schwab.orchestrator.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Gives the ArchitectAgent real codebase context for brownfield reasoning: the package
 * layout of the urlshortener module, plus the full source of a few named files so the
 * agent can reason about actual impacted methods/data flows rather than inventing them.
 */
public final class RepoSummarizer {

    /** Base package of the target module; focus files are named relative to it. */
    private static final String BASE_PACKAGE_PATH = "com/schwab/urlshortener";

    private RepoSummarizer() {
    }

    public static String summarizeUrlShortenerModule(Path repoRootDir, List<String> focusFiles) {
        if (repoRootDir == null) {
            return "(no repository root provided)";
        }
        Path moduleSrc = repoRootDir.resolve("urlshortener/src/main/java");
        if (!Files.isDirectory(moduleSrc)) {
            return "(urlshortener module source not found at " + moduleSrc + ")";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("## urlshortener module - package layout\n");
        try (Stream<Path> walk = Files.walk(moduleSrc)) {
            List<String> files = walk.filter(p -> p.toString().endsWith(".java"))
                    .map(moduleSrc::relativize)
                    .map(Path::toString)
                    .sorted()
                    .toList();
            files.forEach(f -> sb.append("- ").append(f).append('\n'));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        if (focusFiles != null) {
            for (String relativePath : focusFiles) {
                Path file = resolveFocusFile(moduleSrc, relativePath);
                if (file != null) {
                    try {
                        sb.append("\n## Source: ").append(relativePath).append("\n```java\n");
                        sb.append(Files.readString(file));
                        sb.append("\n```\n");
                    } catch (IOException e) {
                        sb.append("\n(failed to read ").append(relativePath).append(": ").append(e.getMessage()).append(")\n");
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * Focus files are named relative to the module's base package ("service/UrlService.java"),
     * which is how they read in a design document; a path relative to the source root is also
     * accepted.
     */
    private static Path resolveFocusFile(Path moduleSrc, String relativePath) {
        Path inBasePackage = moduleSrc.resolve(BASE_PACKAGE_PATH).resolve(relativePath);
        if (Files.isRegularFile(inBasePackage)) {
            return inBasePackage;
        }
        Path fromSourceRoot = moduleSrc.resolve(relativePath);
        return Files.isRegularFile(fromSourceRoot) ? fromSourceRoot : null;
    }
}
