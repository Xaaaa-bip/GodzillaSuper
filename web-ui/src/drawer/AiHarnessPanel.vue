<template>
  <section class="ah-root" aria-label="AI 助手面板">
    <!-- Dedicated Slide-Over Provider & Model Settings View -->
    <ProviderSettingsView
      v-if="showSettings"
      :providers="providers"
      :active-provider-id="selectedProviderId"
      :can-manage="canManageConfig"
      @close="showSettings = false"
      @saved="onProviderSaved"
    />

    <!-- Main Chat & Tool Timeline View -->
    <template v-else>
      <!-- Ultra-Clean Single-Line Target Shell Dropdown Strip -->
      <div class="ah-topbar">
        <div class="ah-target-pill">
          <span class="ah-dot" :class="{ online: boundShell?.online, pinned: isPinned && Boolean(boundShellId) }" />
          <select
            :value="targetSelectValue"
            class="ah-shell-sel"
            :class="{ bound: Boolean(boundShellId) }"
            :title="boundShellTitle"
            aria-label="选择或自动跟随目标 Shell"
            @mousedown="refreshShellList(false)"
            @focus="refreshShellList(false)"
            @change="onTargetSelectChange"
          >
            <option value="__auto__">
              {{
                activeWorkspaceShell
                  ? `自动跟随 · ${shellOptionLabel(activeWorkspaceShell)}`
                  : availableShells.length > 0
                    ? `选择目标 Shell（共 ${availableShells.length} 个）· 通用会话`
                    : '未绑定目标 · 通用会话（暂无 Shell）'
              }}
            </option>
            <option v-if="activeWorkspaceShell || isPinned" value="">不绑定目标 · 通用会话</option>
            <optgroup v-if="availableShells.length > 0" :label="`全部 Shell 目标 (${availableShells.length})`">
              <option v-for="s in availableShells" :key="s.id" :value="s.id">
                {{ shellOptionLabel(s) }}
              </option>
            </optgroup>
          </select>
        </div>

        <div class="ah-topbar-acts">
          <button
            type="button"
            class="ah-ico-btn"
            :class="{ active: isPinned && Boolean(boundShellId) }"
            :aria-pressed="isPinned && Boolean(boundShellId)"
            :title="isPinned ? '已手动选定目标，点击恢复自动跟随标签页' : '锁定当前目标，切换标签页时保持不变'"
            @click="togglePin"
          >
            <DrawerIcons name="pin" :size="13" />
          </button>
          <button
            type="button"
            class="ah-ico-btn"
            :class="{ active: historyOpen }"
            title="历史对话记录（按目标 Shell 自动保存）"
            aria-label="历史对话记录"
            @click.stop="toggleHistoryPopover"
          >
            <DrawerIcons name="history" :size="14" />
          </button>
          <button
            type="button"
            class="ah-ico-btn"
            :disabled="running || timeline.length === 0"
            title="新建对话（当前记录已自动保存至历史）"
            aria-label="新建对话"
            @click="startNewConversation"
          >
            <DrawerIcons name="plus" :size="14" />
          </button>
          <button
            type="button"
            class="ah-ico-btn"
            title="模型提供商与 API 同步配置"
            aria-label="模型提供商配置"
            @click="showSettings = true; historyOpen = false"
          >
            <DrawerIcons name="sliders" :size="14" />
          </button>
        </div>

        <!-- Per-Shell History Popover -->
        <div v-if="historyOpen" class="ah-hist-popover" @click.stop>
          <div class="ah-hist-head">
            <div class="ah-hist-tabs">
              <button
                type="button"
                class="ah-hist-tab"
                :class="{ active: historyScope === 'current' }"
                @click="historyScope = 'current'"
              >
                当前目标 ({{ currentShellSessions.length }})
              </button>
              <button
                type="button"
                class="ah-hist-tab"
                :class="{ active: historyScope === 'all' }"
                @click="historyScope = 'all'"
              >
                全部 ({{ allSessions.length }})
              </button>
            </div>
            <button
              type="button"
              class="ah-ico-btn"
              title="刷新历史列表"
              @click="loadSessionIndex"
            >
              <DrawerIcons name="refresh" :size="12" />
            </button>
          </div>

          <div class="ah-hist-list">
            <div
              v-for="s in visibleHistorySessions"
              :key="s.id"
              class="ah-hist-row"
              :class="{ active: s.id === currentSessionId }"
              @click="openHistorySession(s)"
            >
              <div class="ah-hist-main">
                <div class="ah-hist-title truncate">{{ s.title || '新对话' }}</div>
                <div class="ah-hist-meta mono">
                  <span v-if="historyScope === 'all'" class="ah-hist-target truncate">
                    {{ s.shellLabel || (s.shellId ? s.shellId.slice(0, 8) : '通用会话') }}
                  </span>
                  <span>{{ s.messageCount }} 条</span>
                  <span>· {{ formatRelativeTime(s.updatedAt) }}</span>
                </div>
              </div>
              <button
                type="button"
                class="ah-hist-del"
                title="删除此条历史"
                aria-label="删除历史"
                @click.stop="removeHistorySession(s)"
              >
                <DrawerIcons name="trash" :size="12" />
              </button>
            </div>
            <div v-if="visibleHistorySessions.length === 0" class="ah-hist-empty">
              {{ historyScope === 'current' ? '当前目标暂无保存的对话历史' : '暂无保存的对话历史' }}
            </div>
          </div>
        </div>
      </div>

      <!-- Stream Timeline -->
      <div ref="timelineRef" class="ah-timeline" @scroll="onTimelineScroll" @click="modelPopoverOpen = false; historyOpen = false">
        <!-- Messages, Tool Pills, Confirm Gates -->
        <template v-for="item in timeline" :key="item.id">
          <!-- User Turn -->
          <div v-if="item.kind === 'user'" class="ah-turn-user">
            <div class="ah-user-bubble">
              <div v-if="item.snippets && item.snippets.length > 0" class="ah-user-chips">
                <span v-for="sn in item.snippets" :key="sn.id" class="ah-snip-pill mono" :title="sn.content.slice(0, 320)">
                  <DrawerIcons name="clip" :size="11" />
                  <span class="truncate">{{ sn.label }}</span>
                </span>
              </div>
              <div class="ah-user-body">{{ item.text }}</div>
            </div>
          </div>

          <!-- Assistant Turn -->
          <article v-else-if="item.kind === 'assistant'" class="ah-turn-ai">
            <details v-if="item.thinking" class="ah-think-box">
              <summary class="ah-think-sum">
                <DrawerIcons name="spark" :size="12" />
                <span>思考过程</span>
                <span class="ah-think-len mono">{{ item.thinking.length }} 字</span>
              </summary>
              <pre class="ah-think-pre mono">{{ item.thinking }}</pre>
            </details>

            <div v-if="item.text" class="ah-ai-prose">
              <MarkdownRenderer :content="item.text" @fill-terminal="fillInTerminal" />
              <span v-if="running && isLastAssistant(item.id)" class="ah-caret" aria-hidden="true" />
            </div>
          </article>

          <!-- Compact Expandable Tool Card -->
          <details
            v-else-if="item.kind === 'tool'"
            class="ah-tool"
            :class="[
              item.source === 'external-mcp' ? 'is-mcp' : 'is-native',
              item.status === 'running' ? 'is-running' : item.ok ? 'is-ok' : 'is-err'
            ]"
          >
            <summary class="ah-tool-head">
              <span class="ah-tool-badge mono" :class="item.source === 'external-mcp' ? 'mcp' : 'native'">
                {{ item.source === 'external-mcp' ? `MCP:${item.serverId || 'ext'}` : 'Native' }}
              </span>
              <span class="ah-tool-name mono">{{ shortToolDisplay(item.tool, item.serverId) }}</span>
              <span v-if="toolArgPreview(item.tool, item.args)" class="ah-tool-arg mono truncate">
                {{ toolArgPreview(item.tool, item.args) }}
              </span>
              <span class="ah-tool-stat mono">
                <template v-if="item.status === 'running'">运行中…</template>
                <template v-else-if="item.ok">
                  <DrawerIcons name="check" :size="12" /> {{ item.durationMs }}ms
                </template>
                <template v-else>失败</template>
              </span>
            </summary>

            <div class="ah-tool-body">
              <div class="ah-tool-bar">
                <span class="mono ah-tool-id">{{ item.tool }}</span>
                <div class="ah-tool-btns">
                  <button
                    v-if="extractToolCommand(item.tool, item.args)"
                    type="button"
                    class="ah-mini-btn accent"
                    title="填入当前终端输入框（不自动执行）"
                    @click="fillInTerminal(extractToolCommand(item.tool, item.args))"
                  >
                    <DrawerIcons name="terminal" :size="11" />
                    <span>填入终端</span>
                  </button>
                  <button
                    v-if="item.output || item.fullOutput"
                    type="button"
                    class="ah-mini-btn"
                    @click="copyText(item.showFull && item.fullOutput ? item.fullOutput : item.output)"
                  >
                    <DrawerIcons name="copy" :size="11" />
                    <span>复制</span>
                  </button>
                </div>
              </div>

              <div v-if="Object.keys(item.args || {}).length > 0" class="ah-tool-block">
                <div class="ah-block-lbl">请求参数</div>
                <pre class="ah-pre mono">{{ formatJson(item.args) }}</pre>
              </div>

              <div class="ah-tool-block">
                <div class="ah-block-lbl">
                  <span>返回结果</span>
                  <span v-if="item.truncated" class="ah-trunc-hint">
                    已截断至 16KB 给模型 ·
                    <button type="button" class="ah-link" @click="item.showFull = !item.showFull">
                      {{ item.showFull ? '收起原文' : '展开完整原文' }}
                    </button>
                  </span>
                </div>
                <pre class="ah-pre ah-pre-out mono">{{
                  item.showFull && item.fullOutput
                    ? item.fullOutput
                    : item.output || item.summary || (item.status === 'running' ? '等待目标响应...' : '(无输出)')
                }}</pre>
              </div>
            </div>
          </details>

          <!-- Inline Approval Gate -->
          <div
            v-else-if="item.kind === 'confirm'"
            class="ah-gate"
            :class="`st-${item.state}`"
            role="alert"
          >
            <div class="ah-gate-head">
              <DrawerIcons name="shield" :size="14" class="ah-gate-ico" />
              <span class="ah-gate-title">
                <template v-if="item.state === 'pending'">操作确认</template>
                <template v-else-if="item.state === 'allowed'">已批准执行</template>
                <template v-else-if="item.state === 'handoff'">已填入终端</template>
                <template v-else>已拒绝</template>
              </span>
              <span class="ah-tool-badge mono" :class="item.source === 'external-mcp' ? 'mcp' : 'native'">
                {{ item.source === 'external-mcp' ? `MCP:${item.serverId || 'ext'}` : 'Native' }}
              </span>
              <span class="mono ah-gate-tool truncate">{{ shortToolDisplay(item.tool, item.serverId) }}</span>
              <span class="ah-risk mono" :class="`r-${item.risk}`">{{ item.risk.toUpperCase() }}</span>
            </div>

            <template v-if="item.state === 'pending'">
              <div v-if="!item.editing" class="ah-gate-preview mono">
                <template v-if="item.tool === 'shell_exec' && item.args.command">
                  $ {{ String(item.args.command) }}
                </template>
                <template v-else-if="item.tool === 'file_write'">
                  write {{ String(item.args.path || '') }} ({{ String(item.args.content || '').length }} chars)
                </template>
                <template v-else-if="item.tool === 'db_query'">
                  [{{ String(item.args.configName || '') }}] {{ String(item.args.sql || '') }}
                </template>
                <template v-else>
                  {{ formatJson(item.args) }}
                </template>
              </div>

              <div v-else class="ah-gate-edit">
                <label v-if="item.tool === 'shell_exec'">
                  <span>修改命令</span>
                  <input v-model="item.editCommand" type="text" class="mono" spellcheck="false" />
                </label>
                <label v-else>
                  <span>修改 JSON 参数</span>
                  <textarea v-model="item.editJson" rows="4" class="mono" spellcheck="false" />
                </label>
                <div v-if="item.editError" class="ah-gate-err">{{ item.editError }}</div>
              </div>

              <div class="ah-gate-acts">
                <button
                  type="button"
                  class="ah-gbtn primary"
                  :disabled="item.submitting"
                  @click="resolveConfirm(item, 'allow')"
                >
                  <DrawerIcons name="check" :size="12" />
                  <span>{{ item.editing ? '保存并批准' : '批准执行' }}</span>
                </button>
                <button
                  type="button"
                  class="ah-gbtn"
                  :disabled="item.submitting"
                  @click="toggleConfirmEdit(item)"
                >
                  {{ item.editing ? '取消' : '编辑参数' }}
                </button>
                <button
                  v-if="extractToolCommand(item.tool, item.args) || item.tool === 'shell_exec'"
                  type="button"
                  class="ah-gbtn"
                  :disabled="item.submitting"
                  title="仅填入当前终端输入框，由你手动复核运行"
                  @click="handoffConfirmToTerminal(item)"
                >
                  <DrawerIcons name="terminal" :size="12" />
                  <span>仅填入终端</span>
                </button>
                <button
                  type="button"
                  class="ah-gbtn danger"
                  :disabled="item.submitting"
                  @click="resolveConfirm(item, 'deny')"
                >
                  拒绝
                </button>
              </div>
            </template>
          </div>

          <!-- Status Notice -->
          <div v-else-if="item.kind === 'notice'" class="ah-notice" :class="item.level" role="status">
            <DrawerIcons v-if="item.level === 'error'" name="alert" :size="13" />
            <span>{{ item.text }}</span>
          </div>
        </template>

        <!-- Thinking / Waiting Indicator before first delta -->
        <div v-if="running && !hasActiveAssistantTurn" class="ah-thinking-pulse">
          <span class="ah-pulse-dot" />
          <span class="ah-pulse-dot" />
          <span class="ah-pulse-dot" />
          <span>模型正在思考与调度工具…</span>
        </div>
      </div>

      <div class="visually-hidden" aria-live="polite">{{ liveAnnouncement }}</div>

      <!-- Unified Floating Composer Card -->
      <div class="ah-composer-shell">
        <!-- Searchable Model Picker Popover (upward) -->
        <div v-if="modelPopoverOpen" class="ah-model-popover" @click.stop>
          <div class="ah-mp-head">
            <div class="ah-mp-search">
              <DrawerIcons name="search" :size="13" />
              <input
                ref="modelSearchRef"
                v-model="modelPopoverQuery"
                type="text"
                placeholder="搜索模型..."
              />
            </div>
            <button
              type="button"
              class="ah-ico-btn"
              :disabled="syncingModels"
              title="从当前提供商 API 刷新模型列表"
              @click="quickRefreshModels"
            >
              <DrawerIcons name="refresh" :size="13" :class="{ spin: syncingModels }" />
            </button>
          </div>

          <div v-if="providers.length > 1" class="ah-mp-providers">
            <button
              v-for="p in providers"
              :key="p.id"
              type="button"
              class="ah-mp-pchip"
              :class="{ active: p.id === selectedProviderId }"
              @click="switchProvider(p.id)"
            >
              {{ p.name || p.id }}
            </button>
          </div>

          <div class="ah-mp-list" role="listbox" aria-label="切换模型">
            <button
              v-for="mid in popoverModels"
              :key="mid"
              type="button"
              role="option"
              class="ah-mp-item"
              :class="{ selected: activeModelName === mid }"
              :aria-selected="activeModelName === mid"
              @click="chooseModelFromPopover(mid)"
            >
              <span class="mono truncate">{{ mid }}</span>
              <DrawerIcons v-if="activeModelName === mid" name="check" :size="12" />
            </button>
            <div v-if="popoverModels.length === 0" class="ah-mp-empty">
              暂无已同步模型，请点击下方配置并拉取
            </div>
          </div>

          <div class="ah-mp-foot">
            <button type="button" class="ah-mp-manage" @click="modelPopoverOpen = false; showSettings = true">
              <DrawerIcons name="sliders" :size="12" />
              <span>管理提供商 / API 同步模型</span>
            </button>
          </div>
        </div>

        <!-- Slash Skill Autocomplete Popup -->
        <div v-if="slashSkillHints.length > 0 && !running" class="ah-skill-popover" role="listbox" aria-label="快捷调用 Skill">
          <div class="ah-skp-head">
            <span>输入 /skill-id 快捷挂载技能</span>
            <span class="mono">点击填入</span>
          </div>
          <div class="ah-skp-list">
            <button
              v-for="sk in slashSkillHints"
              :key="sk.id"
              type="button"
              class="ah-skp-item"
              @click="pickSlashSkill(sk)"
            >
              <span class="mono ah-skp-slash">/{{ sk.id }}</span>
              <span class="ah-skp-name truncate">{{ sk.name }}</span>
              <span class="ah-skp-tag">{{ sk.mode === 'always' ? '常驻' : '按需' }}</span>
            </button>
          </div>
        </div>

        <!-- Skill Picker Popover -->
        <div v-if="skillPopoverOpen" class="ah-skill-popover" role="dialog" aria-label="选择本次对话激活的 Skill">
          <div class="ah-skp-head">
            <span>挂载 Skill 技能</span>
            <button type="button" class="ah-skp-link" @click="openSkillsPanel">管理技能</button>
          </div>

          <div class="ah-skp-list">
            <div v-if="enabledSkills.length === 0" class="ah-mp-empty">
              暂无已启用的 Skill，可点击右上角“管理技能”开启或导入 SKILL.md
            </div>
            <button
              v-for="sk in enabledSkills"
              :key="sk.id"
              type="button"
              class="ah-skp-item"
              :class="{ active: sk.mode === 'always' || drawerActivity.selectedRunSkillIds.includes(sk.id) }"
              :disabled="sk.mode === 'always'"
              @click="toggleRunSkill(sk.id)"
            >
              <DrawerIcons
                :name="sk.mode === 'always' || drawerActivity.selectedRunSkillIds.includes(sk.id) ? 'check' : 'book'"
                :size="12"
              />
              <div class="ah-skp-col">
                <div class="ah-skp-row">
                  <span class="ah-skp-name truncate">{{ sk.name }}</span>
                  <span class="mono ah-skp-slash">/{{ sk.id }}</span>
                </div>
                <div v-if="sk.description" class="ah-skp-desc truncate">{{ sk.description }}</div>
              </div>
              <span class="ah-skp-tag" :class="sk.mode">{{ sk.mode === 'always' ? '常驻' : '按需' }}</span>
            </button>
          </div>
        </div>

        <!-- Main Composer Card -->
        <form ref="composerFormRef" class="ah-composer-card" @submit.prevent="onSubmit">
          <!-- Attached Context & Active Skill Chips inside top of composer -->
          <div
            v-if="pendingSnippets.length > 0 || selectedRunSkills.length > 0 || alwaysSkills.length > 0"
            class="ah-attached-row"
          >
            <span
              v-for="sk in alwaysSkills"
              :key="`always-${sk.id}`"
              class="ah-skill-pill always mono"
              :title="`常驻 Skill：${sk.name} — ${sk.description || ''}`"
              @click="toggleSkillPopover"
            >
              <DrawerIcons name="book" :size="11" />
              <span class="truncate">/{{ sk.id }}</span>
            </span>
            <span
              v-for="sk in selectedRunSkills"
              :key="`sel-${sk.id}`"
              class="ah-skill-pill mono"
              :title="`本次对话挂载 Skill：${sk.name} — ${sk.description || ''}`"
            >
              <DrawerIcons name="book" :size="11" />
              <span class="truncate">/{{ sk.id }}</span>
              <button type="button" class="ah-pill-x" aria-label="移除 Skill" @click="toggleRunSkill(sk.id)">
                <DrawerIcons name="close" :size="11" />
              </button>
            </span>
            <span v-for="sn in pendingSnippets" :key="sn.id" class="ah-attach-pill mono" :title="sn.content.slice(0, 360)">
              <DrawerIcons name="clip" :size="11" />
              <span class="truncate">{{ sn.label }}</span>
              <button type="button" class="ah-pill-x" aria-label="移除片段" @click="removeContextSnippet(sn.id)">
                <DrawerIcons name="close" :size="11" />
              </button>
            </span>
          </div>

          <label for="ah-composer-input" class="visually-hidden">向 AI 助手发送指令</label>
          <textarea
            id="ah-composer-input"
            ref="inputRef"
            v-model="promptInput"
            rows="2"
            class="ah-textarea"
            :disabled="running"
            placeholder="输入问题或 /skill-id 调用技能，Enter 发送 · Shift+Enter 换行..."
            @keydown="onComposerKeydown"
          />

          <div class="ah-composer-bar">
            <div class="ah-bar-left">
              <!-- Embedded Model Switcher Pill -->
              <button
                type="button"
                class="ah-model-pill"
                :class="{ unconfigured: !activeProviderReady }"
                title="切换模型（支持 API 自动同步）"
                @click.stop="toggleModelPopover"
              >
                <DrawerIcons name="cpu" :size="12" />
                <span class="mono truncate ah-model-pill-txt">{{ activeModelDisplay }}</span>
                <DrawerIcons name="chevron-down" :size="11" />
              </button>

              <!-- Skills Quick-Picker Button -->
              <button
                type="button"
                class="ah-mini-pill"
                :class="{ active: skillPopoverOpen || activeSkillBadgeCount > 0 }"
                title="挂载或查看当前对话激活的 Skill 技能"
                aria-label="选择 Skill 技能"
                @click.stop="toggleSkillPopover"
              >
                <DrawerIcons name="book" :size="12" />
                <span class="mono">{{ activeSkillBadgeCount > 0 ? activeSkillBadgeCount : 'Skill' }}</span>
              </button>

              <!-- Active External MCP Tools Count Pill (jumps to MCP / Tools Manager) -->
              <button
                type="button"
                class="ah-mini-pill"
                title="按 MCP 列表查看和管理当前启用的外接 MCP 工具"
                aria-label="查看外接 MCP 工具"
                @click="openToolsPanel"
              >
                <DrawerIcons name="wrench" :size="12" />
                <span class="mono">{{ drawerActivity.activeToolCount }}</span>
              </button>

              <!-- Attach Terminal Selection Button -->
              <button
                type="button"
                class="ah-ico-btn"
                title="附带当前终端选区或页面选中文本"
                aria-label="附带终端选中"
                @click="attachTerminalSelection"
              >
                <DrawerIcons name="clip" :size="14" />
              </button>
            </div>

            <div class="ah-bar-right">
              <span v-if="totalTokens > 0" class="ah-stat-pill mono" :title="tokenStatTooltip">
                {{ formatTokens(totalTokens) }} tok
              </span>

              <button
                v-if="running"
                type="button"
                class="ah-action-btn stop"
                title="停止当前运行 (AbortSignal)"
                aria-label="停止运行"
                @click="onAbort"
              >
                <DrawerIcons name="stop" :size="14" />
              </button>
              <button
                v-else
                type="submit"
                class="ah-action-btn send"
                :disabled="!promptInput.trim()"
                title="发送 (Enter)"
                aria-label="发送"
              >
                <DrawerIcons name="send" :size="14" />
              </button>
            </div>
          </div>
        </form>
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { apiRequest } from '../api/client';
import type { ShellSummary } from '../types';
import DrawerIcons from './DrawerIcons.vue';
import MarkdownRenderer from './MarkdownRenderer.vue';
import ProviderSettingsView from './ProviderSettingsView.vue';
import {
  abortHarnessRun,
  confirmToolCall,
  deleteHarnessSession,
  fetchHarnessMeta,
  fetchRemoteModels,
  getHarnessSession,
  listHarnessSessions,
  saveHarnessSession,
  saveLlmConfig,
  streamHarnessRun
} from './harnessApi';
import type {
  ContextSnippet,
  HarnessSessionSummary,
  HarnessSkill,
  HarnessSseEvent,
  LlmModelConfig
} from './types';
import { useRightDrawer } from './useRightDrawer';
import {
  activeWorkspaceShell,
  clearContextSnippets,
  composerFocusTick,
  dispatchWorkspaceAction,
  drawerActivity,
  pendingSnippets,
  pullWorkspaceSelection,
  removeContextSnippet,
  setActiveToolCount,
  setMcpClientSnapshots,
  setSkillSnapshots,
  toggleRunSkill,
  workspaceContext
} from './workspaceActionBus';

