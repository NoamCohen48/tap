import { useEffect, useLayoutEffect, useRef, useState } from "react";
import type { Mark } from "./compare";
import { action, amount, times } from "./describe";
import { type AppMap, ScreenChangeKind } from "./gen/app_map_pb";
import type { Edge, Graph } from "./graph";
import { CARD, left, path, size, top } from "./route";

const ZOOMS = [0.3, 0.4, 0.5, 0.65, 0.8, 1, 1.25];

/** The cards and arrows. `selected` is a card's id; `filtered` = part of the map is left out. */
export function MapView(props: {
  map: AppMap;
  graph: Graph;
  colors: Map<string, string>;
  filtered: boolean;
  /** The screens only the crawler came to. */
  crawled: Set<string>;
  /** In a comparison: the cards that differ. The others are dimmed. */
  marks?: Map<string, Mark>;
  picture: (evidenceId?: string) => string | undefined;
  selected: string;
  onSelect: (screenId: string) => void;
}) {
  const { graph, map, selected, filtered, marks } = props;
  const full = size(graph.columns, graph.rows);
  const box = useRef<HTMLDivElement>(null);
  const [zoom, setZoom] = useState(1);
  const fit = () => {
    const room = box.current;
    if (!room) return;
    const wanted = Math.min(room.clientWidth / full.width, room.clientHeight / full.height, 1);
    setZoom(Math.max(ZOOMS[0], wanted));
  };
  // A new app starts fitted; choosing a screen or refreshing keeps the reader's place.
  useLayoutEffect(fit, [map.packageName, map.name, !marks]);
  // Chosen in the side panel, a screen can be out of sight.
  useEffect(() => {
    box.current?.querySelector('[aria-pressed="true"]')?.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, [selected]);
  const step = (direction: 1 | -1) =>
    setZoom((now) => (direction > 0 ? ZOOMS.find((level) => level > now + 0.01) : ZOOMS.findLast((level) => level < now - 0.01)) ?? now);

  const names = new Map(map.screens.map((screen) => [screen.id, screen.name]));
  const drawn = graph.edges
    .filter((edge) => !edge.back || edge.from === selected || edge.to === selected)
    .flatMap((edge) => {
      const paths = [...edge.paths];
      return paths.map((id, index) => ({ edge, id, offset: index - (paths.length - 1) / 2 }));
    });

  return (
    <div className="map">
      <div className="map-scroll" ref={box}>
        <div style={{ width: full.width * zoom, height: full.height * zoom }}>
          <div className="map-canvas" style={{ width: full.width, height: full.height, transform: `scale(${zoom})` }}>
            <svg width={full.width} height={full.height} aria-hidden="true">
              <defs>
                <marker id="head" viewBox="0 0 8 8" refX="6" refY="4" markerWidth="7" markerHeight="7" markerUnits="userSpaceOnUse" orient="auto-start-reverse">
                  <path d="M0 0 L8 4 L0 8 Z" fill="context-stroke" />
                </marker>
              </defs>
              {drawn.map(({ edge, id, offset }) => (
                <path
                  key={`${edge.from}>${edge.to}/${id}`}
                  d={path(edge, graph.cards, offset)}
                  stroke={props.colors.get(id)}
                  className={arrowClass(edge, selected)}
                  markerEnd="url(#head)"
                >
                  <title>{explain(edge, names)}</title>
                </path>
              ))}
            </svg>
            {graph.edges.filter((edge) => !edge.from).map((edge) => {
              const card = graph.cards.find((candidate) => candidate.screen.id === edge.to)!;
              return (
                <span key={edge.to} className="map-start" style={{ left: left(card) - 100, top: top(card) + 72 }}>
                  Launch
                </span>
              );
            })}
            {graph.cards.map((card) => {
              const mark = marks?.get(card.screen.id);
              const dim = marks ? !mark : filtered && !card.paths.size;
              return (
                <button
                  key={card.screen.id}
                  type="button"
                  className={`card${dim ? " card-dim" : ""}${card.screen.hidden ? " card-hidden" : ""}`}
                  style={{ left: left(card), top: top(card), width: CARD.width, height: CARD.height }}
                  aria-pressed={card.screen.id === selected}
                  onClick={() => props.onSelect(card.screen.id === selected ? "" : card.screen.id)}
                >
                  <Picture src={props.picture(mark?.evidenceId || card.screen.looks[0]?.evidenceId)} />
                  {mark && <span className={`mark mark-${MARKS[mark.kind]}`}>{mark.text}</span>}
                  {!marks && card.screen.states.length > 0 && <span className="mark mark-states" title="What this screen showed after an action, such as an error">{amount(card.screen.states.length, "state")}</span>}
                  <span className="card-name" title={card.screen.name}>{card.screen.name}</span>
                  <span className="card-meta">
                    <span className="dots" aria-hidden="true">
                      {[...card.paths].map((id) => <i key={id} style={{ background: props.colors.get(id) }} />)}
                    </span>
                    <span className="card-seen">{!card.visits ? "not seen" : props.crawled.has(card.screen.id) ? "only crawled" : `seen ${times(card.visits)}`}</span>
                    {card.inside.length > 0 && <span className="card-inside" title="Dialogs, menus and sheets opened from this screen">+{card.inside.length}</span>}
                  </span>
                </button>
              );
            })}
          </div>
        </div>
      </div>
      <div className="zoom" role="group" aria-label="Zoom">
        <button type="button" onClick={() => step(-1)} disabled={zoom <= ZOOMS[0]} aria-label="Zoom out">−</button>
        <button type="button" onClick={fit}>Fit</button>
        <button type="button" onClick={() => step(1)} disabled={zoom >= ZOOMS.at(-1)!} aria-label="Zoom in">+</button>
        <span className="note">
          {selected ? "Ways back to earlier screens are drawn too." : "Select a screen to see its ways back."}
          {graph.edges.some((edge) => edge.uncertain) && " Dotted: Tap could not tell whether the input reached the device."}
        </span>
      </div>
    </div>
  );
}

const MARKS: Record<ScreenChangeKind, string> = {
  [ScreenChangeKind.UNSPECIFIED]: "",
  [ScreenChangeKind.NEW]: "new",
  [ScreenChangeKind.CHANGED]: "changed",
  [ScreenChangeKind.NOT_REACHED]: "missing",
};

/** A kept picture, or a plain phone when the screen has none (secure window, pictures off). */
export function Picture({ src, className = "" }: { src?: string; className?: string }) {
  const [missing, setMissing] = useState<string>();
  if (!src || missing === src) return <span className={`picture picture-none ${className}`}>No picture</span>;
  return <img className={`picture ${className}`} src={src} alt="" loading="lazy" draggable={false} onError={() => setMissing(src)} />;
}

function arrowClass(edge: Edge, selected: string): string {
  const touches = edge.from === selected || edge.to === selected;
  return ["arrow", edge.uncertain && "arrow-uncertain", selected && (touches ? "arrow-on" : "arrow-dim")].filter(Boolean).join(" ");
}

function explain(edge: Edge, names: Map<string, string>): string {
  const ways = edge.arrows.slice(0, 6).map((arrow) => action(arrow.action));
  const more = edge.arrows.length - ways.length;
  return `${names.get(edge.from) ?? "Launch"} → ${names.get(edge.to)}\n${ways.join("\n")}${more > 0 ? `\nand ${more} more` : ""}`;
}
