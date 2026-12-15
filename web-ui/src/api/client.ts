export class ApiError extends Error {
  status: number;
  code: string;
  meta?: Record<string, unknown>;

  constructor(message: string, status: number, code: string, meta?: Record<string, unknown>) {
    super(message);
    this.status = status;
    this.code = code;
    this.meta = meta;
  }
}

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(fn: () => void) {
  unauthorizedHandler = fn;
}

export async function apiRequest<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers || {});
  if (init.body && typeof init.body === 'string' && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  let resp: Response;
  try {
    resp = await fetch(path, {
      ...init,
      headers,
      credentials: 'include'
    });
  } catch (e) {
    if ((e as { name?: string })?.name === 'AbortError') {
      throw new ApiError('已取消当前请求', 0, 'ABORTED');
    }
    throw new ApiError('无法连接 GSL5 服务端（连接被重置或服务未启动），请确认服务端正在运行后重试', 0, 'NETWORK_ERROR');
  }

  if (resp.status === 401 && path !== '/api/auth/login') {
    unauthorizedHandler?.();
    throw new ApiError('登录已失效，请重新认证', 401, 'UNAUTHORIZED');
  }

  const text = await resp.text();
  let parsed: { ok?: boolean; data?: T; error?: string; code?: string } & Record<string, unknown> = {};
  try {
    parsed = text ? JSON.parse(text) : {};
  } catch {
    if (!resp.ok) {
      throw new ApiError(text || `HTTP ${resp.status}`, resp.status, 'HTTP_ERROR');
    }
    throw new ApiError('服务器返回了非 JSON 响应', resp.status, 'PARSE_ERROR');
  }

  if (!resp.ok || parsed.ok === false) {
    throw new ApiError(
      parsed.error || `请求失败 (${resp.status})`,
      resp.status,
      parsed.code || 'API_ERROR',
      parsed
    );
  }
  return parsed.data as T;
}

export async function uploadMultipart<T>(path: string, formData: FormData): Promise<T> {
  let resp: Response;
  try {
    resp = await fetch(path, {
      method: 'POST',
      body: formData,
      credentials: 'include'
    });
  } catch {
    throw new ApiError('无法连接 GSL5 服务端（上传连接中断），请确认服务端运行后重试', 0, 'NETWORK_ERROR');
  }
  if (resp.status === 401) {
    unauthorizedHandler?.();
    throw new ApiError('登录已失效', 401, 'UNAUTHORIZED');
  }
  const parsed = await resp.json();
  if (!resp.ok || parsed.ok === false) {
    throw new ApiError(parsed.error || '上传失败', resp.status, parsed.code || 'UPLOAD_ERROR');
  }
  return parsed.data as T;
}

export function buildWsUrl(path: string): string {
  const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${proto}//${window.location.host}${path}`;
}
