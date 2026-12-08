# 12 - AI-assisted engineering in a regulated enterprise

## What you must be able to say

1. A coding agent is a model inside a harness: the model proposes actions, the harness runs tools, enforces permissions and manages context. Only the harness is deterministic, so anything that MUST happen goes in hooks, permissions, CI or tests, never in a prompt.
2. The context window is the scarce resource. Instructions files stay short, skills load on demand, subagents keep noisy work out of the main thread, and I restart the context when it fills with dead ends.
3. Generated code is a draft from a fast, confident junior who has never seen production. I verify it the same way I would verify anyone's work: tests first, read the diff, static analysis, security scanning, and a domain checklist (money, idempotency, concurrency, injection, error handling).
4. In a regulated firm the rules are simple: approved tools only, no customer data or secrets in prompts, least-privilege tool permissions, treat everything the agent reads as untrusted input, and a named human is accountable for every merged line. Firm policy beats any tool default.
5. I measure impact with delivery outcomes (DORA metrics, defect escape, review time), not lines of code or "percentage written by AI", and I teach peers a small, repeatable workflow, not tricks.

---

## Map of this directory

| File | What it covers |
| --- | --- |
| [README.md](README.md) | Mental model, harnesses, instruction files, skills, hooks, knowledge bases, subagents, red flags, interview questions |
| [prompting.md](prompting.md) | Anatomy of a task prompt, weak vs strong prompts for six task types, plan-first, spec-driven development, when to restart |
| [verification.md](verification.md) | The core senior skill: verification pipeline, review checklist, five plausible-but-wrong Java examples with fixes |
| [responsible-use.md](responsible-use.md) | Data classification, secrets/PII, prompt injection, least privilege, supply chain, accountability, audit, regulation (EU AI Act, DORA) |
| [team-playbook.md](team-playbook.md) | Guiding peers: onboarding guide, PR template section, honest metrics, failure patterns in teams |
| [your-stories.md](your-stories.md) | STAR placeholders for your own experiences (fill these in yourself) |
| [snippets/](snippets/) | Real config: `CLAUDE.md`, `AGENTS.md`, Copilot instructions, settings + hooks, skills, subagents, `.mcp.json`, prompt templates, PR template, checklist, Java examples |

Snippet index (all under [`snippets/order-service/`](snippets/order-service/) unless noted):

- Instruction files: [`CLAUDE.md`](snippets/order-service/CLAUDE.md), [`AGENTS.md`](snippets/order-service/AGENTS.md), [`.github/copilot-instructions.md`](snippets/order-service/.github/copilot-instructions.md), [`.github/instructions/java-tests.instructions.md`](snippets/order-service/.github/instructions/java-tests.instructions.md), [`.claude/rules/persistence.md`](snippets/order-service/.claude/rules/persistence.md)
- Settings, permissions and hooks: [`.claude/settings.json`](snippets/order-service/.claude/settings.json), [`.claude/hooks/`](snippets/order-service/.claude/hooks/) (`protect-paths.sh`, `block-dangerous-bash.sh`, `format-java.sh`, `secret-scan.sh`, `verify-before-stop.sh`)
- Skills: [`.claude/skills/write-flyway-migration/`](snippets/order-service/.claude/skills/write-flyway-migration/) (SKILL.md + script + reference), [`.claude/skills/add-kafka-consumer/`](snippets/order-service/.claude/skills/add-kafka-consumer/) (SKILL.md + template)
- Subagents: [`.claude/agents/security-reviewer.md`](snippets/order-service/.claude/agents/security-reviewer.md), [`.claude/agents/test-writer.md`](snippets/order-service/.claude/agents/test-writer.md)
- MCP: [`.mcp.json`](snippets/order-service/.mcp.json)
- Docs layout for agents: [`docs/README.md`](snippets/order-service/docs/README.md), [`docs/adr/0007-idempotent-execution-consumer.md`](snippets/order-service/docs/adr/0007-idempotent-execution-consumer.md)
- PR template: [`.github/pull_request_template.md`](snippets/order-service/.github/pull_request_template.md)
- Prompt templates: [`snippets/prompts/`](snippets/prompts/)
- Review checklist: [`snippets/checklists/ai-generated-code-review.md`](snippets/checklists/ai-generated-code-review.md)
- Java examples (corrected versions): [`snippets/java/`](snippets/java/)

> Tool specifics in this directory were checked against the official docs in December 2026 (Claude Code docs at code.claude.com, GitHub Copilot docs, VS Code docs, agents.md, agentskills.io, modelcontextprotocol.io, llmstxt.org). This area changes monthly. Before quoting a file name or config key in an interview, say "last time I checked" and know the concept well enough that a renamed key does not matter.

---

## 1. Mental model: what a coding agent actually is

```
coding agent = model + harness + tools + context
```

- **Model**: a next-token predictor that has been trained to emit structured tool calls. It is stateless between requests: everything it "knows" about your task is whatever is in the request.
- **Harness**: the program around the model (Claude Code, Copilot agent mode, Codex CLI, Cursor, etc.). It builds the request, executes the tool calls the model asks for, enforces permissions, runs hooks, decides what stays in context, and stops the loop.
- **Tools**: read file, search, edit, run shell command, fetch URL, call an MCP server, spawn a subagent. Tools are how the model touches the world. A model with no tools can only talk.
- **Context**: the system prompt, tool definitions, instruction files, the conversation so far, file contents it has read, tool outputs. This is the model's entire working memory.

### The agent loop

```mermaid
flowchart TD
    U[User task] --> C[Harness assembles context:<br/>system prompt + instruction files +<br/>tool definitions + history]
    C --> M[Model call]
    M -->|text only| D[Answer to user / done]
    M -->|tool call| P{Permission check<br/>+ PreToolUse hooks}
    P -->|denied| F[Denial fed back<br/>as tool result]
    P -->|allowed| T[Harness executes tool<br/>file edit, shell, MCP...]
    T --> H[PostToolUse hooks<br/>format, lint, scan]
    H --> R[Tool result appended to context]
    F --> R
    R --> K{Context near limit?}
    K -->|yes| S[Compaction: summarise older turns]
    K -->|no| M
    S --> M
```

