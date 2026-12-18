'use strict';

var I18N = {
  fr: {
    'auth.tagline': "Gouvernance des licences et instances AUTHORITY PRO",
    'auth.sub': "Prototype UX — Gate 2. Données fictives, aucune connexion réelle.",
    'auth.loginTitle': "Connexion opérateur",
    'auth.email': "Adresse e-mail",
    'auth.password': "Mot de passe",
    'auth.recoveryLink': "Utiliser une clé de secours",
    'auth.submit': "Se connecter",
    'auth.mfaTitle': "Vérification en deux étapes",
    'auth.mfaSub': "Entrez le code à 6 chiffres de votre application d'authentification.",
    'auth.mfaCode': "Code",
    'auth.back': "Retour",
    'auth.verify': "Vérifier",
    'errors.CC_STEP_UP_REQUIRED': "Code de confirmation invalide ou expiré.",
    'errors.VALIDATION_REASON': "Raison requise (8 caractères minimum).",
    'nav.groupSupervision': "Supervision",
    'nav.overview': "Vue d'ensemble",
    'nav.audit': "Audit",
    'nav.groupPlatform': "Plateforme",
    'nav.customers': "Clients & tenants",
    'nav.instances': "Instances",
    'nav.licenses': "Licences",
    'nav.entitlements': "Entitlements",
    'nav.logout': "Déconnexion",
    'top.search': "Rechercher ou exécuter une action",
    'state.offline': "Hors ligne — actions sensibles désactivées.",
    'state.errorPrefix': "Erreur",
    'state.errorText': "la ressource a changé. Rechargez.",
    'overview.title': "Vue d'ensemble",
    'overview.toggleNet': "Simuler hors ligne",
    'overview.kInstances': "Instances actives",
    'overview.kInstancesSub': "1 instance en attente",
    'overview.kLicenses': "Licences actives",
    'overview.kGrace': "En grâce",
    'overview.kGraceSub': "Expire dans 5 jours",
    'overview.kHeartbeat': "Dernier heartbeat",
    'overview.health': "Santé des installations",
    'common.export': "Exporter",
    'common.prev': "Précédent",
    'common.next': "Suivant",
    'common.reason': "Raison (obligatoire, 8 caractères min.)",
    'common.totp': "Code de confirmation (TOTP)",
    'common.cancel': "Annuler",
    'common.close': "Fermer",
    'common.copy': "Copier",
    'inst.colName': "Instance",
    'inst.colStatus': "État",
    'inst.colHeartbeat': "Dernier heartbeat",
    'inst.colVersion': "Version",
    'inst.colLicense': "Licence",
    'inst.create': "Créer une instance",
    'inst.listTitle': "Instances gérées",
    'inst.token': "Générer un jeton",
    'cust.create': "Créer un client",
    'cust.colName': "Nom",
    'cust.colType': "Type",
    'cust.colInstances': "Instances",
    'cust.colCreated': "Créé le",
    'lic.issue': "Émettre une licence",
    'lic.listTitle': "Licences émises",
    'lic.colId': "ID",
    'lic.colClient': "Client",
    'lic.colPlan': "Plan",
    'lic.colStatus': "État",
    'lic.colExpires': "Expiration",
    'lic.dialogTitle': "Émettre une licence",
    'lic.dialogNote': "La licence porte le droit contractuel ; les modules et limites relèvent de l'entitlement.",
    'lic.revoke': "Révoquer",
    'ent.soon': "L'affectation et l'application des entitlements sont livrées au lot L5.3 — vue en lecture seule.",
    'ent.empty': "Aucune affectation enregistrée.",
    'audit.colTime': "Horodatage",
    'audit.colActor': "Acteur",
    'audit.colAction': "Action",
    'audit.colTarget': "Cible",
    'audit.colOutcome': "Résultat",
    'audit.colCorr': "Corrélation",
    'tok.title': "Jeton d'enrôlement",
    'tok.warn': "Ce jeton ne sera plus jamais affiché. Copiez-le maintenant.",
    'rev.title': "Révoquer la licence",
    'rev.submit': "Révoquer la licence",
    'rev.done': "Licence révoquée. Événement d'audit journalisé.",
    'lic.done': "Licence émise et signée (Ed25519).",
    'status.ACTIVE': "Actif", 'status.GRACE': "En grâce", 'status.EXPIRED': "Expiré", 'status.REVOKED': "Révoqué",
    'status.PENDING': "En attente", 'net.on': "En ligne", 'net.off': "Hors ligne"
  },
  en: {
    'auth.tagline': "Governance for AUTHORITY PRO licenses and instances",
    'auth.sub': "UX prototype — Gate 2. Fictional data, no real sign-in.",
    'auth.loginTitle': "Operator sign-in",
    'auth.email': "Email address",
    'auth.password': "Password",
    'auth.recoveryLink': "Use a recovery key",
    'auth.submit': "Sign in",
    'auth.mfaTitle': "Two-step verification",
    'auth.mfaSub': "Enter the 6-digit code from your authenticator app.",
    'auth.mfaCode': "Code",
    'auth.back': "Back",
    'auth.verify': "Verify",
    'errors.CC_STEP_UP_REQUIRED': "Invalid or expired confirmation code.",
    'errors.VALIDATION_REASON': "Reason required (8 characters minimum).",
    'nav.groupSupervision': "Monitoring",
    'nav.overview': "Overview",
    'nav.audit': "Audit",
    'nav.groupPlatform': "Platform",
    'nav.customers': "Customers & tenants",
    'nav.instances': "Instances",
    'nav.licenses': "Licenses",
    'nav.entitlements': "Entitlements",
    'nav.logout': "Sign out",
    'top.search': "Search or run an action",
    'state.offline': "Offline — sensitive actions disabled.",
    'state.errorPrefix': "Error",
    'state.errorText': "the resource changed. Reload.",
    'overview.title': "Overview",
    'overview.toggleNet': "Simulate offline",
    'overview.kInstances': "Active instances",
    'overview.kInstancesSub': "1 instance pending",
    'overview.kLicenses': "Active licenses",
    'overview.kGrace': "In grace",
    'overview.kGraceSub': "Expires in 5 days",
    'overview.kHeartbeat': "Last heartbeat",
    'overview.health': "Installation health",
    'common.export': "Export",
    'common.prev': "Previous",
    'common.next': "Next",
    'common.reason': "Reason (required, 8 characters min.)",
    'common.totp': "Confirmation code (TOTP)",
    'common.cancel': "Cancel",
    'common.close': "Close",
    'common.copy': "Copy",
    'inst.colName': "Instance",
    'inst.colStatus': "Status",
    'inst.colHeartbeat': "Last heartbeat",
    'inst.colVersion': "Version",
    'inst.colLicense': "License",
    'inst.create': "Create instance",
    'inst.listTitle': "Managed instances",
    'inst.token': "Generate token",
    'cust.create': "Create customer",
    'cust.colName': "Name",
    'cust.colType': "Type",
    'cust.colInstances': "Instances",
    'cust.colCreated': "Created",
    'lic.issue': "Issue a license",
    'lic.listTitle': "Issued licenses",
    'lic.colId': "ID",
    'lic.colClient': "Customer",
    'lic.colPlan': "Plan",
    'lic.colStatus': "Status",
    'lic.colExpires': "Expires",
    'lic.dialogTitle': "Issue a license",
    'lic.dialogNote': "The license carries the contractual right; modules and limits belong to entitlements.",
    'lic.revoke': "Revoke",
    'ent.soon': "Entitlement assignment and enforcement ship in lot L5.3 — read-only view.",
    'ent.empty': "No assignment recorded.",
    'audit.colTime': "Timestamp",
    'audit.colActor': "Actor",
    'audit.colAction': "Action",
    'audit.colTarget': "Target",
    'audit.colOutcome': "Outcome",
    'audit.colCorr': "Correlation",
    'tok.title': "Enrollment token",
    'tok.warn': "This token will never be shown again. Copy it now.",
    'rev.title': "Revoke license",
    'rev.submit': "Revoke license",
    'rev.done': "License revoked. Audit event recorded.",
    'lic.done': "License issued and signed (Ed25519).",
    'status.ACTIVE': "Active", 'status.GRACE': "In grace", 'status.EXPIRED': "Expired", 'status.REVOKED': "Revoked",
    'status.PENDING': "Pending", 'net.on': "Online", 'net.off': "Offline"
  },
  it: {
    'auth.tagline': "Governance di licenze e istanze AUTHORITY PRO",
    'auth.sub': "Prototipo UX — Gate 2. Dati fittizi, nessun accesso reale.",
    'auth.loginTitle': "Accesso operatore",
    'auth.email': "Indirizzo e-mail",
    'auth.password': "Password",
    'auth.recoveryLink': "Usa una chiave di recupero",
    'auth.submit': "Accedi",
    'auth.mfaTitle': "Verifica in due passaggi",
    'auth.mfaSub': "Inserisci il codice a 6 cifre dell'app di autenticazione.",
    'auth.mfaCode': "Codice",
    'auth.back': "Indietro",
    'auth.verify': "Verifica",
    'errors.CC_STEP_UP_REQUIRED': "Codice di conferma non valido o scaduto.",
    'errors.VALIDATION_REASON': "Motivo obbligatorio (minimo 8 caratteri).",
    'nav.groupSupervision': "Supervisione",
    'nav.overview': "Panoramica",
    'nav.audit': "Audit",
    'nav.groupPlatform': "Piattaforma",
    'nav.customers': "Clienti e tenant",
    'nav.instances': "Istanze",
    'nav.licenses': "Licenze",
    'nav.entitlements': "Entitlement",
    'nav.logout': "Esci",
    'top.search': "Cerca o esegui un'azione",
    'state.offline': "Offline — azioni sensibili disattivate.",
    'state.errorPrefix': "Errore",
    'state.errorText': "la risorsa è cambiata. Ricarica.",
    'overview.title': "Panoramica",
    'overview.toggleNet': "Simula offline",
    'overview.kInstances': "Istanze attive",
    'overview.kInstancesSub': "1 istanza in attesa",
    'overview.kLicenses': "Licenze attive",
    'overview.kGrace': "In tolleranza",
    'overview.kGraceSub': "Scade tra 5 giorni",
    'overview.kHeartbeat': "Ultimo heartbeat",
    'overview.health': "Salute delle installazioni",
    'common.export': "Esporta",
    'common.prev': "Precedente",
    'common.next': "Successivo",
    'common.reason': "Motivo (obbligatorio, min. 8 caratteri)",
    'common.totp': "Codice di conferma (TOTP)",
    'common.cancel': "Annulla",
    'common.close': "Chiudi",
    'common.copy': "Copia",
    'inst.colName': "Istanza",
    'inst.colStatus': "Stato",
    'inst.colHeartbeat': "Ultimo heartbeat",
    'inst.colVersion': "Versione",
    'inst.colLicense': "Licenza",
    'inst.create': "Crea istanza",
    'inst.listTitle': "Istanze gestite",
    'inst.token': "Genera token",
    'cust.create': "Crea cliente",
    'cust.colName': "Nome",
    'cust.colType': "Tipo",
    'cust.colInstances': "Istanze",
    'cust.colCreated': "Creato il",
    'lic.issue': "Emetti una licenza",
    'lic.listTitle': "Licenze emesse",
    'lic.colId': "ID",
    'lic.colClient': "Cliente",
    'lic.colPlan': "Piano",
    'lic.colStatus': "Stato",
    'lic.colExpires': "Scadenza",
    'lic.dialogTitle': "Emetti una licenza",
    'lic.dialogNote': "La licenza rappresenta il diritto contrattuale; moduli e limiti spettano all'entitlement.",
    'lic.revoke': "Revoca",
    'ent.soon': "Assegnazione e applicazione degli entitlement arrivano nel lotto L5.3 — vista in sola lettura.",
    'ent.empty': "Nessuna assegnazione registrata.",
    'audit.colTime': "Timestamp",
    'audit.colActor': "Attore",
    'audit.colAction': "Azione",
    'audit.colTarget': "Oggetto",
    'audit.colOutcome': "Esito",
    'audit.colCorr': "Correlazione",
    'tok.title': "Token di arruolamento",
    'tok.warn': "Questo token non verrà più mostrato. Copialo ora.",
    'rev.title': "Revoca la licenza",
    'rev.submit': "Revoca la licenza",
    'rev.done': "Licenza revocata. Evento di audit registrato.",
    'lic.done': "Licenza emessa e firmata (Ed25519).",
    'status.ACTIVE': "Attivo", 'status.GRACE': "In tolleranza", 'status.EXPIRED': "Scaduto", 'status.REVOKED': "Revocato",
    'status.PENDING': "In attesa", 'net.on': "Online", 'net.off': "Offline"
  },
  ar: {
    'auth.tagline': "حوكمة تراخيص ونسخ AUTHORITY PRO",
    'auth.sub': "نموذج تجربة المستخدم — Gate 2. بيانات وهمية، دون اتصال حقيقي.",
    'auth.loginTitle': "دخول المشغّل",
    'auth.email': "البريد الإلكتروني",
    'auth.password': "كلمة المرور",
    'auth.recoveryLink': "استخدام مفتاح استرداد",
    'auth.submit': "تسجيل الدخول",
    'auth.mfaTitle': "التحقق بخطوتين",
    'auth.mfaSub': "أدخل الرمز المكوّن من 6 أرقام من تطبيق المصادقة.",
    'auth.mfaCode': "الرمز",
    'auth.back': "رجوع",
    'auth.verify': "تحقق",
    'errors.CC_STEP_UP_REQUIRED': "رمز التأكيد غير صالح أو منتهي الصلاحية.",
    'errors.VALIDATION_REASON': "السبب مطلوب (8 أحرف على الأقل).",
    'nav.groupSupervision': "الإشراف",
    'nav.overview': "نظرة عامة",
    'nav.audit': "التدقيق",
    'nav.groupPlatform': "المنصة",
    'nav.customers': "العملاء والمستأجرون",
    'nav.instances': "النسخ",
    'nav.licenses': "التراخيص",
    'nav.entitlements': "الاستحقاقات",
    'nav.logout': "خروج",
    'top.search': "ابحث أو نفّذ إجراءً",
    'state.offline': "دون اتصال — الإجراءات الحساسة معطّلة.",
    'state.errorPrefix': "خطأ",
    'state.errorText': "تغيّر المورد. أعد التحميل.",
    'overview.title': "نظرة عامة",
    'overview.toggleNet': "محاكاة انقطاع الاتصال",
    'overview.kInstances': "النسخ النشطة",
    'overview.kInstancesSub': "نسخة واحدة قيد الانتظار",
    'overview.kLicenses': "التراخيص النشطة",
    'overview.kGrace': "في فترة السماح",
    'overview.kGraceSub': "تنتهي خلال 5 أيام",
    'overview.kHeartbeat': "آخر نبضة",
    'overview.health': "صحة التثبيتات",
    'common.export': "تصدير",
    'common.prev': "السابق",
    'common.next': "التالي",
    'common.reason': "السبب (إلزامي، 8 أحرف على الأقل)",
    'common.totp': "رمز التأكيد (TOTP)",
    'common.cancel': "إلغاء",
    'common.close': "إغلاق",
    'common.copy': "نسخ",
    'inst.colName': "النسخة",
    'inst.colStatus': "الحالة",
    'inst.colHeartbeat': "آخر نبضة",
    'inst.colVersion': "الإصدار",
    'inst.colLicense': "الترخيص",
    'inst.create': "إنشاء نسخة",
    'inst.listTitle': "النسخ المُدارة",
    'inst.token': "توليد رمز",
    'cust.create': "إنشاء عميل",
    'cust.colName': "الاسم",
    'cust.colType': "النوع",
    'cust.colInstances': "النسخ",
    'cust.colCreated': "أُنشئ في",
    'lic.issue': "إصدار ترخيص",
    'lic.listTitle': "التراخيص الصادرة",
    'lic.colId': "المعرّف",
    'lic.colClient': "العميل",
    'lic.colPlan': "الخطة",
    'lic.colStatus': "الحالة",
    'lic.colExpires': "الانتهاء",
    'lic.dialogTitle': "إصدار ترخيص",
    'lic.dialogNote': "يحمل الترخيص الحق التعاقدي؛ أما الوحدات والحدود فمن اختصاص الاستحقاق.",
    'lic.revoke': "إلغاء",
    'ent.soon': "إسناد الاستحقاقات وتطبيقها يُسلَّم في الدفعة L5.3 — عرض للقراءة فقط.",
    'ent.empty': "لا توجد إسنادات مسجّلة.",
    'audit.colTime': "التوقيت",
    'audit.colActor': "الفاعل",
    'audit.colAction': "الإجراء",
    'audit.colTarget': "الهدف",
    'audit.colOutcome': "النتيجة",
    'audit.colCorr': "الارتباط",
    'tok.title': "رمز التسجيل",
    'tok.warn': "لن يُعرض هذا الرمز مجددًا. انسخه الآن.",
    'rev.title': "إلغاء الترخيص",
    'rev.submit': "إلغاء الترخيص",
    'rev.done': "أُلغي الترخيص وسُجّل حدث التدقيق.",
    'lic.done': "صدر الترخيص ووُقّع (Ed25519).",
    'status.ACTIVE': "نشط", 'status.GRACE': "فترة سماح", 'status.EXPIRED': "منتهي", 'status.REVOKED': "ملغى",
    'status.PENDING': "قيد الانتظار", 'net.on': "متصل", 'net.off': "دون اتصال"
  }
};

