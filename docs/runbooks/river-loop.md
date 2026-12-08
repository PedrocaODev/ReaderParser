---
id: runbook-river-loop
title: "River autonomous bugfix loop"
type: Runbook
status: active
valid_from: 2026-12-08
scope:
  system: readerparser
relations:
  - type: relates_to
    target: ./development.md
---

# River autonomous bugfix loop

River is a local, three-stage loop that fixes a bounded bug with an unattended coding agent.
It uses no cloud runner. Its design reduces the lethal trifecta (private data, untrusted content, external communication).
Stage 1 holds no private data. Stage 3 sees only a reviewed diff.
Stage 2 holds untrusted content and one model credential, and its only egress is the Bedrock runtime host.
That host is still a narrow exfiltration channel (see Limits).

| Stage | Script | Network | Credentials | Untrusted content |
| --- | --- | --- | --- | --- |
| 1. Intake | `scripts/river/intake` | Yes (fetch only) | None | Yes (raw HTML) |
| 2. Fix loop | `scripts/river/loop` | Model API only | Short-lived model session only | Yes (sanitized fixture) |
| 3. Delivery | runner, code review, integrator | Yes | Git and GitHub | Reviewed diff only |

## Toolchain

The repo `mise.toml` pins JDK 17 and sets `ANDROID_HOME` to `~/Android/Sdk`.
Run `mise install` once. Then install the SDK packages with the android CLI:

```bash
android sdk install platforms/android-36 build-tools/36.0.0 platform-tools emulator \
  system-images/android-36/google_apis/x86_64
```

Run `scripts/verify-fast` once on the host before the first loop. The sandbox runs Gradle offline and needs a warm `~/.gradle`.
The loop also needs `bwrap`, `socat`, `python3`, the `aws` CLI, and `claude`.

## Verification tiers

**Tier A** is `scripts/verify-fast`. It runs `:app:testDebugUnitTest` (including the saved-HTML parser fixture tests) and `detekt`.
It prints one line on pass. On failure it prints only compiler errors, failed test cases, and the Gradle summary.
Use `--tests '<filter>'` to scope the test run. A warm offline run takes about 40 seconds.

**Tier B** is a headless emulator. Use it only when a diff touches UI, workers, instrumented tests, WebView, or Coil.
The loop prints a `TIER B` notice when that applies.

```bash
scripts/emulator headless      # -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect
./gradlew :app:connectedDebugAndroidTest
scripts/emulator stop
```

`AVD_NAME` overrides the AVD name from `avd-config.json`. `BOOT_TIMEOUT` sets the boot wait in seconds (default 300).
`EMULATOR_PORT` sets the console port (default 5580). Use the printed serial (`emulator-5580`) with `adb -s` or `ANDROID_SERIAL`.
With android CLI 1.1, `scripts/emulator create` does not work, because `android emulator create` accepts only a profile.
Create an AVD with `android emulator create medium_phone` and run `AVD_NAME=medium_phone scripts/emulator headless`.

## Stage 1: intake

```bash
scripts/river/intake <site> <fixture-name> <https-url> [-H 'Name: value']...
```

The script fetches the page with curl in a bwrap jail. The jail has an empty environment and no host `$HOME`.
A second jail with no network sanitizes the HTML with `scripts/river/sanitize-html.py`.
The sanitizer removes scripts, styles, iframes, SVG, comments, event-handler attributes, and hidden Unicode characters.
It keeps the DOM shape, attributes, and text-node entities that parsers select on.
Attribute values keep their decoded value, but the entity form can change.

The output is `app/src/test/resources/fixtures/<site>/<fixture-name>.html` and a `.intake.json` provenance record.
The script writes into the checkout that holds it. Copy the fixture into the loop worktree with the reproduction test.
The record lists the URL, the raw SHA-256, what the sanitizer removed, and heuristic prompt-injection markers.
Sanitized text is still untrusted. Give it only to a Stage 2 agent.

## Stage 2: fix loop

Prepare a dedicated throwaway worktree. Add a failing test that reproduces the bug. Write a brief with the acceptance criteria.

