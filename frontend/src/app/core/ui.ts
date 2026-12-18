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
