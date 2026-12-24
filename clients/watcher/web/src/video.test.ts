import { create } from "@bufbuild/protobuf";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { VideoFrameSchema, VideoHeaderSchema } from "./gen/watch_pb";
import { codecString, DrawPacer, FrameBuffer, Player } from "./video";

const SPS = [0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, 0xaa];
const header = (streamId = "s1", clockId = "clock", width = 32, height = 48) =>
  create(VideoHeaderSchema, { streamId, clockId, width, height, configuration: new Uint8Array([...SPS, 0, 0, 0, 1, 0x68, 0xce]) });

/** Frame [seq] at seq × 100 ms; a key frame every [gop]. */
const frame = (seq: number, gop = 3, size = 10) =>
  create(VideoFrameSchema, { seq: BigInt(seq), ptsUs: BigInt(seq * 100_000), keyFrame: (seq - 1) % gop === 0, data: new Uint8Array(size), receivedMonotonicNs: BigInt(seq * 100_000_000), receivedEpochMs: BigInt(seq * 100) });

function filled(count: number, limits = { maxSeconds: 120, maxBytes: 1 << 20 }) {
  const buffer = new FrameBuffer(limits);
  buffer.setHeader(header());
  for (let seq = 1; seq <= count; seq++) buffer.append(frame(seq));
  return buffer;
}

describe("FrameBuffer", () => {
  it("finds frames by time", () => {
    const buffer = filled(9);
    expect(buffer.indexAtTimeline(450_000_000n)).toBe(3);
    expect(buffer.indexAtTimeline(1n)).toBe(0);
    expect(buffer.indexAtMedia(600_000)).toBe(6);
    expect(buffer.mediaUs(0)).toBe(0);
    expect(buffer.keyBefore(5)).toBe(3);
    expect(buffer.covers("clock", 300_000_000n)).toBe(true);
    expect(buffer.covers("other", 300_000_000n)).toBe(false);
  });

  it("evicts whole GOPs and keeps indices absolute", () => {
    const buffer = filled(9, { maxSeconds: 120, maxBytes: 65 });
    expect(buffer.first).toBe(3);
    expect(buffer.at(3).keyFrame).toBe(true);
    expect(buffer.at(8).seq).toBe(9n);
    expect(buffer.end).toBe(9);
  });

  it("evicts by age", () => {
    const buffer = filled(9, { maxSeconds: 0, maxBytes: 1 << 20 });
    expect(buffer.first).toBe(6);
  });

  it("keeps what it has across a gap and waits for a key frame", () => {
    const buffer = filled(4);
    expect(buffer.append(frame(6))).toBe(false);
    expect(buffer.end).toBe(4);
    expect(buffer.append(frame(7))).toBe(true);
    expect(buffer.append(frame(7))).toBe(false);
    expect(buffer.end).toBe(5);
  });

  it("continues a new stream as a segment without moving earlier positions", () => {
    const buffer = filled(4);
    expect(buffer.setHeader(header())).toBe(false);
    expect(buffer.setHeader(header("s2", "clock", 48, 32))).toBe(true);
    expect(buffer.end).toBe(4);
    expect(buffer.append(frame(5))).toBe(false); // a new stream opens on a key frame
    expect(buffer.append(frame(7))).toBe(true);
    expect(buffer.segments.map((segment) => [segment.header.streamId, segment.start])).toEqual([
      ["s1", 0],
      ["s2", 4],
    ]);
    expect(buffer.headerAt(3).streamId).toBe("s1");
    expect(buffer.headerAt(4).width).toBe(48);
    // Media time keeps increasing across the change; playback pauses at most a second there.
    expect(buffer.mediaUs(4)).toBeGreaterThan(buffer.mediaUs(3));
    expect(buffer.mediaUs(4) - buffer.mediaUs(3)).toBeLessThanOrEqual(1_000_000);
    expect(Number.isInteger(buffer.mediaUs(4))).toBe(true);
    // A reconnect replays the older stream: skipped, the newest continues.
    expect(buffer.setHeader(header())).toBe(false);
    expect(buffer.append(frame(4))).toBe(false);
    expect(buffer.setHeader(header("s2", "clock", 48, 32))).toBe(false);
    expect(buffer.append(frame(8))).toBe(true);
  });

  it("joins a restarted daemon's clock after the old one by wall time", () => {
    const buffer = filled(3);
    buffer.setHeader(header("s2", "restarted"));
    // Its monotonic clock reads lower than the old one; 2 s of wall time passed.
    const first = create(VideoFrameSchema, { seq: 1n, ptsUs: 0n, keyFrame: true, data: new Uint8Array(10), receivedMonotonicNs: 5n, receivedEpochMs: 2300n });
    expect(buffer.append(first)).toBe(true);
    expect(buffer.timeline(3) - buffer.timeline(2)).toBe(2_000_000_000n);
    expect(buffer.covers("restarted", 5n)).toBe(true);
    expect(buffer.covers("clock", 200_000_000n)).toBe(true);
    // Playback does not wait the whole outage.
    expect(buffer.mediaUs(3) - buffer.mediaUs(2)).toBe(1_000_000);
  });

  it("drops a segment once its frames age out", () => {
    const buffer = filled(3, { maxSeconds: 1, maxBytes: 1 << 20 });
    buffer.setHeader(header("s2"));
    for (let seq = 4; seq <= 20; seq++) buffer.append(frame(seq));
    expect(buffer.segments.map((segment) => segment.header.streamId)).toEqual(["s2"]);
  });

  it("places a wall time on the timeline", () => {
    const buffer = filled(9);
    // Frame 3 arrived at 300 ms of wall time and 300 ms of timeline.
    expect(buffer.timelineAtEpoch(350)).toBe(buffer.timeline(2) + 50_000_000n);
    expect(new FrameBuffer().timelineAtEpoch(1)).toBeUndefined();
  });

  it("derives the codec string from the SPS", () => {
    expect(codecString(header())).toBe("avc1.42c01f");
  });
});

