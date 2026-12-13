package com.learnai.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.learnai.payments.PaymentUnavailableException;

/** Turns payment configuration/gateway problems into an actionable 503 instead of a generic 500. */
@RestControllerAdvice
public class PaymentExceptionHandler {

    @ExceptionHandler(PaymentUnavailableException.class)
    ResponseEntity<PaymentError> unavailable(PaymentUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new PaymentError(e.getMessage()));
    }

    public record PaymentError(String message) {
    }
}
