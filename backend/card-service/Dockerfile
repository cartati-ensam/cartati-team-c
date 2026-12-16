# Runtime image only. CI builds the jar first (./mvnw package, from backend/), then builds this
# image with this folder as context: no Maven and no secret inside Docker (ADR-0004).
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY target/app.jar app.jar
EXPOSE 8090
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
  CMD wget -qO- http://localhost:8090/actuator/health/liveness || exit 1
# Heap = 75% of the container's memory limit (mem_limit in cartati-platform/deploy/docker-compose.yml)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
