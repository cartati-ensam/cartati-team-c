package com.cartati.issuer.authorization.exception;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.cartati.issuer.authorization.dto.AuthorizationRequest;

/**
 * Every error becomes an RFC 7807 problem+json, as contracts/common/common.yaml (Problem) asks:
 * type, title, status, detail, a stable "code" (ErrorCode) and the transactionId when known.
 *
 * A refused payment is NOT an error (200 + REFUSEE). A Problem means the request could not be processed.
 * Never put the request body nor an exception message in a response or a log: they can hold the PAN,
 * the CVV or the OTP. Only fixed texts and field names.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 409: same transactionId already decided with other amount, currency or merchant. */
    @ExceptionHandler(AuthorizationConflictException.class)
    public ProblemDetail handleConflict(AuthorizationConflictException ex) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                "Identifiant déjà utilisé avec d'autres données",
                "transactionId déjà reçu avec d'autres données (montant, devise ou commerçant)");
        problem.setProperty("transactionId", ex.getTransactionId());
        return problem;
    }

    /** 404: GET of a transactionId the issuer never received. */
    @ExceptionHandler(AuthorizationNotFoundException.class)
    public ProblemDetail handleNotFound(AuthorizationNotFoundException ex) {
        ProblemDetail problem = problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Transaction inconnue",
                "Aucune autorisation reçue pour ce transactionId");
        problem.setProperty("transactionId", ex.getTransactionId());
        return problem;
    }

    /** 401: no X-User-Id (accounts API, CFL-75). */
    @ExceptionHandler(UnauthenticatedException.class)
    public ProblemDetail handleUnauthenticated(UnauthenticatedException ex) {
        return problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Non authentifié",
                "En-tête X-User-Id absent : passez par la gateway");
    }

    /** 403: the account is not the caller's. */
    @ExceptionHandler(AccountAccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccountAccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", "Accès refusé", "Ce compte n'appartient pas à l'utilisateur");
    }

    /** 403: reserved to the bank's staff. */
    @ExceptionHandler(StaffOnlyException.class)
    public ProblemDetail handleStaffOnly(StaffOnlyException ex) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", "Accès refusé", "Réservé à un agent ou à un administrateur");
    }

    /** 404: unknown account. */
    @ExceptionHandler(AccountNotFoundException.class)
    public ProblemDetail handleAccountNotFound(AccountNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Compte inconnu", "Aucun compte avec cet identifiant");
    }

    /** 409: same Idempotency-Key, other owner, type or currency. */
    @ExceptionHandler(AccountConflictException.class)
    public ProblemDetail handleAccountConflict(AccountConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Identifiant déjà utilisé avec d'autres données",
                "Idempotency-Key déjà utilisée avec d'autres données (porteur, type ou devise)");
    }

    /** 409: same Idempotency-Key, another deposit (CFL-156). */
    @ExceptionHandler(DepositConflictException.class)
    public ProblemDetail handleDepositConflict(DepositConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Identifiant déjà utilisé avec d'autres données",
                "Idempotency-Key déjà utilisée pour un autre dépôt (compte, montant, devise ou libellé)");
    }

    /** 422: the deposit breaks a business rule (CFL-156): ACCOUNT_CLOSED or MAX_BALANCE_EXCEEDED. */
    @ExceptionHandler(DepositRefusedException.class)
    public ProblemDetail handleDepositRefused(DepositRefusedException ex) {
        return switch (ex.getReason()) {
            case ACCOUNT_CLOSED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_CLOSED", "Compte fermé",
                    "Un compte fermé ne reçoit pas de dépôt");
            case MAX_BALANCE_EXCEEDED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "MAX_BALANCE_EXCEEDED",
                    "Plafond de solde dépassé", "Le solde dépasserait le plafond de la carte prépayée");
        };
    }

    /** 409: same Idempotency-Key, another top-up (CFL-121). */
    @ExceptionHandler(TopUpConflictException.class)
    public ProblemDetail handleTopUpConflict(TopUpConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Identifiant déjà utilisé avec d'autres données",
                "Idempotency-Key déjà utilisée pour une autre recharge (carte, compte source, montant ou devise)");
    }

    /** 422 for a business rule, 400 when the card or the source account is of the wrong kind (CFL-121). */
    @ExceptionHandler(TopUpRefusedException.class)
    public ProblemDetail handleTopUpRefused(TopUpRefusedException ex) {
        return switch (ex.getReason()) {
            case SOURCE_NOT_CHECKING -> problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Requête invalide",
                    "Le compte source doit être un compte courant");
            case CARD_NOT_PREPAID -> problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Requête invalide",
                    "Seule une carte prépayée peut être rechargée");
            case ACCOUNT_CLOSED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_CLOSED", "Compte fermé",
                    "Le compte source ou le compte de la carte est fermé");
            case INSUFFICIENT_FUNDS -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_FUNDS",
                    "Solde insuffisant", "Le montant disponible du compte source ne suffit pas");
            case MAX_BALANCE_EXCEEDED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "MAX_BALANCE_EXCEEDED",
                    "Plafond de solde dépassé", "Le solde dépasserait le plafond de la carte prépayée");
            case MAX_BALANCE_UNKNOWN -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "MAX_BALANCE_EXCEEDED",
                    "Plafond de solde inconnu", "Le plafond de la carte prépayée n'est pas encore connu");
        };
    }

    /** 409: same refundId, another refund (CFL-110). */
    @ExceptionHandler(RefundConflictException.class)
    public ProblemDetail handleRefundConflict(RefundConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Identifiant déjà utilisé avec d'autres données",
                "refundId déjà utilisé pour un autre remboursement (transaction, montant ou devise)");
    }

    /** 409 when the payment cannot be given back, 400 for another currency (CFL-110). */
    @ExceptionHandler(RefundRefusedException.class)
    public ProblemDetail handleRefundRefused(RefundRefusedException ex) {
        ProblemDetail problem = switch (ex.getReason()) {
            case PAYMENT_NOT_APPROVED -> problem(HttpStatus.CONFLICT, "INVALID_STATUS_TRANSITION",
                    "Remboursement impossible", "Seul un paiement accepté peut être remboursé");
            case EXCEEDS_PAYMENT -> problem(HttpStatus.CONFLICT, "REFUND_EXCEEDS_PAYMENT",
                    "Remboursement trop élevé", "Le total remboursé dépasserait le montant du paiement");
            case ACCOUNT_CLOSED -> problem(HttpStatus.CONFLICT, "ACCOUNT_CLOSED", "Compte fermé",
                    "Un compte fermé ne reçoit pas de remboursement");
            case OTHER_CURRENCY -> problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Requête invalide",
                    "La devise n'est pas celle du paiement");
        };
        problem.setProperty("transactionId", ex.getTransactionId());
        return problem;
    }

    /** 409 or 422: the prepaid account cannot be closed (CFL-123). Nothing was paid out. */
    @ExceptionHandler(AccountClosureRefusedException.class)
    public ProblemDetail handleClosureRefused(AccountClosureRefusedException ex) {
        return switch (ex.getReason()) {
            case ACCOUNT_NOT_PREPAID -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_NOT_PREPAID",
                    "Compte non prépayé", "Seul un compte prépayé se ferme ainsi");
            case HOLD_PENDING -> problem(HttpStatus.CONFLICT, "HOLD_PENDING", "Paiement en attente",
                    "Un paiement n'est pas encore encaissé : réessayez plus tard");
            case ACCOUNT_CLOSED -> problem(HttpStatus.CONFLICT, "ACCOUNT_CLOSED", "Compte fermé",
                    "Le compte est déjà fermé");
            case TARGET_NOT_SAME_OWNER -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "TARGET_NOT_SAME_OWNER",
                    "Compte d'un autre client", "Le compte qui reçoit le solde doit être au même client");
            case TARGET_NOT_ALLOWED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "TARGET_NOT_ALLOWED",
                    "Compte de versement refusé",
                    "Le compte qui reçoit le solde doit être un autre compte courant ouvert, dans la même devise");
        };
    }

    /** 404: a card the issuer does not know (CFL-156). */
    @ExceptionHandler(CardNotFoundException.class)
    public ProblemDetail handleCardNotFound(CardNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Carte inconnue", "Aucune carte avec cet identifiant");
    }

    /** 403: the card is not the caller's (CFL-156). */
    @ExceptionHandler(CardAccessDeniedException.class)
    public ProblemDetail handleCardAccessDenied(CardAccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", "Accès refusé", "Cette carte n'appartient pas à l'utilisateur");
    }

    /** 400: a required header is missing or wrong. Names the header, never its value. */
    @ExceptionHandler(InvalidHeaderException.class)
    public ProblemDetail handleInvalidHeader(InvalidHeaderException ex) {
        return problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Requête invalide",
                "En-tête absent ou invalide : " + ex.getHeader());
    }

    /** 500: anything unexpected. Only the exception type is logged, never its message. */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Erreur inattendue ({})", ex.getClass().getSimpleName());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Erreur interne",
                "Erreur interne, réessayez plus tard");
    }

    /** 400: a field is missing or wrong (@Valid). Lists the fields, never their values. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Requête invalide",
                "Champs invalides : " + String.join(", ", errors.keySet()));
        problem.setProperty("errors", errors);
        transactionIdOf(ex).ifPresent(id -> problem.setProperty("transactionId", id));
        return ResponseEntity.badRequest().body(problem);
    }

    /** 400: the body is not readable JSON. Jackson's message may quote the body (PAN): never shown. */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                "Requête illisible", "Corps de requête illisible (JSON invalide, type ou valeur inconnue)"));
    }

    /** 400: a path value of the wrong type, e.g. a transactionId that is not a UUID. */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
                                                        HttpStatusCode status, WebRequest request) {
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Requête invalide", "Paramètre invalide : " + ex.getPropertyName()));
    }

    /** Other errors Spring handles itself (405, 415...): same shape, with a code. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        // Spring builds the body itself when body is null: add the code AFTER it is built
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem
                && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
            String code = statusCode.is4xxClientError() ? "VALIDATION_ERROR" : "INTERNAL_ERROR";
            problem.setType(typeOf(code));
            problem.setProperty("code", code);
        }
        return response;
    }

    private static ProblemDetail problem(HttpStatus status, String code, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(typeOf(code));
        problem.setTitle(title);
        problem.setProperty("code", code);
        return problem;
    }

    /** https://cartati/errors/ + the code in lower-kebab-case (common.yaml). */
    private static URI typeOf(String code) {
        return URI.create("https://cartati/errors/" + code.toLowerCase(Locale.ROOT).replace('_', '-'));
    }

    /** The transactionId of an invalid request, when it is itself valid. */
    private static Optional<UUID> transactionIdOf(MethodArgumentNotValidException ex) {
        Object target = ex.getBindingResult().getTarget();
        if (target instanceof AuthorizationRequest request) {
            return Optional.ofNullable(request.transactionId());
        }
        return Optional.empty();
    }
}
