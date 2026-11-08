# EMS 后端镜像（单阶段：CI 中先 mvn verify 门禁 + package 产出 jar，再构建本镜像）
# 对应 CI/CD 链：ci.yml（build-test 门禁 → docker-image 镜像构建推送 GHCR → deploy 触发 vm deploy.sh）
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/energy-admin.jar /app/app.jar
EXPOSE 8082
ENV JAVA_OPTS="-Xms256m -Xmx768m"
ENV SPRING_PROFILES_ACTIVE=prod
ENTRYPOINT ["sh","-c","java $JAVA_OPTS -jar /app/app.jar"]
