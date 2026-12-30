import * as React from "react";
import { cn } from "@/lib/utils";

export interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: "primary" | "outline" | "secondary" | "ghost" | "danger";
  size?: "sm" | "md" | "lg" | "icon";
}

const variantClasses: Record<NonNullable<ButtonProps["variant"]>, string> = {
  primary: "bg-[#14532D] text-white hover:bg-[#166534] border border-transparent",
  outline: "bg-white text-[#1C1917] border border-[#D6D3D1] hover:bg-[#F5F5F4]",
  secondary: "bg-[#F5F5F4] text-[#1C1917] border border-[#E7E5E4] hover:bg-[#E7E5E4]",
  ghost: "bg-transparent text-[#57534E] hover:bg-[#F5F5F4] hover:text-[#1C1917] border border-transparent",
  danger: "bg-[#DC2626] text-white hover:bg-[#B91C1C] border border-transparent",
};

const sizeClasses: Record<NonNullable<ButtonProps["size"]>, string> = {
  sm: "min-h-[38px] px-3 text-xs rounded-md",
  md: "min-h-[44px] px-4 text-sm rounded-lg",
  lg: "min-h-[48px] px-5 text-sm font-semibold rounded-lg",
  icon: "h-10 w-10 rounded-lg",
};

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant = "primary", size = "md", type = "button", ...props }, ref) => (
    <button
      ref={ref}
      type={type}
      className={cn(
        "inline-flex items-center justify-center gap-2 font-semibold transition-colors disabled:opacity-50 disabled:pointer-events-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#14532D] focus-visible:ring-offset-1 cursor-pointer",
        variantClasses[variant],
        sizeClasses[size],
        className
      )}
      {...props}
    />
  )
);
Button.displayName = "Button";
