<template>
  <div class="scene-page">
    <header class="scene-head">
      <BrandLogo />
      <div class="scene-user">
        <span class="user-name">
          {{ userStore.userInfo.nickname || userStore.userInfo.username }}
        </span>
        <el-button text class="logout-btn" @click="onLogout">
          <el-icon><SwitchButton /></el-icon>
          <span>退出登录</span>
        </el-button>
      </div>
    </header>

    <main class="scene-body">
      <div class="scene-intro">
        <h1>选择要管理的场景</h1>
        <p>
          不同场景对应不同的业务口径与功能模块。进入后可在顶部随时切换；
          本次选择会被记住，下次登录直接回到该场景。
        </p>
      </div>

      <div class="scene-grid">
        <button
          v-for="card in cards"
          :key="card.def.key"
          class="scene-card"
          :class="{ 'is-locked': !card.open, 'is-current': card.current }"
          :style="{ '--accent': card.def.accent }"
          :disabled="!card.open"
          @click="enter(card)"
        >
          <div class="card-top">
            <span class="card-icon">
              <el-icon :size="24"><component :is="card.def.icon" /></el-icon>
            </span>
            <span v-if="card.current" class="card-badge">上次进入</span>
            <span v-else-if="!card.open" class="card-badge is-lock">
              <el-icon><Lock /></el-icon>未开通
            </span>
          </div>
          <div class="card-title">{{ card.def.name }}</div>
          <div class="card-tagline">{{ card.def.tagline }}</div>

          <ul v-if="card.open && card.features.length" class="card-features">
            <li v-for="f in card.features" :key="f">{{ f }}</li>
          </ul>
          <p v-else-if="!card.open" class="card-hint">该场景尚未开通，请联系平台开通后使用。</p>

          <div class="card-foot">
            <span v-if="card.open" class="card-enter">进入场景 →</span>
            <span v-else class="card-enter is-muted">暂不可用</span>
          </div>
        </button>
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import BrandLogo from '@/components/BrandLogo.vue'
import { TENANT_SCENES, type SceneDef } from '@/constants/scenes'

const router = useRouter()
const userStore = useUserStore()

interface SceneCard {
  def: SceneDef
  open: boolean
  current: boolean
  /** 该场景实际可见的功能（取自后端菜单树，未开通则为空） */
  features: string[]
}

/**
 * 卡片数据：三个业务场景全列（未开通的灰卡引导开通），
 * 已开通场景的功能清单从菜单树里对应分组取真实菜单名，不写死文案。
 */
const cards = computed<SceneCard[]>(() => {
  const tree = userStore.menuTree
  const opened = new Set(userStore.availableScenes.map((s) => s.key))
  // 只标注「真正记忆过」的场景：首次登录时 currentScene 会兜底取第一个已开通场景，
  // 那不是用户的选择，不能显示成「上次进入」
  const remembered = userStore.activeScene
  return TENANT_SCENES.map((def) => {
    const group = tree.find((n) => n.type === 'M' && def.groups.includes(n.path || ''))
    const features = (group?.children || [])
      .filter((c) => c.type === 'C' && c.name)
      .map((c) => c.name as string)
    return {
      def,
      open: opened.has(def.key),
      current: !!remembered && remembered === def.key,
      features
    }
  })
})

function enter(card: SceneCard) {
  if (!card.open) return
  userStore.setScene(card.def.key)
  router.push(card.def.home)
}

async function onLogout() {
  await userStore.logout()
  router.push('/login')
}
</script>

<style scoped>
.scene-page {
  min-height: 100vh;
  background:
    radial-gradient(
      1100px 460px at 12% -8%,
      color-mix(in srgb, var(--brand-600) 12%, transparent),
      transparent 62%
    ),
    radial-gradient(
      900px 420px at 108% 112%,
      color-mix(in srgb, var(--chart-5) 9%, transparent),
      transparent 58%
    ),
    var(--bg-page);
  display: flex;
  flex-direction: column;
}
.scene-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px 32px;
  border-bottom: 1px solid var(--border-base);
  background: color-mix(in srgb, var(--bg-card) 82%, transparent);
  backdrop-filter: blur(8px);
}
.scene-user {
  display: flex;
  align-items: center;
  gap: 14px;
  font-size: 13px;
  color: var(--text-secondary);
}
.logout-btn {
  gap: 4px;
  color: var(--text-secondary);
}
.scene-body {
  flex: 1;
  width: min(1180px, 100%);
  margin: 0 auto;
  padding: 48px 32px 64px;
}
.scene-intro h1 {
  margin: 0;
  font-size: 26px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--text-primary);
}
.scene-intro p {
  margin: 10px 0 0;
  max-width: 720px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-secondary);
}
.scene-grid {
  margin-top: 30px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: 18px;
}
.scene-card {
  --accent: var(--brand-600);
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 236px;
  padding: 22px 22px 18px;
  text-align: left;
  border-radius: 16px;
  border: 1px solid var(--border-base);
  background: var(--bg-card);
  box-shadow: 0 1px 3px rgb(0 0 0 / 4%);
  cursor: pointer;
  transition:
    transform 0.16s ease,
    box-shadow 0.16s ease,
    border-color 0.16s ease;
  font: inherit;
  color: inherit;
}
.scene-card:hover:not(:disabled) {
  transform: translateY(-3px);
  border-color: color-mix(in srgb, var(--accent) 42%, var(--border-base));
  box-shadow: 0 12px 34px rgb(0 0 0 / 10%);
}
.scene-card:disabled {
  cursor: not-allowed;
  opacity: 0.72;
}
.scene-card.is-current {
  border-color: color-mix(in srgb, var(--accent) 55%, var(--border-base));
  box-shadow: 0 8px 26px color-mix(in srgb, var(--accent) 14%, transparent);
}
.card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.card-icon {
  width: 44px;
  height: 44px;
  border-radius: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--accent);
  background: color-mix(in srgb, var(--accent) 12%, transparent);
}
.card-badge {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 999px;
  color: var(--accent);
  background: color-mix(in srgb, var(--accent) 10%, transparent);
}
.card-badge.is-lock {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--text-muted);
  background: color-mix(in srgb, var(--text-muted) 10%, transparent);
}
.card-title {
  font-size: 19px;
  font-weight: 650;
  color: var(--text-primary);
}
.card-tagline {
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--text-secondary);
}
.card-features {
  margin: 2px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.card-features li {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 6px;
  color: var(--text-secondary);
  background: var(--bg-page);
  border: 1px solid var(--border-base);
}
.card-hint {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--text-muted);
}
.card-foot {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px dashed var(--border-base);
}
.card-enter {
  font-size: 13px;
  font-weight: 600;
  color: var(--accent);
}
.card-enter.is-muted {
  color: var(--text-muted);
  font-weight: 500;
}
</style>
