package io.apicurio.registry.storage.error;

import lombok.Getter;

public class ContractRuleAlreadyExistsException extends AlreadyExistsException {

    private static final long serialVersionUID = 1L;

    @Getter
    private final String ruleName;

    public ContractRuleAlreadyExistsException(String ruleName) {
        super("A contract rule named '" + ruleName + "' already exists.");
        this.ruleName = ruleName;
    }
}
