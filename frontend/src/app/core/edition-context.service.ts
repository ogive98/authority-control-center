import { Injectable, computed, inject, signal } from '@angular/core';
import { ControlApi, Edition } from './api.service';

const STORAGE_KEY = 'cc.edition';

@Injectable({ providedIn: 'root' })
export class EditionContext {
  private readonly api = inject(ControlApi);

  readonly editions = signal<Edition[]>([]);
  readonly selected = signal<string>(this.restore());
  readonly loaded = signal(false);
  readonly error = signal('');

  readonly active = computed(() => this.editions().filter((e) => e.status === 'ACTIVE'));
  readonly hasSelection = computed(() => this.selected() !== '');

  load(): void {
    this.api.listEditions().subscribe({
      next: (editions) => {
        this.editions.set(editions);
        this.loaded.set(true);
        this.error.set('');
        const current = this.selected();
        if (current && !editions.some((e) => e.code === current)) {
          this.select('');
        }
      },
      error: () => this.error.set('Catalogue des éditions indisponible.'),
    });
  }

  select(code: string): void {
    this.selected.set(code);
    try {
      if (code) {
        localStorage.setItem(STORAGE_KEY, code);
      } else {
        localStorage.removeItem(STORAGE_KEY);
      }
    } catch {
      // stockage local indisponible : sélection en mémoire uniquement
    }
  }

  label(code: string | null | undefined): string {
    if (!code) {
      return 'Toutes éditions';
    }
    return this.editions().find((e) => e.code === code)?.label ?? code;
  }

  private restore(): string {
    try {
      return localStorage.getItem(STORAGE_KEY) ?? '';
    } catch {
      return '';
    }
  }
}
