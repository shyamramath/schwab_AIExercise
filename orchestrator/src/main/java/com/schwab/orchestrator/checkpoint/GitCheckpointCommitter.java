package com.schwab.orchestrator.checkpoint;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.Phase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Commits a run's state snapshot to git.
 *
 * <p>Automatically committing from a server process is a sharp tool, so this one is deliberately
 * blunt in scope:
 *
 * <ul>
 *   <li>it stages <em>only</em> the one run's own directory, by explicit path - never
 *       {@code git add -A}, so it cannot sweep up unrelated work in progress;</li>
 *   <li>it refuses to run mid-rebase or mid-merge, where a commit would corrupt the operation;</li>
 *   <li>it is off unless {@code orchestrator.checkpoint.commit} is enabled;</li>
 *   <li>a git failure is logged and swallowed - a checkpoint records work already done, so failing
 *       to commit one must never fail the run that produced it.</li>
 * </ul>
 */
@Component
public class GitCheckpointCommitter {

    private static final Logger log = LoggerFactory.getLogger(GitCheckpointCommitter.class);
    private static final int TIMEOUT_SECONDS = 30;

    private final OrchestratorProperties properties;

    public GitCheckpointCommitter(OrchestratorProperties properties) {
        this.properties = properties;
    }

    public void commit(String runId, Path snapshotFile, String reason, Phase phase) {
        if (!properties.checkpointCommit()) {
            return;
        }
        Path repoRoot = Path.of(properties.repoRoot()).toAbsolutePath().normalize();
        if (!Files.isDirectory(repoRoot.resolve(".git"))) {
            log.debug("Not a git repository, skipping checkpoint commit: {}", repoRoot);
            return;
        }
        if (operationInProgress(repoRoot)) {
            log.warn("A rebase or merge is in progress; skipping the checkpoint commit for run {}", runId);
            return;
        }

        // The run's whole directory, not just the snapshot: a committed hash whose content is not
        // committed proves nothing to a reviewer. The stage artifacts are that content, and
        // report.md is the readable account.
        Path runDirectory = repoRoot.relativize(
                snapshotFile.toAbsolutePath().normalize().getParent().getParent());
        String pathspec = runDirectory.toString();
        try {
            if (!run(repoRoot, List.of("git", "add", "--", pathspec))) {
                return;
            }
            // Nothing staged means nothing changed since the last checkpoint; committing an empty
            // change would just add noise to the history.
            if (run(repoRoot, List.of("git", "diff", "--cached", "--quiet", "--", pathspec))) {
                log.debug("Checkpoint for run {} is unchanged; nothing to commit", runId);
                return;
            }
            String message = "Checkpoint %s/%s: %s".formatted(runId, phase.displayName(), reason);
            if (run(repoRoot, List.of("git", "commit", "--no-verify", "-m", message, "--", pathspec))) {
                log.info("Committed checkpoint for run {} at phase {}", runId, phase);
            }
        } catch (RuntimeException e) {
            log.warn("Could not commit checkpoint for run {}: {}", runId, e.getMessage());
        }
    }

    private boolean operationInProgress(Path repoRoot) {
        Path gitDir = repoRoot.resolve(".git");
        return Files.exists(gitDir.resolve("MERGE_HEAD"))
                || Files.exists(gitDir.resolve("rebase-merge"))
                || Files.exists(gitDir.resolve("rebase-apply"))
                || Files.exists(gitDir.resolve("CHERRY_PICK_HEAD"));
    }

    /** @return true when the command exited zero */
    private boolean run(Path workingDirectory, List<String> command) {
        try {
            Process process = new ProcessBuilder(command)
                    .directory(workingDirectory.toFile())
                    .redirectErrorStream(true)
                    .start();
            // Drained off-thread so the timeout is real: reading to completion here would block
            // until the process exits, which is exactly what a git command stuck on index.lock
            // will not do.
            StringBuilder output = new StringBuilder();
            Thread drain = Thread.ofVirtual().start(() -> {
                try (var reader = process.inputReader()) {
                    reader.lines().forEach(line -> {
                        synchronized (output) {
                            output.append(line).append('\n');
                        }
                    });
                } catch (IOException ignored) {
                    // The process ended; whatever was read is enough for a log line.
                }
            });

            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.warn("git {} timed out after {}s", command.get(1), TIMEOUT_SECONDS);
                return false;
            }
            drain.join(Duration.ofSeconds(5));
            if (process.exitValue() != 0) {
                synchronized (output) {
                    if (!output.isEmpty()) {
                        log.debug("git {} exited {}: {}", command.get(1), process.exitValue(),
                                output.toString().strip());
                    }
                }
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            log.warn("Could not run git {}: {}", command.get(1), e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
