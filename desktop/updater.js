// Mise à jour à la demande : rien n'est cherché ni installé tant que l'utilisateur ne clique pas sur « Mise à jour ».
// Les versions viennent des publications GitHub du projet (build.publish dans package.json) ; l'installateur est vérifié (sha512).
const { app, ipcMain, dialog } = require('electron')

function french(e) {
  const t = String((e && (e.message || e)) || '')
  if (/ENOTFOUND|EAI_AGAIN|INTERNET_DISCONNECTED|NAME_NOT_RESOLVED|ENETUNREACH/i.test(t)) return "Pas de connexion à Internet : vérifier le réseau de ce PC, puis réessayer."
  if (/ETIMEDOUT|TIMED_OUT|ECONNRESET|CONNECTION_(RESET|CLOSED|ABORTED)|NETWORK_CHANGED|socket hang up/i.test(t)) return 'La connexion a été coupée pendant la mise à jour : réessayer.'
  if (/ECONNREFUSED|CONNECTION_REFUSED|TUNNEL|PROXY|BLOCKED_BY/i.test(t)) return "GitHub est bloqué sur ce réseau (pare-feu ou proxy) : demander à l'administrateur réseau d'autoriser github.com."
  if (/CERT|SSL/i.test(t)) return "La connexion sécurisée à GitHub est refusée : vérifier la date et l'heure de ce PC, ou l'antivirus."
  if (/sha512|checksum/i.test(t)) return 'Le fichier reçu est abîmé et n\'a pas été installé : réessayer.'
  if (/ENOSPC/i.test(t)) return 'Plus assez de place sur le disque de ce PC.'
  if (/EACCES|EPERM/i.test(t)) return "Windows ou l'antivirus empêche d'écrire la mise à jour sur ce PC."
  if (/No published versions|latest\.yml|\b404\b/i.test(t)) return "Aucune version n'est disponible sur GitHub pour le moment."
  if (/\b(403|429)\b/.test(t)) return 'GitHub limite les demandes pour le moment : réessayer dans une heure.'
  return 'Mise à jour impossible : ' + t.split('\n')[0].slice(0, 200)
}

module.exports = function setupUpdater({ journal, getWindow, beforeInstall, afterFailure }) {
  let updater = null
  let busy = false

  function get() {
    if (!app.isPackaged) throw new Error("La mise à jour n'existe que dans l'application installée.")
    if (!updater) {
      updater = require('electron-updater').autoUpdater
      updater.autoDownload = false
      updater.autoInstallOnAppQuit = false
      updater.allowDowngrade = false
      updater.logger = { info: () => {}, debug: () => {}, warn: (m) => journal('WARN', `Mise à jour : ${m}`), error: (m) => journal('ERROR', `Mise à jour : ${m}`) }
      updater.on('error', () => {}) // déjà rendue à l'appelant
      updater.on('download-progress', (p) => {
        const w = getWindow()
        if (w && !w.isDestroyed()) w.webContents.send('update:progress', Math.round(p.percent))
      })
    }
    return updater
  }

  // Les erreurs sont rendues dans la réponse : une exception d'ipcMain arriverait précédée d'un texte anglais
  async function guarded(job) {
    if (busy) return { error: 'Une mise à jour est déjà en cours.' }
    busy = true
    try {
      return await job()
    } catch (e) {
      journal('ERROR', `Mise à jour : ${e && e.stack ? e.stack : e}`)
      return { error: app.isPackaged ? french(e) : e.message }
    } finally {
      busy = false
    }
  }

  ipcMain.handle('update:version', () => app.getVersion())

  ipcMain.handle('update:check', () => guarded(async () => {
    const r = await get().checkForUpdates()
    const available = !!(r && r.updateInfo && updater.currentVersion.compare(r.updateInfo.version) < 0)
    journal('INFO', `Mise à jour : version installée ${app.getVersion()}, version sur GitHub ${r && r.updateInfo ? r.updateInfo.version : '?'}`)
    return { current: app.getVersion(), version: r && r.updateInfo ? r.updateInfo.version : app.getVersion(), available }
  }))

  ipcMain.handle('update:install', () => guarded(async () => {
    const u = get()
    await u.downloadUpdate()
    const { response } = await dialog.showMessageBox(getWindow(), {
      type: 'question', title: 'LCT', buttons: ['Installer maintenant', 'Plus tard'], defaultId: 0, cancelId: 1, noLink: true,
      message: 'La mise à jour est prête.',
      detail: "Le logiciel va se fermer une à deux minutes, puis se rouvrir seul. Sur le PC de la station, les pompes ne sont pas pilotées pendant ce temps : vérifier qu'aucune distribution n'est en cours.",
    })
    if (response !== 0) return { postponed: true }
    journal('INFO', 'Mise à jour : installation lancée')
    const failed = (e) => {
      journal('ERROR', `Mise à jour : installation non lancée (${e && e.message ? e.message : e})`)
      dialog.showErrorBox('LCT', french(e))
      afterFailure()
    }
    u.once('error', failed)
    await beforeInstall()
    u.quitAndInstall(true, true)
    return { installing: true }
  }))
}
