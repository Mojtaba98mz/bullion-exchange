package io.github.mojtaba98mz.bullion.systemtest;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The whole stack, started once per JVM with the local {@code docker compose} CLI: {@code deploy/docker-compose.yml}
 * plus {@code deploy/docker-compose.faults.yml}, under its own project name.
 *
 * <p>Every run starts from a clean slate — any leftover stack is removed with its volumes first — because the
 * invariants compare the ledger's database with the LP simulator's in-memory book: a database that survived from an
 * earlier run next to a fresh LP would fail them. The stack is removed again when the JVM exits, after every
 * service's log is written to {@code target/compose.log}.
 *
 * <p>{@code SYSTEM_TEST_KEEP_STACK=true} is for debugging: it reuses a running stack as it is (no rebuild, so no
 * container is recreated) and leaves it running afterwards.
 */
final class Stack {

    static final String PROJECT = "bullion-system-test";
    static final Path ROOT = Path.of(System.getProperty("user.dir")).getParent();

    private static boolean started;

    private Stack() {
    }

    static synchronized void ensureStarted() {
        if (started) {
            return;
        }
        boolean keep = "true".equals(System.getenv("SYSTEM_TEST_KEEP_STACK"));
        if (keep) {
            compose("up", "-d", "--wait");
        } else {
            compose("down", "-v");
            compose("up", "-d", "--build", "--wait");
        }
        waitHealthy("http://localhost:8081/actuator/health");
        waitHealthy("http://localhost:8082/actuator/health");
        waitHealthy("http://localhost:8083/actuator/health");
        waitHealthy("http://localhost:9003/actuator/health");
        waitHealthy("http://localhost:8474/version");
        if (!keep) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                writeLogs();
                compose("down", "-v");
            }));
        }
        started = true;
    }

    /** SIGKILL, as a crash would: no shutdown hooks, no graceful Kafka or database close. */
    static void kill(String service) {
        compose("kill", "-s", "SIGKILL", service);
    }

    static void start(String service) {
        compose("start", service);
    }

    static void compose(String... args) {
        List<String> command = new ArrayList<>(List.of("docker", "compose", "-p", PROJECT,
                "-f", "deploy/docker-compose.yml", "-f", "deploy/docker-compose.faults.yml"));
        command.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(command).directory(ROOT.toFile()).inheritIO().start();
            if (process.waitFor() != 0) {
                throw new IllegalStateException("Failed: " + String.join(" ", command));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not run docker compose", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void writeLogs() {
        try {
            Path target = ROOT.resolve("system-tests/target/compose.log");
            Files.createDirectories(target.getParent());
            new ProcessBuilder("docker", "compose", "-p", PROJECT, "-f", "deploy/docker-compose.yml",
                    "-f", "deploy/docker-compose.faults.yml", "logs", "--no-color")
                    .directory(ROOT.toFile()).redirectErrorStream(true).redirectOutput(target.toFile())
                    .start().waitFor();
        } catch (IOException | InterruptedException e) {
            System.err.println("Could not write compose logs: " + e);
        }
    }

    private static void waitHealthy(String url) {
        HttpClient http = HttpClient.newHttpClient();
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // not up yet
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException(url + " not healthy after 3 minutes");
    }
}
