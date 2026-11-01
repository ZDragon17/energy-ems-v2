<template>
  <PageContainer>
    <template #title>储能策略</template>
    <template #description>充放电策略模式选择与下发</template>
    <StrategyPanel />
  </PageContainer>
</template>

<script setup lang="ts">
import PageContainer from '@/components/PageContainer.vue'
import StrategyPanel from '@/components/StrategyPanel.vue'
</script>
