# Changelog

## 1.3.2

Clears the vulnerabilities Maven Central listings showed for 1.3.1's dependencies, and makes the
starter load on Spring Boot 3.4 and 3.5.

### Upgrading

- **An application on the Spring Boot BOM keeps the Jackson and OpenTelemetry versions Boot
  manages.** The starter's versions below are what a build without the BOM gets, and what scanners
  read from its POM. To run patched versions with the BOM, override Boot's properties with
  `spring-boot-starter-parent`, or import the BOMs before `spring-boot-dependencies`:
  `jackson-bom.version` 2.18.13 or later (2.21.10 or later on the 2.21 line), on Boot 3
  `opentelemetry.version` 1.67.0 or later, and on Boot 2.7 `okhttp.version` 4.12.0 (2.7's 4.9.3
  brings okio 2.8.0). Override OpenTelemetry only with 1.3.2 or later: with 1.3.1 it brings
  OkHttp 5, which fails on Boot's Kotlin, and the application does not start.
- **Without the OpenTelemetry agent, every inbound HTTP request is now exported as a server span**
  (see *Added*): one more span per request. Lower `signoz.tracing.sample-rate`, extend
  `signoz.tracing.server-spans.exclude-paths`, or set `signoz.tracing.server-spans.enabled=false`
  to go back to 1.3.1's behaviour. The span ID in a request's logs and on its response's
  `traceparent` is now that span's.

### Added

