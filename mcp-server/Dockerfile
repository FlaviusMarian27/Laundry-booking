# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace

COPY .mvn/ .mvn/
COPY --chmod=0755 mvnw ./
COPY pom.xml ./
COPY src/main/ src/main/

RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -ntp -DskipTests package && \
    cp target/mcp-server-*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app

RUN groupadd --system --gid 10001 mcp && \
    useradd --system --uid 10001 --gid mcp --no-create-home --shell /usr/sbin/nologin mcp && \
    command -v wget

COPY --from=build /workspace/app.jar /app/app.jar
USER 10001:10001

ENV MCP_SERVER_ADDRESS=0.0.0.0 \
    MCP_SERVER_PORT=8083
EXPOSE 8083

HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 \
    CMD wget -q -T 2 -O /dev/null "http://127.0.0.1:${MCP_SERVER_PORT}/actuator/health/liveness" || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
