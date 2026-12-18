package com.authority.cc.editions.application;

import com.authority.cc.editions.domain.Edition;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.editions.infrastructure.persistence.EditionStore;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EditionService {

    private final EditionStore store;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public EditionService(EditionStore store, StepUpService stepUp, OperationService operations, AuditService audit) {
        this.store = store;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
    }

    public List<Edition> list() {
        return store.list();
    }

    public Edition require(String rawCode) {
        String code = EditionCodes.normalize(rawCode);
        if (!EditionCodes.isValid(code)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Edition code must match [a-z][a-z0-9-]{1,29}");
        }
        return store.findByCode(code)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Edition not found"));
    }

    public Edition requireActive(String rawCode) {
        Edition edition = require(rawCode);
        if (!edition.isActive()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Edition is retired");
        }
        return edition;
    }

    @Transactional
    public Edition create(
            OperatorPrincipal principal, String rawCode, String label, String description, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String code = EditionCodes.normalize(rawCode);
        if (!EditionCodes.isValid(code)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CC.VALIDATION_FAILED",
                    "Edition code must match [a-z][a-z0-9-]{1,29}");
        }
        if (label == null || label.isBlank() || label.trim().length() > 80) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid edition label");
        }
        String cleanDescription = description == null || description.isBlank() ? null : description.trim();
        if (cleanDescription != null && cleanDescription.length() > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Edition description is too long");
        }
        if (store.findByCode(code).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Edition already exists");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Edition edition = new Edition(code, label.trim(), cleanDescription, "ACTIVE", store.nextSortOrder(), now);
        store.insert(edition);
        var operation = operations.record(
                "EDITION_CREATE", "EDITION", code, principal.operatorId(), reason, "L1", null, "edition:" + code);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "EDITION_CREATED",
                "EDITION",
                code,
                Map.of("operationId", operation.id().toString(), "label", edition.label()));
        return edition;
    }

    @Transactional
    public Edition retire(OperatorPrincipal principal, String rawCode, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Edition edition = require(rawCode);
        if (!edition.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Edition is already retired");
        }
        if (store.countInstancesInUse(edition.code()) > 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Edition is still used by active instances");
        }
        if (store.retire(edition.code()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Edition is already retired");
        }
        var operation = operations.record(
                "EDITION_RETIRE", "EDITION", edition.code(), principal.operatorId(), reason, "L2", null,
                "edition:" + edition.code());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "EDITION_RETIRED",
                "EDITION",
                edition.code(),
                Map.of("operationId", operation.id().toString()));
        return require(edition.code());
    }
}
