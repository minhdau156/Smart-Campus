package edu.campus.starter.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class StructuredLogsTest {

    private static final String FORMAT_PROPERTY = "logging.structured.format.console";

    @Configuration(proxyBeanMethods = false)
    static class EmptyApp {}

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private static void startAppAndLogInsideARequest(String message) {
        try (ConfigurableApplicationContext app = new SpringApplicationBuilder(EmptyApp.class)
                .web(WebApplicationType.NONE)
                .run()) {
            MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
            MDC.put("spanId", "00f067aa0ba902b7");
            LoggerFactory.getLogger(StructuredLogsTest.class).info(message);
        }
    }

    private static String lineWith(String message, CapturedOutput output) {
        return output.getOut()
                .lines()
                .filter(text -> text.contains(message))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void appLog_insideARequest_isOneJsonLineWithTraceIdAndSpanId(CapturedOutput output) {
        String formatSetByMaven = System.clearProperty(FORMAT_PROPERTY);
        try {
            startAppAndLogInsideARequest("seat reserved");
        } finally {
            if (formatSetByMaven != null) {
                System.setProperty(FORMAT_PROPERTY, formatSetByMaven);
            }
        }

        JsonNode json = JsonMapper.shared().readTree(lineWith("seat reserved", output));
        assertThat(json.get("message").asString()).isEqualTo("seat reserved");
        assertThat(json.get("traceId").asString()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(json.get("spanId").asString()).isEqualTo("00f067aa0ba902b7");
    }

    @Test
    void appLog_inMavenTestRun_isPlainText(CapturedOutput output) {
        startAppAndLogInsideARequest("seat released");

        assertThat(lineWith("seat released", output)).doesNotStartWith("{").contains(" INFO ");
    }
}
