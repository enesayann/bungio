import { cn } from "@/lib/utils";

interface BrandLogoProps {
  variant?: "light" | "dark";
  size?: "sm" | "md" | "lg";
  className?: string;
}

const SIZE_MAP = {
  sm: {
    gap: "gap-2",
    icon: "w-8 h-8 rounded-[8px]",
    text: "text-[22px]",
  },
  md: {
    gap: "gap-2.5",
    icon: "w-10 h-10 rounded-[10px]",
    text: "text-[28px]",
  },
  lg: {
    gap: "gap-3",
    icon: "w-12 h-12 rounded-[12px]",
    text: "text-[34px]",
  },
} as const;

export function BrandLogo({ variant = "light", size = "sm", className }: BrandLogoProps) {
  const s = SIZE_MAP[size];
  const isDark = variant === "dark";

  return (
    <span className={cn("inline-flex items-center select-none", s.gap, className)}>
      <svg
        xmlns="http://www.w3.org/2000/svg"
        viewBox="0 0 512 512"
        aria-hidden="true"
        className={cn(
          "shrink-0 block overflow-hidden",
          s.icon,
          isDark ? "ring-1 ring-white/15" : "ring-1 ring-[#1C1917]/10"
        )}
      >
        <rect width="512" height="512" fill="#F5F0E8" />
        <rect x="132" y="106" width="84" height="300" rx="42" fill="#14532D" />
        <path d="M 174 106 L 288 106 A 76 76 0 0 1 288 258 L 174 258 Z" fill="#D97706" />
        <path d="M 174 238 L 304 238 A 84 84 0 0 1 304 406 L 174 406 Z" fill="#14532D" />
        <circle cx="288" cy="182" r="24" fill="#F5F0E8" />
        <path d="M 270 408 L 270 338 A 28 28 0 0 1 326 338 L 326 408 Z" fill="#F5F0E8" />
      </svg>

      <span
        aria-hidden="true"
        className={cn(
          "font-sans font-bold tracking-[-0.025em] leading-none whitespace-nowrap",
          s.text,
          isDark ? "text-white" : "text-[#14532D]"
        )}
      >
        bung
        <span className="relative inline-block">
          ı
          <span className="absolute left-1/2 top-[0.11em] -translate-x-1/2 w-[0.185em] h-[0.185em] rounded-full bg-[#D97706]" />
        </span>
        o
      </span>
    </span>
  );
}
