import { cookies } from "next/headers";
import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";

export const SESSION_COOKIE_NAME = "villagov_session";
const BACKEND_URL = (process.env.BACKEND_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");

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
    // Allow non-browser same-origin server calls only when Origin is absent? Reject missing Origin on mutating browser calls.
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

export function setSessionCookie(response: NextResponse, token: string): void {
  const isProd = process.env.NODE_ENV === "production";
  // When running local `next start` over plain HTTP (localhost), Secure cookies can be dropped by browsers.
  // Allow explicit override or treat HTTPS/production hosts as Secure.
  const forceSecure = process.env.VILLAGOV_COOKIE_SECURE === "true";
  const allowInsecureLocal = process.env.VILLAGOV_COOKIE_SECURE === "false";
  const secure = allowInsecureLocal ? false : forceSecure || isProd;

  response.cookies.set(SESSION_COOKIE_NAME, token, {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure,
    maxAge: 60 * 60 * 24,
  });
}

export function clearSessionCookie(response: NextResponse): void {
  response.cookies.set(SESSION_COOKIE_NAME, "", {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure: process.env.VILLAGOV_COOKIE_SECURE === "true" || (process.env.NODE_ENV === "production" && process.env.VILLAGOV_COOKIE_SECURE !== "false"),
    maxAge: 0,
  });
}

export async function getSessionToken(): Promise<string | null> {
  const store = await cookies();
  return store.get(SESSION_COOKIE_NAME)?.value ?? null;
}
