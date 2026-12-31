# Fork Features & Module Architecture

This fork (`MusiCode1/ShizukuPlus`, branch `build/dropin-agent-settings`) keeps all fork-specific code isolated from upstream `thejaustin/ShizukuPlus` files, following the modular fork architecture pattern.

Each module is registered with single file ownership, pure-core boundaries, and measured upstream hook budgets under [fork/registry](../../fork/registry).

## Modules

| Module | Manifest | Summary |
| --- | --- | --- |
| `agent-access` | [`agent-access.json`](../../fork/registry/agent-access.json) | Per-agent token registry (one-time secret display, SHA-256 hash storage), token-scoped settings API (`LIST`/`GET`/`SET`), startup script automation API (`LIST`/`GET`/`SAVE`/`DISABLE`/`DELETE`), and prompt builder. |
| `fork-infra` | [`fork-infra.json`](../../fork/registry/fork-infra.json) | Signed Drop-In CI workflow, fork module registry, footprint/boundary checker (`scripts/check-fork-registry.py`), and fork documentation. |

## Architecture Rules

- **Pure core (`:fork:agent-core`):** Pure Kotlin/JVM module with no Android SDK dependency. All policy, authorization, codec, protocol, and prompt decisions are synchronous and deterministic; clocks, IDs, and randomness are passed as inputs.
- **Android adapters & UI (`af.shizuku.fork.agent.*`):** Isolated package under `manager/` with `fork_agent_*` layouts and `values*/fork_agent.xml` resources. Single composition root (`ForkAgentModule`).
- **Minimal upstream seams:** Every modification in an upstream file must be registered in `upstreamHooks`, annotated with `fork(<tag>)`, and stay within its `{maxAdded, maxHunks}` budget. Checked automatically by `python3 scripts/check-fork-registry.py` in CI.