The loop is: gather context, decide, act, observe the result, repeat until the model decides it is done (or a hook or the user stops it). The important consequence: **the model only learns about the real world through tool results**. If tests are never run, the model never sees them fail. A good workflow gives the agent a cheap, fast way to check its own work (compile, unit tests, linters) so the loop converges on something correct instead of something plausible.

### Context window: the scarce resource

Every request re-sends the whole context. That has three costs:

1. **Quality**: with more irrelevant material in context, adherence to instructions drops and the model gets distracted by stale or contradictory facts. A failed approach that is still in context keeps influencing the next attempt.
2. **Money and latency**: token cost and latency grow with context size (prompt caching softens this, it does not remove it).
3. **Hard limit**: when the window fills, the harness compacts (summarises) older turns. Summaries lose detail: exact error messages, the one constraint you mentioned 40 turns ago.

So the design of every feature below is about **putting the right information in context at the right time and nothing else**:

| Mechanism | Loaded when | Use it for |
| --- | --- | --- |
| Instruction file (`CLAUDE.md`, `AGENTS.md`, Copilot instructions) | Every session, always | Short, always-true facts: build/test commands, architecture map, hard rules |
| Path-scoped rules (`.claude/rules/*.md` with `paths`, Copilot `*.instructions.md` with `applyTo`) | When matching files are touched | Conventions that apply to one part of the code |
| Skill | Only its name + description at start; body when relevant | Repeatable procedures: "write a Flyway migration", "add a Kafka consumer" |
| Subagent | Runs in its own context; only a summary comes back | Noisy or independent work: broad search, test runs, independent review |
| MCP server / CLI tool | Tool names at start; data on call | Live data: tickets, internal docs, metrics, schemas |
| Hook | Never in context unless it outputs something | Deterministic guarantees: format, block, scan |

### Deterministic vs probabilistic parts

This is the single most useful idea to explain in an interview.

| Probabilistic (model decides; may not happen) | Deterministic (harness or CI guarantees) |
| --- | --- |
| Following instructions in `CLAUDE.md` | Permission rules (allow/ask/deny) |
| Choosing to run tests | Hooks on lifecycle events (exit code blocks the action) |
| Remembering a constraint after compaction | Sandbox filesystem/network limits |
| Writing correct code | Compiler, tests, static analysis, SAST in CI |
| Deciding a skill is relevant | Branch protection, required reviewers, CODEOWNERS |

Rule of thumb: **if breaking the rule is a production incident or a compliance finding, it cannot live only in a prompt.** "Never edit Flyway migrations that are already applied" goes in `CLAUDE.md` (so the agent usually gets it right first time) AND in a `PreToolUse` hook (so it cannot happen) AND in CI (so a human cannot do it either). The Claude Code docs say this directly: instruction files are context, not enforced configuration, and permission rules are enforced by the harness, not the model.

### Why instructions, skills and hooks all exist

- **Instructions** fix the "it does not know our project" problem: the model is smart but has never seen your repo. Cheap, always on, but advisory.
- **Skills** fix the "always-on instructions are too expensive" problem: a 300-line procedure for migrations should not sit in context while you fix a CSS bug. Progressive disclosure loads it only when relevant.
- **Hooks** fix the "advisory is not enough" problem: they are code, run every time, and can block.
- **Subagents** fix the "one context gets polluted" problem.
- **MCP** fixes the "it cannot see our systems" problem in a standard, permissioned way.

---

## 2. Harnesses

A harness is everything except the model. When you evaluate an AI tool for an enterprise you are mostly evaluating the harness, because model quality converges between vendors faster than harness controls do.

### What a harness provides

| Capability | What to look for | Why it matters in a bank/broker |
| --- | --- | --- |
| Tools | File read/edit, shell, search, web fetch, MCP client | Each tool is an attack surface and a data-exfiltration path |
| Permissions | Per-tool allow/ask/deny rules, patterns (e.g. `Bash(git push *)`), modes (plan/read-only, ask, auto) | Least privilege; deny by default for network, push, prod credentials |
| Sandboxing | OS-level filesystem and network isolation for shell commands | A prompt-injected `curl` cannot reach an arbitrary host |
| Hooks | Deterministic scripts on lifecycle events | Formatting, protected paths, secret scanning, audit logging |
| Instruction files / memory | Project and org-level instruction files; whether the tool writes its own memory | Org policy can be pushed centrally; auto-written memory must not capture secrets |
| Subagents | Isolated contexts, per-agent tool restrictions and model | Read-only reviewers; cheap models for search |
| Compaction | Automatic summarisation, manual clear/compact | Long sessions degrade; you need control |
| Managed settings | Central policy users cannot override | The only way to enforce firm policy on laptops |
| Telemetry / audit | Logs of prompts, tool calls, cost (e.g. OpenTelemetry export) | Audit trail, cost control, incident investigation |
| Model routing / data residency | Which endpoint, which region, data retention terms | Contractual and regulatory requirement |

Verified examples from Claude Code (December 2026): permission rules are evaluated deny, then ask, then allow; a sandbox (`sandbox.enabled`) isolates Bash with Seatbelt on macOS and bubblewrap on Linux, routing network through a proxy with an allowed-domains list; managed settings can disable bypass-permissions mode (`permissions.disableBypassPermissionsMode`) and restrict hooks to managed ones only (`allowManagedHooksOnly`); OpenTelemetry export is supported for usage metrics. Other harnesses have equivalents under different names; check their docs.

### Categories of tools (no marketing)

