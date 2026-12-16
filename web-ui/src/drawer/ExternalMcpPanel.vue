<template>
  <section class="em-panel" aria-label="外接 MCP 列表与工具管理">
    <!-- Top Segmented View Switcher: MCP 列表 vs 统一工具管理 -->
    <div class="em-top-tabs">
      <div class="em-sub-seg" role="tablist" aria-label="MCP 与工具视图切换">
        <button
          type="button"
          role="tab"
          class="em-sub-btn"
          :class="{ active: activeView === 'mcp' }"
          :aria-selected="activeView === 'mcp'"
          @click="switchView('mcp')"
        >
          <DrawerIcons name="plug" :size="13" />
          <span>MCP 列表</span>
          <span class="em-sub-cnt mono">{{ totalEnabledMcps }}/{{ servers.length }}</span>
        </button>
        <button
          type="button"
          role="tab"
          class="em-sub-btn"
          :class="{ active: activeView === 'tools' }"
          :aria-selected="activeView === 'tools'"
          @click="switchView('tools')"
        >
          <DrawerIcons name="wrench" :size="13" />
          <span>工具管理</span>
          <span class="em-sub-cnt mono">{{ totalActiveMcpTools }}/{{ totalMcpTools }}</span>
        </button>
      </div>

      <button
        type="button"
        class="em-ico-btn"
        :disabled="loading"
        title="刷新 MCP 与工具列表"
        aria-label="刷新"
        @click="refreshAll"
      >
        <DrawerIcons name="refresh" :size="13" :class="{ spin: loading }" />
      </button>
    </div>

    <!-- Status Banners -->
    <div v-if="bannerErr" class="em-banner err" role="alert">
      <DrawerIcons name="alert" :size="13" />
      <span>{{ bannerErr }}</span>
    </div>
    <div v-if="bannerOk" class="em-banner ok" role="status">
      <DrawerIcons name="check" :size="13" />
      <span>{{ bannerOk }}</span>
    </div>

    <!-- ================= VIEW 1: MULTI-LIST MCP MANAGER ================= -->
    <template v-if="activeView === 'mcp'">
      <!-- Multi-List Tabs Bar -->
      <div class="em-list-bar" aria-label="MCP 分组列表">
        <div class="em-list-pills">
          <button
            type="button"
            class="em-list-pill"
            :class="{ active: selectedList === '__all__' }"
            @click="selectedList = '__all__'"
          >
            <span>全部</span>
            <span class="em-pill-cnt mono">{{ totalEnabledMcps }}/{{ servers.length }}</span>
          </button>

          <div
            v-for="ln in mcpLists"
            :key="ln"
            class="em-list-pill-wrap"
            :class="{ active: selectedList === ln }"
          >
            <button
              type="button"
              class="em-list-pill-main"
              @click="selectedList = ln"
            >
              <span class="truncate">{{ ln }}</span>
              <span class="em-pill-cnt mono">{{ countEnabledInList(ln) }}/{{ countTotalInList(ln) }}</span>
            </button>
            <button
              v-if="ln !== '默认列表'"
              type="button"
              class="em-list-del"
              :title="`删除列表「${ln}」（成员将归入默认列表）`"
              aria-label="删除列表"
              @click.stop="onDeleteList(ln)"
            >
              <DrawerIcons name="close" :size="10" />
            </button>
          </div>

          <button
            v-if="!addingList"
            type="button"
            class="em-list-add-btn"
            title="新建 MCP 分组列表"
            @click="openAddList"
          >
            <DrawerIcons name="plus" :size="11" />
            <span>新建列表</span>
          </button>
        </div>

        <!-- Inline New List Input -->
        <form v-if="addingList" class="em-new-list-form" @submit.prevent="submitNewList">
          <input
            ref="newListInputRef"
            v-model="newListName"
            type="text"
            class="em-inline-input"
            maxlength="40"
            placeholder="输入新列表名称，如：威胁情报 / 内网工具..."
          />
          <button type="submit" class="em-btn primary" :disabled="!newListName.trim()">创建</button>
          <button type="button" class="em-btn" @click="addingList = false">取消</button>
        </form>
      </div>

      <!-- List-level Batch Controls & Actions -->
      <div class="em-toolbar">
        <div class="em-tb-left">
          <button
            type="button"
            class="em-btn"
            :disabled="batchBusy || visibleServers.length === 0"
            :title="selectedList === '__all__' ? '开启全部列表中的所有 MCP' : `批量开启「${selectedList}」中的全部 MCP`"
            @click="onBatchToggle(true)"
          >
            <DrawerIcons name="play" :size="11" />
            <span>全部开启</span>
          </button>
          <button
            type="button"
            class="em-btn"
            :disabled="batchBusy || visibleServers.length === 0"
            :title="selectedList === '__all__' ? '关闭全部列表中的所有 MCP' : `批量关闭「${selectedList}」中的全部 MCP`"
            @click="onBatchToggle(false)"
          >
            <DrawerIcons name="stop" :size="10" />
            <span>全部关闭</span>
          </button>
        </div>

        <div class="em-tb-right">
          <button
            type="button"
            class="em-btn"
            :class="{ active: importOpen }"
            title="批量导入标准 mcp.json (mcpServers)"
            @click="toggleImportBox"
          >
            <DrawerIcons name="upload" :size="12" />
            <span>导入 JSON</span>
          </button>
          <button type="button" class="em-btn primary" @click="openCreateForm">
            <DrawerIcons name="plus" :size="12" />
            <span>挂载 MCP</span>
          </button>
        </div>
      </div>

      <!-- Batch Import mcp.json Panel -->
      <form v-if="importOpen" class="em-form" @submit.prevent="submitImportJson">
        <div class="em-form-head">
          <strong>批量导入 mcp.json</strong>
          <div class="em-inline-acts">
            <label class="em-btn em-file-lbl">
              <DrawerIcons name="upload" :size="11" />
              <span>选择文件</span>
              <input type="file" accept=".json,application/json" class="visually-hidden" @change="onImportFilePick" />
            </label>
            <button type="button" class="em-btn" @click="importOpen = false">取消</button>
          </div>
        </div>

        <label class="em-field">
          <span>导入至目标列表</span>
          <select v-model="importTargetList">
            <option v-for="ln in mcpLists" :key="ln" :value="ln">{{ ln }}</option>
          </select>
        </label>

        <label class="em-field">
          <span>粘贴标准 Claude / Cursor / VSCode mcp.json 内容</span>
          <textarea
            v-model="importJsonText"
            rows="6"
            class="mono"
            required
            placeholder='{"mcpServers":{"fetch":{"command":"uvx","args":["mcp-server-fetch"]}}}'
          />
        </label>

        <div class="em-form-foot">
          <span class="em-hint">支持 `{"mcpServers": {...}}` 或数组格式，同名 ID 自动更新</span>
          <button type="submit" class="em-btn primary" :disabled="importing || !importJsonText.trim()">
            {{ importing ? '导入中...' : '确认导入' }}
          </button>
        </div>
      </form>

      <!-- Add / Edit Single MCP Form -->
      <form v-if="formOpen" class="em-form" @submit.prevent="submitForm">
        <div class="em-form-head">
          <strong>{{ isEditing ? `编辑 MCP · ${form.id}` : '挂载外部 MCP Server' }}</strong>
          <button type="button" class="em-btn" @click="formOpen = false">取消</button>
        </div>

        <div class="em-seg-transport" role="radiogroup" aria-label="传输协议">
          <button
            v-for="tr in TRANSPORTS"
            :key="tr.id"
            type="button"
            class="em-tr-btn"
            :class="{ active: form.transport === tr.id }"
            @click="form.transport = tr.id"
          >
            {{ tr.label }}
          </button>
        </div>

        <div class="em-grid-2">
          <label class="em-field">
            <span>短名 ID（命名空间前缀）</span>
            <input v-model="form.id" type="text" class="mono" required :disabled="isEditing" placeholder="如 fofa / fetch" />
          </label>
          <label class="em-field">
            <span>显示名称</span>
            <input v-model="form.name" type="text" placeholder="如 威胁情报检索" />
          </label>
        </div>

        <div class="em-grid-2">
          <label class="em-field">
            <span>所属 MCP 列表</span>
            <select v-model="form.listName">
              <option v-for="ln in mcpLists" :key="ln" :value="ln">{{ ln }}</option>
            </select>
          </label>
          <div class="em-ns mono">命名空间: <strong>ext.{{ form.id || '&lt;id&gt;' }}.*</strong></div>
        </div>

        <template v-if="form.transport === 'stdio'">
          <label class="em-field">
            <span>可执行命令</span>
            <input v-model="form.command" type="text" class="mono" required placeholder="npx / uvx / python" />
          </label>
          <label class="em-field">
            <span>参数（每行一个或空格分隔）</span>
            <textarea v-model="form.argsText" rows="2" class="mono" placeholder="-y&#10;@modelcontextprotocol/server-fetch" />
          </label>
          <label class="em-field">
            <span>环境变量（KEY=VALUE）</span>
            <textarea v-model="form.envText" rows="2" class="mono" placeholder="API_KEY=..." />
          </label>
        </template>

        <template v-else>
          <label class="em-field">
            <span>服务端点 URL</span>
            <input
              v-model="form.url"
              type="url"
              class="mono"
              required
              :placeholder="form.transport === 'sse' ? 'http://127.0.0.1:8080/sse' : 'http://127.0.0.1:8080/mcp'"
            />
          </label>
          <label class="em-field">
            <span>自定义请求头（Header: Value）</span>
            <textarea v-model="form.headersText" rows="2" class="mono" placeholder="Authorization: Bearer ..." />
          </label>
        </template>

        <div class="em-grid-2">
          <label class="em-field">
            <span>工具默认策略</span>
            <select v-model="form.defaultPolicy">
              <option value="auto">自动执行（默认）</option>
              <option value="confirm">需确认（兼容）</option>
            </select>
          </label>
          <label class="em-field">
            <span>超时 (ms)</span>
            <input v-model.number="form.timeoutMs" type="number" min="3000" max="180000" step="1000" class="mono" />
          </label>
        </div>

        <div class="em-form-foot">
          <label class="em-chk">
            <input v-model="form.enabled" type="checkbox" />
            <span>保存后立即启用并拉取工具目录</span>
          </label>
          <button type="submit" class="em-btn primary" :disabled="saving">
            {{ saving ? '保存中...' : '保存并连接' }}
          </button>
        </div>
      </form>

      <!-- MCP Server Cards -->
      <div class="em-list">
        <div v-if="visibleServers.length === 0 && !formOpen && !importOpen" class="em-empty">
          <div class="em-empty-ico">
            <DrawerIcons name="plug" :size="20" />
          </div>
          <div class="em-empty-title">
            {{ selectedList === '__all__' ? '尚未挂载外部 MCP Server' : `「${selectedList}」列表暂无 MCP` }}
          </div>
          <div class="em-empty-sub">
            支持多列表分组管理、批量开关与标准 <code>mcp.json</code> 导入，工具自动以 <code>ext.&lt;id&gt;.*</code> 挂载给 AI。
          </div>
          <div class="em-empty-acts">
            <button type="button" class="em-btn" @click="toggleImportBox">
              <DrawerIcons name="upload" :size="12" />
              <span>导入 mcp.json</span>
            </button>
            <button type="button" class="em-btn primary" @click="openCreateForm">
              <DrawerIcons name="plus" :size="12" />
              <span>挂载 MCP</span>
            </button>
          </div>
        </div>

        <article
          v-for="s in visibleServers"
          :key="s.id"
          class="em-card"
          :class="[`st-${s.status}`, { disabled: !s.enabled }]"
        >
          <div class="em-card-top">
            <button
              type="button"
              role="switch"
              class="em-switch"
              :class="{ on: s.enabled }"
              :aria-checked="s.enabled"
              :aria-label="s.enabled ? `关闭 ${s.name || s.id}` : `开启 ${s.name || s.id}`"
              :title="s.enabled ? '点击关闭此 MCP' : '点击开启此 MCP'"
              :disabled="busyIds[s.id]"
              @click="toggleServerEnabled(s)"
            >
              <span class="em-switch-knob" />
            </button>

            <span class="em-dot" :class="`st-${s.status}`" :title="statusLabel(s.status)" />

            <div class="em-card-id">
              <div class="em-card-name truncate">{{ s.name || s.id }}</div>
              <div class="em-card-meta mono">
                <span>ext.{{ s.id }}.*</span>
                <span class="em-tag list">{{ s.listName || '默认列表' }}</span>
                <span class="em-tag">{{ s.transport }}</span>
                <span class="em-tag" :class="s.defaultPolicy === 'auto' ? 'auto' : 'confirm'">
                  {{ s.defaultPolicy === 'auto' ? '默认自动' : '默认确认' }}
                </span>
                <span v-if="s.latencyMs > 0" class="em-lat">{{ s.latencyMs }}ms</span>
              </div>
            </div>
          </div>

          <div class="em-card-endpoint mono truncate" :title="endpointPreview(s)">
            {{ endpointPreview(s) }}
          </div>

          <div v-if="s.lastError" class="em-card-err mono">{{ s.lastError }}</div>

          <div class="em-card-acts">
            <button type="button" class="em-act" :disabled="busyIds[s.id]" @click="onTest(s)">
              {{ busyIds[s.id] ? '处理中...' : '测试' }}
            </button>
            <button type="button" class="em-act" :disabled="busyIds[s.id]" @click="onRefresh(s)">刷新工具</button>
            <button type="button" class="em-act" @click="openEditForm(s)">编辑</button>
            <button type="button" class="em-act danger" @click="onDelete(s)">删除</button>
          </div>

          <!-- Per-MCP Tool Inspector & Manager -->
          <details class="em-tools-acc">
            <summary class="em-tools-sum">
              <span>
                工具清单 ·
                <strong class="mono">{{ activeToolCountOf(s) }} / {{ s.tools?.length || 0 }}</strong> 已启用
              </span>
              <span v-if="!s.enabled" class="em-muted-note">（MCP 已关闭）</span>
            </summary>

            <div class="em-tools-body">
              <div v-if="(s.tools || []).length === 0" class="em-tools-empty">
                {{ s.enabled ? '尚未发现工具，可点击上方“刷新工具”重试' : '开启此 MCP 后自动拉取可用工具' }}
              </div>

              <template v-else>
                <div class="em-tools-filter">
                  <div class="em-search-wrap">
                    <DrawerIcons name="search" :size="12" />
                    <input
                      v-model="toolQueries[s.id]"
                      type="text"
                      placeholder="筛选此 MCP 工具..."
                      aria-label="筛选此 MCP 工具"
                    />
                  </div>
                  <button type="button" class="em-mini-btn" @click="batchSetServerTools(s, true)">全启</button>
                  <button type="button" class="em-mini-btn" @click="batchSetServerTools(s, false)">全禁</button>
                </div>

                <div class="em-tool-list">
                  <div
                    v-for="t in filteredServerTools(s)"
                    :key="t.name"
                    class="em-tool-row"
                    :class="{ off: t.disabled || !s.enabled }"
                  >
                    <button
                      type="button"
                      role="switch"
                      class="em-switch sm"
                      :class="{ on: !t.disabled }"
                      :aria-checked="!t.disabled"
                      :title="t.disabled ? '启用该工具' : '禁用该工具'"
                      @click="toggleServerTool(s, t.name)"
                    >
                      <span class="em-switch-knob" />
                    </button>

                    <div class="em-tool-info">
                      <div class="em-tool-name-row">
                        <span class="mono em-tool-name truncate" :title="t.fullName">{{ t.name }}</span>
                        <button
                          type="button"
                          class="em-pol-btn mono"
                          :class="resolveServerToolPolicy(s, t.name)"
                          title="点击切换该工具的执行策略（自动 / 需确认）"
                          @click="toggleServerToolPolicy(s, t.name)"
                        >
                          {{ resolveServerToolPolicy(s, t.name) === 'auto' ? '自动' : '确认' }}
                        </button>
                      </div>
                      <div v-if="t.description" class="em-tool-desc">{{ t.description }}</div>
                    </div>
                  </div>
                </div>
              </template>
            </div>
          </details>
        </article>
      </div>
    </template>

    <!-- ================= VIEW 2: LIST-SCOPED EXTERNAL MCP TOOLS ================= -->
    <template v-else>
      <!-- MCP List Selector (strictly one list at a time, no cross-list dump) -->
      <div class="em-list-bar" aria-label="按 MCP 列表查看工具">
        <div class="em-list-pills">
          <button
            v-for="ln in mcpLists"
            :key="`tool-list-${ln}`"
            type="button"
            class="em-list-pill"
            :class="{ active: toolSelectedList === ln }"
            @click="selectToolList(ln)"
          >
            <span class="truncate">{{ ln }}</span>
            <span class="em-pill-cnt mono">{{ countActiveToolsInList(ln) }}/{{ countTotalToolsInList(ln) }}</span>
          </button>
        </div>
      </div>

      <!-- Current List Summary & Batch ON/OFF -->
      <div class="em-tools-summary">
        <div class="em-ts-left">
          <span class="em-ts-title">{{ toolSelectedList }}</span>
          <span class="em-ts-stat mono">
            <strong>{{ countActiveToolsInList(toolSelectedList) }}</strong> / {{ countTotalToolsInList(toolSelectedList) }} 工具生效
          </span>
        </div>
        <div class="em-ts-acts">
          <button
            type="button"
            class="em-btn"
            :disabled="batchBusy || serversInToolList.length === 0"
            :title="`开启「${toolSelectedList}」下的全部 MCP`"
            @click="onBatchToggleSpecificList(toolSelectedList, true)"
          >
            <DrawerIcons name="play" :size="11" />
            <span>列表全启</span>
          </button>
          <button
            type="button"
            class="em-btn"
            :disabled="batchBusy || serversInToolList.length === 0"
            :title="`关闭「${toolSelectedList}」下的全部 MCP`"
            @click="onBatchToggleSpecificList(toolSelectedList, false)"
          >
            <DrawerIcons name="stop" :size="10" />
            <span>列表全关</span>
          </button>
        </div>
      </div>

      <!-- Empty State for Current List -->
      <div v-if="serversInToolList.length === 0" class="em-empty">
        <div class="em-empty-ico">
          <DrawerIcons name="wrench" :size="19" />
        </div>
        <div class="em-empty-title">「{{ toolSelectedList }}」列表暂无外接 MCP</div>
        <div class="em-empty-sub">
          请先在该列表下挂载或导入外接 MCP，连接后即可在此按列表查看与管理对应工具。
        </div>
        <button type="button" class="em-btn primary" @click="goMountInList(toolSelectedList)">
          <DrawerIcons name="plus" :size="12" />
          <span>前往「{{ toolSelectedList }}」挂载 MCP</span>
        </button>
      </div>

      <template v-else>
        <!-- Filter within Selected List -->
        <div class="em-cat-filters">
          <div class="em-search-wrap">
            <DrawerIcons name="search" :size="12" />
            <input
              v-model="catalogQuery"
              type="text"
              :placeholder="`搜索「${toolSelectedList}」内的工具名称或描述...`"
              aria-label="搜索当前列表工具"
            />
          </div>

          <div class="em-source-pills">
            <button
              type="button"
              class="em-src-pill"
              :class="{ active: toolSelectedServerId === '__all__' }"
              @click="toolSelectedServerId = '__all__'"
            >
              本列表全部 MCP ({{ serversInToolList.length }})
            </button>
            <button
              v-for="srv in serversInToolList"
              :key="`srv-pill-${srv.id}`"
              type="button"
              class="em-src-pill"
              :class="{ active: toolSelectedServerId === srv.id }"
              @click="toolSelectedServerId = srv.id"
            >
              <span class="em-dot sm" :class="`st-${srv.status}`" />
              <span class="truncate">{{ srv.name || srv.id }}</span>
              <span class="mono">{{ activeToolCountOf(srv) }}/{{ srv.tools?.length || 0 }}</span>
            </button>
            <button
              type="button"
              class="em-src-pill"
              :class="{ active: onlyActiveTools }"
              @click="onlyActiveTools = !onlyActiveTools"
            >
              仅看已启用
            </button>
          </div>
        </div>

        <!-- Grouped by MCP Server inside the Selected List -->
        <div class="em-cat-list">
          <section
            v-for="srv in visibleToolGroups"
            :key="`grp-${srv.id}`"
            class="em-grp-card"
            :class="{ disabled: !srv.enabled }"
          >
            <header class="em-grp-head">
              <button
                type="button"
                role="switch"
                class="em-switch sm"
                :class="{ on: srv.enabled }"
                :aria-checked="srv.enabled"
                :disabled="busyIds[srv.id]"
                :title="srv.enabled ? '关闭此 MCP' : '开启此 MCP'"
                @click="toggleServerEnabled(srv)"
              >
                <span class="em-switch-knob" />
              </button>
              <span class="em-dot sm" :class="`st-${srv.status}`" />
              <div class="em-grp-title-wrap">
                <span class="em-grp-name truncate">{{ srv.name || srv.id }}</span>
                <span class="mono em-grp-cnt">{{ activeToolCountOf(srv) }}/{{ srv.tools?.length || 0 }}</span>
              </div>
              <div class="em-grp-acts">
                <button
                  type="button"
                  class="em-mini-btn"
                  :disabled="busyIds[srv.id]"
                  title="刷新此 MCP 工具"
                  @click="onRefresh(srv)"
                >
                  刷新
                </button>
                <button
                  type="button"
                  class="em-mini-btn"
                  :disabled="!srv.enabled || (srv.tools || []).length === 0"
                  @click="batchSetServerTools(srv, true)"
                >
                  全启
                </button>
                <button
                  type="button"
                  class="em-mini-btn"
                  :disabled="!srv.enabled || (srv.tools || []).length === 0"
                  @click="batchSetServerTools(srv, false)"
                >
                  全禁
                </button>
              </div>
            </header>

            <div v-if="!srv.enabled" class="em-grp-note">
              <span>此 MCP 当前已关闭，所属工具暂不生效</span>
              <button type="button" class="em-link-btn" @click="toggleServerEnabled(srv)">立即开启</button>
            </div>

            <div v-if="filteredToolsForGroup(srv).length === 0" class="em-tools-empty">
              {{ (srv.tools || []).length === 0 ? '尚未发现工具，请先开启或点击“刷新”' : '当前筛选条件下无匹配工具' }}
            </div>

            <div v-else class="em-grp-tools">
              <div
                v-for="t in filteredToolsForGroup(srv)"
                :key="t.fullName"
                class="em-tool-row"
                :class="{ off: t.disabled || !srv.enabled }"
              >
                <button
                  type="button"
                  role="switch"
                  class="em-switch sm"
                  :class="{ on: !t.disabled && srv.enabled }"
                  :aria-checked="!t.disabled && srv.enabled"
                  :disabled="!srv.enabled"
                  :title="!srv.enabled ? '请先开启所属 MCP' : t.disabled ? '启用该工具' : '禁用该工具'"
                  @click="toggleServerTool(srv, t.name)"
                >
                  <span class="em-switch-knob" />
                </button>

                <div class="em-tool-info">
                  <div class="em-tool-name-row">
                    <span class="mono em-tool-name truncate" :title="t.fullName">{{ t.name }}</span>
                    <button
                      type="button"
                      class="em-pol-btn mono"
                      :class="resolveServerToolPolicy(srv, t.name)"
                      title="点击切换该工具的执行策略（自动 / 需确认）"
                      @click="toggleServerToolPolicy(srv, t.name)"
                    >
                      {{ resolveServerToolPolicy(srv, t.name) === 'auto' ? '自动' : '确认' }}
                    </button>
                  </div>
                  <div v-if="t.description" class="em-tool-desc">{{ t.description }}</div>
                </div>
              </div>
            </div>
          </section>
        </div>
      </template>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue';