type TimelineItem =
  | { id: string; kind: 'user'; text: string; snippets?: ContextSnippet[] }
  | { id: string; kind: 'assistant'; text: string; thinking: string; model?: string }
  | {
      id: string;
      kind: 'tool';
      callId: string;
      tool: string;
      source: 'native' | 'external-mcp';
      serverId?: string;
      args: Record<string, unknown>;
      status: 'running' | 'done';
      ok: boolean;
      durationMs: number;
      summary: string;
      output: string;
      truncated: boolean;
      fullOutput?: string;
      showFull: boolean;
    }
  | {
      id: string;
      kind: 'confirm';
      runId: string;
      callId: string;
      tool: string;
      source: 'native' | 'external-mcp';
      serverId?: string;
      args: Record<string, unknown>;
      risk: 'read' | 'write' | 'exec';
      state: 'pending' | 'allowed' | 'denied' | 'handoff';
      editing: boolean;
      editCommand: string;
      editJson: string;
      editError: string;
      submitting: boolean;
    }
  | { id: string; kind: 'notice'; level: 'info' | 'warn' | 'error'; text: string };

const drawer = useRightDrawer();

const providers = ref<LlmModelConfig[]>([]);
const canManageConfig = ref(true);
const selectedProviderId = ref('');
const activeModelName = ref('');
const showSettings = ref(false);

