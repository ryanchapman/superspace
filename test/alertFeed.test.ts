import { describe, expect, it } from 'vitest';
import { AlertFeed, type AlertState } from '../server/alertFeed.ts';

describe('AlertFeed', () => {
  it('sends the state on connect and after each change, and nothing when nothing changed', () => {
    const feed = new AlertFeed();
    const got: AlertState[] = [];
    const stop = feed.subscribe((s) => got.push(s));
    expect(got).toMatchObject([{ waiting: 0, blockers: 0, goals: 0 }]);

    feed.sessions(0, false);
    expect(got).toHaveLength(1);
    feed.sessions(1, true);
    feed.sessions(1, true); // the same session asks something else
    feed.sessions(0, false);
    expect(got.slice(1).map((s) => [s.waiting, s.blockers])).toEqual([[1, 1], [1, 2], [0, 2]]);

    stop();
    feed.sessions(3, true);
    expect(got).toHaveLength(4);
    expect(feed.current()).toMatchObject({ waiting: 3, blockers: 3 });
  });

  it('counts each goal revision once and ignores silent transitions', () => {
    const feed = new AlertFeed();
    feed.goal('g1', 1, undefined);
    feed.goal('g1', 2, 'attention');
    feed.goal('g1', 2, 'attention');
    expect(feed.current()).toMatchObject({ goals: 1, goal: 'attention' });
    feed.goal('g1', 3, 'finished');
    expect(feed.current()).toMatchObject({ goals: 2, goal: 'finished' });
  });

  it('carries nothing but counters and the goal category', () => {
    const feed = new AlertFeed();
    feed.sessions(2, true);
    feed.goal('secret-goal-id', 1, 'finished');
    expect(Object.keys(feed.current()).sort()).toEqual(['blockers', 'boot', 'goal', 'goals', 'waiting']);
    expect(JSON.stringify(feed.current())).not.toContain('secret');
  });
});
