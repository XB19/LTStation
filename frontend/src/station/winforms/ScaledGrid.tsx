import { Children, useLayoutEffect, useRef, useState, type ReactNode } from 'react'

/**
 * Grille de tuiles de taille fixe (fenêtres intégrées, ex. pistolets 238 × 251) : `cols` par ligne, centrée,
 * agrandie (zoom CSS, qui agrandit aussi le texte et les positions) pour occuper l'espace disponible.
 * Le zoom suit la taille du conteneur ; il ne descend pas sous `minZoom` (barre de défilement au-delà).
 */
export default function ScaledGrid({ cols, itemW, itemH, gap = 18, minZoom = 0.6, maxZoom = 2.2, children }: {
  cols: number
  itemW: number
  itemH: number
  gap?: number
  minZoom?: number
  maxZoom?: number
  children: ReactNode
}) {
  const box = useRef<HTMLDivElement>(null)
  const [zoom, setZoom] = useState(1)
  const n = Children.count(children)
  const c = Math.max(1, Math.min(cols, n))
  const rows = Math.max(1, Math.ceil(n / cols))

  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const fit = () => {
      const w = el.clientWidth - gap * (cols + 1)
      const h = el.clientHeight - gap * (rows + 1)
      if (w <= 0 || h <= 0) return
      const z = Math.min(w / (cols * itemW), h / (rows * itemH))
      setZoom(Math.max(minZoom, Math.min(maxZoom, Math.floor(z * 100) / 100)))
    }
    fit()
    const ro = new ResizeObserver(fit)
    ro.observe(el)
    return () => ro.disconnect()
  }, [cols, rows, itemW, itemH, gap, minZoom, maxZoom])

  return (
    <div ref={box} className="wf-scaled-grid" style={{ padding: gap }}>
      <div style={{ display: 'grid', gap, justifyContent: 'center', alignContent: 'center', minHeight: '100%',
        gridTemplateColumns: `repeat(${c}, ${Math.round(itemW * zoom)}px)`, gridAutoRows: `${Math.round(itemH * zoom)}px` }}>
        {Children.map(children, (ch) => <div className="wf-scaled-cell" style={{ zoom }}>{ch}</div>)}
      </div>
    </div>
  )
}
