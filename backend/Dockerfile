# EMS 后端镜像（单阶段：CI 中先 mvn verify 门禁 + package 产出 jar，再构建本镜像）
# 对应 CI/CD 链：ci.yml（build-test 门禁 → docker-image 镜像构建推送 GHCR → deploy 触发 vm deploy.sh）
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/energy-admin.jar /app/app.jar
RUN mkdir -p /app/logs
EXPOSE 8082
ENV JAVA_OPTS="-Xms256m -Xmx768m"
# JVM fatal error 写入持久目录；Java OOM 退出交给容器管理。heap dump 按需启用，避免默认落敏感内存。
ENV JAVA_TOOL_OPTIONS="-XX:ErrorFile=/app/logs/hs_err_pid%p.log -XX:+ExitOnOutOfMemoryError"
ENV LOG_PATH=/app/logs
ENV SPRING_PROFILES_ACTIVE=prod
# exec 让 JVM 成为 PID 1，收到 SIGTERM 后执行 Spring 关闭回调。
ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar /app/app.jar"]