var state = {
  lang: 'fr',
  offline: false,
  revokeId: null,
  customers: [
    { id: 'c1', name: 'Client Démo Alpha', type: 'Client', instances: 2, created: '2026-12-01' },
    { id: 'c2', name: 'Tenant Atelier Nord', type: 'Tenant', instances: 1, created: '2026-12-10' },
    { id: 'c3', name: 'Tenant Entrepôt Sud', type: 'Tenant', instances: 1, created: '2026-12-15' }
  ],
  instances: [
    { id: 'i1', name: 'instance-atelier-01', customer: 'Client Démo Alpha', status: 'ACTIVE', heartbeat: 'il y a 2 min', version: '2.4.0', license: 'ACTIVE' },
    { id: 'i2', name: 'instance-prod-nord', customer: 'Tenant Atelier Nord', status: 'ACTIVE', heartbeat: 'il y a 9 min', version: '2.4.0', license: 'GRACE' },
    { id: 'i3', name: 'instance-entrepot-01', customer: 'Tenant Entrepôt Sud', status: 'PENDING', heartbeat: '—', version: '—', license: 'NONE' },
    { id: 'i4', name: 'instance-test-sud', customer: 'Agent B', status: 'ACTIVE', heartbeat: 'il y a 4 h', version: '2.3.8', license: 'REVOKED' }
  ],
  licenses: [
    { id: 'lic-7f3a21', client: 'Client Démo Alpha', plan: 'Standard', status: 'ACTIVE', expires: '2027-06-30' },
    { id: 'lic-9b0c44', client: 'Tenant Atelier Nord', plan: 'Pro', status: 'GRACE', expires: '2026-12-22' },
    { id: 'lic-1d55e0', client: 'Tenant Entrepôt Sud', plan: 'Standard', status: 'REVOKED', expires: '2027-01-15' }
  ],
  audit: [
    { time: '2026-12-17T14:02:11Z', actor: 'agent:i2', action: 'InstanceHeartbeatReceived', target: 'instance:i2', outcome: 'ok', corr: 'corr-4a91' },
    { time: '2026-12-17T13:58:40Z', actor: 'operateur:op1', action: 'LicenseIssued', target: 'license:lic-7f3a21', outcome: 'ok', corr: 'corr-4a90' },
    { time: '2026-12-17T13:40:02Z', actor: 'operateur:op1', action: 'EnrollmentTokenGenerated', target: 'instance:i3', outcome: 'ok', corr: 'corr-4a8f' },
    { time: '2026-12-17T12:15:27Z', actor: 'operateur:op1', action: 'LicenseRevoked', target: 'license:lic-1d55e0', outcome: 'ok', corr: 'corr-4a7d' }
  ]
};

