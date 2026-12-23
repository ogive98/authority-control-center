package com.authority.cc.identity.application;

import java.time.Instant;
import java.util.UUID;

/** Demande d'administration en attente d'un second administrateur (réponse 202, CC-ADR-021). */
public record ApprovalPending(UUID operationId, String operationType, String approvalState, Instant expiresAt) {}
