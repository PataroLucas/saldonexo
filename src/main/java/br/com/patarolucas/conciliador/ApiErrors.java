package br.com.patarolucas.conciliador;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class ApiErrors {
    record ErrorBody(String code, String message) {}

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorBody> status(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        String reason = exception.getReason() == null ? "Requisição inválida" : exception.getReason();
        String code = switch (status) {
            case 400 -> "INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "CSRF_FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> reason.contains("Saldo insuficiente") ? "INSUFFICIENT_FUNDS"
                : reason.contains("IDEMPOTENCY_CONFLICT") ? "IDEMPOTENCY_CONFLICT"
                : reason.contains("LOGIN_UNAVAILABLE") ? "LOGIN_UNAVAILABLE"
                : reason.contains("Limite") ? "LIMIT_EXCEEDED" : "CONFLICT";
            default -> "REQUEST_FAILED";
        };
        return ResponseEntity.status(status).body(new ErrorBody(code,reason));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorBody> invalidJson() { return ResponseEntity.badRequest().body(new ErrorBody("INVALID_REQUEST","JSON inválido")); }
}

final class SecurityErrors {
    private static final ObjectMapper JSON = new ObjectMapper();
    private SecurityErrors() {}
    static void write(jakarta.servlet.http.HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status); response.setContentType("application/json");
        if (status == 401) response.setHeader("WWW-Authenticate", "Basic realm=\"SaldoNexo\"");
        JSON.writeValue(response.getOutputStream(),Map.of("code",code,"message",message));
    }
}
