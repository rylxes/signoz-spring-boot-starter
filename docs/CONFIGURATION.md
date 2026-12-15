# Configuration Reference

All SigNoz Spring Boot Starter properties are nested under the `signoz` prefix and are configurable
in `application.yml` / `application.properties`. Every property has a sensible default so you only
need to specify what you want to change.

---

## Root properties (`signoz.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.enabled` | `boolean` | `true` | Master switch. Set to `false` to disable the entire starter without removing the dependency. |
| `signoz.endpoint` | `String` | `http://localhost:4317` | OTLP endpoint: the SigNoz collector or SigNoz Cloud ingest URL, a Grafana Cloud OTLP gateway, or any OTLP receiver. See `signoz.exporter.*` for protocol and per-signal endpoints. |
| `signoz.service-name` | `String` | `OTEL_SERVICE_NAME`, else `spring.application.name`, else `application` | Logical service name shown in SigNoz traces, logs, and metrics. Set it only when it should differ from those. |
| `signoz.service-version` | `String` | `unknown` | Semantic version string attached to all telemetry (e.g. `1.2.3`). |
| `signoz.environment` | `String` | the active Spring profiles (comma-separated), else `default` | Deployment environment tag (e.g. `production`, `staging`, `dev`). |
| `signoz.headers` | `Map<String, String>` | `{}` | Custom headers sent with all OTLP export requests. Required for SigNoz Cloud authentication (e.g. `signoz-ingestion-key`). Ignored when the OpenTelemetry Java Agent is active. |

## Exporter properties (`signoz.exporter.*`)

Apply to logs, traces and metrics alike. The defaults keep the original behaviour: OTLP gRPC to `signoz.endpoint`.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.exporter.backend` | `signoz` \| `grafana-cloud` \| `otlp` | `signoz` | Sets defaults only. `grafana-cloud` implies `protocol: http/protobuf`. |
| `signoz.exporter.protocol` | `grpc` \| `http/protobuf` | backend's default | `grpc` for `signoz`/`otlp`, `http/protobuf` for `grafana-cloud`. With `http/protobuf` and `signoz.endpoint` left at its default, port 4318 is used. |
| `signoz.exporter.logs-endpoint` | `String` | derived | Full logs endpoint. Unset: over HTTP, `signoz.endpoint` + `/v1/logs`; over gRPC, `signoz.endpoint`. |
| `signoz.exporter.traces-endpoint` | `String` | derived | As above, with `/v1/traces`. |
| `signoz.exporter.metrics-endpoint` | `String` | derived | As above, with `/v1/metrics`. Also used by the Micrometer OTLP registry over HTTP. |
| `signoz.exporter.basic-auth.username` | `String` | | Sent as `Authorization: Basic …` (Grafana Cloud: instance ID). Not added if `signoz.headers` already has an `Authorization` header. |
| `signoz.exporter.basic-auth.password` | `String` | | Grafana Cloud: an access policy token with write scopes. Never logged. |

### SigNoz Cloud example

```yaml
signoz:
  endpoint: https://ingest.us.signoz.cloud:443
  service-name: my-app
  headers:
    signoz-ingestion-key: <your-ingestion-key>