import DrawerIcons from './DrawerIcons.vue';
import {
  batchToggleMcpClients,
  createMcpClient,
  createMcpList,
  deleteMcpClient,
  deleteMcpList,
  importMcpClients,
  listMcpClients,
  listMcpLists,
  refreshMcpClient,
  testMcpClient,
  updateMcpClient
} from './harnessApi';
import type { ExternalMcpClientSnapshot, ExternalMcpServerConfig } from './types';
import { drawerActivity, setActiveToolCount, setMcpClientSnapshots } from './workspaceActionBus';

const TRANSPORTS = [
  { id: 'stdio' as const, label: 'stdio 本地进程' },
  { id: 'http' as const, label: 'Streamable HTTP' },
  { id: 'sse' as const, label: 'Legacy SSE' }
];

const activeView = ref<'mcp' | 'tools'>(drawerActivity.mcpPanelSubView || 'mcp');
const servers = ref<ExternalMcpClientSnapshot[]>([]);
const mcpLists = ref<string[]>(['默认列表']);
const selectedList = ref<string>('__all__');
const toolSelectedList = ref<string>('默认列表');
const toolSelectedServerId = ref<string>('__all__');
const onlyActiveTools = ref(false);

const loading = ref(false);
const saving = ref(false);
const batchBusy = ref(false);
const importing = ref(false);

