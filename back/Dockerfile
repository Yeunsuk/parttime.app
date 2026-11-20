FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY gradlew ./
COPY gradle ./gradle
COPY build.gradle.kts settings.gradle.kts ./
RUN ./gradlew --no-daemon dependencies || true
COPY src ./src
COPY web-flutter ./src/main/resources/static
RUN chmod +x ./gradlew
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/build/libs/*.jar app.jar
EXPOSE 8080
# JVM 옵션은 컨테이너 실행 시 JAVA_OPTS 환경변수로 넘긴다(비어 있으면 JVM 기본값 그대로).
# exec로 java가 PID 1이 되어야 docker stop의 SIGTERM이 앱에 바로 전달된다.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
