FROM registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:eb823ca58ec970c5c964c75c188f245c969ffe393e5c10d8b0b632891128d594
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