const modelPopoverOpen = ref(false);
const modelPopoverQuery = ref('');
const syncingModels = ref(false);
const modelSearchRef = ref<HTMLInputElement | null>(null);
const skillPopoverOpen = ref(false);

const enabledSkills = computed<HarnessSkill[]>(() => drawerActivity.skills.filter((s) => s.enabled));
const alwaysSkills = computed<HarnessSkill[]>(() => enabledSkills.value.filter((s) => s.mode === 'always'));
const selectedRunSkills = computed<HarnessSkill[]>(() =>
  drawerActivity.selectedRunSkillIds
    .map((id) => enabledSkills.value.find((s) => s.id === id && s.mode !== 'always'))
    .filter((x): x is HarnessSkill => Boolean(x))
);
const activeSkillBadgeCount = computed(() => alwaysSkills.value.length + selectedRunSkills.value.length);

const slashSkillHints = computed<HarnessSkill[]>(() => {
  const raw = promptInput.value;
  if (!raw.startsWith('/')) return [];
  if (/\s/.test(raw)) return [];
  const token = raw.slice(1).toLowerCase();
  if (token === 'clear') return [];
  return enabledSkills.value
    .filter((s) => !token || s.id.toLowerCase().includes(token) || s.name.toLowerCase().includes(token))
    .slice(0, 8);
});

const isPinned = ref(false);
const pinnedShellId = ref('');

const timeline = ref<TimelineItem[]>([]);
const promptInput = ref('');
const running = ref(false);
const activeRunId = ref('');
const stats = reactive({ step: 0, maxSteps: 0, promptTokens: 0, completionTokens: 0, cacheReadTokens: 0 });
const lastRunStats = reactive({ promptTokens: 0, completionTokens: 0, cacheReadTokens: 0 });
let runBasePromptTokens = 0;
let runBaseCompletionTokens = 0;
let runBaseCacheReadTokens = 0;
const liveAnnouncement = ref('');

const LAST_SESSION_STORAGE_KEY = 'gsl5_harness_last_sessions_v1';
const HARNESS_PREFS_STORAGE_KEY = 'gsl5_harness_prefs_v1';

interface SavedHarnessPrefs {
  providerId?: string;
  modelName?: string;
  isPinned?: boolean;
  pinnedShellId?: string;
  lastActiveSessionId?: string;
}

function readHarnessPrefs(): SavedHarnessPrefs {
  try {
    const raw = localStorage.getItem(HARNESS_PREFS_STORAGE_KEY);
    return raw ? (JSON.parse(raw) as SavedHarnessPrefs) : {};
  } catch {
    return {};
  }
}

function patchHarnessPrefs(patch: Partial<SavedHarnessPrefs>) {
  try {
    const cur = readHarnessPrefs();
    localStorage.setItem(HARNESS_PREFS_STORAGE_KEY, JSON.stringify({ ...cur, ...patch }));
  } catch {
    // ignore storage quota errors
  }
}

const initialPrefs = readHarnessPrefs();
if (initialPrefs.providerId) selectedProviderId.value = initialPrefs.providerId;
if (initialPrefs.modelName) activeModelName.value = initialPrefs.modelName;
if (typeof initialPrefs.isPinned === 'boolean') isPinned.value = initialPrefs.isPinned;
if (typeof initialPrefs.pinnedShellId === 'string') pinnedShellId.value = initialPrefs.pinnedShellId;

const currentSessionId = ref<string>(createSessionId());
const historyOpen = ref(false);
const historyScope = ref<'current' | 'all'>('current');
const allSessions = ref<HarnessSessionSummary[]>([]);
let suppressShellSwitchLoad = false;

function createSessionId(): string {
  return `sess_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 8)}`;
}

function readLastSessionMap(): Record<string, string> {
  try {
    const raw = localStorage.getItem(LAST_SESSION_STORAGE_KEY);
    return raw ? (JSON.parse(raw) as Record<string, string>) : {};
  } catch {
    return {};
  }
}

function writeLastSessionForShell(shellId: string, sessionId: string) {
  try {
    const map = readLastSessionMap();
    const key = shellId || '__general__';
    if (sessionId) map[key] = sessionId;
    else delete map[key];
    localStorage.setItem(LAST_SESSION_STORAGE_KEY, JSON.stringify(map));
  } catch {
    // ignore
  }
}

const currentShellSessions = computed(() => {
  const sid = boundShellId.value || '';
  return allSessions.value.filter((s) => (s.shellId || '') === sid);
});

const visibleHistorySessions = computed(() =>
  historyScope.value === 'current' ? currentShellSessions.value : allSessions.value
);

const timelineRef = ref<HTMLElement | null>(null);
const inputRef = ref<HTMLTextAreaElement | null>(null);
const composerFormRef = ref<HTMLFormElement | null>(null);

let streamAbortCtrl: AbortController | null = null;
let userScrolledUp = false;
let currentAssistantItem: Extract<TimelineItem, { kind: 'assistant' }> | null = null;
let idSeq = 1;

function nextItemId(pfx: string): string {
  return `${pfx}_${Date.now().toString(36)}_${idSeq++}`;
}

const activeProvider = computed<LlmModelConfig | null>(() =>
  providers.value.find((p) => p.id === selectedProviderId.value) || providers.value[0] || null
);

const activeProviderReady = computed(() => {
  const p = activeProvider.value;
  if (!p) return false;
  const isLocal = p.baseUrl?.includes('127.0.0.1') || p.baseUrl?.includes('localhost');
  return Boolean((p.hasApiKey || isLocal) && (activeModelName.value || p.model));
});

const activeModelDisplay = computed(() => {
  const name = activeModelName.value || activeProvider.value?.model || '';
  if (!name) return '选择模型';
  return name.length > 26 ? `${name.slice(0, 24)}…` : name;
});

const popoverModels = computed<string[]>(() => {
  const p = activeProvider.value;
  const list = new Set<string>();
  if (activeModelName.value) list.add(activeModelName.value);
  if (p?.model) list.add(p.model);
  for (const m of p?.availableModels || []) {
    if (m) list.add(m);
  }
  const arr = Array.from(list);
  const q = modelPopoverQuery.value.trim().toLowerCase();
  if (!q) return arr.slice(0, 80);
  return arr.filter((m) => m.toLowerCase().includes(q)).slice(0, 80);
});

