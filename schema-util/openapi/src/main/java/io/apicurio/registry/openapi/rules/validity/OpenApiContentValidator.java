package io.apicurio.registry.openapi.rules.validity;

import com.fasterxml.jackson.databind.JsonNode;
import io.apitomy.datamodels.Library;
import io.apitomy.datamodels.models.Document;
import io.apitomy.datamodels.models.ModelType;
import io.apitomy.datamodels.models.Node;
import io.apitomy.datamodels.models.Schema;
import io.apitomy.datamodels.validation.ValidationProblem;

import java.util.ArrayList;
import java.util.List;

/**
 * A content validator implementation for the OpenAPI content type.
 */
public class OpenApiContentValidator extends ApicurioDataModelContentValidator {

    private static final String UNKNOWN_PROPERTY_ERROR_CODE = "UNKNOWN-001";
    private static final String EXAMPLES_PROPERTY = "examples";

    /**
     * @see ApicurioDataModelContentValidator#getDataModelType()
     */
    @Override
    protected String getDataModelType() {
        return "OpenAPI";
    }

    /**
     * OpenAPI 3.1+ Schema Objects use JSON Schema Draft 2020-12, where {@code examples} (an array)
     * is a standard keyword. apitomy-data-models 4.0.0-beta.1 does not model {@code examples} on
     * {@link Schema} and flags it as an unknown property ({@code UNKNOWN-001}). Accept array-valued
     * {@code examples} on {@link Schema} nodes in OpenAPI 3.1+ documents and reject non-array values.
     */
    @Override
    protected List<ValidationProblem> validateDocument(Document document) {
        List<ValidationProblem> problems = super.validateDocument(document);
        if (problems.isEmpty() || document == null || document.root() == null) {
            return problems;
        }
        ModelType modelType = document.root().modelType();
        if (modelType != ModelType.OPENAPI31 && modelType != ModelType.OPENAPI32) {
            return problems;
        }

        List<ValidationProblem> filtered = new ArrayList<>(problems.size());
        for (ValidationProblem problem : problems) {
            if (UNKNOWN_PROPERTY_ERROR_CODE.equals(problem.errorCode)
                    && EXAMPLES_PROPERTY.equals(problem.property)
                    && problem.nodePath != null) {
                Node targetNode = Library.resolveNodePath(problem.nodePath, document);
                if (targetNode instanceof Schema) {
                    JsonNode examplesValue = targetNode.getExtraProperty(EXAMPLES_PROPERTY);
                    if (examplesValue != null && examplesValue.isArray()) {
                        continue;
                    }
                    filtered.add(new ValidationProblem(
                            problem.errorCode,
                            problem.nodePath,
                            problem.property,
                            "The 'examples' property in a Schema Object must be an array.",
                            problem.severity));
                    continue;
                }
            }
            filtered.add(problem);
        }
        return filtered;
    }

}
