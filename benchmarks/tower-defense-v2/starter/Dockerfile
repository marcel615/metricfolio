# Metricfolio 실행 계약: 수정하지 마세요. 결과 실행에는 벤치마크 원본 Dockerfile을 사용합니다.
FROM node:22-bookworm-slim AS build
WORKDIR /app
COPY . .
RUN if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi && npm run build

FROM nginx:1.29-alpine
RUN printf 'server {\n listen 8080;\n root /usr/share/nginx/html;\n location / { try_files $uri $uri/ /index.html; }\n}\n' > /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
