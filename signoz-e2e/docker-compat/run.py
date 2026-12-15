#!/usr/bin/env python3
"""Docker compatibility matrix for the starter.

Builds a small consumer application (app/) the way users build one, on the Spring Boot BOM,
for each Spring Boot line and JDK below, once with each starter version given. Each build runs
in its own container next to a real OpenTelemetry Collector, takes one request, and is stopped
with SIGTERM so the exporters flush. The checks then read the console and what the collector
received. A check that passes with the first (baseline) version and fails with a later one is
reported as a regression. The vulnerable jars (OSV.dev) in each packaged application are
listed too, so the versions can be compared the way an image scanner sees them.

    python3 run.py --versions 1.3.1 1.3.2          # baseline from Maven Central, then the new one
    python3 run.py --versions 1.3.2 --only boot3.5-jdk21

Needs Docker and network access. Builds reuse ~/.m2, so `mvn install` the version under test
first. Output goes to target/ (report.json, each service's console, the collector's file).
"""
import argparse
import json
import os
import pathlib
import re
import secrets
import shutil
import subprocess
import sys
import time
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
TARGET = HERE / "target"
NETWORK = "signoz-compat"
COLLECTOR = "signoz-compat-collector"
COLLECTOR_IMAGE = "otel/opentelemetry-collector-contrib:0.141.0"

# The -patched rows import these BOMs before Spring Boot's, as the changelog tells BOM users to.
PATCHED_2 = {"patched": "true", "jackson.patch": "2.18.13", "otel.patch": "1.69.0", "okhttp.patch": "4.12.0"}
PATCHED_3 = {"patched": "true", "jackson.patch": "2.21.10", "otel.patch": "1.69.0", "okhttp.patch": "4.12.0"}

# id, Spring Boot version, starter, build JDK, runtime JDK, --release, extra build properties
MATRIX = [
    ("boot2.7-jdk8", "2.7.18", "signoz-spring-boot2-starter", "8", "8", "8", {}),
    ("boot2.7-jdk17", "2.7.18", "signoz-spring-boot2-starter", "17", "17", "8", {}),
    ("boot3.2-jdk17", "3.2.12", "signoz-spring-boot3-starter", "17", "17", "17", {}),
    ("boot3.4-jdk21", "3.4.13", "signoz-spring-boot3-starter", "21", "21", "17", {}),
    ("boot3.5-jdk21", "3.5.16", "signoz-spring-boot3-starter", "21", "21", "17", {}),
    ("boot2.7-jdk8-patched", "2.7.18", "signoz-spring-boot2-starter", "8", "8", "8", PATCHED_2),
    ("boot3.5-jdk21-patched", "3.5.16", "signoz-spring-boot3-starter", "21", "21", "17", PATCHED_3),
]

# Checks that may fail without failing the run: reported as GAP and compared between versions.
# Empty since @Traced spans join the request's trace (1.3.1 and earlier fail those two checks) and
# requests are exported as server spans (1.3.2 builds before that fail the last three).
KNOWN_GAPS = set()

# Console text that means something went wrong at startup or while handling the request.
BAD_CONSOLE = re.compile(
    r"NoClassDefFoundError|NoSuchMethodError|ClassNotFoundException|ExceptionInInitializerError"
    r"|AbstractMethodError|IncompatibleClassChangeError|APPLICATION FAILED TO START"
    r"|Failed to export|\"level\":\"ERROR\"|\bERROR\b")


def sh(*args, check=True, capture=True, timeout=None):
    res = subprocess.run(list(args), text=True, timeout=timeout,
                         stdout=subprocess.PIPE if capture else None,
                         stderr=subprocess.STDOUT if capture else None)
    if check and res.returncode != 0:
        raise RuntimeError("%s failed (%d):\n%s" % (" ".join(args[:4]), res.returncode,
                                                    (res.stdout or "")[-4000:]))
    return res


