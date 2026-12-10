# Candidate portal (React)

Where candidates sign up, browse open jobs, apply with a PDF resume and follow their
applications. It talks only to the core service (`VITE_API_URL`, default
`http://localhost:8080/api`), with the login cookie and the `X-Requested-With` header.

## Run it on its own (for development)

```sh
npm ci
docker compose stop candidate-portal   # from the project folder: it uses the same port
npm run dev                            # http://localhost:5173, reloads on every change
```

## Check

```sh
npm run lint
npm test        # component tests + accessibility checks (Vitest, jsdom, axe-core)
npm run build
```

Accessibility: see [docs/accessibility.md](../docs/accessibility.md).

In Docker the built site is served by nginx (see `Dockerfile` and `nginx.conf`).