function t(key) {
  return (I18N[state.lang] && I18N[state.lang][key]) || I18N.en[key] || key;
}

function applyI18n() {
  document.querySelectorAll('[data-i18n]').forEach(function (el) {
    el.textContent = t(el.getAttribute('data-i18n'));
  });
  var dir = state.lang === 'ar' ? 'rtl' : 'ltr';
  document.documentElement.lang = state.lang;
  document.documentElement.dir = dir;
  document.getElementById('net-state').textContent = t(state.offline ? 'net.off' : 'net.on');
}

function badge(status) {
  var map = { ACTIVE: 'ok', PENDING: 'info', GRACE: 'warn', EXPIRED: 'danger', REVOKED: 'danger', NONE: 'neutral' };
  return '<span class="badge ' + (map[status] || 'neutral') + '">' + t('status.' + status) + '</span>';
}

function renderOverview() {
  document.getElementById('overview-health').innerHTML = state.instances.map(function (i) {
    return '<tr><td class="mono ltr">' + i.name + '</td><td>' + badge(i.status) + '</td><td>' + i.heartbeat + '</td><td class="mono ltr">' + i.version + '</td><td>' + badge(i.license) + '</td></tr>';
  }).join('');
}

function renderCustomers() {
  document.getElementById('customers-body').innerHTML = state.customers.map(function (c) {
    return '<tr><td>' + c.name + '</td><td>' + c.type + '</td><td>' + c.instances + '</td><td class="mono ltr">' + c.created + '</td></tr>';
  }).join('');
}

