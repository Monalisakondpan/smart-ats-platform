# ---------------------------------------------------------------------------
# Candidate portal (React). Two stages:
#   1. "build" : Node compiles the React code into plain HTML/JS/CSS files
#   2. runtime : nginx serves those files. No Node, no source code, no node_modules.
# Build:  docker build -t smart-ats/candidate-portal candidate-portal-react
# ---------------------------------------------------------------------------

# ---- 1. build -------------------------------------------------------------
FROM node:24-alpine AS build
WORKDIR /src

# Libraries first (cached until package-lock.json changes).
# npm ci = install EXACTLY what package-lock.json says: same versions on every machine.
COPY package.json package-lock.json ./
RUN npm ci

COPY . .
# Where the browser finds the Java API. Baked in at build time (Vite replaces it in the code).
ARG VITE_API_URL=http://localhost:8080/api
ENV VITE_API_URL=$VITE_API_URL
RUN npm run build
# The Java API's origin, the one address the page may call besides itself (Content-Security-Policy).
ARG API_ORIGIN=http://localhost:8080
RUN sed -i "s|__API_ORIGIN__|${API_ORIGIN}|" security-headers.conf

# ---- 2. runtime -----------------------------------------------------------
# The "unprivileged" nginx image runs as a normal user (not root) on port 8080.
FROM nginxinc/nginx-unprivileged:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/security-headers.conf /etc/nginx/security-headers.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 8080
