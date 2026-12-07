FROM eclipse-temurin:17-jdk-alpine
WORKDIR /app
COPY Main.java index.html ./
CMD ["java", "Main.java"]