| Category | Examples of the shape | Good at | Weak at / risks |
| --- | --- | --- | --- |
| IDE assistant (inline completion + chat + agent mode in the editor) | Copilot in VS Code/JetBrains, Cursor, JetBrains AI | Small, local edits with you watching; low friction | Tends to encourage accepting without reading; context limited to what the IDE exposes |
| Terminal / CLI agent | Claude Code, Codex CLI, Gemini CLI, Copilot CLI, Aider | Multi-file changes, running builds and tests, scripting, full loop | Shell access = biggest blast radius; needs permissions + sandbox |
| Cloud / background agent | Agents that take an issue and open a PR from a hosted runner (e.g. Copilot cloud agent, Claude Code on the web, Codex cloud) | Parallel, well-specified, low-risk tickets; runs isolated from your laptop | You only see the result; needs strong CI, clear specs, and repo/network policy on the runner |
| Code review bot | AI review on PRs (Copilot code review, others) | Second pair of eyes, catches obvious issues, consistent | Noise; false confidence; must never be the only reviewer |
| Chat assistant (no repo access) | General chat UIs | Explaining concepts, drafting docs | Copy-paste workflow leaks data; no verification loop |

Interview framing: these are not competitors, they are different points on an autonomy vs oversight curve. The more autonomy, the more you must invest in specs before and verification after.

### How to evaluate a harness for an enterprise

Ask these, in this order:

1. **Data**: Where do prompts and code go? Retention, training on customer data (contractual opt-out), region/residency, sub-processors. Can it run through our approved cloud account or gateway?
2. **Identity and policy**: SSO, central managed settings users cannot override, ability to disable risky modes, allow/deny lists for MCP servers and plugins.
3. **Blast radius**: permission granularity, sandbox for shell, network egress control, what a cloud agent's runner can reach.
4. **Auditability**: logs of tool calls and commits attributable to a human; telemetry export to our SIEM/observability.
5. **Extensibility without shadow IT**: standard formats (AGENTS.md, MCP, Agent Skills) so we are not locked in and can review extensions like code.
6. **Quality on our code**: a time-boxed pilot on real tickets from our repos, measured with delivery metrics, not demos.
7. **Vendor risk**: the tool is an ICT third-party service. Exit plan, concentration risk, contractual terms (this is where DORA third-party risk management applies to financial entities; see [responsible-use.md](responsible-use.md)).
8. **Cost**: per-seat vs per-token, spend caps, cost visibility per team.

---

## 3. Instruction files

### Names and locations (verified December 2026)

| Tool | File(s) | Scope / loading |
| --- | --- | --- |
| Claude Code | `CLAUDE.md` or `.claude/CLAUDE.md` (project), `~/.claude/CLAUDE.md` (user), `CLAUDE.local.md` (personal, gitignored), managed policy file (org, e.g. `/etc/claude-code/CLAUDE.md` on Linux) | Files from the working directory upwards load at start and are concatenated (not overridden); subdirectory files load when the agent works there. `@path` imports. Docs recommend under 200 lines per file |
| Claude Code (scoped) | `.claude/rules/*.md` with `paths:` frontmatter | Load only when matching files are touched |
| Claude Code + AGENTS.md | Reads `AGENTS.md` when there is no `CLAUDE.md`; if both exist it reads `CLAUDE.md` only unless `CLAUDE.md` imports `AGENTS.md` (`@AGENTS.md`) or the setting is changed | So: keep one source of truth and import it |
| AGENTS.md convention | `AGENTS.md` at repo root and optionally per subproject | Plain Markdown, no required schema; nearest file to the edited code wins. Stewarded by the Agentic AI Foundation (Linux Foundation); read by many agents (Codex, Copilot cloud agent, Cursor, Gemini CLI, etc.) |
| GitHub Copilot | `.github/copilot-instructions.md` (repository-wide), `.github/instructions/**/NAME.instructions.md` with `applyTo` glob frontmatter (path-specific), plus `AGENTS.md`/`CLAUDE.md`/`GEMINI.md` for the agent | Support differs per surface (chat, cloud agent, code review, IDE); check the "custom instructions support" table in GitHub docs |

Practical setup for a mixed-tool team: write the content once in `AGENTS.md`, and make `CLAUDE.md` a two-line file that imports it and adds only Claude-specific notes. Copilot's repository instructions can be short and point to the same conventions. See [`snippets/order-service/CLAUDE.md`](snippets/order-service/CLAUDE.md) and [`AGENTS.md`](snippets/order-service/AGENTS.md).

### What belongs in an instruction file

Think "what would I tell a strong contractor on day one, in five minutes".

- **Commands**: exact build, test, single-test, lint, format, run-locally commands. This is the highest-value content; without it the agent guesses (`mvn test` vs `./gradlew test`, which profile, which Docker dependency).
- **Architecture map**: one short paragraph + a list of modules/packages and what lives where; links to deeper docs (ADRs, runbooks) instead of copying them.
- **Conventions that are not obvious from the code**: "money is `Money(BigDecimal, Currency)`, never `double`"; "all Kafka consumers must be idempotent via the `processed_events` table"; "we use constructor injection".
- **Do / don't**: things the agent will otherwise get wrong, phrased concretely. "Do not edit `V*__*.sql` files that exist on `main`; add a new migration."
- **Definition of done**: "compile, `./mvnw verify` green, new behaviour covered by a test that fails without the change, no new warnings from SpotBugs, docs updated if a public API changed."
- **Where to ask/look**: pointers to `docs/`, ADR index, runbooks.

### What does NOT belong

- **Secrets, hostnames of production systems, customer data, internal URLs with tokens.** The file is in git and is sent to the model provider on every request.
- **Long prose and history.** It costs context on every request and dilutes the important lines.
- **Things a tool already enforces.** Formatting and import order belong to Spotless/Checkstyle + a hook, not to a sentence. If a linter can enforce it, a sentence is a weaker duplicate.
- **Generic advice** ("write clean code", "follow SOLID"). The model already "knows" it; it changes nothing.
- **Stale facts.** A wrong instruction is worse than none: the agent will follow it confidently.

