"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { Lock, Mail } from "lucide-react";
import { ApiClientError, apiRequest } from "@/lib/api";

const SHOW_DEMO_HINTS = process.env.NEXT_PUBLIC_DEMO_HINTS !== "false";

export default function LoginPage() {
  const router = useRouter();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (submitting) return;
    setError(null);
    setSubmitting(true);
    try {
      await apiRequest("/api/auth/login", {
        method: "POST",
        body: { email: email.trim(), password },
      });
      router.replace("/");
      router.refresh();
    } catch (err) {
      if (err instanceof ApiClientError) {
        setError(err.message);
      } else {
        setError("Giriş yapılırken beklenmeyen bir hata oluştu.");
      }
    } finally {
      setSubmitting(false);
    }
  }

  function fillDemo() {
    setEmail("operator@sapancagol.com");
    setPassword("Villagov2026!");
    setError(null);
  }

  return (
    <main className="min-h-dvh flex items-center justify-center px-4 py-8 bg-[#fafaf9]">
      <div className="w-full max-w-sm bg-white border border-[#e7e5e4] rounded-lg p-6">
        <div className="mb-6">
          <h1 className="text-2xl font-bold tracking-tight text-[#14532d]">Villagov</h1>
          <p className="text-sm text-[#57534e] mt-1">İşletmeci takvim ve ödeme paneli</p>
        </div>

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label htmlFor="email" className="block text-sm font-medium text-[#1c1917] mb-1">
              E-posta
            </label>
            <div className="relative">
              <Mail
                size={18}
                className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534e] pointer-events-none"
                aria-hidden="true"
              />
              <input
                id="email"
                type="email"
                autoComplete="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="ornek@isletme.com"
                className="w-full min-h-[44px] pl-10 pr-3 rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d] focus:border-[#14532d]"
              />
            </div>
          </div>

          <div>
            <label htmlFor="password" className="block text-sm font-medium text-[#1c1917] mb-1">
              Şifre
            </label>
            <div className="relative">
              <Lock
                size={18}
                className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534e] pointer-events-none"
                aria-hidden="true"
              />
              <input
                id="password"
                type="password"
                autoComplete="current-password"
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••"
                className="w-full min-h-[44px] pl-10 pr-3 rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d] focus:border-[#14532d]"
              />
            </div>
          </div>

          {error && (
            <div
              role="alert"
              className="rounded-md border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
            >
              {error}
            </div>
          )}

          <button
            type="submit"
            disabled={submitting}
            className="w-full min-h-[46px] rounded-md bg-[#14532d] hover:bg-[#166534] disabled:opacity-60 text-white font-semibold text-sm transition-colors"
          >
            {submitting ? "Giriş yapılıyor..." : "Giriş Yap"}
          </button>
        </form>

        {SHOW_DEMO_HINTS && (
          <div className="mt-5 pt-4 border-t border-[#e7e5e4]">
            <button
              type="button"
              onClick={fillDemo}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-[#f5f5f4] hover:bg-[#e7e5e4] text-xs font-medium text-[#1c1917] px-3 py-2 text-center"
            >
              Demo işletmeci bilgilerini doldur (operator@sapancagol.com)
            </button>
          </div>
        )}
      </div>
    </main>
  );
}
