import { HttpErrorResponse } from '@angular/common/http';

export function fmtDateTime(value: string | null | undefined): string {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return date.toLocaleString('fr-FR', {
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function fmtDate(value: string | null | undefined): string {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return date.toLocaleDateString('fr-FR', { day: '2-digit', month: '2-digit', year: 'numeric' });
}

export function shortId(value: string | null | undefined): string {
  return value ? value.slice(0, 8) : '—';
}

export function isUnauthorized(error: unknown): boolean {
  return error instanceof HttpErrorResponse && error.status === 401;
}

export function instanceTone(status: string): string {
  switch (status) {
    case 'ACTIVE':
      return 'ok';
    case 'PENDING':
      return 'warn';
    case 'REVOKED':
    case 'DISABLED':
      return 'danger';
    default:
      return '';
  }
}

export function tokenTone(status: string): string {
  switch (status) {
    case 'ACTIVE':
      return 'ok';
    case 'USED':
      return 'edition';
    case 'REVOKED':
    case 'EXPIRED':
      return 'danger';
    default:
      return '';
  }
}

export function installationTone(status: string): string {
  return status === 'ACTIVE' ? 'ok' : 'danger';
}

export function bootstrapTone(state: string): string {
  switch (state) {
    case 'HEALTHY':
      return 'ok';
    case 'STALE':
      return 'warn';
    case 'REFUSED':
    case 'REVOKED':
      return 'danger';
    default:
      return '';
  }
}

export function licenseTone(state: string): string {
  switch (state) {
    case 'ACTIVE':
      return 'ok';
    case 'GRACE':
      return 'warn';
    case 'REVOKED':
    case 'EXPIRED':
      return 'danger';
    default:
      return '';
  }
}

export function editionTone(status: string): string {
  return status === 'ACTIVE' ? 'ok' : 'danger';
}

export function entitlementTone(state: string): string {
  switch (state) {
    case 'ACTIVE':
      return 'ok';
    case 'SCHEDULED':
      return 'warn';
    case 'REVOKED':
    case 'EXPIRED':
      return 'danger';
    default:
      return '';
  }
}

export function freshnessTone(freshness: string): string {
  switch (freshness) {
    case 'FRESH':
      return 'ok';
    case 'STALE':
      return 'warn';
    case 'OFFLINE':
      return 'danger';
    default:
      return '';
  }
}

export function componentTone(status: string): string {
  switch (status) {
    case 'UP':
      return 'ok';
    case 'DEGRADED':
      return 'warn';
    case 'DOWN':
      return 'danger';
    default:
      return '';
  }
}

export function commandTone(status: string): string {
  switch (status) {
    case 'SUCCEEDED':
      return 'ok';
    case 'ISSUED':
    case 'DELIVERED':
      return 'edition';
    case 'FAILED':
    case 'EXPIRED':
    case 'CANCELLED':
      return 'danger';
    default:
      return '';
  }
}

export function lifecycleTone(lifecycle: string | null | undefined): string {
  switch (lifecycle) {
    case 'SUPPORTED':
      return 'ok';
    case 'DEPRECATED':
      return 'warn';
    case 'RETIRED':
      return 'danger';
    default:
      return '';
  }
}

export function releaseTone(status: string): string {
  switch (status) {
    case 'PUBLISHED':
      return 'ok';
    case 'REVOKED':
      return 'danger';
    default:
      return '';
  }
}

export function syncAgeLabel(lastContactAt: string | null | undefined, now = Date.now()): string {
  if (!lastContactAt) {
    return 'Aucune donnée synchronisée';
  }
  const t = new Date(lastContactAt).getTime();
  if (Number.isNaN(t)) {
    return 'Aucune donnée synchronisée';
  }
  const seconds = Math.max(0, Math.round((now - t) / 1000));
  if (seconds < 60) {
    return `Données synchronisées il y a ${seconds} s`;
  }
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) {
    return `Données synchronisées il y a ${minutes} min`;
  }
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `Données synchronisées il y a ${hours} h`;
  }
  return `Données synchronisées il y a ${Math.floor(hours / 24)} j`;
}

export function connectionStateTone(state: string): string {
  switch (state) {
    case 'ONLINE':
      return 'ok';
    case 'STALE':
      return 'warn';
    case 'OFFLINE':
    case 'REVOKED':
      return 'danger';
    default:
      return '';
  }
}

export function healthTone(health: string): string {
  switch (health) {
    case 'OK':
      return 'ok';
    case 'DEGRADED':
      return 'warn';
    case 'FAILING':
      return 'danger';
    default:
      return '';
  }
}

export function severityTone(severity: string): string {
  switch (severity) {
    case 'CRITICAL':
      return 'danger';
    case 'WARN':
      return 'warn';
    case 'INFO':
      return 'edition';
    default:
      return '';
  }
}

export function riskTone(riskLevel: string): string {
  switch (riskLevel) {
    case 'L1':
      return 'edition';
    case 'L2':
      return 'warn';
    case 'L3':
      return 'danger';
    default:
      return '';
  }
}

export function fmtAgeSeconds(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined) {
    return '—';
  }
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) {
    return `il y a ${s} s`;
  }
  const minutes = Math.floor(s / 60);
  if (minutes < 60) {
    return `il y a ${minutes} min`;
  }
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `il y a ${hours} h`;
  }
  return `il y a ${Math.floor(hours / 24)} j`;
}

export function fmtLatencySeconds(value: number | null | undefined): string {
  if (value === null || value === undefined) {
    return '—';
  }
  if (value < 60) {
    return `${value.toFixed(2)} s`;
  }
  const minutes = Math.floor(value / 60);
  const rest = Math.round(value - minutes * 60);
  return `${minutes} min ${rest} s`;
}

export function fmtDurationMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) {
    return '—';
  }
  if (ms < 1000) {
    return `${Math.max(0, Math.round(ms))} ms`;
  }
  return fmtLatencySeconds(ms / 1000);
}

export function fmtMoneyMinor(minor: number | null | undefined, currency: string | null | undefined): string {
  if (minor === null || minor === undefined) {
    return '—';
  }
  const code = (currency || 'EUR').toUpperCase();
  try {
    return new Intl.NumberFormat('fr-FR', {
      style: 'currency',
      currency: code,
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(minor / 100);
  } catch {
    return `${(minor / 100).toFixed(2)} ${code}`;
  }
}

export function fmtIsoDate(value: string | null | undefined): string {
  if (!value) {
    return '—';
  }
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) {
    return value;
  }
  return `${match[3]}/${match[2]}/${match[1]}`;
}

export function billingPlanTone(status: string): string {
  return status === 'ACTIVE' ? 'ok' : 'danger';
}

export function billingSubscriptionTone(status: string): string {
  return status === 'ACTIVE' ? 'ok' : 'danger';
}

export function billingInvoiceTone(status: string): string {
  switch (status) {
    case 'PAID':
      return 'ok';
    case 'ISSUED':
      return 'warn';
    case 'DRAFT':
      return 'edition';
    case 'VOID':
      return 'danger';
    default:
      return '';
  }
}

export function paymentMethodLabel(method: string): string {
  switch (method) {
    case 'BANK_TRANSFER':
      return 'Virement';
    case 'CASH':
      return 'Espèces';
    case 'CHECK':
      return 'Chèque';
    case 'OTHER':
      return 'Autre';
    case 'CARD':
      return 'Carte bancaire';
    default:
      return method;
  }
}