```

### OpenTelemetry Java Agent

When `opentelemetry-javaagent.jar` is attached (via `-javaagent:`), the starter automatically
detects it and **skips its own OTLP export** for logs, traces, and metrics. The agent handles
all export — configure it via `OTEL_EXPORTER_OTLP_ENDPOINT` and `OTEL_EXPORTER_OTLP_HEADERS`
environment variables. App-level features (masking, audit, HTTP logging, JSON formatting)
remain active.

---

## Logging properties (`signoz.logging.*`)

These apply to whichever backend is active, Logback or Log4j2 (see [Logging](LOGGING.md#logback-and-log4j2)).

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.logging.mode` | `OTLP` \| `JSON` \| `BOTH` | `BOTH` | Output mode. `OTLP` sends logs to SigNoz via gRPC. `JSON` writes structured JSON to stdout. `BOTH` does both simultaneously. |
| `signoz.logging.mask-enabled` | `boolean` | `true` | Master switch for field and message masking. When `false`, all masking is bypassed. |
| `signoz.logging.masked-fields` | `List<String>` | see below | Field names whose values are fully replaced with `***`. Matching ignores case, `_`, `-` and `.`, so `access_token` also covers `accessToken` and `access-token`. |
| `signoz.logging.field-endings` | `Map<String, String>` | `{}` | Strategy for every field whose name ends with the key (`email: full` covers `senderEmail`), same notation as `field-strategies`. An exact name wins; when several endings match, the longest wins. An invalid value fails startup. |
| `signoz.logging.masking-file` | `String` | `classpath:signoz-masking.yml` if present | YAML file of `signoz.*` settings loaded below the application's configuration. A configured location must exist; the file may hold only `signoz.*` settings and cannot turn masking off. See [Logging → A masking file per service](LOGGING.md#masking-sensitive-values). |
| `signoz.logging.masked-field-suffixes` | `List<String>` | `token`, `secret`, `password`, `passwd`, `apikey`, `signature`, `privatekey`, `secretkey`, `encryptionkey`, `aeskey`, `authorization` | Names ending in one of these are masked in full even when not listed (`auth_token`, `clientSecret`, `X-Amz-Signature`). Compared like field names. A field with its own entry keeps its own strategy. `[]` turns suffix matching off. |
| `signoz.logging.custom-patterns` | `List<PatternConfig>` | `[]` | Additional regex-based masking rules applied to log messages. |
| `signoz.logging.field-strategies` | `Map<String, String>` | `{}` | Per-field strategy: `full`, `partial:<prefix>:<suffix>`, `partial` (= `partial:2:2`) or `regex:<pattern>`. Wins over `masked-fields` and `profiles`. An invalid value fails startup. |
| `signoz.logging.profiles` | `List<String>` | `[]` | Curated field sets: `pci` (card data; PAN keeps BIN and last four), `pii` (government IDs, bank accounts, contact details, names) and `iso8583` (terminal and zone keys, and card fields by ISO number such as `"35"` / `"field-35"`). Applied on top of `masked-fields`. |
| `signoz.logging.include-mdc` | `boolean` | `true` | Whether to include the MDC context map (e.g. `requestId`, `trace_id`, `span_id`) in every log record. |
| `signoz.logging.include-caller-data` | `boolean` | `false` | Whether to include caller class and line number. Useful for debugging; has a small performance cost. |

**Default `masked-fields`** (setting the property replaces this list, so include the defaults you want to keep):
`password`, `passwd`, `secret`, `token`, `apikey`, `api_key`, `creditcard`, `cardnumber`,
`card_number`, `cvv`, `ssn`, `authorization`, `x-api-key`, `x-auth-token`, `access_token`,
`refresh_token`, `id_token`, `client_secret`, `cookie`, `set-cookie`

**How field names match.** Everywhere a field is masked by name (JSON, `key=value`, query
parameters, headers, MDC, XML, `ObjectMasker`), names are compared lower-cased and without
`_`, `-` and `.`. On top of the listed names, any name ending in one of
`masked-field-suffixes` is masked in full. Names that only *start* with or *contain* such a
word stay visible: `tokenType`, `maxTokens`, `passwordPolicy`, `signatureAlgorithm`. Note that
pagination cursors such as `nextPageToken` end in `token` and are masked; list them in your own
`masked-field-suffixes` without `token` if you need them readable.

**Built-in message-level patterns** (applied even without configuration):
- Passwords in log strings: `password=somevalue` → `password=***`
- Bearer tokens: `Bearer eyJ...` → `Bearer ***`
- Credit card numbers (16-digit groups): → `****-****-****-****`
- US SSNs (`XXX-XX-XXXX`): → `***-**-****`

### Custom pattern configuration

```yaml
signoz:
  logging:
    custom-patterns:
      - name: internalToken     # human-readable label (used in debug output)
        regex: "token=[A-Za-z0-9]+"   # Java regex; entire match → "***"
      - name: awsKey
        regex: "AKIA[A-Z0-9]{16}"
```

---

