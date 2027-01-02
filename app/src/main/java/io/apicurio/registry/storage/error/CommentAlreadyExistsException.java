package io.apicurio.registry.storage.error;

import lombok.Getter;

public class CommentAlreadyExistsException extends AlreadyExistsException {

    private static final long serialVersionUID = 1L;

    @Getter
    private final String commentId;

    public CommentAlreadyExistsException(String commentId) {
        super("A comment with ID '" + commentId + "' already exists.");
        this.commentId = commentId;
    }
}
