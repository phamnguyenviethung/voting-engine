# Votee study docs

Docusaurus site with the Vietnamese study guide (`docs/`) and the English reference docs from
`../docs` (served under `/reference`).

```bash
npm ci
npm start              # http://localhost:3000
npm run check-paths    # every repo path / test name referenced by the docs exists
npm run build          # fails on broken links
```

New module pages copy `docs/_template.md` and keep its section order.
