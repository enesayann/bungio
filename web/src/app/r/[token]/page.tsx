import { notFound } from "next/navigation";
import { backendUrl } from "@/lib/server-proxy";
import { GuestReservationView } from "@/components/guest/GuestReservationView";
import type { PublicReservationView } from "@/lib/types";

export const dynamic = "force-dynamic";

export default async function PublicReservationPage(context: {
  params: Promise<{ token: string }>;
}) {
  const { token } = await context.params;
  if (!token || token.length < 4 || token.length > 128) {
    notFound();
  }

  let data: PublicReservationView | null = null;
  try {
    const res = await fetch(
      backendUrl(`/api/v1/public/reservations/${encodeURIComponent(token)}`),
      { cache: "no-store" }
    );
    if (res.status === 404) {
      notFound();
    }
    if (res.ok) {
      data = (await res.json()) as PublicReservationView;
    }
  } catch {
    data = null;
  }

  if (!data) {
    return (
      <main className="min-h-dvh bg-[#FAFAF9] flex items-center justify-center px-4">
        <div className="max-w-sm w-full bg-white border border-[#E7E5E4] rounded-2xl p-6 text-center space-y-2">
          <h1 className="text-lg font-bold text-[#1C1917]">Rezervasyon şu an yüklenemiyor</h1>
          <p className="text-sm text-[#57534E]">
            Lütfen birkaç saniye sonra sayfayı yenileyin veya işletme ile iletişime geçin.
          </p>
        </div>
      </main>
    );
  }

  // eslint-disable-next-line react-hooks/purity -- Server Component timestamp passed explicitly to avoid hydration mismatch
  const serverNowMs = Date.now();
  return <GuestReservationView initialData={data} serverNowMs={serverNowMs} />;
}
