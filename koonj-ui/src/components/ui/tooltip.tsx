import * as TooltipPrimitive from '@radix-ui/react-tooltip'
import type { ComponentProps, ReactNode } from 'react'
import { cn } from '../../lib/utils'

export const TooltipProvider = TooltipPrimitive.Provider

export function Tooltip({ content, side = 'right', disabled, children, className }: {
  content: ReactNode; side?: ComponentProps<typeof TooltipPrimitive.Content>['side']; disabled?: boolean; children: ReactNode; className?: string
}) {
  if (disabled) return children
  return <TooltipPrimitive.Root>
    <TooltipPrimitive.Trigger asChild>{children}</TooltipPrimitive.Trigger>
    <TooltipPrimitive.Portal>
      <TooltipPrimitive.Content side={side} sideOffset={8}
        className={cn('z-50 rounded-md bg-primary px-2 py-1 text-xs font-medium text-primary-foreground shadow-pop data-[state=delayed-open]:animate-in', className)}>
        {content}
      </TooltipPrimitive.Content>
    </TooltipPrimitive.Portal>
  </TooltipPrimitive.Root>
}