def start_collector():
    out = TARGET / "collector"
    out.mkdir(parents=True, exist_ok=True)
    os.chmod(out, 0o777)
    sh("docker", "rm", "-f", COLLECTOR, check=False)
    sh("docker", "network", "create", NETWORK, check=False)
    sh("docker", "run", "-d", "--name", COLLECTOR, "--network", NETWORK,
       "-v", "%s:/etc/otelcol-contrib/config.yaml:ro" % (HERE / "collector-config.yaml"),
       "-v", "%s:/out" % out, COLLECTOR_IMAGE)
    return out / "otel.jsonl"


def stop_collector():
    sh("docker", "rm", "-f", COLLECTOR, check=False)
    sh("docker", "network", "rm", NETWORK, check=False)


def build(combo, version, build_dir):
    cid, boot, starter, build_jdk, _, release, extra = combo
    shutil.rmtree(build_dir, ignore_errors=True)
    build_dir.mkdir(parents=True)
    m2 = pathlib.Path.home() / ".m2" / "repository"
    res = sh("docker", "run", "--rm",
             "-v", "%s:/root/.m2/repository" % m2, "-v", "%s:/src:ro" % (HERE / "app"),
             "-v", "%s:/build" % build_dir, "-w", "/src",
             "maven:3.9-eclipse-temurin-%s" % build_jdk,
             "mvn", "-B", "-q", "package", "dependency:list",
             "-Dboot.version=" + boot, "-Dsignoz.version=" + version,
             "-Dstarter=" + starter, "-Djava.release=" + release, "-Dbuild.dir=/build",
             "-DincludeScope=runtime", "-DoutputFile=/build/deps.txt",
             *["-D%s=%s" % kv for kv in sorted(extra.items())],
             check=False, timeout=1800)
    (build_dir / "build.log").write_text(res.stdout or "")
    return res.returncode == 0


def free_port():
    import socket
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def http_get(url, headers=None, timeout=15):
    req = urllib.request.Request(url, headers=headers or {})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.read().decode()


def run_service(combo, version, build_dir, service):
    """Starts the app, sends the request, stops it. Returns (response, console, error)."""
    runtime_jdk = combo[4]
    name = "signoz-compat-" + re.sub(r"[^a-z0-9]+", "-", service.lower())
    port = free_port()
    sh("docker", "rm", "-f", name, check=False)
    sh("docker", "run", "-d", "--name", name, "--network", NETWORK,
       "-p", "127.0.0.1:%d:8080" % port, "-v", "%s:/app:ro" % build_dir,
       "eclipse-temurin:%s-jre" % runtime_jdk,
       "java", "-jar", "/app/app.jar",
       "--server.port=8080",
       "--spring.application.name=" + service,
       "--signoz.endpoint=http://%s:4317" % COLLECTOR)
    trace_id, parent_id = secrets.token_hex(16), secrets.token_hex(8)
    canary = "s3cret" + secrets.token_hex(4)
    response, error = None, None
    try:
        deadline = time.time() + 180
        while True:
            try:
                if http_get("http://127.0.0.1:%d/actuator/health" % port, timeout=3)[0] == 200:
                    break
            except Exception:
                pass
            state = sh("docker", "inspect", "-f", "{{.State.Running}}", name).stdout.strip()
            if state != "true":
                error = "container exited during startup"
                break
            if time.time() > deadline:
                error = "not healthy after 180 s"
                break
            time.sleep(1)
        if error is None:
            _, body = http_get("http://127.0.0.1:%d/work?password=%s" % (port, canary),
                               {"traceparent": "00-%s-%s-01" % (trace_id, parent_id)})
            response = json.loads(body)
            time.sleep(3)
    except Exception as e:  # noqa: BLE001 - reported as a failed check
        error = "request failed: %s" % e
    finally:
        sh("docker", "stop", "-t", "30", name, check=False, timeout=60)
        console = sh("docker", "logs", name, check=False).stdout or ""
        sh("docker", "rm", "-f", name, check=False)
    return dict(response=response, console=console, error=error,
                trace_id=trace_id, parent_id=parent_id, canary=canary)


