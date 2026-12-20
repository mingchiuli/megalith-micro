<script lang="ts" setup>
import { ArrowLeft, ArrowRight } from '@element-plus/icons-vue'
import { menuStore, tabStore } from '@/stores'
import { RoutesEnum, type Menu, type MenuNode } from '@/type/entity'

const { menuTree } = storeToRefs(menuStore())
// Collapsed menus render teleported tooltips. Keep the hydration tree stable,
// then adapt the menu to the viewport after the client has mounted.
const collapsed = ref(false)
let narrowViewport: boolean | undefined
const arrow = computed(() => (collapsed.value ? ArrowRight : ArrowLeft))
const isRouteMenuNode = (node: MenuNode): node is Menu => node.type !== RoutesEnum.BUTTON
const visibleMenuItems = computed(() => menuTree.value?.children.filter(isRouteMenuNode) ?? [])
const reverseCollapse = (): void => {
  collapsed.value = !collapsed.value
}
const syncCollapsedWithViewport = (): void => {
  const nextNarrowViewport = document.body.clientWidth <= 900
  if (nextNarrowViewport === narrowViewport) return

  narrowViewport = nextNarrowViewport
  collapsed.value = nextNarrowViewport
}

onMounted(() => {
  syncCollapsedWithViewport()
  window.addEventListener('resize', syncCollapsedWithViewport)
})
onUnmounted(() => window.removeEventListener('resize', syncCollapsedWithViewport))
</script>

<template>
  <el-button
    class="collapse-button"
    circle
    :icon="arrow"
    :aria-expanded="!collapsed"
    @click="reverseCollapse"
  ></el-button>
  <el-menu
    :default-active="tabStore().editableTabsValue"
    class="el-menu-vertical"
    :collapse="collapsed"
  >
    <InfiniteMenuItem v-for="item in visibleMenuItems" v-bind:key="item.id" :item="item" />
  </el-menu>
</template>

<style scoped>
.el-menu-vertical {
  --el-menu-item-height: 46px;
  --el-menu-hover-bg-color: var(--el-fill-color-light);
}

.el-menu-vertical :deep(.el-menu-item.is-active) {
  font-weight: 600;
  background: var(--el-color-primary-light-9);
  box-shadow: inset 3px 0 var(--el-color-primary);
}

.el-menu-vertical:not(.el-menu--collapse) {
  width: 200px;
  min-height: 400px;
  border-right: none;
}

.el-menu--collapse {
  width: 65px;
  min-height: 400px;
  border-right: none;
}

.collapse-button {
  margin: 15px 16px;
}

@media (max-width: 680px) {
  .el-menu-vertical {
    --el-menu-base-level-padding: 14px;
  }

  .el-menu--collapse {
    width: 52px;
  }

  .collapse-button {
    margin-inline: 10px;
  }
}
</style>
