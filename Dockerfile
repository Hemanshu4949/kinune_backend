FROM eclipse-temurin:17-jdk-alpine

WORKDIR /app

# Copy Gradle wrapper and configuration files
COPY gradlew .
COPY gradle/ gradle/
COPY build.gradle.kts settings.gradle ./

# Ensure execution permissions on the Gradle wrapper
RUN chmod +x gradlew

# Copy application source code
COPY src/ src/

# Build the application executable during Render's build phase
RUN ./gradlew build -x test

# Document the default network port
EXPOSE 8080

# Execute with constrained JVM memory limits to prevent OOM on Render free tier (512MB RAM)
CMD ["sh", "-c", "java -Xmx300m -XX:+UseContainerSupport -jar build/libs/*.jar"]
