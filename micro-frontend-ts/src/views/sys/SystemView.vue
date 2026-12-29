<script lang="ts" setup>
import { isDraftAssignment } from '@/router'
import { menuStore } from '@/stores'

const route = useRoute()
const isSystemRoot = computed(() => route.name === menuStore().menuTree?.name)
// A newly allocated ID completes the current editor, not a navigation to another article.
const viewKey = ref(0)
watch(useRouter().currentRoute, (to, from) => {
  if (!isDraftAssignment(to, from)) viewKey.value++
})
</script>

<template>
  <el-container class="system-layout">
    <el-aside width="auto">
      <el-scrollbar>
        <SideMenuItem />
      </el-scrollbar>
    </el-aside>
    <el-container>
      <el-header height="auto">
        <BackHeaderItem />
        <HeaderTabsItem />
      </el-header>
      <el-main>
        <el-text v-if="isSystemRoot" class="welcome">
          {{ $t('admin.welcome') }}
        </el-text>
        <div v-else class="content">
          <router-view :key="viewKey" />
        </div>
      </el-main>
      <el-footer height="auto">
        <MyFooterItem />
      </el-footer>
    </el-container>
  </el-container>
</template>

<style scoped>
.system-layout {
  height: 100dvh;
  background: var(--el-bg-color-page);
}

.el-aside,
.el-header {
  background: var(--el-bg-color);
}

.content :deep(.el-table) {
  --el-table-header-bg-color: var(--el-fill-color-light);
  --el-table-header-text-color: var(--el-text-color-primary);
  --el-table-row-hover-bg-color: var(--el-color-primary-light-9);
  border-radius: var(--el-border-radius-base);
}

.content :deep(.el-pagination) {
  --el-pagination-bg-color: transparent;
  --el-pagination-button-disabled-bg-color: transparent;
  font-variant-numeric: tabular-nums;
}

.content :deep(.el-pager li.is-active) {
  background: var(--el-color-primary-light-9);
  border-radius: var(--el-border-radius-small);
}

.el-aside {
  border-right: 1px solid var(--el-border-color-lighter);
}

.el-header {
  --el-header-padding: 0;
}

.content :deep(.el-pagination__rightwrapper) {
  min-width: 0;
  flex-wrap: wrap;
  row-gap: 8px;
}

.content :deep(.el-pager) {
  flex-wrap: wrap;
  justify-content: center;
}

.content :deep(.button-form) {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 16px;
}

.content :deep(.button-form .el-form-item) {
  max-width: 100%;
  margin: 0;
}

.content :deep(.el-table .cell) {
  overflow-wrap: anywhere;
}

.content :deep(.el-table .el-scrollbar__wrap) {
  overscroll-behavior-inline: contain;
}

@media (max-height: 520px) {
  .system-layout > .el-container {
    overflow-y: auto;
  }

  .el-main {
    flex: 1 0 auto;
    overflow: visible;
  }
}

@media (max-width: 680px) {
  /* Expanded navigation overlays the workspace instead of squeezing its controls. */
  .system-layout {
    position: relative;
    padding-left: 53px;
  }

  .el-aside {
    position: absolute;
    inset: 0 auto 0 0;
    z-index: 10;
  }

  .el-main {
    --el-main-padding: 12px;
  }

  .el-footer {
    --el-footer-padding: 0 8px;
  }

  .content :deep(.el-pagination__rightwrapper) {
    display: grid;
    grid-template-columns: auto repeat(2, minmax(0, 1fr)) auto;
    justify-items: center;
    --el-pagination-item-gap: 0px;
    --el-pagination-button-width: clamp(24px, 8vw, 32px);
  }

  .content :deep(.el-pagination__total),
  .content :deep(.el-pagination__sizes),
  .content :deep(.el-pager) {
    grid-column: span 2;
  }

  .content :deep(.el-pagination__sizes .el-select) {
    width: 100px;
  }

  .content :deep(.el-pager) {
    flex-wrap: nowrap;
    max-width: 100%;
    overflow-x: auto;
    justify-content: safe center;
  }

  .content :deep(.el-pagination__jump) {
    grid-column: 1 / -1;
  }
}

.welcome {
  display: flex;
  justify-content: center;
  align-items: center;
  width: 100%;
  height: 100%;
  font-size: xx-large;
}
</style>
