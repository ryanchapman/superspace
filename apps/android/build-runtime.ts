// Collects what the Android app needs to run the Superspace host on the phone itself:
//
//   app/src/main/assets/runtime.zip      Node, git, bash, busybox, ssh and the host (server, web UI, packages)
//   app/src/main/assets/links.json       the symbolic links between them, which the app makes itself
//   app/src/main/jniLibs/arm64-v8a/      Claude Code, Codex and the musl loader, exactly as published
//
// Run from the repository with Node 23.6+:  node apps/android/build-runtime.ts
// Needs `patchelf`, `zip`, `clang` and `lld`. Everything downloaded is pinned by hash below, and none of it is committed.
//
// The small programs come from Alpine Linux, through Docker's official images, because they use
// musl: Android's system call filter kills some programs built for glibc. Alpine's programs name
// their loader as /lib/ld-musl-aarch64.so.1, which can't exist on Android, so they are pointed at
// the copy in the app's own folder. Claude Code stays as published and is started through the loader.

import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmodSync, closeSync, cpSync, existsSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, posix, resolve } from 'node:path';
import { gunzipSync } from 'node:zlib';

const HERE = import.meta.dirname;
const ROOT = resolve(HERE, '..', '..');
const CACHE = join(HERE, 'build', 'downloads');
const WORK = join(HERE, 'build', 'runtime');
const ASSETS = join(HERE, 'app', 'src', 'main', 'assets');
const LIBS = join(HERE, 'app', 'src', 'main', 'jniLibs', 'arm64-v8a');

/** Where the app unpacks it (Runtime.kt). Programs hold this path, so it can't differ. */
const PREFIX = '/data/data/sh.superspace.android/files/usr';
const LOADER = 'ld-musl-aarch64.so.1';
const CALLS = 'libandroidcalls.so';

// Layers of Docker's official images for arm64, all on Alpine 3.25.1. To update: take the layers
// of the new images' arm64 manifests, all with the same Alpine base layer.
const LAYERS = [
  { image: 'library/node', sha256: 'a41bd753a09b7ed72d1914aefb9f61000832301f2027d58baee9489242c1d0cb' }, // Alpine 3.25.1
  { image: 'library/node', sha256: '3bc3d7e8dc92b92019dc6230ff0e19de1b54e003541ad290cb5f89e00372a10a' }, // Node 24.24.0
  { image: 'library/docker', sha256: 'eb246bfc1f1e1bad00eb5bd09ff327fdb9c811d2486cc25177ac1d119b082c47' }, // git, ssh, certificates
  { image: 'library/bash', sha256: '125fc03143ea8cae99058516d8d7991d2411bcaf2e94f2c018591bc939f661e1' }, // Bash 5.3.20
];

// The same builds that Shibari runs on this phone.
const AGENTS = [
  {
    url: 'https://registry.npmjs.org/@anthropic-ai/claude-code-linux-arm64-musl/-/claude-code-linux-arm64-musl-2.1.358.tgz',
    file: 'package/claude',
    sha256: 'a2230d0f55f27861ab333ed08f6ca78b995e67e7834e4de0f19c07c3f909ae96',
    as: 'libclaude.so',
  },
  {
    url: 'https://registry.npmjs.org/@openai/codex/-/codex-0.180.0-linux-arm64.tgz',
    file: 'package/vendor/aarch64-unknown-linux-musl/bin/codex',
    sha256: 'd18547f82cd1c96d6610efd397cf313a64da3803bc2ee037fe20002ff65d624e',
    as: 'libcodex.so',
  },
];

// ripgrep, from Codex's own package. Claude Code's built-in one finds nothing when it is started
// through the loader, so the app tells it to use this (USE_BUILTIN_RIPGREP=0).
const RIPGREP = { file: 'package/vendor/aarch64-unknown-linux-musl/codex-path/rg', sha256: 'f2d163ba909715818890c754b4faef6cff0d67025b503577a4700f8177b8dc12' };

const run = (command: string, args: string[], cwd = ROOT) => execFileSync(command, args, { cwd, stdio: ['ignore', 'pipe', 'inherit'], maxBuffer: 1 << 28 });
const sha256 = (path: string) => createHash('sha256').update(readFileSync(path)).digest('hex');

async function download(url: string, to: string, headers: Record<string, string> = {}): Promise<void> {
  const res = await fetch(url, { headers });
  if (!res.ok) throw new Error(`${url}: ${res.status}`);
  writeFileSync(`${to}.part`, Buffer.from(await res.arrayBuffer()));
  renameSync(`${to}.part`, to);
}

