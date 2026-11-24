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
