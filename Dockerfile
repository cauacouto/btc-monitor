# syntax=docker/dockerfile:1
# Imagem da aplicação. Multi-arquitetura: o mesmo Dockerfile builda em x86 (dev) e ARM (Oracle A1).

# ---------- build ----------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /build

# dependências primeiro: mudar só o código não baixa o Maven inteiro de novo
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -q dependency:go-offline

COPY config config
COPY src src
# testes e lint já rodaram no CI
RUN ./mvnw -B -ntp -DskipTests -Dcheckstyle.skip -Djacoco.skip package \
    && cp target/bc-monitor-*.jar app.jar

# ---------- runtime ----------
FROM eclipse-temurin:21-jre

# a imagem do resumo diário é desenhada com Java2D: sem fonte instalada não há texto na imagem
RUN apt-get update \
    && apt-get install -y --no-install-recommends fontconfig fonts-dejavu-core \
    && rm -rf /var/lib/apt/lists/*

RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /build/app.jar app.jar
USER app

# heap proporcional ao limite de memória do contêiner (mem_limit do compose)
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Djava.awt.headless=true"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