def json_lines(text):
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("{"):
            try:
                yield json.loads(line)
            except ValueError:
                pass


# OTLP JSON span kind for SERVER.
SPAN_KIND_SERVER = 2


def collector_records(path, service):
    """Log bodies with their trace IDs, and spans (name, kind, trace, span and parent IDs), for one
    service."""
    logs, spans = [], []
    if not path.exists():
        return logs, spans
    for doc in json_lines(path.read_text()):
        for kind, scopes_key, items_key in (("resourceLogs", "scopeLogs", "logRecords"),
                                            ("resourceSpans", "scopeSpans", "spans")):
            for res in doc.get(kind, []):
                attrs = {a["key"]: a["value"].get("stringValue")
                         for a in res.get("resource", {}).get("attributes", [])}
                if attrs.get("service.name") != service:
                    continue
                for scope in res.get(scopes_key, []):
                    for item in scope.get(items_key, []):
                        if kind == "resourceLogs":
                            logs.append((json.dumps(item.get("body", {})), item.get("traceId", "")))
                        else:
                            spans.append(dict(name=item.get("name", ""), kind=item.get("kind", 0),
                                              trace=item.get("traceId", ""), span=item.get("spanId", ""),
                                              parent=item.get("parentSpanId", "")))
    return logs, spans


def check(run, otel_file, service):
    tid, canary, console = run["trace_id"], run["canary"], run["console"]
    resp = run["response"] or {}
    lines = list(json_lines(console))

    def line_with(text):
        return next((l for l in lines if text in str(l.get("message", ""))), None)

    def tid_of(line):
        return line and (line.get("trace_id") or line.get("traceId"))

    time.sleep(2)  # collector file flush
    logs, spans = collector_records(otel_file, service)
    def server_span(name):
        return next((s for s in spans if s["kind"] == SPAN_KIND_SERVER and s["trace"] == tid
                     and s["name"] == name), None)

    server, echo = server_span("GET /work"), server_span("GET /echo")
    sync = next((s for s in spans if s["name"] == "compat.sync-work" and s["trace"] == tid), None)
    bad = sorted(set(m.group(0) for m in BAD_CONSOLE.finditer(console)))
    results = [
        ("starts and serves", run["error"] is None and bool(resp), run["error"] or ""),
        ("inbound traceparent reused", resp.get("traceId") == tid, resp.get("traceId")),
        ("@Async keeps the trace (MDC)", resp.get("asyncTraceId") == tid, resp.get("asyncTraceId")),
        ("RestTemplate propagates traceparent", tid in str(resp.get("peerTraceparent")),
         resp.get("peerTraceparent")),
        ("console is JSON with trace_id", tid_of(line_with("processing order")) == tid,
         "%d JSON lines" % len(lines)),
        ("async log line has trace_id", tid_of(line_with("async work done")) == tid, ""),
        ("secret masked in console", canary not in console, ""),
        ("no errors in console", not bad, ", ".join(bad)),
        ("collector got the request's logs",
         any("processing order" in b and t == tid for b, t in logs), "%d log records" % len(logs)),
        ("secret masked in exported logs", not any(canary in b for b, _ in logs), ""),
        ("@Traced span exported in the request's trace", sync is not None, "%d spans" % len(spans)),
        ("@Traced span exported from the @Async thread",
         any(s["name"] == "compat.async-work" for s in spans), ""),
        ("@Async span joins the request's trace",
         any(s["name"] == "compat.async-work" and s["trace"] == tid for s in spans), ""),
        ("server span exported under the caller",
         server is not None and server["parent"] == run["parent_id"],
         server and "%s parent=%s" % (server["name"], server["parent"])),
        ("@Traced span under the server span",
         server is not None and sync is not None and sync["parent"] == server["span"],
         sync and "parent=%s" % sync["parent"]),
        ("RestTemplate call's server span under it",
         server is not None and echo is not None and echo["parent"] == server["span"],
         echo and "parent=%s" % echo["parent"]),
    ]
    return [dict(name=n, ok=bool(ok), detail=str(d or "")) for n, ok, d in results]


