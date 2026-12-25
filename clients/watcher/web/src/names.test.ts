import { expect, it } from "vitest";
import { testName } from "@parts/names";

it("puts what tells tests apart first", () => {
  expect(testName("com.outpost.shop.checkout.CheckoutTest.buys_one_item")).toEqual({ name: "buys_one_item", group: "CheckoutTest" });
  expect(testName("CheckoutTest#buys one item, then two")).toEqual({ name: "buys one item, then two", group: "CheckoutTest" });
  expect(testName("tests/ui/test_cart.py::TestCart::test_add[pixel]")).toEqual({ name: "TestCart::test_add[pixel]", group: "test_cart.py" });
  expect(testName("JUnit · fixture-tests")).toEqual({ name: "JUnit · fixture-tests", group: "" });
  expect(testName("tap-agent 1.2")).toEqual({ name: "tap-agent 1.2", group: "" });
});
