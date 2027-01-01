#!/usr/bin/env python3
"""Measure client round trips on an idle device with the Tap fixture installed.

Start a matching daemon explicitly. This cold-launches and stops the fixture, without
clearing data. Each cycle taps, edits a field, and scrolls a Compose list. The waits
that verify the result are outside each timed call. No retries or sample trimming.
"""
from __future__ import annotations

import argparse
import json
import statistics
import time
from pathlib import Path

from benchmark_attach import positive_cycles
from tap_e2e import DOWN, UP, TapClient, res, text


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--cycles", type=positive_cycles, default=10)
    parser.add_argument("--fast", action="store_true", help="make the timed calls with fast=True")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    samples = []
    with TapClient.create() as client, client.connect("fixture action benchmark") as connection:
        if not any(d.serial == args.serial and d.state.name == "FREE" for d in client.devices()):
            raise RuntimeError("expected an online, free device")
        device = connection.attach_device(args.serial)
        try:
            app = device.app("io.github.noamcohen48.tap.fixture")
            app.cold_launch(".MainActivity")
            try:
                app.wait(res("composeList")).visible()
                button = app.element(res("ambiguous_button_left"))
                field = app.element(res("view_input"))
                items = app.element(res("composeList"))
                for index in range(args.cycles):
                    row = {}
                    value = f"sample{index}"
                    start = time.perf_counter_ns()
                    button.tap(fast=args.fast)
                    row["tap"] = (time.perf_counter_ns() - start) / 1e6
                    app.wait(text(f"Ambiguous taps: left={index + 1} right=0")).visible()
                    start = time.perf_counter_ns()
                    field.set_text(value, fast=args.fast)
                    row["set_text"] = (time.perf_counter_ns() - start) / 1e6
                    field.wait().text_equals(value)
                    # Touch slop and frame scheduling make equal gestures imperfect inverses.
                    # Give the return stroke enough travel to reach the top on every pair.
                    direction, distance = (DOWN, 60) if index % 2 == 0 else (UP, 100)
                    start = time.perf_counter_ns()
                    items.scroll(direction, distance, fast=args.fast)
                    row["scroll"] = (time.perf_counter_ns() - start) / 1e6
                    first = app.wait(res("item-1"))
                    if direction == DOWN:
                        first.gone()
                    else:
                        first.visible()
                    samples.append(row)
                    print(json.dumps(row), flush=True)
            finally:
                app.force_stop()
        finally:
            detail = device.detach()
            if detail:
                raise RuntimeError(f"detach failed: {detail}")
    medians = {key: statistics.median(row[key] for row in samples) for key in samples[0]}
    print(json.dumps({"median_ms": medians}))
    if args.output:
        args.output.write_text(json.dumps({
            "serial": args.serial, "fast": args.fast, "samples_ms": samples, "median_ms": medians,
        }, indent=2) + "\n")


if __name__ == "__main__":
    main()
