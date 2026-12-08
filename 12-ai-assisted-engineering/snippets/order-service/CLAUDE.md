@AGENTS.md

## Claude Code specifics
- Shared team conventions live in AGENTS.md (imported above) so Copilot, Codex and others read the same rules. Edit them there, not here.
- Path-scoped rules: `.claude/rules/` (e.g. persistence rules load only when touching persistence code).
- Skills: use `write-flyway-migration` for any schema change and `add-kafka-consumer` for a new consumer.
- Subagents: ask `security-reviewer` to review before you report a task as done; use `test-writer` to draft tests from a spec.
- Hooks format Java after edits, scan for secrets, block protected paths, and run `./mvnw -q test` before you stop. If a hook blocks you, read its message and adjust; do not try to work around it with Bash.
- For non-trivial tasks, propose a plan first and save approved plans to `docs/plans/<ticket>.md`.

# Compact instructions
When compacting, keep: the task goal, acceptance criteria, files changed so far, failing test names and exact error messages, and decisions made with their reasons.
