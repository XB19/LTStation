import { useCallback, useEffect, useState } from 'react'
import { Alert, Button, Modal } from 'antd'
import { get, post } from '../api/http'

interface ReaderState { state: 'PRET' | 'CARTE' | 'ABSENT' | 'BLOQUE'; text: string; restarts: number; error?: string }

const LABEL = { PRET: 'Lecteur prêt', CARTE: 'Carte posée', ABSENT: 'Lecteur absent', BLOQUE: 'Lecteur bloqué' }

/** État du lecteur de cartes, et sa remise en marche sans fermer le logiciel. */
export default function ReaderButton() {
  const [s, setS] = useState<ReaderState | null>(null)
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState<'' | 'reset' | 'repair'>('')

  const refresh = useCallback(async () => {
    try { setS(await get<ReaderState>('/sw/reader')) } catch { /* serveur occupé : nouvel essai au prochain passage */ }
  }, [])

  // Une demande à la fois : la suivante part 3 secondes après la réponse
  useEffect(() => {
    if (busy) return
    let timer = 0
    let stop = false
    const loop = async () => {
      if (!document.hidden) await refresh()
      if (!stop) timer = window.setTimeout(loop, 3000)
    }
    void loop()
    return () => { stop = true; window.clearTimeout(timer) }
  }, [refresh, busy])

  const run = async (action: 'reset' | 'repair') => {
    setBusy(action)
    try { setS(await post<ReaderState>(`/sw/reader/${action}`)) }
    catch { setS((x) => x && { ...x, error: 'Le logiciel n\'a pas répondu : réessayer.' }) }
    setBusy('')
  }

  if (!s) return null
  const ok = s.state === 'PRET' || s.state === 'CARTE'
  return (
    <>
      <Button size="small" type="text" onClick={() => setOpen(true)} title={s.text}><i className={`sw-reader-dot ${s.state}`} />{LABEL[s.state]}</Button>
      <Modal open={open} title="Lecteur de cartes" onCancel={() => setOpen(false)} footer={[
        <Button key="repair" loading={busy === 'repair'} disabled={busy === 'reset'} onClick={() => run('repair')}>Réparer (administrateur)</Button>,
        <Button key="reset" type="primary" loading={busy === 'reset'} disabled={busy === 'repair'} onClick={() => run('reset')}>Réinitialiser le lecteur</Button>,
      ]}>
        <Alert showIcon type={ok ? 'success' : s.state === 'ABSENT' ? 'warning' : 'error'} message={LABEL[s.state]} description={s.text} />
        {s.error && <Alert showIcon type="error" message={s.error} style={{ marginTop: 12 }} />}
        <p style={{ marginTop: 16 }}><b>Réinitialiser</b> relance la liaison avec le lecteur en une seconde environ. Le logiciel reste ouvert et les pompes ne sont pas arrêtées. Ne pas le faire pendant l'écriture d'une carte.</p>
        <p><b>Réparer</b> redémarre le lecteur et le service « Cartes à puce » de Windows, si la réinitialisation n'a pas suffi. Windows demande un compte administrateur.</p>
      </Modal>
    </>
  )
}
