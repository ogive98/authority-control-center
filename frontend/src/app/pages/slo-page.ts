import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  AlertChannelsView,
  AlertDeliveryView,
  ControlApi,
  ExternalSupervisionStatus,
  PraStatus,
  RetentionStatus,
  SloLatencyView,
  SloOverview,
  SloSeriesPoint,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDateTime, fmtDurationMs, isUnauthorized, severityTone } from '../core/ui';

@Component({
  selector: 'cc-slo-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>SLO — mesure continue</h1>
        <p>
          Indicateurs transverses de la plateforme : disponibilité de la sonde de santé, latence
          p95 conservatrice (borne supérieure d’histogramme) de la connexion, du battement signé et
          du retrait de licence, fraîcheur des sauvegardes et des exercices de restauration.
        </p>
      </div>
      <div class="ops-actions">
        <div class="filter-row">
          <label for="slo-window">Fenêtre</label>
          <select id="slo-window" name="window" [ngModel]="windowKey()" (ngModelChange)="onWindowChange($event)">
            <option value="1h">1 heure</option>
            <option value="24h">24 heures</option>
            <option value="7d">7 jours</option>
            <option value="28d">28 jours</option>
          </select>
        </div>
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }

    @if (overview(); as ov) {
      <div class="kpi-grid">
        <article class="metric-card">
          <div class="metric-head">
            <h2>Disponibilité (sonde santé)</h2>
            <span [class]="badgeClass(statusTone(ov.availability.status))">{{ statusLabel(ov.availability.status) }}</span>
          </div>
          <div class="metric-value">
            {{ ov.availability.availabilityPercent !== null && ov.availability.availabilityPercent !== undefined ? ov.availability.availabilityPercent + '%' : '—' }}
            <small>cible ≥ {{ ov.targets.availabilityPercent }}% · {{ ov.availability.samples }} OK · {{ ov.availability.errors }} erreurs</small>
          </div>
          <div class="meter" aria-label="Disponibilité">
            <span
              [class]="'seg ' + statusTone(ov.availability.status)"
              [style.width.%]="availabilityWidth(ov)"
            ></span>
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Budget d’erreur restant</span>
              <span><strong>{{ fmtPercent(ov.availability.errorBudgetRemainingPercent) }}</strong></span>
            </div>
            <div class="metric-row">
              <span>Budget 28 jours</span>
              <span>{{ ov.targets.errorBudgetMinutes28d }} min</span>
            </div>
            <div class="metric-row">
              <span>Fenêtre</span>
              <span>{{ ov.window.key }} · pas {{ stepLabel(ov.window.stepSeconds) }}</span>
            </div>
          </div>
        </article>

        @for (l of ov.latencies; track l.endpoint) {
          <article class="metric-card">
            <div class="metric-head">
              <h2>{{ endpointLabel(l.endpoint) }}</h2>
              <span [class]="badgeClass(statusTone(l.status))">{{ statusLabel(l.status) }}</span>
            </div>
            <div class="metric-value">
              {{ fmtMs(l.p95Ms) }}<small>p95 conservateur · cible &lt; {{ l.targetP95Ms }} ms</small>
            </div>
            <div class="meter" [title]="'p95 ' + fmtMs(l.p95Ms) + ' / cible ' + l.targetP95Ms + ' ms'">
              <span [class]="'seg ' + statusTone(l.status)" [style.width.%]="latencyWidth(l)"></span>
            </div>
            <div class="metric-rows">
              <div class="metric-row">
                <span>p50 / p99 / max</span>
                <span>{{ fmtMs(l.p50Ms) }} / {{ fmtMs(l.p99Ms) }} / {{ fmtMs(l.maxMs) }}</span>
              </div>
              <div class="metric-row">
                <span>Requêtes OK / erreurs</span>
                <span>{{ l.requests }} / {{ l.errors }} ({{ l.errorRatePercent }}%)</span>
              </div>
              <div class="metric-row">
                <span class="mono">{{ l.method }} {{ l.path }}</span>
              </div>
            </div>
          </article>
        }

        <article class="metric-card">
          <div class="metric-head">
            <h2>Sauvegarde</h2>
            <span [class]="badgeClass(statusTone(ov.backup.status))">{{ statusLabel(ov.backup.status) }}</span>
          </div>
          <div class="metric-value">
            {{ ov.backup.ageHours !== null && ov.backup.ageHours !== undefined ? ov.backup.ageHours + ' h' : '—' }}
            <small>ancienneté · max {{ ov.backup.maxAgeHours }} h</small>
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Dernière sauvegarde</span>
              <span>{{ fmtDateTime(ov.backup.lastBackupAt) }}</span>
            </div>
            <div class="metric-row">
              <span>Schéma / fichier</span>
              <span class="mono">{{ ov.backup.schemaVersion ?? '—' }} · {{ ov.backup.file || '—' }}</span>
            </div>
            <div class="metric-row">
              <span>Source</span>
              <span>{{ ov.backup.configured ? 'manifestes cc-backup-*.json' : 'répertoire non configuré' }}</span>
            </div>
          </div>
        </article>

        <article class="metric-card">
          <div class="metric-head">
            <h2>Restauration</h2>
            <span [class]="badgeClass(statusTone(ov.restore.status))">{{ statusLabel(ov.restore.status) }}</span>
          </div>
          <div class="metric-value">
            {{ ov.restore.ageDays !== null && ov.restore.ageDays !== undefined ? ov.restore.ageDays + ' j' : '—' }}
            <small>ancienneté · max {{ ov.restore.maxAgeDays }} j</small>
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Dernier exercice</span>
              <span>{{ fmtDateTime(ov.restore.lastRestoreAt) }}</span>
            </div>
            <div class="metric-row">
              <span>Durée mesurée</span>
              <span>{{ fmtSeconds(ov.restore.durationSeconds) }} / {{ fmtSeconds(ov.restore.maxDurationSeconds) }} max</span>
            </div>
            <div class="metric-row">
              <span>Source</span>
              <span>{{ ov.restore.configured ? 'manifestes restore-*.json' : 'répertoire non configuré' }}</span>
            </div>
          </div>
        </article>
      </div>

      <section class="card">
        <div class="card-head">
          <h2>Plan de reprise (PRA)</h2>
          @if (pra(); as p) {
            <div class="chips">
              <span [class]="badgeClass(statusTone(p.state))">{{ statusLabel(p.state) }}</span>
              <button class="btn ghost small" type="button" (click)="loadPra()" [disabled]="praLoading()">Actualiser</button>
            </div>
          }
        </div>
        @if (pra(); as p) {
          <div class="chips">
            <span class="badge">RPO : {{ p.plan.rpoHours }} h</span>
            <span class="badge">RTO : {{ fmtSeconds(p.plan.rtoSeconds) }}</span>
            <span class="badge">Exercice de restauration max : {{ p.plan.restoreMaxAgeDays }} j</span>
            <span [class]="p.configured ? 'badge ok' : 'badge edition'">{{ p.configured ? 'répertoire de statut configuré' : 'répertoire de statut non configuré' }}</span>
          </div>
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr><th>Contrôle</th><th>Statut</th><th>Constat</th></tr>
              </thead>
              <tbody>
                @for (c of p.checks; track c.key) {
                  <tr>
                    <td class="mono small">{{ c.key }}</td>
                    <td><span [class]="badgeClass(statusTone(c.status))">{{ statusLabel(c.status) }}</span></td>
                    <td class="small">{{ c.message }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          @if (p.lastRun; as run) {
            <p class="hint">
              Dernière exécution planifiée : {{ fmtDateTime(run.startedAt) }} · {{ statusLabel(run.status) }}
              · code {{ run.exitCode ?? '—' }} · {{ run.archiveFile || '—' }} · schéma {{ run.schemaVersion ?? '—' }}
              · empreinte {{ run.checksumVerified ? 'vérifiée' : 'non vérifiée' }}{{ run.errorCode ? ' · erreur ' + run.errorCode : '' }}
            </p>
          } @else {
            <p class="hint">Aucune exécution planifiée enregistrée.</p>
          }
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr><th>Exécution</th><th>Début</th><th>Statut</th><th>Code</th><th>Archive</th><th>Schéma</th><th>Empreinte</th><th>Durée</th><th>Conservées / purgées</th><th>Erreur</th></tr>
              </thead>
              <tbody>
                @for (run of p.recentRuns; track run.runId) {
                  <tr>
                    <td class="mono small">{{ run.runId }}</td>
                    <td class="small">{{ fmtDateTime(run.startedAt) }}</td>
                    <td><span [class]="badgeClass(statusTone(run.status))">{{ statusLabel(run.status) }}</span></td>
                    <td class="small">{{ run.exitCode ?? '—' }}</td>
                    <td class="mono small">{{ run.archiveFile || '—' }}</td>
                    <td class="small">{{ run.schemaVersion ?? '—' }}</td>
                    <td class="small">{{ run.checksumVerified ? 'vérifiée' : 'non vérifiée' }}</td>
                    <td class="small">{{ fmtMs(run.durationMs) }}</td>
                    <td class="small">{{ run.retainedArchives ?? '—' }} / {{ run.prunedArchives ?? '—' }}</td>
                    <td class="small">{{ run.errorCode || '—' }}</td>
                  </tr>
                } @empty {
                  <tr><td colspan="10" class="small">Aucune exécution planifiée enregistrée.</td></tr>
                }
              </tbody>
            </table>
          </div>
          <p class="hint">
            Lecture seule : synthèse des manifestes non secrets déposés dans <span class="mono">CC_SLO_STATUS_DIR</span>
            (<span class="mono">cc-backup-*.json</span>, <span class="mono">restore-*.json</span>,
            <span class="mono">backup-run-*.json</span>). Aucune phrase secrète ni clé n’est exposée ;
            la restauration et le retour arrière s’exécutent côté hôte avec le runbook PRA.
          </p>
        } @else {
          <p class="empty">{{ praLoading() ? 'Chargement du plan de reprise…' : 'Statut PRA indisponible.' }}</p>
        }
        @if (praError()) {
          <p class="alert error" role="alert">{{ praError() }}</p>
        }
      </section>

      <section class="card">
        <div class="card-head">
          <h2>Supervision externe</h2>
          @if (external(); as ex) {
            <div class="chips">
              <span [class]="badgeClass(statusTone(ex.state))">{{ statusLabel(ex.state) }}</span>
              <button class="btn ghost small" type="button" (click)="loadExternal()" [disabled]="externalLoading()">Actualiser</button>
            </div>
          }
        </div>
        @if (external(); as ex) {
          <div class="chips">
            <span [class]="ex.configured ? 'badge ok' : 'badge edition'">{{ ex.configured ? 'sonde externe attendue' : 'sonde externe non configurée' }}</span>
            <span class="badge">Âge max : {{ fmtSeconds(ex.maxAgeSeconds) }}</span>
            <span class="badge">Relevés 24 h : {{ ex.probes24h }} · OK {{ ex.up24h }} · DOWN {{ ex.down24h }}</span>
            <span class="badge">Disponibilité externe : {{ fmtPercent(ex.availabilityPercent24h) }}</span>
            <span class="badge">Échecs consécutifs : {{ ex.consecutiveFailures }}</span>
          </div>
          @if (ex.latest; as latest) {
            <p class="hint">
              Dernier relevé : {{ fmtDateTime(latest.checkedAt) }} · sonde <span class="mono">{{ latest.probeId }}</span>
              · {{ statusLabel(latest.status) }} · HTTP {{ latest.httpStatus ?? '—' }} · {{ fmtMs(latest.latencyMs) }}
              · cible <span class="mono">{{ latest.target || '—' }}</span>
              · chien de garde {{ latest.heartbeatStatus || '—' }}{{ latest.errorCode ? ' · erreur ' + latest.errorCode : '' }}
            </p>
          } @else {
            <p class="hint">Aucun relevé de sonde externe enregistré.</p>
          }
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr><th>Relevé</th><th>Sonde</th><th>Cible</th><th>Statut</th><th>HTTP</th><th>Latence</th><th>Erreur</th><th>Chien de garde</th></tr>
              </thead>
              <tbody>
                @for (probe of ex.recent; track probe.runId) {
                  <tr>
                    <td class="small">{{ fmtDateTime(probe.checkedAt) }}</td>
                    <td class="mono small">{{ probe.probeId }}</td>
                    <td class="mono small">{{ probe.target || '—' }}</td>
                    <td><span [class]="badgeClass(statusTone(probe.status))">{{ statusLabel(probe.status) }}</span></td>
                    <td class="small">{{ probe.httpStatus ?? '—' }}</td>
                    <td class="small">{{ fmtMs(probe.latencyMs) }}</td>
                    <td class="small">{{ probe.errorCode || '—' }}</td>
                    <td class="small">{{ probe.heartbeatStatus || '—' }}</td>
                  </tr>
                } @empty {
                  <tr><td colspan="8" class="small">Aucun relevé enregistré.</td></tr>
                }
              </tbody>
            </table>
          </div>
          <p class="hint">
            Lecture seule des manifestes non secrets <span class="mono">external-probe-*.json</span> déposés par la
            sonde hors processus (<span class="mono">tools/supervision/cc-external-probe.sh</span>, timer systemd
            <span class="mono">cc-external-probe.timer</span>). Aucune URL complète, requête ou jeton n’est exposé.
            États : <span class="mono">UP</span>, <span class="mono">DOWN</span>, <span class="mono">STALE</span>,
            <span class="mono">MISSING</span> (si <span class="mono">CC_EXTERNAL_SUPERVISION_REQUIRED=true</span>),
            <span class="mono">NOT_CONFIGURED</span>.
          </p>
        } @else {
          <p class="empty">{{ externalLoading() ? 'Chargement de la supervision externe…' : 'Supervision externe indisponible.' }}</p>
        }
        @if (externalError()) {
          <p class="alert error" role="alert">{{ externalError() }}</p>
        }
      </section>

      <section class="card">
        <div class="card-head">
          <h2>Alertes SLO ({{ ov.alerts.length }})</h2>
          <div class="chips">
            <span class="badge danger">CRITICAL · {{ alertCount(ov, 'CRITICAL') }}</span>
            <span class="badge warn">WARN · {{ alertCount(ov, 'WARN') }}</span>
            <span class="badge edition">INFO · {{ alertCount(ov, 'INFO') }}</span>
          </div>
        </div>
        @if (ov.alerts.length === 0) {
          <p class="empty">Aucune alerte : les SLO et l’exploitation sont dans les cibles.</p>
        } @else {
          <div class="severity-list">
            @for (a of ov.alerts; track a.code + a.subjectId + a.severity) {
              <div [class]="'severity-item ' + a.severity">
                <span [class]="badgeClass(severityTone(a.severity))">{{ a.severity }}</span>
                <span class="mono">{{ a.code }}</span>
                <span class="subject">{{ a.subjectLabel }}</span>
                <span class="slo-message">{{ a.message }}</span>
                <span class="when">{{ fmtDateTime(a.observedAt) }}</span>
              </div>
            }
          </div>
        }
        <p class="hint">
          Les alertes non INFO sont aussi journalisées côté serveur (SLO_ALERT) à chaque changement,
          sans attendre l’ouverture de la console.
        </p>
      </section>

      <section class="card">
        <div class="card-head">
          <h2>Canaux d’alerte</h2>
          <button class="btn ghost small" type="button" (click)="loadAlerts()" [disabled]="alertsLoading()">Actualiser</button>
        </div>
        @if (channels(); as ch) {
          <div class="chips">
            @for (c of ch.channels; track c.key) {
              <span [class]="c.configured ? 'badge ok' : 'badge edition'">{{ c.key }} · {{ c.configured ? 'actif' : 'non configuré' }} — {{ c.detail }}</span>
            }
            <span class="badge">Répétition : {{ fmtSeconds(ch.repeatIntervalSeconds) }} · relance : {{ fmtSeconds(ch.retryDelaySeconds) }} · tentatives max : {{ ch.maxAttempts }}</span>
          </div>
        }
        @if (info()) {
          <p class="alert success">{{ info() }}</p>
        }
        @if (alertsError()) {
          <p class="alert error" role="alert">{{ alertsError() }}</p>
        }
        @if (canWrite()) {
          <form class="ops-form" (ngSubmit)="sendTest()">
            <div class="field span2">
              <label for="al-reason">Motif du test * (8 caractères min.)</label>
              <input id="al-reason" name="alReason" maxlength="500" [ngModel]="alertReason()" (ngModelChange)="alertReason.set($event)" />
            </div>
            <div class="field">
              <label for="al-stepup">Code TOTP *</label>
              <input id="al-stepup" name="alStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="alertStepUp()" (ngModelChange)="alertStepUp.set($event)" />
            </div>
            <div class="form-actions">
              <button class="btn small" type="submit" [disabled]="alertsLoading()">Envoyer une alerte de test</button>
            </div>
          </form>
        }
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr><th>Date</th><th>Canal</th><th>Code</th><th>Sévérité</th><th>Tentative</th><th>Statut</th><th>HTTP</th><th>Durée</th><th>Erreur</th></tr>
            </thead>
            <tbody>
              @for (d of deliveries(); track d.id) {
                <tr>
                  <td class="small">{{ fmtDateTime(d.createdAt) }}</td>
                  <td><span class="badge">{{ d.channel }}</span></td>
                  <td class="mono small">{{ d.alertCode }}</td>
                  <td><span [class]="badgeClass(severityTone(d.severity))">{{ d.severity }}</span></td>
                  <td>{{ d.attempt }}</td>
                  <td><span [class]="d.status === 'SENT' ? 'badge ok' : 'badge danger'">{{ d.status }}</span></td>
                  <td class="small">{{ d.httpStatus ?? '—' }}</td>
                  <td class="small">{{ fmtMs(d.durationMs) }}</td>
                  <td class="small">{{ d.error || '—' }}</td>
                </tr>
              } @empty {
                <tr><td colspan="9" class="small">Aucune livraison d’alerte enregistrée.</td></tr>
              }
            </tbody>
          </table>
        </div>
        <p class="hint">
          Webhook sortant signé HMAC-SHA256 (<span class="mono">X-CC-Signature</span>, <span class="mono">X-CC-Timestamp</span>,
          <span class="mono">X-CC-Alert-Id</span>). Les alertes non INFO sont dédupliquées par code/sujet/sévérité
          (répétition après l’intervalle), avec relances en cas d’échec HTTP. Les métriques Prometheus sont exposées
          sur <span class="mono">/control/v1/metrics/prometheus</span> si <span class="mono">CC_METRICS_SCRAPE_TOKEN</span> est défini.
        </p>
      </section>

      <section class="card">
        <div class="card-head">
          <h2>Rétention d’exploitation</h2>
          <button class="btn ghost small" type="button" (click)="loadRetention()" [disabled]="retentionLoading()">Actualiser</button>
        </div>
        @if (retention(); as r) {
          <div class="chips">
            <span [class]="r.enabled ? 'badge ok' : 'badge edition'">{{ r.enabled ? 'purge planifiée active' : 'purge planifiée désactivée' }}</span>
            <span class="badge">Intervalle : {{ fmtSeconds(r.purgeIntervalSeconds) }}</span>
            <span class="badge">Lot max : {{ r.batchSize }} lignes / cible</span>
          </div>
          @if (r.lastRun; as last) {
            <p class="hint">
              Dernière purge : {{ fmtDateTime(last.occurredAt) }} · {{ last.actorType }}
              {{ last.actorId ? '(' + last.actorId + ')' : '' }} · {{ last.metadata['total'] ?? '0' }} lignes supprimées.
            </p>
          } @else {
            <p class="hint">Aucune purge journalisée pour l’instant.</p>
          }
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr><th>Donnée périssable</th><th>Table</th><th>Rétention</th><th>Lignes éligibles</th></tr>
              </thead>
              <tbody>
                @for (t of r.targets; track t.key) {
                  <tr>
                    <td>{{ targetLabel(t.key) }}</td>
                    <td class="mono small">{{ t.table }}</td>
                    <td>{{ fmtDays(t.retentionSeconds) }}</td>
                    <td><strong>{{ t.eligibleRows }}</strong></td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          @if (retentionInfo()) {
            <p class="alert success">{{ retentionInfo() }}</p>
          }
          @if (retentionError()) {
            <p class="alert error" role="alert">{{ retentionError() }}</p>
          }
          @if (canAdmin()) {
            <form class="ops-form" (ngSubmit)="purgeRetention()">
              <div class="field span2">
                <label for="ret-reason">Motif de la purge * (8 caractères min.)</label>
                <input id="ret-reason" name="retReason" maxlength="500" [ngModel]="purgeReason()" (ngModelChange)="purgeReason.set($event)" />
              </div>
              <div class="field">
                <label for="ret-stepup">Code TOTP *</label>
                <input id="ret-stepup" name="retStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [ngModel]="purgeStepUp()" (ngModelChange)="purgeStepUp.set($event)" />
              </div>
              <div class="form-actions">
                <button class="btn small" type="submit" [disabled]="retentionLoading()">Purger maintenant</button>
              </div>
            </form>
          }
          <p class="hint">
            Purge manuelle ADMIN sous double contrôle simple (step-up TOTP + clé d’idempotence), journalisée
            (<span class="mono">RETENTION_PURGED</span>) et rejouable à l’identique. Seules les données périssables
            déjà mortes sont supprimées ; jamais l’audit, les opérations, les licences ni les entitlements. Les
            agrégats SLO minute sont purgés séparément (rétention 35 jours).
          </p>
        } @else {
          <p class="empty">{{ retentionLoading() ? 'Chargement de la rétention…' : 'Statut de rétention indisponible.' }}</p>
        }
      </section>

      @defer (on viewport) {
        <section class="card">
          <div class="card-head">
            <h2>Disponibilité par pas ({{ ov.window.key }})</h2>
            <span class="badge edition">cible ≥ {{ ov.targets.availabilityPercent }}%</span>
          </div>
          @if (availabilityPoints(ov).length === 0) {
            <p class="empty">Aucun échantillon sur la fenêtre.</p>
          } @else {
            <div class="bars">
              @for (p of availabilityPoints(ov); track p.at) {
                <div class="bar-row">
                  <span class="bar-day">{{ pointLabel(ov, p.at) }}</span>
                  <div class="bar-tracks">
                    <div class="bar-track" [title]="'Disponibilité ' + p.value + '%'">
                      <span [class]="'bar ' + p.tone" [style.width.%]="p.width"></span>
                    </div>
                  </div>
                  <span class="bar-nums">{{ p.value }}% · {{ p.requests }} sondes</span>
                </div>
              }
            </div>
          }
        </section>

        <section class="card">
          <div class="card-head">
            <h2>Séries p95 par endpoint ({{ ov.window.key }})</h2>
            <div class="chips">
              @for (l of ov.latencies; track l.endpoint) {
                <span [class]="badgeClass(statusTone(l.status))">{{ l.endpoint }} · {{ fmtMs(l.p95Ms) }}</span>
              }
            </div>
          </div>
          <div class="slo-series">
            @for (l of ov.latencies; track l.endpoint) {
              <div class="slo-series-block">
                <h3>{{ endpointLabel(l.endpoint) }} — p95 (cible {{ l.targetP95Ms }} ms)</h3>
                @if (latencyPoints(ov, l).length === 0) {
                  <p class="empty">Aucun échantillon sur la fenêtre.</p>
                } @else {
                  <div class="bars">
                    @for (p of latencyPoints(ov, l); track p.at) {
                      <div class="bar-row">
                        <span class="bar-day">{{ pointLabel(ov, p.at) }}</span>
                        <div class="bar-tracks">
                          <div class="bar-track" [title]="'p95 ' + fmtMs(p.value)">
                            <span [class]="'bar ' + p.tone" [style.width.%]="p.width"></span>
                          </div>
                        </div>
                        <span class="bar-nums">{{ fmtMs(p.value) }}</span>
                      </div>
                    }
                  </div>
                }
              </div>
            }
          </div>
          <p class="hint">
            Barres normalisées sur 2 × la cible (p95 conservateur, borne supérieure du bucket
            d’histogramme) ; rouge au-delà de la cible. Pas de 1 min (1 h), 10 min (24 h), 1 h (7 j),
            6 h (28 j).
          </p>
        </section>

        <section class="card">
          <h2>Détail des latences</h2>
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Endpoint</th>
                  <th>Statut</th>
                  <th>p50</th>
                  <th>p95</th>
                  <th>p99</th>
                  <th>Max</th>
                  <th>Cible p95</th>
                  <th>OK / erreurs</th>
                  <th>Taux d’erreur</th>
                </tr>
              </thead>
              <tbody>
                @for (l of ov.latencies; track l.endpoint) {
                  <tr>
                    <td>
                      <strong>{{ endpointLabel(l.endpoint) }}</strong>
                      <div class="small muted mono">{{ l.method }} {{ l.path }}</div>
                    </td>
                    <td>
                      <span [class]="badgeClass(statusTone(l.status))">{{ statusLabel(l.status) }}</span>
                    </td>
                    <td>{{ fmtMs(l.p50Ms) }}</td>
                    <td>{{ fmtMs(l.p95Ms) }}</td>
                    <td>{{ fmtMs(l.p99Ms) }}</td>
                    <td>{{ fmtMs(l.maxMs) }}</td>
                    <td>{{ l.targetP95Ms }} ms</td>
                    <td>{{ l.requests }} / {{ l.errors }}</td>
                    <td>{{ l.errorRatePercent }}%</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </section>
      } @placeholder {
        <section class="card">
          <p class="empty">Séries et détail chargés à l’affichage…</p>
        </section>
      }

      <p class="hint">
        Instantané généré le {{ fmtDateTime(ov.generatedAt) }} — échantillonnage en mémoire par minute,
        agrégats persistés dans <span class="mono">cc_slo_minute</span> (rétention 35 jours). Sources :
        sondes santé, connexions, battements signés, retraits de licence et manifestes
        <span class="mono">CC_SLO_STATUS_DIR</span>.
      </p>
    } @else if (!error()) {
      <p class="empty">Chargement de la mesure SLO…</p>
    }
  `,
})
export class SloPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly overview = signal<SloOverview | null>(null);
  readonly windowKey = signal('24h');
  readonly loading = signal(false);
  readonly error = signal('');
  readonly channels = signal<AlertChannelsView | null>(null);
  readonly deliveries = signal<AlertDeliveryView[]>([]);
  readonly alertsLoading = signal(false);
  readonly alertsError = signal('');
  readonly info = signal('');
  readonly alertReason = signal('');
  readonly alertStepUp = signal('');
  readonly retention = signal<RetentionStatus | null>(null);
  readonly retentionLoading = signal(false);
  readonly retentionError = signal('');
  readonly retentionInfo = signal('');
  readonly purgeReason = signal('');
  readonly purgeStepUp = signal('');
  readonly pra = signal<PraStatus | null>(null);
  readonly praLoading = signal(false);
  readonly praError = signal('');
  readonly external = signal<ExternalSupervisionStatus | null>(null);
  readonly externalLoading = signal(false);
  readonly externalError = signal('');

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly severityTone = severityTone;

  private seq = 0;

  constructor() {
    this.reload();
    this.loadAlerts();
    this.loadRetention();
  }

  canWrite(): boolean {
    return this.auth.permissions().includes('write');
  }

  canAdmin(): boolean {
    return this.auth.permissions().includes('admin');
  }

  loadExternal(): void {
    this.externalLoading.set(true);
    this.externalError.set('');
    this.api.externalSupervisionStatus().subscribe({
      next: (status) => {
        this.external.set(status);
        this.externalLoading.set(false);
      },
      error: (err) => {
        this.externalLoading.set(false);
        if (isUnauthorized(err)) {
          this.auth.clear();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.externalError.set(problemMessage(err));
      },
    });
  }

  loadPra(): void {
    this.praLoading.set(true);
    this.praError.set('');
    this.api.praStatus().subscribe({
      next: (status) => {
        this.pra.set(status);
        this.praLoading.set(false);
      },
      error: (err) => {
        this.praLoading.set(false);
        if (isUnauthorized(err)) {
          this.auth.clear();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.praError.set(problemMessage(err));
      },
    });
  }

  loadRetention(): void {
    this.retentionLoading.set(true);
    this.retentionError.set('');
    this.api.retentionStatus().subscribe({
      next: (status) => {
        this.retention.set(status);
        this.retentionLoading.set(false);
      },
      error: (err) => {
        this.retentionLoading.set(false);
        if (isUnauthorized(err)) {
          this.auth.clear();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.retentionError.set(problemMessage(err));
      },
    });
  }

  purgeRetention(): void {
    if (this.retentionLoading()) {
      return;
    }
    const reason = this.purgeReason().trim();
    const stepUp = this.purgeStepUp().trim();
    if (reason.length < 8) {
      this.retentionError.set('Le motif doit contenir au moins 8 caractères.');
      return;
    }
    if (!/^[0-9]{6}$/.test(stepUp)) {
      this.retentionError.set('Le code TOTP (6 chiffres) est obligatoire.');
      return;
    }
    this.retentionLoading.set(true);
    this.retentionError.set('');
    this.retentionInfo.set('');
    this.api.purgeRetention(reason, stepUp, newIdempotencyKey()).subscribe({
      next: (result) => {
        this.retentionLoading.set(false);
        this.purgeReason.set('');
        this.purgeStepUp.set('');
        this.retentionInfo.set('Purge effectuée : ' + result.total + ' lignes supprimées (journalisée et rejouable).');
        this.loadRetention();
      },
      error: (err) => {
        this.retentionLoading.set(false);
        if (isUnauthorized(err)) {
          this.auth.clear();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.retentionError.set(problemMessage(err));
      },
    });
  }

  targetLabel(key: string): string {
    switch (key) {
      case 'loginAttempts':
        return 'Tentatives de connexion';
      case 'operatorSessions':
        return 'Sessions opérateur';
      case 'portalSessions':
        return 'Sessions portail';
      case 'oidcAuthCodes':
        return 'Codes d’autorisation OIDC';
      case 'oidcRefreshTokens':
        return 'Jetons de rafraîchissement OIDC';
      case 'alertDeliveries':
        return 'Livraisons d’alertes';
      default:
        return key;
    }
  }

  fmtDays(seconds: number): string {
    const days = Math.round(seconds / 86400);
    return days + ' j';
  }

  loadAlerts(): void {
    this.alertsLoading.set(true);
    this.alertsError.set('');
    this.api.getAlertChannels().subscribe({
      next: (channels) => {
        this.channels.set(channels);
        this.alertsLoading.set(false);
      },
      error: (err) => {
        this.alertsLoading.set(false);
        this.alertsError.set(problemMessage(err));
      },
    });
    this.api.listAlertDeliveries(50).subscribe({
      next: (page) => this.deliveries.set(page.items),
      error: (err) => this.alertsError.set(problemMessage(err)),
    });
  }

  sendTest(): void {
    if (this.alertsLoading()) {
      return;
    }
    const reason = this.alertReason().trim();
    const stepUp = this.alertStepUp().trim();
    if (reason.length < 8) {
      this.alertsError.set('Le motif doit contenir au moins 8 caractères.');
      return;
    }
    if (!/^[0-9]{6}$/.test(stepUp)) {
      this.alertsError.set('Le code TOTP (6 chiffres) est obligatoire.');
      return;
    }
    this.alertsLoading.set(true);
    this.alertsError.set('');
    this.info.set('');
    this.api.sendAlertTest(reason, stepUp, newIdempotencyKey()).subscribe({
      next: (delivery) => {
        this.alertsLoading.set(false);
        this.alertReason.set('');
        this.alertStepUp.set('');
        this.info.set('Alerte de test ' + delivery.status + (delivery.httpStatus ? ' (HTTP ' + delivery.httpStatus + ')' : '') + '.');
        this.loadAlerts();
      },
      error: (err) => {
        this.alertsLoading.set(false);
        this.alertsError.set(problemMessage(err));
      },
    });
  }

  onWindowChange(value: string): void {
    this.windowKey.set(value);
    this.reload();
  }

  reload(): void {
    const seq = ++this.seq;
    this.loading.set(true);
    this.error.set('');
    this.loadPra();
    this.loadExternal();
    this.api.getSloOverview(this.windowKey()).subscribe({
      next: (overview) => {
        if (seq !== this.seq) {
          return;
        }
        this.overview.set(overview);
        this.loading.set(false);
      },
      error: (err) => {
        if (seq !== this.seq) {
          return;
        }
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  private fail(err: unknown): void {
    if (isUnauthorized(err)) {
      this.auth.clear();
      void this.router.navigateByUrl('/login');
      return;
    }
    this.error.set(problemMessage(err));
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  statusTone(status: string): string {
    switch (status) {
      case 'OK':
      case 'UP':
        return 'ok';
      case 'WARN':
      case 'STALE':
        return 'warn';
      case 'BREACH':
      case 'MISSING':
      case 'FAILED':
      case 'DOWN':
        return 'danger';
      case 'DEGRADED':
      case 'LOCKED':
        return 'warn';
      case 'NO_DATA':
      case 'NOT_CONFIGURED':
        return 'edition';
      default:
        return '';
    }
  }

  statusLabel(status: string): string {
    switch (status) {
      case 'OK':
        return 'OK';
      case 'UP':
        return 'En ligne';
      case 'DOWN':
        return 'Hors ligne';
      case 'STALE':
        return 'Périmé';
      case 'WARN':
        return 'À surveiller';
      case 'BREACH':
        return 'Dépassement';
      case 'FAILED':
        return 'Échec';
      case 'DEGRADED':
        return 'Dégradé';
      case 'LOCKED':
        return 'Verrouillé';
      case 'NO_DATA':
        return 'Sans données';
      case 'MISSING':
        return 'Absent';
      case 'NOT_CONFIGURED':
        return 'Non configuré';
      default:
        return status;
    }
  }

  endpointLabel(endpoint: string): string {
    switch (endpoint) {
      case 'login':
        return 'Connexion opérateur';
      case 'heartbeat':
        return 'Battement signé';
      case 'license':
        return 'Retrait de licence';
      case 'health':
        return 'Sonde de santé';
      default:
        return endpoint;
    }
  }

  alertCount(ov: SloOverview, severity: string): number {
    return ov.alerts.filter((a) => a.severity === severity).length;
  }

  fmtMs(value: number | null | undefined): string {
    return value === null || value === undefined ? '—' : fmtDurationMs(value);
  }

  fmtPercent(value: number | null | undefined): string {
    return value === null || value === undefined ? '—' : value + '%';
  }

  fmtSeconds(value: number | null | undefined): string {
    if (value === null || value === undefined) {
      return '—';
    }
    if (value < 60) {
      return `${value} s`;
    }
    const minutes = Math.floor(value / 60);
    const seconds = value % 60;
    return `${minutes} min ${seconds} s`;
  }

  stepLabel(stepSeconds: number): string {
    if (stepSeconds < 60) {
      return `${stepSeconds} s`;
    }
    if (stepSeconds < 3600) {
      return `${stepSeconds / 60} min`;
    }
    return `${stepSeconds / 3600} h`;
  }

  availabilityWidth(ov: SloOverview): number {
    const value = ov.availability.availabilityPercent;
    return value === null || value === undefined ? 0 : Math.max(0, Math.min(100, value));
  }

  latencyWidth(l: SloLatencyView): number {
    if (l.p95Ms === null || l.p95Ms === undefined) {
      return 0;
    }
    return Math.max(2, Math.min(100, (l.p95Ms / (l.targetP95Ms * 2)) * 100));
  }

  availabilityPoints(ov: SloOverview): { at: string; value: number; width: number; tone: string; requests: number }[] {
    return ov.series.flatMap((p) => {
      if (p.availabilityPercent === null || p.availabilityPercent === undefined) {
        return [];
      }
      return [{
        at: p.at,
        value: p.availabilityPercent,
        width: Math.max(2, Math.min(100, p.availabilityPercent)),
        tone: p.availabilityPercent < ov.targets.availabilityPercent ? 'danger' : 'ok',
        requests: p.healthRequests ?? 0,
      }];
    });
  }

  latencyPoints(
    ov: SloOverview,
    l: SloLatencyView,
  ): { at: string; value: number; width: number; tone: string }[] {
    return ov.series.flatMap((p) => {
      const value = this.pointLatency(p, l.endpoint);
      if (value === null) {
        return [];
      }
      return [{
        at: p.at,
        value,
        width: Math.max(2, Math.min(100, (value / (l.targetP95Ms * 2)) * 100)),
        tone: value > l.targetP95Ms ? 'danger' : 'ok',
      }];
    });
  }

  pointLabel(ov: SloOverview, at: string): string {
    const date = new Date(at);
    if (Number.isNaN(date.getTime())) {
      return at;
    }
    if (ov.window.hours > 24) {
      return date.toLocaleString('fr-FR', {
        day: '2-digit',
        month: '2-digit',
        hour: '2-digit',
        minute: ov.window.stepSeconds >= 3600 ? undefined : '2-digit',
      });
    }
    return date.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
  }

  private pointLatency(p: SloSeriesPoint, endpoint: string): number | null {
    switch (endpoint) {
      case 'login':
        return p.loginP95Ms ?? null;
      case 'heartbeat':
        return p.heartbeatP95Ms ?? null;
      case 'license':
        return p.licenseP95Ms ?? null;
      default:
        return null;
    }
  }
}
