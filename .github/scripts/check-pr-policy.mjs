import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

export function validatePullRequest({ baseRef, headRef, body }) {
  const errors = [];

  if (baseRef !== "main") {
    errors.push(`Pull requests must target main (received: ${baseRef || "missing"}).`);
  }

  const branchMatch = /^issue-(\\d+)-[a-z0-9]+(?:-[a-z0-9]+)*$/.exec(headRef || "");
  if (!branchMatch) {
    errors.push("Head branch must match issue-<number>-<short-slug> (lowercase kebab-case).");
  }

  const closingLines = [...(body || "").matchAll(
    /^\\s*(?:close[sd]?|fix(?:es|ed)?|resolve[sd]?)\\s+#(\\d+)\\s*$/gim,
  )];

  if (closingLines.length !== 1) {
    errors.push(`PR body must contain exactly one standalone closing reference; found ${closingLines.length}.`);
  } else if (branchMatch && closingLines[0][1] !== branchMatch[1]) {
    errors.push(
      `Branch references issue #${branchMatch[1]} but PR closes #${closingLines[0][1]}; these must match.`,
    );
  }

  return errors;
}

function run() {
  const errors = validatePullRequest({
    baseRef: process.env.PR_BASE_REF,
    headRef: process.env.PR_HEAD_REF,
    body: process.env.PR_BODY,
  });

  if (errors.length > 0) {
    for (const error of errors) console.error(`::error::${error}`);
    process.exitCode = 1;
    return;
  }

  const issue = /^issue-(\\d+)-/.exec(process.env.PR_HEAD_REF || "");
  console.log(`Issue branch/PR linkage passed for #${issue?.[1]}.`);
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  run();
}
