# Metricfolio 실행 계약: 수정하지 마세요. 결과 실행에는 벤치마크 원본 Dockerfile을 사용합니다.
# 한 컨테이너에서 PostgreSQL 17(localhost:5432, DB·사용자·비밀번호 interior)과 앱(8080)을 함께 실행합니다.
FROM node:22-bookworm-slim AS web
WORKDIR /app
COPY frontend/ frontend/
COPY assets/ assets/
RUN cd frontend && if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi && npm run build

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src src
COPY --from=web /app/src/main/resources/static src/main/resources/static
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre AS jre

FROM postgres:17
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk PATH=/opt/java/openjdk/bin:$PATH \
    POSTGRES_DB=interior POSTGRES_USER=interior POSTGRES_PASSWORD=interior
WORKDIR /app
COPY --from=build /app/target/app.jar app.jar
COPY assets/ assets/
RUN printf '#!/bin/bash\nset -e\ndocker-entrypoint.sh postgres -c listen_addresses=127.0.0.1 &\nuntil pg_isready -h 127.0.0.1 -U interior -d interior -q; do sleep 1; done\nexec java -jar /app/app.jar --server.port=8080\n' > /usr/local/bin/app-entrypoint.sh \
 && chmod +x /usr/local/bin/app-entrypoint.sh
EXPOSE 8080
ENTRYPOINT ["app-entrypoint.sh"]
