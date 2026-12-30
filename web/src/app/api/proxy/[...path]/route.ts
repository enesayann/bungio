import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import {
  backendUrl,
  clearSessionCookie,
  forwardedHeaders,
  getSessionToken,
  isMutatingMethod,
  verifySameOrigin,
} from "@/lib/server-proxy";

type RouteContext = { params: Promise<{ path: string[] }> };

async function handleProxy(request: NextRequest, context: RouteContext) {
  if (!verifySameOrigin(request)) {
    return NextResponse.json(
      { code: "INVALID_ORIGIN", detail: "Geçersiz istek kaynağı." },
      { status: 403 }
    );
  }

  const token = await getSessionToken();
  if (!token) {
    return NextResponse.json(
      { code: "AUTHENTICATION_REQUIRED", detail: "Oturum süresi doldu. Lütfen tekrar giriş yapın." },
      { status: 401 }
    );
  }

  const { path } = await context.params;
  if (!path || path.length === 0 || path.some((seg) => seg === ".." || seg === ".")) {
    return NextResponse.json({ code: "INVALID_PATH", detail: "Geçersiz adres." }, { status: 400 });
  }

  const query = request.nextUrl.search || "";
  const targetUrl = backendUrl(`/api/v1/${path.join("/")}${query}`);

  try {
    const body = isMutatingMethod(request.method) ? await request.text() : undefined;
    const upstream = await fetch(targetUrl, {
      method: request.method,
      headers: {
        ...forwardedHeaders(request),
        Authorization: `Bearer ${token}`,
      },
      body: body && body.length > 0 ? body : undefined,
      cache: "no-store",
    });

    if (upstream.status === 204) {
      return new NextResponse(null, { status: 204 });
    }

    const text = await upstream.text();
    const response = new NextResponse(text, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("content-type") || "application/json",
      },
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

export const GET = handleProxy;
export const POST = handleProxy;
export const PATCH = handleProxy;
export const PUT = handleProxy;
export const DELETE = handleProxy;
