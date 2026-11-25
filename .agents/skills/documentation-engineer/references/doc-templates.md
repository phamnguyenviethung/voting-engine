# Document Templates

These are menus, not forms. Before using one, check whether the project has its own template (for example `_template.md`) and follow that first. Include only the sections the subject needs. Omit the rest. A short accurate document is better than a padded one.

## Architecture overview

Purpose and scope · system context · boundaries and ownership · major components and responsibilities · data and state ownership · key flows · external integrations · decisions and trade-offs · constraints and limits · where to look in the code.

## Service / system deep dive

What problem the service owns and its boundaries · entry points (HTTP, consumers, schedulers) · internal structure · main execution flows · data and state management · dependencies and contracts · error handling and recovery · concurrency and edge cases · operational notes · source references.

## Feature

Purpose and user problem · requirements · expected behavior · business rules · main workflows · state transitions · validation and failure behavior · implementation mapping (which components do what) · limitations · acceptance criteria if they exist.

## Workflow / process

Trigger and entry point · preconditions · step sequence · component interactions · data changes · side effects · failure paths and compensation · expected outcome.

## Data and domain model

Domain concepts · entities and responsibilities · relationships · data ownership across services · lifecycle and states · invariants · persistence mapping · validation rules · integrity constraints (unique keys, foreign keys, locks).

## Architecture Decision Record (ADR)

Title and status · context · options considered · decision · rationale · consequences · related decisions.
Only record rationale that is documented or confirmed. If you are documenting an existing decision with unknown history, say so and describe the observed implementation.

## Runbook

When to use it (symptoms, alerts) · impact · how to confirm the diagnosis · steps to mitigate or fix, in order, with exact commands · how to verify recovery · rollback · escalation. Every command and metric name must be checked against the repo or config.

## README

What this is and why it exists · quick start (verified commands) · structure in one level · where deeper docs live. Keep it short and link out.

## Audit report

See `audit-report-format.md`.