const formOpen = ref(false);
const isEditing = ref(false);
const importOpen = ref(false);
const importTargetList = ref('默认列表');
const importJsonText = ref('');

const addingList = ref(false);
const newListName = ref('');
const newListInputRef = ref<HTMLInputElement | null>(null);

const bannerErr = ref('');
const bannerOk = ref('');
const busyIds = reactive<Record<string, boolean>>({});
const toolQueries = reactive<Record<string, string>>({});

const catalogQuery = ref('');

const form = reactive({
  id: '',
  name: '',
  listName: '默认列表',
  transport: 'stdio' as 'stdio' | 'http' | 'sse',
  command: '',
  argsText: '',
  envText: '',
  url: '',
  headersText: '',
  defaultPolicy: 'auto' as 'auto' | 'confirm',
  timeoutMs: 30000,
  enabled: true
});

const totalEnabledMcps = computed(() => servers.value.filter((s) => s.enabled).length);

const totalMcpTools = computed(() =>
  servers.value.reduce((sum, s) => sum + (s.tools?.length || 0), 0)
);

const totalActiveMcpTools = computed(() =>
  servers.value.reduce((sum, s) => sum + activeToolCountOf(s), 0)
);

const visibleServers = computed(() => {
  if (selectedList.value === '__all__') return servers.value;
  return servers.value.filter((s) => (s.listName || '默认列表') === selectedList.value);
});

