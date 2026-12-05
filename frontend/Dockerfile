FROM node:24.15.0-alpine AS build
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci
COPY index.html tsconfig.json vite.config.ts ./
COPY src ./src
COPY public ./public
RUN npm run build

FROM nginx:1.28-alpine
ENV AI2B_API_UPSTREAM=http://backend:8080
ENV NGINX_ENVSUBST_FILTER=^AI2B_API_UPSTREAM$
COPY default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /build/dist/ /usr/share/nginx/html/
EXPOSE 80
