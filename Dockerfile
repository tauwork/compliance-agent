# 政策合规智能体 MVP · 单体应用镜像（多阶段构建：JDK21编译 → JRE21运行）
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY rule-module rule-module
COPY audit-module audit-module
COPY remediation-module remediation-module
COPY policy-module policy-module
COPY agent-module agent-module
COPY llm-module llm-module
COPY app app
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/app/target/app-1.0.0-M1.jar app.jar
# 日志同时写 stdout（docker logs 可采集）与 /app/logs；需要持久化时挂载该目录
ENV LOG_PATH=/app/logs
# 政策原文件目录：需要挂载到宿主，容器重建后原页预览仍可用
RUN mkdir -p /app/logs /app/policy-files
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
