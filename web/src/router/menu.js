/** 侧栏唯一来源。path 同时是后端下发的菜单权限码。 */
export const menuGroups = [
  { key: 'cockpit', label: '工作台', icon: 'M4 10.5 12 4l8 6.5V20a1 1 0 0 1-1 1h-5v-6H10v6H5a1 1 0 0 1-1-1z', items: [
    { path: '/', title: '合规驾驶舱', icon: 'M4 10.5 12 4l8 6.5V20a1 1 0 0 1-1 1h-5v-6H10v6H5a1 1 0 0 1-1-1z' },
    { path: '/assistant', title: 'AI工作台', icon: 'M5 6h14v9H8l-3 3z' }
  ]},
  { key: 'policy', label: '政策法规', icon: 'M6 4h9l3 3v13a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z', items: [
    { path: '/policies', title: '知识库', icon: 'M6 4h9l3 3v13a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zm8 0v4h4M8 12h8M8 16h6' },
    { path: '/rules', title: '规则集', icon: 'M5 7h14M5 12h14M5 17h9' },
    { path: '/ontology', title: '本体库', icon: 'M12 4a2 2 0 1 0 .01 0zM5 16a2 2 0 1 0 .01 0zM19 16a2 2 0 1 0 .01 0zM12 6v5M12 11 6.5 15M12 11l5.5 4' }
  ]},
  { key: 'docs', label: '业务单据', icon: 'M6 3h9l3 3v15H6z', items: [
    { path: '/documents/formal', title: '正式单据', icon: 'M6 3h9l3 3v15H6zM9 11h6M9 15h6' }
  ]},
  { key: 'review', label: '合规审核', icon: 'M12 3 5 6v6c0 4 3 6.5 7 8 4-1.5 7-4 7-8V6z', items: [
    { path: '/reviews/scenarios', title: '审核场景', icon: 'M12 3 5 6v6c0 4 3 6.5 7 8 4-1.5 7-4 7-8V6z' },
    { path: '/reviews/records', title: '审核记录', icon: 'M5 5h14v14H5zM8 9h8M8 13h5' }
  ]},
  { key: 'risk', label: '风险预警', icon: 'M12 4 3 19h18zM12 10v4', items: [
    { path: '/risks', title: '风险预警', icon: 'M12 4 3 19h18zM12 10v4M12 16.5v.5' },
    { path: '/tickets', title: '整改闭环', icon: 'M8 7h11M8 12h11M8 17h11M5 7h.01M5 12h.01M5 17h.01' }
  ]},
  { key: 'system', label: '系统管理', icon: 'M5 7h14M5 12h14M5 17h14', items: [
    { path: '/system/users', title: '用户管理', icon: 'M8 9a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM2 20c0-3 2.7-5 6-5s6 2 6 5M16 11a3 3 0 1 0 0-6M16 13c2.8 0 5 1.6 5 4' },
    { path: '/system/roles', title: '角色管理', icon: 'M8 9a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM3 19c0-2.5 2.2-4 5-4s5 1.5 5 4M16 8h5M16 12h5' },
    { path: '/system/permissions', title: '权限管理', icon: 'M7 11V8a5 5 0 0 1 10 0v3M5 11h14v9H5z' },
    { path: '/system/models', title: '模型配置', icon: 'M4 7h16M4 12h16M4 17h10M17 15l3 3-3 3' },
    { path: '/usage', title: '词元用量', icon: 'M4 19V9M10 19V5M16 19v-6M3 20h18' },
    { path: '/system/audit', title: '系统日志', icon: 'M6 4h12v16H6zM9 8h6M9 12h6M9 16h4' },
    { path: '/system/openapi', title: '对外接口', icon: 'M8 8h4v4H8zM14 12h6M4 12h2M12 4v2M12 16v4' }
  ]}
]

const index = new Map(menuGroups.flatMap(group => group.items.map(item => [item.path, { ...item, group: group.label, groupKey: group.key }])))

export function menuItem(path) {
  return index.get(path) || null
}
