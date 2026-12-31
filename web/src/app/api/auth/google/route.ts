import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { backendUrl, forwardedHeaders, setSessionCookies, verifySameOrigin } from "@/lib/server-proxy";

export async function POST(request: NextRequest) {
  if (!verifySameOrigin(request)) {
    return NextResponse.json(
      { code: "INVALID_ORIGIN", detail: "Geçersiz istek kaynağı." },
      { status: 403 }
    );
  }

  let bodyText: string;
  try {
    bodyText = await request.text();
  } catch {
    return NextResponse.json({ code: "INVALID_BODY", detail: "Geçersiz istek." }, { status: 400 });
  }

  try {
    const upstream = await fetch(backendUrl("/api/v1/auth/google"), {
      method: "POST",
      headers: {
        ...forwardedHeaders(request),
        "Content-Type": "application/json",
      },
      body: bodyText,
      cache: "no-store",
    });

    const text = await upstream.text();
    if (!upstream.ok) {
      return new NextResponse(text || JSON.stringify({ code: "INVALID_GOOGLE_TOKEN" }), {
        status: upstream.status,
        headers: { "Content-Type": upstream.headers.get("content-type") || "application/json" },
      });
    }

    const data = JSON.parse(text) as {
      needsBusinessSetup: boolean;
      email: string;
      fullName: string;
      auth: {
        accessToken: string;
        refreshToken?: string;
        expiresAt: string;
        user: { id: string; tenantId: string; email: string; fullName: string; role: string };
        tenant: { id: string; name: string; slug: string };
      } | null;
    };

    if (data.needsBusinessSetup || !data.auth) {
      return NextResponse.json({
        needsBusinessSetup: true,
        email: data.email,
        fullName: data.fullName,
      });
    }

    if (data.auth.user.role !== "OPERATOR") {
      return NextResponse.json(
        {
          code: "OPERATOR_ONLY",
          detail: "Bu panel yalnızca işletmeci hesapları içindir.",
        },
        { status: 403 }
      );
    }

    const response = NextResponse.json({
      needsBusinessSetup: false,
      email: data.email,
      fullName: data.fullName,
      expiresAt: data.auth.expiresAt,
      user: data.auth.user,
      tenant: data.auth.tenant,
    });
    setSessionCookies(response, data.auth.accessToken, data.auth.refreshToken);
    return response;
  } catch {
    return NextResponse.json(
      { code: "BACKEND_UNAVAILABLE", detail: "Sunucuya şu an ulaşılamıyor." },
      { status: 502 }
    );
  }
}