const fetchedShells = ref<ShellSummary[]>([]);
let lastShellFetchAt = 0;

const availableShells = computed<ShellSummary[]>(() => {
  const byId = new Map<string, ShellSummary>();
  for (const s of fetchedShells.value) {
    if (s?.id) byId.set(s.id, s);
  }
  for (const s of workspaceContext.allShells) {
    if (s?.id) byId.set(s.id, s);
  }
  return Array.from(byId.values());
});

const boundShellId = computed(() => (isPinned.value ? pinnedShellId.value : activeWorkspaceShell.value?.id || ''));

const targetSelectValue = computed(() => {
  if (isPinned.value) return pinnedShellId.value;
  return activeWorkspaceShell.value?.id || '__auto__';
});

const boundShell = computed<ShellSummary | null>(() => {
  const sid = boundShellId.value;
  if (!sid) return null;
  return availableShells.value.find((s) => s.id === sid) || null;
});

const boundShellTitle = computed(() => {
  const sh = boundShell.value;
  return sh ? `${sh.remark || sh.id} — ${sh.url}` : '从下拉框直接选择 Shell 目标开展会话，或打开 Shell 标签页自动识别';
});

const totalTokens = computed(() => stats.promptTokens + stats.completionTokens);

const tokenStatTooltip = computed(() => {
  const cachePart = stats.cacheReadTokens > 0 ? `，缓存命中 ${stats.cacheReadTokens.toLocaleString()}` : '';
  const base = `会话实耗 ${totalTokens.value.toLocaleString()} tok（新入 ${stats.promptTokens.toLocaleString()} / 出 ${stats.completionTokens.toLocaleString()}${cachePart}）`;
  const lastTot = lastRunStats.promptTokens + lastRunStats.completionTokens;
  if (lastTot > 0 && lastTot !== totalTokens.value) {
    const lCache = lastRunStats.cacheReadTokens > 0 ? `，缓存 ${lastRunStats.cacheReadTokens.toLocaleString()}` : '';
    return `${base} · 最近一轮 ${lastTot.toLocaleString()} tok（新入 ${lastRunStats.promptTokens.toLocaleString()} / 出 ${lastRunStats.completionTokens.toLocaleString()}${lCache}）`;
  }
  return base;
});

const hasActiveAssistantTurn = computed(() => {
  const last = timeline.value[timeline.value.length - 1];
  return last?.kind === 'assistant' && Boolean(last.text || last.thinking);
});

onMounted(async () => {
  await Promise.all([loadMeta(), refreshShellList(true), loadSessionIndex()]);
  // Validate restored pinned shell still exists
  if (isPinned.value && pinnedShellId.value && !availableShells.value.some((s) => s.id === pinnedShellId.value)) {
    isPinned.value = false;
    pinnedShellId.value = '';
    patchHarnessPrefs({ isPinned: false, pinnedShellId: '' });
  }
  await restoreInitialMemory();
});

onBeforeUnmount(() => {
  if (timeline.value.length > 0) {
    persistCurrentSession();
  }
});

async function restoreInitialMemory() {
  const prefs = readHarnessPrefs();
  // 1. If user has an active Shell tab open and didn't pin another target, restore that shell's latest session
  if (!isPinned.value && activeWorkspaceShell.value?.id) {
    await restoreLatestSessionForShell(activeWorkspaceShell.value.id);
    return;
  }
  // 2. Restore exact last active session globally if still present
  if (prefs.lastActiveSessionId) {
    const exact = allSessions.value.find((s) => s.id === prefs.lastActiveSessionId);
    if (exact) {
      const targetSid = exact.shellId || '';
      if (targetSid && availableShells.value.some((s) => s.id === targetSid)) {
        suppressShellSwitchLoad = true;
        isPinned.value = true;
        pinnedShellId.value = targetSid;
      }
      await hydrateSessionRecord(exact.id);
      return;
    }
  }
  // 3. Fallback: latest session for current target, or most recent session overall
  const targetSid = boundShellId.value || '';
  const forTarget = allSessions.value.filter((s) => (s.shellId || '') === targetSid);
  if (forTarget.length > 0) {
    await hydrateSessionRecord(forTarget[0].id, targetSid);
  } else if (!isPinned.value && allSessions.value.length > 0) {
    const latest = allSessions.value[0];
    if (latest.shellId && availableShells.value.some((s) => s.id === latest.shellId)) {
      suppressShellSwitchLoad = true;
      isPinned.value = true;
      pinnedShellId.value = latest.shellId;
    }
    await hydrateSessionRecord(latest.id);
  }
}

watch(
  () => boundShellId.value,
  async (nextSid, prevSid) => {
    if (nextSid === prevSid) return;
    if (suppressShellSwitchLoad) {
      suppressShellSwitchLoad = false;
      return;
    }
    if (running.value) return;
    if (timeline.value.length > 0) {
      await persistCurrentSession(prevSid || '');
    }
    await restoreLatestSessionForShell(nextSid || '');
  }
);

watch(
  () => workspaceContext.allShells,
  () => {
    refreshShellList(false);
  }
);

watch(
  () => drawer.isOpen.value,
  (open) => {
    if (open) refreshShellList(false);
  }
);

watch(
  () => drawer.pinnedShellRequest.value,
  (sid) => {
    if (!sid) return;
    if (activeWorkspaceShell.value?.id !== sid) {
      isPinned.value = true;
      pinnedShellId.value = sid;
    }
    drawer.pinnedShellRequest.value = '';
  }
);

watch(
  () => composerFocusTick.count,
  () => {
    if (composerFocusTick.presetPrompt) {
      promptInput.value = composerFocusTick.presetPrompt;
      composerFocusTick.presetPrompt = '';
    }
    nextTick(() => inputRef.value?.focus());
  }
);

async function loadMeta() {
  try {
    const meta = await fetchHarnessMeta();
    providers.value = meta.models || [];
    canManageConfig.value = meta.canManageConfig !== false;
    setMcpClientSnapshots(meta.mcpClients || []);
    setSkillSnapshots(meta.skills || []);
    const activeMcpTools = (meta.mcpClients || []).reduce((sum, srv) => {
      if (!srv.enabled) return sum;
      return sum + (srv.tools || []).filter((t) => !t.disabled).length;
    }, 0);
    setActiveToolCount(activeMcpTools);
    const saved = readHarnessPrefs();
    const preferredPid = saved.providerId || selectedProviderId.value;
    if (preferredPid && providers.value.some((p) => p.id === preferredPid)) {
      selectedProviderId.value = preferredPid;
    } else {
      selectedProviderId.value = meta.defaultModelId || providers.value[0]?.id || '';
    }
    const p = providers.value.find((x) => x.id === selectedProviderId.value) || providers.value[0];
    if (p) {
      const savedModel = saved.modelName || activeModelName.value;
      const known = new Set<string>([p.model || '', ...(p.availableModels || [])].filter(Boolean));
      if (savedModel && (known.size === 0 || known.has(savedModel))) {
        activeModelName.value = savedModel;
      } else {
        activeModelName.value = p.model || p.availableModels?.[0] || '';
      }
    }
  } catch {
    // ignore transient error
  }
}

function onProviderSaved(saved: { defaultModelId: string; models: LlmModelConfig[] }) {
  providers.value = saved.models || [];
  selectedProviderId.value = saved.defaultModelId || providers.value[0]?.id || '';
  const p = providers.value.find((x) => x.id === selectedProviderId.value);
  if (p) {
    activeModelName.value = p.model || p.availableModels?.[0] || '';
  }
  patchHarnessPrefs({
    providerId: selectedProviderId.value,
    modelName: activeModelName.value
  });
}

function toggleModelPopover() {
  skillPopoverOpen.value = false;
  modelPopoverOpen.value = !modelPopoverOpen.value;
  if (modelPopoverOpen.value) {
    modelPopoverQuery.value = '';
    nextTick(() => modelSearchRef.value?.focus());
  }
}

function toggleSkillPopover() {
  modelPopoverOpen.value = false;
  historyOpen.value = false;
  skillPopoverOpen.value = !skillPopoverOpen.value;
}

function pickSlashSkill(sk: HarnessSkill) {
  if (sk.mode !== 'always' && !drawerActivity.selectedRunSkillIds.includes(sk.id)) {
    drawerActivity.selectedRunSkillIds.push(sk.id);
  }
  promptInput.value = '';
  nextTick(() => inputRef.value?.focus());
}

function openToolsPanel() {
  skillPopoverOpen.value = false;
  modelPopoverOpen.value = false;
  drawerActivity.mcpPanelSubView = 'tools';
  drawer.selectPanel('external-mcp');
}

function openSkillsPanel() {
  skillPopoverOpen.value = false;
  modelPopoverOpen.value = false;
  drawer.selectPanel('skills');
}

async function syncSelectedModelToBackend(pid: string, modelName: string) {
  if (!canManageConfig.value || !pid || !modelName) return;
  try {
    const nextList: LlmModelConfig[] = providers.value.map((x) => ({
      ...x,
      apiKey: '',
      model: x.id === pid ? modelName : x.model
    }));
    await saveLlmConfig({ defaultModelId: pid, models: nextList });
  } catch {
    // non-fatal; localStorage already preserved selection
  }
}

function switchProvider(pid: string) {
  selectedProviderId.value = pid;
  const p = providers.value.find((x) => x.id === pid);
  if (p) {
    activeModelName.value = p.model || p.availableModels?.[0] || '';
  }
  patchHarnessPrefs({ providerId: selectedProviderId.value, modelName: activeModelName.value });
  syncSelectedModelToBackend(selectedProviderId.value, activeModelName.value);
}

function chooseModelFromPopover(mid: string) {
  activeModelName.value = mid;
  modelPopoverOpen.value = false;
  const p = activeProvider.value;
  if (p) p.model = mid;
  patchHarnessPrefs({ providerId: selectedProviderId.value, modelName: mid });
  syncSelectedModelToBackend(selectedProviderId.value, mid);
}

async function quickRefreshModels() {
  const p = activeProvider.value;
  if (!p || syncingModels.value) return;
  syncingModels.value = true;
  try {
    const res = await fetchRemoteModels({
      id: p.id,
      protocol: p.protocol,
      baseUrl: p.baseUrl
    });
    const ids = (res.models || []).map((m) => m.id).filter(Boolean);
    if (ids.length > 0) {
      p.availableModels = ids;
      if (!activeModelName.value) activeModelName.value = ids[0];
      if (canManageConfig.value) {
        const nextList: LlmModelConfig[] = providers.value.map((x) => ({
          ...x,
          apiKey: '',
          availableModels: x.id === p.id ? ids : x.availableModels
        }));
        await saveLlmConfig({ defaultModelId: p.id, models: nextList });
      }
    }
  } catch (e) {
    pushNotice('error', `刷新模型列表失败: ${(e as Error).message}`);
  } finally {
    syncingModels.value = false;
  }
}

