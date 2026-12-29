import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { AuthService } from './auth.service';

const BASE = '/control/v1/operator';

export interface Edition {
  code: string;
  label: string;
  description?: string | null;
  status: 'ACTIVE' | 'RETIRED';
  sortOrder: number;
  createdAt: string;
}

export interface TenantView {
  id: string;
  name: string;
  createdAt: string;
}

export interface Customer {
  id: string;
  name: string;
  contactEmail?: string | null;
  status: string;
  createdAt: string;
  tenant?: TenantView | null;
  tenants: TenantView[];
}

export interface InstallationView {
  id: string;
  instanceId: string;
  machineFingerprint: string;
  keyFingerprint: string;
  appVersion: string;
  platform: string;
  hostname?: string | null;
  status: string;
  enrolledAt: string;
  lastSeenAt?: string | null;
  lastHealth?: string | null;
  lastClockSkewMs?: number | null;
  revokedAt?: string | null;
  revokedReason?: string | null;
}

export interface AgentCertificateView {
  id: string;
  installationId: string;
  serialNumber: string;
  subjectDn: string;
  certificatePem: string;
  fingerprintSha256: string;
  status: string;
  issuedAt: string;
  expiresAt: string;
  revokedAt?: string | null;
  revocationReason?: string | null;
}

export interface BootstrapDiagnostics {
  generatedAt: string;
  installation: {
    id: string;
    instanceId: string;
    instanceName: string;
    edition: string;
    environment: string;
    status: string;
    keyFingerprint: string;
    hostname?: string | null;
    appVersion: string;
    platform: string;
    enrolledAt: string;
    lastSeenAt?: string | null;
    lastHealth?: string | null;
    revokedAt?: string | null;
    revokedReason?: string | null;
  };
  state: 'NEVER_PULLED' | 'HEALTHY' | 'STALE' | 'REFUSED' | 'REVOKED';
  staleAfterSeconds: number;
  lastPull?: {
    sequence: number;
    occurredAt: string;
    licenseState?: string | null;
    entitlementState?: string | null;
    edition?: string | null;
    keyId?: string | null;
    offlineCacheUntil?: string | null;
    correlationId?: string | null;
  } | null;
  lastRefusal?: {
    sequence: number;
    occurredAt: string;
    action: string;
    reason?: string | null;
    correlationId?: string | null;
  } | null;
  offlineCacheUntil?: string | null;
  offlineCacheActive: boolean;
  counts: {
    pulledTotal: number;
    refusedTotal: number;
    authRejectedTotal: number;
    pulled24h: number;
    refused24h: number;
  };
  recentEvents: {
    sequence: number;
    occurredAt: string;
    action: string;
    metadata: Record<string, unknown>;
    correlationId?: string | null;
  }[];
}

export interface TokenView {
  id: string;
  status: string;
  expiresAt: string;
  createdAt: string;
  usedAt?: string | null;
  revokedAt?: string | null;
}

export interface IssuedTokenView {
  id: string;
  token: string;
  status: string;
  expiresAt: string;
  createdAt: string;
}

export interface InstanceView {
  id: string;
  customerId: string;
  tenantId?: string | null;
  name: string;
  editionCode: string;
  environment: string;
  status: string;
  createdAt: string;
  updatedAt: string;
  installations: InstallationView[];
  enrollmentTokens: TokenView[];
}

export interface SignedDocument {
  v: number;
  alg: string;
  keyId: string;
  payload: Record<string, unknown>;
  signature: string;
}

export interface LicenseEvent {
  id: number;
  type: string;
  actorId?: string | null;
  occurredAt: string;
  metadata: Record<string, unknown>;
}

export interface LicenseView {
  id: string;
  customerId: string;
  instanceId: string;
  editionCode: string;
  plan: string;
  status: string;
  issuedAt: string;
  expiresAt: string;
  graceDays: number;
  licenseVersion: number;
  keyId: string;
  documentHash: string;
  document: SignedDocument;
  revokedAt?: string | null;
  revokedReason?: string | null;
  state: string;
  events?: LicenseEvent[];
}

export interface EntitlementEvent {
  id: number;
  type: string;
  actorId?: string | null;
  occurredAt: string;
  metadata: Record<string, unknown>;
}

export interface EntitlementView {
  id: string;
  customerId: string;
  instanceId: string;
  editionCode: string;
  status: string;
  effectiveFrom: string;
  expiresAt: string;
  assignmentVersion: number;
  keyId: string;
  documentHash: string;
  document: SignedDocument;
  modules: string[];
  limits: Record<string, number>;
  assignedBy: string;
  assignedAt: string;
  revokedAt?: string | null;
  revokedReason?: string | null;
  state: string;
  events?: EntitlementEvent[];
}

export interface TelemetryComponent {
  name: string;
  status: string;
  message?: string | null;
}

export interface TelemetrySnapshot {
  installationId: string;
  instanceId: string;
  appVersion: string;
  health: string;
  components: TelemetryComponent[];
  metrics: Record<string, number>;
  collectedAt: string;
  receivedAt: string;
  clockSkewMs?: number | null;
}

export interface InstallationTelemetry {
  installationId: string;
  installationStatus: string;
  lastSeenAt?: string | null;
  lastHealth?: string | null;
  freshness: 'FRESH' | 'STALE' | 'OFFLINE' | 'NONE';
  lastContactAt?: string | null;
  ageSeconds?: number | null;
  telemetry?: TelemetrySnapshot | null;
}

export interface InstanceTelemetryView {
  instanceId: string;
  staleAfterSeconds: number;
  offlineAfterSeconds: number;
  generatedAt: string;
  installations: InstallationTelemetry[];
}

export interface CommandEvent {
  id: number;
  type: string;
  actorId?: string | null;
  occurredAt: string;
  metadata: Record<string, unknown>;
}

export interface CommandView {
  id: string;
  operationId: string;
  installationId: string;
  instanceId: string;
  commandType: string;
  schemaVersion: number;
  status: string;
  issuedAt: string;
  expiresAt: string;
  nonce: string;
  idempotencyKey: string;
  parameters: Record<string, unknown>;
  policyContext: Record<string, unknown>;
  keyId: string;
  documentHash: string;
  document: SignedDocument;
  deliveredAt?: string | null;
  completedAt?: string | null;
  result?: Record<string, unknown> | null;
  createdBy: string;
  createdAt: string;
  events?: CommandEvent[];
}

export interface RegistryComponentVersion {
  version: string;
  installations: number;
}

export interface RegistryComponentSummary {
  key: string;
  lifecycle?: string | null;
  note?: string | null;
  installationCount: number;
  lastReceivedAt: string;
  versions: RegistryComponentVersion[];
}

export interface RegistryComponentsView {
  generatedAt: string;
  items: RegistryComponentSummary[];
  nextCursor?: string | null;
}

export interface RegistryComponentEntry {
  key: string;
  version: string;
  lifecycle?: string | null;
  note?: string | null;
}

export interface InstallationRegistryView {
  installationId: string;
  installationStatus: string;
  declared: boolean;
  collectedAt?: string | null;
  receivedAt?: string | null;
  components: RegistryComponentEntry[];
}

export interface InstanceRegistryView {
  instanceId: string;
  generatedAt: string;
  installations: InstallationRegistryView[];
}

export interface ComponentGovernanceView {
  key: string;
  lifecycle: string;
  note?: string | null;
  updatedAt: string;
  updatedBy: string;
}

export interface ReleaseArtifact {
  name: string;
  sha256: string;
  sizeBytes?: number | null;
  platform: string;
  url?: string | null;
}

export interface ReleaseEvent {
  id: number;
  type: string;
  actorId?: string | null;
  occurredAt: string;
  metadata: Record<string, unknown>;
}

export interface ReleaseView {
  id: string;
  operationId: string;
  editionCode?: string | null;
  version: string;
  channel: string;
  minSupportedVersion?: string | null;
  notes?: string | null;
  artifacts: ReleaseArtifact[];
  manifestVersion: number;
  keyId: string;
  documentHash: string;
  document: SignedDocument;
  status: string;
  publishedAt: string;
  publishedBy: string;
  revokedAt?: string | null;
  revokedReason?: string | null;
  events?: ReleaseEvent[];
}

export interface BillingRenewalRevenue {
  currency: string;
  mrrMinor: number;
  arrMinor: number;
  activeSubscriptions: number;
  monthlySubscriptions: number;
  yearlySubscriptions: number;
}