function renderInstances() {
  var dis = state.offline ? ' aria-disabled="true"' : '';
  document.getElementById('instances-body').innerHTML = state.instances.map(function (i) {
    return '<tr><td class="mono ltr">' + i.name + '<div class="muted" style="font-size:12px">' + i.customer + '</div></td>' +
      '<td>' + badge(i.status) + '</td><td>' + i.heartbeat + '</td><td>' + badge(i.license) + '</td>' +
      '<td><div class="row-actions"><button class="btn btn-secondary btn-sm" data-token="' + i.id + '"' + dis + '>' + t('inst.token') + '</button></div></td></tr>';
  }).join('');
}

function renderLicenses() {
  var dis = state.offline ? ' aria-disabled="true"' : '';
  document.getElementById('licenses-body').innerHTML = state.licenses.map(function (l) {
    var act = l.status === 'REVOKED' ? '' :
      '<button class="btn btn-danger btn-sm" data-revoke="' + l.id + '"' + dis + '>' + t('lic.revoke') + '</button>';
    return '<tr><td class="mono ltr">' + l.id + '</td><td>' + l.client + '</td><td>' + l.plan + '</td><td>' + badge(l.status) + '</td>' +
      '<td class="mono ltr">' + l.expires + '</td><td><div class="row-actions">' + act + '</div></td></tr>';
  }).join('');
}

