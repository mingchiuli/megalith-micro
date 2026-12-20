<template>
  <footer class="footer">
    <a class="copyright" href="/">&copy; Powered by Docker 2021 - 2026</a>
    <LocaleSwitcher />
  </footer>
</template>

<style scoped>
.footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 8px 20px;
  max-width: 45rem;
  margin: 0 auto;
  padding: 14px 0;
  border-top: 1px solid var(--el-border-color-lighter);
}

.copyright {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-decoration: none;
  text-align: center;
}

.copyright:hover {
  color: var(--el-color-primary);
  text-decoration: underline;
  text-underline-offset: 3px;
}
</style>
