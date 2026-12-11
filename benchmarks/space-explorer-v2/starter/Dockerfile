# Metricfolio 실행 계약: 수정하지 마세요. 결과 실행에는 벤치마크 원본 Dockerfile을 사용합니다.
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

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/app.jar app.jar
COPY assets/ assets/
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar", "--server.port=8080"]
