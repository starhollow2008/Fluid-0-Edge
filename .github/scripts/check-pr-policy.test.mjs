import test from "node:test";
import assert from "node:assert/strict";
import { validatePullRequest } from "./check-pr-policy.mjs";

test("accepts a matching issue branch and one closing reference", () => {
  assert.deepEqual(
    validatePullRequest({
      baseRef: "main",
      headRef: "issue-97-pr-policy-gate",
      body: "Summary\\n\\nCloses #97",
    }),
    [],
  );
});

test("rejects branches without an issue number", () => {
  assert.ok(validatePullRequest({
    baseRef: "main",
    headRef: "feature/ui-gallery",
    body: "Closes #99",
  }).some(error => error.includes("Head branch")));
});

test("rejects mismatched branch and closing issue", () => {
  assert.ok(validatePullRequest({
    baseRef: "main",
    headRef: "issue-97-pr-policy-gate",
    body: "Closes #98",
  }).some(error => error.includes("must match")));
});

test("rejects missing closing reference", () => {
  assert.ok(validatePullRequest({
    baseRef: "main",
    headRef: "issue-97-pr-policy-gate",
    body: "No issue reference",
  }).some(error => error.includes("exactly one")));
});

test("rejects multiple closing references", () => {
  assert.ok(validatePullRequest({
    baseRef: "main",
    headRef: "issue-97-pr-policy-gate",
    body: "Closes #97\\nFixes #98",
  }).some(error => error.includes("exactly one")));
});

test("rejects a PR targeting a branch other than main", () => {
  assert.ok(validatePullRequest({
    baseRef: "develop",
    headRef: "issue-97-pr-policy-gate",
    body: "Closes #97",
  }).some(error => error.includes("target main")));
});
