import { loadSession, session } from '../session'

/** 后端菜单模式：能进哪一页只看 bootstrap 下发的 menus，不在前端再写一套角色表。 */
export function setupGuard(router) {
  router.beforeEach(async (to) => {
    if (to.meta.public) return true
    if (!session.ready) {
      try {
        await loadSession()
      } catch {
        return true
      }
    }
    if (!session.menus.length) return true
    const access = to.meta.access || to.path
    if (session.menus.includes(access)) return true
    const fallback = session.menus[0]
    if (!fallback || fallback === to.path) return true
    return fallback
  })
}
