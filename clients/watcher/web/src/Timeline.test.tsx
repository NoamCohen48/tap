import { create } from "@bufbuild/protobuf";
import { renderToStaticMarkup } from "react-dom/server";
import { expect, it, vi } from "vitest";
import { ActivityStore } from "./activity";
import { WatchResponseSchema } from "./gen/watch_pb";
import { NO_FILTER } from "./steps";
import { Timeline } from "./Timeline";

vi.mock("./api", () => ({ api: {} }));

it("lists each action as a button, so the keyboard reaches it", () => {
  const store = new ActivityStore();
  store.receive(
    create(WatchResponseSchema, {
      activities: [{ seq: 1n, clientConnectionId: "c1", kind: { case: "event", value: { seq: 1n, serial: "a", call: { case: "command", value: {} } } } }],
    }),
    true,
  );
  const { actions } = store.device("a");
  const html = renderToStaticMarkup(<Timeline actions={actions} visible={actions} filter={NO_FILTER} onFilter={() => undefined} marks={[]} held failures={0} dropped={0n} selected={actions[0]} onSelect={() => undefined} />);
  expect(html).toMatch(/<li data-key="c1:1"><button type="button" aria-expanded="true" aria-label="[^"]+" tabindex="0" class="row selected"/i);
  expect(html).not.toContain('role="listbox"');
});
