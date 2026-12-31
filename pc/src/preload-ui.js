'use strict';
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('mono', {
  call: (name, ...args) => ipcRenderer.invoke('call', name, ...args),
  on: (name, f) => { ipcRenderer.on(name, (e, ...args) => f(...args)); },
});