async function refreshShellList(force = false) {
  const now = Date.now();
  if (!force && now - lastShellFetchAt < 1500) return;
  lastShellFetchAt = now;
  try {
    const list = await apiRequest<ShellSummary[]>('/api/shells');
    if (Array.isArray(list)) {
      fetchedShells.value = list;
    }
  } catch {
    // fallback to workspaceContext.allShells
  }
}

function onTargetSelectChange(e: Event) {
  const val = (e.target as HTMLSelectElement).value;
  if (val === '__auto__') {
    isPinned.value = false;
    pinnedShellId.value = '';
  } else if (val === '') {
    isPinned.value = true;
    pinnedShellId.value = '';
  } else {
    isPinned.value = true;
    pinnedShellId.value = val;
    nextTick(() => inputRef.value?.focus());
  }
  patchHarnessPrefs({ isPinned: isPinned.value, pinnedShellId: pinnedShellId.value });
}

function togglePin() {
  if (!isPinned.value) {
    pinnedShellId.value = activeWorkspaceShell.value?.id || availableShells.value[0]?.id || '';
    isPinned.value = true;
  } else {
    isPinned.value = false;
    pinnedShellId.value = '';
  }
  patchHarnessPrefs({ isPinned: isPinned.value, pinnedShellId: pinnedShellId.value });
}

function shellOptionLabel(s: ShellSummary): string {
  const dot = s.online ? '●' : '○';
  const url = (s.url || '').trim();
  const remark = (s.remark || '').trim();
  const base = url ? (remark ? `${url} · ${remark}` : url) : remark || s.id;
  const basics = workspaceContext.basicsByShell[s.id] || s.session?.basics || {};
  const os = inferShortOs(basics);
  const user = basics.currentUser ? String(basics.currentUser) : '';
  const env = [os, user].filter(Boolean).join('/');
  return env ? `${dot} ${base} (${env})` : `${dot} ${base}`;
}

function attachTerminalSelection() {
  const pulled = pullWorkspaceSelection(boundShellId.value);
  if (!pulled) {
    pushNotice('info', '当前终端或页面无选中文本（也可在终端/文件编辑器点击「发送到 AI」）');
    return;
  }
  pendingSnippets.push({ ...pulled, id: nextItemId('sn') });
}

async function loadSessionIndex() {
  try {
    const list = await listHarnessSessions();
    allSessions.value = Array.isArray(list) ? list : [];
  } catch {
    // ignore transient error
  }
}

function shellLabelForId(shellId: string): string {
  if (!shellId) return '通用会话';
  const sh = availableShells.value.find((s) => s.id === shellId);
  return sh ? sh.url || sh.remark || shellId.slice(0, 10) : shellId.slice(0, 10);
}

function sanitizeTimelineForSave(items: TimelineItem[]): Array<Record<string, unknown>> {
  return items.map((it) => {
    if (it.kind === 'tool') {
      const cap = (s?: string) => (s && s.length > 65536 ? `${s.slice(0, 65536)}\n...[saved output capped]` : s);
      return {
        id: it.id,
        kind: it.kind,
        callId: it.callId,
        tool: it.tool,
        source: it.source,
        serverId: it.serverId,
        args: it.args,
        status: it.status === 'running' ? 'done' : it.status,
        ok: it.ok,
        durationMs: it.durationMs,
        summary: it.summary,
        output: cap(it.output) || '',
        truncated: it.truncated,
        fullOutput: cap(it.fullOutput),
        showFull: false
      };
    }
    if (it.kind === 'confirm') {
      return {
        id: it.id,
        kind: it.kind,
        runId: it.runId,
        callId: it.callId,
        tool: it.tool,
        source: it.source,
        serverId: it.serverId,
        args: it.args,
        risk: it.risk,
        state: it.state === 'pending' ? 'denied' : it.state,
        editing: false,
        editCommand: '',
        editJson: '',
        editError: '',
        submitting: false
      };
    }
    return { ...it };
  });
}

async function persistCurrentSession(explicitShellId?: string, explicitSessionId?: string) {
  if (timeline.value.length === 0) return;
  const sid = explicitShellId !== undefined ? explicitShellId : boundShellId.value || '';
  const sessId = explicitSessionId || currentSessionId.value || createSessionId();
  currentSessionId.value = sessId;
  const firstUser = timeline.value.find((i) => i.kind === 'user');
  const title = firstUser && firstUser.kind === 'user' ? firstUser.text.replace(/\s+/g, ' ').trim().slice(0, 72) : '新对话';
  try {
    const summary = await saveHarnessSession(sessId, {
      id: sessId,
      shellId: sid,
      shellLabel: shellLabelForId(sid),
      title,
      modelName: activeModelName.value || activeProvider.value?.model || '',
      stats: { ...stats },
      timeline: sanitizeTimelineForSave(timeline.value)
    });
    writeLastSessionForShell(sid, sessId);
    patchHarnessPrefs({ lastActiveSessionId: sessId });
    const idx = allSessions.value.findIndex((s) => s.id === summary.id);
    if (idx >= 0) allSessions.value.splice(idx, 1);
    allSessions.value.unshift(summary);
  } catch {
    // non-fatal persistence failure
  }
}

async function restoreLatestSessionForShell(shellId: string) {
  const sid = shellId || '';
  if (allSessions.value.length === 0) {
    await loadSessionIndex();
  }
  const lastMap = readLastSessionMap();
  const preferredId = lastMap[sid || '__general__'];
  const candidates = allSessions.value.filter((s) => (s.shellId || '') === sid);
  const chosen = (preferredId && candidates.find((s) => s.id === preferredId)) || candidates[0] || null;
  if (!chosen) {
    resetEmptyThread();
    return;
  }
  await hydrateSessionRecord(chosen.id, sid);
}

async function hydrateSessionRecord(sessionId: string, expectedShellId?: string) {
  try {
    const rec = await getHarnessSession(sessionId);
    if (expectedShellId !== undefined && (boundShellId.value || '') !== expectedShellId) {
      return;
    }
    currentSessionId.value = rec.id;
    timeline.value = Array.isArray(rec.timeline) ? (rec.timeline as unknown as TimelineItem[]) : [];
    stats.step = rec.stats?.step || 0;
    stats.maxSteps = rec.stats?.maxSteps || 0;
    stats.promptTokens = rec.stats?.promptTokens || 0;
    stats.completionTokens = rec.stats?.completionTokens || 0;
    stats.cacheReadTokens = rec.stats?.cacheReadTokens || 0;
    lastRunStats.promptTokens = 0;
    lastRunStats.completionTokens = 0;
    lastRunStats.cacheReadTokens = 0;
    runBasePromptTokens = stats.promptTokens;
    runBaseCompletionTokens = stats.completionTokens;
    runBaseCacheReadTokens = stats.cacheReadTokens;
    currentAssistantItem = null;
    writeLastSessionForShell(rec.shellId || '', rec.id);
    patchHarnessPrefs({
      lastActiveSessionId: rec.id,
      isPinned: isPinned.value,
      pinnedShellId: pinnedShellId.value
    });
    userScrolledUp = false;
    scrollToBottom();
  } catch {
    resetEmptyThread();
  }
}

function resetEmptyThread() {
  currentSessionId.value = createSessionId();
  timeline.value = [];
  clearContextSnippets();
  stats.step = 0;
  stats.maxSteps = 0;
  stats.promptTokens = 0;
  stats.completionTokens = 0;
  stats.cacheReadTokens = 0;
  lastRunStats.promptTokens = 0;
  lastRunStats.completionTokens = 0;
  lastRunStats.cacheReadTokens = 0;
  runBasePromptTokens = 0;
  runBaseCompletionTokens = 0;
  runBaseCacheReadTokens = 0;
  currentAssistantItem = null;
}

async function startNewConversation() {
  if (running.value) return;
  if (timeline.value.length > 0) {
    await persistCurrentSession();
  }
  writeLastSessionForShell(boundShellId.value || '', '');
  patchHarnessPrefs({ lastActiveSessionId: '' });
  resetEmptyThread();
  historyOpen.value = false;
  nextTick(() => inputRef.value?.focus());
}

async function toggleHistoryPopover() {
  historyOpen.value = !historyOpen.value;
  if (historyOpen.value) {
    modelPopoverOpen.value = false;
    skillPopoverOpen.value = false;
    await loadSessionIndex();
  }
}

async function openHistorySession(s: HarnessSessionSummary) {
  if (running.value) return;
  if (timeline.value.length > 0 && currentSessionId.value !== s.id) {
    await persistCurrentSession();
  }
  historyOpen.value = false;
  const targetSid = s.shellId || '';
  if ((boundShellId.value || '') !== targetSid) {
    suppressShellSwitchLoad = true;
    isPinned.value = true;
    pinnedShellId.value = targetSid;
  }
  await hydrateSessionRecord(s.id);
}

async function removeHistorySession(s: HarnessSessionSummary) {
  try {
    await deleteHarnessSession(s.id);
    allSessions.value = allSessions.value.filter((x) => x.id !== s.id);
    if (currentSessionId.value === s.id) {
      writeLastSessionForShell(s.shellId || '', '');
      resetEmptyThread();
    }
  } catch {
    // ignore
  }
}

