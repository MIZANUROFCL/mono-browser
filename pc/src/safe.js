'use strict';
const fs = require('fs');
/** Files sealed with a key which the system keeps for this user of the computer. Electron seals beside everything else, so writes to one file wait in line. */
class Safe {
  constructor(api) { this.api = api; this.going = new Map(); }
  async able() { try { return await this.api.isAsyncEncryptionAvailable(); } catch { return false; } }
  async read(file) { await this.going.get(file)?.catch(() => {}); return (await this.api.decryptStringAsync(fs.readFileSync(file))).result; }
  /** Written aside first, so that a power cut leaves the old one whole. */
  write(file, text) { return this.line(file, async () => { const b = await this.api.encryptStringAsync(text); fs.writeFileSync(file + '.new', b, { mode: 0o600 }); fs.renameSync(file + '.new', file); }); }
  remove(file) { return this.line(file, () => fs.rmSync(file, { force: true })); }
  line(file, f) { const p = (this.going.get(file) || Promise.resolve()).catch(() => {}).then(f), end = () => { if (this.going.get(file) === p) this.going.delete(file); }; this.going.set(file, p); p.then(end, end); return p; }
  /** Whether something is still to be written, and when all of it is. */
  get busy() { return this.going.size > 0; }
  async settled() { while (this.busy) await Promise.allSettled([...this.going.values()]); }
}
module.exports = { Safe };
