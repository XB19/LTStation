// Pont minimal entre la page de configuration et le processus principal (aucun accès Node pour l'interface web).
const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('ltDesktop', {
  getConfig: () => ipcRenderer.invoke('config:get'),
  saveServer: (url) => ipcRenderer.invoke('config:save', url),
  getSetup: () => ipcRenderer.invoke('setup:get'),
  saveSetup: (values) => ipcRenderer.invoke('setup:save', values),
  // Bouton « Mise à jour » (updater.js)
  version: () => ipcRenderer.invoke('update:version'),
  checkUpdate: () => ipcRenderer.invoke('update:check'),
  installUpdate: () => ipcRenderer.invoke('update:install'),
  onUpdateProgress: (fn) => {
    const h = (_e, percent) => fn(percent)
    ipcRenderer.on('update:progress', h)
    return () => ipcRenderer.removeListener('update:progress', h)
  },
})