### Hierarchy and scope

```mermaid
flowchart TB
    O[Org / managed policy<br/>security + compliance rules] --> U[User-level<br/>personal preferences]
    U --> R[Repo root AGENTS.md / CLAUDE.md<br/>commands, architecture, hard rules]
    R --> P[Path-scoped rules<br/>persistence, tests, API]
    R --> S[Subdirectory files<br/>module-specific notes]
    P --> T[Task prompt<br/>this change only]
    S --> T
```

Broad and stable at the top, narrow and specific near the code. In Claude Code all levels are concatenated, so contradictions are your problem: the docs warn the model may pick one arbitrarily. The task prompt and the nearest file usually win in practice.

### Keeping them short and current

- Treat the file as code: reviewed in PRs, owned (CODEOWNERS), with a size budget.
- Every time the agent makes the same mistake twice, decide: one-line instruction, path-scoped rule, skill, or hook? Prefer the most deterministic option that is cheap.
- Every time a line has not mattered for months, delete it.
- Generate a first draft with the tool (`/init` in Claude Code) and then cut it down; generated drafts are long and generic.

---

## 4. Prompts (summary; full detail in [prompting.md](prompting.md))

A good task prompt has: **goal and why**, **context and pointers** (files, tickets, ADRs), **constraints** (what must not change, performance, compatibility), **acceptance criteria as tests**, **out of scope**, **expected output** (diff, plan, PR description), and **how to verify**. The weak version of almost every prompt is a single verb and a noun ("add cancel order"). The strong version reads like a good ticket.

Workflows that matter:

- **Plan first**: ask for a plan (or use a read-only plan mode), review it, then implement. Cheapest place to catch a wrong approach.
- **Spec-driven**: write the spec (behaviour, API contract, edge cases, test list) as a file, have the agent implement against it, keep the spec in the repo next to the code.
- **Test-first with the agent**: have it write failing tests from the acceptance criteria, you review the tests, then it implements.
- **Restart the context** when it is polluted (two failed approaches, long debugging transcript), when switching tasks, or before an independent review. Carry over a short written summary, not the transcript.

Templates: [`snippets/prompts/`](snippets/prompts/).

---

## 5. Skills

### What a skill is

A skill is a **folder with a `SKILL.md` (YAML frontmatter + instructions) and optional scripts, references and assets**, that the agent loads on demand. It is the packaging of "how we do X here".

Progressive disclosure, as described by the Agent Skills spec (agentskills.io, which Claude Code follows):

1. **Metadata** (`name` + `description`, roughly a hundred tokens) is loaded at startup for every skill, so the agent knows what exists.
2. **Instructions** (the `SKILL.md` body, recommended under ~5000 tokens / 500 lines) load when the skill is activated.
3. **Resources** (`scripts/`, `references/`, `assets/`) load or execute only when needed. Scripts are executed, so their source does not consume context; only their output does.

This is why you can have 30 skills without paying for them on every request.

### Anatomy of SKILL.md (verified against agentskills.io and Claude Code docs)

```markdown
---
name: write-flyway-migration          # spec: required, lowercase/digits/hyphens, max 64, must match folder
description: >-                       # spec: required, max 1024 chars; WHAT it does + WHEN to use it
  Creates a new Flyway SQL migration for order-service with the next version number
  and our safety rules. Use when adding or changing tables, columns, indexes or
  constraints in the order database.
allowed-tools: Read Grep Bash(./scripts/*)   # optional, experimental in the spec; support varies
---
# Steps, rules, examples, links to references/ and scripts/
```

- In Claude Code, skills live in `.claude/skills/<name>/SKILL.md` (project, commit it) or `~/.claude/skills/<name>/SKILL.md` (personal); plugins and managed settings can ship them too. Claude Code treats most frontmatter as optional (the name defaults to the folder name) and adds its own fields such as `disable-model-invocation`, `user-invocable`, `context: fork`, `argument-hint`, and `${CLAUDE_SKILL_DIR}` to reference bundled scripts. Custom slash commands have been merged into skills.
- To stay portable across tools, always include `name` and `description` as the open spec requires.
- The `description` is the trigger. "Helps with database" never fires at the right time; "Use when adding or changing tables, columns, indexes or constraints" does.

### Skill vs instruction vs script vs hook

| Need | Use | Example |
| --- | --- | --- |
| Always true, one line, affects most tasks | Instruction file | "Money is `Money(BigDecimal, Currency)`" |
| Applies to a folder or file type | Path-scoped rule | Persistence conventions for `**/persistence/**` |
| Multi-step procedure used sometimes | Skill | Write a Flyway migration; add a Kafka consumer; prepare a release note |
| Deterministic computation the model is bad at | Script (inside a skill or standalone) | Compute next migration version; validate an Avro schema |
| Must always happen / must never happen | Hook or permission rule (+ CI) | Format after edit; block edits to applied migrations |
| Needs live data from a system | MCP server or CLI | Ticket details, runbook search, metrics |

Complete examples:

- [`write-flyway-migration/`](snippets/order-service/.claude/skills/write-flyway-migration/): `SKILL.md`, `scripts/next-migration-version.sh`, `references/zero-downtime-rules.md`.
- [`add-kafka-consumer/`](snippets/order-service/.claude/skills/add-kafka-consumer/): `SKILL.md`, `assets/IdempotentConsumerTemplate.java.txt`.

---

## 6. Hooks

Hooks are **user-defined commands the harness runs at lifecycle events**. They are the deterministic layer: they run every time, regardless of what the model "decides".

Verified for Claude Code (December 2026):

