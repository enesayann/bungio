"use client";

import * as React from "react";
import { Drawer as BaseDrawer } from "@base-ui/react/drawer";
import { X } from "lucide-react";
import { cn } from "@/lib/utils";

interface AppDrawerProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  subtitle?: string;
  footer?: React.ReactNode;
  children: React.ReactNode;
  className?: string;
}

/**
 * Mobile bottom drawer + Desktop right-side drawer powered by @base-ui/react Drawer.
 * Zero vaul dependency; strictly Light Mode.
 */
export function AppDrawer({
  open,
  onOpenChange,
  title,
  subtitle,
  footer,
  children,
  className,
}: AppDrawerProps) {
  return (
    <BaseDrawer.Root open={open} onOpenChange={onOpenChange} swipeDirection="down">
      <BaseDrawer.Portal>
        <BaseDrawer.Backdrop
          className={cn(
            "fixed inset-0 z-50 bg-black/40 transition-opacity duration-200",
            "data-[starting-style]:opacity-0 data-[ending-style]:opacity-0"
          )}
        />
        <BaseDrawer.Viewport className="fixed inset-0 z-50 flex items-end lg:items-stretch lg:justify-end pointer-events-none">
          <BaseDrawer.Popup
            className={cn(
              "pointer-events-auto flex flex-col bg-white w-full max-h-[92dvh] rounded-t-2xl border-t border-[#E7E5E4] outline-none",
              "lg:max-h-dvh lg:h-dvh lg:w-[440px] lg:rounded-none lg:border-t-0 lg:border-l lg:border-[#D6D3D1]",
              "transition-transform duration-200 ease-out",
              "data-[starting-style]:translate-y-full lg:data-[starting-style]:translate-y-0 lg:data-[starting-style]:translate-x-full",
              "data-[ending-style]:translate-y-full lg:data-[ending-style]:translate-y-0 lg:data-[ending-style]:translate-x-full",
              className
            )}
          >
            {/* Mobile grab handle */}
            <div className="flex justify-center pt-2 pb-1 lg:hidden shrink-0" aria-hidden="true">
              <div className="w-10 h-1 rounded-full bg-[#D6D3D1]" />
            </div>

            <div className="flex items-start justify-between gap-3 px-4 py-3 border-b border-[#E7E5E4] shrink-0">
              <div className="min-w-0">
                <BaseDrawer.Title className="text-base font-bold text-[#1C1917] leading-snug">
                  {title}
                </BaseDrawer.Title>
                {subtitle && (
                  <BaseDrawer.Description className="text-xs text-[#57534E] mt-0.5 leading-snug">
                    {subtitle}
                  </BaseDrawer.Description>
                )}
              </div>
              <BaseDrawer.Close
                aria-label="Kapat"
                className="min-w-[40px] min-h-[40px] -mr-1.5 -my-1 flex items-center justify-center rounded-lg text-[#57534E] hover:bg-[#F5F5F4] cursor-pointer shrink-0"
              >
                <X size={20} />
              </BaseDrawer.Close>
            </div>

            <BaseDrawer.Content className="flex-1 overflow-y-auto px-4 py-4">
              {children}
            </BaseDrawer.Content>

            {footer && (
              <div className="shrink-0 border-t border-[#E7E5E4] bg-white px-4 py-3 pb-[max(0.75rem,env(safe-area-inset-bottom))]">
                {footer}
              </div>
            )}
          </BaseDrawer.Popup>
        </BaseDrawer.Viewport>
      </BaseDrawer.Portal>
    </BaseDrawer.Root>
  );
}