```bash
git worktree add --detach ../river-<issue> origin/main
scripts/river/loop --worktree ../river-<issue> --brief brief.md \
  [--max-iterations 6] [--model sonnet] [--tests '*FreeWebNovelTest*']
```

The loop refuses to start when verification already passes, because it needs a failing oracle.
Each iteration starts a fresh `claude -p` in `scripts/river/sandbox`. Only the worktree files and the last failure carry over.
After each iteration, `verify-fast` runs in a second jail with no network. The loop stops at the first pass.

The sandbox shows the agent only these things:

- The worktree, read-write.
- The git common directory and the worktree `.git` file, read-only. The agent cannot add hooks, move refs, or point host git at its own config.
- JDK, SDK, and the trusted `verify-fast`, read-only.
  The agent cannot change the wrapper. It can change `gradlew` and build scripts, which the scope guard reports.
- `~/.gradle` as a throwaway overlay. Writes do not reach the host cache.
- A proxy to `bedrock-runtime.<region>.amazonaws.com` only. There is no DNS, and every other host receives HTTP 403.
- A short-lived STS session from `RIVER_AWS_PROFILE` (default `AWS_PROFILE`). The agent cannot see `~/.aws` itself.

The agent cannot see `~/.ssh`, `gh` tokens, other repositories, or the host environment.
A dedicated profile that can call only `bedrock:InvokeModel*` limits the damage if the session leaks.

After a pass, the loop compares two snapshots of the worktree in git objects.
Each snapshot includes gitignored files such as `local.properties` and leaves out only `build/`, `.gradle/`, and `.kotlin/`.
Host git runs with an explicit git dir, no fsmonitor, no hooks, and no external diff tools.
The loop writes `agent.patch` (agent changes) and `full.patch` (HEAD to final state), then runs these guards:

- Changes outside `app/src/{main,test,androidTest}` or to a manifest.
- Existing tests that the agent changed or removed.
- Added symlinks and changed binary files.
- Credential-like strings, and the exact exported key ID, secret, and session token.

| Exit code | Meaning |
| --- | --- |
| 0 | Verified, and all guards are clean |
| 2 | Preflight or usage error |
| 3 | Verified, but a guard needs Owner review |
| 4 | Iterations ran out |

Any other code is an unexpected error. With `--tests`, a pass covers only the filtered tests.
The run directory keeps the prompts, agent JSON (turns and cost), verify output, patches, and the egress log.

## Stage 3: delivery

Stage 3 runs outside the sandbox, in this order:

1. The Owner reviews `agent.patch` from the run directory.
2. Do not build a diff that failed a guard until the Owner accepts it.
3. Never build in the agent worktree. Its ignored files and build state are agent-controlled.
4. Create a fresh worktree at the printed HEAD and run `git apply --index full.patch` in it.
5. Remove the agent worktree with `git worktree remove --force`.
6. runner runs `scripts/ci-check` in the fresh worktree and must return `VERDICT: PASSED`.
7. A fresh-context code review checks the diff.
8. integrator pushes a branch and opens a Draft PR.
9. babysit-pr watches CI. The Owner signs off before merge.

## Limits

- The model credential is inside the sandbox. A prompt injection can copy it into the diff. The secret guard checks for the exact values and common key patterns, but an encoded copy can pass.
- The proxy relays TLS unchanged. It cannot check request content, pin the AWS account, or replace credentials.
  An injected agent can sign Bedrock calls with another account's keys and send data in the request body. That account's invocation logs can then receive it.
  A host-side signing proxy (TLS interception and SigV4 re-signing) would close this channel. That is follow-up work.
- The loop requires an STS session (`AWS_SESSION_TOKEN`). It refuses a profile that exports long-term keys.
- Intake handles HTML pages. JSON endpoints, such as FreeWebNovel chapter AJAX, need a JSON mode in the sanitizer.
- The sanitizer decodes pages as UTF-8. It puts replacement characters in pages that use other charsets.
- The jails disable nested user namespaces and drop all capabilities.