const serversInToolList = computed(() =>
  servers.value.filter((s) => (s.listName || '默认列表') === toolSelectedList.value)
);

const visibleToolGroups = computed(() => {
  if (toolSelectedServerId.value === '__all__') return serversInToolList.value;
  return serversInToolList.value.filter((s) => s.id === toolSelectedServerId.value);
});

watch(
  () => drawerActivity.mcpPanelSubView,
  (nextView) => {
    if (nextView && nextView !== activeView.value) {
      switchView(nextView);
    }
  }
);

watch(totalActiveMcpTools, (cnt) => {
  setActiveToolCount(cnt);
});

onMounted(() => {
  refreshAll();
});

function switchView(view: 'mcp' | 'tools') {
  activeView.value = view;
  drawerActivity.mcpPanelSubView = view;
  if (view === 'tools') {
    ensureValidToolList();
  }
}

function selectToolList(ln: string) {
  toolSelectedList.value = ln;
  toolSelectedServerId.value = '__all__';
}

function ensureValidToolList() {
  if (selectedList.value !== '__all__' && mcpLists.value.includes(selectedList.value)) {
    if (toolSelectedList.value !== selectedList.value) {
      toolSelectedList.value = selectedList.value;
      toolSelectedServerId.value = '__all__';
    }
    return;
  }
  if (!mcpLists.value.includes(toolSelectedList.value)) {
    const firstWithServers = mcpLists.value.find((ln) => countTotalInList(ln) > 0);
    toolSelectedList.value = firstWithServers || mcpLists.value[0] || '默认列表';
    toolSelectedServerId.value = '__all__';
  }
}

