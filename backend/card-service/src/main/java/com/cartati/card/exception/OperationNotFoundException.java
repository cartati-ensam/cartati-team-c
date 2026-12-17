package com.cartati.card.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;

public class OperationNotFoundException extends BusinessException {

    public OperationNotFoundException(UUID operationId) {
        super("OPERATION_NOT_FOUND", HttpStatus.NOT_FOUND, "Opération introuvable : " + operationId);
    }
}
