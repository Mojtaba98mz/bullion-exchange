# Jars are built on the host (make build); this image only runs one of them.
FROM eclipse-temurin:21-jre
ARG JAR
COPY ${JAR} /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
