package compat;

import io.signoz.springboot.annotation.Traced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;

@Service
public class Worker {

    private static final Logger log = LoggerFactory.getLogger(Worker.class);

    @Traced(operationName = "compat.sync-work")
    public String sync() {
        log.info("sync work done");
        return MDC.get("trace_id");
    }

    @Async
    @Traced(operationName = "compat.async-work")
    public CompletableFuture<String> run() {
        log.info("async work done");
        return CompletableFuture.completedFuture(MDC.get("trace_id"));
    }
}
