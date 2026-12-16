import type { Component } from 'vue';

export type DrawerMode = 'dock' | 'overlay' | 'expanded';

export interface ContextSnippet {
  id: string;
  shellId?: string;
  source: 'terminal' | 'cmd' | 'file' | 'workspace';
  label: string;
  content: string;
  path?: string;
}

export interface DrawerOpenPayload {
  snippet?: Omit<ContextSnippet, 'id'>;
  shellId?: string;
  prompt?: string;
  focusInput?: boolean;
}

export interface DrawerPanelDef {
  id: string;
  title: string;
  badge?: () => string | number | undefined;
  order?: number;
  component: Component;
}

export type WorkspaceAction =
  | {
      type: 'fill-terminal';
      command: string;
      shellId?: string;
    };

// ---- Harness Protocol Types (aligned 1:1 with backend 8 SSE events) ----

export interface RunStartPayload {
  runId: string;
  shellId: string;
  profile: string;
  model: string;
}

export interface LlmDeltaPayload {
  kind: 'text' | 'thinking';
  text: string;
}

export interface ToolConfirmPayload {
  callId: string;
  tool: string;
  source: 'native' | 'external-mcp';
  serverId?: string;
  args: Record<string, unknown>;
  risk: 'read' | 'write' | 'exec';
}

export interface ToolStartPayload {
  callId: string;
  tool: string;
  source: 'native' | 'external-mcp';
  serverId?: string;
  args: Record<string, unknown>;
}

export interface ToolOutputPayload {
  callId: string;
  chunk: string;
}

export interface ToolEndPayload {
  callId: string;
  ok: boolean;
  durationMs: number;
  summary: string;
  truncated: boolean;
  fullOutput?: string;
  error?: string;
}

export interface RunStatsPayload {
  step: number;
  maxSteps: number;
  promptTokens: number;
  completionTokens: number;
  cacheReadTokens?: number;
}

export interface RunEndPayload {
  status: 'done' | 'aborted' | 'error';
  error?: string;
}

export type HarnessSseEvent =
  | { type: 'run.start'; data: RunStartPayload }
  | { type: 'llm.delta'; data: LlmDeltaPayload }
  | { type: 'tool.confirm'; data: ToolConfirmPayload }
  | { type: 'tool.start'; data: ToolStartPayload }
  | { type: 'tool.output'; data: ToolOutputPayload }
  | { type: 'tool.end'; data: ToolEndPayload }
  | { type: 'run.stats'; data: RunStatsPayload }
  | { type: 'run.end'; data: RunEndPayload };

export interface HarnessProfileMeta {
  id: string;
  label: string;
  description: string;
  allowWriteExec: boolean;
  maxSteps: number;
}

export interface LlmModelConfig {
  id: string;
  name: string;
  protocol: 'openai' | 'anthropic';
  baseUrl: string;
  apiKey?: string;
  apiKeyMasked?: string;
  hasApiKey?: boolean;
  model: string;
  maxTokens: number;
  temperature: number;
  extraHeaders?: Record<string, string>;
  availableModels?: string[];
  enabled: boolean;
}

export interface RemoteModelItem {
  id: string;
  displayName: string;
  ownedBy?: string;
}

export interface ExternalMcpToolMeta {
  name: string;
  fullName: string;
  description: string;
  disabled: boolean;
}

export interface ExternalMcpServerConfig {
  id: string;
  name: string;
  listName?: string;
  enabled: boolean;
  transport: 'stdio' | 'http' | 'sse';
  command?: string;
  args?: string[];
  env?: Record<string, string>;
  url?: string;
  headers?: Record<string, string>;
  timeoutMs?: number;
  defaultPolicy?: 'auto' | 'confirm';
  disabledTools?: string[];
  toolPolicies?: Record<string, 'auto' | 'confirm'>;
}

export interface ExternalMcpClientSnapshot extends ExternalMcpServerConfig {
  listName: string;
  status: 'connected' | 'connecting' | 'disconnected' | 'error' | 'disabled';
  lastError: string;
  latencyMs: number;
  toolCount: number;
  tools: ExternalMcpToolMeta[];
}

export interface UnifiedToolItem {
  name: string;
  remoteName: string;
  source: 'native' | 'external-mcp';
  serverId: string;
  serverName: string;
  listName: string;
  risk: string;
  policy: 'auto' | 'confirm';
  description: string;
  enabled: boolean;
  toolDisabled?: boolean;
  serverEnabled: boolean;
}

export interface UnifiedToolCatalog {
  tools: UnifiedToolItem[];
  totalCount: number;
  activeCount: number;
  disabledNativeTools: string[];
}

export interface HarnessSkill {
  id: string;
  name: string;
  description: string;
  enabled: boolean;
  mode: 'always' | 'manual';
  tags: string[];
  content: string;
  builtIn?: boolean;
  updatedAt?: number;
}

export interface HarnessMetaResponse {
  profiles: HarnessProfileMeta[];
  defaultModelId: string;
  models: LlmModelConfig[];
  nativeTools: Array<{ name: string; source: string; risk: string; description: string }>;
  disabledNativeTools?: string[];
  mcpLists?: string[];
  mcpClients: ExternalMcpClientSnapshot[];
  skills?: HarnessSkill[];
  toolCatalog?: UnifiedToolCatalog;
  canManageConfig: boolean;
}

export interface HarnessSessionSummary {
  id: string;
  shellId: string;
  shellLabel: string;
  title: string;
  modelName: string;
  messageCount: number;
  createdAt: number;
  updatedAt: number;
}

export interface HarnessSessionRecord extends HarnessSessionSummary {
  stats?: {
    step: number;
    maxSteps: number;
    promptTokens: number;
    completionTokens: number;
    cacheReadTokens?: number;
  };
  timeline?: Array<Record<string, unknown>>;
}
