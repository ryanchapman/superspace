// Bridge to the Superspace Android app (apps/android), which shows this page in a WebView.
// Returns nothing useful in a browser: `isAndroidApp()` is false there.
//
// The app hands the page one MessagePort with WebView.postWebMessage. Such a message has an empty
// origin, which no page or frame can send, so agent-made frames can neither reach the app nor pose
// as it. Everything here fails closed: no port or no answer means "no".

const HELLO = 'superspace:android';
const CONNECT_MS = 5000;

export interface AndroidAlerts {
  on: boolean;
}

type Method = 'confirm' | 'alerts' | 'alerts-on' | 'alerts-off' | 'alerts-test' | 'sign-in-claude' | 'sign-in-codex';

interface Reply {
  id: number;
  ok: boolean;
  error?: string;
  on?: boolean;
}

let port: MessagePort | undefined;
let nextId = 1;
const waiting = new Map<number, (reply: Reply) => void>();
const connected: (() => void)[] = [];

export function isAndroidApp(): boolean {
  return typeof navigator !== 'undefined' && /\bSuperspaceAndroid\//.test(navigator.userAgent);
}

/** The page comes from the host on this phone, not from a Mac. */
export function isPhoneHost(): boolean {
  return isAndroidApp() && location.hostname === '127.0.0.1';
}

/** Listens for the app's port. Call once, before the page has finished loading. */
export function initAndroidBridge(): void {
  if (!isAndroidApp()) return;
  addEventListener('message', (e: MessageEvent) => {
    if (e.data !== HELLO || e.origin !== '' || e.source !== null || !e.ports[0]) return;
    port = e.ports[0];
    port.onmessage = (m: MessageEvent) => {
      const reply = JSON.parse(String(m.data)) as Reply;
      waiting.get(reply.id)?.(reply);
      waiting.delete(reply.id);
    };
    for (const fn of connected.splice(0)) fn();
  });
}

function whenConnected(): Promise<void> {
  if (port) return Promise.resolve();
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('The Superspace app isn’t answering. Close it and open it again.')), CONNECT_MS);
    connected.push(() => {
      clearTimeout(timer);
      resolve();
    });
  });
}

async function call(method: Method): Promise<Reply> {
  await whenConnected();
  const id = nextId++;
  const reply = await new Promise<Reply>((resolve) => {
    waiting.set(id, resolve);
    port!.postMessage(JSON.stringify({ id, method }));
  });
  if (!reply.ok) throw new Error(reply.error ?? 'The Superspace app refused.');
  return reply;
}

/**
 * Asks for the phone's fingerprint or screen lock before a risky approval, as Face ID does on
 * iPhone. Throws unless the app confirms it; does nothing outside the app.
 */
export async function confirmOnPhone(): Promise<void> {
  if (isAndroidApp()) await call('confirm');
}

export async function androidAlerts(change?: 'on' | 'off'): Promise<AndroidAlerts> {
  const reply = await call(change ? `alerts-${change}` : 'alerts');
  return { on: reply.on === true };
}

export async function testAndroidAlert(): Promise<void> {
  await call('alerts-test');
}

/** Opens the app's own sign-in screen, which runs the agent's official login. */
export async function signInOnPhone(backend: 'claude' | 'codex'): Promise<void> {
  await call(`sign-in-${backend}`);
}
