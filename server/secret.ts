// The per-install key every state-changing request must carry. Browsers get it once, by
// pairing (tools/service.ts pair); it lives owner-only in the state folder. It raises the
// bar for other programs on this Mac (see docs/SECURITY.md): forging the remote-access
// headers is not enough to act; they would have to read this file.

import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { chmodSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { linkFile } from './linkFile.ts';

const FORMAT = /^[0-9a-f]{64}$/;

export function secretFile(stateDir: string): string {
  return join(stateDir, 'secret');
}

/** The install's key, made on first start. */
export function installSecret(stateDir: string): string {
  mkdirSync(stateDir, { recursive: true });
  const file = secretFile(stateDir);
  try {
    const existing = readFileSync(file, 'utf8').trim();
    if (FORMAT.test(existing)) {
      chmodSync(file, 0o600);
      return existing;
    }
  } catch {
    // None yet.
  }
  const secret = randomBytes(32).toString('hex');
  // Written whole under another name, then linked into place: the key file is never seen
  // half-written, and if another host linked theirs first, theirs is used.
  const tmp = `${file}.${process.pid}.${randomBytes(4).toString('hex')}`;
  writeFileSync(tmp, secret + '\n', { mode: 0o600 });
  try {
    linkFile(tmp, file);
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code !== 'EEXIST') throw err;
    const theirs = readFileSync(file, 'utf8').trim();
    if (FORMAT.test(theirs)) return theirs;
    // Damaged: replace it whole.
    renameSync(tmp, file);
    return secret;
  } finally {
    rmSync(tmp, { force: true });
  }
  return secret;
}

export function matches(secret: string, given: unknown): boolean {
  if (typeof given !== 'string' || !FORMAT.test(given)) return false;
  return timingSafeEqual(Buffer.from(secret), Buffer.from(given));
}

/** What the Android app's cookie holds. It opens reads only, and the key can't be worked out from it. */
export function readToken(secret: string): string {
  return createHmac('sha256', secret).update('superspace-read').digest('hex');
}

/** The read token in a Cookie header, if there is one. */
export function readCookie(header: string | undefined): string | undefined {
  return /(?:^|;\s*)superspace-read=([0-9a-f]{64})(?:;|$)/.exec(header ?? '')?.[1];
}
