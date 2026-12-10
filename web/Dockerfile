# syntax=docker/dockerfile:1
FROM --platform=linux/amd64 node:24.22.3-alpine AS build
WORKDIR /workspace/web
COPY web/package.json web/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY web/src src
COPY data/catalog.json /workspace/data/catalog.json
COPY web/index.html web/vite.config.js ./
RUN npm test && npm run build

FROM --platform=linux/amd64 nginx:1.28.0-alpine@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284 AS runtime
COPY --from=build /workspace/web/dist /usr/share/nginx/html
COPY web/nginx.conf /etc/nginx/conf.d/default.conf
COPY web/proxy_params /etc/nginx/proxy_params
EXPOSE 80
