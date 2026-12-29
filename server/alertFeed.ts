// Zero-content alert feed for devices that can't use browser push.
//
// Web Push on Android goes through Google's FCM, which GrapheneOS phones usually don't have.
// The Android app instead keeps one quiet stream open to this host over the tailnet.
//
// PRIVACY INVARIANT (AGENTS.md): a state holds counters and one closed category, never a session
// id, title, prompt, goal text or path. It is sent whole on connect and on every change, so a
// phone that was offline sees at once whether something new happened meanwhile.

import { randomUUID } from 'node:crypto';
import type { GoalPushKind } from './push.ts';

export interface AlertState {
  /** Names this host process: the counters below start over when it changes. */
  boot: string;
  /** Sessions that need the user right now. */
  waiting: number;
  /** How many times a session has newly needed the user since `boot`. */
  blockers: number;
  /** How many goals have finished or needed attention since `boot`, and what the last one did. */
  goals: number;
  goal?: GoalPushKind;
}

export class AlertFeed {
  private state: AlertState = { boot: randomUUID(), waiting: 0, blockers: 0, goals: 0 };
  private readonly listeners = new Set<(state: AlertState) => void>();
  private readonly goalsSeen = new Set<string>();

  current(): AlertState {
    return { ...this.state };
  }

  /** Reports the sessions that need the user; `isNew` when one of them just started to. */
  sessions(waiting: number, isNew: boolean): void {
    if (waiting === this.state.waiting && !isNew) return;
    this.update({ waiting, blockers: this.state.blockers + (isNew ? 1 : 0) });
  }

  /** Reports a goal transition, once per goal revision. */
  goal(id: string, revision: number, kind: GoalPushKind | undefined): void {
    const key = `${id}:${revision}`;
    if (!kind || this.goalsSeen.has(key)) return;
    this.goalsSeen.add(key);
    this.update({ goals: this.state.goals + 1, goal: kind });
  }

  /** Calls `fn` with the state now and after every change, until the returned function is called. */
  subscribe(fn: (state: AlertState) => void): () => void {
    this.listeners.add(fn);
    fn(this.current());
    return () => void this.listeners.delete(fn);
  }

  private update(patch: Partial<AlertState>): void {
    this.state = { ...this.state, ...patch };
    for (const fn of this.listeners) fn(this.current());
  }
}
