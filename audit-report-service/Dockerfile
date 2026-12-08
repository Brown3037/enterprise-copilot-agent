FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -Dmaven.test.skip=true package && mv target/audit-report-service-*.jar /

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S copilot && adduser -S -G copilot copilot
COPY --from=build /audit-report-service-*.jar /app/app.jar
USER copilot
EXPOSE 8081
HEALTHCHECK --interval=15s --timeout=5s --start-period=40s --retries=5 \
    CMD wget -q -O /dev/null http://127.0.0.1:8081/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
