#!/usr/bin/env python3
"""Small local end-to-end benchmark for the distributed fixture path.

It measures HTTP submit-to-COMPLETED latency, not parser-only throughput. Use a
fresh Redis container for a cold-cache run and repeat with cache disabled for a
baseline. All requests target localhost and the read-only fixture mount.
"""

import argparse
import concurrent.futures
import json
import math
import statistics
import time
import urllib.request
from pathlib import Path
import platform
import os


def request_json(url, payload=None):
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    token = os.environ.get("PARANOIA_API_TOKEN", "local-development-only")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, data=body, headers=headers)
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.loads(response.read())


def one_analysis(base_url, source_path, timeout):
    start = time.perf_counter()
    accepted = request_json(f"{base_url}/api/v1/analyses", {"path": source_path})
    job_id = accepted["id"]
    deadline = start + timeout
    while time.perf_counter() < deadline:
        status = request_json(f"{base_url}/api/v1/analyses/{job_id}")
        if status["status"] in {"COMPLETED", "FAILED", "CANCELLED"}:
            elapsed = time.perf_counter() - start
            if status["status"] != "COMPLETED":
                raise RuntimeError(f"job {job_id} ended as {status['status']}: {status.get('error_message')}")
            findings = request_json(f"{base_url}/api/v1/analyses/{job_id}/findings")
            return elapsed, len(findings)
        time.sleep(0.05)
    raise TimeoutError(f"job {job_id} did not complete within {timeout}s")


def percentile(values, percentile_value):
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, math.ceil((percentile_value / 100) * len(ordered)) - 1))
    return ordered[index]


def summarize(name, results, throughput=None):
    latencies = [result[0] for result in results]
    findings = {result[1] for result in results}
    print(f"{name}: samples={len(latencies)} findings={sorted(findings)}")
    print("  latency_seconds=" + json.dumps({
        "min": round(min(latencies), 4),
        "mean": round(statistics.mean(latencies), 4),
        "p50": round(percentile(latencies, 50), 4),
        "p95": round(percentile(latencies, 95), 4),
        "p99": round(percentile(latencies, 99), 4),
        "max": round(max(latencies), 4),
    }, sort_keys=True))
    if throughput is not None:
        print(f"  throughput_per_second={throughput:.4f}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://127.0.0.1:8081")
    parser.add_argument("--path", default="fixtures", help="path relative to the read-only /workspace mount")
    parser.add_argument("--samples", type=int, default=20)
    parser.add_argument("--warmups", type=int, default=3)
    parser.add_argument("--timeout", type=float, default=90)
    parser.add_argument("--output", help="write raw observations and run settings to JSON")
    parser.add_argument("--scenario", default="unspecified")
    args = parser.parse_args()
    if args.samples < 1 or args.warmups < 0:
        parser.error("samples must be positive and warmups cannot be negative")

    for _ in range(args.warmups):
        one_analysis(args.base_url, args.path, args.timeout)
    results = [one_analysis(args.base_url, args.path, args.timeout) for _ in range(args.samples)]
    summarize("serial", results, throughput=len(results) / sum(result[0] for result in results))

    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(4, args.samples)) as executor:
        concurrent_results = list(executor.map(
            lambda _: one_analysis(args.base_url, args.path, args.timeout), range(args.samples)))
    wall_time = time.perf_counter() - start
    summarize("concurrent", concurrent_results, throughput=len(concurrent_results) / wall_time)
    print(f"  concurrent_wall_seconds={wall_time:.4f}")
    if args.output:
        payload = {
            "scenario": args.scenario,
            "python": platform.python_version(),
            "machine": platform.machine(),
            "base_url": args.base_url,
            "source_path": args.path,
            "warmups": args.warmups,
            "samples_per_mode": args.samples,
            "concurrency": min(4, args.samples),
            "poll_interval_seconds": 0.05,
            "serial": [{"latency_seconds": latency, "findings": count} for latency, count in results],
            "concurrent": [{"latency_seconds": latency, "findings": count} for latency, count in concurrent_results],
            "concurrent_wall_seconds": wall_time,
        }
        Path(args.output).parent.mkdir(parents=True, exist_ok=True)
        Path(args.output).write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
