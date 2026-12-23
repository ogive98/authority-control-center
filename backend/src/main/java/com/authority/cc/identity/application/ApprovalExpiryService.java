package com.authority.cc.identity.application;

import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.shared.audit.AuditService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Passage à EXPIRED d'une demande échue — transaction propre pour survivre au refus appelant. */
@Service
public class ApprovalExpiryService {

    private final OperationService operations;
    private final AuditService audit;

    public ApprovalExpiryService(OperationService operations, AuditService audit) {
        this.operations = operations;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expireIfDue(Operation op, Instant now) {
        if (!op.isExpiredAt(now)) {
            return false;
        }
        if (!operations.expireIfDue(op.id(), now)) {
            return false;
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", op.id().toString());
        metadata.put("operationType", op.operationType());
        metadata.put("requestedBy", op.requestedBy().toString());
        metadata.put("approvalState", op.approvalState());
        audit.append("SYSTEM", null, "APPROVAL_EXPIRED", "OPERATION", op.id().toString(), metadata);
        return true;
    }
}
