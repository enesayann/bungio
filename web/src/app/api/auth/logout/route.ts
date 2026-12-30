import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { clearSessionCookie, verifySameOrigin } from "@/lib/server-proxy";

export async function POST(request: NextRequest) {
  if (!verifySameOrigin(request)) {
    return NextResponse.json(
      { code: "INVALID_ORIGIN", detail: "Geçersiz istek kaynağı." },
      { status: 403 }
    );
  }
  const response = NextResponse.json({ ok: true });
  clearSessionCookie(response);
  return response;
}
