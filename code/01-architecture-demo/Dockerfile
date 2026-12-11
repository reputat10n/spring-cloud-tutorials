# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:21-jre

ARG JAR_FILE
LABEL org.opencontainers.image.title="spring-cloud-demo"
LABEL org.opencontainers.image.description="Spring Cloud tutorial service"

RUN groupadd --gid 10001 app \
    && useradd --uid 10001 --gid app --shell /usr/sbin/nologin app

WORKDIR /app
COPY ${JAR_FILE} /app/app.jar
RUN chown -R app:app /app

USER 10001
EXPOSE 8080

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/urandom"

ENTRYPOINT ["java", "-jar", "/app/app.jar"]