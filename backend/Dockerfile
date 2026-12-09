# Stage 1: Build Spring Boot executable JAR
FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /workspace

# Leverage Docker layer cache for Maven dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -B

COPY src ./src
RUN mvn package -DskipTests -B \
    && find target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' -exec cp {} /workspace/app.jar \;

# Stage 2: Minimal JRE + FFmpeg runtime
FROM eclipse-temurin:21-jre-jammy

ENV TZ=Asia/Shanghai \
    DEBIAN_FRONTEND=noninteractive \
    JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -Duser.timezone=Asia/Shanghai"

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg tzdata curl \
    && ln -snf /usr/share/zoneinfo/${TZ} /etc/localtime \
    && echo "${TZ}" > /etc/timezone \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -r appuser \
    && useradd -r -g appuser -m appuser

WORKDIR /app
COPY --from=builder --chown=appuser:appuser /workspace/app.jar /app/app.jar

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=45s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
