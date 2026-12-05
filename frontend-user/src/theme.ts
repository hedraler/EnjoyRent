import { onScopeDispose, ref } from 'vue'

type Theme = 'light' | 'dark'
const storageKey = 'enjoy-rent.theme'
export const darkMode = ref(document.documentElement.dataset.theme === 'dark')
const system = window.matchMedia('(prefers-color-scheme: dark)')
let preference: Theme | null = null

function readPreference(): Theme | null {
  try {
    const value = localStorage.getItem(storageKey)
    return value === 'light' || value === 'dark' ? value : null
  } catch {
    return null
  }
}

function applyTheme() {
  const theme = preference ?? (system.matches ? 'dark' : 'light')
  darkMode.value = theme === 'dark'
  document.documentElement.dataset.theme = theme
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', darkMode.value ? '#151d1a' : '#147d73')
}

export function useAppTheme() {
  function syncPreference() {
    preference = readPreference()
    applyTheme()
  }
  function onStorage(event: StorageEvent) {
    if (event.storageArea === localStorage && (event.key === storageKey || event.key === null)) syncPreference()
  }
  syncPreference()
  system.addEventListener('change', applyTheme)
  window.addEventListener('storage', onStorage)
  onScopeDispose(() => {
    system.removeEventListener('change', applyTheme)
    window.removeEventListener('storage', onStorage)
  })
}

export function toggleTheme() {
  preference = darkMode.value ? 'light' : 'dark'
  applyTheme()
  try {
    localStorage.setItem(storageKey, preference)
  } catch {
    // 浏览器禁用存储时，仍保留当前页面的选择。
  }
}
