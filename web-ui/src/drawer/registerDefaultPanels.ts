import AiHarnessPanel from './AiHarnessPanel.vue';
import ExternalMcpPanel from './ExternalMcpPanel.vue';
import SkillManagerPanel from './SkillManagerPanel.vue';
import { registerPanel } from './useRightDrawer';
import { drawerActivity, enabledMcpCount, enabledSkillCount } from './workspaceActionBus';

let registered = false;

export function registerDefaultDrawerPanels() {
  if (registered) return;
  registered = true;

  registerPanel({
    id: 'ai-harness',
    title: 'AI 助手',
    order: 10,
    badge: () => {
      if (drawerActivity.awaitingConfirm) return '待批';
      if (drawerActivity.running) return 'RUN';
      return undefined;
    },
    component: AiHarnessPanel
  });

  registerPanel({
    id: 'external-mcp',
    title: 'MCP / 工具',
    order: 20,
    badge: () => {
      const n = enabledMcpCount();
      return n > 0 ? n : undefined;
    },
    component: ExternalMcpPanel
  });

  registerPanel({
    id: 'skills',
    title: 'Skills',
    order: 30,
    badge: () => {
      const n = enabledSkillCount();
      return n > 0 ? n : undefined;
    },
    component: SkillManagerPanel
  });
}