def osv_vulnerable_jars(deps_file):
    gavs = []
    if not deps_file.exists():
        return []
    for line in deps_file.read_text().splitlines():
        m = re.match(r"\s+([^:\s]+):([^:]+):jar:(?:[^:]+:)?([^:]+):(compile|runtime)", line)
        if m:
            gavs.append(m.groups()[:3])
    if not gavs:
        return []
    query = {"queries": [{"package": {"ecosystem": "Maven", "name": "%s:%s" % (g, a)}, "version": v}
                         for g, a, v in gavs]}
    req = urllib.request.Request("https://api.osv.dev/v1/querybatch", data=json.dumps(query).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        results = json.load(r)["results"]
    return sorted("%s:%s:%s (%d)" % (g, a, v, len(res.get("vulns", [])))
                  for (g, a, v), res in zip(gavs, results) if res.get("vulns"))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--versions", nargs="+", required=True,
                    help="starter versions; the first is the baseline")
    ap.add_argument("--only", nargs="*", help="matrix ids to run (default: all)")
    args = ap.parse_args()
    combos = [c for c in MATRIX if not args.only or c[0] in args.only]
    TARGET.mkdir(exist_ok=True)
    otel_file = start_collector()
    report = []
    try:
        for combo in combos:
            for version in args.versions:
                service = "compat-%s-%s" % (combo[0], version)
                build_dir = TARGET / "builds" / service
                print("== %s on %s" % (version, combo[0]), flush=True)
                entry = dict(combo=combo[0], boot=combo[1], jdk=combo[4], version=version)
                if not build(combo, version, build_dir):
                    entry["checks"] = [dict(name="builds", ok=False, detail=str(build_dir / "build.log"))]
                else:
                    run = run_service(combo, version, build_dir, service)
                    (build_dir / "console.log").write_text(run["console"])
                    entry["checks"] = [dict(name="builds", ok=True, detail="")] + check(run, otel_file, service)
                    entry["vulnerable_jars"] = osv_vulnerable_jars(build_dir / "deps.txt")
                for c in entry["checks"]:
                    status = "PASS" if c["ok"] else ("GAP " if c["name"] in KNOWN_GAPS else "FAIL")
                    print("   %s %-46s %s" % (status, c["name"], c["detail"][:80]))
                if "vulnerable_jars" in entry:
                    print("   vulnerable jars in the app: %d" % len(entry["vulnerable_jars"]))
                report.append(entry)
    finally:
        stop_collector()

    baseline = args.versions[0]
    regressions, failures = [], []
    for e in report:
        if e["version"] == baseline and len(args.versions) > 1:
            continue
        base = next((b for b in report if b["combo"] == e["combo"] and b["version"] == baseline), None)
        base_ok = {c["name"]: c["ok"] for c in (base or {}).get("checks", [])}
        for c in e["checks"]:
            if not c["ok"] and c["name"] not in KNOWN_GAPS:
                failures.append("%s %s: %s" % (e["combo"], e["version"], c["name"]))
            if not c["ok"] and base_ok.get(c["name"]):
                regressions.append("%s: %s" % (e["combo"], c["name"]))
    (TARGET / "report.json").write_text(json.dumps(dict(report=report, regressions=regressions,
                                                        failures=failures), indent=1))

    print("\n%-16s %-8s %-7s %s" % ("matrix", "version", "checks", "vulnerable jars"))
    for e in report:
        ok = sum(c["ok"] for c in e["checks"])
        print("%-16s %-8s %2d/%-4d %s" % (e["combo"], e["version"], ok, len(e["checks"]),
                                         len(e.get("vulnerable_jars", [])) if "vulnerable_jars" in e else "-"))
    print("\nRegressions against %s: %s" % (baseline, ", ".join(regressions) or "none"))
    print("Failures (other than the baseline's): %s" % (", ".join(failures) or "none"))
    return 1 if regressions or failures else 0


if __name__ == "__main__":
    sys.exit(main())
