package com.schwab.orchestrator.verify;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.workspace.ProposedFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Compiles and tests a proposed change before a human is asked to approve it.
 *
 * <p>This is what separates "an agent produced plausible-looking code" from "an agent produced code
 * that works". The change is applied to a throwaway copy of the repository and the real build is
 * run against it, so a compile error or a failing test is caught by the retry loop - where it costs
 * another agent attempt - rather than by the approver, or by nobody.
 *
 * <p>The copy is essential: verification must never touch the working tree. A change that fails
 * verification is never written anywhere a human could mistake it for the real source.
 */
@Component
public class BuildVerifier {

    private static final Logger log = LoggerFactory.getLogger(BuildVerifier.class);

    /** Directories never worth copying into the sandbox; they are large and rebuilt anyway. */
    private static final List<String> SKIPPED = List.of("target", ".git", ".idea", "runs",
            ".orchestrator", "node_modules");

    private final OrchestratorProperties properties;

    public BuildVerifier(OrchestratorProperties properties) {
        this.properties = properties;
    }

    /**
     * Applies {@code files} to a copy of the repository and runs the configured build command.
     *
     * @return the outcome, including enough build output to tell an agent what to fix
     */
    public VerificationResult verify(StageType stage, Path repoRoot, List<ProposedFile> files) {
        if (!properties.verifyBuild()) {
            return VerificationResult.skipped("build verification is disabled "
                    + "(orchestrator.verify-build=false)");
        }
        if (files.isEmpty()) {
            return VerificationResult.skipped("there were no files to verify");
        }

        Path sandbox = null;
        try {
            sandbox = Files.createTempDirectory("orchestrator-verify-");
            copyRepository(repoRoot, sandbox);
            for (ProposedFile file : files) {
                Path target = sandbox.resolve(file.path()).normalize();
                if (!target.startsWith(sandbox)) {
                    return VerificationResult.failed("refused to verify a file resolving outside the "
                            + "sandbox: " + file.path(), "");
                }
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.content());
            }
            return runBuild(stage, sandbox);
        } catch (IOException e) {
            log.warn("Could not prepare the verification sandbox: {}", e.getMessage());
            return VerificationResult.skipped("could not prepare a verification sandbox: " + e.getMessage());
        } finally {
            deleteQuietly(sandbox);
        }
    }

    private VerificationResult runBuild(StageType stage, Path sandbox) {
        List<String> command = properties.verifyCommandFor(stage.name());
        log.info("Verifying proposed change in {} with: {}", sandbox, String.join(" ", command));
        try {
            Process process = new ProcessBuilder(command)
                    .directory(sandbox.toFile())
                    .redirectErrorStream(true)
                    .start();

            // Drained on a separate thread for two reasons: reading to completion on this thread
            // would block until the process exits, defeating the timeout entirely, and a build
            // that outruns the pipe buffer would deadlock waiting for someone to read it.
            StringBuilder collected = new StringBuilder();
            Thread drain = Thread.ofVirtual().start(() -> {
                try (var reader = process.inputReader()) {
                    reader.lines().forEach(line -> {
                        synchronized (collected) {
                            collected.append(line).append('\n');
                        }
                    });
                } catch (IOException e) {
                    log.debug("Stopped reading build output: {}", e.getMessage());
                }
            });

            boolean finished = process.waitFor(properties.verifyTimeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                drain.join(Duration.ofSeconds(5));
                return VerificationResult.failed("the build did not finish within "
                        + properties.verifyTimeoutSeconds() + "s", snapshotOf(collected));
            }
            drain.join(Duration.ofSeconds(10));

            String output = snapshotOf(collected);
            if (process.exitValue() != 0) {
                return VerificationResult.failed("the build failed (exit " + process.exitValue() + ")",
                        output);
            }
            return VerificationResult.passed(output);
        } catch (IOException e) {
            // The build tool is missing or unrunnable - that is an environment problem, not a
            // verdict on the change, so it must not fail the stage.
            return VerificationResult.skipped("could not run " + command.getFirst() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return VerificationResult.skipped("verification was interrupted");
        }
    }

    private String snapshotOf(StringBuilder collected) {
        synchronized (collected) {
            return tail(collected.toString());
        }
    }

    /**
     * The last part of the build output. Agents need the errors, which a build tool prints at the
     * end; the whole log would crowd out the code in the retry prompt.
     */
    private String tail(String output) {
        String[] lines = output.split("\\R");
        int keep = Math.min(lines.length, properties.verifyOutputLines());
        StringBuilder sb = new StringBuilder();
        for (int i = lines.length - keep; i < lines.length; i++) {
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    private void copyRepository(Path source, Path destination) throws IOException {
        try (Stream<Path> top = Files.list(source)) {
            List<Path> roots = top.filter(path -> !SKIPPED.contains(path.getFileName().toString())).toList();
            for (Path root : roots) {
                copyTree(root, destination.resolve(root.getFileName().toString()));
            }
        }
    }

    private void copyTree(Path source, Path destination) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (SKIPPED.contains(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(destination.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, destination.resolve(source.relativize(file).toString()));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Deletes the sandbox depth-first. A {@code Files.walk} snapshot taken before the build cannot
     * see what the build then created - target directories, surefire reports - so deleting from
     * that list leaves non-empty directories behind and leaks a full repository copy per attempt.
     * Visiting directories after their contents is the only ordering that holds.
     */
    private void deleteQuietly(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException failure) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not fully clean up verification sandbox {}: {}", directory, e.getMessage());
        }
    }
}
