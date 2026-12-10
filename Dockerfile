# syntax=docker/dockerfile:1.7

# Stage 1: Build Vue 3.5 enterprise console
FROM node:22-alpine AS web-builder
WORKDIR /web
COPY web/package.json ./
RUN --mount=type=cache,target=/root/.npm npm install --no-audit --no-fund
COPY web/ ./
RUN npm run build

# Stage 2: Build self-contained Java 25 Spring Boot 4.2 executable JAR
FROM eclipse-temurin:25-jdk AS backend-builder
WORKDIR /build
COPY mvnw ./
COPY .mvn ./.mvn
COPY pom.xml ./
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw
COPY src ./src
COPY --from=web-builder /web/dist ./src/main/resources/static
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -DskipTests package

# Stage 3: Minimal JDK 25 runtime image
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN mkdir -p /app/data/profiles /app/models/shield-onnx-bi
COPY --from=backend-builder /build/target/hermes-agent-pro-*.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseCompactObjectHeaders", "-jar", "/app/app.jar"]
