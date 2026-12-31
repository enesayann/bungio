import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import {
  backendUrl,
  clearSessionCookie,
  forwardedHeaders,
  getRefreshToken,
  invalidateRefreshCache,
  verifySameOrigin,
} from "@/lib/server-proxy";

export async function POST(request: NextRequest) {
  if (!verifySameOrigin(request)) {
    return NextResponse.json(
      { code: "INVALID_ORIGIN", detail: "Geçersiz istek kaynağı." },
      { status: 403 }
    );
  }

  const refreshToken = await getRefreshToken();
  invalidateRefreshCache(refreshToken);
  if (refreshToken) {
    try {
      await fetch(backendUrl("/api/v1/auth/logout"), {
        method: "POST",
        headers: {
          ...forwardedHeaders(request),
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ refreshToken }),
        cache: "no-store",
      });
    } catch {
      // Clear local cookies even if backend is temporarily unreachable
    }
  }

  const response = NextResponse.json({ ok: true });
  clearSessionCookie(response);
  return response;
}
