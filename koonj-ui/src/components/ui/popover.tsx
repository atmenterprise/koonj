import * as PopoverPrimitive from '@radix-ui/react-popover'
import type { ComponentProps } from 'react'
import { cn } from '../../lib/utils'

export const Popover = PopoverPrimitive.Root
export const PopoverTrigger = PopoverPrimitive.Trigger
export const PopoverClose = PopoverPrimitive.Close

export function PopoverContent({ className, align = 'end', sideOffset = 6, ...props }: ComponentProps<typeof PopoverPrimitive.Content>) {
  return <PopoverPrimitive.Portal>
    <PopoverPrimitive.Content align={align} sideOffset={sideOffset}
      className={cn('z-50 rounded-[10px] border border-border bg-surface text-foreground shadow-pop outline-none data-[state=open]:animate-in data-[state=closed]:animate-out', className)}
      {...props} />
  </PopoverPrimitive.Portal>
}
