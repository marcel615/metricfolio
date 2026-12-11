# Spring Boot + React 과제(3D 인테리어, 우주 탐사 v2.0) 검증 도구 이미지:
# Java 21 + Maven + Node 22 + PostgreSQL 17 + Playwright Chromium(실제 브라우저 관찰 검증)
FROM node:22-bookworm-slim AS node
FROM maven:3.9-eclipse-temurin-21 AS mvn
FROM postgres:17
COPY --from=mvn /opt/java/openjdk /opt/java/openjdk
COPY --from=mvn /usr/share/maven /usr/share/maven
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules /usr/local/lib/node_modules
ENV JAVA_HOME=/opt/java/openjdk MAVEN_HOME=/usr/share/maven PATH=/opt/java/openjdk/bin:/usr/share/maven/bin:/usr/local/bin:/usr/lib/postgresql/17/bin:$PATH
# 검증기는 로그인 셸(bash -l)로 명령을 실행하며 로그인 셸은 PATH를 기본값으로 되돌리므로, 실행 파일은 기본 PATH에 있는 /usr/local/bin에도 연결한다.
RUN for b in java javac jar; do ln -s /opt/java/openjdk/bin/$b /usr/local/bin/$b; done  && ln -s /usr/share/maven/bin/mvn /usr/local/bin/mvn  && ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s /usr/local/lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \
 && apt-get update && apt-get install -y --no-install-recommends ca-certificates git bash && rm -rf /var/lib/apt/lists/* \
 && node --version && npm --version && java -version && mvn -v && postgres --version
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers
RUN mkdir -p /opt/pw && cd /opt/pw && npm init -y >/dev/null \
 && npm install --no-audit --no-fund playwright@1.66.0 pngjs@7.0.0 \
 && npx playwright install --with-deps chromium \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /work
