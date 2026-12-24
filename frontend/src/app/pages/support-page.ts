import { DecimalPipe, JsonPipe } from '@angular/common';
import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { catchError, forkJoin, of } from 'rxjs';
import {
  ControlApi,
  RemoteCommandView,
  RemoteSessionDetail,
  RemoteSessionView,
  RemoteView,
  SupportArticle,
  SupportCustomerHistory,
  SupportDiagnostics,
  SupportIntervention,
  SupportOverview,
  SupportTicket,
  SupportTicketDetail,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDateTime, isUnauthorized } from '../core/ui';

interface TicketForm {
  customerId: string;
  instanceId: string;
  subject: string;
  description: string;
  category: string;
  priority: string;
  reason: string;
  stepUp: string;
}

interface FilterForm {
  status: string;
  priority: string;
  incidentsOnly: boolean;
}

interface CommonForm {
  reason: string;
  stepUp: string;
}

interface AssignForm extends CommonForm {
  assigneeId: string;
}

interface PriorityForm extends CommonForm {
  priority: string;
}

interface StatusForm extends CommonForm {
  status: string;
  resolutionSummary: string;
}

interface CommentForm extends CommonForm {
  body: string;
  customerVisible: boolean;
}

interface SatisfactionForm extends CommonForm {
  score: number;
  comment: string;
}

interface ConsentForm extends CommonForm {
  instanceId: string;
  scope: string;
  validUntil: string;
}

interface InterventionForm extends CommonForm {
  kind: string;
  instanceId: string;
  summary: string;
  startedAt: string;
}

interface ArticleForm extends CommonForm {
  slug: string;
  title: string;
  body: string;
  audience: string;
}

interface ActionForm extends CommonForm {
  report: string;
  endedAt: string;
}

interface RemoteOpenForm extends CommonForm {
  consentId: string;
}

interface RemoteCommandForm extends CommonForm {
  installationId: string;
  commandType: string;
}

interface RemoteActionForm extends CommonForm {
  sessionId: string;
  kind: 'end' | 'revoke';
}

type ActionKind = 'consent-revoke' | 'intervention-complete' | 'intervention-cancel' | 'article-publish' | 'article-withdraw';

interface ActionTarget {
  kind: ActionKind;
  id: string;
  ticketId: string;
  label: string;
}

const CATEGORIES = ['INCIDENT', 'REQUEST', 'QUESTION', 'CHANGE'];
const PRIORITIES = ['P1', 'P2', 'P3', 'P4'];
const STATUSES = ['OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'];
const SCOPES = ['TELEMETRY', 'REGISTRY', 'ALL'];
const KINDS = ['REMOTE_SESSION', 'ON_SITE', 'GUIDANCE', 'CONFIGURATION'];
const AUDIENCES = ['INTERNAL', 'CUSTOMER'];
const REMOTE_VIEW_KINDS = ['TELEMETRY', 'REGISTRY', 'COMMANDS', 'LICENSE'];
const REMOTE_COMMANDS = ['HEALTH_CHECK', 'SYNC_NOW', 'COLLECT_TELEMETRY'];
const EMPTY_TICKET: TicketForm = {
  customerId: '',
  instanceId: '',
  subject: '',
  description: '',
  category: 'INCIDENT',
  priority: 'P3',
  reason: '',
  stepUp: '',
};
const EMPTY_ACTION: ActionForm = { reason: '', stepUp: '', report: '', endedAt: '' };
const EMPTY_REMOTE_OPEN: RemoteOpenForm = { consentId: '', reason: '', stepUp: '' };
const EMPTY_REMOTE_COMMAND: RemoteCommandForm = {
  installationId: '',
  commandType: 'HEALTH_CHECK',
  reason: '',
  stepUp: '',
};

