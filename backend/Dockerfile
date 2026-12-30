# CI 在验证通过后，将同一个 energy-admin.jar 打入镜像并推送 GHCR。
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY target/energy-admin.jar /app/app.jar
RUN mkdir -p /app/logs
EXPOSE 8082
ENV JAVA_OPTS="-Xms256m -Xmx768m"
# JVM fatal error 写入持久目录；Java OOM 退出交给容器管理。heap dump 按需启用，避免默认落敏感内存。
ENV JAVA_TOOL_OPTIONS="-XX:ErrorFile=/app/logs/hs_err_pid%p.log -XX:+ExitOnOutOfMemoryError"
ENV LOG_PATH=/app/logs
ENV SPRING_PROFILES_ACTIVE=prod
# 复审 LC-01：JVM 时区默认 Asia/Shanghai（与业务层日/月口径一致）；编排侧可用 TZ 覆盖。
# 注意：DB 会话时区须同步（compose 给 postgres 配了 PGTZ），否则账单窗口平移 8 小时
ENV TZ=Asia/Shanghai
# exec 让 JVM 成为 PID 1，收到 SIGTERM 后执行 Spring 关闭回调。
ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar /app/app.jar"]
