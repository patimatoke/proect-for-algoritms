# Build a self-contained Java 21 service artifact.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./pom.xml
COPY src ./src
RUN mvn -B -DskipTests package

# Keep runtime small; the SQLite JDBC driver is included in the shaded application jar.
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=build /build/target/artsfera-marketplace-2.0.0.jar /app/artsfera.jar
COPY --from=build /build/src/main/resources/static /app/static
ENV PORT=8080 \
    ARTSFERA_DATA_DIR=/data \
    ARTSFERA_STATIC_DIR=/app/static \
    ARTSFERA_ENV=production
EXPOSE 8080
VOLUME ["/data"]
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "/app/artsfera.jar"]
