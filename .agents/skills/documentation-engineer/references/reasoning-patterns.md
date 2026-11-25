# Reasoning Patterns

Use these as ways to organize an explanation. They are not headings to copy into the doc. Pick the one or two that fit the subject, and let the section structure follow the content.

| Pattern | Shape | Use for |
|---|---|---|
| Problem → Solution | Problem, why it matters, what the system does, result | Why a component or mechanism exists |
| Decision → Rationale | Context, options, choice, why, trade-offs | Design decisions and ADRs |
| Flow → Outcome | Trigger, steps, state changes, side effects, result | Execution flows and workflows |
| State → Transition | State, trigger, guard, new state, effects | Lifecycles and status models |
| Failure → Recovery | Failure, impact, detection, recovery | Resilience, retries, compensation |
| Invariant → Enforcement | Rule, how it could break, what enforces it, guarantee | Consistency, concurrency, uniqueness |
| Change → Impact | Change, affected components, dependencies, risks | Maintenance and migration notes |

## Rationale integrity

Keep four things apart when explaining a decision:

1. What the code does (verified).
2. What the user or a document says the reason was (attribute it).
3. What you infer the reason might be (mark as inferred).
4. What is unknown (say so).

Never write a "because" you cannot trace to one of the first two. If the reason is unknown, document the observed behavior and its consequences, and label any engineering assessment as yours.

## Decision write-up checklist

- Context: the requirement or constraint that forced a choice.
- Alternatives that were realistic, and why they fit less (only if known or clearly inferable, and labeled).
- The decision and the responsibilities it creates.
- Consequences: benefits, costs, remaining limits, and what would justify revisiting it.
