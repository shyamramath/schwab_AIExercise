package com.schwab.orchestrator.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Gives a stage real source to reason about instead of letting it invent components: the layout of
 * the configured source tree, plus the full contents of the files named as this scenario's focus.
 *
 * <p>Which tree and which files are configuration ({@code orchestrator.source-root},
 * {@code orchestrator.base-package-path}, {@code orchestrator.focus-files}), so this carries no
 * knowledge of the project being worked on.
 */
public final class RepoSummarizer {

    private RepoSummarizer() {
    }

    /**
     * @param repoRoot        absolute path of the repository root
     * @param sourceRoot      source tree to summarize, relative to {@code repoRoot}
     * @param basePackagePath path within {@code sourceRoot} that focus files are named against
     * @param focusFiles      files whose full contents to include, named relative to the base package
     */
    public static String summarize(Path repoRoot, String sourceRoot, String basePackagePath,
                                    List<String> focusFiles) {
        if (repoRoot == null) {
            return "(no repository root provided)";
        }
        Path sourceDir = sourceRoot == null || sourceRoot.isBlank()
                ? repoRoot
                : repoRoot.resolve(sourceRoot);
        if (!Files.isDirectory(sourceDir)) {
            return "(source tree not found at " + sourceDir + ")";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("## Source tree: ").append(sourceRoot).append('\n');
        try (Stream<Path> walk = Files.walk(sourceDir)) {
            walk.filter(Files::isRegularFile)
                    .map(sourceDir::relativize)
                    .map(Path::toString)
                    .sorted()
                    .forEach(file -> sb.append("- ").append(file).append('\n'));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        if (focusFiles != null) {
            for (String relativePath : focusFiles) {
                Path file = resolveFocusFile(sourceDir, basePackagePath, relativePath);
                if (file == null) {
                    continue;
                }
                try {
                    sb.append("\n## Source: ").append(relativePath).append("\n```\n")
                            .append(Files.readString(file))
                            .append("\n```\n");
                } catch (IOException e) {
                    sb.append("\n(failed to read ").append(relativePath).append(": ")
                            .append(e.getMessage()).append(")\n");
                }
            }
        }
        return sb.toString();
    }

    /**
     * Focus files are named relative to the base package ("service/UrlService.java"), which is how
     * they read in a design document; a path relative to the source root is also accepted.
     */
    private static Path resolveFocusFile(Path sourceDir, String basePackagePath, String relativePath) {
        if (basePackagePath != null && !basePackagePath.isBlank()) {
            Path inBasePackage = sourceDir.resolve(basePackagePath).resolve(relativePath);
            if (Files.isRegularFile(inBasePackage)) {
                return inBasePackage;
            }
        }
        Path fromSourceRoot = sourceDir.resolve(relativePath);
        return Files.isRegularFile(fromSourceRoot) ? fromSourceRoot : null;
    }
}
