# Docker compatibility matrix

The `signoz-e2e` suite tests the starter's features thoroughly, but on one Spring Boot version per
module and with the dependency versions this build chooses. This matrix tests what an application
gets instead: a small consumer application, built on the Spring Boot BOM like most services, for
each Spring Boot line and JDK, with the starter version under test. Run it when you change
dependency versions, and before a release.

```bash
mvn install -DskipTests                       # the version under test, into ~/.m2
python3 signoz-e2e/docker-compat/run.py --versions 1.3.1 1.3.2
```

The first version is the baseline. Released versions come from Maven Central. You need Docker and
network access; nothing else is installed on the host.

| Matrix id | Spring Boot | Build JDK | Runtime JDK |
|---|---|---|---|
| `boot2.7-jdk8` | 2.7.18 | 8 | 8 |
| `boot2.7-jdk17` | 2.7.18 | 17 | 17 |
| `boot3.2-jdk17` | 3.2.12 | 17 | 17 |
| `boot3.4-jdk21` | 3.4.13 | 21 | 21 |
| `boot3.5-jdk21` | 3.5.16 | 21 | 21 |
| `boot2.7-jdk8-patched` | 2.7.18 | 8 | 8 |
| `boot3.5-jdk21-patched` | 3.5.16 | 21 | 21 |

The `-patched` rows import `jackson-bom`, `opentelemetry-bom` and `okhttp-bom` before Spring
Boot's BOM, as the 1.3.2 changelog tells BOM users to, so you can see the vulnerable jars that
override removes. Run one row with `--only boot3.5-jdk21`.

## What happens

For each row and version, `run.py`:

1. builds `app/` in a `maven:3.9-eclipse-temurin-<jdk>` container, with your `~/.m2/repository`
   mounted so a locally installed version resolves;
2. starts it in an `eclipse-temurin:<jdk>-jre` container, on a Docker network with an
   OpenTelemetry Collector (`otel/opentelemetry-collector-contrib`) that writes everything it
   receives to `target/collector/otel.jsonl`;
3. sends `GET /work?password=<random secret>` with a `traceparent` header, then stops the
   container with SIGTERM so the exporters flush;
4. checks the response, the console and the collector's file.

| Check | Passes when |
|---|---|
| starts and serves | `/actuator/health` answers and the request succeeds |
| inbound traceparent reused | The request's MDC `trace_id` is the trace ID sent |
| `@Async` keeps the trace (MDC) | The same `trace_id` on Spring Boot's own executor thread |
| RestTemplate propagates traceparent | A call through the auto-configured `RestTemplateBuilder` carries it |
| console is JSON with trace_id | The log lines are JSON and carry the trace ID |
| secret masked in console / exported logs | The secret appears nowhere |
| no errors in console | No `ERROR`, linkage errors or failed exports |
| collector got the request's logs | Exported log records carry the trace ID |
| `@Traced` span exported … | The `@Traced` spans reach the collector in the request's trace, also from the `@Async` thread |
| server span exported under the caller | A `SERVER` span in the request's trace whose parent is the `traceparent`'s span |
| `@Traced` span under the server span | The `@Traced` span's parent is that server span |
| RestTemplate call's server span under it | The `/echo` call's server span hangs under `/work`'s |

Each row also lists the jars in the packaged application that [OSV.dev](https://osv.dev) knows
vulnerabilities for. Most come from the Spring Boot version, not the starter.

A check that passes with the baseline and fails with a later version is a **regression**, and the
run exits non-zero. So does any failure of a later version outside `KNOWN_GAPS` in `run.py`
(empty at present).

## Output

`target/report.json` holds every check and the vulnerable jars. `target/builds/<service>/` holds
each build's log, its dependency list and the service's console.

## Known gaps

None at present. In 1.3.1 and earlier, `@Traced` spans started a trace of their own instead of
joining the request's, because the inbound filter put the trace in the MDC only. A run with such a
baseline shows the two `@Traced` trace checks failing for the baseline only. Builds without
[server spans](../../docs/TRACING.md#server-spans) (1.3.1 and earlier, and 1.3.2 before them) fail
the three server-span checks the same way.

To compare an unreleased change with the version already in `~/.m2`, install the change under a
version of its own instead of overwriting it, for example from a copy of the tree:
`mvn versions:set -DnewVersion=1.3.2-server-spans -DgenerateBackupPoms=false && mvn install -DskipTests`,
then `run.py --versions 1.3.2 1.3.2-server-spans`.
