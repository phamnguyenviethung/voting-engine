# Diagram Guidelines

A diagram is justified only when it explains structure, interaction, or lifecycle faster or more clearly than prose. If you cannot say what question the diagram answers, leave it out.

## Choosing a type

| Question | Diagram |
|---|---|
| What is inside and outside the system boundary? | System context |
| How is the system organized? | Component |
| Who calls whom, in what order, including async messages? | Sequence |
| How does data move and where is it stored? | Data flow |
| How does an entity change over time? | State machine |
| How is a decision process or algorithm executed? | Flowchart |
| Where does it run? | Deployment |
| Which comparison drives a choice? | Table, not a diagram |

## Rules

1. **One abstraction level per diagram.** Do not mix system context with method-level calls. Split instead.
2. **Grounded in evidence.** Every node, edge, and transition must trace to code, config, schema, or an explicit requirement. If a relationship is inferred, label it. Do not add boxes to look complete.
3. **Consistent naming.** Use the same names as the code and the surrounding docs.
4. **Readable when rendered.** Keep roughly under 12 nodes. Split large diagrams. Avoid crossing edges when you can reorder.
5. **Async is explicit.** In sequences, distinguish synchronous calls from published events and show which service owns each step. Show where a failure branch leaves the happy path when it matters.
6. **Explain it.** Introduce the diagram, then state what the reader should take from it and what it does not show (retries, timeouts, ordering guarantees, and so on).

## Workflow

1. Reuse an existing diagram if it is still accurate.
2. Update it if the implementation changed.
3. Create a new one only if it materially helps.

Use Mermaid, or whatever diagram syntax the project already uses (check existing docs first). Do not generate or export binary images unless the user or the project's documentation rules ask for them.

## Final check

Compare the rendered or source diagram against the code once more. A diagram that disagrees with the implementation is worse than no diagram.
