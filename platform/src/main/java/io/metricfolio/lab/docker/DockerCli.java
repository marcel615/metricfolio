package io.metricfolio.lab.docker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** Docker CLI 실행 도우미. 플랫폼 컨테이너에서는 마운트된 Docker 소켓을 사용한다. */
@Component
public class DockerCli {

    public record Result(int exitCode, String output, boolean timedOut) {

        public boolean ok() {
            return exitCode == 0 && !timedOut;
        }

        public String tail(int chars) {
            return output.length() <= chars ? output : output.substring(output.length() - chars);
        }
    }

    public Result run(long timeoutSeconds, String... args) {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        pb.environment().put("DOCKER_CLI_HINTS", "false");
        try {
            Process process = pb.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread reader = Thread.ofVirtual().start(() -> {
                try (InputStream in = process.getInputStream()) {
                    in.transferTo(out);
                } catch (IOException ignored) {
                    // 프로세스 종료
                }
            });
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
            }
            reader.join(5000);
            return new Result(finished ? process.exitValue() : -1, out.toString(), !finished);
        } catch (IOException e) {
            throw new UncheckedIOException("docker 실행 실패: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public boolean available() {
        try {
            return run(15, "version", "--format", "{{.Server.Version}}").ok();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean imageExists(String tag) {
        return run(30, "image", "inspect", tag).ok();
    }
}
