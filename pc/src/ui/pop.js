'use strict';
mono.on('pop', o => {
  document.documentElement.classList.toggle('dark', o.dark);
  const box = document.createElement('div'); box.className = o.kind;
  if (o.kind === 'link') box.textContent = o.text;
  else if (o.kind === 'toast') { const t = document.createElement('span'); t.textContent = o.text; box.append(t); if (o.act) { const b = document.createElement('button'); b.textContent = o.act; b.onclick = () => mono.call('toasted'); box.append(b); } }
  else for (const r of o.rows) { const e = document.createElement('button'); for (const t of [r.title, r.sub]) { const d = document.createElement('div'); d.textContent = t; e.append(d); } e.onmousedown = ev => { ev.preventDefault(); mono.call('fill', r.id); }; box.append(e); }
  document.body.replaceChildren(box);
  if (o.kind === 'toast') { const c = document.createElement('canvas').getContext('2d'); c.font = getComputedStyle(document.body).font; mono.call('popWidth', Math.ceil(c.measureText(o.text).width) + 40 + (o.act ? Math.ceil(c.measureText(o.act).width) + 44 : 0)); }
});
