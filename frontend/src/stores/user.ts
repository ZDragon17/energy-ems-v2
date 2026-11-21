import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { login as apiLogin, logout as apiLogout, getProfile } from '@/api/auth'
import { getMyMenus, getMyMenuTree, type MenuNode } from '@/api/role'
import { useAppStore } from '@/stores/app'
import { SCENES, TENANT_SCENES, sceneByKey, sceneOfPath, type SceneDef, type SceneKey } from '@/constants/scenes'

const TOKEN_KEY = 'ems_token'
const USER_KEY = 'ems_user'
/** 可见菜单路径持久化键：{ paths, ready }（ready=后端至少成功返回过一次） */
const MENU_PATHS_KEY = 'ems_menu_paths'
/** 可见菜单树持久化键：侧边栏渲染来源（会话恢复时先用快照，接口成功后覆盖） */
const MENU_TREE_KEY = 'ems_menu_tree'
/** 场景记忆持久化键：JSON map { 用户名: 场景键 }（同一账号回上次场景，换账号不串） */
const SCENE_KEY = 'ems_scene'

interface UserInfo {
  /** 后端 CurrentUserVO.id（收款撤销等按「本人」判定的前端只读展示用；服务端仍是最终权威） */
  id?: number
  username: string
  /** admin / user（isAdmin 语义）；rawRoles 保留角色码原值供角色管理页分级 */
  role: string
  nickname?: string
  /** 个人信息维护（后端 CurrentUserVO.phone / email） */
  phone?: string
  email?: string
  /** 首登/管理员重置后待改密（V55）：前端据此提醒，改密成功后置 false */
  mustChangePassword?: boolean
  modules?: string[]
  /** 可见站点 ID 集合（null=超管全量；空数组=未绑定任何站点——列表页据此给绑定引导） */
  visibleSiteIds?: number[] | null
  /** 登录响应 roles 原值（SUPER_ADMIN / admin / 自定义 code），刷新后经 /auth/me 回填 */
  rawRoles?: string[]
}
function readUserInfo(): UserInfo {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || '{}')
  } catch {
    return {} as UserInfo
  }
}

interface MenuPathsState {
  paths: string[]
  ready: boolean
}

function readMenuPaths(): MenuPathsState {
  try {
    const raw = JSON.parse(localStorage.getItem(MENU_PATHS_KEY) || '{}')
    return { paths: Array.isArray(raw.paths) ? raw.paths : [], ready: raw.ready === true }
  } catch {
    return { paths: [], ready: false }
  }
}

function readMenuTree(): MenuNode[] {
  try {
    const raw = JSON.parse(localStorage.getItem(MENU_TREE_KEY) || '[]')
    return Array.isArray(raw) ? (raw as MenuNode[]) : []
  } catch {
    return []
  }
}