function renderAudit() {
  document.getElementById('audit-body').innerHTML = state.audit.map(function (a) {
    return '<tr><td class="mono ltr" style="font-size:12px">' + a.time + '</td><td class="mono ltr">' + a.actor + '</td><td>' + a.action + '</td>' +
      '<td class="mono ltr">' + a.target + '</td><td>' + (a.outcome === 'ok' ? '<span class="badge ok">OK</span>' : '<span class="badge danger">Échec</span>') + '</td>' +
      '<td class="mono ltr" style="font-size:12px">' + a.corr + '</td></tr>';
  }).join('');
}

function renderAll() {
  applyI18n();
  renderOverview();
  renderCustomers();
  renderInstances();
  renderLicenses();
  renderAudit();
}

function showToast(msg) {
  var el = document.getElementById('toast');
  el.textContent = msg;
  el.classList.remove('hidden');
  clearTimeout(showToast._tm);
  showToast._tm = setTimeout(function () { el.classList.add('hidden'); }, 3200);
}

/* ---------- Navigation ---------- */
function showView(name) {
  document.querySelectorAll('.view').forEach(function (v) { v.classList.add('hidden'); });
  var target = document.getElementById('view-' + name);
  if (target) { target.classList.remove('hidden'); }
  document.querySelectorAll('.nav-item').forEach(function (b) {
    if (b.getAttribute('data-nav') === name) { b.setAttribute('aria-current', 'page'); }
    else { b.removeAttribute('aria-current'); }
  });
}

