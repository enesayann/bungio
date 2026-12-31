"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import {
  AlertCircle,
  Building2,
  CalendarDays,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  Lock,
  MessageCircle,
  ShieldCheck,
  User,
} from "lucide-react";
import { ApiClientError, apiRequest } from "@/lib/api";
import { formatTrPhoneInput } from "@/lib/whatsapp";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { BrandLogo } from "@/components/layout/BrandLogo";

const SHOW_DEMO_HINTS = process.env.NEXT_PUBLIC_DEMO_HINTS !== "false";
const GOOGLE_CLIENT_ID = (process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID ?? "").trim();

declare global {
  interface Window {
    google?: {
      accounts: {
        id: {
          initialize: (config: {
            client_id: string;
            callback: (resp: { credential?: string }) => void;
          }) => void;
          renderButton: (
            parent: HTMLElement,
            options: Record<string, string | number>
          ) => void;
        };
      };
    };
  }
}

function formatLoginError(err: unknown): string {
  if (err instanceof ApiClientError) {
    if (err.status === 401) {
      return "E-posta, telefon numarası veya şifre hatalı. Bilgilerinizi kontrol edip tekrar deneyin.";
    }
    if (err.status === 429) {
      return "Çok fazla deneme yapıldı. Lütfen 1 dakika bekleyip tekrar deneyin.";
    }
    if (err.status === 403) {
      return "Bu ekran yalnızca işletmeci hesapları içindir.";
    }
    return err.message;
  }
  return "Giriş sırasında sunucuya ulaşılamadı. İnternet bağlantınızı kontrol edin.";
}

