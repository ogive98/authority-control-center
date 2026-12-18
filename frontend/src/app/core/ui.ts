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
