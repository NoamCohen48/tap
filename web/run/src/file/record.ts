// The run in a saved file: reads the record the daemon put there, and serves the view from it.

import { fromBinary } from "@bufbuild/protobuf";
import { TestRecordSchema, type TestRecord } from "@gen/test_pb";
import type { Access } from "../access";
import { latestOf, logRow, stepsOf, type Kept, type Run } from "../run";

/** The record from its base64 of gzipped bytes. */
export async function unpack(text: string): Promise<TestRecord> {
  const packed = atob(text.trim());
  const bytes = Uint8Array.from({ length: packed.length }, (_, at) => packed.charCodeAt(at));
  const open = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
  return fromBinary(TestRecordSchema, new Uint8Array(await new Response(open).arrayBuffer()));
}

export function runOf(record: TestRecord): Run {
  const pictures = new Set(record.pictures.map((picture) => picture.sha256));
  const kept = record.screens.flatMap(({ evidence: info, screen }): Kept[] =>
    info
      ? [
          {
            info,
            displayWidth: screen?.displayWidth ?? 0,
            displayHeight: screen?.displayHeight ?? 0,
            gone: info.imageSha256 && !pictures.has(info.imageSha256) ? "It is not in this file" : "",
          },
        ]
      : [],
  );
  return {
    id: record.testAttemptId,
    testId: record.test?.id ?? "",
    running: false,
    outcome: record.outcome,
    startedAtEpochMs: record.startedAtEpochMs,
    serials: record.devices.map((device) => device.serial),
    steps: stepsOf(record.calls, [], kept),
    latest: latestOf(kept),
    failure: record.failure,
    failureText: record.failureText,
  };
}

/** Everything is in the file, so nothing here waits for anything. */
export function accessTo(record: TestRecord): Access {
  const pictures = new Map(record.pictures.map((picture) => [picture.sha256, picture.jpeg]));
  const screens = new Map(record.screens.map((screen) => [screen.evidence?.evidenceId, screen]));
  const urls = new Map<string, string>();
  const rows = record.log.flatMap((entry) => logRow(entry, record.logSerials[entry.sourceId] ?? "") ?? []);
  return {
    picture: (evidenceId) => {
      const sha256 = screens.get(evidenceId)?.evidence?.imageSha256 ?? "";
      let url = urls.get(sha256);
      if (!url) {
        const jpeg = pictures.get(sha256);
        if (!jpeg) return "";
        url = URL.createObjectURL(new Blob([jpeg as Uint8Array<ArrayBuffer>], { type: "image/jpeg" }));
        urls.set(sha256, url);
      }
      return url;
    },
    screen: async (evidenceId) => screens.get(evidenceId)?.screen,
    source: async (file) => {
      const parts = record.sources.filter((source) => source.file === file).sort((a, b) => a.firstLine - b.firstLine);
      if (!parts.length) throw new Error("The code of this step is not in this file.");
      return { parts, changed: false };
    },
    log: async ({ from, until }) => ({ rows: rows.filter((row) => row.atEpochMs >= from && (!until || row.atEpochMs < until)), issues: [], cut: false }),
    errorText: (error) => (error instanceof Error ? error.message : String(error)),
  };
}
