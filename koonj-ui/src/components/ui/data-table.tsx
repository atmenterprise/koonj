import { flexRender, type CellData, type Header, type Row, type RowData, type Table, type TableFeatures } from '@tanstack/react-table'
import type { CSSProperties, ReactNode, TableHTMLAttributes } from 'react'
import { cn } from '../../lib/utils'

declare module '@tanstack/table-core' {
  // eslint-disable-next-line @typescript-eslint/no-unused-vars
  interface ColumnMeta<in out TFeatures extends TableFeatures, in out TData extends RowData, TValue extends CellData = CellData> {
    /** Classes for the body cell. */
    className?: string
    /** Classes for the header cell. */
    headerClassName?: string
    /** Render the body cell as a row header (`<th scope="row">`). */
    rowHeader?: boolean
    /** Keep the header text for assistive technology only. */
    srOnlyHeader?: boolean
    /** CSS grid track for div-based (virtualised) tables. */
    width?: string
    /** Label shown in column pickers. */
    label?: string
  }
}

type CellMeta = { className?: string; headerClassName?: string; rowHeader?: boolean; srOnlyHeader?: boolean }
const metaOf = (meta: unknown) => meta as CellMeta | undefined

type RowProps = { className?: string; style?: CSSProperties } & Record<`data-${string}`, string | boolean | undefined>

function HeaderContent<TFeatures extends TableFeatures, TData extends RowData>({ header }: { header: Header<TFeatures, TData, unknown> }) {
  if (header.isPlaceholder) return null
  const content = flexRender(header.column.columnDef.header, header.getContext())
  return metaOf(header.column.columnDef.meta)?.srOnlyHeader ? <span className="sr-only">{content}</span> : <>{content}</>
}

function BodyRow<TFeatures extends TableFeatures, TData extends RowData>({ row, props, after }: {
  row: Row<TFeatures, TData>; props?: RowProps; after?: ReactNode
}) {
  return <>
    <tr {...props}>{row.getAllCells().map(cell => {
      const meta = metaOf(cell.column.columnDef.meta)
      const content = flexRender(cell.column.columnDef.cell, cell.getContext())
      return meta?.rowHeader ? <th key={cell.id} scope="row" className={meta.className}>{content}</th>
        : <td key={cell.id} className={meta?.className}>{content}</td>
    })}</tr>
    {after}
  </>
}

/**
 * Renders a TanStack table as a semantic `<table>` styled with the shared `data-table` look.
 * Callers keep ownership of filtering, sorting and paging; `renderAfterRow` adds detail rows.
 */
export function DataTable<TFeatures extends TableFeatures, TData extends RowData>({ table, className, colgroup, rowProps, renderAfterRow, ...props }: {
  table: Table<TFeatures, TData>
  colgroup?: ReactNode
  rowProps?: (row: Row<TFeatures, TData>) => RowProps
  renderAfterRow?: (row: Row<TFeatures, TData>) => ReactNode
} & TableHTMLAttributes<HTMLTableElement>) {
  return <table className={cn('data-table', className)} {...props}>
    {colgroup}
    <thead>{table.getHeaderGroups().map(group => <tr key={group.id}>
      {group.headers.map(header => <th key={header.id} scope="col" colSpan={header.colSpan > 1 ? header.colSpan : undefined}
        className={metaOf(header.column.columnDef.meta)?.headerClassName}><HeaderContent header={header} /></th>)}
    </tr>)}</thead>
    <tbody>{table.getRowModel().rows.map(row =>
      <BodyRow key={row.id} row={row} props={rowProps?.(row)} after={renderAfterRow?.(row)} />)}</tbody>
  </table>
}