describe("Player at a capped rate", () => {
  // WebCodecs stand-ins: every chunk decodes at once into a frame stamped with its time.
  const closed: number[] = [];
  const drawn: number[] = [];
  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    closed.length = 0;
    drawn.length = 0;
    vi.stubGlobal(
      "VideoDecoder",
      class {
        state = "unconfigured";
        decodeQueueSize = 0;
        constructor(private init: { output: (frame: unknown) => void }) {}
        configure() {
          this.state = "configured";
        }
        decode(chunk: { timestamp: number }) {
          const timestamp = chunk.timestamp;
          this.init.output({ timestamp, displayWidth: 320, displayHeight: 480, close: () => closed.push(timestamp) });
        }
        close() {
          this.state = "closed";
        }
      },
    );
    vi.stubGlobal(
      "EncodedVideoChunk",
      class {
        timestamp: number;
        constructor(init: { timestamp: number }) {
          this.timestamp = init.timestamp;
        }
      },
    );
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const canvas = () =>
    ({
      width: 0,
      height: 0,
      clientWidth: 80,
      getContext: () => ({ drawImage: (frame: { timestamp: number }) => drawn.push(frame.timestamp) }),
    }) as unknown as HTMLCanvasElement;

  /** Drawing so expensive that the slowest rate applies. */
  const slow = () => {
    const pacer = new DrawPacer();
    pacer.spent(1000);
    vi.spyOn(pacer, "spent").mockImplementation(() => undefined);
    return pacer;
  };

  it("draws every frame while drawing is cheap", () => {
    const buffer = new FrameBuffer({ maxSeconds: 120, maxBytes: 1 << 20 });
    buffer.setHeader(header());
    const player = new Player(canvas(), () => undefined, undefined, { pacer: new DrawPacer() });
    for (let seq = 1; seq <= 3; seq++) {
      buffer.append(frame(seq));
      player.live(buffer);
    }
    expect(drawn).toEqual([0, 100_000, 200_000]);
    player.stop();
  });

  it("opens at the newest frame without drawing the ones that lead up to it", () => {
    const player = new Player(canvas(), () => undefined);
    const buffer = filled(6);
    player.live(buffer);
    // Decoded from the key frame (seq 4), drawn from the newest on.
    expect(drawn).toEqual([500_000]);
    expect(closed).toEqual([300_000, 400_000, 500_000]);
    buffer.append(frame(7));
    player.live(buffer);
    expect(drawn).toEqual([500_000, 600_000]);
    player.stop();
  });

  it("catches up from a long GOP instead of starting it over", () => {
    let queue = 0;
    const decoded: number[] = [];
    vi.stubGlobal(
      "VideoDecoder",
      class {
        state = "unconfigured";
        get decodeQueueSize() {
          return queue;
        }
        configure() {
          this.state = "configured";
        }
        decode(chunk: { timestamp: number }) {
          queue++;
          decoded.push(chunk.timestamp / 100_000);
        }
        close() {
          this.state = "closed";
          queue = 0;
        }
      },
    );
    const buffer = new FrameBuffer({ maxSeconds: 120, maxBytes: 1 << 20 });
    buffer.setHeader(header());
    for (let seq = 1; seq <= 60; seq++) buffer.append(frame(seq, 62));
    const player = new Player(canvas(), () => undefined);
    player.live(buffer);
    buffer.append(frame(61, 62));
    player.live(buffer);
    expect(decoded).toHaveLength(61); // each frame once
    buffer.append(frame(62, 62));
    player.live(buffer);
    // A key frame that has not been decoded yet: skip to it.
    buffer.append(frame(63, 62));
    player.live(buffer);
    expect(decoded.slice(61)).toEqual([61, 62]);
    player.stop();
  });

  it("shares one drawing budget between the players that are live", () => {
    const pacer = new DrawPacer();
    pacer.spent(3);
    const buffer = new FrameBuffer({ maxSeconds: 120, maxBytes: 1 << 20 });
    buffer.setHeader(header());
    buffer.append(frame(1));
    const players = [1, 2].map(() => new Player(canvas(), () => undefined, undefined, { pacer }));
    vi.spyOn(pacer, "spent").mockImplementation(() => undefined);
    expect(pacer.intervalMs).toBe(0);
    players[0].live(buffer);
    expect(pacer.intervalMs).toBeCloseTo(20);
    players[1].live(buffer);
    expect(pacer.intervalMs).toBeCloseTo(40);
    players[1].stop();
    expect(pacer.intervalMs).toBeCloseTo(20);
  });

  it("draws the newest frame once its turn comes, and never loses the last one", () => {
    const buffer = new FrameBuffer({ maxSeconds: 120, maxBytes: 1 << 20 });
    buffer.setHeader(header());
    const target = canvas();
    const player = new Player(target, () => undefined, undefined, { fit: true, pacer: slow() });
    for (let seq = 1; seq <= 4; seq++) {
      buffer.append(frame(seq));
      player.live(buffer);
    }
    // The first is drawn at once; the next three arrive too soon and only the newest waits.
    expect(drawn).toEqual([0]);
    expect(closed).toEqual([0, 100_000, 200_000]);
    vi.advanceTimersByTime(200);
    expect(drawn).toEqual([0, 300_000]);
    // Drawn at the canvas's shown size, not the video's.
    expect([target.width, target.height]).toEqual([80, 120]);
    player.stop();
    expect(closed).toContain(300_000);
  });

  it("drops a waiting frame when stopped", () => {
    const buffer = new FrameBuffer({ maxSeconds: 120, maxBytes: 1 << 20 });
    buffer.setHeader(header());
    const player = new Player(canvas(), () => undefined, undefined, { pacer: slow() });
    buffer.append(frame(1));
    player.live(buffer);
    buffer.append(frame(2));
    player.live(buffer);
    player.stop();
    vi.advanceTimersByTime(500);
    expect(drawn).toEqual([0]);
    expect(closed).toEqual([0, 100_000]);
  });
});