export function LoginShell() {
  const router = useRouter();
  const [tab, setTab] = useState<"login" | "setup">("login");

  // Login state
  const [identifier, setIdentifier] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);

  // First-time setup (register) state
  const [businessName, setBusinessName] = useState("");
  const [fullName, setFullName] = useState("");
  const [regEmail, setRegEmail] = useState("");
  const [regPassword, setRegPassword] = useState("");
  const [showRegPassword, setShowRegPassword] = useState(false);
  const [whatsappPhone, setWhatsappPhone] = useState("");
  const [ibanInfo, setIbanInfo] = useState("");
  const [accountHolder, setAccountHolder] = useState("");

  // Optional Google Sign-In 1-step onboarding state
  const [googlePending, setGooglePending] = useState<{
    idToken: string;
    email: string;
    fullName: string;
  } | null>(null);
  const [googleBusinessName, setGoogleBusinessName] = useState("");
  const [googlePhone, setGooglePhone] = useState("");
  const googleBtnRef = useRef<HTMLDivElement | null>(null);

  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const handleGoogleCredential = useCallback(
    async (idToken: string) => {
      setError(null);
      setSubmitting(true);
      try {
        const res = await apiRequest<{
          needsBusinessSetup: boolean;
          email: string;
          fullName: string;
        }>("/api/auth/google", {
          method: "POST",
          body: { idToken },
        });
        if (res.needsBusinessSetup) {
          setGooglePending({ idToken, email: res.email, fullName: res.fullName });
          return;
        }
        router.replace("/calendar");
        router.refresh();
      } catch (err) {
        setError(formatLoginError(err));
      } finally {
        setSubmitting(false);
      }
    },
    [router]
  );

  useEffect(() => {
    if (!GOOGLE_CLIENT_ID || tab !== "login" || googlePending) return;
    let cancelled = false;

    function initButton() {
      if (cancelled || !googleBtnRef.current || !window.google?.accounts?.id) return;
      googleBtnRef.current.innerHTML = "";
      window.google.accounts.id.initialize({
        client_id: GOOGLE_CLIENT_ID,
        callback: (resp) => {
          if (resp.credential) {
            void handleGoogleCredential(resp.credential);
          }
        },
      });
      window.google.accounts.id.renderButton(googleBtnRef.current, {
        theme: "outline",
        size: "large",
        text: "continue_with",
        shape: "rectangular",
        locale: "tr",
        width: 360,
      });
    }

    if (window.google?.accounts?.id) {
      initButton();
      return () => {
        cancelled = true;
      };
    }

    const existing = document.querySelector<HTMLScriptElement>(
      'script[src="https://accounts.google.com/gsi/client"]'
    );
    if (existing) {
      existing.addEventListener("load", initButton);
      return () => {
        cancelled = true;
        existing.removeEventListener("load", initButton);
      };
    }

    const script = document.createElement("script");
    script.src = "https://accounts.google.com/gsi/client";
    script.async = true;
    script.defer = true;
    script.onload = initButton;
    document.head.appendChild(script);
    return () => {
      cancelled = true;
    };
  }, [googlePending, handleGoogleCredential, tab]);

  async function handleGoogleOnboarding(e: React.FormEvent) {
    e.preventDefault();
    if (!googlePending || submitting) return;
    if (!googleBusinessName.trim()) {
      setError("Lütfen işletme adınızı girin.");
      return;
    }
    setError(null);
    setSubmitting(true);
    try {
      await apiRequest("/api/auth/google", {
        method: "POST",
        body: {
          idToken: googlePending.idToken,
          businessName: googleBusinessName.trim(),
          whatsappPhone: googlePhone.trim() || null,
        },
      });
      router.replace("/calendar");
      router.refresh();
    } catch (err) {
      setError(formatLoginError(err));
    } finally {
      setSubmitting(false);
    }
  }

  async function handleLogin(e: React.FormEvent) {
    e.preventDefault();
    if (submitting) return;
    setError(null);
    const trimmed = identifier.trim();
    if (!trimmed) {
      setError("Lütfen e-posta adresinizi veya telefon numaranızı girin.");
      return;
    }
    if (!password) {
      setError("Lütfen şifrenizi girin.");
      return;
    }
    setSubmitting(true);
    try {
      await apiRequest("/api/auth/login", {
        method: "POST",
        body: { email: trimmed, password },
      });
      router.replace("/calendar");
      router.refresh();
    } catch (err) {
      setError(formatLoginError(err));
    } finally {
      setSubmitting(false);
    }
  }

  async function handleSetup(e: React.FormEvent) {
    e.preventDefault();
    if (submitting) return;
    setError(null);
    if (regPassword.length < 8) {
      setError("Şifre en az 8 karakter olmalıdır.");
      return;
    }
    setSubmitting(true);
    try {
      await apiRequest("/api/auth/register", {
        method: "POST",
        body: {
          businessName: businessName.trim(),
          fullName: fullName.trim(),
          email: regEmail.trim(),
          password: regPassword,
          whatsappPhone: whatsappPhone.trim() || null,
          ibanInfo: ibanInfo.trim() || null,
          accountHolder: accountHolder.trim() || null,
        },
      });
      router.replace("/calendar");
      router.refresh();
    } catch (err) {
      if (err instanceof ApiClientError) {
        if (err.status === 409) {
          setError("Bu e-posta adresiyle zaten bir işletme hesabı var. Giriş Yap sekmesini kullanın.");
        } else {
          setError(err.message);
        }
      } else {
        setError("Kurulum tamamlanamadı. Lütfen tekrar deneyin.");
      }
    } finally {
      setSubmitting(false);
    }
  }

  function fillDemo(mode: "email" | "phone") {
    setTab("login");
    setIdentifier(mode === "email" ? "operator@sapancagol.com" : "+90 555 111 22 33");
    setPassword("Villagov2026!");
    setError(null);
  }

  return (
    <main className="min-h-dvh bg-[#FAFAF9] grid grid-cols-1 lg:grid-cols-2">
      {/* Desktop Left Panel (50%) — Pine Green Calm Overview */}
      <section className="hidden lg:flex flex-col justify-between bg-[#14532D] text-white p-12 border-r border-[#14532D]">
        <div>
          <div className="inline-flex items-center gap-2 rounded-full bg-white/10 px-3 py-1 text-xs font-semibold tracking-wide">
            <ShieldCheck size={14} />
            <span>Sapanca Villa &amp; Bungalov Yönetimi</span>
          </div>
          <h1 className="mt-6">
            <span className="sr-only">Bungio</span>
            <BrandLogo variant="dark" size="lg" />
          </h1>
          <p className="text-base text-white/80 mt-3 max-w-md leading-relaxed">
            Çift rezervasyonu veritabanı düzeyinde engelleyen, tek elle hızlı ön rezervasyon, kapora takibi ve
            WhatsApp bilgilendirmesi sunan işletme paneli.
          </p>
        </div>

        <ul className="space-y-4 my-10">
          <li className="flex items-start gap-3">
            <div className="w-9 h-9 rounded-lg bg-white/10 flex items-center justify-center shrink-0">
              <CalendarDays size={18} />
            </div>
            <div>
              <div className="text-sm font-bold">Çakışmasız Çoklu Villa Takvimi</div>
              <div className="text-xs text-white/75 mt-0.5">
                Aynı gün çıkış-giriş ayrımı ve dolu tarihte anında boş villa önerisi.
              </div>
            </div>
          </li>
          <li className="flex items-start gap-3">
            <div className="w-9 h-9 rounded-lg bg-white/10 flex items-center justify-center shrink-0">
              <CheckCircle2 size={18} />
            </div>
            <div>
              <div className="text-sm font-bold">Şeffaf Kapora &amp; Misafir Linki</div>
              <div className="text-xs text-white/75 mt-0.5">
                Geri sayımlı ödeme sayfası, tek tıkla kopyalanan IBAN ve somut iptal tarihleri.
              </div>
            </div>
          </li>
          <li className="flex items-start gap-3">
            <div className="w-9 h-9 rounded-lg bg-white/10 flex items-center justify-center shrink-0">
              <MessageCircle size={18} />
            </div>
            <div>
              <div className="text-sm font-bold">Tek Tıkla Hazır WhatsApp Mesajı</div>
              <div className="text-xs text-white/75 mt-0.5">
                Ham link göstermeden doğrudan misafirin sohbet penceresini açar.
              </div>
            </div>
          </li>
        </ul>

        <p className="text-xs text-white/60">
          Güvenli oturum · Türkiye saatine göre anlık takvim
        </p>
      </section>

      {/* Right Panel (Mobile full single column, Desktop 50%) */}
      <section className="flex flex-col items-center justify-center px-4 py-8 lg:px-12">
        <div className="w-full max-w-[420px]">
          {/* Mobile Brand Header */}
          <div className="mb-6 lg:hidden">
            <h1>
              <span className="sr-only">Bungio</span>
              <BrandLogo variant="light" size="md" />
            </h1>
            <p className="text-sm text-[#57534E] mt-1">Sapanca villa ve bungalov işletmeci paneli</p>
          </div>

          <div className="bg-white border border-[#E7E5E4] rounded-2xl p-6">
            {googlePending ? (
              <form onSubmit={handleGoogleOnboarding} className="space-y-4" noValidate>
                <div>
                  <h2 className="text-lg font-bold text-[#1C1917]">İşletmenizi tamamlayın</h2>
                  <p className="text-xs text-[#57534E] mt-0.5">
                    <strong>{googlePending.email}</strong> doğrulandı. Takvimi açmak için işletme adınızı yazın.
                  </p>
                </div>

                <div>
                  <label htmlFor="g-biz" className="block text-xs font-semibold text-[#1C1917] mb-1">
                    İşletme Adı
                  </label>
                  <Input
                    id="g-biz"
                    required
                    value={googleBusinessName}
                    onChange={(e) => setGoogleBusinessName(e.target.value)}
                    placeholder="Örn: Sapanca Doğa Bungalov"
                  />
                </div>

                <div>
                  <label htmlFor="g-phone" className="block text-xs font-semibold text-[#1C1917] mb-1">
                    WhatsApp Telefonu (opsiyonel)
                  </label>
                  <Input
                    id="g-phone"
                    type="tel"
                    value={googlePhone}
                    onChange={(e) => setGooglePhone(formatTrPhoneInput(e.target.value))}
                    placeholder="+90 5XX XXX XX XX"
                    className="tabular-nums"
                  />
                </div>

                {error && (
                  <div
                    role="alert"
                    className="flex items-start gap-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
                  >
                    <AlertCircle size={17} className="shrink-0 mt-0.5" />
                    <span>{error}</span>
                  </div>
                )}

                <Button type="submit" size="lg" disabled={submitting} className="w-full">
                  {submitting ? "Hesap oluşturuluyor..." : "Başla"}
                </Button>

                <button
                  type="button"
                  onClick={() => {
                    setGooglePending(null);
                    setError(null);
                  }}
                  className="w-full text-center text-xs font-semibold text-[#57534E] hover:text-[#1C1917] cursor-pointer"
                >
                  ← Giriş ekranına dön
                </button>
              </form>
            ) : tab === "login" ? (
              <form onSubmit={handleLogin} className="space-y-4" noValidate>
                <div>
                  <h2 className="text-lg font-bold text-[#1C1917]">Hesabınıza giriş yapın</h2>
                  <p className="text-xs text-[#57534E] mt-0.5">
                    E-posta adresiniz veya işletmenize kayıtlı telefon numaranızla devam edin.
                  </p>
                </div>

                <div>
                  <label htmlFor="login-identifier" className="block text-sm font-medium text-[#1C1917] mb-1">
                    E-posta veya Telefon
                  </label>
                  <div className="relative">
                    <User
                      size={18}
                      className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534E] pointer-events-none"
                      aria-hidden="true"
                    />
                    <Input
                      id="login-identifier"
                      type="text"
                      autoComplete="username"
                      inputMode="email"
                      required
                      value={identifier}
                      onChange={(e) => setIdentifier(e.target.value)}
                      placeholder="ornek@isletme.com veya +90 5XX..."
                      className="pl-10"
                    />
                  </div>
                </div>

                <div>
                  <label htmlFor="login-password" className="block text-sm font-medium text-[#1C1917] mb-1">
                    Şifre
                  </label>
                  <div className="relative">
                    <Lock
                      size={18}
                      className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534E] pointer-events-none"
                      aria-hidden="true"
                    />
                    <Input
                      id="login-password"
                      type={showPassword ? "text" : "password"}
                      autoComplete="current-password"
                      required
                      value={password}
                      onChange={(e) => setPassword(e.target.value)}
                      placeholder="••••••••"
                      className="pl-10 pr-11"
                    />
                    <button
                      type="button"
                      onClick={() => setShowPassword((prev) => !prev)}
                      aria-label={showPassword ? "Şifreyi gizle" : "Şifreyi göster"}
                      className="absolute right-1.5 top-1/2 -translate-y-1/2 w-9 h-9 flex items-center justify-center rounded-md text-[#57534E] hover:bg-[#F5F5F4] cursor-pointer"
                    >
                      {showPassword ? <EyeOff size={18} /> : <Eye size={18} />}
                    </button>
                  </div>
                </div>

                {error && (
                  <div
                    role="alert"
                    className="flex items-start gap-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
                  >
                    <AlertCircle size={17} className="shrink-0 mt-0.5" />
                    <span>{error}</span>
                  </div>
                )}

                <Button type="submit" size="lg" disabled={submitting} className="w-full">
                  {submitting ? "Giriş yapılıyor..." : "Giriş Yap"}
                </Button>

                {GOOGLE_CLIENT_ID && (
                  <div className="space-y-3 pt-1">
                    <div className="flex items-center gap-2 text-[11px] font-medium text-[#78716C]">
                      <span className="h-px flex-1 bg-[#E7E5E4]" />
                      <span>veya</span>
                      <span className="h-px flex-1 bg-[#E7E5E4]" />
                    </div>
                    <div
                      ref={googleBtnRef}
                      className="flex justify-center min-h-[44px]"
                      aria-label="Google ile devam et"
                    />
                  </div>
                )}

                <div className="rounded-lg bg-[#FAFAF9] border border-[#E7E5E4] px-3 py-2.5 text-xs text-[#57534E] flex items-center justify-between gap-2">
                  <span>Yeni işletme mi açacaksınız?</span>
                  <button
                    type="button"
                    onClick={() => {
                      setTab("setup");
                      setError(null);
                    }}
                    className="font-semibold text-[#14532D] hover:underline shrink-0 cursor-pointer"
                  >
                    İlk kurulum
                  </button>
                </div>

                {SHOW_DEMO_HINTS && (
                  <div className="pt-3 border-t border-[#E7E5E4] space-y-2">
                    <div className="text-[11px] font-semibold text-[#57534E] flex items-center gap-1.5">
                      <KeyRound size={12} />
                      <span>Demo hızlı doldurma</span>
                    </div>
                    <div className="grid grid-cols-2 gap-2">
                      <button
                        type="button"
                        onClick={() => fillDemo("email")}
                        className="min-h-[40px] rounded-lg border border-[#D6D3D1] bg-[#F5F5F4] hover:bg-[#E7E5E4] text-xs font-medium text-[#1C1917] px-2 cursor-pointer"
                      >
                        E-posta ile dene
                      </button>
                      <button
                        type="button"
                        onClick={() => fillDemo("phone")}
                        className="min-h-[40px] rounded-lg border border-[#D6D3D1] bg-[#F5F5F4] hover:bg-[#E7E5E4] text-xs font-medium text-[#1C1917] px-2 cursor-pointer"
                      >
                        Telefon ile dene
                      </button>
                    </div>
                  </div>
                )}
              </form>
            ) : (
              <form onSubmit={handleSetup} className="space-y-3" noValidate>
                <div>
                  <h2 className="text-lg font-bold text-[#1C1917]">İlk İşletme Kurulumu</h2>
                  <p className="text-xs text-[#57534E] mt-0.5">
                    İşletme bilgilerinizi girin, dakikalar içinde takviminizi açın.
                  </p>
                </div>

                <div>
                  <label htmlFor="setup-biz" className="block text-xs font-semibold text-[#1C1917] mb-1">
                    İşletme Adı
                  </label>
                  <div className="relative">
                    <Building2
                      size={16}
                      className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534E] pointer-events-none"
                    />
                    <Input
                      id="setup-biz"
                      required
                      value={businessName}
                      onChange={(e) => setBusinessName(e.target.value)}
                      placeholder="Örn: Sapanca Göl Bungalov"
                      className="pl-9"
                    />
                  </div>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
                  <div>
                    <label htmlFor="setup-name" className="block text-xs font-semibold text-[#1C1917] mb-1">
                      Ad Soyad
                    </label>
                    <Input
                      id="setup-name"
                      required
                      value={fullName}
                      onChange={(e) => setFullName(e.target.value)}
                      placeholder="Adınız Soyadınız"
                    />
                  </div>
                  <div>
                    <label htmlFor="setup-phone" className="block text-xs font-semibold text-[#1C1917] mb-1">
                      WhatsApp Telefonu
                    </label>
                    <Input
                      id="setup-phone"
                      type="tel"
                      value={whatsappPhone}
                      onChange={(e) => setWhatsappPhone(formatTrPhoneInput(e.target.value))}
                      placeholder="+90 5XX XXX XX XX"
                      className="tabular-nums"
                    />
                  </div>
                </div>

                <div>
                  <label htmlFor="setup-email" className="block text-xs font-semibold text-[#1C1917] mb-1">
                    E-posta
                  </label>
                  <Input
                    id="setup-email"
                    type="email"
                    autoComplete="email"
                    required
                    value={regEmail}
                    onChange={(e) => setRegEmail(e.target.value)}
                    placeholder="ornek@isletme.com"
                  />
                </div>

                <div>
                  <label htmlFor="setup-pwd" className="block text-xs font-semibold text-[#1C1917] mb-1">
                    Şifre (en az 8 karakter)
                  </label>
                  <div className="relative">
                    <Input
                      id="setup-pwd"
                      type={showRegPassword ? "text" : "password"}
                      autoComplete="new-password"
                      minLength={8}
                      required
                      value={regPassword}
                      onChange={(e) => setRegPassword(e.target.value)}
                      placeholder="En az 8 karakter"
                      className="pr-11"
                    />
                    <button
                      type="button"
                      onClick={() => setShowRegPassword((prev) => !prev)}
                      aria-label={showRegPassword ? "Şifreyi gizle" : "Şifreyi göster"}
                      className="absolute right-1.5 top-1/2 -translate-y-1/2 w-9 h-9 flex items-center justify-center rounded-md text-[#57534E] hover:bg-[#F5F5F4] cursor-pointer"
                    >
                      {showRegPassword ? <EyeOff size={18} /> : <Eye size={18} />}
                    </button>
                  </div>
                </div>

                <div className="pt-2 border-t border-[#E7E5E4] space-y-2.5">
                  <div className="text-[11px] font-semibold text-[#57534E]">
                    Ödeme bilgileri (opsiyonel — sonra da ekleyebilirsiniz)
                  </div>
                  <Input
                    type="text"
                    value={accountHolder}
                    onChange={(e) => setAccountHolder(e.target.value)}
                    placeholder="Hesap Sahibi / Alıcı Unvanı"
                  />
                  <Input
                    type="text"
                    value={ibanInfo}
                    onChange={(e) => setIbanInfo(e.target.value.toUpperCase())}
                    placeholder="TR00 0000 0000 0000 0000 0000 00"
                    className="font-mono tabular-nums"
                  />
                </div>

                {error && (
                  <div
                    role="alert"
                    className="flex items-start gap-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
                  >
                    <AlertCircle size={17} className="shrink-0 mt-0.5" />
                    <span>{error}</span>
                  </div>
                )}

                <Button type="submit" size="lg" disabled={submitting} className="w-full">
                  {submitting ? "Kuruluyor..." : "İşletmeyi Oluştur ve Başla"}
                </Button>

                <button
                  type="button"
                  onClick={() => {
                    setTab("login");
                    setError(null);
                  }}
                  className="w-full text-center text-xs font-semibold text-[#57534E] hover:text-[#1C1917] pt-1 cursor-pointer"
                >
                  ← Giriş ekranına dön
                </button>
              </form>
            )}
          </div>
        </div>
      </section>
    </main>
  );
}
