package br.com.carteira;

import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataAccessException;

@RestControllerAdvice
public class ApiErrorHandler {

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApiException(ApiException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                exception.status(), exception.getMessage());
        problem.setProperty("code", exception.code());
        return ResponseEntity.status(exception.status())
                .contentType(MediaType.valueOf("application/problem+json"))
                .body(problem);
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyConflict(
            IdempotencyConflictException exception) {
        return handleApiException(new ApiException(HttpStatus.CONFLICT,
                "IDEMPOTENCY_KEY_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(
            MethodArgumentNotValidException exception) {
        String field = exception.getBindingResult().getFieldErrors().isEmpty()
                ? "request" : exception.getBindingResult().getFieldErrors().getFirst().getField();
        return handleApiException(new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "Invalid field: " + field));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handleDatabaseFailure(DataAccessException exception) {
        return handleApiException(new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR", "The operation could not be completed"));
    }
}