document.querySelectorAll('.nav-item').forEach(function (b) {
  b.addEventListener('click', function () { showView(b.getAttribute('data-nav')); });
});

/* ---------- Auth flow ---------- */
document.getElementById('login-form').addEventListener('submit', function (e) {
  e.preventDefault();
  document.getElementById('login-form').classList.add('hidden');
  document.getElementById('mfa-form').classList.remove('hidden');
  document.getElementById('mfa-code').focus();
});

document.getElementById('back-login').addEventListener('click', function () {
  document.getElementById('mfa-form').classList.add('hidden');
  document.getElementById('login-form').classList.remove('hidden');
});

document.getElementById('mfa-form').addEventListener('submit', function (e) {
  e.preventDefault();
  var code = document.getElementById('mfa-code').value.trim();
  var err = document.getElementById('mfa-error');
  if (!/^\d{6}$/.test(code)) { err.classList.remove('hidden'); return; }
  err.classList.add('hidden');
  document.getElementById('screen-auth').classList.add('hidden');
  document.getElementById('screen-app').classList.remove('hidden');
  showView('overview');
});

document.getElementById('logout-btn').addEventListener('click', function () {
  document.getElementById('screen-app').classList.add('hidden');
  document.getElementById('screen-auth').classList.remove('hidden');
  document.getElementById('mfa-form').classList.add('hidden');
  document.getElementById('login-form').classList.remove('hidden');
});

