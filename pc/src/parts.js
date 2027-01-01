'use strict';
const fs = require('fs'), { EventEmitter } = require('events');
const MIN = 4 << 20, SPLIT = 1 << 20, wait = (ms, stop) => new Promise(f => { const t = setTimeout(f, ms); stop?.addEventListener('abort', () => { clearTimeout(t); f(); }, { once: true }); });

/** What tells one state of a file from the next. Without it, parts of two different files could end up in one. */
const mark = h => { const e = h.get('etag') || '', m = h.get('last-modified') || ''; return e && !e.startsWith('W/') ? e : m; };

/**
 * One file, fetched in several parts at once over connections of their own. It answers to the same calls as Electron's
 * DownloadItem. [o]: url, path, size, mark, count, get(number, headers, signal) which asks for a piece, and [left], the
 * pieces still missing: [from, to] with [to] not included.
 */
class Parts extends EventEmitter {
  constructor(o) { super(); Object.assign(this, o); this.temp = o.path + '.monopart'; this.left ??= Parts.cut(o.size, o.count); this.paused = false; this.over = false; this.busy = new Map(); this.stop = new AbortController(); }
  static cut(size, n) { const step = Math.ceil(size / n); return Array.from({ length: n }, (x, i) => [i * step, Math.min(size, (i + 1) * step)]).filter(p => p[0] < p[1]); }
  static worth(size, n) { return n > 1 && size >= MIN; }
  getReceivedBytes() { return this.size - this.pieces().reduce((n, p) => n + p[1] - p[0], 0); }
  getTotalBytes() { return this.size; }
  getSavePath() { return this.path; }
  isPaused() { return this.paused; }
  canResume() { return !this.over; }
  /** All which is missing, in a form that can be kept. */
  pieces() { return [...this.left, ...this.busy.values()].filter(p => p[0] < p[1]).map(p => [p[0], p[1]]); }
  pause() { if (this.over || this.paused) return; this.paused = true; this.stop.abort(); this.emit('updated', {}, 'progressing'); }
  resume() { if (this.over || !this.paused) return; this.paused = false; this.stop = new AbortController(); this.emit('updated', {}, 'progressing'); this.run(); }
  cancel() { if (!this.over) this.end('cancelled'); }
  /** The program closes: what is there stays for the next time. */
  rest() { this.over = true; this.stop.abort(); this.file?.close().catch(() => {}); this.file = null; }
  async end(how) {
    if (this.over) return; this.over = true; this.stop.abort();
    try { await this.file?.close(); } catch {}
    this.file = null;
    if (how === 'completed') try { fs.rmSync(this.path, { force: true }); fs.renameSync(this.temp, this.path); } catch { how = 'interrupted'; }
    if (how === 'cancelled') fs.rmSync(this.temp, { force: true });
    this.emit('done', {}, how);
  }

  /** Asks for the first piece. Only when the server gives exactly that does the rest begin. */
  async try() {
    let r; const s = this.stop.signal;
    if (!this.left.length) return true;
    try { r = await this.ask(0, this.left[0], s); } catch (e) { this.silent = !e.other; return false; }
    if (!r || this.over) { r?.body?.cancel().catch(() => {}); return false; }
    this.first = r; return true;
  }
  /** null if the server has none, [false] if it is another file by now. */
  async ask(n, p, signal) {
    const r = await this.get(n, { Range: `bytes=${p[0]}-${p[1] - 1}`, 'Accept-Encoding': 'identity' }, signal), c = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(r.headers.get('content-range') || '');
    if (r.status === 206 && c && +c[1] === p[0] && +c[3] === this.size && !r.headers.get('content-encoding') && mark(r.headers) === this.mark) return r;
    r.body?.cancel().catch(() => {});
    if (r.status === 206 || r.status === 200 || r.status === 412 || r.status === 416) throw Object.assign(new Error('Another file'), { other: true });
    return null;
  }
  /** One at a time: those of before a pause may still be writing. */
  run() { return this.running = Promise.resolve(this.running).then(() => this.all(this.stop.signal)); }
  async all(signal) {
    if (signal.aborted || this.over) return;
    try { this.file ??= await fs.promises.open(this.temp, fs.existsSync(this.temp) ? 'r+' : 'w'); } catch { return this.end('interrupted'); }
    if (signal.aborted || this.over) return;
    await Promise.all(Array.from({ length: this.count }, (x, n) => this.work(n, signal)));
    if (signal.aborted || this.over) return;
    this.end(this.pieces().length ? 'interrupted' : 'completed');
  }
  /** Something to do: a piece which waits, or the second half of the longest one. */
  next() {
    if (this.left.length) return this.left.shift();
    const p = [...this.busy.values()].sort((a, b) => (b[1] - b[0]) - (a[1] - a[0]))[0];
    if (!p || p[1] - p[0] < 2 * SPLIT) return null;
    const half = p[0] + Math.ceil((p[1] - p[0]) / 2), q = [half, p[1]]; p[1] = half; return q;
  }
  async work(n, signal) {
    for (let tries = 0; !signal.aborted;) {
      const p = this.next(); if (!p) return;
      this.busy.set(n, p); let r = null, got = false;
      // A connection which says nothing any more is given up for a new one.
      const dead = new AbortController(); let timer; const alive = () => { clearTimeout(timer); timer = setTimeout(() => { dead.abort(); r?.body?.cancel().catch(() => {}); }, 30000); };
      try {
        alive();
        if (n === 0 && this.first) { r = this.first; this.first = null; } else r = await this.ask(n, p, AbortSignal.any([signal, dead.signal]));
        if (r) for await (const b of r.body) {
          alive();
          const c = b.subarray(0, Math.max(0, p[1] - p[0]));
          // Another worker may take the end of this piece while it is being written.
          if (c.length) { await this.file.write(c, 0, c.length, p[0]); p[0] += c.length; got = true; }
          if (signal.aborted || p[0] >= p[1]) break;
          this.emit('updated', {}, 'progressing');
        }
      } catch (e) { if (e.other && !signal.aborted) { clearTimeout(timer); this.busy.delete(n); this.left.push(p); fs.rmSync(this.temp, { force: true }); this.other = true; return this.end('interrupted'); } if (e.code && /^E(NOSPC|IO|ACCES|PERM|BADF)$/.test(e.code) && !signal.aborted) { clearTimeout(timer); this.busy.delete(n); this.left.push(p); return this.end('interrupted'); } }
      clearTimeout(timer); this.busy.delete(n); if (p[0] < p[1]) this.left.push(p); else { tries = 0; continue; }
      if (signal.aborted) return;
      if (got) tries = 0;
      // A server which allows few connections is left to the others; the last one stays and tries for a while.
      if (++tries > 2 && this.busy.size) return;
      if (tries > 8) return;
      await wait(Math.min(8000, 400 * 2 ** tries), signal);
    }
  }
}
module.exports = { Parts, mark };
