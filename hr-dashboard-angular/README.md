# Recruiter dashboard (Angular)

Where recruiters post jobs, review ranked candidates and move them through the pipeline, read
the AI analysis, search resumes, ask the assistant and approve or decline its suggestions. It
talks only to the core service (`src/app/api.ts`).

## Run it on its own (for development)

```sh
npm ci
docker compose stop hr-dashboard   # from the project folder: it uses the same port
npx ng serve                       # http://localhost:4200, reloads on every change
```

## Check

```sh
npm run lint
npx ng test --watch=false   # includes accessibility checks (axe-core), a11y.spec.ts
npx ng build
```

Accessibility: see [docs/accessibility.md](../docs/accessibility.md).

## Where things are

| File | What |
|---|---|
| `app.ts`, `app.html` | Jobs, ranked candidates, stage buttons, paging |
| `login.ts` | Recruiter login |
| `ai-analysis.ts` | The per-candidate AI analysis panel |
| `resume-search.ts` | Search by meaning and words |
| `assistant.ts` | Ask the assistant |
| `suggestions.ts` | AI suggestions awaiting approval |
| `api.ts` | API address, the interceptor that adds the cookie and CSRF header, error messages |
