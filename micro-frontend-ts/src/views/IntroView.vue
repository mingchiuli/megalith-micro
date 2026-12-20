<script setup lang="ts">
import { Notebook } from '@element-plus/icons-vue'
import avatarUrl from '@/assets/logo.png'

const avatar = avatarUrl as string
</script>

<template>
  <div class="front">
    <div class="into-avatar">
      <img
        class="intro-avatar-image"
        :src="avatar"
        alt="Megalith"
        width="200"
        height="200"
        decoding="async"
        fetchpriority="high"
      />
    </div>
    <div class="into-button">
      <router-link class="intro-action-button" to="/blogs" :aria-label="$t('admin.contentList')">
        <Notebook class="intro-notebook-icon" aria-hidden="true" />
      </router-link>
      <a class="intro-action-button" href="https://github.com/mingchiuli" aria-label="GitHub">
        <svg class="intro-github-icon" viewBox="0 0 24 24" aria-hidden="true" focusable="false">
          <path
            d="M12 2C6.475 2 2 6.475 2 12a9.994 9.994 0 0 0 6.838 9.488c.5.087.687-.213.687-.476c0-.237-.013-1.024-.013-1.862c-2.512.463-3.162-.612-3.362-1.175c-.113-.288-.6-1.175-1.025-1.413c-.35-.187-.85-.65-.013-.662c.788-.013 1.35.725 1.538 1.025c.9 1.512 2.338 1.087 2.912.825c.088-.65.35-1.087.638-1.337c-2.225-.25-4.55-1.113-4.55-4.938c0-1.088.387-1.987 1.025-2.688c-.1-.25-.45-1.275.1-2.65c0 0 .837-.262 2.75 1.026a9.28 9.28 0 0 1 2.5-.338c.85 0 1.7.112 2.5.337c1.912-1.3 2.75-1.024 2.75-1.024c.55 1.375.2 2.4.1 2.65c.637.7 1.025 1.587 1.025 2.687c0 3.838-2.337 4.688-4.562 4.938c.362.312.675.912.675 1.85c0 1.337-.013 2.412-.013 2.75c0 .262.188.574.688.474A10.016 10.016 0 0 0 22 12c0-5.525-4.475-10-10-10z"
          />
        </svg>
      </a>
    </div>
    <StatItem />
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.front {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
}

.into-avatar {
  width: clamp(150px, 26vh, 200px);
  aspect-ratio: 1;
  border-radius: 50%;
  background: white;
  border: 1px solid var(--el-border-color-light);
  box-shadow: 0 0 0 8px var(--el-fill-color-light);
}

.intro-avatar-image {
  display: block;
  width: 100%;
  height: 100%;
  border-radius: inherit;
  object-fit: cover;
}

:global(html.dark .intro-avatar-image) {
  filter: brightness(0.83);
}

.into-button {
  display: flex;
  gap: 14px;
  margin: clamp(32px, 6vh, 52px) 0 8px;
}

.intro-action-button {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  border-radius: var(--surface-radius);
  color: var(--el-text-color-primary);
  background: var(--el-fill-color-light);
}

.intro-action-button:first-child {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.intro-action-button:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 3px;
}

@media (hover: hover) and (prefers-reduced-motion: no-preference) {
  .intro-action-button {
    transition:
      transform 160ms ease,
      box-shadow 160ms ease;
  }

  .intro-action-button:hover {
    transform: translateY(-3px);
    box-shadow: var(--surface-shadow);
  }
}

.intro-notebook-icon,
.intro-github-icon {
  width: 26px;
  height: 26px;
  fill: currentColor;
}
</style>
