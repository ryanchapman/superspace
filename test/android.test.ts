import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { linkFile } from '../server/linkFile.ts';
import { readCookie, readToken } from '../server/secret.ts';

describe('host on a phone', () => {
  let dir: string;
  beforeEach(() => (dir = mkdtempSync(join(tmpdir(), 'ss-android-'))));
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  it('takes only the read token from the cookie, and it is not the key', () => {
    const secret = 'ab'.repeat(32);
    const token = readToken(secret);
    // The same value as in the app's own test (HostAddressTest.kt).
    expect(token).toBe('9e6059f1cdf07de9e6eb0dd851d3d3fddbda069656b345e1b48e494962c613a3');
    expect(token).not.toBe(secret);
    expect(readCookie(`superspace-read=${token}`)).toBe(token);
    expect(readCookie(`a=b; superspace-read=${token}; c=d`)).toBe(token);
    for (const bad of [undefined, '', 'superspace-read=', `xsuperspace-read=${token}`, `superspace-read=${token}0`]) expect(readCookie(bad)).toBeUndefined();
  });

  it('puts files in place without hard links, and still never over an existing one', () => {
    const [from, to] = [join(dir, 'from'), join(dir, 'to')];
    writeFileSync(from, 'new');
    const denied = () => {
      throw Object.assign(new Error('denied'), { code: 'EACCES' });
    };
    linkFile(from, to, denied);
    expect(readFileSync(to, 'utf8')).toBe('new');
    writeFileSync(from, 'newer');
    expect(() => linkFile(from, to, denied)).toThrow(expect.objectContaining({ code: 'EEXIST' }));
    expect(() => linkFile(from, to)).toThrow(expect.objectContaining({ code: 'EEXIST' }));
    expect(readFileSync(to, 'utf8')).toBe('new');
  });
});