- Configured under `"hooks"` in settings files: `~/.claude/settings.json`, `.claude/settings.json` (shared, committed), `.claude/settings.local.json` (personal), managed policy settings, plugins, and also in skill/subagent frontmatter.
- Structure: event name -> list of matcher groups (`matcher`, e.g. `"Edit|Write"` or `"Bash"`) -> list of handlers (`type: "command"` and `command`; other handler types exist: `http`, `mcp_tool`, `prompt`, `agent`).
- Common events: `SessionStart`, `UserPromptSubmit`, `PreToolUse`, `PermissionRequest`, `PostToolUse`, `PostToolUseFailure`, `Stop`, `SubagentStop`, `PreCompact`, `SessionEnd`, and many more (check the hooks reference for the full list).
- Input: JSON on stdin with `session_id`, `cwd`, `hook_event_name`, and for tool events `tool_name` and `tool_input` (e.g. `tool_input.file_path` for Edit/Write, `tool_input.command` for Bash).
- Exit code `0` = OK (JSON on stdout is applied); exit code `2` = blocking error, stderr is fed back (for `PreToolUse` the tool call is blocked); other codes = non-blocking error.
- Structured output: `PreToolUse` can return `hookSpecificOutput.permissionDecision` (`allow`/`deny`/`ask`/`defer`) with a reason; `Stop` can return `"decision": "block"` with a `reason` to make the agent keep working. Check `stop_hook_active` to avoid infinite loops.
- `$CLAUDE_PROJECT_DIR` points at the project root.

```mermaid
sequenceDiagram
    participant M as Model
    participant H as Harness
    participant PH as PreToolUse hook
    participant T as Tool
    participant QH as PostToolUse hook
    M->>H: tool call Edit(file_path=V3__orders.sql)
    H->>PH: JSON on stdin
    PH-->>H: exit 2 + "applied migration, add a new one"
    H-->>M: tool blocked, reason as feedback
    M->>H: tool call Write(V12__add_order_index.sql)
    H->>PH: JSON on stdin
    PH-->>H: exit 0
    H->>T: write file
    H->>QH: JSON on stdin
    QH-->>H: formatter + secret scan OK
    H-->>M: tool result
```

Typical uses (all in [`snippets/order-service/.claude/`](snippets/order-service/.claude/)):

| Hook | Event / matcher | Script |
| --- | --- | --- |
| Block edits to protected paths (applied migrations, CI config, `.env`, secrets) | `PreToolUse` / `Edit\|Write` | [`protect-paths.sh`](snippets/order-service/.claude/hooks/protect-paths.sh) |
| Block dangerous shell commands (`git push --force`, `rm -rf /`, prod kubectl contexts, `curl \| sh`) | `PreToolUse` / `Bash` | [`block-dangerous-bash.sh`](snippets/order-service/.claude/hooks/block-dangerous-bash.sh) |
| Format Java after each edit | `PostToolUse` / `Edit\|Write` | [`format-java.sh`](snippets/order-service/.claude/hooks/format-java.sh) |
| Secret scan of the edited file | `PostToolUse` / `Edit\|Write` | [`secret-scan.sh`](snippets/order-service/.claude/hooks/secret-scan.sh) |
| Refuse to finish while the build is red | `Stop` | [`verify-before-stop.sh`](snippets/order-service/.claude/hooks/verify-before-stop.sh) |

Caveats you should say out loud:

- Hooks run with **your** user's permissions. A hook in a cloned repo's `.claude/settings.json` is code from that repo; review it like a build script. Enterprises can restrict to managed hooks only.
- A `PreToolUse` guard on `Edit|Write` does not stop the same change via `Bash` (`sed -i`, `echo >`). Combine with permission deny rules, the sandbox, and CI checks. Defence in depth.
- Keep hooks fast. A 3-minute test suite on every edit will make people disable the hook. Run fast checks per edit and the full suite at `Stop` or in CI.

---

## 7. Wikis and knowledge bases for agents

The agent is only as good as what it can find. The same structure helps a new human joiner.

### Docs-as-code layout that works for agents and humans

```
order-service/
├── AGENTS.md                 # 1-page entry point: commands, map, rules, links
├── CLAUDE.md                 # @AGENTS.md + Claude-specific notes
├── docs/
│   ├── README.md             # index: one line per doc, "read this when..."
│   ├── architecture.md       # context diagram, modules, data flow, topics
│   ├── adr/                  # decisions: context, decision, consequences
│   │   ├── README.md         # ADR index with status
│   │   └── 0007-idempotent-execution-consumer.md
│   ├── runbooks/             # operational procedures, one per alert
│   ├── api/                  # OpenAPI specs (source of truth), AsyncAPI for Kafka
│   └── glossary.md           # domain terms: fill, partial fill, ISIN, settlement
```

Principles:

- **Index + progressive disclosure**: the agent reads `AGENTS.md`, which links to `docs/README.md`, which says "read `adr/0007` when touching the execution consumer". Each step is cheap; nothing loads unless relevant. This is the same idea as skills, applied to docs.
- **One fact, one place.** Instruction files link to docs; they do not copy them. Copies drift.
- **Machine-checkable where possible**: OpenAPI/AsyncAPI files, schema files, and ADR status fields are more reliable than prose because CI can validate them against the code.
- **Docs change in the same PR as code.** Put it in the definition of done and the PR template. An agent is very good at updating docs when asked in the same task; ask.
- **Rot detection**: owners per folder, "last reviewed" dates on runbooks, link checking in CI, and a rule that an incident postmortem updates the runbook.

See [`snippets/order-service/docs/README.md`](snippets/order-service/docs/README.md) and the example [ADR](snippets/order-service/docs/adr/0007-idempotent-execution-consumer.md).

### llms.txt

A proposal (Jeremy Howard, 2024; still described as an informal, open proposal, not a ratified standard) for a Markdown file at `/llms.txt` on a website: an H1 with the project name (the only required part), an optional blockquote summary, and H2 sections with lists of links to Markdown versions of pages. Several documentation sites publish one (the Claude Code and MCP docs both do). Relevance for an internal team: the pattern (a curated, link-only index in Markdown) is exactly what `docs/README.md` should be. Do not over-sell it as something every agent automatically reads.

