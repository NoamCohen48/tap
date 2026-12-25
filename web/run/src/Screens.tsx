import { useState, type MouseEvent } from "react";
import type { InputTarget } from "@gen/command_pb";
import { useAccess } from "./access";
import { useLoaded } from "./hooks";
import { elementAt } from "./logic";
import type { Run, Screen, Step } from "./run";
import type { Chosen } from "./RunView";

/** A kept screen's elements. */
export function useScreen(evidenceId: string) {
  const { screen } = useAccess();
  return useLoaded(evidenceId, async (signal) => (await screen(evidenceId, signal))?.nodes ?? []);
}

type Props = { run?: Run; step?: Step; screenless: string; chosen?: Chosen; onChoose: (chosen: Chosen) => void };

export function Screens({ run, step, screenless, chosen, onChoose }: Props) {
  if (!run?.id) return <section className="screens" aria-label="Screens" />;
  const { before, after } = step ?? {};
  // A picture read for another call may show the element elsewhere.
  const aimed = before && !before.borrowed ? step?.event.target : undefined;
  const same = before && after && before.evidenceId === after.evidenceId;
  const shown = (screen: Screen, title: string, target?: InputTarget) => <Phone key={title} screen={screen} title={title} target={target} chosen={chosen} onChoose={onChoose} />;
  let content;
  if (same) content = shown(after, "Before and after", aimed);
  else if (before || after) {
    content = (
      <>
        {before && shown(before, "Before", aimed)}
        {after ? shown(after, "After") : step?.running && <p className="empty">The call is running.</p>}
      </>
    );
  } else if (run.running && run.latest.length) content = run.latest.map((screen) => shown(screen, `Newest kept screen of ${screen.serial}`));
  else if (run.steps.length) {
    const some = run.steps.some((each) => each.before || each.after);
    content = <p className="empty">{some ? "No screen was kept around this call." : screenless}</p>;
  }
  return (
    <section className="screens" aria-label="Screens">
      {content}
    </section>
  );
}

function Phone({ screen, title, target, chosen, onChoose }: { screen: Screen; title: string; target?: InputTarget; chosen?: Chosen; onChoose: (chosen: Chosen) => void }) {
  const [entered, setEntered] = useState("");
  const [over, setOver] = useState(-1);
  const picked = chosen?.evidenceId === screen.evidenceId ? chosen.node : -1;
  // The elements are read when someone points at the picture, not for every step passed by.
  const access = useAccess();
  const { value } = useScreen(entered === screen.evidenceId || picked >= 0 ? screen.evidenceId : "");
  const nodes = value ?? [];
  const width = screen.displayWidth || screen.width;
  const height = screen.displayHeight || screen.height;
  const place = (event: MouseEvent<SVGSVGElement>) => {
    const box = event.currentTarget.getBoundingClientRect();
    return { x: ((event.clientX - box.left) / box.width) * width, y: ((event.clientY - box.top) / box.height) * height };
  };
  const outline = (at: number, name: string) => {
    const b = nodes[at]?.bounds;
    return b && <rect className={name} x={b.left} y={b.top} width={b.right - b.left} height={b.bottom - b.top} />;
  };
  return (
    <figure className="phone">
      <figcaption>
        {title}
        {screen.borrowed && <span title="Tap read this screen for another call or at the end of the test, not at this moment"> (nearest)</span>}
      </figcaption>
      {screen.width > 0 ? (
        <div className="glass" style={{ aspectRatio: `${width} / ${height}`, "--ratio": width / height } as React.CSSProperties}>
          <img src={access.picture(screen.evidenceId)} alt={`Screen of ${screen.serial}`} />
          <svg
            viewBox={`0 0 ${width} ${height}`}
            onPointerEnter={() => setEntered(screen.evidenceId)}
            onPointerMove={(event) => {
              const at = place(event);
              setOver(elementAt(nodes, at.x, at.y));
            }}
            onPointerLeave={() => setOver(-1)}
            onClick={async (event) => {
              const at = place(event);
              // A quick click comes before the elements that pointing asked for.
              const known = value ?? (await access.screen(screen.evidenceId).catch(() => undefined))?.nodes;
              const node = known ? elementAt(known, at.x, at.y) : -1;
              if (node >= 0) onChoose({ evidenceId: screen.evidenceId, node });
            }}
          >
            {target?.bounds.map((b, index) => <rect key={index} className="aim" x={b.left} y={b.top} width={b.right - b.left} height={b.bottom - b.top} />)}
            {outline(over, "over")}
            {outline(picked, "picked")}
            {target?.touchX !== undefined && target.touchY !== undefined && <circle className="touch" cx={target.touchX} cy={target.touchY} r={width * 0.035} />}
          </svg>
        </div>
      ) : (
        <p className="empty">No picture: {screen.missing || "the device gave none"}.</p>
      )}
    </figure>
  );
}
