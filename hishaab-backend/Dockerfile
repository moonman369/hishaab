# SPEC-090: build with the JDK, run with the JRE as a non-root user. Tests run in CI, not here.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sh ./mvnw -B -q dependency:go-offline
COPY src/main src/main
RUN sh ./mvnw -B -q package -DskipTests && cp target/hishaab-backend-*.jar /app/app.jar

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home --shell /usr/sbin/nologin hishaab
WORKDIR /app
COPY --from=build /app/app.jar app.jar
USER 10001
ENV SPRING_PROFILES_ACTIVE=prod JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
