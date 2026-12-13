import { CraneLoader } from './CraneLoader'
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
    <div className={`w-full max-w-[420px] px-8 py-10 text-center ${error ? 'rounded-xl border border-dashed border-border bg-surface' : ''}`}>
      {!error && <div role="status" className="flex flex-col items-center">
        <CraneLoader />
        <h1 id="api-page-title" className="mt-5 text-[15px] font-medium tracking-tight">{props.loadingLabel}</h1>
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
