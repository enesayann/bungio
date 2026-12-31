import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import {
  backendUrl,
  clearSessionCookie,
  forwardedHeaders,
  getSessionToken,
  setSessionCookies,
  tryRefreshSession,
  type RefreshedTokens,
} from "@/lib/server-proxy";

export async function GET(request: NextRequest) {
  let token = await getSessionToken();
  let refreshed: RefreshedTokens | null = null;

  if (!token) {
    refreshed = await tryRefreshSession(request);
    if (!refreshed) {
      const unauth = NextResponse.json(
        { code: "AUTHENTICATION_REQUIRED", detail: "Oturum gerekli." },
        { status: 401 }
      );
      clearSessionCookie(unauth);
      return unauth;
    }
    token = refreshed.accessToken;
  }

  try {
    let upstream = await fetch(backendUrl("/api/v1/auth/me"), {
      method: "GET",
      headers: {
        ...forwardedHeaders(request),
        Authorization: `Bearer ${token}`,
      },
      cache: "no-store",
    });

    if (upstream.status === 401 && !refreshed) {
      refreshed = await tryRefreshSession(request);
      if (refreshed) {
        upstream = await fetch(backendUrl("/api/v1/auth/me"), {
          method: "GET",
          headers: {
            ...forwardedHeaders(request),
            Authorization: `Bearer ${refreshed.accessToken}`,
          },
          cache: "no-store",
        });
      }
    }

    const text = await upstream.text();
    const response = new NextResponse(text, {
      status: upstream.status,
      headers: { "Content-Type": upstream.headers.get("content-type") || "application/json" },
    });
    if (upstream.status === 401) {
      clearSessionCookie(response);
    } else if (refreshed) {
      setSessionCookies(response, refreshed.accessToken, refreshed.refreshToken);
    }
    return response;
  } catch {
    return NextResponse.json(
      { code: "BACKEND_UNAVAILABLE", detail: "Sunucuya şu an ulaşılamıyor." },
      { status: 502 }
    );
  }
}
