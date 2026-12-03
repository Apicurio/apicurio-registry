FROM registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:3bdbf63ce4c194b4adba99b0721e8d6d8398b5c99fc34f201bc2b6baadd20900
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
