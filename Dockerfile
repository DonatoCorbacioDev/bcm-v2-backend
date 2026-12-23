# Multi-stage build for Spring Boot application
# Stage 1: Build with Maven
# Java 25 LTS, as in the runtime image: a non-LTS release (26) stops getting fixes
# after six months. CI fails on a non-LTS tag (ci.yml, "Only LTS Java").
FROM maven:3.10.2-eclipse-temurin-27-alpine AS builder

WORKDIR /app

# Copy pom.xml and download dependencies (caching layer)
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source code
COPY src ./src

# Build the application (skip tests for faster build)
RUN mvn clean package -DskipTests -B

# Stage 2: Runtime with JRE
FROM eclipse-temurin:25-jre-alpine

WORKDIR /app

# Alpine's fixes first: the base image is rebuilt only now and then, and the
# image scan found fixed OpenSSL and BusyBox vulnerabilities in it (2026-12-02).
# Tesseract OCR engine, used as a fallback for scanned PDFs with no text layer
RUN apk upgrade --no-cache && apk add --no-cache tesseract-ocr tesseract-ocr-data-ita

# Create non-root user for security, with fixed ids: the uploads volume keeps
# its files' owner from one image to the next, so the user must keep its ids
# too. Picked by the system, they moved when BusyBox 1.37.0-r32 added the
# klogd user (100:101) and the backend lost access to every stored file
# (2026-12-03). If a package ever takes these ids, the build fails here
# instead of the uploads failing in production.
RUN addgroup -S -g 102 spring && adduser -S -u 101 -G spring spring

# /app/uploads is normally a named volume (contract documents, invoices -
# see UPLOAD_DIR). Docker seeds a fresh volume's ownership from whatever
# exists at this path in the image at mount time, so it must already be
# owned by the runtime user - otherwise the volume comes up root-owned and
# every file upload fails with AccessDeniedException.
RUN mkdir -p /app/uploads && chown -R spring:spring /app/uploads

USER spring:spring

# Copy the built JAR from builder stage
COPY --from=builder /app/target/*.jar app.jar

# Expose application port
EXPOSE 8090

# Health check
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
  CMD wget --no-verbose --tries=1 --spider http://localhost:8090/api/v1/actuator/health || exit 1

# Run the application
ENTRYPOINT ["java", "-Djava.security.egd=file:/dev/./urandom", "-jar", "app.jar"]