### MCP: connecting internal knowledge and tools

The **Model Context Protocol** is an open protocol (JSON-RPC based) that lets a host application (the harness) connect to **servers** that expose **tools** (functions the model can call), **resources** (data) and **prompts** (templates). Anthropic donated it to the Agentic AI Foundation under the Linux Foundation in December 2025. The current spec version at the time of writing is dated 2026-07-28.

Typical enterprise MCP servers: issue tracker (read the ticket), internal docs/wiki search, read-only observability (logs/metrics for a service), schema registry, CI status. In Claude Code a project shares servers through `.mcp.json` at the repo root (interactive sessions ask for approval before using project-scoped servers), supports `${VAR}` and `${VAR:-default}` expansion so tokens stay in the environment, and administrators can provide or restrict servers through managed configuration. See [`snippets/order-service/.mcp.json`](snippets/order-service/.mcp.json).

Security, straight from the spec's principles: tools are arbitrary code execution, tool descriptions from untrusted servers are untrusted, and the host must get user consent before exposing data or invoking tools. In practice: only approved servers, read-only credentials by default, scoped tokens, no server that fetches arbitrary internet content without a strong reason (prompt injection). Note also the docs' own advice that CLI tools (`gh`, `aws`) are often more context-efficient than an MCP server.

### RAG vs agentic search (brief)

- **RAG (retrieval-augmented generation)**: pre-index documents into embeddings; at query time retrieve top-k chunks by similarity and put them in the prompt. Good for large, stable, prose-heavy corpora (policies, a big wiki) and for chat products. Costs: an index to build, secure and keep fresh; chunking loses structure; access control must be enforced at retrieval time.
- **Agentic search**: the agent uses tools (grep, file read, search APIs) iteratively, like a developer would. Good for code: the repo is the source of truth, always fresh, structure preserved, no index to secure. Costs: more tool calls and tokens per question; it needs a good map (instruction file + docs index) to be efficient.
- Coding agents mostly use agentic search on the repo and may call a RAG-backed MCP server for the big internal wiki. Say that, and say why.

---

## 8. Subagents and multi-agent workflows

### What a subagent is

A subagent is a separate agent instance with **its own context window, system prompt, tool set and (optionally) model**, started by the main agent with a task message. Only its final summary returns. In Claude Code they are Markdown files with YAML frontmatter in `.claude/agents/` (project) or `~/.claude/agents/` (user); `name` and `description` are required, and optional fields include `tools`, `disallowedTools`, `model`, `permissionMode`, `skills`, `mcpServers`, `hooks`, `maxTurns` and `isolation: worktree` (run in a temporary git worktree). See [`security-reviewer.md`](snippets/order-service/.claude/agents/security-reviewer.md) and [`test-writer.md`](snippets/order-service/.claude/agents/test-writer.md).

### When to parallelise (and when not)

Use subagents / parallel agents when work is:

- **Independent**: different files, modules or questions with no shared state (e.g. "find every consumer of `executions.v1` across 6 repos").
- **Noisy**: broad search, log analysis, running a big test suite; you want the conclusion, not 20k tokens of output in your main context.
- **A second opinion**: an independent reviewer that did not write the code and has not seen the author's reasoning.

Do not parallelise:

- Tightly coupled changes (the API and its only caller): agents will make conflicting assumptions.
- Tasks you have not specified well: you just get N wrong answers faster.
- Anything where merging the results is harder than doing the work.

### Patterns

```mermaid
flowchart LR
    subgraph Coordinator / worker
      C[Coordinator<br/>plans, splits, integrates] --> W1[Worker: portfolio-service<br/>worktree A]
      C --> W2[Worker: order-service<br/>worktree B]
      C --> W3[Worker: contract tests<br/>worktree C]
      W1 --> C
      W2 --> C
      W3 --> C
    end
    C --> R[Independent reviewer<br/>read-only tools, fresh context]
    R -->|findings| C
    C --> HU[Human review + CI]
```

- **Coordinator / worker**: one agent plans and splits; workers execute narrow tasks with narrow tools; the coordinator integrates. The coordinator's quality is the bottleneck; give it the spec.
- **Independent reviewer**: a read-only subagent with a review checklist and no access to the author's conversation. It has none of the author's confirmation bias. It is still not a substitute for a human reviewer.
- **Git worktrees**: `git worktree add ../order-svc-feature-x feature-x` gives each agent its own working directory on its own branch sharing one `.git`. No agent overwrites another's files; you review and merge each branch normally. Claude Code can create worktrees for subagents (`isolation: worktree`).

### Cost and failure modes

- **Tokens scale with agents.** Each subagent has its own context; Claude Code's docs say agent teams use roughly 7x more tokens than a standard session when teammates run in plan mode. Use cheaper models for search/summarise workers.
- **Telephone game**: the summary that comes back loses detail; a worker can report "all tests pass" when it ran the wrong module. Verify claims with commands, not summaries.
- **Conflicting edits** without worktrees; **semantic conflicts** even with them (two branches that each compile but not together).
- **Runaway loops**: agents that keep "fixing" each other's output. Cap turns, cap budget.
- **Review bottleneck**: five agents produce five PRs; one human reviews them. Throughput is limited by review capacity, so parallelism beyond that is waste.

---

## 9. Verification (summary; full detail in [verification.md](verification.md))

The senior skill is not prompting, it is **knowing that the output is right**. AI-generated code fails differently from human code: it is fluent, consistent, well-named and confidently wrong in exactly the places that need domain knowledge (money, concurrency, idempotency, failure handling, security).

Pipeline, cheapest first:

