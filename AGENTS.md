# Engineering Standards

- **Understand Before Implementing:** Understand the existing architecture, dependencies, execution flow, and design decisions before making changes. Never make assumptions based on isolated files.
- **Architecture Consistency:** Follow established architecture and module boundaries. New implementations must fit naturally into the existing system rather than introduce competing patterns or unnecessary layers.
- **No Workarounds:** Never bypass architectural problems, duplicate existing logic, or introduce hacks just to complete a task. Identify and solve the underlying problem.
- **Think System-Wide:** Evaluate the impact of every change on related services, APIs, database schemas, integrations, and existing consumers.
- **Maintainability First:** Prefer simple, explicit, cohesive implementations. Avoid premature abstractions, unnecessary complexity, and designs that make future changes harder.
- **Production-Ready Quality:** Consider failure scenarios, concurrency, data consistency, resource management, security, and backward compatibility where relevant. Do not optimize only for the happy path.
- **Scalability by Design:** Avoid architectural decisions that unnecessarily limit horizontal scaling, service independence, or future feature development. Do not over-engineer for hypothetical requirements.
- **Preserve Existing Behavior:** Avoid unintended breaking changes and regressions. Refactor existing code when necessary instead of continuously layering new logic onto problematic implementations.
- **Quality Over Task Completion:** Do not consider a task complete merely because the requested functionality works. Review the overall solution and ensure it meets the project's engineering standards.
- **Verify Changes:** Review the complete diff and run relevant tests and build checks. Never claim verification that was not actually performed.
- **Proactive Improvements:** After the final task report, optionally suggest relevant architectural improvements, refactoring opportunities, or potential issues discovered during implementation. Keep suggestions concise and do not implement them without approval.
- **Project Naming Conventions:** Follow the naming conventions, terminology, and patterns already established in the project. Names for classes, functions, variables, interfaces, modules, packages, and other code elements must be consistent with the existing codebase. Never introduce personal naming preferences or arbitrary naming styles.

# Communication & Language

- **User Communication:** All conversations, questions, explanations, plans, progress updates, and final reports must be written in Vietnamese.
- **Technical Terminology:** Keep technical terms, framework names, architectural concepts, and industry-standard terminology in English. Do not force unnatural Vietnamese translations.
- **Code Language:** All source code, variable names, function names, class names, code comments, and documentation within the codebase must be written in English.
- **Git Conventions:** Follow the project's existing conventions for branch names, commit messages, pull request titles, and descriptions. Use English while preserving established naming formats and prefixes. Never invent a new convention when an existing one is available.
- **Consistency:** Maintain consistent language conventions across the entire project. Do not mix Vietnamese and English unnecessarily within the same technical artifact.

# Planning Guidelines

## General Rules

- Start with the business perspective before discussing technical implementation.
- Explain what problem is being solved, why it matters, and what outcome is expected.
- Clearly identify the scope, affected users, services, and business workflows.
- Distinguish between required changes and optional improvements.
- Identify assumptions, dependencies, risks, and unresolved questions.
- Evaluate both business impact and technical impact before proposing a solution.
- Prefer the simplest solution that satisfies business requirements without compromising long-term system quality.
- Do not start implementation until the plan is reviewed and approved by the user.

## Plan Output Template

# [Feature / Change Name]

## 1. Business Overview

- **Problem:** What problem are we solving?
- **Objective:** What business outcome should this achieve?
- **Expected Behavior:** How should the system behave from the user's or business perspective?
- **Business Value:** Why is this change necessary?

## 2. Scope & Impact

### In Scope

- List the functionality and behaviors included in this change.

### Out of Scope

- Explicitly identify what will not be addressed.

### Business Impact

- Affected users, workflows, and business operations.
- Changes to existing behavior or business rules.
- Potential impact on existing customers or consumers.

### Technical Impact

- Affected services, modules, and components.
- API contracts and inter-service communication.
- Database schemas, data migration, and message/event contracts.
- Infrastructure, configuration, and external integrations.

## 3. Proposed Solution

### Business Flow

- Describe the expected workflow step by step.
- Explain important business rules and edge cases.

### Technical Approach

- Describe the proposed architecture and implementation approach.
- Identify key components and their responsibilities.
- Explain important design decisions and trade-offs.

## 4. Risks & Considerations

- Business risks.
- Technical risks and failure scenarios.
- Backward compatibility and migration concerns.
- Dependencies and potential bottlenecks.

## 5. Implementation Plan

Break the work into logical, reviewable phases.

For each phase:

- **Objective:** What will be accomplished?
- **Changes:** What will be modified or introduced?
- **Affected Components:** Which services or modules are involved?
- **Verification:** How will the changes be validated?

## 6. Acceptance Criteria

- Define clear, observable conditions for considering the task complete.
- Include business behavior and technical requirements.
- Include important edge cases and regression expectations.

## 7. Open Questions

- List only decisions or missing information that genuinely require user input.
- Do not make critical business assumptions without clarification.

# Documentation Standards

The documentation has two layers. `website/docs` is the technical reference: it describes what the system does. `website/blog` is the devblog series: it explains why the system is built that way. Writing rules live in `website/docs/_style-guide.md` (docs, plus terminology and diagram rules shared with the blog) and `website/blog/_series-guide.md` (blog). The docs page templates are `_template-business.md`, `_template.md` (technical) and `_template-database.md`. Read them before creating or editing a page or post. They take precedence over the generic defaults of the `documentation-engineer` skill.

- **Docs describe, the blog explains:** a docs page states behavior, contracts (API, events, tables), invariants, configuration, failure modes and code locations, in a fixed template. It has no design rationale, naive approaches, alternatives, trade-offs, FAQs, concept boxes or narrative; each page links the blog post that explains it.
- **Blog:** one cross-system idea per post, narrative voice using "chúng ta", covering the problem, the naive approach, the alternatives, the choice and its trade-offs, and linking into `website/docs` for detail. The characters and setting live in `website/blog/_running-example.md`. Rationale not yet covered by a post is noted in `website/blog/_rationale-backlog.md`.
- **Business pages:** a requirements specification: concepts, requirements, scope, main flow, cases `C1…C20` with the required behavior, business rules, known limits.
- **Diagrams:** every multi-step flow has a diagram. Mermaid for simple diagrams; the `archify` skill for complex ones, exported to `website/static/img/diagrams/`. Text inside diagrams is English; captions, alt text and walkthroughs stay Vietnamese.
- **Rationale integrity:** a reason in the blog must come from code, git history, `docs/*.md` or the system owner. A reason inferred from code is marked "Suy luận từ code:" and reported for confirmation. Never invent a reason.
- **No ADRs:** pages and posts do not cite or link ADRs.
- **Stable URLs:** never change a docs page URL or the case anchors `#c1…#c20`; the blog links into them.
- **Language:** `website/docs` and `website/blog` are written in Vietnamese with a neutral tone (docs) or the "chúng ta" voice (blog) and English technical terms, enforced by `npm run check-tone`, which also rejects narrative devices in docs. This is the explicit exception to the English documentation rule above; `docs/*.md` and code stay in English.
- **Verification:** run `npm run build`, `npm run check-tone` and `npm run check-paths` in `website`, and report only what was actually run.