- **A `SERVER` span for each inbound HTTP request** (Spring MVC and WebFlux, Boot 2 and 3) when the
  OpenTelemetry Java agent is absent. It is the child of the caller's span from the inbound
  `traceparent`, carries the HTTP semantic-convention attributes (method, route, status code) with
  status `ERROR` on 5xx and escaped exceptions, and is the parent of the request's `@Traced` spans
  and of the next service's server span. Before, the hop's span ID was in the logs and on the wire
  but never exported, so SigNoz showed a missing parent above every request's spans and lost the
  link to the caller. `signoz.tracing.server-spans.enabled` (unset: on, except next to Micrometer
  Tracing or Sleuth with the OpenTelemetry bridge, which create their own) and
  `signoz.tracing.server-spans.exclude-paths` (actuator and health checks by default). With the
  agent nothing changes. See [Server spans](docs/TRACING.md#server-spans).

### Fixed

- **Spring Boot 3.4 and 3.5: the application failed to start** with `ClassNotFoundException:
  org.springframework.boot.task.TaskExecutorCustomizer`. Boot 3.4 removed that type; the `@Async`
  MDC propagation now registers a `ThreadPoolTaskExecutorCustomizer` (Boot 3.2+) instead.
- **Security: vulnerable dependencies.**
  - Jackson 2.14.2, which `logstash-logback-encoder` 7.3 asks for (among others CVE-2026-110879,
    critical), is replaced by 2.18.13, declared directly in the Boot modules.
  - OpenTelemetry 1.34.1 → 1.69.0 (CVE-2026-45292, CVE-2026-118259). Its exporters' OkHttp stays on
    4.x: OkHttp 5 needs Kotlin 2, Spring Boot pins an older Kotlin, and nothing would be exported.
  - Optional dependencies of `signoz-core`, which are only compiled against and never reach an
    application's classpath, moved to patched releases that still run on Java 8: Spring Framework
    5.3.39 and Spring Security 5.7.14 (the last open-source releases of the lines Spring Boot 2.7
    uses), Reactor 3.4.41, Log4j 2.25.4, Micrometer 1.15.12, Kafka clients 3.9.2, AWS SDK 1.12.797.

- **`@Traced` spans were exported in a trace of their own** instead of the request's. The inbound
  filters (servlet and WebFlux) put the request's trace in the MDC only, and spans take their parent
  from the OpenTelemetry context, so every `@Traced` and `SigNozTracer` span started a new trace,
  and outbound calls made inside one carried that trace instead of the request's. Without the
  OpenTelemetry Java agent, the filters now make the request's identity the current OTel context,
  `SigNozTracer` falls back to the trace in the MDC (Kafka, SQS, gRPC and STOMP consumers, reactive
  thread hops), and `TracingTaskDecorator` and `TracingExecutorService` carry the OTel context to
  `@Async` and pool threads. With the agent nothing changes.

### Internal

- The Spring Boot 3 module is built and tested against Spring Boot 3.5.16 (was 3.2.3).
- e2e: server spans on Spring MVC and WebFlux, across two services, and switched off.
- `signoz-e2e/docker-compat`: builds a consumer application on the Spring Boot BOM for Boot 2.7
  (JDK 8 and 17), 3.2, 3.4 and 3.5, runs it next to a real OpenTelemetry Collector in Docker, and
  compares two starter versions check by check, with the vulnerable jars each one ships.

## 1.3.1

Found by testing 1.3.0 on more services. The fixes close values that the services' own regexes had masked; the
masking file keeps each service's field names out of both `application.yml` and the starter.

### Added

- **A masking file per service.** The starter loads `signoz-masking.yml` from the classpath, or the location in
  `signoz.logging.masking-file` (which must then exist), as `signoz.*` settings below the application's own
  configuration. Profiles, `field-strategies` and `field-endings` can live there instead of `application.yml`, and
  the same file can be copied between services. It may hold only `signoz.*` settings and cannot turn masking or the
  starter off (checked after relaxed binding, so `maskEnabled` or `mask_enabled` count too); anything else stops
  startup. See [Logging → Masking](docs/LOGGING.md#masking-sensitive-values).
- **`signoz.logging.field-endings`**: a strategy for every field whose name ends with a given ending (`email: full`
  covers `senderEmail` and `invoicePayerEmail`; `accountNumber: "partial:0:4"` keeps the last four of
  `settlementAccountNumber`). An exact name wins, and when several endings match, the longest does.
- **`secretkey`, `encryptionkey`, `aeskey` and `authorization` join the default `masked-field-suffixes`**, so
  `awsSecretKey`, `encryptionKey` and `merchantAuthorization` are masked without listing them.

### Fixed

- **Security: multi-word values in `name=value` text were masked only up to the first space.** Lombok's
  `toString` writes `Payer(cardholder=ADA LOVELACE, terminalId=…)`, and `LOVELACE` was logged. Inside such a
  structure (the pair follows `(`, `{`, `[` or a comma, which also covers records and `Map.toString()`) the
  value of a sensitive pair now runs across spaces and commas until `; ) } ] " ' \ &`, a line break or a
  comma that starts the next `name=` field. In free text the same applies to names and addresses (fields
  ending in `name`, `holder` or `address`); other values, such as `password=x done`, still end at the space.
  Services that carried a "multi-word-names" `custom-patterns` regex can drop it.

- **Security: a JSON array under a sensitive name was logged as it was.** In JSON inside a log message,
  `"recipients":["a@x","b@x"]` matched no `"name":"value"` pair, so every element showed. Each string or number
  element of an array under a sensitive name is now masked with the field's strategy, plain or escaped.
- **Security: the first field of a nested `toString` was not masked.** In `Request(customer=Customer(email=x,
  …))` the outer, non-sensitive pair took `Customer(email=x` as its value and the inner pair was never
  looked at. 1.0.11 searched for each sensitive name and caught it, so this was a regression; values of
  non-sensitive `name=value` pairs are now searched for further pairs.

## 1.3.0

### Upgrading

- **`signoz.web.log-request-body` now defaults to `false`.** Request bodies are where card data,
  credentials and personal data travel, so capturing them is opt-in. Set it to `true` to keep the
  `requestBody=` part of the access log.
- **`signoz.service-name` and `signoz.environment` are derived when unset.** The service name is
  `OTEL_SERVICE_NAME` (what the OpenTelemetry agent exports under), else `spring.application.name`,
  else `application` as before; the environment is the active Spring profiles, else `default` as
  before. An explicit value, including `SIGNOZ_SERVICE_NAME` in the environment, still wins. Apps
  that set neither but have `spring.application.name` will see that name instead of `application`.

### Added

- **`iso8583` masking profile.** For ISO 8583 integrations: terminal and zone keys (`tmk`, `tpk`, `tsk`,
  `zmk`, `sessionKey`, ZMK components, field 53 key values, key-exchange values) are masked whole,
  and card fields named by ISO number, as ISO field maps and their JSON name them (`"35"`,
  `"field-35"`): 2 keeps BIN and last four; 14, 35, 36, 45, 52, 53 and 55 are masked whole.
  `profiles: [pci, pii, iso8583]` replaces the per-service `field-strategies` lists such services needed.
  See [Logging → Masking](docs/LOGGING.md#masking-sensitive-values).

### Fixed

- **Security: JSON escaped inside a log value was not masked.** A payload logged as a JSON string
  (`"{\"token\":\"…\"}"`) or stored in a string field of another document
  (`{"body":"{\"password\":\"…\"}"}`) reached the console and the export in clear, because the
  `"name":"value"` pass only saw unescaped pairs. Escaped pairs are now masked by name, with the
  field's own strategy, at any depth of escaping. Services that worked around this with a
  `custom-patterns` regex can drop it.

## 1.2.1

### Fixed

- **jPOS: wiped binary fields read `[WIPED]` again when the message has a packager.** A channel attaches
  its packager before it logs, and jPOS hex-decodes a string set on a binary field, so a wiped PIN
  block (52), key field (53) or ICC field (55) came out as junk bytes such as `FFFFFEFF`. Nothing
  leaked, but the value was misleading. The masked copy no longer carries the packager.

## 1.2.0

### Added

- **jPOS (ISO 8583) logs through SLF4J, masked by field number.** `SigNozJposLogListener` is a jPOS
  `LogListener`: declare it in `deploy/00_logger.xml` (or add it to a logger in code) in place of
  `SimpleLogListener` / `DailyLogListener`. Each jPOS event becomes **one** record on the
  `SIGNOZ_JPOS` logger, instead of one record per XML line on stdout, with a one-line summary
  (`ISO8583 send <realm> mti=0200 stan=… rrn=… tid=… fields={…}`) and `iso_event`, `iso_realm`,
  `iso_mti`, `iso_stan`, `iso_rrn`, `iso_tid`, `iso_rc` in the MDC. ISO messages are masked on a
  copy before they are written: fields 2, 35, 45, 102 and 103 keep the first six and last four
  digits; 14, 36, 52, 53, 55, 96, 125 and 127.25 are wiped. Lists are set with `signoz.jpos.protect` /
  `signoz.jpos.wipe` (validated at startup) or per listener in the jPOS XML. Payloads that cannot be
  masked by field (for example a transaction manager `Context`) are left out unless
  `signoz.jpos.include-other-payloads=true`. With `SIGNOZ_JPOS` at DEBUG the masked message is also
  written as jPOS XML, in one record. jPOS 2.x is an optional dependency; nothing changes without it.
  See [Logging → jPOS](docs/LOGGING.md#jpos-iso-8583-logs).

## 1.1.0

### Upgrading from 1.0.x

- **Trace MDC keys are now `trace_id` / `span_id` / `trace_flags` on every path.**
  The Kafka, SQS, gRPC and STOMP consumers used to write camelCase `traceId` /
  `spanId` / `traceFlags` (the HTTP filter already wrote the snake_case keys).
  Update log patterns such as `%X{traceId}` and saved SigNoz queries. The starter
  still *reads* the camelCase keys as a fallback, so application code that writes
  them keeps propagating. (#5)
- **WebFlux apps on Spring Boot 3** get Reactor's automatic context propagation
  enabled by default, so handler logs keep their trace IDs after thread hops. Opt
  out with `signoz.web.reactive-context-propagation=false`. The Boot 3 module now
  depends on `io.micrometer:context-propagation` (small, no transitive
  dependencies). (#4)
- **Spring Boot 3 metrics now use the starter's OTLP registry** (`signoz.endpoint`, exporter
  headers, `signoz.*` resource attributes) instead of Spring Boot's, so
  `management.otlp.metrics.export.*` no longer applies. Declare your own `OtlpMeterRegistry`
  bean to keep a custom setup. See *Fixed* below.
- **The servlet `UserContextMdcFilter`** is registered only in servlet web apps; it
  was previously registered in every application. (#4)
- **Logback JSON console output fails closed:** if masking throws, the line's
  content is withheld instead of being written unmasked. (#8)
- **`signoz-ingestion-key` is never sent to a non-SigNoz backend** (when
  `signoz.exporter.backend` is not `signoz`); a warning is logged once. (#14)
- **`access_token`, `refresh_token`, `id_token` and `client_secret` are now masked by
  default**, wherever field masking applies, including query strings and bodies. The OAuth
  authorization `code` is not, because the name is too generic and masking it would
  hide error codes. To mask it, add `code` to `signoz.logging.masked-fields`, which
  replaces the default list, so include the other fields too.

### Added

- **Spring WebFlux support**: reactive `WebFilter`s for trace IDs
  (`X-Request-ID` / `traceparent` response headers), HTTP access logging with
  masked, bounded bodies, and user context from `ReactiveSecurityContextHolder`.
  `WebClient` propagation reads the request's IDs from the Reactor context. (#4)
- **Native Log4j2 support**: masked JSON console layout, OTLP log export, error
  fingerprinting and sampling, applied automatically when Log4j2 is the logging
  backend. (#6, merged via #17)
- **Grafana support** (Loki, Tempo, Mimir; Grafana Cloud or self-hosted): new
  `signoz.exporter.*` settings for the OTLP protocol (`grpc` or `http/protobuf`),
  a `backend` preset (`signoz`, `grafana-cloud`, `otlp`), per-signal endpoints and
  Basic auth, used by logs, traces and both metrics paths. Defaults are unchanged:
  OTLP gRPC to `signoz.endpoint`. (#14)
- **Different backends per environment** (for example dev → Grafana, prod →
  SigNoz) with Spring profiles or environment variables. (#14)
- **Logs linked to traces**: exported OTLP log records carry their trace and span
  IDs, so SigNoz and Grafana link logs to traces without the OTel agent. (#14)
- The startup summary prints the resolved export settings (never credentials).
  (#14)

### Fixed

- **Security:** the Logback JSON console output did not mask sensitive fields
  inside a JSON payload logged as the message (for example
  `log.info("login {}", body)`), and a message ending in `password=…` could
  truncate the rest of the JSON line. (#8)
- **Agentless trace propagation:** outbound RestTemplate, WebClient, gRPC, SQS and
  STOMP calls made while serving an HTTP request carried no `traceparent`, because
  the HTTP filter's snake_case MDC keys were not read. (#4)
- **Kafka without the OTel agent:** the producer sent no trace context unless an
  OTel span was active; the consumer now reads `traceparent` and falls back to the
  legacy headers. (#5)
- Malformed MDC values no longer produce an invalid `traceparent` header. (#5)
- WebFlux: MDC values from one request can no longer leak into another request's
  logs on the same thread. (#4)
- **Security:** the Logback JSON console output wrote lists and nested values
  under a sensitive key (for example `kv("token", List.of(a, b))`) in clear, and
  `token=[a, b]` in a message was masked only up to the first comma. With a
  custom prefix, arrays and objects were not masked at all. (#13)
- **Security:** HTTP request logging wrote the query string unmasked in the servlet
  and WebFlux filters, so a request such as `?token=abc` put the secret in the
  logs. `signoz.web.log-query-string` is on by default. Sensitive parameters are now
  masked using the same field names and strategies as bodies.
- **Security:** outbound RestTemplate and WebClient logging (`SIGNOZ_OUTBOUND`) wrote the full
  request URL, so `?access_token=abc` reached plain-text appenders in clear, and a client
  exception that quoted the URL repeated it. `signoz.outbound.log-requests` is on by default.
  The logged URL now has sensitive query parameters masked the same way as inbound requests,
  user info (`https://user:pass@host`) replaced with `***` and the fragment dropped; the URL
  inside a logged exception message is masked too. A `TracingRestTemplateInterceptor` or
  `TracingWebClientFilter` built without a `MaskingRegistry` (for example through its
  single-argument constructor) masks with the default rules instead of logging the query as is.
- **WebClient on Spring Boot 3.2+:** with `signoz.outbound.log-requests` on (the
  default), every successful `WebClient` call failed with `NoSuchMethodError:
  ClientResponse.rawStatusCode()`, because Spring Framework 6.1 removed that method. The
  status is now read in a way that works on Spring 5 and 6, including non-standard codes
  such as 499; if it can't be read, `-1` is logged and the call is unaffected.
- **RestTemplate on Spring Framework 7 (Spring Boot 4):** the outbound interceptor
  called `ClientHttpResponse.getRawStatusCode()`, which Spring 7.0 removed, so with
  outbound logging on every `RestTemplate` call would fail with `NoSuchMethodError`.
  It is still present (deprecated for removal) in Spring 6.2. Both outbound clients
  now read the status in a way that works on Spring 5, 6 and 7, and logging the
  status can no longer fail the call.
- **WebFlux access log and WebSocket handshake on Spring Framework 7 (Spring Boot 4):**
  `HttpLoggingWebFilter` read `ServerHttpResponse.getRawStatusCode()` and, with
  `signoz.web.log-headers` on, iterated `HttpHeaders` as a map; the WebSocket handshake
  interceptor called `HttpHeaders.get(Object)`. Spring 7.0 removed all three, so each
  logged WebFlux request, and each WebSocket handshake, would fail with
  `NoSuchMethodError`. They now use calls that exist on Spring 5, 6 and 7. Every Spring
  API that `signoz-core` calls was checked against the Spring 7.0 jars.
- **Security:** `Cookie` and `Set-Cookie` headers were logged in clear when
  `signoz.web.log-headers` was on, in both the servlet and WebFlux access logs. `cookie`
  and `set-cookie` are now in the default `masked-fields`. If you set `masked-fields`
  yourself, add them to your list.
- **Security:** field names matched only as listed, apart from case. `access_token` in
  `masked-fields` left `accessToken` and `access-token` in clear, and names no list
  anticipates, such as `auth_token`, `clientSecret` or `X-Amz-Signature`, were never masked.
  Names are now compared ignoring `_`, `-` and `.`, and any name ending in one of the new
  `signoz.logging.masked-field-suffixes` (`token`, `secret`, `password`, `passwd`, `apikey`,
  `signature`, `privatekey`) is masked in full unless it has its own entry. This applies
  wherever fields are masked by name: JSON, `key=value`, query strings, headers, MDC, XML and
  `ObjectMasker`. Set `masked-field-suffixes: []` to keep the previous behaviour; note that
  names such as `nextPageToken` are now masked by default.
- **Security:** a secret nested in a percent-encoded query value was logged in clear, because
  no pattern matches the encoded text. The common case is an OAuth
  `redirect_uri=https%3A%2F%2Fapp%2Fcb%3Faccess_token%3D...`; a card number written as
  `4111+1111+1111+1111` was missed the same way. Inbound and outbound HTTP logs now decode
  such a value (up to three levels of nesting), mask its content with the usual rules and log
  it re-encoded. Values with nothing to mask are logged exactly as they arrived.
- **Startup crash without Micrometer:** an application without Actuator or
  `micrometer-core` failed to start with `ClassNotFoundException: MeterRegistry`.
  `@Timed` and `@AlertOnFailure` now log without it, as documented; metrics are
  still recorded when a `MeterRegistry` bean exists.
- **Spring Boot 2 applications built with Gradle failed to start.** The Spring Boot 2
  starter needs `logstash-logback-encoder` 7.3, the last version that works with Logback 1.2,
  but `signoz-core` asked for 7.4. Maven picked 7.3; Gradle picks the highest version, 7.4,
  which calls a Logback 1.3 method, so the first JSON log line threw `NoSuchMethodError` and
  startup failed. Every module now uses 7.3, which works with Logback 1.2 to 1.4.
- **WebClient calls were often not traced.** The starter's `WebClientCustomizer` bean was
  declared with return type `Object`, so Spring Boot only found it if it already existed when
  a `WebClient.Builder` was created. A builder injected into an application bean (the usual
  case) missed it: those calls carried no `traceparent` or `X-Request-ID` and were not logged.
  Affects Spring MVC and WebFlux applications alike.
- **User context on Spring MVC never appeared.** The servlet `UserContextMdcFilter` ran before
  Spring Security's filter chain, so it always found the request unauthenticated and added no
  `userId`, `userEmail` or `userRoles`. It now runs after the chain (order 0), as the WebFlux
  filter already did.
- **`userId` for Spring Security's `User` principal was its `toString()`**, a description
  including the account's authorities, because `User` has neither `getEmail()` nor `getName()`.
  When the configured `signoz.user-context.principal-field` is not available, `userId` is now
  `Authentication.getName()`: the username, or the name of an OAuth2 or `Principal` principal.
- **STOMP `@MessageMapping` handlers had no trace in their logs.** Spring's client-inbound
  channel runs handlers on its own executor, but the MDC was set on the thread that sent the
  frame into the channel. It is now also set on the handler's thread, from the frame's
  `traceparent` or the one captured at the handshake.
- **STOMP frames from the broker were dropped while a trace was active.** To add
  `traceparent`, the outbound interceptor re-wrapped each server-to-client message as a STOMP
  message. Spring only converts broker messages (the CONNECTED reply, MESSAGE frames to
  subscribers) when they are not already STOMP messages, so with a trace in the MDC it failed
  with "Missing STOMP command", dropped the frame and closed the session. A
  `SimpMessagingTemplate.convertAndSend(...)` from an HTTP request, which has the request's
  trace, lost every subscriber's frame. The header is now added without changing the message's
  type.
- **The `pci` profile and `field-strategies` did not apply inside JSON bodies.** The free-text
  card-number pattern ran first, so a PAN under `cardPan` became `[card-number-redacted]` and
  the field's partial mask was applied to that placeholder (`[card-************ted]`) instead of
  keeping the BIN and last four. Field rules now run before the free-text patterns.
- **Startup warnings in applications with a `DataSource`.** Spring Boot 3.2 logged that
  `SigNozDatabaseAutoConfiguration` and `SigNozDatabaseProperties` were "not eligible for getting
  processed by all BeanPostProcessors". The slow-query post-processor is now declared so that
  nothing is created early.
- **The starter never created its OTLP metrics registry.** `SigNozMetricsConfig` was registered as
  a plain bean, so its `otlpMeterRegistry()` factory method was never called. On Spring Boot 2 no
  metrics were exported at all. On Spring Boot 3, Spring Boot's own registry exported them instead,
  ignoring `signoz.endpoint`, the exporter headers (so SigNoz Cloud and Grafana Cloud rejected
  them) and the `service.version` and `deployment.environment` attributes. The registry is now
  registered by `SigNozMetricsAutoConfiguration`, and the `@Timed` and `@AlertOnFailure` aspects
  use the only or primary `MeterRegistry`. Before, an application with two registries and no
  primary one failed to start.
- **Metrics on Spring Boot 2 cannot carry headers.** Micrometer 1.9's OTLP registry has no way to
  send them, so the starter now warns at startup when the ingestion key or Basic auth is
  configured ([Metrics](docs/METRICS.md#jvm-and-http-metrics)).
- **WebFlux handlers behind Spring Security logged without trace IDs** on Spring Boot 2 (and on
  Spring Boot 3 with `signoz.web.reactive-context-propagation=false`) when
  `signoz.user-context.enabled=false`. Spring Security's filter chain loads the session on another
  thread, and only the user-context filter put the IDs back afterwards. A new
  `MdcRestoringWebFilter`, last in the chain, now restores them before every handler.
- **`@SigNozLog` compiler warning:** builds at Java 11 and later warned "Supported source version
  'RELEASE_8' from annotation processor ... less than -source". The processor now supports the
  running compiler's version.

### Internal

- Regression test for the `maskedArgumentAspect` circular reference (issue #1).
  (#3)
- Tests run on JDK 21 (Byte Buddy 1.18.14, test scope only). (#3)
- The servlet `TraceIdMdcFilter` shares its trace-ID logic with the WebFlux filter
  (`TraceIdentity`). (#5)
- Each Boot module also runs a test suite with Log4j2 as the real logging backend.
  (#6)
- The Logback JSON encoder no longer masks the message and MDC twice; a typical
  event encodes about 30% faster. (#13)
- Masking tests build planted secrets at runtime so secret scanners don't flag
  them. (#10, #11, #12, #15, #16)
- End-to-end tests (`mvn verify -Pe2e`, see `signoz-e2e/README.md`): two services calling
  each other over HTTP, Kafka, SQS, gRPC and STOMP check every feature alone and together, on
  Spring Boot 2 and 3, Spring MVC and WebFlux, Logback and Log4j2, with and without the
  OpenTelemetry Java agent, against each exporter backend. They found the problems fixed above.
- Documentation reorganised: the README is now a short landing page, with task-focused
  guides under `docs/` (exporting, logging, tracing, web, metrics, annotations,
  customizing). `CONTRIBUTING.md` (for people) and `AGENTS.md` (for AI coding agents)
  describe how to build, test and contribute. The masking `profiles` and
  `field-strategies` properties are now documented.
