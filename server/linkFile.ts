import { constants, copyFileSync, linkSync } from 'node:fs';

/**
 * Puts a finished file in place under a second name; throws EEXIST if that name is taken. A hard
 * link, so nobody sees it half-written. Android doesn't let apps make hard links: there it is an
 * exclusive copy, which is enough because the app starts only one host.
 */
export function linkFile(from: string, to: string, link: (from: string, to: string) => void = linkSync): void {
  try {
    link(from, to);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException).code;
    if (code !== 'EACCES' && code !== 'EPERM') throw err;
    copyFileSync(from, to, constants.COPYFILE_EXCL);
  }
}
