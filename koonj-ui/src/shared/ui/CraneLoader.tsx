import type { CSSProperties } from 'react'

const wing = 'M600 455C545 440 505 305 430 282C330 258 232 200 180 125C164 215 188 300 234 352C268 392 300 426 336 438C346 496 384 530 430 545'

/** Hexagon and square graph nodes from the Koonj mark, in the order the loader lights them up. */
const nodes = [
  { x: 429, y: 612 }, { x: 522, y: 600, hex: true }, { x: 520, y: 528 }, { x: 590, y: 500, hex: true }, { x: 622, y: 566 }, { x: 664, y: 478, hex: true },
]

/** One leader and four smaller followers in a V that points up and to the right. `beat` offsets each bird's wingbeat. */
const followers = [
  { x: 112, y: 52, size: 76, beat: -0.35 }, { x: 30, y: 84, size: 58, beat: -0.9 },
  { x: 196, y: 176, size: 76, beat: -0.6 }, { x: 112, y: 208, size: 58, beat: -1.2 },
]
const leader = { x: 186, y: 22, size: 164, beat: 0 }
const clouds = [{ x: 40, y: 30, scale: 1 }, { x: 318, y: 206, scale: 1.25 }, { x: 22, y: 196, scale: .8 }, { x: 330, y: 34, scale: .7 }]

function nodePath({ x, y, hex }: { x: number; y: number; hex?: boolean }) {
  return hex ? `M${x} ${y - 19}l17 9.5v19l-17 9.5l-17-9.5v-19z` : `M${x - 15} ${y - 15}h30v30h-30z`
}

/** The crane from the Koonj mark, drawn in the mark's own 1024-unit space. */
function Crane({ x, y, size, beat, lead }: { x: number; y: number; size: number; beat: number; lead?: boolean }) {
  return <g className={lead ? 'crane crane-lead' : 'crane'} transform={`translate(${x} ${y}) scale(${size / 1024})`}
    style={{ '--beat': `${beat}s` } as CSSProperties}>
    <g className="crane-bird">
      <g transform="translate(58 -6)"><path className="crane-wing crane-wing-far" d={wing} /></g>
      <g className="crane-legs">
        <path className="crane-line" d="M405 684C335 736 262 834 160 884" />
        <path className="crane-line" d="M478 668C400 722 336 852 234 896" />
      </g>
      <path className="crane-shape" d="M250 722C316 612 360 580 430 545C490 508 545 462 600 455C686 440 676 336 708 286C726 246 776 232 806 264C742 306 734 366 718 460C700 574 590 648 470 660C390 668 320 690 250 722Z" />
      <path className="crane-solid" d="M786 240L897 254L802 288ZM742 250Q692 274 645 253Q668 292 716 290Z" />
      <path className="crane-edge" d="M429 612L522 600L520 528L590 500L622 566L522 600M520 528L622 566M590 500L664 478" />
      {lead && <path className="crane-pulse" pathLength="1" d="M429 612L522 600L520 528L590 500L664 478" />}
      {nodes.map((node, index) => <path key={index} className="crane-node" d={nodePath(node)}
        style={{ animationDelay: `${index * 0.16}s` }} />)}
      <g className="crane-wing">
        <path className="crane-shape" d={wing} />
        <path className="crane-feather" d="M206 232C252 296 312 322 384 338M244 336C300 376 360 384 424 396M342 440C384 458 424 462 466 462" />
        <path className="crane-edge" d="M452 372L516 486" />
        <path className="crane-node" d={nodePath({ x: 446, y: 360 })} style={{ animationDelay: '.96s' }} />
      </g>
    </g>
  </g>
}

/**
 * A flock of Koonj cranes climbing into the sky: wings beat out of step while clouds slip down and behind them.
 * Decorative, so the caller supplies the status text. With reduced motion the flock rests in formation.
 */
export function CraneLoader() {
  return <svg className="crane-loader" viewBox="0 0 380 280" aria-hidden="true" focusable="false">
    {clouds.map(({ x, y, scale }, index) => <g key={index} transform={`translate(${x} ${y}) scale(${scale})`}>
      <path className="crane-cloud" style={{ animationDelay: `${index * -1.75}s` }}
        d="M-24 10a8 8 0 0 1 2-15.7a12 12 0 0 1 22-4.3a10 10 0 0 1 17 5.5a7.5 7.5 0 0 1 5 14.5z" />
    </g>)}
    <g className="crane-flock">
      {followers.map(bird => <Crane key={bird.beat} {...bird} />)}
      <Crane {...leader} lead />
    </g>
  </svg>
}