export interface BillingCurrencyBalance {
  currency: string;
  invoicedMinor: number;
  paidMinor: number;
  outstandingMinor: number;
  overdueMinor: number;
  collectionRatePercent?: number | null;
}

export interface BillingRecentPayment {
  id: string;
  invoiceId: string;
  invoiceNumber: string;
  customerName: string;
  amountMinor: number;
  currency: string;
  method: string;
  receivedOn: string;
  recordedAt: string;
}

export interface BillingOverview {
  generatedAt: string;
  edition?: string | null;
  revenue: BillingRenewalRevenue[];
  plans: { total: number; active: number; retired: number };
  subscriptions: { total: number; active: number; ended: number };
  invoices: {
    total: number;
    byStatus: Record<string, number>;
    overdue: number;
    balances: BillingCurrencyBalance[];
  };
  payments: {
    last30d: { currency: string; count: number; totalMinor: number }[];
    recent: BillingRecentPayment[];
  };
  monthly: BillingMonthlyActivity[];
}

export interface BillingMonthlyActivity {
  month: string;
  currency: string;
  invoiceCount: number;
  invoicedMinor: number;
  paidMinor: number;
}

export interface BillingPlanView {
  id: string;
  code: string;
  name: string;
  editionCode?: string | null;
  currency: string;
  interval: 'MONTHLY' | 'YEARLY';
  unitAmountMinor: number;
  taxRateBp: number;
  status: string;
  createdAt: string;
  createdBy: string;
  retiredAt?: string | null;
  retiredReason?: string | null;
}

export interface BillingSubscriptionView {
  id: string;
  customerId: string;
  customerName: string;
  planId: string;
  planCode: string;
  planName: string;
  editionCode?: string | null;
  quantity: number;
  status: string;
  startsOn: string;
  endsOn?: string | null;
  createdAt: string;
  createdBy: string;
  endedAt?: string | null;
  endedReason?: string | null;
  currency: string;
  interval: string;
  unitAmountMinor: number;
  taxRateBp: number;
  monthlyRecurringMinor: number;
}

export interface BillingPaymentView {
  id: string;
  invoiceId: string;
  amountMinor: number;
  currency: string;
  method: string;
  reference?: string | null;
  receivedOn: string;
  note?: string | null;
  recordedAt: string;
  recordedBy: string;
}

export interface BillingInvoiceView {
  id: string;
  number: string;
  subscriptionId: string;
  customerId: string;
  customerName: string;
  editionCode?: string | null;
  planCode: string;
  planName: string;
  currency: string;
  interval: string;
  unitAmountMinor: number;
  quantity: number;
  subtotalMinor: number;
  taxRateBp: number;
  taxMinor: number;
  totalMinor: number;
  paidMinor: number;
  creditedMinor: number;
  balanceMinor: number;
  periodStart: string;
  periodEnd: string;
  status: string;
  dueDate?: string | null;
  issuedAt?: string | null;
  paidAt?: string | null;
  createdAt: string;
  createdBy: string;
  voidedAt?: string | null;
  voidedReason?: string | null;
  cgvVersion?: string | null;
  vatMention?: string | null;
  overdue: boolean;
  payments?: BillingPaymentView[] | null;
}

export interface BillingCreditNoteView {
  id: string;
  number: string;
  invoiceId: string;
  invoiceNumber: string;
  customerId: string;
  customerName: string;
  editionCode?: string | null;
  currency: string;
  subtotalMinor: number;
  taxRateBp: number;
  taxMinor: number;
  totalMinor: number;
  reason: string;
  issuedAt: string;
  issuedBy: string;
}

export interface BillingCreditNotesPage {
  items: BillingCreditNoteView[];
  nextCursor?: string | null;
}

export interface BillingReminderView {
  id: string;
  invoiceId: string;
  invoiceNumber: string;
  level: number;
  trigger: string;
  reason: string;
  createdAt: string;
  createdBy?: string | null;
}

export interface BillingPlansPage {
  items: BillingPlanView[];
  nextCursor?: string | null;
}

export interface BillingSubscriptionsPage {
  items: BillingSubscriptionView[];
  nextCursor?: string | null;
}

export interface BillingInvoicesPage {
  items: BillingInvoiceView[];
  nextCursor?: string | null;
}

export interface SupervisionThresholds {
  staleAfterSeconds: number;
  offlineAfterSeconds: number;
  commandExpiringSeconds: number;
}

export interface SupervisionConnectionSummary {
  total: number;
  active: number;
  revoked: number;
  byState: Record<string, number>;
  byHealth: Record<string, number>;
}

export interface SupervisionDailyActivity {
  day: string;
  issued: number;
  succeeded: number;
  failed: number;
  expired: number;
  cancelled: number;
}

export interface SupervisionCommandSummary {
  total: number;
  open: number;
  byStatus: Record<string, number>;
  completed: number;
  failureRatePercent?: number | null;
  last24h: Record<string, number>;
  averageDeliverySeconds?: number | null;
  averageCompletionSeconds?: number | null;
  daily: SupervisionDailyActivity[];
}

export interface SupervisionOperationSummary {
  total: number;
  last24h: number;
  byRiskLevel: Record<string, number>;
  byType: Record<string, number>;
}

export interface SupervisionAlert {
  code: string;
  severity: string;
  subjectType: string;
  subjectId: string;
  subjectLabel: string;
  observedAt?: string | null;
}

export interface SupervisionOverview {
  generatedAt: string;
  edition?: string | null;
  thresholds: SupervisionThresholds;
  connections: SupervisionConnectionSummary;
  commands: SupervisionCommandSummary;
  operations: SupervisionOperationSummary;
  alerts: SupervisionAlert[];
}

export interface SupervisionConnection {
  installationId: string;
  instanceId: string;
  instanceName: string;
  customerName: string;
  editionCode: string;
  installationStatus: string;
  state: string;
  health: string;
  appVersion?: string | null;
  clockSkewMs?: number | null;
  enrolledAt: string;
  lastSeenAt?: string | null;
  lastContactAt?: string | null;
  ageSeconds?: number | null;
  telemetryReceivedAt?: string | null;
  registryReceivedAt?: string | null;
}

export interface SupervisionConnectionsPage {
  generatedAt: string;
  edition?: string | null;
  thresholds: SupervisionThresholds;
  items: SupervisionConnection[];
  nextCursor?: string | null;
}

export interface SupervisionOperation {
  id: string;
  operationType: string;
  targetType: string;
  targetId: string;
  requestedBy: string;
  requestedAt: string;
  reason?: string | null;
  riskLevel: string;
  approvalState: string;
  executionState: string;
  resultReference?: string | null;
  correlationId?: string | null;
  completedAt?: string | null;
  editionCode?: string | null;
  durationMs?: number | null;
}

export interface SupervisionOperationsPage {
  generatedAt: string;
  edition?: string | null;
  items: SupervisionOperation[];
  nextCursor?: string | null;
}

export interface SloWindowView {
  key: string;
  from: string;
  to: string;
  hours: number;
  stepSeconds: number;
}

export interface SloTargetsView {
  availabilityPercent: number;
  loginP95Ms: number;
  heartbeatP95Ms: number;
  licenseP95Ms: number;
  errorBudgetMinutes28d: number;
  backupMaxAgeHours: number;
  restoreMaxAgeDays: number;
}

export interface SloAvailabilityView {
  samples: number;
  errors: number;
  availabilityPercent?: number | null;
  errorBudgetRemainingPercent?: number | null;
  status: string;
  targetPercent: number;
}

export interface SloLatencyView {
  endpoint: string;
  method: string;
  path: string;
  targetP95Ms: number;
  p50Ms?: number | null;
  p95Ms?: number | null;
  p99Ms?: number | null;
  maxMs: number;
  requests: number;
  errors: number;
  errorRatePercent: number;
  status: string;
}

export interface SloSeriesPoint {
  at: string;
  availabilityPercent?: number | null;
  loginP95Ms?: number | null;
  heartbeatP95Ms?: number | null;
  licenseP95Ms?: number | null;
  healthRequests?: number | null;
  healthErrors?: number | null;
}

export interface SloBackupStatus {
  configured: boolean;
  status: string;
  lastBackupAt?: string | null;
  ageHours?: number | null;
  file?: string | null;
  schemaVersion?: number | null;
  maxAgeHours: number;
}

