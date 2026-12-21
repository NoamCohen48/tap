import { create, equals } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { describeSelector } from "./describe";
import { MatchMode, NodeFlag, Relation, SelectorSchema, TextProperty, type Selector } from "./gen/selector_pb";
import { parseCondition, parseSelector } from "./parse";

function parsed(text: string): Selector {
  const result = parseSelector(text);
  if ("error" in result) throw new Error(`${result.error} at ${result.at}`);
  return result.selector;
}

function error(text: string): string {
  const result = parseSelector(text);
  if (!("error" in result)) throw new Error(`parsed: ${describeSelector(result.selector)}`);
  return result.error;
}

describe("parseSelector", () => {
  it.each([
    'res("search")',
    'text("Log in")',
    'textContains("Wool")',
    'textStartsWith("Wo")',
    'textMatches("Wool .*")',
    'desc("Cart")',
    'hint("Search", MatchMode.ENDS_WITH)',
    'className("android.widget.Button").enabled(false)',
    'resId("android", "button1").andPackageName("android")',
    'res("a").andRes("android", "b")',
    'res("name").andText("Wool socks")',
    'res("name").andDesc("Price", MatchMode.CONTAINS)',
    'res("add").hasAncestor(res("row").hasDescendant(text("Wool")))',
    'res("row").at(2)',
    'text("OK").andPackageName("com.android.systemui").first()',
    'packageName("com.example", MatchMode.STARTS_WITH)',
    'anyOf(text("Allow"), text("OK"))',
    'res("go").and(anyOf(text("Go"), desc("Go")))',
    'allOf(enabled(false), hasParent(res("row")))',
    'text("costs \\$5")',
    'text("a \\"quoted\\" word\\n")',
  ])("reads back what describeSelector prints: %s", (text) => {
    expect(describeSelector(parsed(text))).toBe(text);
  });

  it("builds the tree the SDK builds", () => {
    const expected = create(SelectorSchema, {
      node: {
        kind: {
          case: "allOf",
          value: {
            nodes: [
              { kind: { case: "resource", value: { name: "row" } } },
              { kind: { case: "match", value: { property: TextProperty.PROPERTY_TEXT, value: "Wool", mode: MatchMode.MATCH_EXACT } } },
              { kind: { case: "flag", value: { property: NodeFlag.FLAG_CLICKABLE, value: true } } },
            ],
          },
        },
      },
      pick: { case: "at", value: { index: 1 } },
    });
    // Infix calls, named arguments and nested conjunctions all flatten to one all_of.
    expect(equals(SelectorSchema, parsed('(res("row") and text(value = "Wool")).clickable().at(1)'), expected)).toBe(true);
    expect(equals(SelectorSchema, parsed('allOf(res("row"), text("Wool") and clickable()).at(1)'), expected)).toBe(true);
    expect(equals(SelectorSchema, parsed('res("row").andText("Wool").clickable(true).at(1)'), expected)).toBe(true);
  });

  it("reads descendant and child as the SDK: the result is the inner element", () => {
    const selector = parsed('res("list").descendant(text("Wool")).first()');
    expect(describeSelector(selector)).toBe('text("Wool").hasAncestor(res("list")).first()');
    const child = parsed('res("row").child(res("add"))');
    const related = child.node?.kind.case === "allOf" ? child.node.kind.value.nodes[1] : undefined;
    expect(related?.kind.case === "related" && related.kind.value.relation).toBe(Relation.PARENT);
  });

  it("accepts bare match modes, whitespace and single disjunctions", () => {
    expect(describeSelector(parsed(' desc( "Cart" , CONTAINS ) '))).toBe('desc("Cart", MatchMode.CONTAINS)');
    expect(describeSelector(parsed('text("A") or text("B") or desc("C")'))).toBe('anyOf(text("A"), text("B"), desc("C"))');
  });

  it("keeps ignoreCase in every form it is written in", () => {
    for (const written of [
      'text("Sign in", ignoreCase = true)',
      'text("Sign in", MatchMode.ENDS_WITH, ignoreCase = true)',
      'textContains("Sign in", ignoreCase = true)',
      'res("row").andDesc("Sign in", ignoreCase = true)',
    ]) {
      expect(describeSelector(parsed(written))).toBe(written);
    }
    expect(describeSelector(parsed('text("Sign in", ignoreCase = false)'))).toBe('text("Sign in")');
    expect(error('className("Button", ignoreCase = true)')).toBe("className: argument 2 must be a mode, not a boolean");
  });

  it("says what is wrong and where", () => {
    expect(parseSelector('res("a").frobnicate()')).toEqual({ error: "unknown call .frobnicate(…)", at: 9 });
    expect(error('res("a"')).toBe("“,” or “)” was expected, not the end");
    expect(error('text("open')).toBe("the string is not closed");
    expect(error('text("$price")')).toMatch(/template/);
    expect(error("res(3)")).toBe("res: argument 1 must be a string, not a number");
    expect(error('res("a", "b")')).toBe("res takes 1 argument");
    expect(error('text("a", MatchMode.FUZZY)')).toMatch(/no MatchMode.FUZZY/);
    expect(error('res("row").hasChild(text("a").at(1))')).toMatch(/operand picks a match/);
    expect(error('res("list").at(1).descendant(text("a"))')).toMatch(/receiver picks a match/);
    expect(error('text("a").inPackage("android")')).toBe("unknown call .inPackage(…)");
    expect(error('rawRes("a")')).toBe("unknown selector rawRes(…)");
    expect(error('res("a") res("b")')).toBe("the end was expected, not “res”");
    expect(error("")).toBe("a name was expected, not the end");
  });
});

describe("parseCondition", () => {
  it("reads a condition as a node without a pick", () => {
    const result = parseCondition('enabled() and text("Pay")');
    if (!("condition" in result)) throw new Error(result.error);
    expect(result.condition.kind.case).toBe("allOf");
    const nodes = result.condition.kind.case === "allOf" ? result.condition.kind.value.nodes : [];
    expect(nodes.map((n) => n.kind.case)).toEqual(["flag", "match"]);
  });

  it("refuses a pick, which belongs on the selector, and passes parse errors on", () => {
    const picked = parseCondition('text("Pay").first()');
    expect("error" in picked && picked.error).toMatch(/put the pick on the selector/);
    const broken = parseCondition("enabled(");
    expect("error" in broken).toBe(true);
  });
});