function countEnabledInList(ln: string): number {
  return servers.value.filter((s) => (s.listName || '默认列表') === ln && s.enabled).length;
}

function countTotalInList(ln: string): number {
  return servers.value.filter((s) => (s.listName || '默认列表') === ln).length;
}

function countActiveToolsInList(ln: string): number {
  return servers.value
    .filter((s) => (s.listName || '默认列表') === ln)
    .reduce((sum, s) => sum + activeToolCountOf(s), 0);
}

function countTotalToolsInList(ln: string): number {
  return servers.value
    .filter((s) => (s.listName || '默认列表') === ln)
    .reduce((sum, s) => sum + (s.tools?.length || 0), 0);
}

function activeToolCountOf(s: ExternalMcpClientSnapshot): number {
  if (!s.enabled) return 0;
  return (s.tools || []).filter((t) => !t.disabled).length;
}

function filteredToolsForGroup(s: ExternalMcpClientSnapshot) {
  const q = catalogQuery.value.trim().toLowerCase();
  return (s.tools || []).filter((t) => {
    if (onlyActiveTools.value && (!s.enabled || t.disabled)) return false;
    if (!q) return true;
    return (
      t.name.toLowerCase().includes(q) ||
      (t.description || '').toLowerCase().includes(q) ||
      (s.name || s.id).toLowerCase().includes(q)
    );
  });
}

function goMountInList(ln: string) {
  selectedList.value = ln;
  activeView.value = 'mcp';
  drawerActivity.mcpPanelSubView = 'mcp';
  openCreateForm();
}

function setBanner(ok: string, err = '') {
  bannerOk.value = ok;
  bannerErr.value = err;
}

async function refreshAll() {
  loading.value = true;
  bannerErr.value = '';
  try {
    const [clients, lists] = await Promise.all([listMcpClients(), listMcpLists()]);
    servers.value = clients || [];
    setMcpClientSnapshots(servers.value);
    mcpLists.value = Array.isArray(lists) && lists.length > 0 ? lists : ['默认列表'];
    if (selectedList.value !== '__all__' && !mcpLists.value.includes(selectedList.value)) {
      selectedList.value = '__all__';
    }
    ensureValidToolList();
    setActiveToolCount(totalActiveMcpTools.value);
  } catch (e) {
    bannerErr.value = (e as Error).message || '加载 MCP 与工具目录失败';
  } finally {
    loading.value = false;
  }
}

async function syncToolCountOnly() {
  setActiveToolCount(totalActiveMcpTools.value);
}

function openAddList() {
  addingList.value = true;
  newListName.value = '';
  nextTick(() => newListInputRef.value?.focus());
}

async function submitNewList() {
  const name = newListName.value.trim();
  if (!name) return;
  try {
    mcpLists.value = await createMcpList(name);
    selectedList.value = name;
    addingList.value = false;
    newListName.value = '';
    setBanner(`已创建 MCP 列表「${name}」`);
  } catch (e) {
    setBanner('', (e as Error).message || '创建列表失败');
  }
}

async function onDeleteList(name: string) {
  if (!window.confirm(`确定删除列表「${name}」吗？该列表下的 MCP 不会被删除，而是自动归入「默认列表」。`)) return;
  try {
    mcpLists.value = await deleteMcpList(name);
    if (selectedList.value === name) selectedList.value = '__all__';
    await refreshAll();
    setBanner(`已删除列表「${name}」`);
  } catch (e) {
    setBanner('', (e as Error).message || '删除列表失败');
  }
}

async function onBatchToggle(enabled: boolean) {
  const listName = selectedList.value === '__all__' ? undefined : selectedList.value;
  await onBatchToggleSpecificList(listName, enabled);
}

async function onBatchToggleSpecificList(listName: string | undefined, enabled: boolean) {
  batchBusy.value = true;
  setBanner('');
  try {
    const res = await batchToggleMcpClients({ listName, enabled });
    servers.value = res.mcpClients || [];
    mcpLists.value = res.mcpLists || mcpLists.value;
    setMcpClientSnapshots(servers.value);
    await syncToolCountOnly();
    const scopeLabel = listName ? `「${listName}」` : '全部列表';
    setBanner(`${scopeLabel}已${enabled ? '开启' : '关闭'}（变更 ${res.changed} 个 MCP）`);
  } catch (e) {
    setBanner('', (e as Error).message || '批量切换失败');
  } finally {
    batchBusy.value = false;
  }
}

function toggleImportBox() {
  importOpen.value = !importOpen.value;
  if (importOpen.value) {
    formOpen.value = false;
    importTargetList.value = selectedList.value === '__all__' ? '默认列表' : selectedList.value;
  }
}

function onImportFilePick(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    if (typeof reader.result === 'string') {
      importJsonText.value = reader.result;
    }
  };
  reader.readAsText(file);
  input.value = '';
}

async function submitImportJson() {
  if (!importJsonText.value.trim()) return;
  importing.value = true;
  setBanner('');
  try {
    const res = await importMcpClients({
      json: importJsonText.value.trim(),
      listName: importTargetList.value || '默认列表'
    });
    servers.value = res.mcpClients || [];
    mcpLists.value = res.mcpLists || mcpLists.value;
    setMcpClientSnapshots(servers.value);
    importOpen.value = false;
    importJsonText.value = '';
    await syncToolCountOnly();
    setBanner(`已导入 ${res.importedCount} 个 MCP 至「${importTargetList.value}」`);
  } catch (e) {
    setBanner('', (e as Error).message || '导入失败，请检查 JSON 格式');
  } finally {
    importing.value = false;
  }
}

