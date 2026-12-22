import { useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react'
import { Button, Checkbox, Modal, Space } from 'antd'
import dayjs from 'dayjs'
import { http } from '../../api/http'
import Win from './Win'
import WinForm, { getLayout, tr, type Ctrl, type GridProps, type Option } from './WinForm'
import ScaledGrid from './ScaledGrid'

/** Conteneurs dont les fenêtres intégrées sont disposées en grille agrandie (taille d'origine de la tuile). */
const GRIDS: Record<string, { form: string; cols: number; w: number; h: number }> = {
  GunPage: { form: 'Nozzle', cols: 3, w: 238, h: 251 },
}

/**
 * Fenêtre du logiciel Station dont la logique s'exécute sur le serveur (/api/sw/form) : la mise en
 * page d'origine est affichée par WinForm, chaque événement déclaré dans le .cs d'origine (Click,
 * SelectedIndexChanged, CellClick, Tick…) est envoyé au serveur avec la saisie, puis l'état
 * modifié, les messages et les questions (Oui/Non, sous-fenêtre) sont appliqués.
 */

type Props = Record<string, unknown>
type Row = Record<string, unknown>

interface GridState {
  rows: Row[]
  current: number
  visible?: Record<string, boolean>
  headers?: Record<string, string>
  options?: Record<string, { value: string; label: string }[]>
  /** Colonnes ajoutées par le code (Columns.Add) */
  added?: { name: string; header: string; width: number; check: boolean }[]
}

interface Suspend {
  type: 'confirm' | 'dialog'
  key: string
  text?: string
  form?: string
  args?: Props
}

interface Message {
  text?: string
  caption?: string
  error?: boolean
  open?: string
  args?: Props
  download?: string
  contentType?: string
  data?: string
  print?: string[]
  /** Reçu mis en page (recharge, débit, consommation) : printReceipt */
  receipt?: Receipt
  /** Sous-fenêtre / question dont la suite est exécutée sur le serveur ($continue) */
  dialog?: string
  confirm?: string
  key?: string
  /** ExecuteJavascript d'une fenêtre web */
  js?: string
  /** OpenFileDialog : filtre d'origine ("Excel(*.xls)|*.xls") */
  openFile?: string
  /** SaveFileDialog : filtre d'origine ("PDF(*.pdf)|*.pdf|Excel(*.xls)|*.xls") ; le poste choisit le type */
  saveFile?: string
  /** Form.Close() d'une fenêtre non modale ouverte par le code */
  closeForm?: string
  /** Fenêtre enfant intégrée dans un conteneur (TopLevel = false) */
  embed?: string
  id?: string
  into?: string
}

interface FormState {
  id?: string
  controls: Record<string, Props>
  grids: Record<string, GridState>
  messages: Message[]
  timers?: Record<string, number>
  title?: string
  suspend?: Suspend
  /** Événements branchés dans le code d'origine (en plus de ceux du concepteur) */
  events?: Record<string, Record<string, string>>
  /** Fenêtre web (Formium) : page d'origine et fonctions de l'objet « my » */
  web?: string
  my?: Record<string, string>
  close?: string
  result?: Props
  dyn?: { name: string; type: string; parent: string; text: string; size: [number, number] }[]
  /** Modifications de la fenêtre propriétaire faites par cette fenêtre */
  owner?: FormState & { id: string }
  /** Fenêtres intégrées modifiées hors requête (tuiles des pistolets), par identifiant */
  children?: Record<string, FormState>
}

/** Fenêtres affichées, par identifiant serveur : saisie courante et application d une réponse (fenêtres propriétaires). */
const live = new Map<string, { values: () => Record<string, Props>; apply: (s: FormState) => void }>()

export interface RemoteFormProps {
  form: string
  args?: Props
  /** Fermeture : résultat (OK / Cancel…) et valeurs renvoyées à la fenêtre parente */
  onClose: (result: string, data: Props) => void
  /** Ouverture d'une autre fenêtre sans attendre (Form.Show()) ; parent = fenêtre propriétaire (Owner) */
  onOpen?: (form: string, args: Props, parent?: string, attachId?: string) => void
  /** Fenêtre propriétaire (Owner) côté serveur */
  parent?: string
  /** Fenêtre déjà créée sur le serveur (fenêtre intégrée) : rattachement sans ouverture */
  attachId?: string
  /** Affichage dans une fenêtre modale (par défaut) ou directement dans la page */
  framed?: boolean
  extra?: Record<string, ReactNode>
}

const TEXT_TYPES = /TextBox|NumericUpDown|Label|Button|GroupBox|CaptionPanel|TabPage|RadioButton|CheckBox/
const isCombo = (t: string) => t.endsWith('ComboBox') || t === 'ListBox'
const isDate = (t: string) => t.endsWith('DateTimePicker')
const isCheck = (t: string) => t.endsWith('CheckBox') || t.endsWith('RadioButton')

function download(m: Message) {
  const bin = atob(m.data ?? '')
  const bytes = new Uint8Array(bin.length)
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i)
  const url = URL.createObjectURL(new Blob([bytes], { type: m.contentType }))
  const a = document.createElement('a')
  a.href = url
  a.download = m.download ?? 'export'
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function printLines(lines: string[]) {
  const w = window.open('', '_blank', 'width=420,height=640')
  if (!w) return
  const esc = (s: string) => s.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[c]!)
  w.document.write(`<!doctype html><html><head><meta charset="utf-8"><style>body{font-family:monospace;font-size:12px;white-space:pre;margin:8px}</style></head>
<body>${lines.map(esc).join('\n')}<script>window.onload=()=>{window.print();setTimeout(()=>window.close(),300)}</script></body></html>`)
  w.document.close()
}

