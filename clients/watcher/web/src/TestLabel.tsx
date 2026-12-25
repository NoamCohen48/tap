import { connectionLabel } from "@parts/describe";
import { testName } from "@parts/names";

/** A connection by the test it runs: the method, then its class muted. The full name is the title. */
export function TestLabel({ label }: { label: string }) {
  const { name, group } = testName(label);
  return (
    <span className="test-label" title={label}>
      {name}
      {group && <small> {group}</small>}
    </span>
  );
}

/** Saved connection names as one line: the first test, and how many more there were. */
export function testsLine(names: string[]): { first: string; more: number } | undefined {
  if (!names.length) return undefined;
  return { first: testName(connectionLabel(names[0])).name, more: names.length - 1 };
}
