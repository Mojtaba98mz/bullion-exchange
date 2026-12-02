package io.github.mojtaba98mz.bullion.platform;

import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class TestApplication {

    public record Ping(String text) {
    }
}