/* ---------- Theme / language / network ---------- */
document.getElementById('theme-toggle').addEventListener('click', function () {
  var root = document.documentElement;
  root.setAttribute('data-theme', root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
});

document.getElementById('lang-select').addEventListener('change', function (e) {
  state.lang = e.target.value;
  renderAll();
});

function setOffline(v) {
  state.offline = v;
  document.getElementById('banner-offline').classList.toggle('hidden', !v);
  document.querySelectorAll('.btn-primary, .btn-danger').forEach(function (b) {
    if (v) { b.setAttribute('aria-disabled', 'true'); } else { b.removeAttribute('aria-disabled'); }
  });
  applyI18n();
  renderInstances();
  renderLicenses();
}

document.getElementById('toggle-net').addEventListener('click', function () {
  setOffline(!state.offline);
});

/* ---------- Dialogs ---------- */
function openDialog(id) { document.getElementById(id).classList.remove('hidden'); }
function closeDialogs() {
  document.querySelectorAll('.overlay').forEach(function (o) { o.classList.add('hidden'); });
}
document.querySelectorAll('[data-close]').forEach(function (b) { b.addEventListener('click', closeDialogs); });
document.addEventListener('keydown', function (e) { if (e.key === 'Escape') { closeDialogs(); } });

document.getElementById('btn-issue-license').addEventListener('click', function () {
  ['reason-error', 'totp-error'].forEach(function (id) { document.getElementById(id).classList.add('hidden'); });
  document.getElementById('lic-reason').value = '';
  document.getElementById('lic-totp').value = '';
  openDialog('dialog-license');
});

document.getElementById('form-license').addEventListener('submit', function (e) {
  e.preventDefault();
  var reason = document.getElementById('lic-reason').value.trim();
  var code = document.getElementById('lic-totp').value.trim();
  var ok = true;
  if (reason.length < 8) { document.getElementById('reason-error').classList.remove('hidden'); ok = false; }
  if (!/^\d{6}$/.test(code)) { document.getElementById('totp-error').classList.remove('hidden'); ok = false; }
  if (!ok) { return; }
  var n = state.licenses.length + 1;
  var id = 'lic-' + ('000000' + (n * 1337).toString(16)).slice(-6);
  state.licenses.unshift({ id: id, client: 'Client Démo Alpha', plan: document.getElementById('lic-plan').value, status: 'ACTIVE', expires: '2027-12-31' });
  state.audit.unshift({ time: '2026-12-17T14:10:00Z', actor: 'operateur:op1', action: 'LicenseIssued', target: 'license:' + id, outcome: 'ok', corr: 'corr-4a' + n });
  closeDialogs();
  renderLicenses();
  renderAudit();
  showToast(t('lic.done'));
});

document.getElementById('instances-body').addEventListener('click', function (e) {
  var btn = e.target.closest('[data-token]');
  if (btn) { openDialog('dialog-token'); }
});

document.getElementById('copy-token').addEventListener('click', function () {
  showToast('CCENR-7K3M-W9QX-2BTD');
});

document.getElementById('licenses-body').addEventListener('click', function (e) {
  var btn = e.target.closest('[data-revoke]');
  if (!btn) { return; }
  state.revokeId = btn.getAttribute('data-revoke');
  document.getElementById('revoke-target').textContent = 'license:' + state.revokeId;
  document.getElementById('rev-reason').value = '';
  document.getElementById('rev-totp').value = '';
  document.getElementById('revoke-error').classList.add('hidden');
  openDialog('dialog-revoke');
});

document.getElementById('form-revoke').addEventListener('submit', function (e) {
  e.preventDefault();
  var reason = document.getElementById('rev-reason').value.trim();
  var code = document.getElementById('rev-totp').value.trim();
  if (reason.length < 8 || !/^\d{6}$/.test(code)) {
    document.getElementById('revoke-error').classList.remove('hidden');
    return;
  }
  state.licenses = state.licenses.map(function (l) {
    return l.id === state.revokeId ? Object.assign({}, l, { status: 'REVOKED' }) : l;
  });
  state.audit.unshift({ time: '2026-12-17T14:12:00Z', actor: 'operateur:op1', action: 'LicenseRevoked', target: 'license:' + state.revokeId, outcome: 'ok', corr: 'corr-4ab' });
  closeDialogs();
  renderLicenses();
  renderAudit();
  showToast(t('rev.done'));
});

document.getElementById('btn-new-instance').addEventListener('click', function () {
  showToast('Modale « Créer une instance » : raison + step-up TOTP (voir PARCOURS-ET-ECRANS.md)');
});
document.getElementById('btn-new-customer').addEventListener('click', function () {
  showToast('Modale « Créer un client » : raison + step-up TOTP (voir PARCOURS-ET-ECRANS.md)');
});

renderAll();
