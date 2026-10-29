FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/energy-admin.jar /app/app.jar
EXPOSE 8080
ENV JAVA_OPTS="-Xms512m -Xmx1g"
ENTRYPOINT ["sh","-c","java $JAVA_OPTS -jar /app/app.jar"]
