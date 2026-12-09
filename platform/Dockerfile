# Metricfolio 플랫폼 이미지. 빌드 컨텍스트는 저장소 루트다(compose.yaml 참고).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY platform/pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY platform/src src
RUN mvn -B -ntp -DskipTests package

FROM docker:29-cli AS dockercli

FROM eclipse-temurin:21-jre
COPY --from=dockercli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=dockercli /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx
WORKDIR /app
COPY --from=build /build/target/metricfolio-lab.jar app.jar
COPY benchmarks /app/benchmarks
ENV METRICFOLIO_BENCHMARKS=/app/benchmarks \
    METRICFOLIO_HOME=/lab \
    METRICFOLIO_BIND_ADDRESS=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
