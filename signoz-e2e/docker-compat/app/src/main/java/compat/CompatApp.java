package compat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One request touches what most applications use: inbound trace identity, a log line with a
 * secret in it, a {@code @Traced} method, an {@code @Async} hop on Spring Boot's own executor
 * and an outbound call made with the auto-configured {@link RestTemplateBuilder}. Java 8
 * source with no javax/jakarta imports, so the same code builds on Spring Boot 2 and 3.
 */
@SpringBootApplication
@EnableAsync
@RestController
public class CompatApp {

    private static final Logger log = LoggerFactory.getLogger(CompatApp.class);

    private final Worker worker;
    private final RestTemplate rest;
    private final String self;

    public CompatApp(Worker worker, RestTemplateBuilder builder, @Value("${server.port:8080}") int port) {
        this.worker = worker;
        this.rest = builder.build();
        this.self = "http://localhost:" + port;
    }

    public static void main(String[] args) {
        SpringApplication.run(CompatApp.class, args);
    }

    @GetMapping("/work")
    public Map<String, String> work(@RequestParam("password") String password) throws Exception {
        log.info("processing order password={}", password);
        Map<String, String> out = new LinkedHashMap<String, String>();
        out.put("traceId", MDC.get("trace_id"));
        out.put("syncTraceId", worker.sync());
        out.put("asyncTraceId", worker.run().get(10, TimeUnit.SECONDS));
        out.put("peerTraceparent", rest.getForObject(self + "/echo", String.class));
        return out;
    }

    @GetMapping("/echo")
    public String echo(@RequestHeader(value = "traceparent", required = false) String traceparent) {
        log.info("echo received");
        return traceparent;
    }
}
