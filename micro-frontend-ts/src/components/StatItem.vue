<script lang="ts" setup>
import { API_ENDPOINTS } from '@/config/apiConfig'
import type { Visitor } from '@/type/entity'
import { useHttp } from '@/http/http'
import { useUniversalData } from '@/composables'

const blogStat = reactive<Visitor>({
  dayVisit: 0,
  weekVisit: 0,
  monthVisit: 0,
  yearVisit: 0
})

const { dayVisit, weekVisit, monthVisit, yearVisit } = toRefs(blogStat)
const { GET } = useHttp()

useUniversalData(
  'blog-statistics',
  () => GET<Visitor>(API_ENDPOINTS.BLOG_PUBLIC.GET_BLOG_STAT),
  (data) => Object.assign(blogStat, data)
)
</script>

<template>
  <div class="visitor-stat" role="status">
    <span>{{ $t('stats.day', { count: dayVisit }) }}</span>
    <span>{{ $t('stats.week', { count: weekVisit }) }}</span>
    <span>{{ $t('stats.month', { count: monthVisit }) }}</span>
    <span>{{ $t('stats.year', { count: yearVisit }) }}</span>
  </div>
</template>

<style scoped>
.visitor-stat {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  max-width: 100%;
  margin: 20px auto;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  text-align: center;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.visitor-stat span {
  padding-inline: clamp(8px, 2vw, 20px);
}

.visitor-stat span + span {
  border-left: 1px solid var(--el-border-color-light);
}

@media (max-width: 480px) {
  .visitor-stat {
    grid-template-columns: repeat(2, 1fr);
    row-gap: 10px;
  }

  .visitor-stat span:nth-child(3) {
    border: 0;
  }
}
</style>
