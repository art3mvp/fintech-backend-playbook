# order-service docs index

One line per document: what it is and **when to read it**. Agents and humans start here.
Keep this file short; it is an index, not documentation.

> Playbook note: this is an illustrative index for a real service. In this playbook only
> `adr/0007-idempotent-execution-consumer.md` exists; the other links show the intended layout.

## Architecture
- [architecture.md](architecture.md) - context diagram, modules, topics produced/consumed. Read first when new to the service.
- [glossary.md](glossary.md) - order, fill, partial fill, ISIN, GTD, settlement. Read when a domain term is unclear.

## Decisions (ADRs) - read the ADR before changing the area it covers
- [adr/0003-jdbc-not-jpa.md](adr/0003-jdbc-not-jpa.md) - why persistence is plain JDBC. Touching `persistence/`.
- [adr/0004-order-state-machine.md](adr/0004-order-state-machine.md) - allowed transitions and who triggers them. Touching `OrderStatus` or cancel/amend.
- [adr/0005-outbox-for-order-events.md](adr/0005-outbox-for-order-events.md) - why events go through the outbox. Publishing any event.
- [adr/0007-idempotent-execution-consumer.md](adr/0007-idempotent-execution-consumer.md) - inbox pattern for `executions.v1`. Writing or changing any consumer.

## APIs (source of truth, validated in CI)
- [api/openapi.yaml](api/openapi.yaml) - REST contract.
- [api/asyncapi.yaml](api/asyncapi.yaml) - Kafka topics, schemas, keys.

## Operations
- [runbooks/](runbooks/) - one runbook per alert, named after the alert. Read when an alert fires or before changing alerting.
- [postmortems/](postmortems/) - blameless postmortems. Read before changing an area that had an incident.

## Ways of working
- [prompts/](prompts/) - prompt templates for AI-assisted tasks.
- [plans/](plans/) - approved plans/specs for in-flight work (deleted or archived after merge).

## Keeping docs alive
- Docs change in the same PR as the code (definition of done in `AGENTS.md`).
- Each folder has an owner in `CODEOWNERS`; runbooks carry a `last-reviewed:` date; CI checks links.
