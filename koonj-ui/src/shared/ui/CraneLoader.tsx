const wing = 'M600 455C545 440 505 305 430 282C330 258 232 200 180 125C164 215 188 300 234 352C268 392 300 426 336 438C346 496 384 530 430 545'

/** Hexagon and square graph nodes from the Koonj mark, in the order the loader lights them up. */
const nodes = [
  { x: 429, y: 612 }, { x: 522, y: 600, hex: true }, { x: 520, y: 528 }, { x: 590, y: 500, hex: true }, { x: 622, y: 566 }, { x: 664, y: 478, hex: true },
]
const packets = [{ y: 250, size: 26 }, { y: 470, size: 20 }, { y: 700, size: 30 }, { y: 835, size: 20 }]

function nodePath({ x, y, hex }: { x: number; y: number; hex?: boolean }) {
  return hex ? `M${x} ${y - 19}l17 9.5v19l-17 9.5l-17-9.5v-19z` : `M${x - 15} ${y - 15}h30v30h-30z`
}

/**
 * The Koonj crane in flight: the wings beat, the data graph lights up node by node and packets stream past.
 * Decorative, so the caller supplies the status text. With reduced motion it rests as the static mark.
 */
export function CraneLoader({ size = 96 }: { size?: number }) {
  return <svg className="crane-loader" viewBox="0 0 1024 1024" width={size} height={size} aria-hidden="true" focusable="false">
    <rect className="crane-tile" width="1024" height="1024" rx="224" />
    {packets.map(({ y, size: side }, index) => <g key={y} className="crane-packet" style={{ animationDelay: `${index * -0.67}s` }}>
      <path className="crane-trail" d={`M${side + 24} ${y}h${side * 4}`} />
      <rect className="crane-solid" y={y - side / 2} width={side} height={side} rx="4" />
    </g>)}
    <g className="crane-bird">
      <g transform="translate(58 -6)"><path className="crane-wing crane-wing-far" d={wing} /></g>
      <g className="crane-legs">
        <path className="crane-line" d="M405 684C335 736 262 834 160 884" />
        <path className="crane-line" d="M478 668C400 722 336 852 234 896" />
      </g>
      <path className="crane-shape" d="M250 722C316 612 360 580 430 545C490 508 545 462 600 455C686 440 676 336 708 286C726 246 776 232 806 264C742 306 734 366 718 460C700 574 590 648 470 660C390 668 320 690 250 722Z" />
      <path className="crane-solid" d="M786 240L897 254L802 288ZM742 250Q692 274 645 253Q668 292 716 290Z" />
      <path className="crane-edge" d="M429 612L522 600L520 528L590 500L622 566L522 600M520 528L622 566M590 500L664 478" />
      <path className="crane-pulse" pathLength="1" d="M429 612L522 600L520 528L590 500L664 478" />
      {nodes.map((node, index) => <path key={index} className="crane-node" d={nodePath(node)}
        style={{ animationDelay: `${index * 0.16}s` }} />)}
      <g className="crane-wing">
        <path className="crane-shape" d={wing} />
        <path className="crane-feather" d="M206 232C252 296 312 322 384 338M244 336C300 376 360 384 424 396M342 440C384 458 424 462 466 462" />
        <path className="crane-edge" d="M452 372L516 486" />
        <path className="crane-node" d={nodePath({ x: 446, y: 360 })} style={{ animationDelay: '.96s' }} />
      </g>
    </g>
  </svg>
}
