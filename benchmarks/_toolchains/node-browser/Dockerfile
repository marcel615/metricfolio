# Node 단독 과제(타워 디펜스 v2.0) 검증 도구 이미지: Node 22 + Playwright Chromium(실제 브라우저 관찰 검증)
FROM node:22-bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates git && rm -rf /var/lib/apt/lists/*
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers
RUN mkdir -p /opt/pw && cd /opt/pw && npm init -y >/dev/null \
 && npm install --no-audit --no-fund playwright@1.66.0 pngjs@7.0.0 \
 && npx playwright install --with-deps chromium \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /work
