# ---------------------------------------------------------------------------
# Recruiter dashboard (Angular). Two stages:
#   1. "build" : Node compiles the Angular code into plain HTML/JS/CSS files
#   2. runtime : nginx serves those files. No Node, no source code, no node_modules.
# Build:  docker build -t smart-ats/hr-dashboard hr-dashboard-angular
# ---------------------------------------------------------------------------

# ---- 1. build -------------------------------------------------------------
FROM node:24-alpine AS build
WORKDIR /src

# Libraries first (cached until package-lock.json changes). npm ci = exact versions from the lock file.
COPY package.json package-lock.json ./
RUN npm ci

COPY . .
RUN npm run build
# The Java API's origin, the one address the page may call besides itself (Content-Security-Policy).
ARG API_ORIGIN=http://localhost:8080
RUN sed -i "s|__API_ORIGIN__|${API_ORIGIN}|" security-headers.conf

# ---- 2. runtime -----------------------------------------------------------
# The "unprivileged" nginx image runs as a normal user (not root) on port 8080.
FROM nginxinc/nginx-unprivileged:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/security-headers.conf /etc/nginx/security-headers.conf
COPY --from=build /src/dist/hr-dashboard-angular/browser /usr/share/nginx/html
EXPOSE 8080
