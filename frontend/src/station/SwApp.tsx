import { useEffect, useState } from 'react'
import { Button, Modal, Result } from 'antd'
import { get, post } from '../api/http'
import RemoteForm from './winforms/RemoteForm'
import { tr } from './winforms/WinForm'
import UpdateButton from './UpdateButton'
import ReaderButton from './ReaderButton'

/**
 * Logiciel Station (StationSoftware.exe) : démarrage comme Program.cs.
 *  - fin de validité de la station : message puis arrêt ;
 *  - licence absente : assistant StationCreate (mode IC) ou NormalRegister (mode Normal) ;
 *  - Auto = 0 : fenêtre Login, puis Station (mode IC) ou NormalMainForm (mode Normal) ;
 *  - Auto ≠ 0 : premier employé connecté automatiquement, puis NormalMainForm.
 * Les fenêtres ouvertes par Form.Show() s'affichent par-dessus la fenêtre principale.
 */

interface Boot {
  outOfTime: boolean
  registered: boolean
  systemType: number
  auto: number
  texts: Record<string, string>
}

type Stage = { kind: 'boot' } | { kind: 'form'; form: string; next: string | null; args?: Record<string, unknown> } | { kind: 'main'; form: string } | { kind: 'exit'; text?: string }

/** CardMake (ICBoxCard.exe) : même application, ouverte avec ?cardmake=1. */
const CARD_MAKE = new URLSearchParams(window.location.search).has('cardmake')

interface Opened {
  key: number
  form: string
  args: Record<string, unknown>
  parent?: string
  /** Fenêtre déjà créée sur le serveur (Form.Show() d une instance) */
  attachId?: string
}

export default function SwApp() {
  const [stage, setStage] = useState<Stage>({ kind: 'boot' })
  const [boot, setBoot] = useState<Boot | null>(null)
  const [opened, setOpened] = useState<Opened[]>([])

  const mainForm = (b: Boot) => (b.systemType === 1 ? 'NormalForm.NormalMainForm' : 'Station')

  const start = async () => {
    setOpened([])
    setStage({ kind: 'boot' })
    try {
      if (CARD_MAKE) {
        // Program.cs de CardMake : poste activé → Login, sinon Active puis nouveau contrôle du poste
        const c = await get<{ valid?: boolean; mac?: string; error?: string }>('/sw/cardmake/boot')
        if (c.error) setStage({ kind: 'exit', text: c.error })
        else if (c.valid) setStage({ kind: 'form', form: 'CardMake.Login', next: 'CardMake.Main_UI' })
        else setStage({ kind: 'form', form: 'CardMake.Active', next: null, args: { MacD: c.mac } })
        return
      }
      const b = await get<Boot>('/sw/boot')
      setBoot(b)
      if (b.outOfTime) {
        Modal.error({ title: tr(b.texts?.OutOfTime ?? 'OutOfTime'), okText: 'OK' })
        setStage({ kind: 'exit', text: b.texts?.OutOfTime })
        return
      }
      if (!b.registered) {
        setStage({ kind: 'form', form: b.systemType === 1 ? 'NormalForm.NormalRegister' : 'StationCreate', next: mainForm(b) })
        return
      }
      if (b.auto === 0) {
        setStage({ kind: 'form', form: 'Login', next: mainForm(b) })
        return
      }
      await post('/sw/autologin')
      setStage({ kind: 'main', form: 'NormalForm.NormalMainForm' })
    } catch {
      setStage({ kind: 'exit', text: 'Le logiciel Station ne répond pas.' })
    }
  }

  useEffect(() => {
    start()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const open = (form: string, args: Record<string, unknown>, parent?: string, attachId?: string) =>
    setOpened((o) => [...o, { key: Date.now() + Math.random(), form, args, parent, attachId }])

  if (stage.kind === 'boot') {
    return <div className="lct-splash"><img src="/lct-blanc.png" alt="LCT, Lomé Container Terminal" /><i /></div>
  }
  if (stage.kind === 'exit') {
    return (
      <Result icon={<img src="/lct-blanc.png" alt="LCT, Lomé Container Terminal" className="lct-plaque" />} title={CARD_MAKE ? 'Création de cartes' : 'LCT'} subTitle={stage.text ? tr(stage.text) : 'Le logiciel a été fermé.'}
        extra={<Button type="primary" onClick={start}>Relancer</Button>} />
    )
  }
  if (stage.kind === 'form') {
    return (
      <div className="sw-desktop">
        <UpdateButton />
        {/* key : une fenêtre neuve à chaque étape (sinon l'état de la page de connexion passerait à la fenêtre principale) */}
        <RemoteForm key={`form:${stage.form}`} form={stage.form} args={stage.args} onOpen={open}
          onClose={(result) => {
            if (result === 'OK' && stage.form === 'CardMake.Active') start()
            else if (result === 'OK' && stage.next) setStage({ kind: 'main', form: stage.next })
            else setStage({ kind: 'exit' })
          }} />
        {opened.map((o) => (
          <RemoteForm key={o.key} form={o.form} args={o.args} parent={o.parent} attachId={o.attachId} onOpen={open}
            onClose={() => setOpened((x) => x.filter((y) => y.key !== o.key))} />
        ))}
      </div>
    )
  }
  return (
    <div className="sw-main">
      <UpdateButton><ReaderButton /></UpdateButton>
      {/* Main_UI de CardMake garde sa taille d'origine (497 × 563) */}
      <div className={CARD_MAKE ? 'sw-cardmake' : undefined} style={CARD_MAKE ? undefined : { display: 'contents' }}>
        <RemoteForm key={`main:${stage.form}`} form={stage.form} framed={false} onOpen={open} onClose={() => setStage({ kind: 'exit' })} />
      </div>
      {opened.map((o) => (
        <RemoteForm key={o.key} form={o.form} args={o.args} parent={o.parent} attachId={o.attachId} onOpen={open}
          onClose={() => setOpened((x) => x.filter((y) => y.key !== o.key))} />
      ))}
      {boot && null}
    </div>
  )
}
