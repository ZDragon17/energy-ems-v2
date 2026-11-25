# CI 在前端验证通过后，把同一个 dist 产物打进镜像并推送 GHCR。
# nginx 配置不内嵌：不同部署形态的 upstream 端口不同
# （compose 直连容器 8082 / k8s 走 Service 8080），由编排侧挂载对应配置。
FROM nginx:1.27-alpine
COPY dist /usr/share/nginx/html
EXPOSE 80
