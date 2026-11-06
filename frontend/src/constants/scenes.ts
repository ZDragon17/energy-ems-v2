/**
 * 业务场景定义（登录后场景选择页 + 侧栏菜单过滤的唯一事实源）。
 *
 * 场景 = 一组功能模块 + 菜单树里的一个一级分组；模块码与后端 ModuleCatalog 对齐，
 * 菜单分组 path 与 sys_menu 种子对齐（/storage-group、/evcs、/vpp、/platform 等）。
 * 新增场景：这里加一条 + sys_menu 加一级目录 + 模块注册表加码，三处一致即可生效。
 */

/** 场景键（同时用作 localStorage 记忆值） */
export type SceneKey = 'storage' | 'evcs' | 'vpp' | 'platform'

export interface SceneDef {
  key: SceneKey
  /** 卡片标题 / 顶部切换器文案 */
  name: string
  /** 一句话业务定位（卡片副标题） */
  tagline: string
  /** Element Plus 图标组件名（main.ts 已全局注册全部图标） */
  icon: string
  /** 菜单树一级目录 path（带前导 /），侧栏按此过滤 */
  groups: string[]
  /** 开通判定：任一模块命中即视为已开通该场景 */
  modules: string[]
  /** 场景落地页 */
  home: string
  /**
   * 逻辑归属路径（不属于本场景菜单分组、但页面语义属于它）。
   * 例：/dashboard（首页概览）展示的是工商储指标，菜单上放在「通用」区，
   * 但点开它时顶栏场景应回到工商储，否则会出现「页面是工商储、顶栏写光储充」的错位。
   */
  aliases?: string[]
  /** 卡片主题色（仅用于前端视觉，不参与权限判定） */
  accent: string
}

export const SCENES: SceneDef[] = [
  {
    key: 'storage',
    name: '工商储',
    tagline: '储能套利 · 能耗分析 · 收益账单 · 告警运维',
    icon: 'Histogram',
    groups: ['/storage-group'],
    // 站点/设备/告警/报表等业务模块都挂在工商储场景下（与菜单树 storage-group 一致）
    modules: [
      'storage',
      'energy',
      'revenue',
      'alert',
      'workorder',
      'reports',
      'carbon',
      'demand',
      'oneline',
      'compute',
      'asset'
    ],
    home: '/dashboard',
    aliases: ['/dashboard'],
    accent: '#2563eb'
  },
  {
    key: 'evcs',
    name: '光储充',
    tagline: '光储充一体化 · 充电桩监控 · 站点营收',
    icon: 'Lightning',
    groups: ['/evcs'],
    modules: ['evcs'],
    home: '/evcs/dashboard',
    accent: '#0d9488'
  },
  {
    key: 'vpp',
    name: '虚拟电厂',
    tagline: '可调负荷聚合 · 签约 · 调度 · 收益结算',
    icon: 'Connection',
    groups: ['/vpp'],
    modules: ['vpp'],
    home: '/vpp/dispatch',
    accent: '#7c3aed'
  },
  {
    key: 'platform',
    name: '平台运营',
    tagline: '客户开通 · 模块授权 · 平台配置',
    icon: 'Monitor',
    groups: ['/platform', '/admin', '/system'],
    modules: ['admin'],
    home: '/platform',
    accent: '#c2410c'
  }
]

/** 租户侧可选场景（平台运营不出现在客户的场景选择页） */
export const TENANT_SCENES: SceneDef[] = SCENES.filter((s) => s.key !== 'platform')

/**
 * 全场景共用的菜单分组：首页概览、组织管理（客户自服务）、系统/平台管理。
 * 侧栏按场景过滤时这些分组始终保留（否则切到光储充就看不到组织管理与首页）。
 */
export const COMMON_GROUPS = ['/dashboard', '/org-group', '/platform', '/admin', '/system']

/** 按场景键取定义 */
export function sceneByKey(key: string | undefined): SceneDef | undefined {
  return SCENES.find((s) => s.key === key)
}

/** 菜单树节点（结构类型，避免 constants 反向依赖 api 层） */
export interface MenuLikeNode {
  type?: string
  path?: string
  name?: string
  children?: MenuLikeNode[]
}

/**
 * 反查某个页面路径属于哪个业务场景（用于「当前打开的页面」与「当前场景」对齐）：
 * 用户从收藏/历史记录直接进 /evcs/chargers 时，侧栏应显示光储充而不是记忆里的工商储。
 * 首页、组织管理这类公共分组不属于任何场景，返回 undefined。
 */
export function sceneOfPath(path: string, tree: MenuLikeNode[]): SceneDef | undefined {
  const norm = (p?: string) => (p || '').replace(/^\//, '')
  const target = norm(path)
  if (!target) return undefined
  // 先按场景的逻辑归属路径判定（这些页面挂在「通用」菜单区，但语义属于某个场景）
  const aliasHit = SCENES.find((s) => (s.aliases || []).some((a) => norm(a) === target))
  if (aliasHit) return aliasHit
  for (const dir of tree) {
    if (dir.type !== 'M') continue
    const scene = SCENES.find((s) => s.groups.includes('/' + norm(dir.path)))
    if (!scene) continue
    const hit = (dir.children || []).some((c) => c.type === 'C' && norm(c.path) === target)
    if (hit) return scene
  }
  return undefined
}
