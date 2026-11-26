# Newcomer-Oriented Documentation

Use this when the readers are new to the system and often to its domain, and are expected to read from overview to detail. It adds to, and does not replace, the rules in `SKILL.md`. Project rules (for example a style guide under the docs folder) take precedence.

## Principles

1. **Layered path.** Each page sits at one level: the whole system, one component, or one mechanism. A page lists what the reader should know first and where to read next. No page uses a concept that earlier pages have not taught.
2. **Teach on first use.** The first time a concept appears in reading order, add a short box: what it is in plain words, an everyday analogy, why it is needed, where this system uses it. Later pages link to it instead of repeating it.
3. **One running example.** Reuse the same characters and scenario across pages so the reader always knows where they are. Mark illustrative numbers as examples.
4. **Analyze, do not only list.** For each non-trivial decision, cover the angles that fit the content: the problem and the naive approach, the alternatives and why they were not chosen, why the chosen option fits, the trade-offs, where it is applied, what to take away and when to revisit it. Not every angle applies to every decision. The problem, the reasoning and the trade-offs are always present.
5. **Keywords for lookup.** End each page with the pattern names and terms a reader can search for, one line each, and say where else the system reuses them.
6. **Filter harmless inventories.** Ask whether removing an item costs the reader any understanding. Lists of migration files, obvious columns and file tables that explain nothing about the flow are removed or collapsed.
7. **Diagram first, then walk through it.** When a section is long or has several steps, parties or options, draw first, then explain how to read the diagram and what it leaves out.

## Rationale integrity

Newcomer docs invite "why" sections, which makes invented reasons more tempting. Follow `reasoning-patterns.md`: attribute documented reasons, mark inferred ones as inferred, and report the inferred ones for the owner to confirm.
