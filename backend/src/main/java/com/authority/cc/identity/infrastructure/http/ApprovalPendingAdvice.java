package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.application.ApprovalPending;
import com.authority.cc.identity.application.ApprovalPendingException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApprovalPendingAdvice {

    @ExceptionHandler(ApprovalPendingException.class)
    public ResponseEntity<ApprovalPending> handle(ApprovalPendingException ex) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ex.pending());
    }
}
