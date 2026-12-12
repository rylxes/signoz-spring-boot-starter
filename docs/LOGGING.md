# Logging

What the starter does to your logs: where they go, what's on each line, how sensitive values are
masked, and how to tune volume. Properties are listed in full in the
[configuration reference](CONFIGURATION.md#logging-properties-signozlogging).

- [Output: console JSON and OTLP export](#output-console-json-and-otlp-export)
- [Fields on each log line](#fields-on-each-log-line)
- [Logback and Log4j2](#logback-and-log4j2)
- [Using your own logback-spring.xml](#using-your-own-logback-springxml)
- [Masking sensitive values](#masking-sensitive-values)
- [jPOS (ISO 8583) logs](#jpos-iso-8583-logs)
- [Log sampling](#log-sampling)
- [Error fingerprinting](#error-fingerprinting)

---

## Output: console JSON and OTLP export

`signoz.logging.mode` picks where logs go:

| Mode | Console | OTLP export |
|---|---|---|
| `BOTH` (default) | JSON | Yes |
| `JSON` | JSON | No |
| `OTLP` | Unchanged | Yes |

In JSON mode the starter replaces Spring Boot's default console appender (`CONSOLE` for Logback,
`Console` for Log4j2) unless your configuration already writes JSON. Each event becomes one JSON
object with `@timestamp`, `message`, `logger`, `thread`, `level`, the MDC fields below, and any
structured arguments you log.

When the [OpenTelemetry Java agent](EXPORTING.md#with-the-opentelemetry-java-agent) exports logs,
the starter leaves OTLP log export to it.

**Clean by default.** Spring Boot publishes internal bootstrap variables (`CONSOLE_LOG_PATTERN`,
`FILE_LOG_PATTERN`, `PID`, …) into the Logback `LoggerContext`, and Logstash's encoder would emit
them as top-level fields on every line. The starter turns that off. If you publish your own
`LoggerContext` properties and want them on every event, opt back in:

```yaml
signoz:
  logging:
    include-context: true   # default: false
```

---

## Fields on each log line

These MDC fields are added for you, and appear in the JSON output and on exported log records:

| Field | When | Source |
|---|---|---|
| `requestId` | During an HTTP request, or a Kafka / SQS / gRPC / STOMP message | Inbound `X-Request-ID`, else the trace ID |
| `trace_id`, `span_id`, `trace_flags` | Same as above | Active span, else inbound `traceparent`, else new IDs. See [Tracing](TRACING.md#how-a-requests-identity-is-chosen) |
| `userId`, `userEmail`, `userRoles` | Authenticated requests, when Spring Security is present | See [User context](WEB.md#user-context) |
| `errorId` | ERROR events with an exception | See [Error fingerprinting](#error-fingerprinting) |

The trace keys use the same snake_case names as the OpenTelemetry agent, so one SigNoz query finds
a trace's logs whichever protocol each hop used.

> **Upgrading from 1.0.x:** the Kafka, SQS, gRPC and STOMP consumers used to write camelCase
> `traceId` / `spanId` / `traceFlags`. Update log patterns such as `%X{traceId}` and saved
> queries. See the [changelog](../CHANGELOG.md).

---

## Logback and Log4j2

Every logging feature works on both Logback (Spring Boot's default) and Log4j2. The starter detects
the active backend at startup and configures that one.

| Feature | Logback | Log4j2 |
|---|---|---|
| JSON console output | `SigNozJsonEncoder` (`SIGNOZ_JSON`) | `SigNozLog4j2JsonLayout` (`SIGNOZ_JSON`), same field names |
| Masking | Yes | Yes, applied to each value before serialisation |
| OTLP log export | `OtlpLogbackAppender` (`SIGNOZ_OTLP`) | `OtlpLog4j2Appender` (`SIGNOZ_OTLP`) |
| Error fingerprinting (`errorId`) | In the MDC, via a turbo filter | Added to the JSON line and OTLP record for ERROR events with an exception |
| Log sampling | Turbo filter | Context-wide Log4j2 filter |
| MDC trace fields | Yes | Yes (the SLF4J MDC is Log4j2's ThreadContext) |

To switch a project to Log4j2, exclude Spring Boot's default logging starter and add
`spring-boot-starter-log4j2`:

```xml
<dependency>
    <groupId>io.github.rylxes</groupId>
    <artifactId>signoz-spring-boot3-starter</artifactId>
    <version>1.3.0</version>
    <exclusions>
        <exclusion>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-logging</artifactId>
        </exclusion>
    </exclusions>
</dependency>

<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-log4j2</artifactId>
</dependency>
```

As with any Spring Boot Log4j2 setup, exclude `spring-boot-starter-logging` from every other
starter that pulls it in, so Logback and `log4j-to-slf4j` are not on the classpath.

---

## Using your own logback-spring.xml

Include the bundled configuration and reference its appenders:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
    <include resource="logback-signoz.xml"/>

    <!-- Your additional appenders here -->
    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="SIGNOZ_JSON"/>
    </root>
</configuration>
```

`logback-signoz.xml` activates the JSON encoder and OTLP appender according to
`signoz.logging.mode`, and sets `<includeContext>false</includeContext>` on the encoder (see
[Clean by default](#output-console-json-and-otlp-export)).

---

## Masking sensitive values

Masking applies wherever the starter writes a value: log messages, JSON payloads in messages,
structured arguments, MDC values, HTTP headers, query strings and bodies, outbound URLs and audit
entries. It never changes the values your code sees. Switch it off entirely with
`signoz.logging.mask-enabled: false`.

**Masked by default.** These field names are replaced with `***`:
`password`, `passwd`, `secret`, `token`, `apikey`, `api_key`, `creditcard`, `cardnumber`,
`card_number`, `cvv`, `ssn`, `authorization`, `x-api-key`, `x-auth-token`, `access_token`,
`refresh_token`, `id_token`, `client_secret`, `cookie`, `set-cookie`. Free-text patterns also catch `password=…`,
`Bearer …` tokens, 16-digit card numbers and US SSNs in messages.

**How names match.** Names are compared ignoring case, `_`, `-` and `.`, so `access_token` also
covers `accessToken` and `access-token`. Any other name *ending* in `token`, `secret`, `password`,
`passwd`, `apikey`, `signature`, `privatekey`, `secretkey`, `encryptionkey`, `aeskey` or `authorization` is
masked too (`auth_token`, `clientSecret`,
`X-Amz-Signature`); names that only start with or contain those words (`tokenType`,
`passwordPolicy`) stay visible. Change the endings with `signoz.logging.masked-field-suffixes`, or
set it to `[]` to turn suffix matching off. Pagination cursors such as `nextPageToken` are masked
by this rule.

**Adding fields.** `signoz.logging.masked-fields` *replaces* the default list, so copy the
defaults you want to keep:

```yaml
signoz:
  logging:
    masked-fields:
      - password
      - token
      - authorization
      # …the rest of the defaults you want…
      - myPrivateField
```

**Keeping part of a value.** `signoz.logging.field-strategies` sets the strategy for one field:
`full`, `partial:<prefix>:<suffix>` (keep that many leading and trailing characters), `partial`
(same as `partial:2:2`) or `regex:<pattern>` (mask every match). An invalid spec fails startup
rather than silently disabling masking.

```yaml
signoz:
  logging:
    field-strategies:
      cardPan: "partial:6:4"    # 506105******6567
      clearPin: "full"
```

**Curated profiles.** `signoz.logging.profiles` adds field sets for common compliance needs:
`pci` (card numbers keep BIN and last four; PIN, track, chip data, CVV and expiry are masked whole)
and `pii` (government IDs such as SSN, BVN, NIN, tax and passport numbers; bank account numbers;
email, phone and address; date of birth; personal names). Profiles are applied on top of
`masked-fields`, and `field-strategies` wins over both.

`iso8583` is for ISO 8583 integrations: terminal and zone keys (`tmk`, `tpk`, `tsk`, `zmk`,
`sessionKey`, `compKey1`, `compKey2`, `field53Tmk`/`Tsk`/`Tpk`, `decryptedTmk`, `keyUnderParent`,
`parentKey`) are masked whole, and so are card fields named by ISO number, as ISO field maps and
their JSON name them (`"35"`, `"field-35"`): 14, 35, 36, 45, 52, 53 and 55. Field 2 (the PAN)
keeps BIN and last four. It is opt-in because bare numeric names would mask unrelated values in
other applications.

```yaml
signoz:
  logging:
    profiles: [pci, pii]          # a card processor talking ISO 8583 adds iso8583
```

**Name endings.** `signoz.logging.field-endings` gives a strategy to every field whose name *ends* with a given
ending, so one entry covers the spellings a service uses (`senderEmail`, `invoicePayerEmail`, `linking_email`).
Endings are compared like field names; an exact name in `field-strategies`, `masked-fields` or a profile wins.

```yaml
signoz:
  logging:
    field-endings:
      email: full
      accountNumber: "partial:0:4"   # ******6789
```

**A masking file per service.** Masking settings can live in their own file instead of `application.yml`: put a
`signoz-masking.yml` on the classpath (`src/main/resources/`) and the starter loads it, or point
`signoz.logging.masking-file` at another location (`file:/config/signoz-masking.yml`, for example a mounted
ConfigMap), which must then exist. The file holds ordinary `signoz.*` settings, so it can be copied between services
that log the same fields:

```yaml
# signoz-masking.yml
signoz:
  logging:
    profiles: [pci, pii]
    field-strategies:
      cardholder: full
      craccount: "partial:0:4"
    field-endings:
      email: full
```

It sits below the application's own configuration: `application.yml` and environment variables still win, and map
settings (`field-strategies`, `field-endings`) merge entry by entry. The file may hold only `signoz.*` settings and
cannot turn masking or the starter off; an unreadable file, another setting, or `mask-enabled: false` stops the
application rather than leaving it to log in clear.

**Multi-word values.** In `name=value` text as Lombok's `toString` and `Map.toString()` write it
(`Payer(cardholder=ADA LOVELACE, terminalId=…)`, records' `Name[…]` too), a sensitive value is masked up to
the next `name=` field or closing bracket, so both words are masked, including the first field of a nested
object. In free text, names and addresses (fields ending in `name`, `holder` or `address`) are masked up to the
next `, ; )` or line end; other values end at the first space.

**Escaped JSON.** A JSON document logged as a string, or stored in a string field of another
document, reaches the log escaped: `{"body":"{\"token\":\"…\"}"}`. Its pairs are masked by name like
any others, at any depth of escaping, so no custom pattern is needed for them.

**Custom patterns** mask text in free-form messages:

```yaml
signoz:
  logging:
    custom-patterns:
      - name: awsKey
        regex: "AKIA[A-Z0-9]{16}"   # the whole match becomes ***
```

For code-level options (`@Masked` on parameters, a custom `MaskingRegistry` bean) see
[Annotations](ANNOTATIONS.md#masked--sensitive-parameters) and
[Customizing](CUSTOMIZING.md#custom-masking-registry).

---

## jPOS (ISO 8583) logs

jPOS's own listeners write multi-line XML to stdout or to files. A log collector that reads stdout
turns every line into its own record, so one ISO message arrives as dozens of records, and nothing
masks the card data in them. With jPOS 2.x on the classpath, `SigNozJposLogListener` sends each jPOS
event through SLF4J as **one** record instead, after masking ISO messages by field number.

Declare it in `deploy/00_logger.xml` in place of `SimpleLogListener` and `DailyLogListener`:

```xml
<logger name="Q2" class="org.jpos.q2.qbean.LoggerAdaptor">
  <log-listener class="io.signoz.springboot.jpos.SigNozJposLogListener"/>
</logger>
```

or add it to a logger built in code, using the starter's bean:

```java
Logger logger = new Logger();
logger.addListener(sigNozJposLogListener);   // injected SigNozJposLogListener
channel.setLogger(logger, "nibss-channel");
```

Attach it to channels, muxes and the transaction manager, not to a packager: a packager logger
writes the raw packed bytes.

A channel `send` becomes:

```
ISO8583 send channel/10.0.0.1:5000 mti=0200 stan=000123 rrn=000000000042 tid=2FLW0001 fields={0=0200, 2=539983******0001, 3=000000, 4=000000001000, 11=000123, 14=[WIPED], 35=539983******0001D***********, 37=000000000042, 41=2FLW0001, 52=[WIPED], 55=[WIPED]}
```

with `iso_event`, `iso_realm`, `iso_mti`, `iso_stan`, `iso_rrn`, `iso_tid` and `iso_rc` in the MDC, so
the JSON line carries them as fields to filter and group on. Levels: `error` and exception tags are
ERROR, events carrying an exception and `peer-disconnect` are WARN, everything else INFO. With
`SIGNOZ_JPOS` at DEBUG the masked message is also written as jPOS XML, in one record.

**Masking.** The listener masks a copy; the message jPOS holds is never changed.

- *Protect* (`2, 35, 45, 102, 103` by default): keep the first six and last four digits of a value of
  13 or more digits, mask the rest, and mask everything after a track separator (`=`, `D`, `^`).
  Binary values are wiped.
- *Wipe* (`14, 36, 52, 53, 55, 96, 125, 127.25` by default): replaced with `[WIPED]`. A subfield path
  through a field that is not a submessage wipes the whole field.
- Payloads that are not ISO messages, strings or exceptions (a transaction manager `Context`, for
  example) cannot be masked by field, so only their class name is written unless
  `signoz.jpos.include-other-payloads=true`.

The lists come from `signoz.jpos.protect` / `signoz.jpos.wipe`, or per listener from the jPOS XML,
space-separated as in `ProtectedLogListener`:

```xml
<log-listener class="io.signoz.springboot.jpos.SigNozJposLogListener">
  <property name="protect" value="2 35 45"/>
  <property name="wipe" value="14 52 53 55 127.25"/>
</log-listener>
```

The line then goes through the same JSON encoder and field masking as every other log line.
Properties: [Configuration → jPOS](CONFIGURATION.md#jpos-properties-signozjpos).

---

## Log sampling

Reduce log volume in high-traffic environments. ERROR and WARN always pass; other levels are kept
with the given probability. Off by default.

```yaml
signoz:
  logging:
    sampling:
      enabled: true
      rate: 0.1               # keep 10% of INFO/DEBUG logs
      always-log-levels:
        - ERROR
        - WARN
```

---

## Error fingerprinting

When you log at ERROR with an exception, the starter adds an `errorId`: a SHA-256 hash of the
exception type and its top stack frames. The same failure always gets the same ID, so you can group
and count identical errors in SigNoz.

```yaml
signoz:
  errors:
    enabled: true
    fingerprint-depth: 3   # stack frames included in the hash
```