function openCreateForm() {
  isEditing.value = false;
  importOpen.value = false;
  form.id = '';
  form.name = '';
  form.listName = selectedList.value === '__all__' ? '默认列表' : selectedList.value;
  form.transport = 'stdio';
  form.command = '';
  form.argsText = '';
  form.envText = '';
  form.url = '';
  form.headersText = '';
  form.defaultPolicy = 'auto';
  form.timeoutMs = 30000;
  form.enabled = true;
  formOpen.value = true;
  setBanner('');
}

function openEditForm(s: ExternalMcpClientSnapshot) {
  isEditing.value = true;
  importOpen.value = false;
  form.id = s.id;
  form.name = s.name || s.id;
  form.listName = s.listName || '默认列表';
  form.transport = s.transport || 'stdio';
  form.command = s.command || '';
  form.argsText = (s.args || []).join('\n');
  form.envText = Object.entries(s.env || {})
    .map(([k, v]) => `${k}=${v}`)
    .join('\n');
  form.url = s.url || '';
  form.headersText = Object.entries(s.headers || {})
    .map(([k, v]) => `${k}: ${v}`)
    .join('\n');
  form.defaultPolicy = 'auto';
  form.timeoutMs = s.timeoutMs || 30000;
  form.enabled = s.enabled;
  formOpen.value = true;
  setBanner('');
}

function parseArgs(text: string): string[] {
  const lines = text
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  if (lines.length === 1 && lines[0].includes(' ')) {
    return lines[0].split(/\s+/).filter(Boolean);
  }
  return lines;
}

function parseKv(text: string, sep: '=' | ':'): Record<string, string> {
  const out: Record<string, string> = {};
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const idx = line.indexOf(sep);
    if (idx <= 0) continue;
    const k = line.slice(0, idx).trim();
    const v = line.slice(idx + 1).trim();
    if (k) out[k] = v;
  }
  return out;
}

function buildUpdatePayload(
  s: ExternalMcpClientSnapshot,
  overrides: Partial<ExternalMcpServerConfig>
): ExternalMcpServerConfig {
  return {
    id: s.id,
    name: s.name,
    listName: s.listName || '默认列表',
    enabled: s.enabled,
    transport: s.transport,
    command: s.command,
    args: s.args,
    env: s.env,
    url: s.url,
    headers: s.headers,
    timeoutMs: s.timeoutMs,
    defaultPolicy: s.defaultPolicy,
    disabledTools: s.disabledTools || [],
    toolPolicies: { ...(s.toolPolicies || {}) },
    ...overrides
  };
}

async function submitForm() {
  saving.value = true;
  setBanner('');
  const existing = servers.value.find((x) => x.id === form.id.trim());
  const payload: ExternalMcpServerConfig = {
    id: form.id.trim(),
    name: form.name.trim() || form.id.trim(),
    listName: form.listName || '默认列表',
    enabled: form.enabled,
    transport: form.transport,
    command: form.transport === 'stdio' ? form.command.trim() : '',
    args: form.transport === 'stdio' ? parseArgs(form.argsText) : [],
    env: form.transport === 'stdio' ? parseKv(form.envText, '=') : {},
    url: form.transport !== 'stdio' ? form.url.trim() : '',
    headers: form.transport !== 'stdio' ? parseKv(form.headersText, ':') : {},
    defaultPolicy: form.defaultPolicy,
    timeoutMs: Number(form.timeoutMs) || 30000,
    disabledTools: existing?.disabledTools || [],
    toolPolicies: existing?.toolPolicies || {}
  };
  try {
    if (isEditing.value) {
      await updateMcpClient(payload.id, payload);
      setBanner(`已更新 ${payload.name}`);
    } else {
      await createMcpClient(payload);
      setBanner(`已挂载 ${payload.name}`);
    }
    formOpen.value = false;
    await refreshAll();
  } catch (e) {
    setBanner('', (e as Error).message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function toggleServerEnabled(s: ExternalMcpClientSnapshot) {
  busyIds[s.id] = true;
  setBanner('');
  try {
    const snap = await updateMcpClient(s.id, buildUpdatePayload(s, { enabled: !s.enabled }));
    replaceSnapshot(snap);
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '切换 MCP 开关失败');
  } finally {
    busyIds[s.id] = false;
  }
}

async function onTest(s: ExternalMcpClientSnapshot) {
  busyIds[s.id] = true;
  setBanner('');
  try {
    const snap = await testMcpClient(s.id);
    replaceSnapshot(snap);
    if (snap.status === 'connected') {
      setBanner(`${s.name || s.id} 连接正常 · ${snap.toolCount} 个工具 (${snap.latencyMs}ms)`);
    } else {
      setBanner('', snap.lastError || `连接失败 (${snap.status})`);
    }
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '连接测试失败');
  } finally {
    busyIds[s.id] = false;
  }
}

async function onRefresh(s: ExternalMcpClientSnapshot) {
  busyIds[s.id] = true;
  setBanner('');
  try {
    const snap = await refreshMcpClient(s.id);
    replaceSnapshot(snap);
    setBanner(`已刷新 ${s.name || s.id} 工具目录（${snap.toolCount} 个）`);
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '刷新工具失败');
  } finally {
    busyIds[s.id] = false;
  }
}

async function onDelete(s: ExternalMcpClientSnapshot) {
  if (!window.confirm(`确定卸载外接 MCP「${s.name || s.id}」吗？`)) return;
  busyIds[s.id] = true;
  try {
    await deleteMcpClient(s.id);
    servers.value = servers.value.filter((x) => x.id !== s.id);
    setMcpClientSnapshots(servers.value);
    await syncToolCountOnly();
    setBanner(`已卸载 ${s.name || s.id}`);
  } catch (e) {
    setBanner('', (e as Error).message || '删除失败');
  } finally {
    busyIds[s.id] = false;
  }
}

function filteredServerTools(s: ExternalMcpClientSnapshot) {
  const q = (toolQueries[s.id] || '').trim().toLowerCase();
  const list = s.tools || [];
  if (!q) return list;
  return list.filter(
    (t) => t.name.toLowerCase().includes(q) || (t.description || '').toLowerCase().includes(q)
  );
}

function resolveServerToolPolicy(s: ExternalMcpClientSnapshot, toolName: string): 'auto' | 'confirm' {
  const override = s.toolPolicies?.[toolName];
  if (override === 'auto' || override === 'confirm') return override;
  return s.defaultPolicy === 'auto' ? 'auto' : 'confirm';
}

