import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";

const SESSION_COOKIE = "villagov_session";
const REFRESH_COOKIE = "villagov_refresh";

export function proxy(request: NextRequest) {
  const { pathname } = request.nextUrl;
  const hasSession = Boolean(
    request.cookies.get(SESSION_COOKIE)?.value || request.cookies.get(REFRESH_COOKIE)?.value
  );

  // Public guest reservation pages never require auth
  if (pathname.startsWith("/r/")) {
    return NextResponse.next();
  }

  if (pathname === "/login") {
    if (hasSession) {
      return NextResponse.redirect(new URL("/calendar", request.url));
    }
    return NextResponse.next();
  }

  if (pathname === "/") {
    return NextResponse.redirect(new URL(hasSession ? "/calendar" : "/login", request.url));
  }

  if (
    pathname.startsWith("/calendar") ||
    pathname.startsWith("/reservations") ||
    pathname.startsWith("/finance")
  ) {
    if (!hasSession) {
      return NextResponse.redirect(new URL("/login", request.url));
    }
  }

  return NextResponse.next();
}

export const config = {
  matcher: ["/", "/login", "/calendar/:path*", "/reservations/:path*", "/finance/:path*"],
};
