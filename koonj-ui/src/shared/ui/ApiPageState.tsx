import { Button, Icon } from './primitives'

type ApiPageStateProps = {
  loadingLabel: string
} & ({
  error: Error
  retry: () => void
  retrying: boolean
  reset?: () => void
} | {
  error?: undefined
})

export function ApiPageState(props: ApiPageStateProps) {
  const error = props.error
  return <section className="grid min-h-[min(420px,60vh)] w-full place-items-center px-0 py-5"
    aria-labelledby={error ? undefined : 'api-page-title'} aria-label={error ? 'Page recovery' : undefined}>
    <div className="w-full max-w-[420px] rounded-xl border border-dashed border-border bg-surface px-8 py-10 text-center">
      {!error && <div role="status" className="flex flex-col items-center">
        <span className="mb-4 grid size-10 place-items-center rounded-full border border-border bg-surface-muted text-muted-foreground">
          <Icon name="server" size={18} />
        </span>
        <h1 id="api-page-title" className="text-[15px] font-medium tracking-tight">{props.loadingLabel}</h1>
        <div className="mt-5 h-1 w-32 overflow-hidden rounded-full bg-subtle" aria-hidden="true">
          <div className="h-full w-2/5 animate-[koonj-sweep_1.2s_ease-in-out_infinite_alternate] rounded-full bg-track" />
        </div>
      </div>}
      {props.error && <div className="flex flex-col items-center gap-5">
        <span className="grid size-10 place-items-center rounded-full border border-tone-red-border bg-tone-red-bg text-tone-red-fg">
          <Icon name="warning" size={18} />
        </span>
        <div className="row-actions flex-wrap justify-center">
          <Button variant="primary" icon="retry" disabled={props.retrying} onClick={props.retry}>
            {props.retrying ? 'Retrying…' : 'Try again'}
          </Button>
          {props.reset && <Button onClick={props.reset}>Reset filters</Button>}
        </div>
      </div>}
    </div>
  </section>
}
