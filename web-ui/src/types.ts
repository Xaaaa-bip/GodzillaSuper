export interface UserInfo {
  username: string;
  role: string;
  ip?: string;
}

export interface ShellSummary {
  id: string;
  url: string;
  payload: string;
  cryption: string;
  proxyType: string;
  remark: string;
  createTime: string;
  groupId: string;
  location?: string;
  kind?: 'http' | 'db';
  directJdbc?: boolean;
  online: boolean;
  session?: {
    initialized: boolean;
    lastError?: string;
    lastAccessAt?: number;
    basics?: Record<string, unknown>;
  };
}

export interface ShellDetail {
  id?: string;
  url: string;
  password: string;
  secretKey: string;
  payload: string;
  cryption: string;
  encoding: string;
  headers: string;
  reqLeft: string;
  reqRight: string;
  connTimeout: number;
  readTimeout: number;
  proxyType: string;
  proxyHost: string;
  proxyPort: number;
  remark: string;
  note?: string;
  groupId: string;
  c2Profile: string;
  maxErrRetry?: number;
  onceBigFileDownloadByteNum?: number;
  onceBigFileUploadByteNum?: number;
  bigFileDownloadThreadNum?: number;
  mergeResponseCookie?: boolean;
  clientCertPath?: string;
  clientCertPassword?: string;
  directJdbc?: boolean;
  jdbcEnv?: Record<string, string>;
  online?: boolean;
}

export interface Capabilities {
  payloads: string[];
  cryptions: Record<string, string[]>;
  c2ProfilesByPayload: Record<string, string[]>;
  c2Profiles: string[];
  proxies: string[];
  encodings: string[];
  processors: string[];
  jspEscapeMethods: string[];
  defaultHeaders?: string;
  generator?: WebShellGeneratorCapabilities;
}

export interface GeneratorNamedOption {
  value: string;
  label: string;
  isC2?: boolean;
  suffixes?: string[];
}

export interface WebShellGeneratorCapabilities {
  runtimes: GeneratorNamedOption[];
  algorithmsByPayload: Record<string, GeneratorNamedOption[]>;
  c2TemplatesByPayload: Record<string, GeneratorNamedOption[]>;
  processorsBySuffix: Record<string, {
    obfuscations: GeneratorNamedOption[];
    encodings: GeneratorNamedOption[];
  }>;
  escapeMethods: GeneratorNamedOption[];
}

export interface FileEntry {
  name: string;
  path: string;
  isDirectory: boolean;
  isFile: boolean;
  size: number;
  lastModified: string;
  permission: string;
  canRead: boolean;
  canWrite: boolean;
  canExecute: boolean;
}

export interface DbConfig {
  configName: string;
  oldConfigName?: string;
  databaseType: string;
  databaseDrive: string;
  host: string;
  port: number;
  username: string;
  password: string;
  databaseCharset: string;
  currentDatabase: string;
  customDatabaseList?: string[];
  connectionString: string;
  oracleIsSid?: boolean;
  oracleServiceName?: string;
}

export interface NetstatResult {
  columns: string[];
  rows: string[][];
  os: string;
}

export interface PluginField {
  name: string;
  label: string;
  type: 'text' | 'textarea' | 'code' | 'select' | 'number' | 'boolean' | 'file_base64';
  defaultValue?: unknown;
  required?: boolean;
  options?: string[];
  placeholder?: string;
  language?: string;
}

export interface WebPluginMeta {
  id: string;
  name: string;
  category: string;
  description: string;
  supportedPayloads: string[];
  fields: PluginField[];
}

export interface DesktopPluginMeta {
  className: string;
  name: string;
  displayName: string;
}

export interface TunnelEntry {
  id: string;
  shellId: string;
  type: string;
  listenHost: string;
  listenPort: number;
  targetHost: string;
  targetPort: number;
  owner: string;
  startedAt: number;
  running: boolean;
}

export interface AsyncTask {
  id: string;
  type: string;
  owner: string;
  shellId: string;
  title: string;
  status: 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
  progress: number;
  message: string;
  error?: string;
  result?: unknown;
  createdAt: number;
  updatedAt: number;
}

export interface OperationLogEntry {
  id: number;
  time: string;
  source: string;
  action: string;
  detail: string;
  level: 'info' | 'ok' | 'warn' | 'err';
}

export interface UiEffectsConfig {
  colorScheme: 'light' | 'dark' | 'auto';
  auroraEnabled: boolean;
  translucent: boolean;
  fontSize: number;
  rowHeight: number;
  accent: string;
  tableBg: string;
  tableAlt: string;
  tableGrid: string;
  selectionBg: string;
  statusBg: string;
  statusFg: string;
  logBg: string;
  logFg: string;
  wallpaperUrl: string;
  wallpaperOpacity: number;
}

export const DEFAULT_UI_EFFECTS: UiEffectsConfig = {
  colorScheme: 'light',
  auroraEnabled: false,
  translucent: false,
  fontSize: 13,
  rowHeight: 28,
  accent: '#3b82f6',
  tableBg: '#ffffff',
  tableAlt: '#f8fafc',
  tableGrid: '#d4d4d8',
  selectionBg: '#3b82f6',
  statusBg: '#1e293b',
  statusFg: '#f8fafc',
  logBg: '#111317',
  logFg: '#e4e4e7',
  wallpaperUrl: '',
  wallpaperOpacity: 0.94
};

export interface McpToolParam {
  name: string;
  type: string;
  description: string;
  required: boolean;
  defaultValue?: string;
}

export interface McpToolItem {
  name: string;
  description: string;
  category: string;
  enabled: boolean;
  readOnlyAllowed: boolean;
  untrustedOutput: boolean;
  isPluginTool: boolean;
  supportedPayloads?: string[];
  params: McpToolParam[];
}

export interface McpStatusSnapshot {
  running: boolean;
  canManage?: boolean;
  bindHost: string;
  port: number;
  mode: string;
  localFileAccessEnabled: boolean;
  requireTlsProxyOnExternalBind: boolean;
  autoStart: boolean;
  tokenMasked: string;
  token?: string;
  preferredHost: string;
  preferredMcpUrl: string;
  preferredSseUrl: string;
  accessUrls: string[];
  totalTools: number;
  enabledTools: number;
  disabledTools: number;
  clientConfigs: Record<string, string>;
  metrics: Record<string, unknown>;
  recentLogs: string[];
}