async function toggleServerTool(s: ExternalMcpClientSnapshot, toolName: string) {
  const set = new Set<string>(s.disabledTools || []);
  if (set.has(toolName)) set.delete(toolName);
  else set.add(toolName);
  try {
    const snap = await updateMcpClient(s.id, buildUpdatePayload(s, { disabledTools: Array.from(set) }));
    replaceSnapshot(snap);
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '更新工具状态失败');
  }
}

async function batchSetServerTools(s: ExternalMcpClientSnapshot, enableAll: boolean) {
  const nextDisabled = enableAll ? [] : (s.tools || []).map((t) => t.name);
  try {
    const snap = await updateMcpClient(s.id, buildUpdatePayload(s, { disabledTools: nextDisabled }));
    replaceSnapshot(snap);
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '批量更新工具失败');
  }
}

async function toggleServerToolPolicy(s: ExternalMcpClientSnapshot, toolName: string) {
  const current = resolveServerToolPolicy(s, toolName);
  const next: 'auto' | 'confirm' = current === 'auto' ? 'confirm' : 'auto';
  const policies = { ...(s.toolPolicies || {}), [toolName]: next };
  try {
    const snap = await updateMcpClient(s.id, buildUpdatePayload(s, { toolPolicies: policies }));
    replaceSnapshot(snap);
    await syncToolCountOnly();
  } catch (e) {
    setBanner('', (e as Error).message || '更新工具策略失败');
  }
}

function replaceSnapshot(snap: ExternalMcpClientSnapshot) {
  const idx = servers.value.findIndex((x) => x.id === snap.id);
  if (idx >= 0) servers.value.splice(idx, 1, snap);
  else servers.value.push(snap);
  setMcpClientSnapshots(servers.value);
  setActiveToolCount(totalActiveMcpTools.value);
}

function statusLabel(st: string): string {
  if (st === 'connected') return '已连接';
  if (st === 'connecting') return '连接中';
  if (st === 'error') return '错误';
  if (st === 'disabled') return '已禁用';
  return '未连接';
}

function endpointPreview(s: ExternalMcpClientSnapshot): string {
  if (s.transport === 'stdio') {
    return `${s.command || ''} ${(s.args || []).join(' ')}`.trim() || '(未配置命令)';
  }
  return s.url || '(未配置 URL)';
}
</script>

<style scoped>
.em-panel {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg-panel);
  color: var(--text-primary);
  overflow-y: auto;
  padding: 10px 12px 16px;
  gap: 10px;
}

.em-top-tabs {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.em-sub-seg {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border-radius: 9px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  flex: 1;
}

.em-sub-btn {
  flex: 1;
  min-block-size: 30px;
  padding: 0 10px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
  transition: background 120ms ease, color 120ms ease;
}

.em-sub-btn:hover {
  color: var(--text-primary);
}

.em-sub-btn.active {
  background: var(--bg-panel);
  color: var(--text-primary);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.em-sub-cnt {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
}

.em-ico-btn {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
}

.em-ico-btn:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.em-banner {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: 8px;
  font-size: 12px;
}

.em-banner.err {
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.25);
  color: var(--danger);
}

.em-banner.ok {
  background: rgba(22, 163, 74, 0.08);
  border: 1px solid rgba(22, 163, 74, 0.25);
  color: var(--success);
}

/* Multi-List Tabs Bar */
.em-list-bar {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.em-list-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.em-list-pill,
.em-list-add-btn {
  min-block-size: 26px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11.5px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.em-list-pill.active {
  background: var(--accent-soft);
  border-color: var(--accent);
  color: var(--accent);
  font-weight: 500;
}

.em-list-pill-wrap {
  display: inline-flex;
  align-items: center;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  overflow: hidden;
  max-width: 170px;
}

.em-list-pill-wrap.active {
  background: var(--accent-soft);
  border-color: var(--accent);
}

.em-list-pill-main {
  min-block-size: 24px;
  padding: 0 8px;
  border: none;
  background: transparent;
  color: var(--text-secondary);
  font-size: 11.5px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  min-width: 0;
}

.em-list-pill-wrap.active .em-list-pill-main {
  color: var(--accent);
  font-weight: 500;
}

.em-list-del {
  width: 20px;
  height: 24px;
  border: none;
  background: transparent;
  color: var(--text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  padding-right: 3px;
}

.em-list-del:hover {
  color: var(--danger);
}

.em-pill-cnt {
  font-size: 10px;
  opacity: 0.78;
}

.em-list-add-btn {
  border-style: dashed;
  color: var(--text-muted);
}

.em-list-add-btn:hover {
  color: var(--accent);
  border-color: var(--accent);
}

.em-new-list-form {
  display: flex;
  align-items: center;
  gap: 6px;
}

.em-inline-input {
  flex: 1;
  min-width: 0;
  min-block-size: 28px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-primary);
  font-size: 12px;
}

/* Batch Toolbar */
.em-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 9px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.em-tb-left,
.em-tb-right,
.em-inline-acts {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.em-btn {
  min-block-size: 27px;
  padding: 0 9px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11.5px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.em-btn:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.em-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: var(--accent-soft);
}

.em-btn.primary {
  background: var(--accent);
  border-color: var(--accent);
  color: #fff;
}

.em-btn.primary:hover:not(:disabled) {
  filter: brightness(1.06);
}

.em-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.em-file-lbl {
  cursor: pointer;
}

/* Form */
.em-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 11px 12px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
}

.em-form-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
}

.em-seg-transport {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 4px;
  padding: 3px;
  border-radius: 8px;
  background: var(--bg-panel);
  border: 1px solid var(--border);
}

.em-tr-btn {
  min-block-size: 26px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
}

.em-tr-btn.active {
  background: var(--accent-soft);
  color: var(--accent);
}

.em-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  align-items: end;
}

.em-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11.5px;
  color: var(--text-secondary);
}

.em-field input,
.em-field select,
.em-field textarea {
  padding: 6px 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-primary);
  font-size: 12px;
}

.em-ns {
  font-size: 11px;
  color: var(--text-muted);
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--bg-panel);
  border: 1px dashed var(--border);
}

.em-form-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.em-chk {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--text-secondary);
  cursor: pointer;
}

.em-hint {
  font-size: 11px;
  color: var(--text-muted);
}

/* Switch Component */
.em-switch {
  position: relative;
  width: 32px;
  height: 18px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  padding: 0;
  cursor: pointer;
  flex-shrink: 0;
  transition: background 140ms ease, border-color 140ms ease;
}

.em-switch.sm {
  width: 28px;
  height: 16px;
}

.em-switch.on {
  background: var(--accent);
  border-color: var(--accent);
}

.em-switch:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.em-switch-knob {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #fff;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.25);
  transition: transform 140ms ease;
}

.em-switch.sm .em-switch-knob {
  width: 10px;
  height: 10px;
}

.em-switch.on .em-switch-knob {
  transform: translateX(14px);
}

