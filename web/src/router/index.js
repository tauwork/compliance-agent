import { createRouter, createWebHashHistory } from 'vue-router'
import { routes } from './routes'
import { setupGuard } from './guard'

const router = createRouter({
  history: createWebHashHistory(),
  routes
})

setupGuard(router)

export default router
