"use client";

import { useRef } from "react";
import { translateError } from "@/lib/errors";

export class ApiClientError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export async function apiRequest<T>(
  url: string,
  options: {
    method?: string;
    body?: unknown;
    idempotencyKey?: string;
    mockBankMode?: string;
  } = {}
): Promise<T> {
  const headers: Record<string, string> = {};
  if (options.body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  if (options.idempotencyKey) {
    headers["Idempotency-Key"] = options.idempotencyKey;
  }
  if (options.mockBankMode) {
    headers["X-Mock-Bank-Mode"] = options.mockBankMode;
  }

  const res = await fetch(url, {
    method: options.method || "GET",
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
    cache: "no-store",
  });

  if (res.status === 204) {
    return undefined as T;
  }

  const text = await res.text();
  let parsed: Record<string, unknown> | null = null;
  if (text) {
    try {
      parsed = JSON.parse(text) as Record<string, unknown>;
    } catch {
      parsed = null;
    }
  }

  if (!res.ok) {
    const code = (parsed?.code as string) || (parsed?.title as string) || `HTTP_${res.status}`;
    const detail = (parsed?.detail as string) || null;
    throw new ApiClientError(res.status, code, translateError(code, detail));
  }

  return parsed as T;
}

export function generateIdempotencyKey(prefix: string): string {
  const rand =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return `${prefix}-${rand}`;
}

/**
 * Generates one Idempotency-Key per form payload signature:
 * - Retrying the exact same submission reuses the same key.
 * - Changing any form field automatically rotates to a new key.
 */
export function useStableIdempotencyKey(prefix: string) {
  const ref = useRef<{ sig: string; key: string } | null>(null);

  return {
    getKey(payload: unknown): string {
      const sig = JSON.stringify(payload);
      if (ref.current && ref.current.sig === sig) {
        return ref.current.key;
      }
      const next = { sig, key: generateIdempotencyKey(prefix) };
      ref.current = next;
      return next.key;
    },
    reset(): void {
      ref.current = null;
    },
  };
}