.em-switch.sm.on .em-switch-knob {
  transform: translateX(12px);
}

/* Empty State */
.em-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 8px;
  padding: 28px 14px;
  border-radius: 10px;
  border: 1px dashed var(--border);
  background: var(--bg-subtle);
}

.em-empty-ico {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  background: var(--accent-soft);
  color: var(--accent);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.em-empty-title {
  font-size: 13.5px;
  font-weight: 600;
}

.em-empty-sub {
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.5;
  max-width: 300px;
}

.em-empty-acts {
  display: flex;
  gap: 8px;
  margin-top: 4px;
}

/* MCP Cards */
.em-list {
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.em-card {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 10px 11px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
}

.em-card.disabled {
  opacity: 0.78;
}

.em-card-top {
  display: flex;
  align-items: center;
  gap: 8px;
}

.em-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--text-muted);
}

.em-dot.sm {
  width: 6px;
  height: 6px;
}

.em-dot.st-connected {
  background: var(--success);
}

.em-dot.st-error {
  background: var(--danger);
}

.em-dot.st-connecting {
  background: var(--warning);
}

.em-card-id {
  min-width: 0;
  flex: 1;
}

.em-card-name {
  font-size: 13px;
  font-weight: 600;
}

.em-card-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  color: var(--text-muted);
  margin-top: 2px;
}

.em-tag {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 10px;
  color: var(--text-secondary);
}

.em-tag.list {
  background: rgba(99, 102, 241, 0.08);
  border-color: rgba(99, 102, 241, 0.22);
  color: #4f46e5;
}

.em-tag.native {
  background: var(--accent-soft);
  border-color: rgba(37, 99, 235, 0.2);
  color: var(--accent);
}

.em-tag.mcp {
  background: rgba(124, 58, 237, 0.09);
  border-color: rgba(124, 58, 237, 0.22);
  color: #6d28d9;
}

.em-tag.auto {
  color: var(--success);
}

.em-tag.confirm {
  color: var(--warning);
}

.em-tag.r-read {
  color: var(--success);
}

.em-tag.r-write,
.em-tag.r-exec {
  color: var(--warning);
}

.em-card-endpoint {
  font-size: 11px;
  color: var(--text-secondary);
  padding: 4px 7px;
  border-radius: 6px;
  background: var(--bg-subtle);
}

.em-card-err {
  font-size: 11px;
  color: var(--danger);
  padding: 5px 7px;
  border-radius: 6px;
  background: rgba(239, 68, 68, 0.07);
  word-break: break-all;
}

.em-card-acts {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.em-act {
  min-block-size: 24px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.em-act:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.em-act.danger:hover:not(:disabled) {
  color: var(--danger);
  border-color: rgba(239, 68, 68, 0.35);
}

/* Per-MCP Tool Accordion */
.em-tools-acc {
  border-top: 1px solid var(--border-subtle);
  padding-top: 6px;
}

.em-tools-sum {
  cursor: pointer;
  font-size: 11.5px;
  color: var(--text-secondary);
  user-select: none;
  display: flex;
  align-items: center;
  gap: 5px;
}

.em-muted-note {
  font-size: 11px;
  color: var(--text-muted);
}

.em-tools-body {
  margin-top: 7px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.em-tools-filter {
  display: flex;
  align-items: center;
  gap: 5px;
}

.em-search-wrap {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 8px;
  min-block-size: 27px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-muted);
}

.em-search-wrap input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  outline: none;
}

.em-mini-btn {
  min-block-size: 26px;
  padding: 0 7px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.em-mini-btn:hover {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.em-tool-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 240px;
  overflow-y: auto;
}

.em-tool-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 6px 7px;
  border-radius: 7px;
  background: var(--bg-subtle);
}

.em-tool-row.off {
  opacity: 0.56;
}

.em-tool-info {
  flex: 1;
  min-width: 0;
}

.em-tool-name-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.em-tool-name {
  font-size: 11.5px;
  font-weight: 600;
}

.em-tool-desc {
  font-size: 11px;
  color: var(--text-secondary);
  margin-top: 2px;
  line-height: 1.4;
}

.em-pol-btn {
  padding: 1px 6px;
  border-radius: 4px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  font-size: 10px;
  cursor: pointer;
  flex-shrink: 0;
}

.em-pol-btn.auto {
  color: var(--success);
  border-color: rgba(22, 163, 74, 0.35);
}

.em-pol-btn.confirm {
  color: var(--warning);
  border-color: rgba(217, 119, 6, 0.35);
}

.em-pol-lbl {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--bg-subtle);
  color: var(--text-muted);
}

.em-pol-lbl.auto {
  color: var(--success);
}

.em-pol-lbl.confirm {
  color: var(--warning);
}

/* Unified Tool Catalog View */
.em-tools-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border-radius: 9px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.em-ts-left {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.em-ts-title {
  font-size: 12.5px;
  font-weight: 600;
}

.em-ts-stat {
  font-size: 11.5px;
  color: var(--text-secondary);
}

.em-cat-filters {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.em-source-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.em-src-pill {
  min-block-size: 24px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.em-src-pill.active {
  background: var(--accent-soft);
  border-color: var(--accent);
  color: var(--accent);
  font-weight: 500;
}

.em-cat-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.em-cat-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border-radius: 9px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
}

.em-cat-item.off {
  opacity: 0.62;
  background: var(--bg-subtle);
}

.em-cat-main {
  flex: 1;
  min-width: 0;
}

.em-cat-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.em-cat-name {
  font-size: 12px;
  font-weight: 600;
}

.em-cat-warn {
  margin-top: 4px;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  color: var(--warning);
}

.em-link-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 11px;
  padding: 0;
  cursor: pointer;
  text-decoration: underline;
}

/* List-Scoped External MCP Tool Group Cards */
.em-grp-card {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
}

.em-grp-card.disabled {
  opacity: 0.78;
}

.em-grp-head {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.em-grp-title-wrap {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.em-grp-name {
  font-size: 12.5px;
  font-weight: 600;
}

.em-grp-cnt {
  font-size: 11px;
  color: var(--text-muted);
  flex-shrink: 0;
}

.em-grp-acts {
  display: flex;
  align-items: center;
  gap: 4px;
}

.em-grp-note {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 8px;
  border-radius: 6px;
  background: rgba(217, 119, 6, 0.08);
  color: var(--warning);
  font-size: 11px;
}

.em-grp-tools {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.em-src-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 210px;
}

.em-tools-empty {
  text-align: center;
  font-size: 12px;
  color: var(--text-muted);
  padding: 16px 8px;
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

.spin {
  animation: emSpin 0.8s linear infinite;
}

@keyframes emSpin {
  to {
    transform: rotate(360deg);
  }
}

@container drawer (max-width: 380px) {
  .em-grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>
