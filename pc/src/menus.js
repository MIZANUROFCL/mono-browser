'use strict';
const { Menu, clipboard } = require('electron');
const urls = require('./urls');
const line = { type: 'separator' };
const show = (win, list) => { const l = list.flat().filter(Boolean); while (l.at(-1)?.type === 'separator') l.pop(); Menu.buildFromTemplate(l.filter((x, i) => !(x.type === 'separator' && (!i || l[i - 1].type === 'separator'))).map(x => x.label ? { ...x, label: x.label.replace(/&/g, '&&') } : x)).popup({ window: win.base }); };
const cut = s => { s = s.replace(/\s+/g, ' ').trim(); return s.length > 26 ? s.slice(0, 25) + '…' : s; };

/** The right mouse button on a page. */
exports.page = (b, t, p) => {
  const wc = t.wc, win = t.win, at = { after: t, private: t.private }, link = p.linkURL && urls.isWeb(p.linkURL) ? p.linkURL : '', media = p.mediaType === 'image' || p.mediaType === 'video' || p.mediaType === 'audio';
  const i = (label, click, o) => ({ label, click, ...o }), can = p.editFlags, sel = p.selectionText.trim();
  show(win, [
    link && [i('Open link in new tab', () => win.add({ url: link, back: true, opener: t.id, ...at })), i('Open link in new window', () => b.window({ url: link, private: t.private })), !t.private && i('Open link in private tab', () => win.add({ url: link, after: t, private: true })), line,
      i('Copy link', () => clipboard.writeText(b.store.set.cleanLinks ? urls.clean(link) : link)), i('Save link as…', () => b.saveAs(t, link)), !t.private && i('Add link to reading list', () => b.readLater(link, p.linkText)), line],
    media && [p.srcURL && urls.isWeb(p.srcURL) && i(`Open ${p.mediaType} in new tab`, () => win.add({ url: p.srcURL, ...at })), p.srcURL && i(`Save ${p.mediaType} as…`, () => b.saveAs(t, p.srcURL)), p.mediaType === 'image' && i('Copy image', () => wc.copyImageAt(p.x, p.y)), p.srcURL && urls.isWeb(p.srcURL) && i(`Copy ${p.mediaType} address`, () => clipboard.writeText(p.srcURL)),
      p.mediaType === 'video' && i('Picture in picture', () => b.pip(t)), line],
    p.misspelledWord && [...p.dictionarySuggestions.slice(0, 5).map(w => i(w, () => wc.replaceMisspelling(w))), i('Add to dictionary', () => wc.session.addWordToSpellCheckerDictionary(p.misspelledWord)), line],
    p.isEditable && [i('Undo', () => wc.undo(), { enabled: can.canUndo }), i('Redo', () => wc.redo(), { enabled: can.canRedo }), line, i('Cut', () => wc.cut(), { enabled: can.canCut }), i('Copy', () => wc.copy(), { enabled: can.canCopy }), i('Paste', () => wc.paste(), { enabled: can.canPaste }), i('Paste as plain text', () => wc.pasteAndMatchStyle(), { enabled: can.canPaste }), i('Select all', () => wc.selectAll()),
      p.formControlType === 'input-password' && b.store.set.savePasswords && [line, i('Suggest a strong password', () => b.forms.suggest(t))], line],
    sel && !p.isEditable && [i('Copy', () => wc.copy())],
    sel && [i(`Search ${b.store.set.engine} for “${cut(sel)}”`, () => win.add({ url: urls.resolve(sel, b.engine()), ...at })), i('Translate selection', () => win.add({ url: `https://translate.google.com/?sl=auto&tl=${b.language()}&op=translate&text=${encodeURIComponent(sel.slice(0, 4000))}`, ...at })), line],
    !link && !media && !p.isEditable && !sel && [i('Back', () => t.back(), { enabled: t.canBack }), i('Forward', () => t.forward(), { enabled: t.canForward }), i('Reload', () => t.reload()), line, i('Save page as…', () => b.tool(win, 'save')), i('Print…', () => b.tool(win, 'print')), i('Translate page', () => b.tool(win, 'translate')), i('Reader', () => b.tool(win, 'reader')), line, i('View page source', () => b.tool(win, 'source'))],
    b.store.set.adblock && !p.isEditable && [i('Hide this element…', () => b.pick(t))],
    i('Inspect', () => { wc.inspectElement(p.x, p.y); }),
  ]);
};
/** The right mouse button in one of the app's own text fields. */
exports.field = (win, p) => { const wc = win.ui.webContents, can = p.editFlags; show(win, [p.isEditable && { label: 'Cut', enabled: can.canCut, click: () => wc.cut() }, { label: 'Copy', enabled: can.canCopy, click: () => wc.copy() }, p.isEditable && [{ label: 'Paste', enabled: can.canPaste, click: () => wc.paste() }, { label: 'Paste and go', enabled: can.canPaste, click: () => win.send('paste', clipboard.readText()) }, { label: 'Select all', click: () => wc.selectAll() }]]); };
const title = (win, g) => g.name || (win.members(g).length === 1 ? cut(win.members(g)[0].name()) : win.members(g).length + ' tabs'), name = (win, g) => { if (g) { win.ui.webContents.focus(); win.send('group', { id: g.id, name: g.name }); } };
/** The right mouse button on the name of a group. */
exports.group = (b, win, g) => {
  const i = (label, click, o) => ({ label, click, ...o }), m = win.members(g);
  show(win, [i('Name…', () => name(win, g)), i('New tab in the group', () => win.add({ after: m.at(-1) })), i(g.closed ? 'Open' : 'Fold', () => win.fold(g, !g.closed)), i('Move to new window', () => win.tearOff(m, g), { enabled: m.length < win.tabs.length }), line, i('Ungroup', () => win.ungroup(m)), i(m.length === 1 ? 'Close the tab' : `Close ${m.length} tabs`, () => { if (m.length === win.tabs.length) win.add(); m.forEach(t => win.close(t)); })]);
};
/** The right mouse button on a tab. */
exports.tab = (b, win, t) => {
  const i = (label, click, o) => ({ label, click, ...o }), others = win.tabs.filter(x => x !== t && !x.pinned), n = win.tabs.indexOf(t), s = b.store.set, amp = x => x.replace(/&/g, '&&'), site = urls.isWeb(t.url) && !t.page ? urls.site(t.url) : '', alike = site ? win.tabs.filter(x => !x.pinned && !x.page && urls.site(x.url) === site) : [];
  show(win, [
    i('New tab', () => win.add({ after: t })), line,
    i('Reload', () => t.reload(), { enabled: !t.page }), i('Duplicate', () => b.duplicate(t)), i(t.pinned ? 'Unpin' : 'Pin', () => win.pin(t, !t.pinned)), i(t.muted ? 'Unmute' : 'Mute', () => t.mute(!t.muted)), i('Move to new window', () => win.tearOff(t), { enabled: win.tabs.length > 1 }), i('Put to sleep', () => t.sleep(), { enabled: !!t.view && !t.page && t !== win.active }), line,
    s.tabGroups && !t.pinned && [{ label: 'Add to group', submenu: [i('New group', () => name(win, win.gather([t]))), ...win.groups.filter(g => g.id !== t.group).map(g => i(amp(title(win, g)), () => win.gather([t], g)))] }, t.group && i('Take out of the group', () => win.ungroup(t)), alike.length > 1 && i(`Group the ${alike.length} tabs of ${site}`, () => { const g = win.gather(alike); g.name = site.split('.')[0]; win.changed(); }), line],
    i('Tabs on the side', () => b.setting('sideTabs', !s.sideTabs), { type: 'checkbox', checked: s.sideTabs }), line,
    i('Close', () => win.close(t)), i('Close others', () => others.forEach(x => win.close(x)), { enabled: !!others.length }), i('Close tabs to the right', () => win.tabs.slice(n + 1).filter(x => !x.pinned).forEach(x => win.close(x)), { enabled: win.tabs.slice(n + 1).some(x => !x.pinned) }), line,
    i('Reopen closed tab', () => b.reopen(win), { enabled: !!b.closedTabs.length }),
  ]);
};
