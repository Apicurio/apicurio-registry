FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:d27eba629bc61ce4cd0f27ba0e922a55f1baa829afbafab6bcaf7933bfcace06
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
