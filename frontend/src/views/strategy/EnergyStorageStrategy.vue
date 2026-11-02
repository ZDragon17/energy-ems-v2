<template>
  <PageContainer>
    <template #title>储能策略</template>
    <template #description>充放电策略模式选择与下发 · AI 谷充峰放建议</template>
    <StrategyPanel />
    <div style="margin-top: 16px">
      <DispatchRecommendCard />
    </div>
    <div style="margin-top: 16px">
      <AiInsightCard />
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import PageContainer from '@/components/PageContainer.vue'
import StrategyPanel from '@/components/StrategyPanel.vue'
import DispatchRecommendCard from '@/components/ai/DispatchRecommendCard.vue'
import AiInsightCard from '@/components/ai/AiInsightCard.vue'
</script>
