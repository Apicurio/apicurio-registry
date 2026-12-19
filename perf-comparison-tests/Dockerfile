FROM registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:b92d19aa861724b5ca0ce79b7d33ae1f5e3dd85224e4af03f898bfc12fd514a4
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
