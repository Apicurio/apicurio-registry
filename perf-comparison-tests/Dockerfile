FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:2ae7ec188336501d8be84045495c742708fe931a0d8e919f821f27af3a537ca5
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
