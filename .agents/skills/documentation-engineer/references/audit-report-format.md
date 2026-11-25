# Audit Report Format

In Audit mode, report findings. Do not edit the docs unless the user asks. Every finding must cite evidence: the doc location and the code, config, or test that contradicts or fails to support it.

## Severity

| Severity | Definition | Examples |
|---|---|---|
| **Critical** | The doc states something false that would lead an engineer to a wrong change or wrong operational action | Wrong flow order, wrong ownership of data, a runbook command that does not exist or is destructive, a described guarantee the code does not provide |
| **Major** | Important behavior is missing, outdated, or contradicted elsewhere | Missing failure path or retry behavior, a renamed component still described by its old name, two docs that disagree |
| **Minor** | Accuracy is intact but clarity, completeness, or consistency suffers | Ambiguous terminology, a broken link, a diagram that omits a minor component, repetition |
| **Info** | Observations and suggestions that are not defects | Possible restructuring, a missing optional section |

Mark each finding's evidence class: **Verified** (checked against code), **Inferred** (likely but not confirmed), or **Unknown** (cannot be determined from the repo).

## Report structure

1. **Scope**: documents and code areas reviewed, and what was not reviewed.
2. **Summary**: counts by severity and the one or two issues that matter most.
3. **Findings**, ordered by severity. For each:
   - ID and title
   - Location in the doc
   - What the doc says
   - What the code shows (file and symbol)
   - Impact
   - Recommended fix
4. **Cross-document contradictions** (if any).
5. **Unverified items**: claims you could not check and why.
6. **Recommended next steps**, in priority order.

Keep each finding short. Do not pad the report with a list of things that are correct.
