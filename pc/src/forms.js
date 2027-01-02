'use strict';
const urls = require('./urls');
const { Vault } = require('./vault');
/** Offers saved logins for a field, and to save new ones. login.js in the page tells what happens there. */
class Forms {
  constructor(b) { this.b = b; }
  async heard(t, frame, m) {
    const s = this.b.store.set, url = frame?.url || '';
    if (!urls.isWeb(url)) return;
    if (m.t === 'focus') {
      t.field = { frame, url };
      if (!s.fillForms || !m.login || t !== t.win.active) return this.away(t);
      if (m.fresh) return this.offer(t, m, [{ id: 'new', title: 'Suggest a strong password', sub: 'It is saved when you send the form' }]);
      const mine = t.field; await this.b.vault.load(); if (t.field !== mine) return;
      const have = this.b.vault.for(url).slice(0, 5);
      if (have.length) this.offer(t, m, have.map(l => ({ id: l.id, title: l.user || 'No user name', sub: l.site }))); else this.away(t);
    } else if (m.t === 'blur') setTimeout(() => this.away(t), 200);
    else if (m.t === 'user') t.user = { site: urls.site(url), user: String(m.user).slice(0, 300) };
    else if (m.t === 'sent') this.sent(t, url, String(m.user || '').slice(0, 300), String(m.pass || '').slice(0, 1000));
  }
  offer(t, m, rows) {
    const z = t.zoom, a = m.at;
    t.win.pop({ kind: 'logins', rows, x: t.win.left() + (a ? Math.round(a[0] * z) : 60), y: t.win.top + (a ? Math.round(a[1] * z) + 4 : 8), tall: 44 });
    t.win.popTab = t;
  }
  away(t) { if (t.win.popKind === 'logins') t.win.pop(null, t); }
  tell(t, m) { try { if (t.field && t.field.frame.url === t.field.url) t.field.frame.send('frame:form', JSON.stringify(m)); } catch {} }
  /** The user picked one in the box below the field. */
  async pick(t, id) {
    this.away(t);
    if (!t.field) return;
    if (id === 'new') return this.suggest(t);
    await this.b.vault.load(); if (!t.field) return;
    const l = this.b.vault.for(t.field.url).find(l => l.id === id);
    if (l && this.b.store.set.lockFill && !await this.b.unlock(t.win)) return;
    if (l) this.tell(t, { t: 'fill', user: l.user, pass: l.pass });
    t.wc?.focus();
  }
  suggest(t) { this.tell(t, { t: 'fill', fresh: true, pass: Vault.make() }); t.wc?.focus(); }
  async sent(t, url, user, pass) {
    const s = this.b.store.set, host = urls.host(url);
    if (!user && t.user?.site === urls.site(url)) user = t.user.user;
    if (!s.savePasswords || t.private || !pass || s.neverSave.includes(host) || !await this.b.vault.able()) return;
    await this.b.vault.load();
    const how = this.b.vault.state(url, user, pass);
    if (!how) return;
    clearTimeout(t.saving);
    // Asked on the page which follows; many send their form more than once.
    t.saving = setTimeout(async () => {
      if (t.closed) return;
      const a = await this.b.ask(t, { type: 'login-save', host, user, changed: how === 'changed', stays: true });
      if (a?.never) { s.neverSave.push(host); this.b.store.files.settings.save(); } else if (a?.yes) { try { await this.b.vault.put(url, user, pass); t.win.send('toast', 'Password saved'); } catch { t.win.send('toast', 'Could not save the password'); } }
    }, 900);
  }
}
module.exports = { Forms };
