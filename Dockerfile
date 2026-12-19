# 政策合规智能体 MVP · 单体应用镜像（多阶段构建：JDK21编译 → JRE21运行）
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# 阿里云镜像源 + 固定 localRepository（与下面的 cache 挂载路径一致）
COPY docker/maven-settings.xml /root/.m2/settings.xml

COPY pom.xml .
COPY rule-module rule-module
COPY audit-module audit-module
COPY remediation-module remediation-module
COPY policy-module policy-module
COPY agent-module agent-module
COPY llm-module llm-module
COPY app app
# 依赖缓存：跨次构建复用 ~/.m2/repository，源码改动时只重新编译，不重新下载依赖
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
# 旧版 Word（.doc/.rtf）转换：容器内自带 LibreOffice + 中文字体。
# 只装 writer，且不装推荐包，避免把整套办公套件塞进镜像；宿主机无需安装。
RUN apt-get update \
    && apt-get install -y --no-install-recommends libreoffice-writer fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*
ENV INGEST_SOFFICE_PATH=/usr/bin/soffice
COPY --from=build /build/app/target/app-1.0.0-M1.jar app.jar
# 日志同时写 stdout（docker logs 可采集）与 /app/logs；需要持久化时挂载该目录
ENV LOG_PATH=/app/logs
# 政策原文件目录：需要挂载到宿主，容器重建后原页预览仍可用
RUN mkdir -p /app/logs /app/policy-files /app/review-files
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
