# Stage 1: Build executable JAR
FROM eclipse-temurin:17-jdk-alpine AS builder

WORKDIR /app

COPY gradlew .
COPY gradle/ gradle/
COPY build.gradle.kts settings.gradle ./

RUN chmod +x gradlew

COPY src/ src/

RUN ./gradlew bootJar -x test --no-daemon

# Stage 2: Minimal JRE runtime image (no JDK, no Gradle cache, no source code)
FROM eclipse-temurin:17-jre-alpine

WORKDIR /app

COPY --from=builder /app/build/libs/app.jar app.jar

EXPOSE 8080

CMD ["sh", "-c", "java -Xmx300m -XX:+UseContainerSupport -jar app.jar"]
