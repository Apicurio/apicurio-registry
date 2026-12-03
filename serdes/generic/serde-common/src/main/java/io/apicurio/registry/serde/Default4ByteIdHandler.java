package io.apicurio.registry.serde;

import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.config.IdOption;
import io.apicurio.registry.serde.config.SerdeConfig;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Map;

/**
 * IdHandler that assumes 4 bytes for the magic number (the ID).
 */
public class Default4ByteIdHandler implements IdHandler {
    static final int idSize = 4; // e.g. Confluent uses 4 / int

    protected IdOption idOption = IdOption.contentId;

    /**
     * @see io.apicurio.registry.serde.IdHandler#configure(java.util.Map, boolean)
     */
    @Override
    public void configure(Map<String, Object> configs, boolean isKey) {
        SerdeConfig config = new SerdeConfig(configs);
        idOption = config.useIdOption();
    }

    @Override
    public void writeId(ArtifactReference reference, OutputStream out) throws IOException {
        long id = resolveIdToWrite(reference, idOption);
        out.write(ByteBuffer.allocate(idSize).putInt((int) id).array());
    }

    @Override
    public void writeId(ArtifactReference reference, ByteBuffer buffer) {
        long id = resolveIdToWrite(reference, idOption);
        buffer.putInt((int) id);
    }

    static long resolveIdToWrite(ArtifactReference reference, IdOption idOption) {
        if (idOption == IdOption.globalId) {
            Long globalId = reference.getGlobalId();
            if (globalId == null || globalId <= 0) {
                throw new IllegalStateException(
                        "Missing globalId. IdOption is globalId but there is no valid globalId in the ArtifactReference");
            }
            return globalId;
        } else {
            Long contentId = reference.getContentId();
            if (contentId == null || contentId <= 0) {
                throw new IllegalStateException(
                        "Missing contentId. IdOption is contentId but there is no valid contentId in the ArtifactReference");
            }
            return contentId;
        }
    }

    /**
     * @see io.apicurio.registry.serde.IdHandler#readId(java.nio.ByteBuffer)
     */
    @Override
    public ArtifactReference readId(ByteBuffer buffer) {
        if (idOption == IdOption.globalId) {
            return ArtifactReference.builder().globalId(Long.valueOf(buffer.getInt())).build();
        } else {
            return ArtifactReference.builder().contentId(Long.valueOf(buffer.getInt())).build();
        }
    }

    /**
     * @see io.apicurio.registry.serde.IdHandler#idSize(ArtifactReference, ByteBuffer)
     */
    @Override
    public int idSize() {
        return idSize;
    }
}