export const useUserStore = defineStore('user', () => {
  const token = ref<string>(localStorage.getItem(TOKEN_KEY) || '')
  const userInfo = ref<UserInfo>(readUserInfo())
  const menuState = ref<MenuPathsState>(readMenuPaths())
  const menuTreeState = ref<MenuNode[]>(readMenuTree())

  // 品牌随会话切换：登录/换号读私有白标（会话租户），退出读公共白标（平台）。
  // 复位先清上一租户自定义，再按当前身份加载，避免跨账号串 Logo。
  const appStore = useAppStore()

  const role = computed(() => userInfo.value.role || '')
  const isAdmin = computed(() => role.value === 'admin')
  const modules = computed(() => userInfo.value.modules || [])
  /** 超管判定（角色管理写权限分级用）：localStorage 恢复时 rawRoles 可能缺失，退回 role 语义 */
  const isSuperAdmin = computed(
    () => (userInfo.value.rawRoles ?? []).includes('SUPER_ADMIN')
  )

  /**
   * 场景记忆按账号存 { [username]: sceneKey }：
   * 同一账号下次登录直接回到上次场景，换账号不会串场景（这也是不做全量清理的原因）。
   */
  function readSceneMap(): Record<string, string> {
    try {
      const raw = localStorage.getItem(SCENE_KEY)
      if (!raw) return {}
      const parsed = JSON.parse(raw)
      return parsed && typeof parsed === 'object' ? (parsed as Record<string, string>) : {}
    } catch {
      // 兼容旧格式（单值字符串）与脏数据：读不出就当作没记忆
      return {}
    }
  }

  /** 按当前账号恢复记忆场景（登录/会话自愈后调用） */
  function restoreScene() {
    const remembered = readSceneMap()[userInfo.value.username || '']
    activeScene.value = (sceneByKey(remembered) ? remembered : '') as SceneKey | ''
  }

  /** 上次进入的场景（登录落地与侧栏过滤依据；'' = 未选择过） */
  const activeScene = ref<SceneKey | ''>('')

  /**
   * 当前用户可进入的场景。超管只有一个「平台运营」域；租户按已开通模块判定，
   * 且菜单树已加载时要求该场景分组下确有可用菜单（未分配菜单的账号不会被引导进空场景）。
   * 未开通的业务场景不进可选列表（所见即所得：场景选择页只展示已开通场景，无灰卡）。
   */
  const availableScenes = computed<SceneDef[]>(() => {
    // 超管持全模块（scopedModules 不裁剪业务码，见后端 AuthServiceImpl）——
    // 平台域 + 全部业务场景都可选：此前只回 platform，导致场景选择页三张业务卡
    // 全被标「未开通」，而超管实际能进全部页面（实测发现 R18-P1）
    if (isSuperAdmin.value) {
      const tree = menuTreeState.value
      const biz = TENANT_SCENES.filter((s) => {
        const dir = tree.find((n) => n.type === 'M' && s.groups.includes(n.path || ''))
        return !dir || (dir.children || []).some((c) => c.type === 'C' && !!c.path && !c.locked)
      })
      return [...SCENES.filter((s) => s.key === 'platform'), ...biz]
    }
    const mods = modules.value
    const byModule = TENANT_SCENES.filter((s) => s.modules.some((m) => mods.includes(m)))
    const tree = menuTreeState.value
    // 菜单树为空（未加载/后端未升级）时退化为纯模块判定，避免登录瞬时空场景
    if (!tree.length) return byModule
    return byModule.filter((s) => {
      const dir = tree.find((n) => n.type === 'M' && s.groups.includes(n.path || ''))
      if (!dir) return false
      return (dir.children || []).some((c) => c.type === 'C' && !!c.path && !c.locked)
    })
  })

  /** 是否需要场景选择页：只有 ≥2 个已开通场景时才需要（单场景直接进，避免多一次点击） */
  const needsScenePicker = computed(
    () => !isSuperAdmin.value && availableScenes.value.length >= 2
  )

  /** 当前生效场景：记忆值仍可用则用它，否则取第一个已开通场景 */
  const currentScene = computed<SceneDef | undefined>(() => {
    const remembered = sceneByKey(activeScene.value)
    if (remembered && availableScenes.value.some((s) => s.key === remembered.key)) {
      return remembered
    }
    return availableScenes.value[0]
  })

  /** 切换场景：写当前账号的记忆值（路由跳转由调用方决定） */
  function setScene(key: SceneKey) {
    activeScene.value = key
    const map = readSceneMap()
    map[userInfo.value.username || ''] = key
    localStorage.setItem(SCENE_KEY, JSON.stringify(map))
  }

  // store 首次水合：userInfo 已从 localStorage 恢复，这里按账号还原上次场景
  restoreScene()

  /**
   * 让「当前场景」跟随实际打开的页面：直接进 /evcs/** 时侧栏应显示光储充，
   * 而不是沿用记忆里的工商储。仅在菜单树能判定归属、且该场景已开通时切换。
   */
  function syncSceneFromPath(path: string) {
    if (isSuperAdmin.value) return
    const scene = sceneOfPath(path, menuTreeState.value)
    if (!scene) return
    if (!availableScenes.value.some((s) => s.key === scene.key)) return
    if (currentScene.value?.key === scene.key) return
    setScene(scene.key)
  }

  async function login(username: string, password: string) {
    const res = await apiLogin({ username, password }) as any
    token.value = res.token
    // 角色以登录响应的 roles 为准（后端 StpInterface 数据源）
    const user = res.user || {}
    const roles: string[] = res.roles || []
    const userRole = roles.includes('SUPER_ADMIN') || roles.includes('admin') ? 'admin' : 'user'
    userInfo.value = {
      id: user.id,
      username: user.username,
      role: userRole,
      nickname: user.nickname,
      phone: user.phone,
      email: user.email,
      mustChangePassword: user.mustChangePassword === true,
      modules: res.modules || [],
      visibleSiteIds: user.visibleSiteIds ?? null,
      rawRoles: roles
    }
    localStorage.setItem(TOKEN_KEY, res.token)
    localStorage.setItem(USER_KEY, JSON.stringify(userInfo.value))
    // 换账号登录：按该账号自己的记忆还原场景（避免沿用上一个账号的场景）
    restoreScene()
    await loadMyMenus()
    await loadMyMenuTree()
    // 登录成功：按当前租户刷新品牌（私有白标；竞态守卫在 app store 内丢弃过期响应）
    void appStore.loadWhiteLabel()
  }

  /**
   * 拉取当前用户可见菜单路径（租户模块 ∩ 角色菜单）。
   * 失败保留旧值不覆盖：网络抖动不能把用户锁在门外；ready 仅在成功后置位。
   */
  async function loadMyMenus() {
    try {
      const paths = (await getMyMenus()) || []
      menuState.value = { paths, ready: true }
      localStorage.setItem(MENU_PATHS_KEY, JSON.stringify(menuState.value))
    } catch {
      /* 保留旧值 */
    }
  }

  /**
   * 拉取可见菜单树（侧边栏渲染来源）。失败保留旧值；后端未升级（404）时保留空树，
   * 侧边栏回退静态菜单，滚动部署期间不白屏。
   */
  async function loadMyMenuTree() {
    try {
      const tree = (await getMyMenuTree()) || []
      menuTreeState.value = tree
      localStorage.setItem(MENU_TREE_KEY, JSON.stringify(tree))
    } catch {
      /* 保留旧值 */
    }
  }

  async function logout() {
    try {
      await apiLogout()
    } catch {
      /* ignore network error on logout */
    }
    // 动态路由随会话销毁（router→store 静态环，经动态 import 反向调用）
    void import('@/router').then((m) => m.resetDynamicRoutes()).catch(() => {})
    token.value = ''
    userInfo.value = {} as UserInfo
    menuState.value = { paths: [], ready: false }
    menuTreeState.value = []
    activeScene.value = ''
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
    localStorage.removeItem(MENU_PATHS_KEY)
    localStorage.removeItem(MENU_TREE_KEY)
    // SCENE_KEY 不删：按账号存的场景记忆要在下次登录继续生效（换账号时按自己的键取值）
    // 退出：先清掉当前租户自定义品牌，再回平台公共白标（匿名登录页品牌）
    appStore.resetWhiteLabel()
    void appStore.loadWhiteLabel()
  }

  /**
   * 会话自愈恢复：token 存在但本地快照残缺（升级部署、缓存损坏、旧版本残留）时，
   * 用 /auth/me 校验令牌并重建角色/模块快照 + 拉取菜单路径；
   * 令牌失效（401）则登出回登录页，避免路由守卫把用户锁在 404 死页。
   * 成功返回 true，失败（令牌失效）返回 false。
   */
  async function initSession(): Promise<boolean> {
    try {
      const profile = await getProfile()
      if (!profile) return false
      const roles: string[] = profile.roles || []
      const modules: string[] = profile.modules || []
      userInfo.value = {
        id: profile.id,
        username: profile.username || '',
        role: roles.includes('SUPER_ADMIN') || roles.includes('admin')
          ? 'admin'
          : (userInfo.value.role || 'user'),
        nickname: profile.nickname,
        phone: profile.phone,
        email: profile.email,
        mustChangePassword: profile.mustChangePassword === true,
        modules: modules.length ? modules : userInfo.value.modules,
        visibleSiteIds: profile.visibleSiteIds ?? null,
        rawRoles: roles.length ? roles : userInfo.value.rawRoles
      }
      localStorage.setItem(USER_KEY, JSON.stringify(userInfo.value))
    } catch {
      await logout()
      return false
    }
    restoreScene()
    await loadMyMenus()
    await loadMyMenuTree()
    // 会话恢复成功：按当前租户刷新品牌
    void appStore.loadWhiteLabel()
    return true
  }

  return {
    token,
    userInfo,
    role,
    isAdmin,
    isSuperAdmin,
    modules,
    /** 可见菜单路径（ready 后路由守卫按此裁剪） */
    menuPaths: computed(() => menuState.value.paths),
    /** 后端是否成功返回过菜单集合（未 ready 前守卫不生效，避免误锁） */
    menuPathsReady: computed(() => menuState.value.ready),
    /** 可见菜单树（侧边栏渲染来源；空数组 = 未加载/后端未升级，侧边栏回退静态菜单） */
    menuTree: computed(() => menuTreeState.value),
    /** 当前场景与场景集合（登录落地、场景选择页、侧栏菜单过滤共用） */
    activeScene,
    availableScenes,
    needsScenePicker,
    currentScene,
    setScene,
    syncSceneFromPath,
    loadMyMenus,
    loadMyMenuTree,
    login,
    logout,
    initSession
  }
})
