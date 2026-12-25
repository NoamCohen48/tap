// Test names as people read them: the method first, then its class, without the package.

export type TestName = {
  /** What tells one test from the next: the method, or the whole name when it has no such shape. */
  name: string;
  /** The class or file it is in; empty when the name does not say. */
  group: string;
};

/** "com.shop.CheckoutTest.buys_one" → buys_one in CheckoutTest; "tests/test_cart.py::test_add" → test_add in test_cart.py. */
export function testName(label: string): TestName {
  const pytest = /^(?:.*[\\/])?([^\\/:]+\.py)::(.+)$/.exec(label);
  if (pytest) return { name: pytest[2], group: pytest[1] };
  const jvm = /^(?:[a-z_][\w$]*\.)*([A-Z][\w$]*)[.#](.+)$/.exec(label);
  if (jvm) return { name: jvm[2], group: jvm[1] };
  return { name: label, group: "" };
}
