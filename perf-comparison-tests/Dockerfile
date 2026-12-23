FROM registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:bc3591d2be145fa3586506efe66fcac77328601255a596ab6f92454401461c02
USER root
COPY target/apicurio-registry-perf-comparison-tests-*-jar-with-dependencies.jar /opt/benchmark/benchmark.jar
RUN mkdir -p /results && chmod -R g+rwX /results /opt/benchmark
USER 185
ENTRYPOINT ["java", "-jar", "/opt/benchmark/benchmark.jar"]
