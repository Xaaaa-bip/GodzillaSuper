import { ApiError, apiRequest } from '../api/client';
import type {
  ContextSnippet,
  ExternalMcpClientSnapshot,
  ExternalMcpServerConfig,
  HarnessMetaResponse,
  HarnessSessionRecord,
  HarnessSessionSummary,
  HarnessSkill,
  HarnessSseEvent,
  LlmModelConfig,
  RemoteModelItem,
  UnifiedToolCatalog
} from './types';

export interface StartHarnessRunParams {
  prompt: string;
  shellId?: string;
  profile?: string;
  providerId?: string;
  model: string;
  modelName?: string;
  maxSteps?: number;
  activeTab?: string;
  currentDir?: string;
  history: Array<{ role: 'user' | 'assistant'; content: string }>;
  snippets?: Array<Pick<ContextSnippet, 'source' | 'label' | 'content' | 'path'>>;
  skillIds?: string[];
}

export async function fetchHarnessMeta(): Promise<HarnessMetaResponse> {
  return apiRequest<HarnessMetaResponse>('/api/harness/meta');
}

export async function saveLlmConfig(payload: {
  defaultModelId: string;
  models: LlmModelConfig[];
}): Promise<{ defaultModelId: string; models: LlmModelConfig[] }> {
  return apiRequest('/api/harness/llm-config', {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export async function testLlmConfig(model: LlmModelConfig): Promise<{
  ok: boolean;
  latencyMs: number;
  reply: string;
  model: string;
}> {
  return apiRequest('/api/harness/llm-config/test', {
    method: 'POST',
    body: JSON.stringify(model)
  });
}

export async function fetchRemoteModels(provider: Partial<LlmModelConfig>): Promise<{
  models: RemoteModelItem[];
  count: number;
}> {
  return apiRequest('/api/harness/llm-config/models', {
    method: 'POST',
    body: JSON.stringify(provider)
  });
}

export async function confirmToolCall(
  runId: string,
  payload: { callId: string; decision: 'allow' | 'deny'; editedArgs?: Record<string, unknown> }
): Promise<{ runId: string; callId: string; decision: string }> {
  return apiRequest(`/api/harness/runs/${encodeURIComponent(runId)}/confirm`, {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export async function abortHarnessRun(runId: string): Promise<{ runId: string; aborted: boolean }> {
  return apiRequest(`/api/harness/runs/${encodeURIComponent(runId)}/abort`, {
    method: 'POST'
  });
}

export async function listMcpClients(): Promise<ExternalMcpClientSnapshot[]> {
  return apiRequest<ExternalMcpClientSnapshot[]>('/api/harness/mcp-clients');
}

export async function createMcpClient(cfg: ExternalMcpServerConfig): Promise<ExternalMcpClientSnapshot> {
  return apiRequest<ExternalMcpClientSnapshot>('/api/harness/mcp-clients', {
    method: 'POST',
    body: JSON.stringify(cfg)
  });
}

export async function updateMcpClient(
  id: string,
  cfg: ExternalMcpServerConfig
): Promise<ExternalMcpClientSnapshot> {
  return apiRequest<ExternalMcpClientSnapshot>(`/api/harness/mcp-clients/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(cfg)
  });
}

export async function deleteMcpClient(id: string): Promise<{ deleted: boolean }> {
  return apiRequest(`/api/harness/mcp-clients/${encodeURIComponent(id)}`, {
    method: 'DELETE'
  });
}

export async function testMcpClient(id: string): Promise<ExternalMcpClientSnapshot> {
  return apiRequest<ExternalMcpClientSnapshot>(`/api/harness/mcp-clients/${encodeURIComponent(id)}/test`, {
    method: 'POST'
  });
}

export async function refreshMcpClient(id: string): Promise<ExternalMcpClientSnapshot> {
  return apiRequest<ExternalMcpClientSnapshot>(`/api/harness/mcp-clients/${encodeURIComponent(id)}/refresh`, {
    method: 'POST'
  });
}

export async function listMcpLists(): Promise<string[]> {
  return apiRequest<string[]>('/api/harness/mcp-lists');
}

export async function createMcpList(name: string): Promise<string[]> {
  return apiRequest<string[]>('/api/harness/mcp-lists', {
    method: 'POST',
    body: JSON.stringify({ name })
  });
}

export async function deleteMcpList(name: string): Promise<string[]> {
  return apiRequest<string[]>(`/api/harness/mcp-lists?name=${encodeURIComponent(name)}`, {
    method: 'DELETE'
  });
}

export async function batchToggleMcpClients(payload: {
  listName?: string;
  enabled: boolean;
}): Promise<{ changed: number; mcpClients: ExternalMcpClientSnapshot[]; mcpLists: string[] }> {
  return apiRequest('/api/harness/mcp-clients/batch-toggle', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export async function importMcpClients(payload: {
  json: string;
  listName?: string;
}): Promise<{ importedCount: number; mcpClients: ExternalMcpClientSnapshot[]; mcpLists: string[] }> {
  return apiRequest('/api/harness/mcp-clients/import', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

// ---- Unified Tool Catalog & Native Tool Toggles ----

export async function fetchUnifiedTools(): Promise<UnifiedToolCatalog> {
  return apiRequest<UnifiedToolCatalog>('/api/harness/tools');
}

export async function updateNativeTools(disabledTools: string[]): Promise<UnifiedToolCatalog> {
  return apiRequest<UnifiedToolCatalog>('/api/harness/tools/native', {
    method: 'PUT',
    body: JSON.stringify({ disabledTools })
  });
}

// ---- Skills Management CRUD & SKILL.md Import ----

export async function listHarnessSkills(): Promise<HarnessSkill[]> {
  return apiRequest<HarnessSkill[]>('/api/harness/skills');
}

export async function createHarnessSkill(
  payload: Partial<HarnessSkill> & { markdown?: string }
): Promise<HarnessSkill> {
  return apiRequest<HarnessSkill>('/api/harness/skills', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export async function updateHarnessSkill(id: string, payload: Partial<HarnessSkill>): Promise<HarnessSkill> {
  return apiRequest<HarnessSkill>(`/api/harness/skills/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export async function deleteHarnessSkill(id: string): Promise<{ deleted: boolean }> {
  return apiRequest(`/api/harness/skills/${encodeURIComponent(id)}`, {
    method: 'DELETE'
  });
}

// ---- Per-Shell Session History APIs ----

export async function listHarnessSessions(shellId?: string): Promise<HarnessSessionSummary[]> {
  const qs = shellId !== undefined ? `?shellId=${encodeURIComponent(shellId)}` : '';
  return apiRequest<HarnessSessionSummary[]>(`/api/harness/sessions${qs}`);
}

export async function getHarnessSession(sessionId: string): Promise<HarnessSessionRecord> {
  return apiRequest<HarnessSessionRecord>(`/api/harness/sessions/${encodeURIComponent(sessionId)}`);
}

export async function saveHarnessSession(
  sessionId: string,
  payload: Partial<HarnessSessionRecord>
): Promise<HarnessSessionSummary> {
  return apiRequest<HarnessSessionSummary>(`/api/harness/sessions/${encodeURIComponent(sessionId)}`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export async function deleteHarnessSession(sessionId: string): Promise<{ deleted: boolean }> {
  return apiRequest(`/api/harness/sessions/${encodeURIComponent(sessionId)}`, {
    method: 'DELETE'
  });
}

/**
 * Streams POST /api/harness/runs SSE events cleanly over Fetch ReadableStream.
 */
export async function streamHarnessRun(
  params: StartHarnessRunParams,
  onEvent: (event: HarnessSseEvent) => void,
  signal?: AbortSignal
): Promise<void> {
  const resp = await fetch('/api/harness/runs', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream'
    },
    credentials: 'include',
    body: JSON.stringify(params),
    signal
  });

  if (!resp.ok) {
    const raw = await resp.text();
    let msg = `HTTP ${resp.status}`;
    let code = 'HTTP_ERROR';
    try {
      const parsed = JSON.parse(raw) as { error?: string; code?: string };
      if (parsed.error) msg = parsed.error;
      if (parsed.code) code = parsed.code;
    } catch {
      if (raw.trim()) msg = raw.trim().slice(0, 240);
    }
    throw new ApiError(msg, resp.status, code);
  }

  if (!resp.body) {
    throw new ApiError('SSE 响应体为空', resp.status, 'EMPTY_STREAM');
  }

  const reader = resp.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';

  const flushFrame = (frame: string) => {
    const lines = frame.split('\n');
    let eventName = 'message';
    const dataLines: string[] = [];
    for (const rawLine of lines) {
      if (!rawLine || rawLine.startsWith(':')) continue;
      if (rawLine.startsWith('event:')) {
        eventName = rawLine.slice(6).trim();
      } else if (rawLine.startsWith('data:')) {
        dataLines.push(rawLine.slice(5).trimStart());
      }
    }
    if (dataLines.length === 0) return;
    const rawJson = dataLines.join('\n');
    try {
      const parsed = JSON.parse(rawJson);
      onEvent({ type: eventName, data: parsed } as HarnessSseEvent);
    } catch {
      // ignore malformed SSE frame
    }
  };

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
      let sepIdx = buffer.indexOf('\n\n');
      while (sepIdx >= 0) {
        const frame = buffer.slice(0, sepIdx);
        buffer = buffer.slice(sepIdx + 2);
        if (frame.trim()) flushFrame(frame);
        sepIdx = buffer.indexOf('\n\n');
      }
    }
    const tail = (buffer + decoder.decode()).trim();
    if (tail) flushFrame(tail);
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // ignore
    }
  }
}
