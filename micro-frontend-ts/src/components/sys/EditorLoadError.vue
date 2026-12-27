<script setup lang="ts">
defineEmits<{ retry: [] }>()
</script>

<template>
  <el-alert type="error" :closable="false" :title="$t('admin.editorModuleFailed')">
    <el-button @click="$emit('retry')">{{ $t('blog.retry') }}</el-button>
  </el-alert>
</template>
