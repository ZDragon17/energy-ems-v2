import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { login as apiLogin, logout as apiLogout, getProfile } from '@/api/auth'
import { getMyMenus, getMyMenuTree, type MenuNode } from '@/api/role'
import { useAppStore } from '@/stores/app'

const TOKEN_KEY = 'ems_token'
const USER_KEY = 'ems_user'
/** 可见菜单路径持久化键：{ paths, ready }（ready=后端至少成功返回过一次） */
const MENU_PATHS_KEY = 'ems_menu_paths'
/** 可见菜单树持久化键：侧边栏渲染来源（会话恢复时先用快照，接口成功后覆盖） */
const MENU_TREE_KEY = 'ems_menu_tree'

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
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
    localStorage.removeItem(MENU_PATHS_KEY)
    localStorage.removeItem(MENU_TREE_KEY)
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
    loadMyMenus,
    loadMyMenuTree,
    login,
    logout,
    initSession
  }
})
