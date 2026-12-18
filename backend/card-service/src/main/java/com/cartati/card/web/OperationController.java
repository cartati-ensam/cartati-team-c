package com.cartati.card.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.domain.OperationType;
import com.cartati.card.dto.OperationDetailResponse;
import com.cartati.card.service.CardOperationService;

/** Detail of one line of the card history (CFL-77). The list is GET /api/cardholders/{id}/operations. */
@RestController
@RequestMapping("/api/operations")
public class OperationController {

    private final CardOperationService operations;

    public OperationController(CardOperationService operations) {
        this.operations = operations;
    }

    /**
     * @param type which line when a payment and its reversal share the operationId; the first one otherwise
     */
    @GetMapping("/{operationId}")
    public OperationDetailResponse get(@PathVariable UUID operationId,
                                       @RequestParam(required = false) OperationType type,
                                       @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
                                       @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return operations.detail(operationId, type, Caller.from(userId, roles));
    }
}
