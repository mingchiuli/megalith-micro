<script lang="ts" setup>
const value = ref(new Date())
</script>

<template>
  <div class="front">
    <el-card class="hint" shadow="never"> 404 NOT FOUND </el-card>
    <el-calendar class="calendar" v-model="value" />
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.hint {
  text-align: center;
  font-size: 20px;
  font-weight: 600;
  border: none;
}

.calendar {
  margin: 0 auto;
  max-width: 600px;
}

@media (max-width: 540px) {
  .calendar :deep(.el-calendar__header) {
    flex-wrap: wrap;
    justify-content: center;
    gap: 12px;
    padding-inline: 0;
  }

  .calendar :deep(.el-calendar__body) {
    padding-inline: 0;
  }

  .calendar :deep(.el-calendar-day) {
    height: 12vw;
    text-align: center;
  }
}
</style>
