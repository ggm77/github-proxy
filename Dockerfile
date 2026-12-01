FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew dependencies --no-daemon -q > /dev/null || true
COPY src src
# 토큰이 든 로컬 application.yaml은 .dockerignore로 제외하고, 예시 설정으로 빌드한다 (토큰은 런타임에 GITHUB_TOKEN으로 전달)
RUN cp src/main/resources/application.yaml.example src/main/resources/application.yaml
RUN ./gradlew bootJar --no-daemon -x test

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /app/build/libs/*-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
