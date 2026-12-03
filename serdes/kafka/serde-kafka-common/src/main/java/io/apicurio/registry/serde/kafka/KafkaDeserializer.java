package io.apicurio.registry.serde.kafka;

import io.apicurio.registry.resolver.SchemaResolver;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.resolver.utils.Utils;
import io.apicurio.registry.serde.AbstractDeserializer;
import io.apicurio.registry.serde.BaseSerde;
import io.apicurio.registry.serde.Default4ByteIdHandler;
import io.apicurio.registry.serde.config.SerdeConfig;
import io.apicurio.registry.serde.kafka.config.BaseKafkaSerDeConfig;
import io.apicurio.registry.serde.kafka.headers.HeadersHandler;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.Deserializer;

import java.util.Map;

public class KafkaDeserializer<T, U> implements Deserializer<U> {

    protected final AbstractDeserializer<T, U> delegatedDeserializer;
    protected HeadersHandler headersHandler;

    private KafkaDeadLetterQueue deadLetterQueue;

    protected KafkaDeserializer(AbstractDeserializer<T, U> delegatedDeserializer) {
        this.delegatedDeserializer = delegatedDeserializer;
    }

    @Override
    public void configure(Map<String, ?> configs, boolean isKey) {
        delegatedDeserializer.configure(new SerdeConfig(configs), isKey);
        this.configure(new BaseKafkaSerDeConfig(configs), isKey);
        Object dlqTopic = configs.get(SerdeConfig.CONTRACT_RULES_DLQ_TOPIC);
        if (dlqTopic != null && !dlqTopic.toString().isBlank()) {
            deadLetterQueue = new KafkaDeadLetterQueue(dlqTopic.toString(), configs);
            delegatedDeserializer.setDeadLetterQueue(deadLetterQueue);
        }
    }

    @Override
    public U deserialize(String topic, byte[] data) {
        return delegatedDeserializer.deserializeData(topic, data);
    }

    @Override
    public U deserialize(String topic, Headers headers, byte[] data) {
        if (data == null) {
            return null;
        }
        ArtifactReference artifactReference = null;
        if (headersHandler != null && headers != null) {
            try {
                artifactReference = headersHandler.readHeaders(headers);
            } catch (RuntimeException e) {
                return delegatedDeserializer.handleUnreadableRecord(topic, e);
            }

            if (artifactReference.hasValue()) {
                return delegatedDeserializer.readData(topic, data, artifactReference);
            }
        }
        if (data.length > 0 && data[0] == BaseSerde.MAGIC_BYTE) {
            return deserialize(topic, data);
        } else if (headers == null) {
            return delegatedDeserializer.handleUnreadableRecord(topic,
                    new IllegalStateException("Headers cannot be null"));
        } else {
            // try to read data even if artifactReference has no value, maybe there is a
            // fallbackArtifactProvider configured
            return delegatedDeserializer.readData(topic, data, artifactReference);
        }
    }

    protected void configure(BaseKafkaSerDeConfig config, boolean isKey) {
        boolean headersEnabled = config.enableHeaders();
        if (headersEnabled) {
            Object headersHandler = config.getHeadersHandler();
            Utils.instantiate(HeadersHandler.class, headersHandler, this::setHeadersHandler);
            this.headersHandler.configure(config.originals(), isKey);
        }
    }

    public void setHeadersHandler(HeadersHandler headersHandler) {
        this.headersHandler = headersHandler;
    }

    @Override
    public void close() {
        if (deadLetterQueue != null) {
            deadLetterQueue.close();
        }
        delegatedDeserializer.getSerdeConfigurer().close();
    }

    public void as4ByteId() {
        delegatedDeserializer.getSerdeConfigurer().setIdHandler(new Default4ByteIdHandler());
    }

    public SchemaResolver<T, U> getSchemaResolver() {
        return delegatedDeserializer.getSerdeConfigurer().getSchemaResolver();
    }

    public void setSchemaResolver(SchemaResolver<T, U> schemaResolver) {
        delegatedDeserializer.getSerdeConfigurer().setSchemaResolver(schemaResolver);
    }
}
