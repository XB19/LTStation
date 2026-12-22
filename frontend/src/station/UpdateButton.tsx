import { useEffect, useState, type ReactNode } from 'react'
import { App, Button, Modal, Progress } from 'antd'
import { CloudDownloadOutlined } from '@ant-design/icons'

/** Pont de l'application de bureau (desktop/preload.js) ; absent dans un navigateur et avant la version 1.5.0. */
interface LtDesktop {
  version?: () => Promise<string>
  checkUpdate?: () => Promise<{ error?: string; current?: string; version?: string; available?: boolean }>
  installUpdate?: () => Promise<{ error?: string; postponed?: boolean; installing?: boolean }>
  onUpdateProgress?: (fn: (percent: number) => void) => () => void
}
const desktop = (window as { ltDesktop?: LtDesktop }).ltDesktop

/** « Mise à jour » : cherche une nouvelle version sur GitHub seulement quand on clique. */
export default function UpdateButton({ children }: { children?: ReactNode }) {
  const [modal, holder] = Modal.useModal()
  const { message } = App.useApp()
  const [version, setVersion] = useState('')
  const [checking, setChecking] = useState(false)
  const [percent, setPercent] = useState<number | null>(null)

  useEffect(() => { desktop?.version?.().then(setVersion).catch(() => {}) }, [])
  useEffect(() => desktop?.onUpdateProgress?.(setPercent), [])

  if (!desktop?.checkUpdate) return children ? <div className="sw-update">{children}</div> : null

  const install = async () => {
    setPercent(0)
    const r = await desktop.installUpdate!()
    if (r.installing) return
    setPercent(null)
    if (r.error) modal.error({ title: 'Mise à jour', content: r.error })
    else message.info('Mise à jour remise à plus tard.')
  }

  const check = async () => {
    setChecking(true)
    const r = await desktop.checkUpdate!()
    setChecking(false)
    if (r.error) modal.error({ title: 'Mise à jour', content: r.error })
    else if (!r.available) modal.success({ title: 'Le logiciel est à jour', content: `Version installée : ${r.current}` })
    else modal.confirm({
      title: `La version ${r.version} est disponible`,
      content: `Version installée : ${r.current}. Le téléchargement se fait pendant que vous travaillez ; une confirmation est demandée avant l'installation.`,
      okText: 'Télécharger', cancelText: 'Plus tard', onOk: () => { void install() },
    })
  }

  return (
    <div className="sw-update">
      {holder}
      {children}
      {percent === null
        ? <Button size="small" type="text" icon={<CloudDownloadOutlined />} loading={checking} onClick={check} title={version ? `Version installée : ${version}` : undefined}>
            Mise à jour
          </Button>
        : <span className="sw-update-progress">Téléchargement <Progress percent={percent} size="small" /></span>}
    </div>
  )
}