## Tracing properties (`signoz.tracing.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.tracing.enabled` | `boolean` | `true` | Enable/disable distributed tracing. When `false`, no OTel SDK is initialised and `@Traced` methods execute without spans. |
| `signoz.tracing.sample-rate` | `double` | `1.0` | Sampling probability: `1.0` = 100% (all requests), `0.1` = 10%. |
| `signoz.tracing.propagation` | `W3C` \| `B3` \| `B3_MULTI` | `W3C` | Context propagation format. Use `B3` for Zipkin-compatible systems. |
| `signoz.tracing.export-timeout-ms` | `long` | `5000` | Max milliseconds to wait for span export during graceful shutdown. |
| `signoz.tracing.export-schedule-delay-ms` | `long` | `1000` | Batch export delay in ms. Lower = lower latency; higher = better throughput. |
| `signoz.tracing.server-spans.enabled` | `boolean` | unset (on) | Export a `SERVER` span for each inbound HTTP request when the OpenTelemetry Java agent is absent, so a request's spans and its caller's form one tree. Unset, it stays off while Micrometer Tracing (Spring Boot 3) or Spring Cloud Sleuth (Spring Boot 2) runs with the OpenTelemetry bridge, which create their own; `true` adds them anyway, `false` turns them off. See [Server spans](TRACING.md#server-spans). |
| `signoz.tracing.server-spans.exclude-paths` | `List<String>` | `/actuator/**`, `/health`, `/health/**`, `/favicon.ico` | Ant-style request paths that get no server span (the request still gets its trace IDs). |

---

## Web / HTTP logging properties (`signoz.web.*`)

These apply to both servlet (`HttpLoggingFilter`) and WebFlux (`HttpLoggingWebFilter`) applications.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.web.log-requests` | `boolean` | `true` | Whether to log all inbound HTTP requests. Set to `false` to disable `HttpLoggingFilter` entirely. |
| `signoz.web.log-request-body` | `boolean` | `false` | Capture and log the request body for POST/PUT/PATCH requests. Off by default since 1.3.0: bodies are where card data, credentials and personal data travel. |
| `signoz.web.log-response-body` | `boolean` | `false` | Capture and log the response body. Disable for endpoints returning large payloads. |
| `signoz.web.log-headers` | `boolean` | `false` | Include request headers in the log entry. Sensitive headers are masked automatically. |
| `signoz.web.log-query-string` | `boolean` | `true` | Include query string parameters in the logged URI. Sensitive parameters are masked, including secrets nested in an encoded value such as an OAuth `redirect_uri`. |
| `signoz.web.max-body-bytes` | `int` | `4096` | Maximum body size (in bytes) to include in the log entry. Larger bodies are truncated. |
| `signoz.web.exclude-paths` | `List<String>` | see below | Ant-style path patterns that are excluded from HTTP logging. |
| `signoz.web.reactive-context-propagation` | `boolean` | `true` | WebFlux on Spring Boot 3 only: register a context-propagation accessor for the SigNoz MDC and enable Reactor's automatic context propagation, so handler logs keep `requestId` and trace IDs after thread hops. When `false`, the MDC is present only up to a handler's first asynchronous boundary. |

**Default `exclude-paths`:** `/actuator/**`, `/health`, `/health/**`, `/favicon.ico`

---

## Audit log properties (`signoz.audit.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.audit.enabled` | `boolean` | `true` | Enable/disable the `@AuditLog` aspect. When `false`, no `AuditEvent` is published. |
| `signoz.audit.capture-args` | `boolean` | `true` | Global default for whether method arguments are included in audit entries. Per-method `@AuditLog(captureArgs=…)` takes precedence. |
| `signoz.audit.capture-result` | `boolean` | `false` | Global default for whether return values are included in audit entries. |
| `signoz.audit.include-thread` | `boolean` | `false` | Whether to include the current thread name in the audit entry. |

---

## Method profiling properties (`signoz.timed.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.timed.enabled` | `boolean` | `true` | Enable/disable `@Timed` method profiling. |
| `signoz.timed.slow-threshold-ms` | `long` | `1000` | Methods exceeding this duration (in ms) are logged at WARN. |

---

## Alert properties (`signoz.alerts.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.alerts.enabled` | `boolean` | `true` | Enable/disable `@AlertOnFailure` counter metrics. |

---

## Outbound HTTP properties (`signoz.outbound.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.outbound.enabled` | `boolean` | `true` | Enable/disable outbound HTTP tracing for RestTemplate/WebClient. |
| `signoz.outbound.log-requests` | `boolean` | `true` | Log outbound HTTP method, URL, status, and duration. |
| `signoz.outbound.propagate-headers` | `boolean` | `true` | Inject W3C `traceparent` header into outbound requests. |

---

## Messaging properties (`signoz.messaging.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.messaging.enabled` | `boolean` | `true` | Enable/disable Kafka trace propagation interceptors. |
| `signoz.messaging.propagate-trace` | `boolean` | `true` | Inject/extract `traceparent` in Kafka record headers. |

---

## SQS properties (`signoz.sqs.*`)

> **Agent-aware.** All beans gated by these properties are skipped when the
> OpenTelemetry Java Agent is detected on the JVM (the agent owns SQS
> instrumentation in that case).

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.sqs.enabled` | `boolean` | `true` | Enable/disable SQS trace propagation. Disabling skips both the producer `RequestHandler2` and the `@SqsListener` aspect. |
| `signoz.sqs.propagate-trace` | `boolean` | `true` | Inject/extract W3C `traceparent` in SQS `MessageAttributes`. |

Auto-detection: the matching `@SqsListener` aspect is registered based on which
listener annotation is on the classpath (legacy `spring-cloud-aws-messaging`,
awspring 2.x `spring-cloud-aws-messaging`, or awspring 3.x `spring-cloud-aws-sqs`).

---

## gRPC properties (`signoz.grpc.*`)

> **Agent-aware.** Skipped when the OpenTelemetry Java Agent is detected.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.grpc.enabled` | `boolean` | `true` | Enable/disable gRPC trace propagation interceptors (`TracingGrpcClientInterceptor` and `TracingGrpcServerInterceptor`). |
| `signoz.grpc.propagate-trace` | `boolean` | `true` | Inject/extract W3C `traceparent` in gRPC `Metadata`. |

The interceptors are exposed as beans; you wire them onto a channel / server
manually. See [Tracing → gRPC](TRACING.md#grpc) for snippets.

---

## WebSocket / STOMP properties (`signoz.websocket.*`)

> **Agent-aware.** Skipped when the OpenTelemetry Java Agent is detected.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.websocket.enabled` | `boolean` | `true` | Enable/disable STOMP trace propagation. Disabling skips both the channel interceptor configurer and the handshake interceptor bean. |
| `signoz.websocket.propagate-trace` | `boolean` | `true` | Inject/extract W3C `traceparent` in STOMP native headers and handshake attributes. |

The channel-side interceptor auto-attaches via a `WebSocketMessageBrokerConfigurer`;
the handshake interceptor is exposed as a bean for you to attach to your
`WebSocketHandlerRegistry` / `StompEndpointRegistry`.

---

## Database properties (`signoz.database.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.database.enabled` | `boolean` | `true` | Enable/disable slow query detection. |
| `signoz.database.slow-query-threshold-ms` | `long` | `500` | Queries exceeding this duration (ms) are logged at WARN. |
| `signoz.database.log-all-queries` | `boolean` | `false` | Log every query at INFO level (use in development only). |
| `signoz.database.max-query-length` | `int` | `1000` | Max SQL length in log output. Longer queries are truncated. |

---

## User context properties (`signoz.user-context.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.user-context.enabled` | `boolean` | `true` | Enable/disable user context enrichment from SecurityContext. |
| `signoz.user-context.extract-email` | `boolean` | `true` | Extract user email and add to MDC as `userEmail`. |
| `signoz.user-context.extract-roles` | `boolean` | `true` | Extract user roles and add to MDC as `userRoles`. |
| `signoz.user-context.principal-field` | `String` | `email` | Field name on the principal object to extract as `userId`. |

> Requires Spring Security on the classpath. Uses reflection — no hard dependency.

---

## Error fingerprinting properties (`signoz.errors.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.errors.enabled` | `boolean` | `true` | Enable/disable error fingerprinting. |
| `signoz.errors.fingerprint-depth` | `int` | `3` | Number of stack frames included in the fingerprint hash. |

---

## Async properties (`signoz.async.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.async.enabled` | `boolean` | `true` | Enable/disable automatic MDC propagation to `@Async` worker threads. |

---

## jPOS properties (`signoz.jpos.*`)

Active only when jPOS is on the classpath. The settings are published to every
`SigNozJposLogListener` that has no `protect` / `wipe` properties of its own in the jPOS XML. See
[Logging → jPOS](LOGGING.md#jpos-iso-8583-logs).

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.jpos.enabled` | `boolean` | `true` | Validate and publish these settings, and provide a `SigNozJposLogListener` bean. A listener declared in the jPOS XML still works when this is `false`, with the built-in defaults. |
| `signoz.jpos.logger-name` | `String` | `SIGNOZ_JPOS` | SLF4J logger the listener writes to. |
| `signoz.jpos.protect` | `List<String>` | `2, 35, 45, 102, 103` | ISO fields or subfield paths (`127.2`) that keep the first six and last four digits; anything after a track separator is masked. Replaces the default list. |
| `signoz.jpos.wipe` | `List<String>` | `14, 36, 52, 53, 55, 96, 125, 127.25` | ISO fields or subfield paths replaced with `[WIPED]`. Replaces the default list. |
| `signoz.jpos.include-other-payloads` | `boolean` | `false` | Write payloads other than ISO messages, strings and exceptions (for example a transaction manager `Context`). They cannot be masked by field, so only their class name is written by default. |
| `signoz.jpos.xml-at-debug` | `boolean` | `true` | With the logger at DEBUG, also write the masked message as jPOS XML, in one record. |

A field path that is not a number or a dotted subfield path, or a field listed both to protect and
to wipe, stops the application at startup.

Quote subfield paths in YAML: unquoted, `127.10` is read as the number 127.1, which names a different
subfield. A comma-separated string avoids it too: `wipe: "14,52,53,55,127.10,127.25"`.

---

## Log sampling properties (`signoz.logging.sampling.*`)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `signoz.logging.sampling.enabled` | `boolean` | `false` | Enable log sampling (opt-in). When disabled, all logs pass. |
| `signoz.logging.sampling.rate` | `double` | `1.0` | Sampling probability: `1.0` = all pass, `0.1` = 10% pass. |
| `signoz.logging.sampling.always-log-levels` | `List<String>` | `[ERROR, WARN]` | Log levels that always pass regardless of sampling rate. |

---

## Full `application.yml` example

```yaml
signoz:
  endpoint: http://signoz-collector:4317
  service-name: payment-service
  service-version: 2.1.0
  environment: production
  headers:
    signoz-ingestion-key: <your-key>  # for SigNoz Cloud

  logging:
    mode: BOTH
    mask-enabled: true
    masked-fields:
      - password
      - creditCard
      - ssn
      - authorization
      - myCustomField
    custom-patterns:
      - name: apiToken
        regex: "api_token=[A-Za-z0-9_-]+"
    include-mdc: true
    include-caller-data: false
    sampling:
      enabled: true
      rate: 0.1              # keep 10% of INFO/DEBUG logs
      always-log-levels:
        - ERROR
        - WARN

  tracing:
    enabled: true
    sample-rate: 0.1          # sample 10% of traces in production
    propagation: W3C
    export-timeout-ms: 5000
    export-schedule-delay-ms: 1000
    server-spans:
      exclude-paths:
        - /actuator/**
        - /internal/**

  web:
    log-requests: true
    log-request-body: false
    log-response-body: false
    log-headers: false
    max-body-bytes: 4096
    exclude-paths:
      - /actuator/**
      - /internal/**
      - /health

  audit:
    enabled: true
    capture-args: true
    capture-result: false
    include-thread: false

  timed:
    enabled: true
    slow-threshold-ms: 500

  alerts:
    enabled: true

  outbound:
    enabled: true
    log-requests: true
    propagate-headers: true

  messaging:
    enabled: true
    propagate-trace: true

  # Auto-skipped when the OpenTelemetry Java Agent is on the JVM.
  sqs:
    enabled: true
    propagate-trace: true

  grpc:
    enabled: true
    propagate-trace: true

  websocket:
    enabled: true
    propagate-trace: true

  database:
    enabled: true
    slow-query-threshold-ms: 500
    log-all-queries: false
    max-query-length: 1000

  user-context:
    enabled: true
    extract-email: true
    extract-roles: true

  errors:
    enabled: true
    fingerprint-depth: 3

  async:
    enabled: true
```
