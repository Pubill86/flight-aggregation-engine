# syntax=docker/dockerfile:1
# Tests and type-checks the dashboard, builds it, and serves it with nginx, which also proxies /api to the engine
# so the browser stays on one origin (no CORS).

FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY . .
RUN npm test && npm run build

FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