export interface SloRestoreStatus {
  configured: boolean;
  status: string;
  lastRestoreAt?: string | null;
  ageDays?: number | null;
  durationSeconds?: number | null;
  file?: string | null;
  maxAgeDays: number;
  maxDurationSeconds: number;
}

export interface PraPlan {
  rpoHours: number;
  rtoSeconds: number;
  restoreMaxAgeDays: number;
}

export interface PraCheck {
  key: string;
  status: string;
  message: string;
}

export interface PraBackupRun {
  runId: string;
  startedAt: string;
  finishedAt?: string | null;
  status: string;
  exitCode?: number | null;
  errorCode?: string | null;
  archiveFile?: string | null;
  sha256?: string | null;
  sizeBytes?: number | null;
  schemaVersion?: number | null;
  auditHeadSequence?: number | null;
  durationMs?: number | null;
  checksumVerified?: boolean | null;
  retainedArchives?: number | null;
  prunedArchives?: number | null;
}

export interface PraStatus {
  generatedAt: string;
  configured: boolean;
  state: string;
  plan: PraPlan;
  backup: SloBackupStatus;
  restore: SloRestoreStatus;
  lastRun?: PraBackupRun | null;
  recentRuns: PraBackupRun[];
  checks: PraCheck[];
}

export interface ExternalProbe {
  runId: string;
  probeId: string;
  checkedAt: string;
  finishedAt?: string | null;
  status: string;
  httpStatus?: number | null;
  latencyMs?: number | null;
  errorCode?: string | null;
  target?: string | null;
  heartbeatStatus?: string | null;
}

export interface ExternalSupervisionStatus {
  generatedAt: string;
  configured: boolean;
  state: string;
  maxAgeSeconds: number;
  loadedProbes: number;
  latest?: ExternalProbe | null;
  recent: ExternalProbe[];
  probes24h: number;
  up24h: number;
  down24h: number;
  availabilityPercent24h?: number | null;
  consecutiveFailures: number;
  stale: boolean;
}

export interface RuntimeClientPolicy {
  version: number;
  keyAlgorithm: string;
  keyProtection: {
    requirement: string;
    acceptedProviders: string[];
    softwareFallbackAllowed: boolean;
  };
  cache: {
    version: number;
    atomic: boolean;
    fileMode: string;
    directoryMode: string;
    plaintextSecretsAllowed: boolean;
  };
  enrollment: {
    tokenSingleUse: boolean;
    requiresMachineFingerprint: boolean;
    publicKeyOnly: boolean;
    tokenTransport: string;
  };
}

export interface SloAlert {
  code: string;
  severity: string;
  subjectType: string;
  subjectId: string;
  subjectLabel: string;
  observedAt?: string | null;
  message: string;
}

export interface SloOverview {
  generatedAt: string;
  window: SloWindowView;
  targets: SloTargetsView;
  availability: SloAvailabilityView;
  latencies: SloLatencyView[];
  series: SloSeriesPoint[];
  backup: SloBackupStatus;
  restore: SloRestoreStatus;
  alerts: SloAlert[];
}

export interface AuditEvent {
  sequence: number;
  id: string;
  occurredAt: string;
  actorType: string;
  actorId?: string | null;
  action: string;
  targetType?: string | null;
  targetId?: string | null;
  metadata: Record<string, unknown>;
  correlationId: string;
  hash: string;
}

export interface AuditFilters {
  targetType?: string | null;
  targetId?: string | null;
  action?: string | null;
}

export interface Page<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface SecureOptions {
  stepUp?: string;
  idempotencyKey?: string;
}

export interface OperatorAdminView {
  id: string;
  email: string;
  displayName: string;
  roles: string[];
  status: 'ACTIVE' | 'DISABLED';
  mustChangePassword: boolean;
  createdAt: string;
  passwordChangedAt?: string | null;
  disabledAt?: string | null;
  disabledReason?: string | null;
  activeSessions: number;
}

export interface OperatorCreatedView {
  operator: OperatorAdminView;
  totpSecret?: string | null;
  totpUri?: string | null;
  recoveryCodes: string[];
}

export interface OperatorTotpResetView {
  operator: OperatorAdminView;
  totpSecret?: string | null;
  totpUri?: string | null;
  recoveryCodes: string[];
}

export interface SessionsRevokedView {
  operatorId: string;
  revokedSessions: number;
}

export interface SessionRevokedView {
  operatorId: string;
  sessionId: string;
}

export interface OperatorSessionView {
  sessionId: string;
  createdAt: string;
  expiresAt: string;
  ipAddress?: string | null;
  userAgent?: string | null;
  current: boolean;
}

export interface ApprovalPending {
  operationId: string;
  operationType: string;
  approvalState: 'PENDING_APPROVAL';
  expiresAt: string;
}

export interface ApprovalView {
  operationId: string;
  operationType: string;
  targetType: string;
  targetId?: string | null;
  requestedBy: string;
  requestedAt: string;
  reason: string;
  riskLevel: string;
  approvalState: string;
  executionState: string;
  expiresAt: string;
  decidedBy?: string | null;
  decidedAt?: string | null;
  decisionReason?: string | null;
  payloadSummary?: Record<string, unknown> | null;
}

export interface ApprovalPage {
  items: ApprovalView[];
  nextCursor?: string | null;
}

export function isApprovalPending(value: unknown): value is ApprovalPending {
  return typeof value === 'object' && value !== null && 'approvalState' in value && 'operationId' in value
    && (value as { approvalState?: unknown }).approvalState === 'PENDING_APPROVAL'
    && !('requestedAt' in value);
}

export interface PublicKeyHistoryItem {
  keyId: string;
  algorithm: string;
  publicKey: string;
  status: 'ACTIVE' | 'RETIRED';
  createdAt: string;
  retiredAt?: string | null;
  overlapUntil?: string | null;
}

export interface SigningKeyRotationView {
  newKeyId: string;
  algorithm: string;
  publicKey: string;
  status: string;
  createdAt: string;
  previousKeyId?: string | null;
  overlapUntil?: string | null;
}

export interface SigningKeyRotationStatus {
  generatedAt: string;
  activeKey: {
    keyId: string;
    createdAt: string;
    ageSeconds: number;
    expiresAt: string;
    expiresInSeconds: number;
    state: 'OK' | 'EXPIRING' | 'EXPIRED';
  };
  maxAgeSeconds: number;
  expiryWarningWindowSeconds: number;
  rotationOverlapSeconds: number;
  overlap?: {
    previousKeyId: string;
    retiredAt: string;
    overlapUntil: string;
    active: boolean;
  } | null;
}

export interface SecretVaultSecretView {
  name: string;
  provider: 'FILE' | 'ENV' | 'LITERAL';
  opaque: boolean;
  present: boolean;
  writable: boolean;
  fingerprint?: string | null;
  previousConfigured: boolean;
}

export interface SecretVaultStatus {
  generatedAt: string;
  requireOpaque: boolean;
  secrets: SecretVaultSecretView[];
}

export interface SecretRotationView {
  name: string;
  provider: string;
  previousFingerprint: string;
  newFingerprint: string;
  operationId: string;
  replayed: boolean;
}

export interface RetentionTargetStatus {
  key: string;
  table: string;
  retentionSeconds: number;
  eligibleRows: number;
}

export interface RetentionLastRun {
  occurredAt: string;
  actorType: string;
  actorId?: string | null;
  metadata: Record<string, unknown>;
}

export interface RetentionStatus {
  generatedAt: string;
  enabled: boolean;
  purgeIntervalSeconds: number;
  batchSize: number;
  targets: RetentionTargetStatus[];
  lastRun?: RetentionLastRun | null;
}

export interface RetentionPurgeResult {
  purgedAt: string;
  counts: Record<string, number>;
  total: number;
}

export interface AuditAnchorView {
  sequence: number;
  anchorId: string;
  createdAt: string;
  headSequence: number;
  headHash: string;
  eventCount: number;
  prevAnchorHash: string;
  anchorHash: string;
  keyId: string;
  signature: string;
  trigger: 'MANUAL' | 'SCHEDULED';
  actorId?: string | null;
  reason?: string | null;
}

export interface AuditAnchorWitnessStatus {
  enabled: boolean;
  configured: boolean;
  lastWriteAt?: string | null;
  lastError?: string | null;
}

