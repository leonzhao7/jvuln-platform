import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import 'element-plus/dist/index.css'
import './styles/tokens.css'
import './styles/base.css'
import './styles/element.css'
import './styles/shell.css'
import './styles/views.css'
import router from './router'
import App from './App.vue'
import { loadHttpPolicy } from './api/http'

const app = createApp(App)

for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(createPinia())
app.use(router)
app.use(ElementPlus)
void loadHttpPolicy()
  .catch(() => { /* The app can still start with the defaults if the server is unavailable. */ })
  .finally(() => app.mount('#app'))