1. **Tests first**: acceptance tests written or reviewed by you before trusting the implementation; make sure they fail without the change.
2. **Read the whole diff** like a reviewer: does every line have a reason? What did it change that you did not ask for?
3. **Compile + static analysis**: compiler warnings, Error Prone/SpotBugs, Checkstyle, Sonar rules.
4. **Security**: SAST, dependency/SCA scan (does the dependency even exist? licence?), secret scanning.
5. **Mutation testing** (PIT) on the changed classes: detects tests that execute code without asserting anything.
6. **Behavioural checks**: concurrency tests for shared state, integration tests with Testcontainers (real Postgres/Kafka), performance check for hot paths (query plans, N+1, allocation).
7. **Human review with a checklist**: [`snippets/checklists/ai-generated-code-review.md`](snippets/checklists/ai-generated-code-review.md).

Five plausible-but-wrong examples in the Acme Invest domain with corrected versions: `double` for money, non-idempotent `executions.v1` consumer, check-then-act race on cash balance, SQL injection in order search, swallowed exceptions in a Kafka listener. See [verification.md](verification.md) and [`snippets/java/`](snippets/java/).

---

## 10. Responsible use in a regulated enterprise (summary; full detail in [responsible-use.md](responsible-use.md))

- **Approved tools only**, configured through the approved channel (enterprise tenant, gateway, managed settings). Personal accounts and copy-paste into public chat are data leaks.
- **Data classification decides what may enter a prompt.** Source code and synthetic test data: usually yes in an approved tool. Customer PII, account numbers, production logs with personal data, secrets, non-public price-sensitive information: no, unless policy explicitly allows a specific tool and purpose.
- **Prompt injection**: anything the agent reads (tickets, web pages, dependency READMEs, log lines, PR comments) can contain instructions. Treat tool output as untrusted data, keep the agent's permissions small, require approval for side-effecting actions.
- **Least privilege**: read-only by default; no production credentials on developer machines the agent can use; deny `git push`, network and destructive commands unless needed; sandbox.
- **Supply chain**: models invent plausible package names; attackers register them. Every new dependency is checked against the internal registry/proxy and approved like any other.
- **Accountability and audit**: the human who merges owns the code. PRs record AI assistance; commits are attributable; tool logs retained per policy.
- **Regulation (verified December 2026)**: the EU AI Act is in force (AI literacy and prohibited practices since 2 February 2025; GPAI obligations since 2 August 2025; high-risk dates moved by the 2026 "Digital Omnibus" to 2 December 2027 for Annex III and 2 August 2028 for Annex I). Credit scoring of natural persons is an Annex III high-risk use; a coding assistant normally is not, but code that implements such a system is. DORA (Regulation (EU) 2022/2554) applies from 17 January 2025 and makes AI coding vendors ICT third-party providers subject to risk management. **Firm policy always wins.**

---

## 11. Guiding peers (summary; full detail in [team-playbook.md](team-playbook.md))

- A one-page onboarding guide: approved tools, data rules, the standard loop (spec -> plan -> tests -> implement -> verify -> PR), and how to ask for help.
- A PR template section: what AI did, what the human verified, risk areas checked ([`pull_request_template.md`](snippets/order-service/.github/pull_request_template.md)).
- Shared, reviewed team assets: `AGENTS.md`, skills, hooks, prompt templates, kept in the repo.
- Honest measurement: DORA metrics (change lead time, deployment frequency, change fail rate, failed deployment recovery time, deployment rework rate), review time, escaped defects, developer survey. Never lines of code or "% AI-written".
- Failure patterns to watch: rubber-stamp reviews of large AI diffs, junior engineers who cannot explain their PR, instruction-file sprawl, everyone with a private prompt collection, cost surprises.

---

## Common mistakes / red flags

- "The agent said tests pass." You did not see them run, or they assert nothing.
- Huge AI-generated PRs (2,000 lines) that nobody can review properly. Ask for small, stacked changes.
- Rules that matter only in a prompt or `CLAUDE.md` ("never touch migrations") with no hook/permission/CI backing.
- A 900-line `CLAUDE.md` full of generic advice and stale commands.
- Pasting a production stack trace with customer IDs or an account statement into a chat tool.
- `bypassPermissions`/"YOLO" mode on a laptop with cloud credentials and a VPN to production.
- Adding a dependency the agent suggested without checking it exists in the approved registry and what its licence is.
- Approving an MCP server because it is popular, without reviewing what data it can reach and who maintains it.
- Letting the AI reviewer be the only reviewer.
- Continuing a 3-hour session after two failed approaches instead of resetting with a short summary.
- Measuring success by "% of code written by AI".
- Not being able to explain, line by line, code you merged. In a regulated firm, "the AI wrote it" is not an answer to an auditor or an incident review.

---

## Interview questions

**1. What is a coding agent, technically?**
A model in a loop inside a harness. The harness sends context (system prompt, instruction files, tool definitions, history), the model returns text or a tool call, the harness checks permissions, runs hooks, executes the tool and appends the result, and repeats until the model stops. The model is probabilistic and stateless; the harness is deterministic and is where control lives.

**2. Why is context the scarce resource and how do you manage it?**
Everything is re-sent every turn, so irrelevant context costs quality, money and latency, and compaction loses detail. I keep instruction files short, push procedures into skills that load on demand, send noisy work to subagents, use plan-first to avoid long wrong paths, and restart with a short written summary when the session has dead ends in it.

**3. Where would you put the rule "never edit an applied Flyway migration"?**
In three places: one line in `AGENTS.md` so the agent gets it right first time; a `PreToolUse` hook (plus a permission deny rule) so the agent cannot do it; and a CI check comparing migration checksums against `main` so no one can. The prompt is guidance, the hook and CI are guarantees.

**4. What goes into a CLAUDE.md / AGENTS.md and what does not?**
In: exact build/test/lint commands, a short architecture map, non-obvious conventions, concrete do/don'ts, definition of done, pointers to docs. Out: secrets, production details, long prose, generic advice, anything a linter enforces. Keep it under a couple of hundred lines, reviewed like code, with one source of truth (`CLAUDE.md` importing `AGENTS.md` in a mixed-tool team).

