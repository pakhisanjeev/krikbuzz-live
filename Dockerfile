# Stage 1: Build React + Vite + Tailwind frontend into frontend/dist
FROM node:22-alpine AS frontend-build
WORKDIR /app/frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# Stage 2: Build Spring Boot 3 JAR (embedding built frontend in static resources)
FROM maven:3.9-eclipse-temurin-21 AS backend-build
WORKDIR /app/backend
COPY backend/maven-settings.xml /root/.m2/settings.xml
COPY backend/pom.xml ./pom.xml
RUN mvn -B -q dependency:go-offline
COPY backend/src ./src
COPY --from=frontend-build /app/frontend/dist ./src/main/resources/static
RUN mvn -B -DskipTests clean package

# Stage 3: Minimal production JRE 21 runtime
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app
ENV PORT=3000
COPY --from=backend-build /app/backend/target/krikbuzz-live-backend.jar ./app.jar
EXPOSE 3000
ENTRYPOINT ["sh", "-c", "exec java -Dserver.port=${PORT:-3000} -jar /app/app.jar"]
