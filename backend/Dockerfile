FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app

COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle ./gradle
# Chuẩn hóa LF và cấp quyền thực thi cho gradlew khi repo được checkout trên Windows
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew

COPY src ./src
RUN ./gradlew bootJar -x test --no-daemon

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

COPY --from=builder /app/build/libs/backend-0.0.1-SNAPSHOT.jar /app/app.jar
COPY certs/isrgrootx1.pem /app/certs/isrgrootx1.pem

ENV PORT=8080
ENV JAVA_OPTS="-Xms64m -Xmx288m -XX:MaxMetaspaceSize=96m -XX:+UseSerialGC"
EXPOSE 8080

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Dserver.address=0.0.0.0 -Dserver.port=${PORT:-8080} -jar /app/app.jar"]
