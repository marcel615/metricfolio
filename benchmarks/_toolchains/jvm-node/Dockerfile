# Spring Boot + React 과제(교통 시뮬레이터, 우주 탐사) 검증 도구 이미지
FROM node:22-bookworm-slim AS node
FROM maven:3.9-eclipse-temurin-21
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s /usr/local/lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \
 && node --version && npm --version && java -version
WORKDIR /work