/** Reçu d'une opération sur carte, envoyé par SwForm.Receipt (Deposit). Montants déjà formatés par le serveur. */
interface Receipt {
  kind: string
  credit: boolean
  number: string
  date: string
  holder: string
  card: string
  station: string
  operator: string
  unit: string
  before: string
  amount: string
  after: string
}

/** « 2026-12-22 14:05:31 » → « 22 décembre 2026 » et « 14:05 » */
function receiptDate(dt: string): [string, string] {
  const m = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})/.exec(dt)
  if (!m) return [dt, '']
  const d = new Date(+m[1], +m[2] - 1, +m[3])
  return [d.toLocaleDateString('fr-FR', { day: 'numeric', month: 'long', year: 'numeric' }), `${m[4]}:${m[5]}`]
}

/** Reçu A4 : bandeau LCT à gauche (titulaire, carte, opérateur), détail de l'opération à droite, nouveau solde mis en avant. */
function printReceipt(r: Receipt) {
  const w = window.open('', '_blank', 'width=820,height=1000')
  if (!w) return
  const esc = (s: string) => String(s ?? '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!)
  const [day, hour] = receiptDate(r.date)
  const unit = esc(r.unit)
  const sign = r.credit ? '+' : '−'
  const what = r.credit ? 'Litres crédités sur la carte' : 'Litres retirés de la carte'
  const label = r.credit ? 'Recharge de la carte' : esc(r.kind)
  const logo = `${location.origin}/lct-blanc.png`
  w.document.write(`<!doctype html><html lang="fr"><head><meta charset="utf-8"><title>Reçu ${esc(r.number)}</title><style>
@page { size: A4; margin: 0 }
* { box-sizing: border-box; -webkit-print-color-adjust: exact; print-color-adjust: exact }
html, body { margin: 0; background: #e9eef4 }
body { font-family: "Segoe UI", Arial, sans-serif; color: #1b1f2a }
.page { width: 210mm; height: 297mm; margin: 0 auto; background: #fff; display: flex; overflow: hidden }
.side { width: 68mm; background: #1a5a96; color: #fff; padding: 18mm 9mm 14mm; display: flex; flex-direction: column }
.side img { width: 34mm }
.side .lbl { font-size: 8pt; letter-spacing: 1px; text-transform: uppercase; opacity: .75; margin: 0 0 1.5mm }
.side .who { margin-top: 32mm }
.side .name { font-size: 15pt; font-weight: 700; line-height: 1.2; margin: 0 0 3mm }
.side .line { font-size: 9.5pt; opacity: .92; margin: 0 0 1mm }
.side .grow { flex: 1 }
.side h4 { font-size: 10pt; margin: 0 0 1.5mm }
.side p.small { font-size: 8.5pt; line-height: 1.45; opacity: .88; margin: 0 0 7mm }
.main { flex: 1; padding: 30mm 15mm 14mm 14mm; display: flex; flex-direction: column }
.title { text-align: right; color: #1a5a96; font-size: 38pt; font-weight: 800; letter-spacing: 1px; line-height: 1 }
.subtitle { text-align: right; color: #5b6475; font-size: 11pt; margin-top: 2mm }
.meta { display: flex; justify-content: space-between; margin-top: 11mm; font-size: 10pt }
.meta b { display: block; font-size: 11pt }
.meta span { color: #5b6475; font-size: 8.5pt; text-transform: uppercase; letter-spacing: .8px }
table { width: 100%; border-collapse: collapse; margin-top: 14mm; font-size: 10pt }
th { text-align: left; font-size: 9pt; letter-spacing: .8px; padding: 3mm 0; border-top: 1.5px solid #1b1f2a; border-bottom: 1px solid #1b1f2a }
th.r, td.r { text-align: right }
td { padding: 5mm 0; vertical-align: top; border-bottom: 1px solid #dde3ec }
td b { display: block; font-size: 11pt; margin-bottom: 1mm }
td small { color: #5b6475; font-size: 8.5pt }
.sum { margin-top: 8mm; margin-left: auto; width: 82mm; font-size: 10pt }
.sum div { display: flex; justify-content: space-between; padding: 1.4mm 0 }
.total { margin-top: 5mm; margin-left: auto; width: 82mm; background: #1a5a96; color: #fff; display: flex; justify-content: space-between; align-items: center; padding: 4mm 5mm; font-weight: 700 }
.total span { font-size: 10pt; letter-spacing: .8px }
.total b { font-size: 16pt }
.grow { flex: 1 }
.sign { display: flex; gap: 10mm; font-size: 9pt; color: #5b6475 }
.sign div { flex: 1; border-top: 1px solid #1b1f2a; padding-top: 2mm }
.foot { margin-top: 9mm; font-size: 8pt; color: #8a93a3; text-align: right }
@media screen { .page { margin: 10px auto; box-shadow: 0 4px 24px rgba(27,42,74,.18) } }
</style></head><body><div class="page">
<aside class="side">
  <img src="${logo}" alt="LCT, Lomé Container Terminal">
  <div class="who">
    <p class="lbl">Titulaire de la carte</p>
    <p class="name">${esc(r.holder) || '—'}</p>
    <p class="line">Carte n° ${esc(r.card)}</p>
    <p class="line">${esc(r.station)}</p>
  </div>
  <div class="grow"></div>
  <h4>Opérateur</h4>
  <p class="small">${esc(r.operator)}</p>
  <h4>À savoir</h4>
  <p class="small">Les litres sont utilisables à la pompe de la station avec cette carte et son code. Carte perdue : la signaler tout de suite. Conserver ce reçu.</p>
</aside>
<main class="main">
  <div class="title">REÇU</div>
  <div class="subtitle">${label}</div>
  <div class="meta">
    <div><span>N° de reçu</span><b>${r.number ? esc(r.number.padStart(6, '0')) : '—'}</b></div>
    <div style="text-align:right"><span>Date</span><b>${esc(day)}${hour ? ' · ' + esc(hour) : ''}</b></div>
  </div>
  <table>
    <thead><tr><th>DÉSIGNATION</th><th class="r">QUANTITÉ</th></tr></thead>
    <tbody><tr><td><b>${label}</b><small>${what}</small></td><td class="r"><b>${sign} ${esc(r.amount)} ${unit}</b></td></tr></tbody>
  </table>
  <div class="sum">
    <div><span>Solde avant l'opération</span><span>${esc(r.before)} ${unit}</span></div>
    <div><span>${r.credit ? 'Litres ajoutés' : 'Litres retirés'}</span><span>${sign} ${esc(r.amount)} ${unit}</span></div>
  </div>
  <div class="total"><span>NOUVEAU SOLDE</span><b>${esc(r.after)} ${unit}</b></div>
  <div class="grow"></div>
  <div class="sign"><div>Signature de l'opérateur</div><div>Signature du titulaire</div></div>
  <div class="foot">Reçu édité par LCT · ${esc(r.station)}</div>
</main>
</div><script>window.onload=()=>{window.print();setTimeout(()=>window.close(),500)}</script></body></html>`)
  w.document.close()
}

const ask = (text: string) => new Promise<boolean>((resolve) => Modal.confirm({
  title: tr(text), okText: 'Oui', cancelText: 'Non', onOk: () => resolve(true), onCancel: () => resolve(false),
}))

/** SaveFileDialog : choix du type de fichier parmi le filtre (null = annulé) ; le fichier est ensuite téléchargé. */
const chooseSave = (filter: string) => new Promise<string | null>((resolve) => {
  const parts = filter.split('|')
  const types: { label: string; ext: string }[] = []
  for (let i = 0; i + 1 < parts.length; i += 2) types.push({ label: parts[i], ext: parts[i + 1].split(';')[0].replace(/^\*/, '') })
  if (types.length <= 1) {
    resolve(types[0]?.ext ?? '')
    return
  }
  const m = Modal.confirm({
    title: 'Enregistrer sous',
    content: (
      <Space wrap>
        {types.map((t) => <Button key={t.ext} onClick={() => { m.destroy(); resolve(t.ext) }}>{t.label}</Button>)}
      </Space>
    ),
    okButtonProps: { style: { display: 'none' } },
    cancelText: 'Annuler',
    onCancel: () => resolve(null),
  })
})

const show = (m: Message) => new Promise<void>((resolve) => (m.error ? Modal.error : Modal.info)({
  title: m.caption ? tr(m.caption) : undefined, content: tr(m.text ?? ''), okText: 'OK', onOk: () => resolve(), onCancel: () => resolve(),
}))

export default function RemoteForm({ form, args, onClose, onOpen, parent, attachId, framed = true, extra }: RemoteFormProps) {
  /** Contrôles créés par le code (Controls.Add), ajoutés à la mise en page d'origine */
  const [dyn, setDyn] = useState<Ctrl[]>([])
  const layout = useMemo(() => {
    const base = getLayout(form)
    return dyn.length ? { ...base, controls: [...base.controls, ...dyn] } : base
  }, [form, dyn])
  const types = useMemo(() => Object.fromEntries(layout.controls.map((c) => [c.name, c.type])), [layout])
  const [extraEvents, setExtraEvents] = useState<Record<string, Record<string, string>>>({})
  const events = useMemo(() => {
    const m: Record<string, Record<string, string>> = { ...(layout.events ?? {}) }
    for (const [k, v] of Object.entries(extraEvents)) m[k] = { ...m[k], ...v }
    return m
  }, [layout, extraEvents])
  const [id, setId] = useState<string>()
  const [ctl, setCtl] = useState<Record<string, Props>>({})
  const [grids, setGrids] = useState<Record<string, GridState>>({})
  const [title, setTitle] = useState<string>()
  const [busy, setBusy] = useState<string | null>(null)
  const [dialog, setDialog] = useState<{ form: string; args: Props; resolve: (r: { result: string; data: Props }) => void } | null>(null)
  const ctlRef = useRef(ctl)
  ctlRef.current = ctl
  const gridRef = useRef(grids)
  gridRef.current = grids
  const idRef = useRef<string>()
  const queue = useRef(Promise.resolve())
  const timers = useRef<Record<string, number>>({})
  const lastCol = useRef<Record<string, string>>({})
  const closed = useRef(false)
  const [web, setWeb] = useState<{ url: string; my: Record<string, string> } | null>(null)
  /** Fenêtres intégrées par conteneur (plusieurs possibles : Controls.Add de chaque fenêtre enfant) */
  const [embeds, setEmbeds] = useState<Record<string, { form: string; id: string }[]>>({})
  const frame = useRef<HTMLIFrameElement>(null)
  const frameLoaded = useRef(false)
  const jsQueue = useRef<string[]>([])

  /** ExecuteJavascript : exécuté dans la page d'origine (en attente tant qu'elle n'est pas chargée). */
  const runJs = (js: string) => {
    const w = frame.current?.contentWindow as (Window & { eval: (s: string) => unknown }) | null
    if (!frameLoaded.current || !w) {
      jsQueue.current.push(js)
      return
    }
    try {
      w.eval(js)
    } catch (err) {
      console.error('ExecuteJavascript', js, err)
    }
  }

  const merge = (patch: Record<string, Props>) => setCtl((c) => {
    const n = { ...c }
    for (const [k, v] of Object.entries(patch)) n[k] = { ...n[k], ...v }
    ctlRef.current = n
    return n
  })

  /** Saisie de l'opérateur envoyée avec chaque événement. */
  const clientValues = () => {
    const out: Record<string, Props> = {}
    for (const [k, p] of Object.entries(ctlRef.current)) {
      const t = types[k] ?? ''
      const v: Props = {}
      if ('Text' in p && !isCombo(t)) v.Text = p.Text
      if ('Checked' in p) v.Checked = p.Checked
      if ('SelectedIndex' in p) v.SelectedIndex = p.SelectedIndex
      if ('Value' in p) v.Value = p.Value
      if (Object.keys(v).length) out[k] = v
    }
    return out
  }

  const clientGrids = () => Object.fromEntries(Object.entries(gridRef.current).map(([k, g]) => [k, g.current]))

  const sub = (f: string, a: Props) => new Promise<{ result: string; data: Props }>((resolve) => setDialog({ form: f, args: a, resolve }))

  /** OpenFileDialog : sélection d'un fichier envoyé au serveur (contenu en base64). */
  const pickFile = (filter: string, key: string) => {
    const input = document.createElement('input')
    input.type = 'file'
    const patterns = (filter.split('|')[1] ?? '').split(';').map((x) => x.trim().replace(/^\*/, '')).filter((x) => x && x !== '.*')
    if (patterns.length) input.accept = patterns.join(',')
    input.onchange = () => {
      const file = input.files?.[0]
      if (!file) return
      const reader = new FileReader()
      reader.onload = () => {
        const content = String(reader.result).split(',')[1] ?? ''
        fire('$continue', '', { key, result: 'OK', data: { name: file.name, content } })
      }
      reader.readAsDataURL(file)
    }
    input.click()
  }

  /** Applique une réponse du serveur ; renvoie la question en attente éventuelle. */
  const apply = async (s: FormState) => {
    merge(s.controls ?? {})
    for (const [cid, cs] of Object.entries(s.children ?? {})) live.get(cid)?.apply(cs)
    if (s.grids && Object.keys(s.grids).length) {
      setGrids((g) => {
        const n = { ...g, ...s.grids }
        gridRef.current = n
        return n
      })
    }
    if (s.title) setTitle(s.title)
    if (s.events) setExtraEvents(s.events)
    if (s.dyn) setDyn(s.dyn.map((d, i) => ({ name: d.name, type: d.type, parent: d.parent, text: d.text, size: d.size, loc: [0, 0], dock: null, visible: true, order: 10000 + i })))
    if (s.web) setWeb({ url: s.web, my: s.my ?? {} })
    for (const [h, ms] of Object.entries(s.timers ?? {})) {
      window.clearInterval(timers.current[h])
      delete timers.current[h]
      if (ms > 0) timers.current[h] = window.setInterval(() => fire(h, '', {}, true), ms)
    }
    for (const m of s.messages ?? []) {
      if (m.dialog) {
        const r = await sub(m.dialog, m.args ?? {})
        fire('$continue', '', { key: m.key, result: r.result, data: r.data })
      } else if (m.confirm !== undefined) {
        const yes = await ask(m.confirm)
        fire('$continue', '', { key: m.key, result: yes ? 'OK' : 'Cancel', data: {} })
      } else if (m.open) onOpen?.(m.open, m.args ?? {}, idRef.current, m.id)
      else if (m.openFile !== undefined) pickFile(m.openFile, m.key!)
      else if (m.saveFile !== undefined) {
        const ext = await chooseSave(m.saveFile)
        fire('$continue', '', { key: m.key, result: ext === null ? 'Cancel' : 'OK', data: { ext: ext ?? '' } })
      }
      else if (m.js !== undefined) runJs(m.js)
      else if (m.closeForm) live.get(m.closeForm)?.apply({ controls: {}, grids: {}, messages: [], close: 'Cancel' })
      else if (m.embed && m.id && m.into) {
        const e = { form: m.embed, id: m.id }
        setEmbeds((x) => ({ ...x, [m.into!]: [...(x[m.into!] ?? []).filter((y) => y.id !== e.id), e] }))
      }
      else if (m.download) download(m)
      else if (m.print) printLines(m.print)
      else if (m.receipt) printReceipt(m.receipt)
      else await show(m)
    }
    if (s.close && !closed.current) {
      closed.current = true
      onClose(s.close, s.result ?? {})
    }
    return s.suspend
  }

  /** Envoie un événement ; les questions sont posées puis l'événement est rejoué avec les réponses. */
  const fire = (handler: string, sender: string, e: Props, quiet = false): Promise<void> => {
    const run = async () => {
      if (!idRef.current || closed.current) return
      const answers: Props = {}
      if (!quiet) setBusy(sender || handler)
      try {
        for (;;) {
          const { data } = await http.post<FormState>(`/sw/form/${idRef.current}/event`,
            { handler, sender, e, quiet, values: clientValues(), grids: clientGrids(), answers,
              ownerValues: parent ? live.get(parent)?.values() : undefined })
          if (data.owner) live.get(data.owner.id)?.apply(data.owner)
          const q = await apply(data)
          if (!q) break
          answers[q.key] = q.type === 'confirm' ? await ask(q.text ?? '') : await sub(q.form!, q.args ?? {})
        }
      } finally {
        if (!quiet) setBusy(null)
      }
    }
    queue.current = queue.current.then(run, run)
    return queue.current
  }

  const liveRef = useRef({ values: clientValues, apply: (st: FormState) => { void apply(st) } })
  liveRef.current = { values: clientValues, apply: (st: FormState) => { void apply(st) } }
  useEffect(() => {
    if (!id) return
    live.set(id, { values: () => liveRef.current.values(), apply: (st) => liveRef.current.apply(st) })
    return () => { live.delete(id) }
  }, [id])

  useEffect(() => {
    closed.current = false
    let alive = true
    ;(async () => {
      const answers: Props = {}
      if (attachId) {
        idRef.current = attachId
        setId(attachId)
        const { data } = await http.post<FormState>(`/sw/form/${attachId}/state`, {})
        if (alive) await apply(data)
        return
      }
      for (;;) {
        const { data } = await http.post<FormState>('/sw/form/open', { form, args: args ?? {}, answers, parent })
        if (!alive) {
          if (data.id) http.post(`/sw/form/${data.id}/close`, {}).catch(() => undefined)
          return
        }
        idRef.current = data.id
        setId(data.id)
        const q = await apply(data)
        if (!q) break
        answers[q.key] = q.type === 'confirm' ? await ask(q.text ?? '') : await sub(q.form!, q.args ?? {})
      }
    })().catch(() => { if (alive) onClose('Cancel', {}) })
    return () => {
      alive = false
      Object.values(timers.current).forEach((t) => window.clearInterval(t))
      timers.current = {}
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [form])

  /** Fermeture par la croix (FormClosing peut l'annuler). */
  const requestClose = () => {
    const run = async () => {
      if (!idRef.current) { onClose('Cancel', {}); return }
      const { data } = await http.post<FormState>(`/sw/form/${idRef.current}/close`, { values: clientValues(), grids: clientGrids() })
      await apply(data)
    }
    queue.current = queue.current.then(run, run)
  }

  const on = (name: string, ev: string) => events[name]?.[ev]

  // ------------------------------------------------------------ valeurs pour WinForm
  const values: Record<string, unknown> = {}
  const options: Record<string, Option[]> = {}
  const hidden: string[] = []
  // Visible = true envoyé par le serveur : affiche aussi un contrôle masqué dans le concepteur
  const forced: string[] = []
  const disabled: string[] = []
  const readOnly: string[] = []
  const texts: Record<string, string> = {}
  const styles: Record<string, CSSProperties> = {}
  const images: Record<string, string> = {}
  const backgrounds: Record<string, string> = {}
  for (const [n, pr] of Object.entries(ctl)) {
    const st: CSSProperties = {}
    if (pr.BackColor) st.backgroundColor = String(pr.BackColor).toLowerCase()
    if (pr.ForeColor) st.color = String(pr.ForeColor).toLowerCase()
    if (Object.keys(st).length) styles[n] = st
    if (pr.Image) images[n] = String(pr.Image)
    if (pr.BackgroundImage) backgrounds[n] = String(pr.BackgroundImage)
  }
  for (const c of layout.controls) {
    const p = ctl[c.name]
    if (!p) continue
    const t = c.type
    if (isCombo(t)) {
      options[c.name] = ((p.Items as unknown[]) ?? []).map((x, i) => ({ value: i, label: tr(String(x ?? '')) }))
      const i = Number(p.SelectedIndex ?? -1)
      // DropDown : texte libre (Text) quand aucun élément n'est choisi
      values[c.name] = i >= 0 ? i : (p.Text ? String(p.Text) : undefined)
    } else if (isDate(t)) values[c.name] = p.Value ? dayjs(String(p.Value)) : undefined
    else if (t.endsWith('ProgressBar')) {
      // ProgressBar : pourcentage de Value entre Minimum et Maximum (100 par défaut)
      const max = Number(p.Maximum ?? 100), min = Number(p.Minimum ?? 0)
      values[c.name] = max > min ? Math.round((100 * (Number(p.Value ?? 0) - min)) / (max - min)) : 0
    } else if (t === 'PreviewControl') values[c.name] = p.Pdf ?? ''
    else if (isCheck(t)) values[c.name] = !!p.Checked
    else values[c.name] = p.Text ?? ''
    if ('Text' in p && TEXT_TYPES.test(t) && !/TextBox|NumericUpDown/.test(t)) texts[c.name] = tr(String(p.Text ?? ''))
    if (p.Visible === false) hidden.push(c.name)
    if (p.Visible === true) forced.push(c.name)
    if (p.Enabled === false) disabled.push(c.name)
    if (p.ReadOnly === true) readOnly.push(c.name)
  }
  // Éléments de menu (hors liste des contrôles) : Visible / Enabled / Text
  for (const [n, p] of Object.entries(ctl)) {
    if (types[n]) continue
    if (p.Visible === false) hidden.push(n)
    if (p.Visible === true) forced.push(n)
    if (p.Enabled === false) disabled.push(n)
    if ('Text' in p) texts[n] = tr(String(p.Text ?? ''))
  }
  // Champs encore jamais envoyés par le serveur : texte d'origine
  for (const c of layout.controls) {
    if (ctl[c.name] || values[c.name] !== undefined) continue
    if (isCheck(c.type)) values[c.name] = false
    else if (/TextBox|NumericUpDown/.test(c.type)) values[c.name] = c.text ?? ''
  }

  // Onglets : SelectedIndex du TabControl (serveur) ↔ onglet affiché
  const pagesOf = (tabControl: string) => layout.controls.filter((x) => x.parent === tabControl && x.type.endsWith('TabPage'))
    .sort((a, b) => a.order - b.order).map((x) => x.name)
  const tabs: Record<string, string> = {}
  for (const c of layout.controls) {
    if (!/TabControl$/.test(c.type)) continue
    const i = Number(ctl[c.name]?.SelectedIndex ?? -1)
    const pages = pagesOf(c.name)
    if (i >= 0 && i < pages.length) tabs[c.name] = pages[i]
  }
  const onTab = (tabControl: string, page: string) => {
    const i = pagesOf(tabControl).indexOf(page)
    merge({ [tabControl]: { SelectedIndex: i } })
    const h = on(tabControl, 'SelectedIndexChanged')
    if (h) fire(h, tabControl, {}, true)
  }

  const onChange = (name: string, v: unknown) => {
    const t = types[name] ?? ''
    let patch: Props
    let ev: string | undefined
    if (isCombo(t)) { patch = { SelectedIndex: v as number, Text: undefined }; ev = on(name, 'SelectedIndexChanged') ?? on(name, 'SelectedValueChanged') }
    else if (isDate(t)) { patch = { Value: dayjs(v as dayjs.Dayjs).format('YYYY-MM-DD HH:mm:ss') }; ev = on(name, 'ValueChanged') }
    else if (isCheck(t)) { patch = { Checked: !!v }; ev = on(name, 'CheckedChanged') ?? on(name, 'CheckStateChanged') }
    else { patch = { Text: String(v ?? '') }; ev = on(name, 'TextChanged') }
    if (isCombo(t)) {
      setCtl((c) => {
        const n = { ...c, [name]: { ...c[name], SelectedIndex: v as number } }
        delete (n[name] as Props).Text
        ctlRef.current = n
        return n
      })
    } else merge({ [name]: patch })
    // Bouton radio : les autres boutons du même conteneur sont décochés, leurs événements partent d'abord
    if (t.endsWith('RadioButton') && v) {
      const me = layout.controls.find((c) => c.name === name)
      for (const o of layout.controls) {
        if (o.name === name || !o.type.endsWith('RadioButton') || o.parent !== me?.parent || !ctlRef.current[o.name]?.Checked) continue
        merge({ [o.name]: { Checked: false } })
        const h = on(o.name, 'CheckedChanged')
        if (h) fire(h, o.name, {}, true)
      }
    }
    if (ev) fire(ev, name, {}, true)
    // ComboBox : choix de l'utilisateur (après SelectedIndexChanged)
    if (isCombo(t)) {
      const sc = on(name, 'SelectionChangeCommitted')
      if (sc) fire(sc, name, {}, true)
    }
  }

  const buttons: Record<string, () => unknown> = {}
  for (const c of layout.controls) {
    const h = on(c.name, 'Click')
    if (h && (c.type.includes('Button') || c.type.endsWith('Label') || c.type === 'PictureBox')) buttons[c.name] = () => fire(h, c.name, {})
  }

  const gridProps: Record<string, GridProps> = {}
  for (const [name, layoutCols] of Object.entries(layout.columns)) {
    const g = grids[name]
    const extra = (g?.added ?? []).map((a) => ({ name: a.name, header: a.header, visible: true, width: a.width, readOnly: true, check: a.check }))
    const cols = [...layoutCols, ...extra]
    const colIndex = (col?: string) => (col ? cols.findIndex((x) => x.name === col) : -1)
    const select = (r: Row) => {
      const i = Number(r.__i)
      setGrids((gs) => {
        const n = { ...gs, [name]: { ...(gs[name] ?? { rows: [] }), current: i } }
        gridRef.current = n
        return n
      })
      return i
    }
    const cellArgs = (r: Row) => {
      const col = lastCol.current[name]
      return { RowIndex: Number(r.__i), ColumnIndex: colIndex(col), ColumnName: col ?? '' }
    }
    gridProps[name] = {
      rows: g?.rows ?? [],
      rowKey: '__i',
      selectedKey: g && g.current >= 0 ? g.current : undefined,
      hideColumns: Object.entries(g?.visible ?? {}).filter(([, v]) => !v).map(([k]) => k),
      headers: g?.headers,
      options: g?.options,
      pagination: (g?.rows.length ?? 0) > 200 ? { pageSize: 100, showSizeChanger: false } : false,
      render: Object.fromEntries(cols.map((x) => [x.name, (v: unknown) => (
        <span onClick={() => { lastCol.current[name] = x.name }}>
          {typeof v === 'boolean' || ('check' in x && x.check) ? <Checkbox checked={!!v} /> : v === null || v === undefined ? '' : String(v)}
        </span>
      )])),
      extraColumns: extra,
      // En-tête d une colonne à cocher (CellPainting + CellMouseUp sur la ligne -1 dans l original)
      headerNodes: Object.fromEntries(extra.filter((x) => x.check).map((x) => [x.name, (
        <Checkbox checked={(g?.rows.length ?? 0) > 0 && (g?.rows ?? []).every((r) => r[x.name] === true)}
          onChange={() => { const h = on(name, 'CellMouseUp'); if (h) fire(h, name, { RowIndex: -1, ColumnIndex: colIndex(x.name) }) }} />
      )])),
      onClick: (r) => {
        const prev = gridRef.current[name]?.current
        select(r)
        const e = cellArgs(r)
        if (prev !== Number(r.__i)) {
          const sc = on(name, 'SelectionChanged') ?? on(name, 'CurrentCellChanged')
          if (sc) fire(sc, name, e, true)
        }
        for (const ev of ['CellClick', 'CellContentClick', 'Click']) {
          const h = on(name, ev)
          if (h) fire(h, name, e)
        }
      },
      editable: !!on(name, 'CellEndEdit') && ctl[name]?.ReadOnly !== true,
      onCellEdit: (r, col, value) => {
        const i = Number(r.__i)
        setGrids((gs) => {
          const cur = gs[name] ?? { rows: [], current: -1 }
          const rows = cur.rows.map((x) => (Number(x.__i) === i ? { ...x, [col]: value } : x))
          const n = { ...gs, [name]: { ...cur, rows, current: i } }
          gridRef.current = n
          return n
        })
        const h = on(name, 'CellEndEdit')
        if (h) fire(h, name, { RowIndex: i, ColumnIndex: colIndex(col), ColumnName: col, EditValue: value })
      },
      onDoubleClick: (r) => {
        select(r)
        for (const ev of ['CellDoubleClick', 'CellContentDoubleClick', 'DoubleClick']) {
          const h = on(name, ev)
          if (h) fire(h, name, cellArgs(r))
        }
      },
    }
  }

  const body = (
    <>
      <WinForm layout={layout} values={values} onChange={onChange} buttons={buttons} options={options} grids={gridProps}
        hidden={hidden} forced={forced} disabled={disabled} readOnly={readOnly} texts={texts} busy={busy}
        passwords={layout.controls.filter((c) => ctl[c.name]?.PasswordChar).map((c) => c.name)}
        autoComplete={Object.fromEntries(Object.entries(ctl).filter(([, pr]) => Array.isArray(pr.AutoCompleteCustomSource))
          .map(([n, pr]) => [n, (pr.AutoCompleteCustomSource as unknown[]).map(String)]))}
        timeOnly={layout.controls.filter((c) => ctl[c.name]?.Format === 'Time').map((c) => c.name)}
        extra={{ ...extra, ...Object.fromEntries(Object.entries(embeds).map(([into, list]) => {
          const tiles = list.map((e) => <RemoteForm key={e.id} form={e.form} attachId={e.id} parent={idRef.current} framed={false} onOpen={onOpen}
            onClose={() => setEmbeds((x) => ({ ...x, [into]: (x[into] ?? []).filter((y) => y.id !== e.id) }))} />)
          // Tuiles des pistolets : trois par ligne, centrées et agrandies à la taille de l'onglet
          const grid = GRIDS[into]
          return [into, grid && list.every((e) => e.form === grid.form)
            ? <ScaledGrid key={into} cols={grid.cols} itemW={grid.w} itemH={grid.h}>{tiles}</ScaledGrid>
            : <div key={into} className="wf-embeds">{tiles}</div>]
        })) }} onMenu={(item) => { const h = on(item, 'Click'); if (h) fire(h, item, {}) }}
        styles={styles} images={images} backgrounds={backgrounds} keepPager
        onCtlEvent={(name, ev) => { const h = on(name, ev); if (h) fire(h, name, {}) }}
        tab={tabs} onTab={onTab}
        onDropDown={(name, open) => { const h = on(name, open ? 'DropDown' : 'DropDownClosed'); if (h) fire(h, name, {}) }}
        classic={framed ? undefined : attachId ? 'fixed' : 'fill'} />
      {dialog && (
        <RemoteForm form={dialog.form} args={dialog.args} onOpen={onOpen} parent={idRef.current}
          onClose={(result, data) => { const d = dialog; setDialog(null); d.resolve({ result, data }) }} />
      )}
    </>
  )
  /** Page chargée : objet « my » injecté, scripts en attente exécutés, puis LoadHandler.OnLoadEnd. */
  const onFrameLoad = () => {
    const w = frame.current?.contentWindow as (Window & { my?: Record<string, (...a: unknown[]) => void> }) | null
    if (!w || !web) return
    // Formulaires des pages d'origine (<form> sans action, bouton de type submit) : dans NanUI la fenêtre se fermait
    // avant le rechargement ; ici, l'envoi rechargerait la page (identifiants dans l'adresse) et couperait le lien « my ».
    w.document.addEventListener('submit', (e) => e.preventDefault(), true)
    w.my = {}
    for (const [name, handler] of Object.entries(web.my)) {
      w.my[name] = (...a: unknown[]) => {
        const arg = a.find((x) => typeof x === 'string') ?? (a[0] === undefined ? '' : String(a[0]))
        fire(handler, '', { arg })
      }
    }
    frameLoaded.current = true
    const q = jsQueue.current.splice(0)
    q.forEach(runJs)
    fire('LoadHandler_OnLoadEnd', '', {}, true)
  }

  const webBody = web && (
    <>
      <iframe ref={frame} title={layout.title} src={`/station-web/${web.url}`} onLoad={onFrameLoad}
        style={{ width: '100%', height: framed ? Math.max(layout.size[1], 320) : '100%', minHeight: framed ? undefined : 200, border: 0, display: 'block' }} />
      {dialog && (
        <RemoteForm form={dialog.form} args={dialog.args} onOpen={onOpen} parent={idRef.current}
          onClose={(result, data) => { const d = dialog; setDialog(null); d.resolve({ result, data }) }} />
      )}
    </>
  )
  if (webBody) {
    if (!framed) return webBody
    return <Win layout={layout} title={title ? tr(title) : undefined} width={layout.size[0] + 48} onClose={requestClose}>{webBody}</Win>
  }
  if (!framed) return id ? body : null
  return (
    <Win layout={layout} title={title ? tr(title) : undefined} onClose={requestClose}>
      {body}
    </Win>
  )
}