async function layer({ image, sha256: want }: (typeof LAYERS)[number]): Promise<string> {
  const path = join(CACHE, `${want}.tgz`);
  if (!existsSync(path)) {
    const auth = await fetch(`https://auth.docker.io/token?service=registry.docker.io&scope=repository:${image}:pull`);
    const { token } = (await auth.json()) as { token: string };
    await download(`https://registry-1.docker.io/v2/${image}/blobs/sha256:${want}`, path, { authorization: `Bearer ${token}` });
  }
  if (sha256(path) !== want) throw new Error(`${path} is not the pinned file; delete it and try again`);
  return path;
}

async function agent({ url, file, sha256: want, as }: (typeof AGENTS)[number]): Promise<void> {
  const out = join(LIBS, as);
  if (existsSync(out) && sha256(out) === want) return;
  const archive = join(CACHE, url.slice(url.lastIndexOf('/') + 1));
  if (!existsSync(archive)) await download(url, archive);
  for (const entry of readTar(archive)) if (entry.path === file) writeFileSync(out, entry.data, { mode: 0o755 });
  if (!existsSync(out) || sha256(out) !== want) throw new Error(`${archive} doesn't hold the pinned ${as}`);
}

async function ripgrep(usr: string): Promise<void> {
  const codex = AGENTS.find((a) => a.as === 'libcodex.so')!;
  const archive = join(CACHE, codex.url.slice(codex.url.lastIndexOf('/') + 1));
  if (!existsSync(archive)) await download(codex.url, archive);
  const out = join(usr, 'bin', 'rg');
  for (const entry of readTar(archive)) if (entry.path === RIPGREP.file) writeFileSync(out, entry.data, { mode: 0o755 });
  if (!existsSync(out) || sha256(out) !== RIPGREP.sha256) throw new Error(`${archive} doesn't hold the pinned ripgrep`);
}

function* walk(dir: string): Generator<string> {
  for (const name of readdirSync(dir).sort()) {
    const path = join(dir, name);
    // Asked first, because the caller may remove the entry.
    const isDir = lstatSync(path).isDirectory();
    yield path;
    if (isDir) yield* walk(path);
  }
}

function isElf(path: string): boolean {
  const fd = openSync(path, 'r');
  const head = Buffer.alloc(4);
  readSync(fd, head, 0, 4, 0);
  closeSync(fd);
  return head.toString('latin1') === '\x7fELF';
}

interface TarEntry {
  path: string;
  type: string;
  link: string;
  data: Buffer;
}

/** Reads a .tar.gz in memory. Links come back as text, so none is ever made on this computer. */
function* readTar(archive: string): Generator<TarEntry> {
  const tar = gunzipSync(readFileSync(archive));
  const text = (b: Buffer) => b.toString('utf8').replace(/\0.*$/s, '');
  let pax: Record<string, string> = {};
  for (let at = 0; at + 512 <= tar.length && tar[at] !== 0; ) {
    const head = tar.subarray(at, at + 512);
    const size = parseInt(text(head.subarray(124, 136)).trim(), 8) || 0;
    const data = tar.subarray(at + 512, at + 512 + size);
    at += 512 + Math.ceil(size / 512) * 512;
    const type = String.fromCharCode(head[156] || 48);
    if (type === 'x') {
      pax = Object.fromEntries([...data.toString('utf8').matchAll(/\d+ ([^=\n]+)=(.*)\n/g)].map((m) => [m[1], m[2]]));
      continue;
    }
    const prefix = text(head.subarray(345, 500));
    const name = text(head.subarray(0, 100));
    yield { path: posix.normalize(pax.path ?? (prefix ? `${prefix}/${name}` : name)), type, link: pax.linkpath ?? text(head.subarray(157, 257)), data };
    pax = {};
  }
}

// Alpine's folders, and where their contents go in the prefix. What isn't listed isn't used here.
const PLACES: [from: string, to: string][] = [
  ['bin/', 'bin/'],
  ['sbin/', 'bin/'],
  ['lib/', 'lib/'],
  ['usr/bin/', 'bin/'],
  ['usr/sbin/', 'bin/'],
  ['usr/lib/', 'lib/'],
  ['usr/libexec/', 'libexec/'],
  ['usr/local/bin/', 'bin/'],
  ['usr/local/lib/node_modules/', 'lib/node_modules/'],
  ['usr/share/git-core/', 'share/git-core/'],
  ['etc/terminfo/', 'share/terminfo/'],
  ['etc/ssl/certs/ca-certificates.crt', 'etc/ca-certificates.crt'],
];
const UNUSED = /^(lib\/(apk|firmware|mdev|modules-load\.d|sysctl\.d|node_modules\/corepack)\/|bin\/(corepack|yarn|yarnpkg|apk|docker-entrypoint\.sh)$)/;

/** The place in the prefix of a path in Alpine, or undefined if it's left out. */
function placeOf(path: string): string | undefined {
  const place = PLACES.find(([from]) => path.startsWith(from));
  const to = place && place[1] + path.slice(place[0].length);
  return to && !UNUSED.test(to) ? to : undefined;
}

