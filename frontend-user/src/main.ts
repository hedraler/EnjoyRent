import { createApp } from 'vue'
import App from './App.vue'
import { router } from './router'
// 即使尚未进入详情，退出账号也要清掉当前标签页待确认的来源。
import './promotion-clicks'
import './style.css'
import './desktop.css'
import './discovery.css'
import './user-shell.css'
import './theme.css'
import './responsive.css'

createApp(App).use(router).mount('#app')
