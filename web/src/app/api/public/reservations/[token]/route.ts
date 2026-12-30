import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { backendUrl, forwardedHeaders } from "@/lib/server-proxy";

export async function GET(
  request: NextRequest,
  context: { params: Promise<{ token: string }> }
) {
  const { token } = await context.params;
  if (!token || token.length < 4 || token.length > 128) {
    return NextResponse.json(
      { code: "INVALID_TOKEN", detail: "Geçersiz rezervasyon bağlantısı." },
      { status: 400 }
    );
  }

  try {
    const upstream = await fetch(
      backendUrl(`/api/v1/public/reservations/${encodeURIComponent(token)}`),
      {
        method: "GET",
        headers: forwardedHeaders(request),
        cache: "no-store",
      }
    );
    const text = await upstream.text();
    return new NextResponse(text, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("content-type") || "application/json",
        "Cache-Control": "no-store",
      },
    });
  } catch {
    return NextResponse.json(
      { code: "BACKEND_UNAVAILABLE", detail: "Sunucuya şu an ulaşılamıyor." },
      { status: 502 }
    );
  }
}