function formatRelativeTime(ts: number): string {
  if (!ts) return '';
  const diff = Math.max(0, Date.now() - ts);
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return '刚刚';
  if (mins < 60) return `${mins}分钟前`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs}小时前`;
  const d = new Date(ts);
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  const hh = String(d.getHours()).padStart(2, '0');
  const mi = String(d.getMinutes()).padStart(2, '0');
  return `${mm}-${dd} ${hh}:${mi}`;
}

function clearConversation() {
  startNewConversation();
}

function isLastAssistant(id: string): boolean {
  for (let i = timeline.value.length - 1; i >= 0; i--) {
    if (timeline.value[i].kind === 'assistant') return timeline.value[i].id === id;
  }
  return false;
}

// IME-safe Enter submit (Modern Web Guidance)
function onComposerKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey) {
    if (e.isComposing || e.keyCode === 229) return;
    e.preventDefault();
    composerFormRef.value?.requestSubmit();
  }
}

async function onSubmit() {
  if (running.value) return;
  const raw = promptInput.value.trim();
  if (!raw) return;

  if (raw === '/clear') {
    promptInput.value = '';
    clearConversation();
    return;
  }
  if (raw === '/config') {
    promptInput.value = '';
    showSettings.value = true;
    return;
  }

  modelPopoverOpen.value = false;
  const attached = pendingSnippets.map((s) => ({ ...s }));
  const history = buildHistorySnapshot();

  timeline.value.push({
    id: nextItemId('u'),
    kind: 'user',
    text: raw,
    snippets: attached.length > 0 ? attached : undefined
  });

  promptInput.value = '';
  clearContextSnippets();
  userScrolledUp = false;
  scrollToBottom();

  running.value = true;
  drawerActivity.running = true;
  drawerActivity.awaitingConfirm = false;
  activeRunId.value = '';
  runBasePromptTokens = stats.promptTokens;
  runBaseCompletionTokens = stats.completionTokens;
  runBaseCacheReadTokens = stats.cacheReadTokens;
  lastRunStats.promptTokens = 0;
  lastRunStats.completionTokens = 0;
  lastRunStats.cacheReadTokens = 0;
  currentAssistantItem = null;
  liveAnnouncement.value = 'AI 助手开始处理';

  streamAbortCtrl = new AbortController();
  const sid = boundShellId.value;
  const runSessId = currentSessionId.value;
  persistCurrentSession(sid, runSessId);
  try {
    await streamHarnessRun(
      {
        prompt: raw,
        shellId: sid || undefined,
        profile: 'default',
        providerId: selectedProviderId.value,
        model: selectedProviderId.value,
        modelName: activeModelName.value || undefined,
        activeTab: sid ? workspaceContext.activeSubTabByShell[sid] : undefined,
        currentDir: sid ? workspaceContext.currentDirByShell[sid] : undefined,
        history,
        skillIds: [...drawerActivity.selectedRunSkillIds],
        snippets: attached.map((s) => ({
          source: s.source,
          label: s.label,
          content: s.content,
          path: s.path
        }))
      },
      handleSseEvent,
      streamAbortCtrl.signal
    );
  } catch (e) {
    const err = e as { name?: string; message?: string };
    if (err?.name !== 'AbortError') {
      pushNotice('error', err?.message || '连接中断');
    }
  } finally {
    running.value = false;
    drawerActivity.running = false;
    drawerActivity.awaitingConfirm = false;
    streamAbortCtrl = null;
    currentAssistantItem = null;
    markDanglingConfirmsDenied();
    await persistCurrentSession(sid, runSessId);
    scrollToBottom();
  }
}

function handleSseEvent(ev: HarnessSseEvent) {
  if (ev.type === 'run.start') {
    activeRunId.value = ev.data.runId;
    stats.step = 0;
    stats.maxSteps = 0;
    return;
  }

  if (ev.type === 'llm.delta') {
    if (!currentAssistantItem) {
      currentAssistantItem = {
        id: nextItemId('a'),
        kind: 'assistant',
        text: '',
        thinking: '',
        model: activeModelName.value || activeProvider.value?.model
      };
      timeline.value.push(currentAssistantItem);
    }
    if (ev.data.kind === 'thinking') currentAssistantItem.thinking += ev.data.text || '';
    else currentAssistantItem.text += ev.data.text || '';
    scrollToBottom();
    return;
  }

  if (ev.type === 'tool.confirm') {
    currentAssistantItem = null;
    drawerActivity.awaitingConfirm = true;
    const args = ev.data.args || {};
    timeline.value.push({
      id: nextItemId('cf'),
      kind: 'confirm',
      runId: activeRunId.value,
      callId: ev.data.callId,
      tool: ev.data.tool,
      source: ev.data.source,
      serverId: ev.data.serverId,
      args,
      risk: ev.data.risk || 'exec',
      state: 'pending',
      editing: false,
      editCommand: typeof args.command === 'string' ? args.command : '',
      editJson: formatJson(args),
      editError: '',
      submitting: false
    });
    liveAnnouncement.value = `工具 ${ev.data.tool} 等待审批`;
    scrollToBottom();
    return;
  }

  if (ev.type === 'tool.start') {
    currentAssistantItem = null;
    drawerActivity.awaitingConfirm = hasPendingConfirm();
    timeline.value.push({
      id: nextItemId('tl'),
      kind: 'tool',
      callId: ev.data.callId,
      tool: ev.data.tool,
      source: ev.data.source,
      serverId: ev.data.serverId,
      args: ev.data.args || {},
      status: 'running',
      ok: true,
      durationMs: 0,
      summary: '',
      output: '',
      truncated: false,
      showFull: false
    });
    scrollToBottom();
    return;
  }

  if (ev.type === 'tool.output') {
    const card = findToolCard(ev.data.callId);
    if (card) {
      card.output += ev.data.chunk || '';
      scrollToBottom();
    }
    return;
  }

  if (ev.type === 'tool.end') {
    const card = findToolCard(ev.data.callId);
    if (card) {
      card.status = 'done';
      card.ok = ev.data.ok;
      card.durationMs = ev.data.durationMs || 0;
      card.summary = ev.data.summary || '';
      card.truncated = Boolean(ev.data.truncated);
      if (ev.data.fullOutput) card.fullOutput = ev.data.fullOutput;
      if (!card.output && ev.data.summary) card.output = ev.data.summary;
    }
    scrollToBottom();
    return;
  }

  if (ev.type === 'run.stats') {
    stats.step = ev.data.step;
    stats.maxSteps = ev.data.maxSteps;
    lastRunStats.promptTokens = ev.data.promptTokens || 0;
    lastRunStats.completionTokens = ev.data.completionTokens || 0;
    lastRunStats.cacheReadTokens = ev.data.cacheReadTokens || 0;
    stats.promptTokens = runBasePromptTokens + lastRunStats.promptTokens;
    stats.completionTokens = runBaseCompletionTokens + lastRunStats.completionTokens;
    stats.cacheReadTokens = runBaseCacheReadTokens + lastRunStats.cacheReadTokens;
    return;
  }

  if (ev.type === 'run.end') {
    if (ev.data.status === 'aborted') {
      pushNotice('warn', '已手动停止当前运行');
      liveAnnouncement.value = '运行已停止';
    } else if (ev.data.status === 'error') {
      pushNotice('error', ev.data.error || '执行异常结束');
      liveAnnouncement.value = '运行出错';
    } else {
      liveAnnouncement.value = 'AI 回复完成';
    }
  }
}

async function onAbort() {
  const rid = activeRunId.value;
  if (rid) {
    try {
      await abortHarnessRun(rid);
    } catch {
      // still abort fetch
    }
  }
  streamAbortCtrl?.abort();
}

function toggleConfirmEdit(item: Extract<TimelineItem, { kind: 'confirm' }>) {
  item.editing = !item.editing;
  item.editError = '';
  if (item.editing) {
    item.editCommand = typeof item.args.command === 'string' ? item.args.command : '';
    item.editJson = formatJson(item.args);
  }
}

async function resolveConfirm(item: Extract<TimelineItem, { kind: 'confirm' }>, decision: 'allow' | 'deny') {
  item.editError = '';
  let editedArgs: Record<string, unknown> | undefined;
  if (decision === 'allow' && item.editing) {
    if (item.tool === 'shell_exec') {
      if (!item.editCommand.trim()) {
        item.editError = '命令不能为空';
        return;
      }
      editedArgs = { ...item.args, command: item.editCommand.trim() };
    } else {
      try {
        const parsed = JSON.parse(item.editJson);
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
          item.editError = '参数必须是 JSON 对象';
          return;
        }
        editedArgs = parsed as Record<string, unknown>;
      } catch (e) {
        item.editError = `JSON 格式错误: ${(e as Error).message}`;
        return;
      }
    }
  }

  item.submitting = true;
  try {
    await confirmToolCall(item.runId || activeRunId.value, {
      callId: item.callId,
      decision,
      editedArgs
    });
    if (editedArgs) item.args = editedArgs;
    item.state = decision === 'allow' ? 'allowed' : 'denied';
    item.editing = false;
    drawerActivity.awaitingConfirm = hasPendingConfirm();
  } catch (e) {
    item.editError = (e as Error).message;
  } finally {
    item.submitting = false;
  }
}

async function handoffConfirmToTerminal(item: Extract<TimelineItem, { kind: 'confirm' }>) {
  const cmd = item.editing && item.tool === 'shell_exec'
    ? item.editCommand.trim()
    : extractToolCommand(item.tool, item.args);
  if (cmd) fillInTerminal(cmd);
  item.submitting = true;
  try {
    await confirmToolCall(item.runId || activeRunId.value, {
      callId: item.callId,
      decision: 'deny'
    });
    item.state = 'handoff';
    item.editing = false;
    drawerActivity.awaitingConfirm = hasPendingConfirm();
  } catch (e) {
    item.editError = (e as Error).message;
  } finally {
    item.submitting = false;
  }
}

function fillInTerminal(command: string) {
  const clean = command.trim();
  if (!clean) return;
  dispatchWorkspaceAction({
    type: 'fill-terminal',
    command: clean,
    shellId: boundShellId.value || undefined
  });
}

function buildHistorySnapshot(): Array<{ role: 'user' | 'assistant'; content: string }> {
  const out: Array<{ role: 'user' | 'assistant'; content: string }> = [];
  for (const item of timeline.value) {
    if (item.kind === 'user' && item.text.trim()) {
      out.push({ role: 'user', content: item.text.trim() });
    } else if (item.kind === 'assistant' && item.text.trim()) {
      out.push({ role: 'assistant', content: item.text.trim() });
    } else if (item.kind === 'tool' && item.status === 'done') {
      const snippet = (item.output || item.summary || '').trim().slice(0, 1200);
      if (snippet) {
        const note = `[历史工具记录 ${item.tool} (${item.ok ? '成功' : '失败'})]\n${snippet}`;
        const prev = out[out.length - 1];
        if (prev && prev.role === 'assistant') {
          prev.content = `${prev.content}\n\n${note}`;
        } else {
          out.push({ role: 'assistant', content: note });
        }
      }
    }
  }
  return out;
}

function findToolCard(callId: string) {
  for (let i = timeline.value.length - 1; i >= 0; i--) {
    const it = timeline.value[i];
    if (it.kind === 'tool' && it.callId === callId) return it;
  }
  return null;
}

function hasPendingConfirm(): boolean {
  return timeline.value.some((it) => it.kind === 'confirm' && it.state === 'pending');
}

function markDanglingConfirmsDenied() {
  for (const it of timeline.value) {
    if (it.kind === 'confirm' && it.state === 'pending') it.state = 'denied';
  }
}

function pushNotice(level: 'info' | 'warn' | 'error', text: string) {
  timeline.value.push({ id: nextItemId('nt'), kind: 'notice', level, text });
  scrollToBottom();
}

function onTimelineScroll() {
  const el = timelineRef.value;
  if (!el) return;
  userScrolledUp = el.scrollHeight - el.scrollTop - el.clientHeight > 44;
}

function scrollToBottom() {
  if (userScrolledUp) return;
  nextTick(() => {
    const el = timelineRef.value;
    if (el) el.scrollTop = el.scrollHeight;
  });
}

function shortToolDisplay(tool: string, serverId?: string): string {
  if (serverId && tool.startsWith(`ext.${serverId}.`)) return tool.slice(`ext.${serverId}.`.length);
  return tool;
}

function toolArgPreview(tool: string, args: Record<string, unknown>): string {
  if (!args) return '';
  if (tool === 'shell_exec' && typeof args.command === 'string') return args.command;
  if ((tool === 'file_read' || tool === 'file_list' || tool === 'file_write') && typeof args.path === 'string') {
    return args.path;
  }
  if (tool === 'db_query' && typeof args.sql === 'string') return args.sql;
  return '';
}

function extractToolCommand(tool: string, args: Record<string, unknown>): string {
  if (!args) return '';
  if (tool === 'shell_exec' && typeof args.command === 'string') return args.command;
  if (typeof args.cmd === 'string') return args.cmd;
  return '';
}

function formatJson(obj: unknown): string {
  try { return JSON.stringify(obj, null, 2); } catch { return String(obj ?? ''); }
}

function formatTokens(n: number): string {
  return n >= 1000 ? `${(n / 1000).toFixed(1)}k` : String(n);
}

function inferShortOs(basics: Record<string, unknown>): string {
  if (basics.isWindows === true) return 'Win';
  const os = String(basics.osInfo || '').toLowerCase();
  if (os.includes('win')) return 'Win';
  if (os.includes('linux')) return 'Linux';
  if (os.includes('mac') || os.includes('darwin')) return 'macOS';
  return '';
}

function copyText(text: string) {
  navigator.clipboard?.writeText(text).catch(() => {});
}
</script>

<style scoped>
.ah-root {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  background: var(--bg-panel);
}

/* Slim Single-Line Top Context Bar */
.ah-topbar {
  height: 36px;
  flex-shrink: 0;
  padding: 0 10px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  position: relative;
  border-bottom: 1px solid var(--border);
  background: color-mix(in srgb, var(--bg-elevated) 65%, var(--bg-panel));
}

/* Per-Shell History Popover */
.ah-hist-popover {
  position: absolute;
  top: calc(100% + 4px);
  left: 10px;
  right: 10px;
  max-height: 340px;
  border: 1px solid var(--border-strong);
  border-radius: 10px;
  background: var(--bg-panel);
  box-shadow: 0 12px 32px rgba(2, 6, 23, 0.22);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  z-index: 35;
}

.ah-hist-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-elevated);
}

.ah-hist-tabs {
  display: inline-flex;
  gap: 3px;
}

.ah-hist-tab {
  min-block-size: 24px;
  padding: 2px 9px;
  font-size: 11.5px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
}

.ah-hist-tab.active {
  background: var(--bg-panel);
  color: var(--text);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.ah-hist-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 5px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.ah-hist-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 9px;
  border-radius: 7px;
  cursor: pointer;
  border: 1px solid transparent;
}

.ah-hist-row:hover {
  background: var(--bg-hover);
}

.ah-hist-row.active {
  background: var(--accent-soft);
  border-color: color-mix(in srgb, var(--accent) 30%, transparent);
}

.ah-hist-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ah-hist-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text);
}

.ah-hist-meta {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--text-muted);
}

.ah-hist-target {
  max-width: 120px;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  color: var(--text);
}

.ah-hist-del {
  min-block-size: 24px;
  min-inline-size: 24px;
  padding: 3px;
  border: none;
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  opacity: 0.65;
  flex-shrink: 0;
}

.ah-hist-del:hover {
  opacity: 1;
  color: var(--danger);
  background: var(--danger-soft);
}

.ah-hist-empty {
  padding: 20px 10px;
  text-align: center;
  font-size: 12px;
  color: var(--text-muted);
}

.ah-target-pill {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
  font-size: 12px;
}

.ah-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--text-muted);
  flex-shrink: 0;
}

.ah-dot.online {
  background: var(--ok);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--ok) 22%, transparent);
}

.ah-dot.pinned {
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--warn) 35%, transparent);
}

.ah-target-pfx {
  font-size: 11px;
  color: var(--text-muted);
  flex-shrink: 0;
}

.ah-target-txt {
  font-weight: 600;
  color: var(--text);
}

.ah-shell-sel {
  flex: 1;
  min-width: 0;
  height: 26px;
  font-size: 12px;
  padding: 2px 8px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--bg-panel);
  color: var(--text-muted);
  cursor: pointer;
  text-overflow: ellipsis;
}

.ah-shell-sel.bound {
  color: var(--text);
  font-weight: 600;
  border-color: color-mix(in srgb, var(--accent) 40%, var(--border));
}

.ah-shell-sel:hover {
  border-color: var(--border-strong);
}

.ah-shell-sel:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}

.ah-topbar-acts {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.ah-ico-btn {
  min-block-size: 26px;
  min-inline-size: 26px;
  padding: 4px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
}

.ah-ico-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text);
}

.ah-ico-btn.active {
  color: var(--accent);
  background: var(--accent-soft);
}

.ah-ico-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

/* Timeline */
.ah-timeline {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 14px 14px 10px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* User Message Bubble */
.ah-turn-user {
  display: flex;
  justify-content: flex-end;
}

.ah-user-bubble {
  max-width: 90%;
  padding: 8px 12px;
  border-radius: 12px 12px 4px 12px;
  background: color-mix(in srgb, var(--accent) 12%, var(--bg-elevated));
  border: 1px solid color-mix(in srgb, var(--accent) 22%, var(--border));
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ah-user-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.ah-snip-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 220px;
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 5px;
  background: var(--bg-panel);
  border: 1px solid var(--border);
  color: var(--text-muted);
}

.ah-user-body {
  font-size: 13px;
  line-height: 1.52;
  white-space: pre-wrap;
  word-break: break-word;
}

/* AI Turn */
.ah-turn-ai {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.ah-think-box {
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-elevated);
  overflow: hidden;
}

.ah-think-sum {
  list-style: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  cursor: pointer;
  font-size: 11.5px;
  color: var(--text-muted);
  user-select: none;
}

.ah-think-sum::-webkit-details-marker { display: none; }

.ah-think-len {
  margin-left: auto;
  font-size: 10.5px;
  opacity: 0.75;
}

.ah-think-pre {
  margin: 0;
  padding: 8px 10px;
  border-top: 1px solid var(--border);
  font-size: 11.5px;
  color: var(--text-muted);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 180px;
  overflow-y: auto;
}

.ah-ai-prose {
  padding: 0 2px;
}

.ah-caret {
  display: inline-block;
  width: 6px;
  height: 14px;
  margin-left: 3px;
  border-radius: 2px;
  background: var(--accent);
  vertical-align: text-bottom;
  animation: ahBlink 0.9s steps(2, start) infinite;
}

@keyframes ahBlink {
  to { opacity: 0.15; }
}

/* Compact Expandable Tool Card */
.ah-timeline > * {
  flex-shrink: 0;
}

.ah-tool {
  flex-shrink: 0;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-elevated);
  overflow: hidden;
}

.ah-tool.is-err {
  border-color: color-mix(in srgb, var(--danger) 42%, var(--border));
}

.ah-tool-head {
  list-style: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  cursor: pointer;
  user-select: none;
  font-size: 12px;
  min-width: 0;
}

.ah-tool-head::-webkit-details-marker { display: none; }

.ah-tool-head::before {
  content: '▸';
  font-size: 11px;
  color: var(--text-muted);
  transition: transform 0.14s ease;
  flex-shrink: 0;
}

.ah-tool[open] > .ah-tool-head::before {
  transform: rotate(90deg);
}

.ah-tool-badge {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
  flex-shrink: 0;
}

.ah-tool-badge.native {
  background: var(--accent-soft);
  color: var(--accent);
}

.ah-tool-badge.mcp {
  background: color-mix(in srgb, light-dark(#6d28d9, #a78bfa) 15%, transparent);
  color: light-dark(#6d28d9, #c4b5fd);
}

.ah-tool-name {
  font-weight: 600;
  flex-shrink: 0;
}

.ah-tool-arg {
  flex: 1;
  min-width: 0;
  font-size: 11px;
  color: var(--text-muted);
}

.ah-tool-stat {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--text-muted);
  flex-shrink: 0;
}

.ah-tool.is-ok .ah-tool-stat { color: var(--ok); }
.ah-tool.is-err .ah-tool-stat { color: var(--danger); }

.ah-tool-body {
  padding: 9px 10px;
  border-top: 1px solid var(--border);
  background: var(--bg-panel);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ah-tool-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.ah-tool-id {
  font-size: 11px;
  color: var(--text-muted);
}

.ah-tool-btns {
  display: flex;
  gap: 5px;
}

.ah-mini-btn {
  min-block-size: 22px;
  padding: 1px 7px;
  font-size: 11px;
  border-radius: 5px;
  border: 1px solid var(--border);
  background: var(--bg-elevated);
  color: var(--text-muted);
  gap: 4px;
}

.ah-mini-btn.accent {
  border-color: color-mix(in srgb, var(--accent) 45%, var(--border));
  color: var(--accent);
  background: var(--accent-soft);
}

.ah-tool-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ah-block-lbl {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--text-muted);
}

.ah-trunc-hint {
  color: var(--warn);
}

.ah-link {
  border: none;
  background: transparent;
  padding: 0;
  font-size: 11px;
  color: var(--accent);
  text-decoration: underline;
}

.ah-pre {
  margin: 0;
  padding: 7px 9px;
  border-radius: 6px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  font-size: 11.5px;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow-y: auto;
}

.ah-pre-out {
  background: #0d1117;
  color: #e6edf3;
  border-color: transparent;
}

/* Inline Confirmation Gate */
.ah-gate {
  border: 1px solid color-mix(in srgb, var(--warn) 50%, var(--border));
  border-radius: 10px;
  padding: 10px 11px;
  background: color-mix(in srgb, var(--warn) 6%, var(--bg-panel));
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ah-gate.st-allowed,
.ah-gate.st-denied,
.ah-gate.st-handoff {
  border-color: var(--border);
  background: var(--bg-elevated);
  padding: 7px 10px;
}

.ah-gate-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.ah-gate-ico { color: var(--warn); }
.ah-gate.st-allowed .ah-gate-ico { color: var(--ok); }
.ah-gate.st-denied .ah-gate-ico,
.ah-gate.st-handoff .ah-gate-ico { color: var(--text-muted); }

.ah-gate-title {
  font-weight: 700;
  color: var(--warn);
  flex-shrink: 0;
}

.ah-gate.st-allowed .ah-gate-title { color: var(--ok); }
.ah-gate.st-denied .ah-gate-title,
.ah-gate.st-handoff .ah-gate-title { color: var(--text-muted); }

.ah-gate-tool {
  font-weight: 600;
  flex: 1;
  min-width: 0;
}

.ah-risk {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 6px;
  border-radius: 4px;
}

.ah-risk.r-exec { background: var(--danger-soft); color: var(--danger); }
.ah-risk.r-write { background: color-mix(in srgb, var(--warn) 18%, transparent); color: var(--warn); }
.ah-risk.r-read { background: color-mix(in srgb, var(--ok) 15%, transparent); color: var(--ok); }

.ah-gate-preview {
  padding: 8px 10px;
  border-radius: 7px;
  background: #0d1117;
  color: #e6edf3;
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 140px;
  overflow-y: auto;
}

.ah-gate-edit {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.ah-gate-edit label {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 11px;
  color: var(--text-muted);
}

.ah-gate-edit input,
.ah-gate-edit textarea {
  padding: 6px 8px;
  font-size: 12px;
  border: 1px solid var(--border-strong);
  border-radius: 7px;
  background: var(--bg-panel);
  color: var(--text);
}

.ah-gate-err {
  font-size: 11.5px;
  color: var(--danger);
}

.ah-gate-acts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ah-gbtn {
  min-block-size: 28px;
  padding: 3px 10px;
  font-size: 12px;
  border-radius: 7px;
  border: 1px solid var(--border-strong);
  background: var(--bg-panel);
  color: var(--text);
  gap: 4px;
}

.ah-gbtn.primary {
  background: var(--accent);
  border-color: var(--accent);
  color: #ffffff;
  font-weight: 600;
}

.ah-gbtn.danger {
  border-color: color-mix(in srgb, var(--danger) 45%, var(--border));
  color: var(--danger);
}

/* Notices & Thinking Pulse */
.ah-notice {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  padding: 7px 10px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--bg-elevated);
  color: var(--text-muted);
}

.ah-notice.warn {
  border-color: color-mix(in srgb, var(--warn) 45%, var(--border));
  color: var(--warn);
}

.ah-notice.error {
  border-color: color-mix(in srgb, var(--danger) 45%, var(--border));
  background: var(--danger-soft);
  color: var(--danger);
}

.ah-thinking-pulse {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--text-muted);
  padding: 4px 2px;
}

.ah-pulse-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--accent);
  animation: ahPulse 1.2s ease-in-out infinite;
}

.ah-pulse-dot:nth-child(2) { animation-delay: 0.2s; }
.ah-pulse-dot:nth-child(3) { animation-delay: 0.4s; }

@keyframes ahPulse {
  0%, 80%, 100% { opacity: 0.25; transform: scale(0.8); }
  40% { opacity: 1; transform: scale(1.1); }
}

/* Unified Floating Composer Card */
.ah-composer-shell {
  flex-shrink: 0;
  padding: 8px 12px 11px;
  position: relative;
  background: var(--bg-panel);
}

.ah-composer-card {
  border: 1px solid var(--border-strong);
  border-radius: 12px;
  background: var(--bg-elevated);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  transition: border-color 0.14s ease, box-shadow 0.14s ease;
}

.ah-composer-card:focus-within {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

.ah-attached-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  padding: 8px 10px 0;
}

.ah-attach-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--accent-soft);
  color: var(--accent);
}

.ah-pill-x {
  border: none;
  background: transparent;
  padding: 0 2px;
  color: inherit;
  min-block-size: 16px;
}

.ah-textarea {
  width: 100%;
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  padding: 10px 12px 4px;
  font-size: 13px;
  line-height: 1.48;
  color: var(--text);
}

.ah-textarea::placeholder {
  color: var(--text-muted);
  opacity: 0.75;
}

.ah-composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 5px 8px 7px;
}

.ah-bar-left,
.ah-bar-right {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.ah-model-pill {
  min-block-size: 26px;
  max-width: 210px;
  padding: 2px 8px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text);
  font-size: 11.5px;
  font-weight: 500;
  gap: 5px;
}

.ah-model-pill:hover {
  border-color: var(--border-strong);
  background: var(--bg-hover);
}

.ah-model-pill.unconfigured {
  border-color: color-mix(in srgb, var(--warn) 50%, var(--border));
  color: var(--warn);
}

.ah-model-pill-txt {
  max-width: 155px;
}

.ah-stat-pill {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--text-muted);
  white-space: nowrap;
}

.ah-action-btn {
  width: 30px;
  height: 30px;
  padding: 0;
  border-radius: 8px;
  border: none;
  flex-shrink: 0;
}

.ah-action-btn.send {
  background: var(--accent);
  color: #ffffff;
}

.ah-action-btn.send:disabled {
  background: var(--border-strong);
  color: var(--text-muted);
  opacity: 0.55;
  cursor: not-allowed;
}

.ah-action-btn.stop {
  background: var(--danger);
  color: #ffffff;
}

/* Model Picker Popover */
.ah-model-popover {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: calc(100% - 2px);
  border: 1px solid var(--border-strong);
  border-radius: 10px;
  background: var(--bg-panel);
  box-shadow: 0 -10px 32px rgba(2, 6, 23, 0.22);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  z-index: 30;
}

.ah-mp-head {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 8px;
  border-bottom: 1px solid var(--border);
}

.ah-mp-search {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--bg-elevated);
  color: var(--text-muted);
}

.ah-mp-search input {
  flex: 1;
  border: none;
  background: transparent;
  padding: 5px 0;
  font-size: 12px;
  color: var(--text);
  outline: none;
}

.ah-mp-providers {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-elevated);
}

.ah-mp-pchip {
  min-block-size: 22px;
  padding: 1px 8px;
  border-radius: 99px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  font-size: 11px;
  color: var(--text-muted);
}

.ah-mp-pchip.active {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.ah-mp-list {
  max-height: 210px;
  overflow-y: auto;
  padding: 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ah-mp-item {
  width: 100%;
  justify-content: space-between;
  border: none;
  border-radius: 6px;
  padding: 6px 9px;
  font-size: 12px;
  font-weight: 400;
  background: transparent;
  color: var(--text);
}

.ah-mp-item:hover {
  background: var(--bg-hover);
}

.ah-mp-item.selected {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.ah-mp-empty {
  padding: 14px 10px;
  text-align: center;
  font-size: 12px;
  color: var(--text-muted);
}

.ah-mp-foot {
  border-top: 1px solid var(--border);
  padding: 5px;
  background: var(--bg-elevated);
}

.ah-mp-manage {
  width: 100%;
  justify-content: center;
  min-block-size: 28px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  font-weight: 500;
  gap: 5px;
}

.ah-mp-manage:hover {
  background: var(--accent-soft);
}

/* Skills & Active Tools Controls */
.ah-mini-pill {
  min-block-size: 26px;
  padding: 0 7px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  color: var(--text-secondary);
  font-size: 11px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
  flex-shrink: 0;
}

.ah-mini-pill:hover {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.ah-mini-pill.active {
  background: var(--accent-soft);
  border-color: rgba(37, 99, 235, 0.3);
  color: var(--accent);
}

.ah-skill-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 170px;
  padding: 2px 7px;
  border-radius: 6px;
  background: rgba(124, 58, 237, 0.1);
  border: 1px solid rgba(124, 58, 237, 0.25);
  color: #6d28d9;
  font-size: 11px;
}

.ah-skill-pill.always {
  background: rgba(22, 163, 74, 0.1);
  border-color: rgba(22, 163, 74, 0.25);
  color: var(--success);
  cursor: pointer;
}

.ah-skill-popover {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: calc(100% + 4px);
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.16);
  z-index: 30;
  overflow: hidden;
}

.ah-skp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 10px;
  border-bottom: 1px solid var(--border-subtle);
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text-secondary);
}

.ah-skp-link {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 11.5px;
  cursor: pointer;
  padding: 0;
}

.ah-skp-list {
  max-height: 220px;
  overflow-y: auto;
  padding: 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ah-skp-item {
  width: 100%;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--text-primary);
  padding: 6px 8px;
  display: flex;
  align-items: center;
  gap: 7px;
  text-align: left;
  cursor: pointer;
  font-size: 12px;
}

.ah-skp-item:hover:not(:disabled) {
  background: var(--bg-hover);
}

.ah-skp-item.active {
  background: var(--accent-soft);
  color: var(--accent);
}

.ah-skp-item:disabled {
  opacity: 0.85;
  cursor: default;
}

.ah-skp-col {
  flex: 1;
  min-width: 0;
}

.ah-skp-row {
  display: flex;
  align-items: center;
  gap: 5px;
}

.ah-skp-name {
  font-weight: 500;
}

.ah-skp-slash {
  font-size: 10.5px;
  color: var(--text-muted);
}

.ah-skp-desc {
  font-size: 10.5px;
  color: var(--text-secondary);
  margin-top: 1px;
}

.ah-skp-tag {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--bg-subtle);
  color: var(--text-secondary);
  flex-shrink: 0;
}

.ah-skp-tag.always {
  color: var(--success);
  background: rgba(22, 163, 74, 0.1);
}

.spin {
  animation: ahSpin 0.8s linear infinite;
}

@keyframes ahSpin {
  to { transform: rotate(360deg); }
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

/* Container-Query Adaptive Layout across 280px ~ 1400px+ */
@container drawer (max-width: 360px) {
  .ah-topbar {
    padding: 0 7px;
    gap: 4px;
  }
  .ah-timeline {
    padding: 10px 9px 8px;
  }
  .ah-composer-shell {
    padding: 6px 8px 9px;
  }
  .ah-model-pill {
    max-width: 145px;
  }
  .ah-model-pill-txt {
    max-width: 96px;
  }
  .ah-stat-pill {
    display: none;
  }
}

@container drawer (min-width: 720px) {
  .ah-timeline {
    padding: 18px 24px 12px;
  }
  .ah-timeline > * {
    width: 100%;
    max-width: 920px;
    margin-inline: auto;
  }
  .ah-composer-shell {
    padding: 8px 24px 14px;
  }
  .ah-composer-card {
    width: 100%;
    max-width: 920px;
    margin-inline: auto;
  }
  .ah-model-popover,
  .ah-skill-popover {
    max-width: 520px;
    left: max(24px, calc(50% - 460px));
    right: auto;
    width: min(460px, calc(100% - 48px));
  }
  .ah-model-pill {
    max-width: 300px;
  }
  .ah-model-pill-txt {
    max-width: 240px;
  }
}
</style>
