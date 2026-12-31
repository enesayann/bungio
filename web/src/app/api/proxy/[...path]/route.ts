import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import {
  backendUrl,
  clearSessionCookie,
  forwardedHeaders,
  getSessionToken,
  isMutatingMethod,
  setSessionCookies,
  tryRefreshSession,
  verifySameOrigin,
  type RefreshedTokens,
} from "@/lib/server-proxy";

type RouteContext = { params: Promise<{ path: string[] }> };

async function handleProxy(request: NextRequest, context: RouteContext) {
  if (!verifySameOrigin(request)) {
    return NextResponse.json(
      { code: "INVALID_ORIGIN", detail: "Geçersiz istek kaynağı." },
      { status: 403 }
    );
  }

  let token = await getSessionToken();
  let refreshed: RefreshedTokens | null = null;
  if (!token) {
    refreshed = await tryRefreshSession(request);
    if (!refreshed) {
      const unauth = NextResponse.json(
        { code: "AUTHENTICATION_REQUIRED", detail: "Oturum süresi doldu. Lütfen tekrar giriş yapın." },
        { status: 401 }
      );
      clearSessionCookie(unauth);
      return unauth;
    }
    token = refreshed.accessToken;
  }

  const { path } = await context.params;
  if (!path || path.length === 0 || path.some((seg) => seg === ".." || seg === ".")) {
    return NextResponse.json({ code: "INVALID_PATH", detail: "Geçersiz adres." }, { status: 400 });
  }

  const query = request.nextUrl.search || "";
  const targetUrl = backendUrl(`/api/v1/${path.join("/")}${query}`);

  try {
    const body = isMutatingMethod(request.method) ? await request.text() : undefined;
    const baseHeaders = forwardedHeaders(request);

    let upstream = await fetch(targetUrl, {
      method: request.method,
      headers: {
        ...baseHeaders,
        Authorization: `Bearer ${token}`,
      },
      body: body && body.length > 0 ? body : undefined,
      cache: "no-store",
    });

    if (upstream.status === 401 && !refreshed) {
      refreshed = await tryRefreshSession(request);
      if (refreshed) {
        upstream = await fetch(targetUrl, {
          method: request.method,
          headers: {
            ...baseHeaders,
            Authorization: `Bearer ${refreshed.accessToken}`,
          },
          body: body && body.length > 0 ? body : undefined,
          cache: "no-store",
        });
      }
    }

    if (upstream.status === 204) {
      const res204 = new NextResponse(null, { status: 204 });
      if (refreshed) {
        setSessionCookies(res204, refreshed.accessToken, refreshed.refreshToken);
      }
      return res204;
    }

    const bodyBytes = await upstream.arrayBuffer();
    const resHeaders: Record<string, string> = {
      "Content-Type": upstream.headers.get("content-type") || "application/json",
      "X-Content-Type-Options": "nosniff",
    };
    const contentDisposition = upstream.headers.get("content-disposition");
    if (contentDisposition) {
      resHeaders["Content-Disposition"] = contentDisposition;
    }
    const response = new NextResponse(bodyBytes, {
      status: upstream.status,
      headers: resHeaders,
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

export const GET = handleProxy;
export const POST = handleProxy;
export const PATCH = handleProxy;
export const PUT = handleProxy;
export const DELETE = handleProxy;
