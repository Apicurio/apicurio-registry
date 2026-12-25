FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:b7d1c040cd97532a15b1a26bf274fc8a0c57ff01effca0b3866bbb76f5433daf
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
