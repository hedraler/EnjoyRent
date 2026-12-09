import { expect, it } from 'vitest'
import { readdirSync, readFileSync } from 'node:fs'
import { resolve, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { restoreDiscovery, emptyDiscoveryFilters } from './creator-discovery'

it('用户端和管理端的所有 Vue 页面、组件和弹窗只在首页声明关键词搜索', () => {
  const repository = fileURLToPath(new URL('../../', import.meta.url))
  const forms: string[] = [], inputs: string[] = []
  function visit(dir: string) {
    for (const f of readdirSync(dir, { withFileTypes: true })) {
      const path = resolve(dir, f.name)
      if (f.isDirectory()) visit(path)
      else if (f.name.endsWith('.vue')) {
        const vue = readFileSync(path, 'utf8'), name = relative(repository, path).replaceAll('\\', '/')
        for (const _ of vue.matchAll(/<[^>]+\brole=["']search["'][^>]*>/g)) forms.push(name)
        for (const tag of vue.matchAll(/<input\b[^>]*>/g)) {
          if (/\btype=["']search["']|(?:placeholder|aria-label)=["'][^"']*(?:关键词|搜索|查找)|v-model=["'](?:q|keyword|search|query)["']/.test(tag[0]))
            inputs.push(name)
        }
      }
    }
  }
  visit(resolve(repository, 'frontend-user/src'))
  visit(resolve(repository, 'frontend-admin/src'))
  expect(forms).toEqual(['frontend-user/src/views/FeedPage.vue'])
  expect(inputs).toEqual(forms)
})

it('恢复旧版创作者会话时只保留结构化筛选', () => {
  const filters = {...emptyDiscoveryFilters(),city:'杭州', keyword:'旧词', q:'旧词'}
  const old=Object.getOwnPropertyDescriptor(globalThis,'sessionStorage')
  Object.defineProperty(globalThis,'sessionStorage',{configurable:true,value:{getItem:()=>JSON.stringify({filters,page:2,scroll:0})}})
  try {
    expect(restoreDiscovery('fixture')).toEqual({filters:{...emptyDiscoveryFilters(),city:'杭州'},page:2,scroll:0})
  } finally {
    if(old) Object.defineProperty(globalThis,'sessionStorage',old)
    else Reflect.deleteProperty(globalThis,'sessionStorage')
  }
})
