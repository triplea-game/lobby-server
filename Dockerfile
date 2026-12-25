FROM eclipse-temurin:21

EXPOSE 8080

RUN useradd --system lobby

WORKDIR /app
# The build leaves many files readable by their owner only. They stay owned by root, so
# the server can read its own code but not change it.
COPY --chmod=755 build/quarkus-app/lib/ lib/
COPY --chmod=755 build/quarkus-app/app/ app/
COPY --chmod=755 build/quarkus-app/quarkus/ quarkus/
COPY --chmod=755 build/quarkus-app/quarkus-run.jar quarkus-run.jar

USER lobby

CMD ["java", "-jar", "quarkus-run.jar"]
