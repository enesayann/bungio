import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { backendUrl, clearSessionCookie, forwardedHeaders, getSessionToken } from "@/lib/server-proxy";

export async function GET(request: NextRequest) {
  const token = await getSessionToken();
  if (!token) {
    return NextResponse.json(
      { code: "AUTHENTICATION_REQUIRED", detail: "Oturum gerekli." },
      { status: 401 }
    );
  }

  try {
    const upstream = await fetch(backendUrl("/api/v1/auth/me"), {
      method: "GET",
      headers: {
        ...forwardedHeaders(request),
        Authorization: `Bearer ${token}`,
      },
      cache: "no-store",
    });

    const text = await upstream.text();
    const response = new NextResponse(text, {
      status: upstream.status,
      headers: { "Content-Type": upstream.headers.get("content-type") || "application/json" },
    });
    if (upstream.status === 401) {
      clearSessionCookie(response);
    }
    return response;
  } catch {
    return NextResponse.json(
      { code: "BACKEND_UNAVAILABLE", detail: "Sunucuya şu an ulaşılamıyor." },
      { status: 502 }
    );
  }
}
