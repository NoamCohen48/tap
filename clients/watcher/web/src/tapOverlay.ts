import type { Action } from "./activity";
import type { VideoTap } from "./gen/event_log_pb";
import type { FrameBuffer } from "./video";

const PULSE_MS = 300;

/** A separate canvas over the decoded picture so a pulse can animate over a still screen. */
export class TapOverlay {
  private actions?: Action[];
  private live: { tap: VideoTap; at: number; clockId: string }[] = [];
  private clockId = "";
  private animation = 0;

  constructor(private canvas: HTMLCanvasElement) {}

  reset() {
    cancelAnimationFrame(this.animation);
    this.live = [];
    this.clockId = "";
    this.actions = undefined;
    this.clear();
  }

  update(actions: Action[], showLive: boolean) {
    const prior = this.actions;
    this.actions = actions;
    if (!showLive || !prior) return;
    const seen = prior.at(-1)?.key;
    const previous = seen === undefined ? -1 : actions.findIndex((action) => action.key === seen);
    if (seen !== undefined && previous < 0) return;
    const now = performance.now();
    for (const { event } of actions.slice(previous + 1)) {
      const first = event.videoTaps[0];
      if (!first) continue;
      for (const tap of event.videoTaps) {
        const delay = Math.min(600, Number(tap.monotonicNs - first.monotonicNs) / 1e6);
        this.live.push({ tap, at: now + delay, clockId: event.clockId });
      }
    }
    this.paintLive();
  }

  frame(buffer: FrameBuffer, mediaUs: number, width: number, height: number, live: boolean) {
    if (buffer.empty) return;
    if (this.canvas.width !== width) this.canvas.width = width;
    if (this.canvas.height !== height) this.canvas.height = height;
    if (live) {
      this.clockId = buffer.headerAt(buffer.indexAtMedia(mediaUs)).clockId;
      this.paintLive();
    } else {
      this.replay(buffer, mediaUs);
    }
  }

  replay(buffer: FrameBuffer, mediaUs: number) {
    cancelAnimationFrame(this.animation);
    this.live = [];
    this.clear();
    if (buffer.empty) return;
    const index = buffer.indexAtMedia(mediaUs);
    const frame = buffer.at(index);
    const clockId = buffer.headerAt(index).clockId;
    const deltaUs = mediaUs - buffer.mediaUs(index);
    let when = frame.receivedMonotonicNs + BigInt(Math.round(deltaUs * 1000));
    if (index + 1 < buffer.end && buffer.segmentAt(index + 1) === buffer.segmentAt(index)) {
      const following = buffer.at(index + 1);
      const progress = deltaUs / (buffer.mediaUs(index + 1) - buffer.mediaUs(index));
      when = frame.receivedMonotonicNs
        + BigInt(Math.round(Number(following.receivedMonotonicNs - frame.receivedMonotonicNs) * progress));
    }
    for (const { event } of this.actions ?? []) {
      if (event.clockId !== clockId) continue;
      for (const tap of event.videoTaps) this.ring(tap, Number(when - tap.monotonicNs) / 1e6);
    }
  }

  private paintLive = () => {
    cancelAnimationFrame(this.animation);
    this.clear();
    const now = performance.now();
    this.live = this.live.filter(({ at }) => now - at < PULSE_MS);
    for (const { tap, at, clockId } of this.live) {
      if (clockId === this.clockId) this.ring(tap, now - at);
    }
    if (this.live.length) this.animation = requestAnimationFrame(this.paintLive);
  };

  private clear() {
    this.canvas.getContext("2d")?.clearRect(0, 0, this.canvas.width, this.canvas.height);
  }

  private ring(tap: VideoTap, ageMs: number) {
    const { width, height } = this.canvas;
    if (ageMs < 0 || ageMs >= PULSE_MS || tap.displayWidth <= 0 || tap.displayHeight <= 0
      || Math.abs(tap.displayWidth / tap.displayHeight / (width / height) - 1) >= 0.05
      || !(tap.xFraction >= 0 && tap.xFraction <= 1 && tap.yFraction >= 0 && tap.yFraction <= 1)) return;
    const context = this.canvas.getContext("2d");
    if (!context) return;
    const progress = ageMs / PULSE_MS;
    const radius = Math.max(4, Math.min(width, height) * 0.023);
    context.beginPath();
    context.arc(tap.xFraction * width, tap.yFraction * height, radius * (1 + 0.55 * progress), 0, 2 * Math.PI);
    context.globalAlpha = 1 - progress;
    context.strokeStyle = "#4fd3fc";
    context.lineWidth = Math.max(2, radius * 0.4);
    context.stroke();
    context.globalAlpha = 1;
  }
}
