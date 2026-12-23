package com.authority.cc.identity.application;

/** Signal interne : la demande a été enregistrée en attente d'approbation (mappée en 202). */
public class ApprovalPendingException extends RuntimeException {

    private final ApprovalPending pending;

    public ApprovalPendingException(ApprovalPending pending) {
        super("Approval pending for operation " + pending.operationId());
        this.pending = pending;
    }

    public ApprovalPending pending() {
        return pending;
    }
}
