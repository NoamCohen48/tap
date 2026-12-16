import { memo, useEffect, useState, type ReactNode } from "react";
import { api, errorText } from "./api";
import type { WatchHierarchyResponse, VideoHeader } from "./gen/watch_pb";

const HISTORY_LIMIT = 240;
const MAX_REPLAY_AGE_NS = 1_500_000_000n;

export function useHierarchy(attachment: string | undefined) {
  const [feed, setFeed] = useState<{
    attachment: string;
    samples: WatchHierarchyResponse[];
    error?: string;
  }>();

  useEffect(() => {
    if (!attachment) return;
    const controller = new AbortController();
    setFeed({ attachment, samples: [] });
    void (async () => {
      try {
        for await (const sample of api.watchHierarchy(
          { attachedDeviceId: attachment },
          { signal: controller.signal },
        )) {
          if (controller.signal.aborted) return;
          setFeed((previous) => {
            const samples = previous?.attachment === attachment ? previous.samples : [];
            if (samples.at(-1)?.hostMonotonicNs === sample.hostMonotonicNs &&
                samples.at(-1)?.clockId === sample.clockId) return previous;
            return { attachment, samples: [...samples.slice(1 - HISTORY_LIMIT), sample] };
          });
        }
        if (!controller.signal.aborted) throw new Error("Hierarchy stream ended");
      } catch (error) {
        if (!controller.signal.aborted) {
          setFeed((previous) => ({
            attachment,
            samples: previous?.attachment === attachment ? previous.samples : [],
            error: errorText(error),
          }));
        }
      }
    })();
    return () => controller.abort();
  }, [attachment]);

  return attachment && feed?.attachment === attachment ? feed : undefined;
}

export function hierarchyAt(samples: WatchHierarchyResponse[], header: VideoHeader, frameNs?: bigint) {
  const sample = samples.findLast((entry) =>
    entry.clockId === header.clockId &&
    (frameNs === undefined || entry.hostMonotonicNs <= frameNs),
  );
  if (!sample?.width || !sample.height) return undefined;
  if ((sample.width > sample.height) !== (header.width > header.height)) return undefined;
  if (frameNs !== undefined && frameNs - sample.hostMonotonicNs > MAX_REPLAY_AGE_NS) return undefined;
  return sample;
}

export const BoundsOverlay = memo(function BoundsOverlay({ sample, header }: { sample: WatchHierarchyResponse; header: VideoHeader }) {
  const boxes: ReactNode[] = [];
  sample.nodes.forEach(({ bounds, parent }, index) => {
    if (bounds.length !== 4) return;
    const [left, top, right, bottom] = bounds;
    if (right <= left || bottom <= top) return;
    boxes.push(
      <rect key={index} x={left} y={top} width={right - left} height={bottom - top}
        vectorEffect="non-scaling-stroke">
        <title>{`Node ${index}${parent < 0 ? " (root)" : `, parent ${parent}`} · ${left}, ${top} → ${right}, ${bottom}`}</title>
      </rect>,
    );
  });
  return (
    <svg className="bounds-overlay" viewBox={`0 0 ${header.width} ${header.height}`}
      role="img" aria-label={`Bounds of ${boxes.length} accessible elements`}>
      <svg width={header.width} height={header.height}
        viewBox={`0 0 ${sample.width} ${sample.height}`} preserveAspectRatio="none">
        {boxes}
      </svg>
    </svg>
  );
});
