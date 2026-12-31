import { cookies } from "next/headers";
import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";

export const SESSION_COOKIE_NAME = "villagov_session";
export const REFRESH_COOKIE_NAME = "villagov_refresh";
const BACKEND_URL = (process.env.BACKEND_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");

export interface RefreshedTokens {
  accessToken: string;
  refreshToken?: string;
  expiresAt?: string;
}

const inflightRefreshes = new Map<string, Promise<RefreshedTokens | null>>();
const recentRefreshes = new Map<string, { value: RefreshedTokens; expiresAt: number }>();

export function backendUrl(path: string): string {
  const normalized = path.startsWith("/") ? path : `/${path}`;
  return `${BACKEND_URL}${normalized}`;
}

export function isMutatingMethod(method: string): boolean {
  const upper = method.toUpperCase();
  return upper === "POST" || upper === "PATCH" || upper === "PUT" || upper === "DELETE";
}

export function verifySameOrigin(request: NextRequest): boolean {
  if (!isMutatingMethod(request.method)) {
    return true;
  }
  const origin = request.headers.get("origin");
  if (!origin) {
    const fetchSite = request.headers.get("sec-fetch-site");
    return fetchSite === "same-origin";
  }
  try {
    const originHost = new URL(origin).host;
    const forwardedHost = request.headers.get("x-forwarded-host");
    const host = (forwardedHost || request.headers.get("host") || request.nextUrl.host).split(",")[0].trim();
    return originHost === host;
  } catch {
    return false;
  }
}

export function forwardedHeaders(request: NextRequest): Record<string, string> {
  const headers: Record<string, string> = {};

  // Only forward client-facing proxy IP headers when explicitly behind a trusted reverse proxy.
  // Otherwise omit X-Forwarded-For so Spring Boot sees the real peer IP and spoofing is impossible.
  if (process.env.VILLAGOV_TRUST_PROXY === "true") {
    const incomingXff = request.headers.get("x-forwarded-for");
    const realIp = request.headers.get("x-real-ip");
    const clientIp = incomingXff?.trim() || realIp?.trim();
    if (clientIp) {
      headers["X-Forwarded-For"] = clientIp;
    }
  }

  const idempotencyKey = request.headers.get("idempotency-key");
  if (idempotencyKey) {
    headers["Idempotency-Key"] = idempotencyKey;
  }
  const mockBankMode = request.headers.get("x-mock-bank-mode");
  if (mockBankMode) {
    headers["X-Mock-Bank-Mode"] = mockBankMode;
  }
  const contentType = request.headers.get("content-type");
  if (contentType) {
    headers["Content-Type"] = contentType;
  }
  return headers;
}

function isCookieSecure(): boolean {
  const isProd = process.env.NODE_ENV === "production";
  const forceSecure = process.env.VILLAGOV_COOKIE_SECURE === "true";
  const allowInsecureLocal = process.env.VILLAGOV_COOKIE_SECURE === "false";
  return allowInsecureLocal ? false : forceSecure || isProd;
}

export function setSessionCookies(
  response: NextResponse,
  accessToken: string,
  refreshToken?: string | null
): void {
  const secure = isCookieSecure();
  response.cookies.set(SESSION_COOKIE_NAME, accessToken, {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure,
    maxAge: 60 * 60 * 24,
  });
  if (refreshToken) {
    response.cookies.set(REFRESH_COOKIE_NAME, refreshToken, {
      httpOnly: true,
      sameSite: "lax",
      path: "/",
      secure,
      maxAge: 60 * 60 * 24 * 30,
    });
  }
}

export function setSessionCookie(response: NextResponse, token: string): void {
  setSessionCookies(response, token);
}

export function clearSessionCookie(response: NextResponse): void {
  const secure = isCookieSecure();
  response.cookies.set(SESSION_COOKIE_NAME, "", {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure,
    maxAge: 0,
  });
  response.cookies.set(REFRESH_COOKIE_NAME, "", {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure,
    maxAge: 0,
  });
}

export async function getSessionToken(): Promise<string | null> {
  const store = await cookies();
  return store.get(SESSION_COOKIE_NAME)?.value ?? null;
}

export async function getRefreshToken(): Promise<string | null> {
  const store = await cookies();
  return store.get(REFRESH_COOKIE_NAME)?.value ?? null;
}

function pruneRecentRefreshes(now: number): void {
  for (const [key, entry] of recentRefreshes.entries()) {
    if (entry.expiresAt <= now) {
      recentRefreshes.delete(key);
    }
  }
}

export function invalidateRefreshCache(rawRefresh: string | null | undefined): void {
  if (!rawRefresh) {
    return;
  }
  recentRefreshes.delete(rawRefresh);
  inflightRefreshes.delete(rawRefresh);
}

/**
 * Deduplicates concurrent refresh calls using the same raw refresh token within a 3-second window
 * so parallel browser requests never trigger backend refresh-token replay revocation.
 */
export async function tryRefreshSession(request: NextRequest): Promise<RefreshedTokens | null> {
  const rawRefresh = (await getRefreshToken()) || request.cookies.get(REFRESH_COOKIE_NAME)?.value;
  if (!rawRefresh) {
    return null;
  }

  const now = Date.now();
  pruneRecentRefreshes(now);
  const recent = recentRefreshes.get(rawRefresh);
  if (recent && recent.expiresAt > now) {
    return recent.value;
  }

  const existing = inflightRefreshes.get(rawRefresh);
  if (existing) {
    return existing;
  }

  const promise = (async (): Promise<RefreshedTokens | null> => {
    try {
      const upstream = await fetch(backendUrl("/api/v1/auth/refresh"), {
        method: "POST",
        headers: {
          ...forwardedHeaders(request),
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ refreshToken: rawRefresh }),
        cache: "no-store",
      });
      if (!upstream.ok) {
        return null;
      }
      const data = (await upstream.json()) as {
        accessToken?: string;
        refreshToken?: string;
        expiresAt?: string;
      };
      if (!data.accessToken) {
        return null;
      }
      const value: RefreshedTokens = {
        accessToken: data.accessToken,
        refreshToken: data.refreshToken,
        expiresAt: data.expiresAt,
      };
      recentRefreshes.set(rawRefresh, { value, expiresAt: Date.now() + 3_000 });
      return value;
    } catch {
      return null;
    } finally {
      inflightRefreshes.delete(rawRefresh);
    }
  })();

  inflightRefreshes.set(rawRefresh, promise);
  return promise;
}
