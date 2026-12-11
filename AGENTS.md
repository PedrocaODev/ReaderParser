# ReaderParser project index

ReaderParser is an Android novel/manhwa reader. Project knowledge lives in [docs/index.md](docs/index.md).
Start with the referenced file/test and nearest local AGENTS before broader retrieval.

- For layers/contracts/invariants, read [architecture](docs/architecture.md).
- For models/APIs, read [domain](docs/concepts/domain-contracts.md).
- For repositories/storage, read [persistence](docs/concepts/persistence.md).
- For Compose/navigation/theme, read [presentation](docs/concepts/presentation.md).
- For plugins, read [sources](docs/concepts/source-plugins.md).
- For DI/workers, read [runtime](docs/concepts/runtime-wiring.md).
- For tests/scripts/git delivery, read [development](docs/runbooks/development.md).
- For requirements, use docs/specs. For history/gaps, use docs/evidence. For terms, use docs/CONTEXT.md.

| Code boundary | Scoped instructions |
| --- | --- |
| Domain | [domain/AGENTS.md](app/src/main/java/com/opus/readerparser/domain/AGENTS.md) |
| Data orchestration | [data/AGENTS.md](app/src/main/java/com/opus/readerparser/data/AGENTS.md) |
| UI | [ui/AGENTS.md](app/src/main/java/com/opus/readerparser/ui/AGENTS.md) |
| Site plugins | [sources/AGENTS.md](app/src/main/java/com/opus/readerparser/sources/AGENTS.md) |
| Infrastructure | [core/AGENTS.md](app/src/main/java/com/opus/readerparser/core/AGENTS.md) |
| Workers | [workers/AGENTS.md](app/src/main/java/com/opus/readerparser/workers/AGENTS.md) |
| Source contract | [data/source/AGENTS.md](app/src/main/java/com/opus/readerparser/data/source/AGENTS.md) |
| Room | [database/AGENTS.md](app/src/main/java/com/opus/readerparser/data/local/database/AGENTS.md) |

Use `akashic query docs --seed architecture-readerparser --mode current` for architecture context.
Use canonical seeds from docs/index.md. Installed 0.2.0 does not filter current guidance by status alone.

Use grill-with-docs → to-spec → to-tickets → herdr-orchestration → implement → code-review as material work requires.
Project glossary/specs/durable knowledge belong in docs. Tickets belong in GitHub, overriding skill storage defaults.
Trivial and read-only work proceeds directly. Keep unrelated code untouched.

Delegate writes to the bounded writer lane, checks to runner, read-only diff review to reviewer, and git/PR/CI delivery to integrator.
Source-author, screen-author, room-migration, domain-author, and journey-runner own their project specialties.
Natural-language commit/push/PR requests route to integrator. Once a PR exists, use babysit-pr for its authorized lifecycle.
Only runner VERDICT: PASSED satisfies verification. Preserve existing session authorization and current tool approval rules.

Ask before changing Source, identity/PK/FK behavior, adding a top-level layer/module, adding manifest permissions or third-party dependencies,
or replacing Hilt or Ktor's engine.
Keep domain platform-free, ViewModels source-free, one Reader/two ChapterContent variants, stable `(sourceId,url)` identity,
private downloads, and no production runBlocking. Full contracts are in [docs/architecture.md](docs/architecture.md).
Scope excludes cloud/accounts, multi-user behavior, browser shells, and non-Android platforms unless requested.

## Pedroca Skills & Akashic spine

- Config: [config/akashic.toml](config/akashic.toml). The vault is `docs/`. Tracker and review adapters are `github`.
- Scaffold ADRs and specs with `python3 ~/.agents/skills/setup-pedroca-skills/scripts/okf_bootstrap.py {adr,spec}`.
  Then align `id`, `type`, and `scope.system: readerparser` with neighbouring files in `docs/adr/` or `docs/specs/`.
- Integrity gate for docs changes: `akashic lint --strict -c config/akashic.toml`.
- Query `akashic graph` (`.akashic/code_graph.db`) before wide code reads.
- Keep context lean. Return only exit status and failing diagnostics. Verify doc claims against live source.
- The authoring context never approves its own change. A human signs off on the diff before merge.

## Direct push protection

Repository policy protection blocks direct pushes to protected branches, including `main`.
Do not push directly to protected branches.
Deliver all changes through branches and pull requests:
- Delegate git delivery to `integrator`.
- Push changes to a dedicated branch.
- Open a pull request with `gh pr create`.
- Use `babysit-pr` to watch CI and complete authorized merges.