export interface AuditAnchorsPage {
  generatedAt: string;
  state: 'FRESH' | 'STALE' | 'NONE';
  maxAgeSeconds: number;
  total: number;
  headSequence: number;
  headHash: string;
  witness: AuditAnchorWitnessStatus;
  lastAnchor?: AuditAnchorView | null;
  items: AuditAnchorView[];
  nextCursor?: string | null;
}

@Injectable({ providedIn: 'root' })
export class ControlApi {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);

  private post<T>(path: string, body: unknown, opts: SecureOptions = {}): Observable<T> {
    const headers: Record<string, string> = { 'X-CSRF-Token': this.auth.csrfTokenValue() };
    if (opts.stepUp) {
      headers['X-Step-Up-Code'] = opts.stepUp;
    }
    if (opts.idempotencyKey) {
      headers['Idempotency-Key'] = opts.idempotencyKey;
    }
    return this.http.post<T>(BASE + path, body, { headers });
  }

  private get<T>(path: string, params: Record<string, string | number | null | undefined> = {}): Observable<T> {
    let httpParams = new HttpParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== null && value !== undefined && value !== '') {
        httpParams = httpParams.set(key, String(value));
      }
    }
    return this.http.get<T>(BASE + path, { params: httpParams });
  }

  listEditions(): Observable<Edition[]> {
    return this.get<Edition[]>('/editions');
  }

  createEdition(
    body: { code: string; label: string; description?: string; reason: string },
    stepUp: string,
  ): Observable<Edition> {
    return this.post<Edition>('/editions', body, { stepUp });
  }

  retireEdition(code: string, reason: string, stepUp: string): Observable<Edition> {
    return this.post<Edition>(`/editions/${encodeURIComponent(code)}/retire`, { reason }, { stepUp });
  }

  listCustomers(limit = 100): Observable<Page<Customer>> {
    return this.get<Page<Customer>>('/customers', { limit });
  }

  getCustomer(id: string): Observable<Customer> {
    return this.get<Customer>(`/customers/${id}`);
  }

  createCustomer(
    body: { name: string; contactEmail?: string; tenantName?: string; reason: string },
    stepUp: string,
  ): Observable<Customer> {
    return this.post<Customer>('/customers', body, { stepUp });
  }

  addTenant(customerId: string, body: { name: string; reason: string }, stepUp: string): Observable<TenantView> {
    return this.post<TenantView>(`/customers/${customerId}/tenants`, body, { stepUp });
  }

  updateCustomerStatus(
    customerId: string,
    body: { status: 'ACTIVE' | 'DISABLED'; reason: string },
    stepUp: string,
  ): Observable<Customer> {
    return this.post<Customer>(`/customers/${customerId}/status`, body, { stepUp });
  }

  listInstances(edition: string | null, cursor?: string | null, limit = 50): Observable<Page<InstanceView>> {
    return this.get<Page<InstanceView>>('/instances', { edition, cursor, limit });
  }

  getInstance(id: string): Observable<InstanceView> {
    return this.get<InstanceView>(`/instances/${id}`);
  }

  createInstance(
    body: {
      customerId: string;
      tenantId?: string | null;
      name: string;
      editionCode: string;
      environment?: string;
      reason: string;
    },
    stepUp: string,
  ): Observable<InstanceView> {
    return this.post<InstanceView>('/instances', body, { stepUp });
  }

  updateInstanceStatus(
    instanceId: string,
    body: { status: 'ACTIVE' | 'DISABLED'; reason: string },
    stepUp: string,
  ): Observable<InstanceView> {
    return this.post<InstanceView>(`/instances/${instanceId}/status`, body, { stepUp });
  }

  issueToken(instanceId: string, reason: string, stepUp: string): Observable<IssuedTokenView> {
    return this.post<IssuedTokenView>(`/instances/${instanceId}/enrollment-tokens`, { reason }, { stepUp });
  }

  revokeToken(instanceId: string, tokenId: string, reason: string, stepUp: string): Observable<TokenView> {
    return this.post<TokenView>(
      `/instances/${instanceId}/enrollment-tokens/${tokenId}/revoke`,
      { reason },
      { stepUp },
    );
  }

  revokeInstallation(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<InstallationView> {
    return this.post<InstallationView>(`/installations/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  rotateInstallationKey(
    id: string,
    body: { publicKey: string; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<InstallationView> {
    return this.post<InstallationView>(`/installations/${id}/rotate-key`, body, { stepUp, idempotencyKey });
  }

  agentCertificates(installationId: string): Observable<AgentCertificateView[]> {
    return this.get<AgentCertificateView[]>(`/installations/${installationId}/agent-certificates`);
  }

  revokeAgentCertificate(
    installationId: string,
    certificateId: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<AgentCertificateView> {
    return this.post<AgentCertificateView>(
      `/installations/${installationId}/agent-certificates/${certificateId}/revoke`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  bootstrapDiagnostics(installationId: string): Observable<BootstrapDiagnostics> {
    return this.get<BootstrapDiagnostics>(`/installations/${installationId}/bootstrap-diagnostics`);
  }

  bootstrapReportCsv(edition?: string | null): Observable<string> {
    let params = new HttpParams();
    if (edition) {
      params = params.set('edition', edition);
    }
    return this.http.get(BASE + '/bootstrap-report', { params, responseType: 'text' });
  }

  listLicenses(edition: string | null, cursor?: string | null, limit = 50): Observable<Page<LicenseView>> {
    return this.get<Page<LicenseView>>('/licenses', { edition, cursor, limit });
  }

  getLicense(id: string): Observable<LicenseView> {
    return this.get<LicenseView>(`/licenses/${id}`);
  }

  issueLicense(
    body: { instanceId: string; plan: string; expiresAt: string; graceDays: number; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<LicenseView> {
    return this.post<LicenseView>('/licenses', body, { stepUp, idempotencyKey });
  }

  revokeLicense(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<LicenseView> {
    return this.post<LicenseView>(`/licenses/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  listEntitlements(
    edition: string | null,
    instanceId?: string | null,
    cursor?: string | null,
    limit = 50,
  ): Observable<Page<EntitlementView>> {
    return this.get<Page<EntitlementView>>('/entitlements', { edition, instanceId, cursor, limit });
  }

  getEntitlement(id: string): Observable<EntitlementView> {
    return this.get<EntitlementView>(`/entitlements/${id}`);
  }

  assignEntitlement(
    body: {
      instanceId: string;
      modules: string[];
      limits: Record<string, number>;
      effectiveFrom?: string;
      expiresAt: string;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<EntitlementView> {
    return this.post<EntitlementView>('/entitlements', body, { stepUp, idempotencyKey });
  }

  revokeEntitlement(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<EntitlementView> {
    return this.post<EntitlementView>(`/entitlements/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  getInstanceTelemetry(instanceId: string): Observable<InstanceTelemetryView> {
    return this.get<InstanceTelemetryView>(`/instances/${instanceId}/telemetry`);
  }

  listCommands(
    edition: string | null,
    filters: { instanceId?: string | null; installationId?: string | null; status?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<Page<CommandView>> {
    return this.get<Page<CommandView>>('/commands', {
      edition,
      instanceId: filters.instanceId ?? null,
      installationId: filters.installationId ?? null,
      status: filters.status ?? null,
      cursor,
      limit,
    });
  }

  getCommand(id: string): Observable<CommandView> {
    return this.get<CommandView>(`/commands/${id}`);
  }

  issueCommand(
    body: {
      installationId: string;
      commandType: string;
      parameters?: Record<string, unknown>;
      expiresAt?: string;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<CommandView> {
    return this.post<CommandView>('/commands', body, { stepUp, idempotencyKey });
  }

  cancelCommand(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<CommandView> {
    return this.post<CommandView>(`/commands/${id}/cancel`, { reason }, { stepUp, idempotencyKey });
  }

  listAudit(cursor?: string | null, limit = 50, filters: AuditFilters = {}): Observable<Page<AuditEvent>> {
    return this.get<Page<AuditEvent>>('/audit', {
      cursor,
      limit,
      targetType: filters.targetType ?? null,
      targetId: filters.targetId ?? null,
      action: filters.action ?? null,
    });
  }

  listRegistryComponents(
    edition: string | null,
    filters: { instanceId?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<RegistryComponentsView> {
    return this.get<RegistryComponentsView>('/registry/components', {
      edition,
      instanceId: filters.instanceId ?? null,
      cursor,
      limit,
    });
  }

  getInstanceRegistry(instanceId: string): Observable<InstanceRegistryView> {
    return this.get<InstanceRegistryView>(`/instances/${instanceId}/registry`);
  }

  setComponentLifecycle(
    key: string,
    body: { lifecycle: string; note?: string; reason: string },
    stepUp: string,
  ): Observable<ComponentGovernanceView> {
    return this.post<ComponentGovernanceView>(
      `/registry/components/${encodeURIComponent(key)}/lifecycle`,
      body,
      { stepUp },
    );
  }

  listReleases(
    edition: string | null,
    filters: { version?: string | null; channel?: string | null; status?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<Page<ReleaseView>> {
    return this.get<Page<ReleaseView>>('/releases', {
      edition,
      version: filters.version ?? null,
      channel: filters.channel ?? null,
      status: filters.status ?? null,
      cursor,
      limit,
    });
  }

  getRelease(id: string): Observable<ReleaseView> {
    return this.get<ReleaseView>(`/releases/${id}`);
  }

  publishRelease(
    body: {
      editionCode?: string;
      version: string;
      channel?: string;
      minSupportedVersion?: string;
      notes?: string;
      artifacts: {
        name: string;
        sha256: string;
        platform?: string;
        url?: string;
      }[];
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<ReleaseView> {
    return this.post<ReleaseView>('/releases', body, { stepUp, idempotencyKey });
  }

  revokeRelease(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<ReleaseView> {
    return this.post<ReleaseView>(`/releases/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  getSloOverview(window: string): Observable<SloOverview> {
    return this.get<SloOverview>('/slo/overview', { window });
  }

  praStatus(): Observable<PraStatus> {
    return this.get<PraStatus>('/pra/status');
  }

  externalSupervisionStatus(): Observable<ExternalSupervisionStatus> {
    return this.get<ExternalSupervisionStatus>('/external-supervision/status');
  }

  runtimeClientPolicy(): Observable<RuntimeClientPolicy> {
    return this.get<RuntimeClientPolicy>('/runtime-client/policy');
  }

  getSupervisionOverview(edition: string | null): Observable<SupervisionOverview> {
    return this.get<SupervisionOverview>('/supervision/overview', { edition });
  }

  listSupervisionConnections(
    edition: string | null,
    filters: { state?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<SupervisionConnectionsPage> {
    return this.get<SupervisionConnectionsPage>('/supervision/connections', {
      edition,
      state: filters.state ?? null,
      cursor,
      limit,
    });
  }

  listSupervisionOperations(
    edition: string | null,
    filters: { type?: string | null; riskLevel?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<SupervisionOperationsPage> {
    return this.get<SupervisionOperationsPage>('/supervision/operations', {
      edition,
      type: filters.type ?? null,
      riskLevel: filters.riskLevel ?? null,
      cursor,
      limit,
    });
  }

  getBillingOverview(edition: string | null): Observable<BillingOverview> {
    return this.get<BillingOverview>('/billing/overview', { edition });
  }

  listBillingPlans(
    edition: string | null,
    filters: { status?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<BillingPlansPage> {
    return this.get<BillingPlansPage>('/billing/plans', {
      edition,
      status: filters.status ?? null,
      cursor,
      limit,
    });
  }

  createBillingPlan(
    body: {
      code: string;
      name: string;
      editionCode?: string | null;
      currency: string;
      interval: string;
      unitAmountMinor: number;
      taxRateBp: number;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingPlanView> {
    return this.post<BillingPlanView>('/billing/plans', body, { stepUp, idempotencyKey });
  }

  retireBillingPlan(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<BillingPlanView> {
    return this.post<BillingPlanView>(`/billing/plans/${id}/retire`, { reason }, { stepUp, idempotencyKey });
  }

  listBillingSubscriptions(
    edition: string | null,
    filters: { customerId?: string | null; status?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<BillingSubscriptionsPage> {
    return this.get<BillingSubscriptionsPage>('/billing/subscriptions', {
      edition,
      customerId: filters.customerId ?? null,
      status: filters.status ?? null,
      cursor,
      limit,
    });
  }

  createBillingSubscription(
    body: { customerId: string; planId: string; quantity: number; startsOn?: string | null; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingSubscriptionView> {
    return this.post<BillingSubscriptionView>('/billing/subscriptions', body, { stepUp, idempotencyKey });
  }

  endBillingSubscription(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingSubscriptionView> {
    return this.post<BillingSubscriptionView>(
      `/billing/subscriptions/${id}/end`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  listBillingInvoices(
    edition: string | null,
    filters: { customerId?: string | null; status?: string | null; overdue?: boolean | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<BillingInvoicesPage> {
    return this.get<BillingInvoicesPage>('/billing/invoices', {
      edition,
      customerId: filters.customerId ?? null,
      status: filters.status ?? null,
      overdue: filters.overdue === null || filters.overdue === undefined ? null : String(filters.overdue),
      cursor,
      limit,
    });
  }

  getBillingInvoice(id: string): Observable<BillingInvoiceView> {
    return this.get<BillingInvoiceView>(`/billing/invoices/${id}`);
  }

  createBillingInvoice(
    body: { subscriptionId: string; periodStart: string; periodEnd: string; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingInvoiceView> {
    return this.post<BillingInvoiceView>('/billing/invoices', body, { stepUp, idempotencyKey });
  }

  issueBillingInvoice(
    id: string,
    body: { dueDate?: string | null; cgvVersion?: string | null; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingInvoiceView> {
    return this.post<BillingInvoiceView>(`/billing/invoices/${id}/issue`, body, { stepUp, idempotencyKey });
  }

  voidBillingInvoice(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<BillingInvoiceView> {
    return this.post<BillingInvoiceView>(`/billing/invoices/${id}/void`, { reason }, { stepUp, idempotencyKey });
  }

  recordBillingPayment(
    id: string,
    body: {
      amountMinor: number;
      method: string;
      reference?: string | null;
      receivedOn?: string | null;
      note?: string | null;
      currency?: string | null;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingInvoiceView> {
    return this.post<BillingInvoiceView>(`/billing/invoices/${id}/payments`, body, { stepUp, idempotencyKey });
  }

  issueBillingCreditNote(
    invoiceId: string,
    body: { subtotalMinor: number; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingCreditNoteView> {
    return this.post<BillingCreditNoteView>(`/billing/invoices/${invoiceId}/credit-notes`, body, {
      stepUp,
      idempotencyKey,
    });
  }

  listBillingCreditNotes(
    filters: { edition?: string | null; invoiceId?: string | null; customerId?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<BillingCreditNotesPage> {
    return this.get<BillingCreditNotesPage>('/billing/credit-notes', {
      edition: filters.edition ?? null,
      invoiceId: filters.invoiceId ?? null,
      customerId: filters.customerId ?? null,
      cursor,
      limit,
    });
  }

  getBillingCreditNote(id: string): Observable<BillingCreditNoteView> {
    return this.get<BillingCreditNoteView>(`/billing/credit-notes/${id}`);
  }

  sendBillingReminder(
    invoiceId: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<BillingReminderView> {
    return this.post<BillingReminderView>(
      `/billing/invoices/${invoiceId}/reminders`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  listBillingReminders(invoiceId: string): Observable<BillingReminderView[]> {
    return this.get<BillingReminderView[]>(`/billing/invoices/${invoiceId}/reminders`);
  }

  exportBillingAccounting(from: string, to: string, currency?: string | null): Observable<string> {
    let params = new HttpParams().set('from', from).set('to', to);
    if (currency) {
      params = params.set('currency', currency);
    }
    return this.http.get(BASE + '/billing/accounting-export', { params, responseType: 'text' });
  }

  listOperators(): Observable<OperatorAdminView[]> {
    return this.get<OperatorAdminView[]>('/operators');
  }

  createOperator(
    body: {
      email: string;
      displayName: string;
      roles: string[];
      temporaryPassword: string;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorCreatedView | ApprovalPending> {
    return this.post<OperatorCreatedView | ApprovalPending>('/operators', body, { stepUp, idempotencyKey });
  }

  disableOperator(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorAdminView | ApprovalPending> {
    return this.post<OperatorAdminView | ApprovalPending>(`/operators/${id}/disable`, { reason }, { stepUp, idempotencyKey });
  }

  enableOperator(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorAdminView | ApprovalPending> {
    return this.post<OperatorAdminView | ApprovalPending>(`/operators/${id}/enable`, { reason }, { stepUp, idempotencyKey });
  }

  resetOperatorPassword(
    id: string,
    newPassword: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorAdminView | ApprovalPending> {
    return this.post<OperatorAdminView | ApprovalPending>(
      `/operators/${id}/reset-password`,
      { newPassword, reason },
      { stepUp, idempotencyKey },
    );
  }

  resetOperatorTotp(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorTotpResetView | ApprovalPending> {
    return this.post<OperatorTotpResetView | ApprovalPending>(
      `/operators/${id}/reset-totp`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  revokeOperatorSessions(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SessionsRevokedView | ApprovalPending> {
    return this.post<SessionsRevokedView | ApprovalPending>(
      `/operators/${id}/revoke-sessions`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  changeOperatorRoles(
    id: string,
    roles: string[],
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<OperatorAdminView | ApprovalPending> {
    return this.post<OperatorAdminView | ApprovalPending>(
      `/operators/${id}/roles`,
      { roles, reason },
      { stepUp, idempotencyKey },
    );
  }

  listOperatorSessions(id: string): Observable<OperatorSessionView[]> {
    return this.get<OperatorSessionView[]>(`/operators/${id}/sessions`);
  }

  revokeOperatorSession(
    id: string,
    sessionId: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SessionRevokedView> {
    return this.post<SessionRevokedView>(
      `/operators/${id}/sessions/${sessionId}/revoke`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  listApprovals(state: string | null, cursor?: string | null, limit = 25): Observable<ApprovalPage> {
    return this.get<ApprovalPage>('/approvals', { state, cursor, limit });
  }

  getApproval(operationId: string): Observable<ApprovalView> {
    return this.get<ApprovalView>(`/approvals/${operationId}`);
  }

  approveOperation(
    operationId: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<ApprovalView> {
    return this.post<ApprovalView>(`/approvals/${operationId}/approve`, { reason }, { stepUp, idempotencyKey });
  }

  rejectOperation(
    operationId: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<ApprovalView> {
    return this.post<ApprovalView>(`/approvals/${operationId}/reject`, { reason }, { stepUp, idempotencyKey });
  }

  cancelApproval(operationId: string, idempotencyKey: string): Observable<ApprovalView> {
    return this.post<ApprovalView>(`/approvals/${operationId}/cancel`, {}, { idempotencyKey });
  }

  listSigningKeys(): Observable<PublicKeyHistoryItem[]> {
    return this.get<PublicKeyHistoryItem[]>('/signing-keys');
  }

  signingKeyRotationStatus(): Observable<SigningKeyRotationStatus> {
    return this.get<SigningKeyRotationStatus>('/signing-keys/rotation-status');
  }

  rotateSigningKey(
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SigningKeyRotationView | ApprovalPending> {
    return this.post<SigningKeyRotationView | ApprovalPending>('/signing-keys/rotate', { reason }, { stepUp, idempotencyKey });
  }

  secretVaultStatus(): Observable<SecretVaultStatus> {
    return this.get<SecretVaultStatus>('/secret-vault/status');
  }

  rotateSecretVaultSecret(
    name: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SecretRotationView> {
    return this.post<SecretRotationView>(
      `/secret-vault/secrets/${encodeURIComponent(name)}/rotate`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  retentionStatus(): Observable<RetentionStatus> {
    return this.get<RetentionStatus>('/retention/status');
  }

  purgeRetention(reason: string, stepUp: string, idempotencyKey: string): Observable<RetentionPurgeResult> {
    return this.post<RetentionPurgeResult>('/retention/purge', { reason }, { stepUp, idempotencyKey });
  }

  auditExportCsv(filters: AuditFilters = {}): Observable<string> {
    let params = new HttpParams();
    if (filters.targetType) {
      params = params.set('targetType', filters.targetType);
    }
    if (filters.targetId) {
      params = params.set('targetId', filters.targetId);
    }
    if (filters.action) {
      params = params.set('action', filters.action);
    }
    return this.http.get(BASE + '/audit/export', { params, responseType: 'text' });
  }

  listAuditAnchors(limit = 25, before?: string | null): Observable<AuditAnchorsPage> {
    return this.get<AuditAnchorsPage>('/audit/anchors', { limit, before });
  }

  sealAuditAnchor(reason: string, stepUp: string, idempotencyKey: string): Observable<AuditAnchorView> {
    return this.post<AuditAnchorView>('/audit/anchors', { reason }, { stepUp, idempotencyKey });
  }

  auditAnchorsExport(): Observable<string> {
    return this.http.get(BASE + '/audit/anchors/export', { responseType: 'text' });
  }

  listMarketplacePublishers(cursor?: string | null): Observable<MarketplacePage<MarketplacePublisher>> {
    return this.get<MarketplacePage<MarketplacePublisher>>('/marketplace/publishers', { cursor, limit: 100 });
  }

  createMarketplacePublisher(
    body: { code: string; name: string; kind: string; contactEmail?: string | null; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplacePublisher> {
    return this.post<MarketplacePublisher>('/marketplace/publishers', body, { stepUp, idempotencyKey });
  }

  suspendMarketplacePublisher(id: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplacePublisher>(`/marketplace/publishers/${id}/suspend`, { reason }, { stepUp, idempotencyKey });
  }

  activateMarketplacePublisher(id: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplacePublisher>(`/marketplace/publishers/${id}/activate`, { reason }, { stepUp, idempotencyKey });
  }

  listMarketplaceListings(
    filters: { category?: string | null; status?: string | null; publisherId?: string | null; edition?: string | null } = {},
    cursor?: string | null,
  ): Observable<MarketplacePage<MarketplaceListing>> {
    return this.get<MarketplacePage<MarketplaceListing>>('/marketplace/listings', {
      category: filters.category ?? null,
      status: filters.status ?? null,
      publisherId: filters.publisherId ?? null,
      edition: filters.edition ?? null,
      cursor,
      limit: 100,
    });
  }

  createMarketplaceListing(
    body: {
      publisherId: string;
      code: string;
      name: string;
      category: string;
      summary: string;
      editionCode?: string | null;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplaceListing> {
    return this.post<MarketplaceListing>('/marketplace/listings', body, { stepUp, idempotencyKey });
  }

  withdrawMarketplaceListing(id: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplaceListing>(`/marketplace/listings/${id}/withdraw`, { reason }, { stepUp, idempotencyKey });
  }

  listMarketplaceVersions(listingId: string): Observable<MarketplaceVersionItem[]> {
    return this.get<MarketplaceVersionItem[]>(`/marketplace/listings/${listingId}/versions`);
  }

  addMarketplaceVersion(
    listingId: string,
    body: {
      version: string;
      minAppVersion: string;
      maxAppVersion?: string | null;
      artifactName: string;
      artifactSha256: string;
      artifactSizeBytes?: number | null;
      releaseNotes?: string | null;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplaceVersionItem> {
    return this.post<MarketplaceVersionItem>(`/marketplace/listings/${listingId}/versions`, body, {
      stepUp,
      idempotencyKey,
    });
  }

  reviewMarketplaceVersion(
    versionId: string,
    result: string,
    note: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplaceVersionItem> {
    return this.post<MarketplaceVersionItem>(
      `/marketplace/versions/${versionId}/security-review`,
      { result, note, reason },
      { stepUp, idempotencyKey },
    );
  }

  certifyMarketplaceVersion(
    versionId: string,
    decision: string,
    note: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplaceVersionItem> {
    return this.post<MarketplaceVersionItem>(
      `/marketplace/versions/${versionId}/certification`,
      { decision, note, reason },
      { stepUp, idempotencyKey },
    );
  }

  publishMarketplaceVersion(versionId: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplaceVersionItem>(
      `/marketplace/versions/${versionId}/publish`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  withdrawMarketplaceVersion(versionId: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplaceVersionItem>(
      `/marketplace/versions/${versionId}/withdraw`,
      { reason },
      { stepUp, idempotencyKey },
    );
  }

  listMarketplaceCatalog(
    filters: { edition?: string | null; category?: string | null; publisherId?: string | null } = {},
    cursor?: string | null,
  ): Observable<MarketplacePage<MarketplaceCatalogItem>> {
    return this.get<MarketplacePage<MarketplaceCatalogItem>>('/marketplace/catalog', {
      edition: filters.edition ?? null,
      category: filters.category ?? null,
      publisherId: filters.publisherId ?? null,
      cursor,
      limit: 100,
    });
  }

  listMarketplaceGrants(
    filters: { customerId?: string | null; listingId?: string | null; status?: string | null } = {},
    cursor?: string | null,
  ): Observable<MarketplacePage<MarketplaceGrant>> {
    return this.get<MarketplacePage<MarketplaceGrant>>('/marketplace/grants', {
      customerId: filters.customerId ?? null,
      listingId: filters.listingId ?? null,
      status: filters.status ?? null,
      cursor,
      limit: 100,
    });
  }

  createMarketplaceGrant(
    body: {
      listingId: string;
      customerId: string;
      instanceId?: string | null;
      planId?: string | null;
      expiresAt?: string | null;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<MarketplaceGrant> {
    return this.post<MarketplaceGrant>('/marketplace/grants', body, { stepUp, idempotencyKey });
  }

  revokeMarketplaceGrant(id: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<MarketplaceGrant>(`/marketplace/grants/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  getSupportOverview(): Observable<SupportOverview> {
    return this.get<SupportOverview>('/support/overview');
  }

  listSupportTickets(
    filters: { status?: string | null; priority?: string | null; customerId?: string | null; instanceId?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<SupportPage<SupportTicket>> {
    return this.get<SupportPage<SupportTicket>>('/support/tickets', {
      status: filters.status ?? null,
      priority: filters.priority ?? null,
      customerId: filters.customerId ?? null,
      instanceId: filters.instanceId ?? null,
      cursor,
      limit,
    });
  }

  listSupportIncidents(cursor?: string | null, limit = 50): Observable<SupportPage<SupportTicket>> {
    return this.get<SupportPage<SupportTicket>>('/support/incidents', { cursor, limit });
  }

  getSupportTicket(id: string): Observable<SupportTicketDetail> {
    return this.get<SupportTicketDetail>(`/support/tickets/${id}`);
  }

  createSupportTicket(
    body: {
      customerId: string;
      instanceId?: string | null;
      subject: string;
      description: string;
      category: string;
      priority: string;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SupportTicketDetail> {
    return this.post<SupportTicketDetail>('/support/tickets', body, { stepUp, idempotencyKey });
  }

  assignSupportTicket(id: string, assigneeId: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<SupportTicketDetail>(`/support/tickets/${id}/assign`, { assigneeId, reason }, { stepUp, idempotencyKey });
  }

  changeSupportTicketPriority(id: string, priority: string, reason: string, stepUp: string, idempotencyKey: string) {
    return this.post<SupportTicketDetail>(`/support/tickets/${id}/priority`, { priority, reason }, { stepUp, idempotencyKey });
  }

  commentSupportTicket(
    id: string,
    body: string,
    customerVisible: boolean,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ) {
    return this.post<SupportTicketDetail>(
      `/support/tickets/${id}/comments`,
      { body, customerVisible, reason },
      { stepUp, idempotencyKey },
    );
  }

  changeSupportTicketStatus(
    id: string,
    status: string,
    resolutionSummary: string | null,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ) {
    return this.post<SupportTicketDetail>(
      `/support/tickets/${id}/status`,
      { status, resolutionSummary, reason },
      { stepUp, idempotencyKey },
    );
  }

  recordSupportSatisfaction(
    id: string,
    score: number,
    comment: string | null,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ) {
    return this.post<SupportTicketDetail>(
      `/support/tickets/${id}/satisfaction`,
      { score, comment, reason },
      { stepUp, idempotencyKey },
    );
  }

  getSupportDiagnostics(ticketId: string): Observable<SupportDiagnostics> {
    return this.get<SupportDiagnostics>(`/support/tickets/${ticketId}/diagnostics`);
  }

  grantSupportConsent(
    ticketId: string,
    body: { instanceId: string; scope: string; validUntil: string; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SupportConsent> {
    return this.post<SupportConsent>(`/support/tickets/${ticketId}/diagnostic-consents`, body, { stepUp, idempotencyKey });
  }

  revokeSupportConsent(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<SupportConsent> {
    return this.post<SupportConsent>(`/support/diagnostic-consents/${id}/revoke`, { reason }, { stepUp, idempotencyKey });
  }

  createSupportIntervention(
    ticketId: string,
    body: { kind: string; instanceId?: string | null; summary: string; startedAt?: string | null; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SupportIntervention> {
    return this.post<SupportIntervention>(`/support/tickets/${ticketId}/interventions`, body, { stepUp, idempotencyKey });
  }

  completeSupportIntervention(
    id: string,
    report: string,
    endedAt: string | null,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SupportIntervention> {
    return this.post<SupportIntervention>(
      `/support/interventions/${id}/complete`,
      { report, endedAt, reason },
      { stepUp, idempotencyKey },
    );
  }

  cancelSupportIntervention(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<SupportIntervention> {
    return this.post<SupportIntervention>(`/support/interventions/${id}/cancel`, { reason }, { stepUp, idempotencyKey });
  }

  getSupportCustomerHistory(customerId: string): Observable<SupportCustomerHistory> {
    return this.get<SupportCustomerHistory>(`/support/customers/${customerId}/history`);
  }

  listSupportArticles(
    filters: { audience?: string | null; status?: string | null } = {},
    cursor?: string | null,
    limit = 50,
  ): Observable<SupportPage<SupportArticle>> {
    return this.get<SupportPage<SupportArticle>>('/support/articles', {
      audience: filters.audience ?? null,
      status: filters.status ?? null,
      cursor,
      limit,
    });
  }

  createSupportArticle(
    body: { slug: string; title: string; body: string; audience: string; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<SupportArticle> {
    return this.post<SupportArticle>('/support/articles', body, { stepUp, idempotencyKey });
  }

  publishSupportArticle(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<SupportArticle> {
    return this.post<SupportArticle>(`/support/articles/${id}/publish`, { reason }, { stepUp, idempotencyKey });
  }

  withdrawSupportArticle(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<SupportArticle> {
    return this.post<SupportArticle>(`/support/articles/${id}/withdraw`, { reason }, { stepUp, idempotencyKey });
  }

  getAlertChannels(): Observable<AlertChannelsView> {
    return this.get<AlertChannelsView>('/alerts/channels');
  }

  listAlertDeliveries(limit = 50): Observable<AlertDeliveriesView> {
    return this.get<AlertDeliveriesView>('/alerts/deliveries', { limit });
  }

  sendAlertTest(reason: string, stepUp: string, idempotencyKey: string): Observable<AlertDeliveryView> {
    return this.post<AlertDeliveryView>('/alerts/test', { reason }, { stepUp, idempotencyKey });
  }

  openRemoteSession(
    ticketId: string,
    body: { consentId: string; reason: string },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<RemoteSessionDetail> {
    return this.post<RemoteSessionDetail>(`/support/tickets/${ticketId}/remote-sessions`, body, {
      stepUp,
      idempotencyKey,
    });
  }

  listRemoteSessions(ticketId: string): Observable<RemoteSessionList> {
    return this.get<RemoteSessionList>(`/support/tickets/${ticketId}/remote-sessions`);
  }

  getRemoteSession(id: string): Observable<RemoteSessionDetail> {
    return this.get<RemoteSessionDetail>(`/support/remote-sessions/${id}`);
  }

  getRemoteView(id: string, kind: string): Observable<RemoteView> {
    return this.get<RemoteView>(`/support/remote-sessions/${id}/views/${encodeURIComponent(kind)}`);
  }

  requestRemoteCommand(
    id: string,
    body: {
      installationId: string;
      commandType: string;
      parameters?: Record<string, unknown>;
      expiresAt?: string | null;
      reason: string;
    },
    stepUp: string,
    idempotencyKey: string,
  ): Observable<RemoteCommandView> {
    return this.post<RemoteCommandView>(`/support/remote-sessions/${id}/commands`, body, { stepUp, idempotencyKey });
  }

  endRemoteSession(id: string, reason: string, stepUp: string, idempotencyKey: string): Observable<RemoteSessionDetail> {
    return this.post<RemoteSessionDetail>(`/support/remote-sessions/${id}/end`, { reason }, { stepUp, idempotencyKey });
  }

  revokeRemoteSession(
    id: string,
    reason: string,
    stepUp: string,
    idempotencyKey: string,
  ): Observable<RemoteSessionDetail> {
    return this.post<RemoteSessionDetail>(`/support/remote-sessions/${id}/revoke`, { reason }, {
      stepUp,
      idempotencyKey,
    });
  }
}

export function newIdempotencyKey(): string {
  return crypto.randomUUID();
}

export interface MarketplacePage<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface MarketplacePublisher {
  id: string;
  code: string;
  name: string;
  kind: string;
  contactEmail?: string | null;
  status: string;
  createdAt: string;
  createdBy: string;
  suspendedAt?: string | null;
  suspendedReason?: string | null;
}

export interface MarketplaceListing {
  id: string;
  publisherId: string;
  publisherCode: string;
  publisherName: string;
  publisherStatus: string;
  publisherKind: string;
  code: string;
  name: string;
  category: string;
  summary: string;
  editionCode?: string | null;
  status: string;
  createdAt: string;
  createdBy: string;
  publishedAt?: string | null;
  withdrawnAt?: string | null;
  withdrawnReason?: string | null;
}

export interface MarketplaceVersionItem {
  id: string;
  listingId: string;
  version: string;
  minAppVersion: string;
  maxAppVersion?: string | null;
  artifactName: string;
  artifactSha256: string;
  artifactSizeBytes?: number | null;
  releaseNotes?: string | null;
  securityReviewStatus: string;
  securityReviewNote?: string | null;
  securityReviewedAt?: string | null;
  securityReviewedBy?: string | null;
  certificationStatus: string;
  certificationNote?: string | null;
  certifiedAt?: string | null;
  certifiedBy?: string | null;
  status: string;
  createdAt: string;
  createdBy: string;
  publishedAt?: string | null;
  withdrawnAt?: string | null;
  withdrawnReason?: string | null;
  document?: unknown;
  documentHash?: string | null;
  keyId?: string | null;
}

export interface MarketplaceGrant {
  id: string;
  listingId: string;
  listingCode: string;
  listingName: string;
  customerId: string;
  instanceId?: string | null;
  planId?: string | null;
  status: string;
  grantedAt: string;
  grantedBy: string;
  expiresAt?: string | null;
  revokedAt?: string | null;
  revokedReason?: string | null;
}

export interface MarketplaceCatalogItem {
  listingId: string;
  code: string;
  name: string;
  category: string;
  summary: string;
  editionCode?: string | null;
  publisherId: string;
  publisherCode: string;
  publisherName: string;
  publisherKind: string;
  listingPublishedAt: string;
  version: {
    id: string;
    version: string;
    minAppVersion: string;
    maxAppVersion?: string | null;
    artifactName: string;
    artifactSha256: string;
    artifactSizeBytes?: number | null;
    releaseNotes?: string | null;
    publishedAt: string;
    keyId: string;
    documentHash: string;
    document?: unknown;
  };
}

export interface SupportPage<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface SupportTicket {
  id: string;
  number: string;
  customerId: string;
  customerName: string;
  instanceId?: string | null;
  instanceName?: string | null;
  subject: string;
  description: string;
  category: string;
  priority: string;
  status: string;
  assignedTo?: string | null;
  assignedToName?: string | null;
  slaResponseDueAt: string;
  slaResolutionDueAt: string;
  firstResponseAt?: string | null;
  resolvedAt?: string | null;
  closedAt?: string | null;
  resolutionSummary?: string | null;
  satisfactionScore?: number | null;
  satisfactionComment?: string | null;
  satisfactionAt?: string | null;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  slaResponseState: string;
  slaResolutionState: string;
  slaState: string;
}

export interface SupportTicketEvent {
  id: string;
  eventType: string;
  actorType: string;
  actorId?: string | null;
  body?: string | null;
  metadata?: Record<string, unknown> | null;
  occurredAt: string;
}

export interface SupportConsent {
  id: string;
  ticketId: string;
  customerId: string;
  instanceId: string;
  instanceName?: string | null;
  scope: string;
  reason: string;
  validFrom: string;
  validUntil: string;
  status: string;
  active: boolean;
  grantedAt: string;
  grantedBy: string;
  revokedAt?: string | null;
  revokedReason?: string | null;
}

export interface SupportIntervention {
  id: string;
  ticketId: string;
  ticketNumber: string;
  instanceId?: string | null;
  instanceName?: string | null;
  kind: string;
  summary: string;
  report?: string | null;
  status: string;
  startedAt: string;
  endedAt?: string | null;
  createdAt: string;
  createdBy: string;
  completedAt?: string | null;
  completedBy?: string | null;
  cancelledAt?: string | null;
  cancelledReason?: string | null;
}

export interface SupportTicketDetail {
  ticket: SupportTicket;
  events: SupportTicketEvent[];
  consents: SupportConsent[];
  interventions: SupportIntervention[];
}

export interface SupportDiagnostics {
  ticketId: string;
  generatedAt: string;
  consents: {
    consentId: string;
    instanceId: string;
    instanceName?: string | null;
    scope: string;
    validFrom: string;
    validUntil: string;
    telemetry: {
      installationId: string;
      appVersion: string;
      health: string;
      components?: unknown;
      metrics?: unknown;
      collectedAt: string;
      receivedAt: string;
      clockSkewMs?: number | null;
    }[];
    registry: {
      installationId: string;
      collectedAt: string;
      receivedAt: string;
      components: { key: string; version: string }[];
    }[];
  }[];
}

export interface SupportArticle {
  id: string;
  slug: string;
  title: string;
  body: string;
  audience: string;
  status: string;
  createdAt: string;
  createdBy: string;
  publishedAt?: string | null;
  withdrawnAt?: string | null;
  withdrawnReason?: string | null;
}

export interface SupportOverview {
  generatedAt: string;
  tickets: {
    total: number;
    open: number;
    unassigned: number;
    openIncidents: number;
    resolvedLast30Days: number;
    byStatus: Record<string, number>;
    byPriority: Record<string, number>;
    byCategory: Record<string, number>;
  };
  sla: {
    breached: number;
    responseBreached: number;
    resolutionBreached: number;
    averageFirstResponseSeconds?: number | null;
    averageResolutionSeconds?: number | null;
  };
  satisfaction: { responses: number; averageScore?: number | null };
  diagnostics: { activeConsents: number; totalConsents: number };
  interventions: { total: number; byStatus: Record<string, number> };
  articles: { total: number; byStatus: Record<string, number> };
  monthly: { month: string; created: number; resolved: number; closed: number }[];
}

export interface SupportCustomerHistory {
  customer: { id: string; name: string; status: string };
  generatedAt: string;
  ticketsTotal: number;
  openTickets: number;
  openIncidents: number;
  activeConsents: number;
  satisfaction: { responses: number; averageScore?: number | null };
  recentTickets: SupportTicket[];
  recentInterventions: SupportIntervention[];
  publishedArticles: SupportArticle[];
}

export interface AlertChannelView {
  key: string;
  configured: boolean;
  detail: string;
}

export interface AlertChannelsView {
  channels: AlertChannelView[];
  repeatIntervalSeconds: number;
  retryDelaySeconds: number;
  maxAttempts: number;
  generatedAt: string;
}

export interface AlertDeliveryView {
  id: string;
  channel: string;
  alertCode: string;
  severity: string;
  dedupeKey: string;
  attempt: number;
  status: string;
  httpStatus?: number | null;
  error?: string | null;
  durationMs: number;
  createdAt: string;
}

export interface AlertDeliveriesView {
  items: AlertDeliveryView[];
}

export interface RemoteSessionView {
  id: string;
  ticketId: string;
  ticketNumber: string;
  customerId: string;
  instanceId: string;
  instanceName: string;
  subscriptionId: string;
  planCode: string;
  planName: string;
  consentId: string;
  status: string;
  reason: string;
  openedAt: string;
  openedBy: string;
  expiresAt: string;
  endedAt?: string | null;
  endedBy?: string | null;
  endedReason?: string | null;
  active: boolean;
}

export interface RemoteActionView {
  id: string;
  sessionId: string;
  actionType: string;
  parameters: Record<string, unknown>;
  commandId?: string | null;
  outcome: string;
  denialCode?: string | null;
  actorId: string;
  occurredAt: string;
}

export interface RemoteSessionList {
  items: RemoteSessionView[];
}

export interface RemoteSessionDetail {
  session: RemoteSessionView;
  actions: RemoteActionView[];
}

export interface RemoteView {
  kind: string;
  sessionId: string;
  instanceId: string;
  generatedAt: string;
  data: unknown;
}

export interface RemoteCommandView {
  actionId: string;
  sessionId: string;
  commandId: string;
  installationId: string;
  commandType: string;
  status: string;
  issuedAt: string;
  expiresAt: string;
  completedAt?: string | null;
  result?: Record<string, unknown> | null;
}
