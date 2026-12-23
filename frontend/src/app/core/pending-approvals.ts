export type PendingKind =
  | 'create'
  | 'disable'
  | 'enable'
  | 'reset-password'
  | 'reset-totp'
  | 'revoke-sessions'
  | 'roles'
  | 'rotate-signing-key';

export interface PendingAction {
  operationId: string;
  idempotencyKey: string;
  kind: PendingKind;
  operatorId?: string;
  reason: string;
  roles?: string[];
  email?: string;
  displayName?: string;
}

const STORAGE_NAME = ['cc', 'pendingApprovals', 'v1'].join('.');

function readAll(): PendingAction[] {
  try {
    const raw = sessionStorage.getItem(STORAGE_NAME);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function writeAll(list: PendingAction[]): void {
  try {
    sessionStorage.setItem(STORAGE_NAME, JSON.stringify(list.slice(-50)));
  } catch {
    // stockage indisponible : l'action reste exécutable depuis le formulaire d'origine
  }
}

export function rememberPending(action: PendingAction): void {
  writeAll([...readAll().filter((a) => a.operationId !== action.operationId), action]);
}

export function recallPending(operationId: string): PendingAction | null {
  return readAll().find((a) => a.operationId === operationId) ?? null;
}

export function forgetPending(operationId: string): void {
  writeAll(readAll().filter((a) => a.operationId !== operationId));
}