/** Writes Alpine's files into the prefix, later layers over earlier ones, and returns the links. */
function assemblePrefix(layers: string[], usr: string): Record<string, string> {
  const links: Record<string, string> = {};
  for (const entry of layers.flatMap((l) => [...readTar(l)])) {
    const to = placeOf(entry.path);
    if (!to || to.endsWith('/')) continue;
    const out = join(usr, to);
    if (entry.type === '0') {
      delete links[to];
      mkdirSync(dirname(out), { recursive: true });
      writeFileSync(out, entry.data);
    } else if (entry.type === '1' || entry.type === '2') {
      // Hard links name a path in the archive; symbolic ones are relative to their own folder.
      const target = placeOf(entry.type === '1' ? posix.normalize(entry.link) : posix.resolve('/', dirname(entry.path), entry.link).slice(1));
      if (!target || target === to) continue;
      rmSync(out, { force: true });
      links[to] = posix.relative(dirname(to), target);
    }
  }
  return links;
}

/** Android has no /usr/bin/env and no /bin/bash, so scripts name the prefix's own programs. */
function patchScripts(usr: string): void {
  for (const path of walk(usr)) {
    if (!lstatSync(path).isFile()) continue;
    const text = readFileSync(path);
    if (text.toString('latin1', 0, 2) !== '#!') continue;
    const now = text.toString('utf8').replace(/^#!\s*(?:\/usr)?\/bin\/(?:env\s+)?(\w+)/, `#!${PREFIX}/bin/$1`);
    writeFileSync(path, now);
  }
}

function patchPrograms(usr: string): void {
  for (const path of walk(usr)) {
    const st = lstatSync(path);
    if (!st.isFile() || st.size < 64 || !isElf(path) || path.endsWith(LOADER)) continue;
    chmodSync(path, 0o755);
    let interpreter = '';
    try {
      interpreter = execFileSync('patchelf', ['--print-interpreter', path], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
    } catch {
      // A library, or a static program.
    }
    if (interpreter) run('patchelf', ['--set-interpreter', `${PREFIX}/lib/${LOADER}`, '--set-rpath', `${PREFIX}/lib`, path]);
    // First in the program's list, so its functions are found before musl's.
    if (interpreter) run('patchelf', ['--add-needed', CALLS, path]);
  }
}

/** The library that keeps programs clear of system calls Android ends them for. */
function buildCalls(usr: string): void {
  const target = ['--target=aarch64-linux-musl', '-fuse-ld=lld', '-nostdlib', '-shared', '-fPIC', '-O2', '-Wall', '-Werror'];
  run('clang', [...target, '-Wl,-z,max-page-size=16384', `-Wl,-soname,${CALLS}`, '-o', join(usr, 'lib', CALLS), join(HERE, 'android-calls.c')]);
}

/** The host as it runs on the Mac, without development packages or the Agent SDK's own `claude`. */
function assembleHost(app: string): void {
  if (!existsSync(join(ROOT, 'node_modules', 'vite'))) run('npm', ['ci']);
  run('npm', ['run', 'build']);
  mkdirSync(app, { recursive: true });
  for (const part of ['package.json', 'package-lock.json', 'server', 'shared', 'dist']) cpSync(join(ROOT, part), join(app, part), { recursive: true });
  run('npm', ['ci', '--omit=dev', '--omit=optional', '--ignore-scripts', '--no-audit', '--no-fund'], app);
}

mkdirSync(CACHE, { recursive: true });
mkdirSync(LIBS, { recursive: true });
mkdirSync(ASSETS, { recursive: true });
rmSync(WORK, { recursive: true, force: true });
const files = join(WORK, 'files');
const usr = join(files, 'usr');
mkdirSync(usr, { recursive: true });

const links = assemblePrefix(await Promise.all(LAYERS.map(layer)), usr);
patchPrograms(usr);
patchScripts(usr);
buildCalls(usr);
renameSync(join(usr, 'lib', LOADER), join(LIBS, 'libmusl_loader.so'));
chmodSync(join(LIBS, 'libmusl_loader.so'), 0o755);
await Promise.all(AGENTS.map(agent));
await ripgrep(usr);
assembleHost(join(files, 'app'));

writeFileSync(join(ASSETS, 'links.json'), JSON.stringify(links));
rmSync(join(ASSETS, 'runtime.zip'), { force: true });
run('zip', ['-q', '-r', '-X', join(ASSETS, 'runtime.zip'), 'usr', 'app'], files);
// Names this build of the runtime: the app unpacks it again when this changes.
writeFileSync(join(ASSETS, 'runtime.id'), createHash('sha256').update(readFileSync(join(ASSETS, 'runtime.zip'))).update(JSON.stringify(links)).digest('hex'));
console.log(`Runtime ready in ${dirname(ASSETS)}`);