**5. What is a skill and when would you write one instead of an instruction?**
A folder with `SKILL.md` (frontmatter `name` + `description`, then instructions) plus optional scripts and references, loaded on demand through progressive disclosure. I write one for a repeatable multi-step procedure that only some tasks need (Flyway migration, new Kafka consumer); a one-line always-true rule stays in the instruction file; deterministic logic goes in a script the skill calls.

**6. Give an example of a hook and explain its exit codes.**
`PreToolUse` with matcher `Edit|Write` runs `protect-paths.sh`, which reads the JSON on stdin, extracts `tool_input.file_path`, and exits 2 with a message on stderr if the path is an applied migration or a secrets file. Exit 2 blocks and feeds the reason back to the model; exit 0 allows; other codes are non-blocking errors. I pair it with a deny rule because a Bash `sed` would bypass an Edit-only hook.

**7. How do you verify AI-generated code?**
Tests I wrote or reviewed first and saw fail; read the full diff; compile and static analysis; SAST, dependency and secret scans; mutation testing for test quality; concurrency/integration tests for shared state; performance check on hot paths; and a domain checklist: money types, idempotency, races, injection, error handling, logging of sensitive data, over-engineering.

**8. Name typical bugs in AI-generated Java backend code.**
`double` for money; Kafka consumers that are not idempotent under redelivery; check-then-act races on balances; SQL built with string concatenation; exceptions caught and logged then swallowed (so offsets commit and data is lost); invented library methods or config properties; tests that mock everything and assert nothing; unnecessary abstraction layers; insecure defaults like permissive CORS or disabled TLS verification in a client.

**9. What data may you put into a prompt?**
Whatever the firm's data classification and AI policy allow for that specific approved tool. Typically source code and synthetic data are fine in an enterprise-approved tool; customer PII, account data, production logs with personal data, credentials and price-sensitive information are not. When in doubt, anonymise, use synthetic reproductions, or ask the data owner. Policy wins over convenience.

**10. What is prompt injection and how do you defend a coding agent against it?**
Instructions hidden in content the agent reads (a ticket, a README, a web page, a log line) that the model may follow. Defences: treat tool output as data, least-privilege permissions, require approval for side effects, sandbox shell and network, restrict MCP servers to approved ones, no secrets reachable from the agent's environment, and human review before merge or deploy.

**11. How would you evaluate an AI coding tool for the firm?**
Data handling (retention, training, residency), identity and central policy (SSO, managed settings), blast-radius controls (permissions, sandbox, egress), audit and telemetry, open formats to avoid lock-in, a measured pilot on real tickets, vendor and concentration risk as an ICT third party, and cost controls.

**12. When do you use subagents or parallel agents?**
For independent or noisy work (broad search, test runs, multi-repo impact analysis) and for an independent read-only reviewer. Not for tightly coupled changes or poorly specified tasks. Each gets its own worktree if it edits code. I keep the number of parallel streams at or below what I can actually review.

**13. Who is accountable for AI-generated code?**
The engineer who submits it and the reviewer who approves it, exactly as for human code. The tool has no accountability. That is why I must be able to explain every line and why the PR records what was AI-assisted and what was verified.

**14. How do you measure whether AI tools help the team?**
Delivery outcomes over time for the same team: DORA metrics (change lead time, deployment frequency, change fail rate, failed deployment recovery time, rework rate), review turnaround, escaped defects, plus developer experience surveys. Not lines of code, not acceptance rate, not "% AI-written": those are easy to inflate and say nothing about value or risk.

**15. How would you onboard a peer to safe AI-assisted development?**
One page of rules (approved tools, data, accountability), the team's standard loop, shared assets in the repo (instructions, skills, hooks, templates), a pairing session on a real ticket where I show plan-first and verification, and review of their first AI-assisted PRs with the checklist. Then let them go and look at outcomes, not usage.

**16. What does the EU AI Act or DORA mean for a developer using coding agents?**
For DORA: the AI vendor is an ICT third-party provider, so it goes through third-party risk management, and AI-produced changes go through the same change management and testing as any change; resilience is not lowered because a tool wrote the code. For the AI Act: the firm must support AI literacy for staff using AI, and if we build a system in a high-risk category such as creditworthiness of natural persons, that system carries obligations no matter who wrote the code. Day to day: follow firm policy, which already translates these.

**17. When do you restart a session?**
When switching to an unrelated task, after two failed approaches, when the agent repeats a mistake you already corrected (sign the correction got lost), or before a review so the reviewer has a fresh context. I keep a short progress note or spec file so restarting is cheap.

**18. What is MCP and what are its risks?**
An open protocol for connecting agents to servers that expose tools, resources and prompts. It standardises integrations (tickets, docs, observability). Risks: tools are code execution, tool descriptions can carry injected instructions, servers can exfiltrate data, and over-broad tokens. Approved servers only, scoped read-only credentials, user consent for actions, central allow lists.

---

## Explain it in 60 seconds

"I think of a coding agent as a model inside a harness. The model is probabilistic: it proposes code and tool calls. The harness is deterministic: it runs the tools, enforces permissions, runs hooks and manages the context window, which is the scarce resource. So I put guidance in short instruction files and on-demand skills, and anything that must always or never happen in hooks, permission rules and CI. I work plan-first with a clear spec and acceptance tests, and I keep sessions focused and restart when they get polluted. The real senior skill is verification: tests that I've seen fail, reading the whole diff, static and security analysis, mutation testing, and a checklist for the bugs these tools typically make in our domain, like doubles for money, non-idempotent consumers and races on balances. In a regulated firm I use only approved tools, never put customer data or secrets in prompts, assume anything the agent reads may be hostile, give it least privilege, and I remain accountable for every line I merge. I measure impact with delivery metrics, not lines of code, and I help teammates adopt the same loop."
