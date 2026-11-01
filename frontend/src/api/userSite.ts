import request from './request'

/**
 * 用户-站点绑定（后端 UserSiteController）。
 * 只有 POST 全量绑定与 GET 查询两个端点，无单独 DELETE——
 * 解绑通过"重新全量绑定去掉目标站点"实现。
 */
export function getUserSiteIds(userId: number) {
  return request.get<unknown, number[]>(`/users/${userId}/sites`)
}

export function bindUserSites(userId: number, siteIds: number[]) {
  return request.post(`/users/${userId}/sites`, { siteIds })
}
