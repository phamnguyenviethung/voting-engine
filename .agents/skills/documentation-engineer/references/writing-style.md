# Writing Style

## Choosing the language

1. Follow the project's convention (AGENTS.md, style guide, existing docs).
2. If there is none, match the language of the neighboring docs.
3. If still unclear, ask once.

The language the user chats in does not decide the language of the document. Keep identifiers, code, file paths, and standard technical terms (framework names, patterns such as outbox, saga, idempotency) in English even in non-English docs. Do not force unnatural translations.

If both English and Vietnamese versions are required, keep the same meaning, conditions, constraints, and logical relationships. The sentence structure may differ. Do not simplify one version at the expense of accuracy.

## Sentence and paragraph rules

- Clear subject, concrete verb. Name the component that acts: "The scheduler publishes X", not "X is published".
- One idea per sentence, one main idea per paragraph.
- State causal relationships explicitly ("because", "so that", "which means").
- Use the information order: conclusion, context, explanation, evidence, detail, edge cases.
- Prose for reasoning, bullets for independent items, numbered lists for ordered steps, tables for comparisons, code blocks for code. Do not turn every explanation into bullets.

## Modal verbs

- `must`: mandatory requirement.
- `should`: recommended.
- `may`: permitted.
- `can`: capability.

## Tense

Present for current behavior and architecture. Past for historical decisions and completed events.

## English

- Prefer precise technical vocabulary and consistent terms. Pick one name for a concept and use it everywhere.
- Avoid unsupported absolutes (always, never, guarantees, fully) unless the code establishes them.
- Avoid promotional adjectives (powerful, robust, seamless, flexible, enterprise-grade).

## Vietnamese

- Use natural Vietnamese syntax. Do not translate English sentence structures word for word.
- Name the subject and the responsible component. Prefer clear verbs over noun-heavy phrasing and over passive constructions.
- Keep established English technical terms.
- Use filler transitions only when they carry meaning: "Điều này cho thấy...", "Qua đó...", "Nhằm mục đích...", "Đóng vai trò quan trọng...", "Có thể thấy rằng...".

## Avoiding generic AI patterns

Common problems: generic introductions, a closing paragraph that repeats the section, "Furthermore/Moreover" chains, restating the same fact, empty adjectives, artificially symmetrical sentences, bullets everywhere, repeated disclaimers, decorative metaphors.

This is not a banned-word list. A phrase is fine when it carries a real point. Fix the underlying cause: if a sentence adds no information, delete it.

## Final read-through

- Is the main point easy to find?
- Does each paragraph have one purpose?
- Is anything stated twice? Replace the second with a link.
- Would a new engineer know where to look next?