function toLocalInput(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function localToIso(value: string): string | null {
  if (!value || value.trim() === '') {
    return null;
  }
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

function defaultConsentUntil(): string {
  return toLocalInput(new Date(Date.now() + 60 * 60 * 1000));
}

@Component({
  selector: 'cc-support-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink, JsonPipe, DecimalPipe],
  template: `
    <section class="ops-head">
      <div>
        <h1>Support &amp; Customer Success</h1>
        <p>
          Tickets et priorités avec SLA dérivés, affectation, historique client et incidents, diagnostic à distance
          sous consentement explicite et limité dans le temps, interventions et comptes rendus, documentation publiée,
          satisfaction. Chaque action exige un motif, un code TOTP (step-up) et une clé d’idempotence.
        </p>
      </div>
      <div class="ops-actions">
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    @if (info()) {
      <p class="alert success">{{ info() }}</p>
    }

    @if (overview(); as o) {
      <section class="card">
        <h2>Tableau de bord support</h2>
        <p class="hint">
          SLA : P1 1 h / 8 h, P2 4 h / 24 h, P3 8 h / 72 h, P4 24 h / 120 h (réponse / résolution). Les états SLA sont
          dérivés à la lecture.
        </p>
        <div class="chips">
          <span class="badge">Tickets : {{ o.tickets.total }}</span>
          <span class="badge warn">Ouverts : {{ o.tickets.open }}</span>
          <span class="badge danger">Incidents ouverts P1/P2 : {{ o.tickets.openIncidents }}</span>
          <span class="badge">Non affectés : {{ o.tickets.unassigned }}</span>
          <span class="badge ok">Résolus 30 j : {{ o.tickets.resolvedLast30Days }}</span>
          <span class="badge danger">SLA dépassé : {{ o.sla.breached }}</span>
          <span class="badge">Réponse moyenne : {{ fmtDuration(o.sla.averageFirstResponseSeconds) }}</span>
          <span class="badge">Résolution moyenne : {{ fmtDuration(o.sla.averageResolutionSeconds) }}</span>
          <span class="badge">Satisfaction : {{ o.satisfaction.averageScore !== null && o.satisfaction.averageScore !== undefined ? (o.satisfaction.averageScore | number: '1.1-2') : '—' }}/5 ({{ o.satisfaction.responses }})</span>
          <span class="badge">Consentements actifs : {{ o.diagnostics.activeConsents }} / {{ o.diagnostics.totalConsents }}</span>
          <span class="badge">Interventions : {{ o.interventions.total }}</span>
          <span class="badge">Articles : {{ o.articles.total }}</span>
        </div>
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr><th>Statut</th><th>Priorité</th><th>Catégorie</th><th>Interventions</th><th>Articles</th></tr>
            </thead>
            <tbody>
              <tr>
                <td class="small">@for (k of statuses; track k) { <span class="badge">{{ k }} {{ o.tickets.byStatus[k] || 0 }}</span> }</td>
                <td class="small">@for (k of priorities; track k) { <span class="badge">{{ k }} {{ o.tickets.byPriority[k] || 0 }}</span> }</td>
                <td class="small">@for (k of categories; track k) { <span class="badge">{{ k }} {{ o.tickets.byCategory[k] || 0 }}</span> }</td>
                <td class="small">@for (k of interventionStatuses; track k) { <span class="badge">{{ k }} {{ o.interventions.byStatus[k] || 0 }}</span> }</td>
                <td class="small">@for (k of articleStatuses; track k) { <span class="badge">{{ k }} {{ o.articles.byStatus[k] || 0 }}</span> }</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Mois</th><th>Créés</th><th>Résolus</th><th>Clôturés</th></tr></thead>
            <tbody>
              @for (m of o.monthly; track m.month) {
                <tr><td class="mono">{{ m.month }}</td><td>{{ m.created }}</td><td>{{ m.resolved }}</td><td>{{ m.closed }}</td></tr>
              }
            </tbody>
          </table>
        </div>
      </section>
    }

    <section class="card">
      <h2>Tickets ({{ tickets().length }})</h2>
      <p class="hint">
        Le client et l’instance sont choisis par leur UUID (<a routerLink="/clients">Clients</a>,
        <a routerLink="/instances">Instances</a>). La première réponse (commentaire ou changement de statut) est
        horodatée automatiquement.
      </p>
      <form class="ops-form" (ngSubmit)="createTicket()">
        <div class="field">
          <label for="st-customer">Client (UUID) *</label>
          <input id="st-customer" name="stCustomer" class="mono" maxlength="36" required [ngModel]="ticketForm().customerId" (ngModelChange)="patchTicket('customerId', $event)" />
        </div>
        <div class="field">
          <label for="st-instance">Instance (UUID, optionnel)</label>
          <input id="st-instance" name="stInstance" class="mono" maxlength="36" [ngModel]="ticketForm().instanceId" (ngModelChange)="patchTicket('instanceId', $event)" />
        </div>
        <div class="field span2">
          <label for="st-subject">Objet * (3 à 160 caractères)</label>
          <input id="st-subject" name="stSubject" maxlength="160" required [ngModel]="ticketForm().subject" (ngModelChange)="patchTicket('subject', $event)" />
        </div>
        <div class="field span2">
          <label for="st-desc">Description * (10 à 4000 caractères)</label>
          <textarea id="st-desc" name="stDesc" rows="3" maxlength="4000" required [ngModel]="ticketForm().description" (ngModelChange)="patchTicket('description', $event)"></textarea>
        </div>
        <div class="field">
          <label for="st-cat">Catégorie *</label>
          <select id="st-cat" name="stCat" [ngModel]="ticketForm().category" (ngModelChange)="patchTicket('category', $event)">
            @for (c of categories; track c) { <option [value]="c">{{ c }}</option> }
          </select>
        </div>
        <div class="field">
          <label for="st-prio">Priorité *</label>
          <select id="st-prio" name="stPrio" [ngModel]="ticketForm().priority" (ngModelChange)="patchTicket('priority', $event)">
            @for (p of priorities; track p) { <option [value]="p">{{ p }}</option> }
          </select>
        </div>
        <div class="field">
          <label for="st-reason">Motif * (8 caractères min.)</label>
          <input id="st-reason" name="stReason" maxlength="500" required [ngModel]="ticketForm().reason" (ngModelChange)="patchTicket('reason', $event)" />
        </div>
        <div class="field">
          <label for="st-stepup">Code TOTP *</label>
          <input id="st-stepup" name="stStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="ticketForm().stepUp" (ngModelChange)="patchTicket('stepUp', $event)" />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">Ouvrir le ticket</button>
        </div>
      </form>

      <form class="ops-form" (ngSubmit)="applyFilters()">
        <div class="field">
          <label for="fl-status">Statut</label>
          <select id="fl-status" name="flStatus" [ngModel]="filterForm().status" (ngModelChange)="patchFilter('status', $event)">
            <option value="">Tous</option>
            @for (s of statuses; track s) { <option [value]="s">{{ s }}</option> }
          </select>
        </div>
        <div class="field">
          <label for="fl-prio">Priorité</label>
          <select id="fl-prio" name="flPrio" [ngModel]="filterForm().priority" (ngModelChange)="patchFilter('priority', $event)">
            <option value="">Toutes</option>
            @for (p of priorities; track p) { <option [value]="p">{{ p }}</option> }
          </select>
        </div>
        <div class="field">
          <label for="fl-inc">Vue incidents ouverts (P1/P2)</label>
          <input id="fl-inc" name="flInc" type="checkbox" [ngModel]="filterForm().incidentsOnly" (ngModelChange)="patchFilter('incidentsOnly', $event)" />
        </div>
        <div class="form-actions">
          <button class="btn ghost" type="submit" [disabled]="loading()">Filtrer</button>
        </div>
      </form>

      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr><th>Ticket</th><th>Client / Instance</th><th>Catégorie</th><th>Priorité</th><th>Statut</th><th>SLA</th><th>Affecté à</th><th>Créé le</th><th>Action</th></tr>
          </thead>
          <tbody>
            @for (t of tickets(); track t.id) {
              <tr [class.selected]="selected()?.ticket?.id === t.id">
                <td><strong class="mono">{{ t.number }}</strong><div class="small">{{ t.subject }}</div></td>
                <td class="small">{{ t.customerName }}@if (t.instanceName) { <div>{{ t.instanceName }}</div> }</td>
                <td><span class="badge">{{ t.category }}</span></td>
                <td><span [class]="t.priority === 'P1' ? 'badge danger' : t.priority === 'P2' ? 'badge warn' : 'badge'">{{ t.priority }}</span></td>
                <td><span [class]="t.status === 'CLOSED' ? 'badge' : t.status === 'RESOLVED' ? 'badge ok' : 'badge warn'">{{ t.status }}</span></td>
                <td class="small">
                  <span [class]="slaTone(t.slaState)">{{ t.slaState }}</span>
                  <div class="small">Rép. {{ fmtDateTime(t.slaResponseDueAt) }} · Rés. {{ fmtDateTime(t.slaResolutionDueAt) }}</div>
                </td>
                <td class="small">{{ t.assignedToName || '—' }}</td>
                <td class="small">{{ fmtDateTime(t.createdAt) }}</td>
                <td class="actions"><button class="btn ghost small" type="button" (click)="openTicket(t.id)">Ouvrir</button></td>
              </tr>
            } @empty {
              <tr><td colspan="9" class="small">Aucun ticket.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    @if (selected(); as d) {
      <section class="card">
        <h2>{{ d.ticket.number }} — {{ d.ticket.subject }}</h2>
        <div class="chips">
          <span class="badge">{{ d.ticket.category }}</span>
          <span [class]="d.ticket.priority === 'P1' ? 'badge danger' : d.ticket.priority === 'P2' ? 'badge warn' : 'badge'">{{ d.ticket.priority }}</span>
          <span [class]="d.ticket.status === 'CLOSED' ? 'badge' : d.ticket.status === 'RESOLVED' ? 'badge ok' : 'badge warn'">{{ d.ticket.status }}</span>
          <span [class]="slaTone(d.ticket.slaState)">SLA {{ d.ticket.slaState }} (réponse {{ d.ticket.slaResponseState }} · résolution {{ d.ticket.slaResolutionState }})</span>
          <span class="badge">Client : {{ d.ticket.customerName }}</span>
          @if (d.ticket.instanceName) { <span class="badge">Instance : {{ d.ticket.instanceName }}</span> }
          @if (d.ticket.assignedToName) { <span class="badge">Affecté : {{ d.ticket.assignedToName }}</span> }
          @if (d.ticket.satisfactionScore) { <span class="badge ok">Satisfaction {{ d.ticket.satisfactionScore }}/5</span> }
        </div>
        <p class="small">{{ d.ticket.description }}</p>
        <p class="small">
          Échéances SLA : réponse {{ fmtDateTime(d.ticket.slaResponseDueAt) }} ({{ d.ticket.slaResponseState }}),
          résolution {{ fmtDateTime(d.ticket.slaResolutionDueAt) }} ({{ d.ticket.slaResolutionState }}).
          Première réponse : {{ fmtDateTime(d.ticket.firstResponseAt) }}. Résolu : {{ fmtDateTime(d.ticket.resolvedAt) }}.
          Clôturé : {{ fmtDateTime(d.ticket.closedAt) }}.
          @if (d.ticket.resolutionSummary) { <br />Résolution : {{ d.ticket.resolutionSummary }} }
        </p>

        <div class="ops-form">
          <form class="card" (ngSubmit)="assignTicket()">
            <h3>Affecter (L2)</h3>
            <div class="field">
              <label for="as-assignee">Opérateur (UUID) *</label>
              <input id="as-assignee" name="asAssignee" class="mono" maxlength="36" [ngModel]="assignForm().assigneeId" (ngModelChange)="patchAssign('assigneeId', $event)" />
            </div>
            <div class="field">
              <label for="as-reason">Motif *</label>
              <input id="as-reason" name="asReason" maxlength="500" [ngModel]="assignForm().reason" (ngModelChange)="patchAssign('reason', $event)" />
            </div>
            <div class="field">
              <label for="as-stepup">Code TOTP *</label>
              <input id="as-stepup" name="asStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="assignForm().stepUp" (ngModelChange)="patchAssign('stepUp', $event)" />
            </div>
            <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Affecter</button></div>
          </form>

          <form class="card" (ngSubmit)="changePriority()">
            <h3>Changer la priorité (L2)</h3>
            <div class="field">
              <label for="pr-prio">Priorité *</label>
              <select id="pr-prio" name="prPrio" [ngModel]="priorityForm().priority" (ngModelChange)="patchPriority('priority', $event)">
                @for (p of priorities; track p) { <option [value]="p">{{ p }}</option> }
              </select>
            </div>
            <div class="field">
              <label for="pr-reason">Motif *</label>
              <input id="pr-reason" name="prReason" maxlength="500" [ngModel]="priorityForm().reason" (ngModelChange)="patchPriority('reason', $event)" />
            </div>
            <div class="field">
              <label for="pr-stepup">Code TOTP *</label>
              <input id="pr-stepup" name="prStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="priorityForm().stepUp" (ngModelChange)="patchPriority('stepUp', $event)" />
            </div>
            <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Mettre à jour</button></div>
          </form>

          <form class="card" (ngSubmit)="changeStatus()">
            <h3>Changer le statut (L2)</h3>
            <p class="hint">Transitions autorisées depuis {{ d.ticket.status }} : {{ nextStatuses(d.ticket.status).join(', ') || 'aucune' }}.</p>
            <div class="field">
              <label for="stt-status">Statut cible *</label>
              <select id="stt-status" name="sttStatus" [ngModel]="statusForm().status" (ngModelChange)="patchStatus('status', $event)">
                @for (s of nextStatuses(d.ticket.status); track s) { <option [value]="s">{{ s }}</option> }
              </select>
            </div>
            <div class="field">
              <label for="stt-summary">Résumé de résolution (obligatoire vers RESOLVED, 8 à 1000 car.)</label>
              <textarea id="stt-summary" name="sttSummary" rows="2" maxlength="1000" [ngModel]="statusForm().resolutionSummary" (ngModelChange)="patchStatus('resolutionSummary', $event)"></textarea>
            </div>
            <div class="field">
              <label for="stt-reason">Motif *</label>
              <input id="stt-reason" name="sttReason" maxlength="500" [ngModel]="statusForm().reason" (ngModelChange)="patchStatus('reason', $event)" />
            </div>
            <div class="field">
              <label for="stt-stepup">Code TOTP *</label>
              <input id="stt-stepup" name="sttStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="statusForm().stepUp" (ngModelChange)="patchStatus('stepUp', $event)" />
            </div>
            <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Changer le statut</button></div>
          </form>

          <form class="card" (ngSubmit)="commentTicket()">
            <h3>Commentaire (L1)</h3>
            <div class="field span2">
              <label for="cm-body">Commentaire *</label>
              <textarea id="cm-body" name="cmBody" rows="2" maxlength="4000" [ngModel]="commentForm().body" (ngModelChange)="patchComment('body', $event)"></textarea>
            </div>
            <div class="field">
              <label for="cm-visible">Visible par le client</label>
              <input id="cm-visible" name="cmVisible" type="checkbox" [ngModel]="commentForm().customerVisible" (ngModelChange)="patchComment('customerVisible', $event)" />
            </div>
            <div class="field">
              <label for="cm-reason">Motif *</label>
              <input id="cm-reason" name="cmReason" maxlength="500" [ngModel]="commentForm().reason" (ngModelChange)="patchComment('reason', $event)" />
            </div>
            <div class="field">
              <label for="cm-stepup">Code TOTP *</label>
              <input id="cm-stepup" name="cmStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="commentForm().stepUp" (ngModelChange)="patchComment('stepUp', $event)" />
            </div>
            <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Ajouter</button></div>
          </form>

          <form class="card" (ngSubmit)="recordSatisfaction()">
            <h3>Satisfaction (L1)</h3>
            <p class="hint">Uniquement pour un ticket RESOLVED ou CLOSED, une seule fois.</p>
            <div class="field">
              <label for="sa-score">Note * (1 à 5)</label>
              <select id="sa-score" name="saScore" [ngModel]="satisfactionForm().score" (ngModelChange)="patchSatisfaction('score', +$event)">
                <option [ngValue]="1">1</option>
                <option [ngValue]="2">2</option>
                <option [ngValue]="3">3</option>
                <option [ngValue]="4">4</option>
                <option [ngValue]="5">5</option>
              </select>
            </div>
            <div class="field">
              <label for="sa-comment">Commentaire (optionnel)</label>
              <input id="sa-comment" name="saComment" maxlength="1000" [ngModel]="satisfactionForm().comment" (ngModelChange)="patchSatisfaction('comment', $event)" />
            </div>
            <div class="field">
              <label for="sa-reason">Motif *</label>
              <input id="sa-reason" name="saReason" maxlength="500" [ngModel]="satisfactionForm().reason" (ngModelChange)="patchSatisfaction('reason', $event)" />
            </div>
            <div class="field">
              <label for="sa-stepup">Code TOTP *</label>
              <input id="sa-stepup" name="saStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="satisfactionForm().stepUp" (ngModelChange)="patchSatisfaction('stepUp', $event)" />
            </div>
            <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Enregistrer</button></div>
          </form>
        </div>

        <h3>Journal du ticket ({{ d.events.length }})</h3>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Date</th><th>Type</th><th>Acteur</th><th>Détail</th></tr></thead>
            <tbody>
              @for (e of d.events; track e.id) {
                <tr>
                  <td class="small">{{ fmtDateTime(e.occurredAt) }}</td>
                  <td><span class="badge">{{ e.eventType }}</span></td>
                  <td class="small">{{ e.actorType }}@if (e.actorId) { <div class="mono small">{{ e.actorId }}</div> }</td>
                  <td class="small">{{ e.body || '' }}@if (e.metadata) { <div class="mono small">{{ e.metadata | json }}</div> }</td>
                </tr>
              } @empty {
                <tr><td colspan="4" class="small">Aucun événement.</td></tr>
              }
            </tbody>
          </table>
        </div>

        <h3>Diagnostic à distance sous consentement</h3>
        <p class="hint">
          Le consentement est limité à un ticket et une instance, pour 7 jours maximum, et révocable à tout moment.
          La lecture du diagnostic ne retourne que la télémétrie et le registre déjà reçus par le Control Center, sans
          accès aux bases métier ; chaque lecture est auditée (SUPPORT_DIAGNOSTIC_VIEWED).
        </p>
        <form class="ops-form" (ngSubmit)="grantConsent()">
          <div class="field">
            <label for="co-instance">Instance (UUID) *</label>
            <input id="co-instance" name="coInstance" class="mono" maxlength="36" [ngModel]="consentForm().instanceId" (ngModelChange)="patchConsent('instanceId', $event)" />
          </div>
          <div class="field">
            <label for="co-scope">Périmètre *</label>
            <select id="co-scope" name="coScope" [ngModel]="consentForm().scope" (ngModelChange)="patchConsent('scope', $event)">
              @for (s of scopes; track s) { <option [value]="s">{{ s }}</option> }
            </select>
          </div>
          <div class="field">
            <label for="co-until">Valide jusqu’à * (≤ 7 jours)</label>
            <input id="co-until" name="coUntil" type="datetime-local" [ngModel]="consentForm().validUntil" (ngModelChange)="patchConsent('validUntil', $event)" />
          </div>
          <div class="field">
            <label for="co-reason">Motif *</label>
            <input id="co-reason" name="coReason" maxlength="500" [ngModel]="consentForm().reason" (ngModelChange)="patchConsent('reason', $event)" />
          </div>
          <div class="field">
            <label for="co-stepup">Code TOTP *</label>
            <input id="co-stepup" name="coStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="consentForm().stepUp" (ngModelChange)="patchConsent('stepUp', $event)" />
          </div>
          <div class="form-actions">
            <button class="btn small" type="submit" [disabled]="busy()">Accorder le consentement (L2)</button>
            <button class="btn ghost small" type="button" (click)="loadDiagnostics()" [disabled]="busy()">Lire le diagnostic</button>
          </div>
        </form>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Périmètre</th><th>Instance</th><th>Validité</th><th>Statut</th><th>Motif</th><th>Actions</th></tr></thead>
            <tbody>
              @for (c of d.consents; track c.id) {
                <tr>
                  <td><span class="badge">{{ c.scope }}</span></td>
                  <td class="small">{{ c.instanceName || c.instanceId }}</td>
                  <td class="small">{{ fmtDateTime(c.validFrom) }} → {{ fmtDateTime(c.validUntil) }}</td>
                  <td>
                    <span [class]="c.status === 'REVOKED' ? 'badge danger' : c.active ? 'badge ok' : 'badge warn'">{{ c.status }}{{ c.status === 'ACTIVE' && !c.active ? ' (expiré)' : '' }}</span>
                    @if (c.revokedReason) { <div class="small">{{ c.revokedReason }}</div> }
                  </td>
                  <td class="small">{{ c.reason }}</td>
                  <td class="actions">
                    @if (c.status === 'ACTIVE') {
                      <button class="btn danger small" type="button" (click)="pickAction('consent-revoke', c.id, d.ticket.id, 'Consentement ' + c.scope)">Révoquer</button>
                    }
                  </td>
                </tr>
              } @empty {
                <tr><td colspan="6" class="small">Aucun consentement pour ce ticket.</td></tr>
              }
            </tbody>
          </table>
        </div>
        @if (diagnostics(); as diag) {
          <div class="alert">
            <strong>Diagnostic lu le {{ fmtDateTime(diag.generatedAt) }} — {{ diag.consents.length }} consentement(s) actif(s).</strong>
            @for (c of diag.consents; track c.consentId) {
              <div class="small">
                <p>Instance {{ c.instanceName || c.instanceId }} ({{ c.scope }}) : {{ c.telemetry.length }} télémétrie(s), {{ c.registry.length }} registre(s).</p>
                @for (t of c.telemetry; track $index) {
                  <details>
                    <summary>Télémétrie {{ shortId(t.installationId) }} — {{ t.appVersion }} / {{ t.health }} ({{ fmtDateTime(t.receivedAt) }})</summary>
                    <pre class="mono doc">{{ t | json }}</pre>
                  </details>
                }
                @for (r of c.registry; track $index) {
                  <details>
                    <summary>Registre {{ shortId(r.installationId) }} — {{ r.components.length }} composant(s) ({{ fmtDateTime(r.receivedAt) }})</summary>
                    <pre class="mono doc">{{ r | json }}</pre>
                  </details>
                }
              </div>
            }
          </div>
        }

        <h3>Console de support distant (L15)</h3>
        <p class="hint">
          Session distante liée à un abonnement actif et à un consentement de diagnostic actif de périmètre <span class="mono">ALL</span>,
          limitée dans le temps et révocable à tout moment (la révocation du consentement clôt immédiatement les sessions).
          Lectures auditées ; commandes limitées à la liste blanche signée (HEALTH_CHECK, SYNC_NOW, COLLECT_TELEMETRY).
        </p>
        <form class="ops-form" (ngSubmit)="openRemoteSession()">
          <div class="field span2">
            <label for="rs-consent">Consentement actif (périmètre ALL) *</label>
            <select id="rs-consent" name="rsConsent" [ngModel]="remoteOpenForm().consentId" (ngModelChange)="patchRemoteOpen('consentId', $event)">
              <option value="">— Choisir un consentement —</option>
              @for (c of d.consents; track c.id) {
                <option [value]="c.id">{{ c.scope }} · {{ c.instanceName || c.instanceId }} · {{ c.status }}{{ c.active ? ' (actif)' : '' }}</option>
              }
            </select>
          </div>
          <div class="field span2">
            <label for="rs-reason">Motif * (8 caractères min.)</label>
            <input id="rs-reason" name="rsReason" maxlength="500" [ngModel]="remoteOpenForm().reason" (ngModelChange)="patchRemoteOpen('reason', $event)" />
          </div>
          <div class="field">
            <label for="rs-stepup">Code TOTP *</label>
            <input id="rs-stepup" name="rsStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="remoteOpenForm().stepUp" (ngModelChange)="patchRemoteOpen('stepUp', $event)" />
          </div>
          <div class="form-actions">
            <button class="btn small" type="submit" [disabled]="busy()">Ouvrir la session distante (L2)</button>
          </div>
        </form>

        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Session</th><th>Instance</th><th>Abonnement</th><th>Statut</th><th>Ouverte / Expiration</th><th>Motif</th><th>Actions</th></tr></thead>
            <tbody>
              @for (s of remoteSessions(); track s.id) {
                <tr [class.selected]="remoteDetail()?.session?.id === s.id">
                  <td class="small mono">{{ shortId(s.id) }}</td>
                  <td class="small">{{ s.instanceName }}</td>
                  <td class="small">{{ s.planName }} ({{ s.planCode }})</td>
                  <td>
                    <span [class]="s.active ? 'badge ok' : s.status === 'REVOKED' ? 'badge danger' : 'badge'">{{ s.status }}{{ s.active ? ' (active)' : '' }}</span>
                    @if (s.endedReason) { <div class="small">{{ s.endedReason }}</div> }
                  </td>
                  <td class="small">{{ fmtDateTime(s.openedAt) }} → {{ fmtDateTime(s.expiresAt) }}</td>
                  <td class="small">{{ s.reason }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="loadRemoteSession(s.id)">Détail</button>
                    @if (s.active) {
                      <button class="btn small" type="button" (click)="pickRemoteAction('end', s.id)">Terminer</button>
                      <button class="btn danger small" type="button" (click)="pickRemoteAction('revoke', s.id)">Révoquer</button>
                    }
                  </td>
                </tr>
              } @empty {
                <tr><td colspan="7" class="small">Aucune session distante pour ce ticket.</td></tr>
              }
            </tbody>
          </table>
        </div>

        @if (remoteAction(); as ra) {
          <form class="ops-form" (ngSubmit)="submitRemoteAction()">
            <div class="field span2">
              <label for="ra-reason">{{ ra.kind === 'end' ? 'Motif de fin' : 'Motif de révocation' }} * (8 caractères min.)</label>
              <input id="ra-reason" name="raReason" maxlength="500" [ngModel]="remoteActionForm().reason" (ngModelChange)="patchRemoteAction('reason', $event)" />
            </div>
            <div class="field">
              <label for="ra-stepup">Code TOTP *</label>
              <input id="ra-stepup" name="raStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="remoteActionForm().stepUp" (ngModelChange)="patchRemoteAction('stepUp', $event)" />
            </div>
            <div class="form-actions">
              <button [class]="ra.kind === 'end' ? 'btn small' : 'btn danger small'" type="submit" [disabled]="busy()">
                {{ ra.kind === 'end' ? 'Terminer la session' : 'Révoquer la session' }}
              </button>
              <button class="btn ghost small" type="button" (click)="remoteAction.set(null)">Annuler</button>
            </div>
          </form>
        }

        @if (remoteDetail(); as rd) {
          <div class="alert">
            <strong>Session {{ shortId(rd.session.id) }} — {{ rd.session.status }} — expire le {{ fmtDateTime(rd.session.expiresAt) }}</strong>
            @if (rd.session.active) {
              <div class="chips">
                @for (k of remoteViewKinds; track k) {
                  <button class="btn ghost small" type="button" (click)="loadRemoteView(k)" [disabled]="busy()">Vue {{ k }}</button>
                }
              </div>
              <form class="ops-form" (ngSubmit)="requestRemoteCommand()">
                <div class="field">
                  <label for="rc-install">Installation (UUID) *</label>
                  <input id="rc-install" name="rcInstall" class="mono" maxlength="36" [ngModel]="remoteCommandForm().installationId" (ngModelChange)="patchRemoteCommand('installationId', $event)" />
                </div>
                <div class="field">
                  <label for="rc-type">Commande *</label>
                  <select id="rc-type" name="rcType" [ngModel]="remoteCommandForm().commandType" (ngModelChange)="patchRemoteCommand('commandType', $event)">
                    @for (cmd of remoteCommands; track cmd) { <option [value]="cmd">{{ cmd }}</option> }
                  </select>
                </div>
                <div class="field span2">
                  <label for="rc-reason">Motif * (8 caractères min.)</label>
                  <input id="rc-reason" name="rcReason" maxlength="500" [ngModel]="remoteCommandForm().reason" (ngModelChange)="patchRemoteCommand('reason', $event)" />
                </div>
                <div class="field">
                  <label for="rc-stepup">Code TOTP *</label>
                  <input id="rc-stepup" name="rcStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="remoteCommandForm().stepUp" (ngModelChange)="patchRemoteCommand('stepUp', $event)" />
                </div>
                <div class="form-actions">
                  <button class="btn small" type="submit" [disabled]="busy()">Demander la commande (L2)</button>
                </div>
              </form>
            }
            @if (remoteCommandResult(); as rc) {
              <p class="small">
                Commande <span class="mono">{{ rc.commandId }}</span> ({{ rc.commandType }}) émise — statut {{ rc.status }}.
              </p>
            }
            @if (remoteView(); as rv) {
              <details open>
                <summary>Vue {{ rv.kind }} générée le {{ fmtDateTime(rv.generatedAt) }}</summary>
                <pre class="mono doc">{{ rv.data | json }}</pre>
              </details>
            }
            <h3>Actions de la session ({{ rd.actions.length }})</h3>
            <div class="table-wrap">
              <table class="ops-table">
                <thead><tr><th>Date</th><th>Action</th><th>Résultat</th><th>Commande / Refus</th><th>Acteur</th></tr></thead>
                <tbody>
                  @for (a of rd.actions; track a.id) {
                    <tr>
                      <td class="small">{{ fmtDateTime(a.occurredAt) }}</td>
                      <td><span class="badge">{{ a.actionType }}</span></td>
                      <td><span [class]="a.outcome === 'ALLOWED' ? 'badge ok' : 'badge danger'">{{ a.outcome }}</span></td>
                      <td class="small mono">{{ a.commandId || a.denialCode || '—' }}</td>
                      <td class="small mono">{{ shortId(a.actorId) }}</td>
                    </tr>
                  } @empty {
                    <tr><td colspan="5" class="small">Aucune action enregistrée.</td></tr>
                  }
                </tbody>
              </table>
            </div>
          </div>
        }

        <h3>Interventions ({{ d.interventions.length }})</h3>
        <form class="ops-form" (ngSubmit)="createIntervention()">
          <div class="field">
            <label for="in-kind">Type *</label>
            <select id="in-kind" name="inKind" [ngModel]="interventionForm().kind" (ngModelChange)="patchIntervention('kind', $event)">
              @for (k of kinds; track k) { <option [value]="k">{{ k }}</option> }
            </select>
          </div>
          <div class="field">
            <label for="in-instance">Instance (UUID, optionnel)</label>
            <input id="in-instance" name="inInstance" class="mono" maxlength="36" [ngModel]="interventionForm().instanceId" (ngModelChange)="patchIntervention('instanceId', $event)" />
          </div>
          <div class="field span2">
            <label for="in-summary">Résumé * (8 caractères min.)</label>
            <input id="in-summary" name="inSummary" maxlength="500" [ngModel]="interventionForm().summary" (ngModelChange)="patchIntervention('summary', $event)" />
          </div>
          <div class="field">
            <label for="in-started">Début (optionnel, pas dans le futur)</label>
            <input id="in-started" name="inStarted" type="datetime-local" [ngModel]="interventionForm().startedAt" (ngModelChange)="patchIntervention('startedAt', $event)" />
          </div>
          <div class="field">
            <label for="in-reason">Motif *</label>
            <input id="in-reason" name="inReason" maxlength="500" [ngModel]="interventionForm().reason" (ngModelChange)="patchIntervention('reason', $event)" />
          </div>
          <div class="field">
            <label for="in-stepup">Code TOTP *</label>
            <input id="in-stepup" name="inStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="interventionForm().stepUp" (ngModelChange)="patchIntervention('stepUp', $event)" />
          </div>
          <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Planifier l’intervention (L1)</button></div>
        </form>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Type</th><th>Résumé / Compte rendu</th><th>Instance</th><th>Période</th><th>Statut</th><th>Actions</th></tr></thead>
            <tbody>
              @for (i of d.interventions; track i.id) {
                <tr>
                  <td><span class="badge">{{ i.kind }}</span></td>
                  <td class="small">{{ i.summary }}@if (i.report) { <div><strong>Compte rendu :</strong> {{ i.report }}</div> }</td>
                  <td class="small">{{ i.instanceName || '—' }}</td>
                  <td class="small">{{ fmtDateTime(i.startedAt) }} → {{ fmtDateTime(i.endedAt) }}</td>
                  <td>
                    <span [class]="i.status === 'COMPLETED' ? 'badge ok' : i.status === 'CANCELLED' ? 'badge danger' : 'badge warn'">{{ i.status }}</span>
                    @if (i.cancelledReason) { <div class="small">{{ i.cancelledReason }}</div> }
                  </td>
                  <td class="actions">
                    @if (i.status === 'PLANNED') {
                      <button class="btn ghost small" type="button" (click)="pickAction('intervention-complete', i.id, d.ticket.id, 'Intervention ' + i.kind)">Terminer</button>
                      <button class="btn danger small" type="button" (click)="pickAction('intervention-cancel', i.id, d.ticket.id, 'Intervention ' + i.kind)">Annuler</button>
                    }
                  </td>
                </tr>
              } @empty {
                <tr><td colspan="6" class="small">Aucune intervention.</td></tr>
              }
            </tbody>
          </table>
        </div>
      </section>
    }

    @if (actionTarget(); as target) {
      <section class="card">
        <h2>{{ actionTitle(target.kind) }} — {{ target.label }}</h2>
        <form class="ops-form" (ngSubmit)="submitAction()">
          @if (target.kind === 'intervention-complete') {
            <div class="field span2">
              <label for="act-report">Compte rendu * (8 à 2000 caractères)</label>
              <textarea id="act-report" name="actReport" rows="3" maxlength="2000" [ngModel]="actionForm().report" (ngModelChange)="patchAction('report', $event)"></textarea>
            </div>
            <div class="field">
              <label for="act-ended">Fin (optionnel, pas dans le futur)</label>
              <input id="act-ended" name="actEnded" type="datetime-local" [ngModel]="actionForm().endedAt" (ngModelChange)="patchAction('endedAt', $event)" />
            </div>
          }
          <div class="field">
            <label for="act-reason">Motif * (8 caractères min.)</label>
            <input id="act-reason" name="actReason" maxlength="500" required [ngModel]="actionForm().reason" (ngModelChange)="patchAction('reason', $event)" />
          </div>
          <div class="field">
            <label for="act-stepup">Code TOTP *</label>
            <input id="act-stepup" name="actStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="actionForm().stepUp" (ngModelChange)="patchAction('stepUp', $event)" />
          </div>
          <div class="form-actions">
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer</button>
            <button class="btn ghost" type="button" (click)="actionTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }

    <section class="card">
      <h2>Documentation &amp; communication ({{ articles().length }})</h2>
      <p class="hint">Articles internes ou destinés aux clients ; un article publié (CUSTOMER) apparaît dans l’historique client.</p>
      <form class="ops-form" (ngSubmit)="createArticle()">
        <div class="field">
          <label for="ar-slug">Slug * (a-z, 0-9, tirets)</label>
          <input id="ar-slug" name="arSlug" maxlength="60" [ngModel]="articleForm().slug" (ngModelChange)="patchArticle('slug', $event)" />
        </div>
        <div class="field">
          <label for="ar-title">Titre *</label>
          <input id="ar-title" name="arTitle" maxlength="160" [ngModel]="articleForm().title" (ngModelChange)="patchArticle('title', $event)" />
        </div>
        <div class="field">
          <label for="ar-audience">Audience *</label>
          <select id="ar-audience" name="arAudience" [ngModel]="articleForm().audience" (ngModelChange)="patchArticle('audience', $event)">
            @for (a of audiences; track a) { <option [value]="a">{{ a }}</option> }
          </select>
        </div>
        <div class="field span2">
          <label for="ar-body">Contenu * (8 caractères min.)</label>
          <textarea id="ar-body" name="arBody" rows="3" maxlength="10000" [ngModel]="articleForm().body" (ngModelChange)="patchArticle('body', $event)"></textarea>
        </div>
        <div class="field">
          <label for="ar-reason">Motif *</label>
          <input id="ar-reason" name="arReason" maxlength="500" [ngModel]="articleForm().reason" (ngModelChange)="patchArticle('reason', $event)" />
        </div>
        <div class="field">
          <label for="ar-stepup">Code TOTP *</label>
          <input id="ar-stepup" name="arStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="articleForm().stepUp" (ngModelChange)="patchArticle('stepUp', $event)" />
        </div>
        <div class="form-actions"><button class="btn small" type="submit" [disabled]="busy()">Créer le brouillon (L1)</button></div>
      </form>
      <div class="table-wrap">
        <table class="ops-table">
          <thead><tr><th>Slug / Titre</th><th>Audience</th><th>Statut</th><th>Créé le</th><th>Actions</th></tr></thead>
          <tbody>
            @for (a of articles(); track a.id) {
              <tr>
                <td><strong>{{ a.title }}</strong><div class="small mono">{{ a.slug }}</div></td>
                <td><span class="badge">{{ a.audience }}</span></td>
                <td>
                  <span [class]="a.status === 'PUBLISHED' ? 'badge ok' : a.status === 'DRAFT' ? 'badge warn' : 'badge danger'">{{ a.status }}</span>
                  @if (a.withdrawnReason) { <div class="small">{{ a.withdrawnReason }}</div> }
                </td>
                <td class="small">{{ fmtDateTime(a.createdAt) }}</td>
                <td class="actions">
                  @if (a.status === 'DRAFT') {
                    <button class="btn small" type="button" (click)="pickAction('article-publish', a.id, '', a.slug)">Publier</button>
                  }
                  @if (a.status === 'PUBLISHED') {
                    <button class="btn danger small" type="button" (click)="pickAction('article-withdraw', a.id, '', a.slug)">Retirer</button>
                  }
                </td>
              </tr>
            } @empty {
              <tr><td colspan="5" class="small">Aucun article.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    <section class="card">
      <h2>Historique client</h2>
      <p class="hint">Tickets récents, incidents ouverts, interventions, consentements actifs, satisfaction et documentation publiée.</p>
      <form class="ops-form" (ngSubmit)="searchHistory()">
        <div class="field">
          <label for="hi-customer">Client (UUID) *</label>
          <input id="hi-customer" name="hiCustomer" class="mono" maxlength="36" [ngModel]="historyCustomerId()" (ngModelChange)="historyCustomerId.set($event)" />
        </div>
        <div class="form-actions"><button class="btn ghost" type="submit" [disabled]="busy()">Charger l’historique</button></div>
      </form>
      @if (history(); as h) {
        <div class="chips">
          <span class="badge">{{ h.customer.name }} ({{ h.customer.status }})</span>
          <span class="badge">Tickets : {{ h.ticketsTotal }}</span>
          <span class="badge warn">Ouverts : {{ h.openTickets }}</span>
          <span class="badge danger">Incidents ouverts : {{ h.openIncidents }}</span>
          <span class="badge">Consentements actifs : {{ h.activeConsents }}</span>
          <span class="badge">Satisfaction : {{ h.satisfaction.averageScore !== null && h.satisfaction.averageScore !== undefined ? (h.satisfaction.averageScore | number: '1.1-2') : '—' }}/5 ({{ h.satisfaction.responses }})</span>
        </div>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Ticket</th><th>Priorité</th><th>Statut</th><th>SLA</th><th>Créé le</th></tr></thead>
            <tbody>
              @for (t of h.recentTickets; track t.id) {
                <tr>
                  <td><strong class="mono">{{ t.number }}</strong><div class="small">{{ t.subject }}</div></td>
                  <td><span class="badge">{{ t.priority }}</span></td>
                  <td><span class="badge">{{ t.status }}</span></td>
                  <td class="small"><span [class]="slaTone(t.slaState)">{{ t.slaState }}</span></td>
                  <td class="small">{{ fmtDateTime(t.createdAt) }}</td>
                </tr>
              } @empty {
                <tr><td colspan="5" class="small">Aucun ticket.</td></tr>
              }
            </tbody>
          </table>
        </div>
        <h3>Interventions récentes ({{ h.recentInterventions.length }})</h3>
        <div class="table-wrap">
          <table class="ops-table">
            <thead><tr><th>Ticket</th><th>Type</th><th>Résumé</th><th>Statut</th><th>Période</th></tr></thead>
            <tbody>
              @for (i of h.recentInterventions; track i.id) {
                <tr>
                  <td class="mono small">{{ i.ticketNumber }}</td>
                  <td><span class="badge">{{ i.kind }}</span></td>
                  <td class="small">{{ i.summary }}</td>
                  <td><span class="badge">{{ i.status }}</span></td>
                  <td class="small">{{ fmtDateTime(i.startedAt) }} → {{ fmtDateTime(i.endedAt) }}</td>
                </tr>
              } @empty {
                <tr><td colspan="5" class="small">Aucune intervention.</td></tr>
              }
            </tbody>
          </table>
        </div>
        <h3>Documentation publiée ({{ h.publishedArticles.length }})</h3>
        <ul class="small">
          @for (a of h.publishedArticles; track a.id) {
            <li><strong>{{ a.title }}</strong> <span class="mono">{{ a.slug }}</span></li>
          } @empty {
            <li>Aucun article publié.</li>
          }
        </ul>
      }
    </section>
  `,
})
export class SupportPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly categories = CATEGORIES;
  readonly priorities = PRIORITIES;
  readonly statuses = STATUSES;
  readonly scopes = SCOPES;
  readonly kinds = KINDS;
  readonly audiences = AUDIENCES;
  readonly interventionStatuses = ['PLANNED', 'COMPLETED', 'CANCELLED'];
  readonly articleStatuses = ['DRAFT', 'PUBLISHED', 'WITHDRAWN'];

  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');

  readonly overview = signal<SupportOverview | null>(null);
  readonly tickets = signal<SupportTicket[]>([]);
  readonly selected = signal<SupportTicketDetail | null>(null);
  readonly diagnostics = signal<SupportDiagnostics | null>(null);
  readonly articles = signal<SupportArticle[]>([]);
  readonly history = signal<SupportCustomerHistory | null>(null);
  readonly historyCustomerId = signal('');
  readonly actionTarget = signal<ActionTarget | null>(null);
  readonly remoteSessions = signal<RemoteSessionView[]>([]);
  readonly remoteDetail = signal<RemoteSessionDetail | null>(null);
  readonly remoteView = signal<RemoteView | null>(null);
  readonly remoteCommandResult = signal<RemoteCommandView | null>(null);
  readonly remoteAction = signal<{ kind: 'end' | 'revoke'; sessionId: string } | null>(null);
  readonly remoteViewKinds = REMOTE_VIEW_KINDS;
  readonly remoteCommands = REMOTE_COMMANDS;
  readonly remoteOpenForm = signal<RemoteOpenForm>({ ...EMPTY_REMOTE_OPEN });
  readonly remoteCommandForm = signal<RemoteCommandForm>({ ...EMPTY_REMOTE_COMMAND });
  readonly remoteActionForm = signal<RemoteActionForm>({ sessionId: '', kind: 'end', reason: '', stepUp: '' });

  readonly ticketForm = signal<TicketForm>({ ...EMPTY_TICKET });
  readonly filterForm = signal<FilterForm>({ status: '', priority: '', incidentsOnly: false });
  readonly assignForm = signal<AssignForm>({ assigneeId: '', reason: '', stepUp: '' });
  readonly priorityForm = signal<PriorityForm>({ priority: 'P3', reason: '', stepUp: '' });
  readonly statusForm = signal<StatusForm>({ status: '', resolutionSummary: '', reason: '', stepUp: '' });
  readonly commentForm = signal<CommentForm>({ body: '', customerVisible: false, reason: '', stepUp: '' });
  readonly satisfactionForm = signal<SatisfactionForm>({ score: 5, comment: '', reason: '', stepUp: '' });
  readonly consentForm = signal<ConsentForm>({
    instanceId: '',
    scope: 'TELEMETRY',
    validUntil: defaultConsentUntil(),
    reason: '',
    stepUp: '',
  });
  readonly interventionForm = signal<InterventionForm>({
    kind: 'REMOTE_SESSION',
    instanceId: '',
    summary: '',
    startedAt: '',
    reason: '',
    stepUp: '',
  });
  readonly articleForm = signal<ArticleForm>({
    slug: '',
    title: '',
    body: '',
    audience: 'INTERNAL',
    reason: '',
    stepUp: '',
  });
  readonly actionForm = signal<ActionForm>({ ...EMPTY_ACTION });

  constructor() {
    this.reload();
  }

  fmtDateTime = fmtDateTime;

  shortId(value: string): string {
    return value ? value.slice(0, 8) : '—';
  }

  fmtDuration(seconds: number | null | undefined): string {
    if (seconds === null || seconds === undefined) {
      return '—';
    }
    const total = Math.max(0, Math.round(seconds));
    const hours = Math.floor(total / 3600);
    const minutes = Math.floor((total % 3600) / 60);
    if (hours > 0) {
      return `${hours} h ${String(minutes).padStart(2, '0')} min`;
    }
    return `${minutes} min`;
  }

  slaTone(state: string): string {
    if (state === 'BREACHED' || state === 'OVERDUE') {
      return 'badge danger';
    }
    if (state === 'MET' || state === 'CLOSED' || state === 'ON_TRACK') {
      return 'badge ok';
    }
    return 'badge';
  }

  nextStatuses(status: string): string[] {
    switch (status) {
      case 'OPEN':
        return ['IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED'];
      case 'IN_PROGRESS':
        return ['WAITING_CUSTOMER', 'RESOLVED'];
      case 'WAITING_CUSTOMER':
        return ['IN_PROGRESS', 'RESOLVED'];
      case 'RESOLVED':
        return ['CLOSED', 'IN_PROGRESS'];
      default:
        return [];
    }
  }

  reload(): void {
    this.loading.set(true);
    const filter = this.filterForm();
    const tickets$ = filter.incidentsOnly
      ? this.api.listSupportIncidents(null, 100)
      : this.api.listSupportTickets({ status: filter.status || null, priority: filter.priority || null }, null, 100);
    forkJoin({
      overview: this.api.getSupportOverview().pipe(
        catchError((err) => {
          this.fail(err);
          return of(null);
        }),
      ),
      tickets: tickets$.pipe(
        catchError((err) => {
          this.fail(err);
          return of(null);
        }),
      ),
      articles: this.api.listSupportArticles({}, null, 100).pipe(
        catchError((err) => {
          this.fail(err);
          return of(null);
        }),
      ),
    }).subscribe((result) => {
      if (result.overview) {
        this.overview.set(result.overview);
      }
      if (result.tickets) {
        this.tickets.set(result.tickets.items);
      }
      if (result.articles) {
        this.articles.set(result.articles.items);
      }
      this.loading.set(false);
    });
  }

  applyFilters(): void {
    this.error.set('');
    this.reload();
  }

  // ---- Formulaires ----

  patchTicket<K extends keyof TicketForm>(key: K, value: TicketForm[K]): void {
    this.ticketForm.update((f) => ({ ...f, [key]: value }));
  }

  patchFilter<K extends keyof FilterForm>(key: K, value: FilterForm[K]): void {
    this.filterForm.update((f) => ({ ...f, [key]: value }));
  }

  patchAssign<K extends keyof AssignForm>(key: K, value: AssignForm[K]): void {
    this.assignForm.update((f) => ({ ...f, [key]: value }));
  }

  patchPriority<K extends keyof PriorityForm>(key: K, value: PriorityForm[K]): void {
    this.priorityForm.update((f) => ({ ...f, [key]: value }));
  }

  patchStatus<K extends keyof StatusForm>(key: K, value: StatusForm[K]): void {
    this.statusForm.update((f) => ({ ...f, [key]: value }));
  }

  patchComment<K extends keyof CommentForm>(key: K, value: CommentForm[K]): void {
    this.commentForm.update((f) => ({ ...f, [key]: value }));
  }

  patchSatisfaction<K extends keyof SatisfactionForm>(key: K, value: SatisfactionForm[K]): void {
    this.satisfactionForm.update((f) => ({ ...f, [key]: value }));
  }

  patchConsent<K extends keyof ConsentForm>(key: K, value: ConsentForm[K]): void {
    this.consentForm.update((f) => ({ ...f, [key]: value }));
  }

  patchIntervention<K extends keyof InterventionForm>(key: K, value: InterventionForm[K]): void {
    this.interventionForm.update((f) => ({ ...f, [key]: value }));
  }

  patchArticle<K extends keyof ArticleForm>(key: K, value: ArticleForm[K]): void {
    this.articleForm.update((f) => ({ ...f, [key]: value }));
  }

  patchAction<K extends keyof ActionForm>(key: K, value: ActionForm[K]): void {
    this.actionForm.update((f) => ({ ...f, [key]: value }));
  }

  patchRemoteOpen<K extends keyof RemoteOpenForm>(key: K, value: RemoteOpenForm[K]): void {
    this.remoteOpenForm.update((f) => ({ ...f, [key]: value }));
  }

  patchRemoteCommand<K extends keyof RemoteCommandForm>(key: K, value: RemoteCommandForm[K]): void {
    this.remoteCommandForm.update((f) => ({ ...f, [key]: value }));
  }

  patchRemoteAction<K extends keyof RemoteActionForm>(key: K, value: RemoteActionForm[K]): void {
    this.remoteActionForm.update((f) => ({ ...f, [key]: value }));
  }

  // ---- Tickets ----

  createTicket(): void {
    if (this.busy()) {
      return;
    }
    const f = this.ticketForm();
    if (!/^[0-9a-fA-F-]{36}$/.test(f.customerId.trim())) {
      this.error.set('Renseignez l’identifiant UUID du client.');
      return;
    }
    if (f.subject.trim().length < 3 || f.description.trim().length < 10) {
      this.error.set('L’objet (3 caractères min.) et la description (10 caractères min.) sont obligatoires.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createSupportTicket(
        {
          customerId: f.customerId.trim(),
          instanceId: f.instanceId.trim() || null,
          subject: f.subject.trim(),
          description: f.description.trim(),
          category: f.category,
          priority: f.priority,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (d) => {
          this.ticketForm.set({ ...EMPTY_TICKET });
          this.busy.set(false);
          this.done('Ticket ' + d.ticket.number + ' ouvert.');
          this.selectDetail(d);
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  openTicket(id: string): void {
    this.error.set('');
    this.api.getSupportTicket(id).subscribe({
      next: (d) => this.selectDetail(d),
      error: (err) => this.fail(err),
    });
  }

  assignTicket(): void {
    const d = this.selected();
    const f = this.assignForm();
    if (!d || this.busy()) {
      return;
    }
    if (!/^[0-9a-fA-F-]{36}$/.test(f.assigneeId.trim())) {
      this.error.set('Renseignez l’identifiant UUID de l’opérateur.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.runTicketAction(
      this.api.assignSupportTicket(d.ticket.id, f.assigneeId.trim(), f.reason.trim(), f.stepUp.trim(), newIdempotencyKey()),
      'Ticket affecté.',
      () => this.assignForm.set({ assigneeId: '', reason: '', stepUp: '' }),
    );
  }

  changePriority(): void {
    const d = this.selected();
    const f = this.priorityForm();
    if (!d || this.busy()) {
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.runTicketAction(
      this.api.changeSupportTicketPriority(d.ticket.id, f.priority, f.reason.trim(), f.stepUp.trim(), newIdempotencyKey()),
      'Priorité mise à jour, échéances SLA recalculées.',
      () => this.priorityForm.set({ priority: 'P3', reason: '', stepUp: '' }),
    );
  }

  changeStatus(): void {
    const d = this.selected();
    const f = this.statusForm();
    if (!d || this.busy()) {
      return;
    }
    const target = f.status || this.nextStatuses(d.ticket.status)[0] || '';
    if (!target) {
      this.error.set('Aucune transition de statut possible depuis ' + d.ticket.status + '.');
      return;
    }
    if (target === 'RESOLVED' && f.resolutionSummary.trim().length < 8) {
      this.error.set('Le résumé de résolution est obligatoire (8 caractères min.) pour passer en RESOLVED.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.runTicketAction(
      this.api.changeSupportTicketStatus(
        d.ticket.id,
        target,
        target === 'RESOLVED' ? f.resolutionSummary.trim() : null,
        f.reason.trim(),
        f.stepUp.trim(),
        newIdempotencyKey(),
      ),
      'Statut changé vers ' + target + '.',
      () => this.statusForm.set({ status: '', resolutionSummary: '', reason: '', stepUp: '' }),
    );
  }

  commentTicket(): void {
    const d = this.selected();
    const f = this.commentForm();
    if (!d || this.busy()) {
      return;
    }
    if (f.body.trim().length < 1) {
      this.error.set('Le commentaire est obligatoire.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.runTicketAction(
      this.api.commentSupportTicket(
        d.ticket.id,
        f.body.trim(),
        f.customerVisible,
        f.reason.trim(),
        f.stepUp.trim(),
        newIdempotencyKey(),
      ),
      'Commentaire ajouté.',
      () => this.commentForm.set({ body: '', customerVisible: false, reason: '', stepUp: '' }),
    );
  }

  recordSatisfaction(): void {
    const d = this.selected();
    const f = this.satisfactionForm();
    if (!d || this.busy()) {
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.runTicketAction(
      this.api.recordSupportSatisfaction(
        d.ticket.id,
        f.score,
        f.comment.trim() || null,
        f.reason.trim(),
        f.stepUp.trim(),
        newIdempotencyKey(),
      ),
      'Satisfaction enregistrée.',
      () => this.satisfactionForm.set({ score: 5, comment: '', reason: '', stepUp: '' }),
    );
  }

  private runTicketAction(
    request: ReturnType<ControlApi['assignSupportTicket']>,
    message: string,
    reset: () => void,
  ): void {
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    request.subscribe({
      next: (d) => {
        this.busy.set(false);
        reset();
        this.selectDetail(d);
        this.done(message);
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  private selectDetail(d: SupportTicketDetail): void {
    this.selected.set(d);
    this.diagnostics.set(null);
    this.actionTarget.set(null);
    this.consentForm.update((f) => ({ ...f, instanceId: d.ticket.instanceId || f.instanceId }));
    this.interventionForm.update((f) => ({ ...f, instanceId: d.ticket.instanceId || f.instanceId }));
    const activeAll = d.consents.find((c) => c.active && c.scope === 'ALL');
    this.remoteOpenForm.set({ ...EMPTY_REMOTE_OPEN, consentId: activeAll ? activeAll.id : '' });
    this.remoteCommandForm.set({ ...EMPTY_REMOTE_COMMAND });
    this.remoteAction.set(null);
    this.remoteDetail.set(null);
    this.remoteView.set(null);
    this.remoteCommandResult.set(null);
    this.loadRemoteSessions(d.ticket.id);
  }

  // ---- Diagnostic et interventions ----

  grantConsent(): void {
    const d = this.selected();
    const f = this.consentForm();
    if (!d || this.busy()) {
      return;
    }
    if (!/^[0-9a-fA-F-]{36}$/.test(f.instanceId.trim())) {
      this.error.set('Renseignez l’identifiant UUID de l’instance.');
      return;
    }
    const validUntil = localToIso(f.validUntil);
    if (!validUntil) {
      this.error.set('La date de fin de validité du consentement est obligatoire.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .grantSupportConsent(
        d.ticket.id,
        { instanceId: f.instanceId.trim(), scope: f.scope, validUntil, reason: f.reason.trim() },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.consentForm.update((v) => ({ ...v, reason: '', stepUp: '', validUntil: defaultConsentUntil() }));
          this.done('Consentement de diagnostic accordé.');
          this.openTicket(d.ticket.id);
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  loadDiagnostics(): void {
    const d = this.selected();
    if (!d || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.api.getSupportDiagnostics(d.ticket.id).subscribe({
      next: (diag) => {
        this.busy.set(false);
        this.diagnostics.set(diag);
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  createIntervention(): void {
    const d = this.selected();
    const f = this.interventionForm();
    if (!d || this.busy()) {
      return;
    }
    if (f.summary.trim().length < 8) {
      this.error.set('Le résumé de l’intervention doit contenir au moins 8 caractères.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createSupportIntervention(
        d.ticket.id,
        {
          kind: f.kind,
          instanceId: f.instanceId.trim() || null,
          summary: f.summary.trim(),
          startedAt: localToIso(f.startedAt),
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.interventionForm.update((v) => ({ ...v, summary: '', startedAt: '', reason: '', stepUp: '' }));
          this.done('Intervention planifiée.');
          this.openTicket(d.ticket.id);
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  // ---- Console de support distant ----

  loadRemoteSessions(ticketId: string): void {
    this.api.listRemoteSessions(ticketId).subscribe({
      next: (page) => this.remoteSessions.set(page.items),
      error: (err) => this.fail(err),
    });
  }

  openRemoteSession(): void {
    const d = this.selected();
    const f = this.remoteOpenForm();
    if (!d || this.busy()) {
      return;
    }
    if (!/^[0-9a-fA-F-]{36}$/.test(f.consentId.trim())) {
      this.error.set('Sélectionnez un consentement de diagnostic actif.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.openRemoteSession(
      d.ticket.id,
      { consentId: f.consentId.trim(), reason: f.reason.trim() },
      f.stepUp.trim(),
      newIdempotencyKey(),
    ).subscribe({
      next: (detail) => {
        this.busy.set(false);
        this.remoteDetail.set(detail);
        this.remoteView.set(null);
        this.remoteCommandResult.set(null);
        this.remoteOpenForm.update((v) => ({ ...v, reason: '', stepUp: '' }));
        this.done('Session distante ouverte jusqu’à ' + fmtDateTime(detail.session.expiresAt) + '.');
        this.refreshSelected(d.ticket.id);
        this.loadRemoteSessions(d.ticket.id);
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  loadRemoteSession(id: string): void {
    this.error.set('');
    this.api.getRemoteSession(id).subscribe({
      next: (detail) => {
        this.remoteDetail.set(detail);
        this.remoteView.set(null);
        this.remoteCommandResult.set(null);
      },
      error: (err) => this.fail(err),
    });
  }

  loadRemoteView(kind: string): void {
    const detail = this.remoteDetail();
    if (!detail || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.api.getRemoteView(detail.session.id, kind).subscribe({
      next: (view) => {
        this.busy.set(false);
        this.remoteView.set(view);
        this.api.getRemoteSession(detail.session.id).subscribe({
          next: (fresh) => this.remoteDetail.set(fresh),
          error: (err) => this.fail(err),
        });
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  requestRemoteCommand(): void {
    const detail = this.remoteDetail();
    const f = this.remoteCommandForm();
    if (!detail || !detail.session.active || this.busy()) {
      return;
    }
    if (!/^[0-9a-fA-F-]{36}$/.test(f.installationId.trim())) {
      this.error.set('Renseignez l’identifiant UUID de l’installation cible.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    const parameters: Record<string, unknown> =
      f.commandType === 'SYNC_NOW'
        ? { scope: 'ALL' }
        : f.commandType === 'COLLECT_TELEMETRY'
          ? { includeMetrics: true }
          : {};
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.requestRemoteCommand(
      detail.session.id,
      {
        installationId: f.installationId.trim(),
        commandType: f.commandType,
        parameters,
        reason: f.reason.trim(),
      },
      f.stepUp.trim(),
      newIdempotencyKey(),
    ).subscribe({
      next: (result) => {
        this.busy.set(false);
        this.remoteCommandResult.set(result);
        this.remoteCommandForm.update((v) => ({ ...v, reason: '', stepUp: '' }));
        this.done('Commande ' + result.commandType + ' émise (' + result.commandId + ').');
        this.api.getRemoteSession(detail.session.id).subscribe({
          next: (fresh) => this.remoteDetail.set(fresh),
          error: (err) => this.fail(err),
        });
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  pickRemoteAction(kind: 'end' | 'revoke', sessionId: string): void {
    this.remoteAction.set({ kind, sessionId });
    this.remoteActionForm.set({ sessionId, kind, reason: '', stepUp: '' });
    this.error.set('');
  }

  submitRemoteAction(): void {
    const ra = this.remoteAction();
    const f = this.remoteActionForm();
    if (!ra || this.busy()) {
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const request = ra.kind === 'end'
      ? this.api.endRemoteSession(ra.sessionId, f.reason.trim(), f.stepUp.trim(), newIdempotencyKey())
      : this.api.revokeRemoteSession(ra.sessionId, f.reason.trim(), f.stepUp.trim(), newIdempotencyKey());
    request.subscribe({
      next: (detail) => {
        this.busy.set(false);
        this.remoteAction.set(null);
        this.remoteDetail.set(detail);
        this.remoteView.set(null);
        this.done(ra.kind === 'end' ? 'Session distante terminée.' : 'Session distante révoquée.');
        this.refreshSelected(detail.session.ticketId);
        this.loadRemoteSessions(detail.session.ticketId);
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  private refreshSelected(ticketId: string): void {
    this.api.getSupportTicket(ticketId).subscribe({
      next: (d) => {
        this.selected.set(d);
        const activeAll = d.consents.find((c) => c.active && c.scope === 'ALL');
        if (!this.remoteOpenForm().consentId && activeAll) {
          this.remoteOpenForm.update((f) => ({ ...f, consentId: activeAll.id }));
        }
      },
      error: (err) => this.fail(err),
    });
  }

  // ---- Documentation ----

  createArticle(): void {
    if (this.busy()) {
      return;
    }
    const f = this.articleForm();
    if (!/^[a-z][a-z0-9-]{1,59}$/.test(f.slug.trim()) || f.title.trim().length < 3 || f.body.trim().length < 8) {
      this.error.set('Slug (a-z, 0-9, tirets), titre (3 caractères min.) et contenu (8 caractères min.) sont obligatoires.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createSupportArticle(
        {
          slug: f.slug.trim().toLowerCase(),
          title: f.title.trim(),
          body: f.body.trim(),
          audience: f.audience,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (a) => {
          this.busy.set(false);
          this.articleForm.set({ slug: '', title: '', body: '', audience: 'INTERNAL', reason: '', stepUp: '' });
          this.done('Article « ' + a.slug + ' » créé en brouillon.');
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  // ---- Actions génériques ----

  actionTitle(kind: ActionKind): string {
    switch (kind) {
      case 'consent-revoke':
        return 'Révoquer le consentement de diagnostic (L2)';
      case 'intervention-complete':
        return 'Terminer l’intervention (L2)';
      case 'intervention-cancel':
        return 'Annuler l’intervention (L2)';
      case 'article-publish':
        return 'Publier l’article (L2)';
      case 'article-withdraw':
        return 'Retirer l’article (L2)';
    }
  }

  pickAction(kind: ActionKind, id: string, ticketId: string, label: string): void {
    this.actionTarget.set({ kind, id, ticketId, label });
    this.actionForm.set({ ...EMPTY_ACTION });
    this.error.set('');
  }

  submitAction(): void {
    const target = this.actionTarget();
    const f = this.actionForm();
    if (!target || this.busy()) {
      return;
    }
    if (target.kind === 'intervention-complete' && f.report.trim().length < 8) {
      this.error.set('Le compte rendu doit contenir au moins 8 caractères.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    const reason = f.reason.trim();
    const stepUp = f.stepUp.trim();
    const key = newIdempotencyKey();
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const finish = (message: string) => {
      this.actionTarget.set(null);
      this.busy.set(false);
      if (target.ticketId) {
        this.openTicket(target.ticketId);
      }
      this.done(message);
      this.reload();
    };
    const failAction = (err: unknown) => {
      this.busy.set(false);
      this.fail(err);
    };
    switch (target.kind) {
      case 'consent-revoke':
        this.api.revokeSupportConsent(target.id, reason, stepUp, key).subscribe({
          next: () => finish('Consentement révoqué.'),
          error: failAction,
        });
        return;
      case 'intervention-complete':
        this.api
          .completeSupportIntervention(target.id, f.report.trim(), localToIso(f.endedAt), reason, stepUp, key)
          .subscribe({
            next: () => finish('Intervention terminée, compte rendu enregistré.'),
            error: failAction,
          });
        return;
      case 'intervention-cancel':
        this.api.cancelSupportIntervention(target.id, reason, stepUp, key).subscribe({
          next: () => finish('Intervention annulée.'),
          error: failAction,
        });
        return;
      case 'article-publish':
        this.api.publishSupportArticle(target.id, reason, stepUp, key).subscribe({
          next: (a) => finish('Article « ' + a.slug + ' » publié.'),
          error: failAction,
        });
        return;
      case 'article-withdraw':
        this.api.withdrawSupportArticle(target.id, reason, stepUp, key).subscribe({
          next: (a) => finish('Article « ' + a.slug + ' » retiré.'),
          error: failAction,
        });
        return;
    }
  }

  // ---- Historique ----

  searchHistory(): void {
    const id = this.historyCustomerId().trim();
    if (!/^[0-9a-fA-F-]{36}$/.test(id)) {
      this.error.set('Renseignez l’identifiant UUID du client.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.api.getSupportCustomerHistory(id).subscribe({
      next: (h) => {
        this.busy.set(false);
        this.history.set(h);
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  private validCommon(reason: string, stepUp: string): boolean {
    if (reason.trim().length < 8) {
      this.error.set('Le motif doit contenir au moins 8 caractères.');
      return false;
    }
    if (!/^[0-9]{6}$/.test(stepUp.trim())) {
      this.error.set('Le code TOTP (6 chiffres) est obligatoire.');
      return false;
    }
    return true;
  }

  private done(message: string): void {
    this.error.set('');
    this.info.set(message);
  }

  private fail(err: unknown): void {
    if (isUnauthorized(err)) {
      this.auth.clear();
      void this.router.navigateByUrl('/login');
      return;
    }
    this.error.set(problemMessage(err));
  }
}
