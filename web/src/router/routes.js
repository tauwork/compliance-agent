import Dashboard from '../views/Dashboard.vue'
import Policies from '../views/Policies.vue'
import PolicyDoc from '../views/PolicyDoc.vue'
import Rules from '../views/Rules.vue'
import Inspection from '../views/Inspection.vue'
import Risks from '../views/Risks.vue'
import Tickets from '../views/Tickets.vue'
import Assistant from '../views/Assistant.vue'
import Usage from '../views/Usage.vue'
import Users from '../views/Users.vue'
import Roles from '../views/Roles.vue'
import ModelConfig from '../views/ModelConfig.vue'
import AuditLogs from '../views/AuditLogs.vue'
import EvalConsole from '../views/EvalConsole.vue'
import ReviewDocuments from '../views/ReviewDocuments.vue'
import ReviewRecords from '../views/ReviewRecords.vue'
import ReviewScenarios from '../views/ReviewScenarios.vue'
import Ontology from '../views/Ontology.vue'
import Permissions from '../views/Permissions.vue'
import OpenApi from '../views/OpenApi.vue'

/** access：校验用的菜单码。active：侧栏高亮。未写时都等于 path。 */
export const routes = [
  { path: '/', component: Dashboard, meta: { title: '合规驾驶舱', access: '/' } },
  { path: '/assistant', component: Assistant, meta: { title: 'AI工作台', access: '/assistant' } },
  { path: '/policies', component: Policies, meta: { title: '知识库', access: '/policies' } },
  { path: '/policies/:id', component: PolicyDoc, meta: { title: '政策详情', access: '/policies', active: '/policies' } },
  { path: '/rules', component: Rules, meta: { title: '规则集', access: '/rules' } },
  { path: '/ontology', component: Ontology, meta: { title: '本体库', access: '/ontology' } },
  { path: '/decompose', redirect: '/rules', meta: { public: true } },
  { path: '/precheck', redirect: to => ({ path: '/assistant', query: { scene: to.query.scene || 'asset' } }), meta: { public: true } },
  { path: '/inspection', component: Inspection, meta: { title: '全量巡检', access: '/reviews/scenarios', active: '/reviews/scenarios' } },
  { path: '/documents/formal', component: ReviewDocuments, props: { stage: 'formal' }, meta: { title: '正式单据', access: '/documents/formal' } },
  { path: '/documents/process', redirect: '/documents/formal', meta: { public: true } },
  { path: '/reviews/documents', redirect: '/documents/formal', meta: { public: true } },
  { path: '/reviews/scenarios', component: ReviewScenarios, meta: { title: '审核场景', access: '/reviews/scenarios' } },
  { path: '/reviews/rules', redirect: '/reviews/scenarios', meta: { public: true } },
  { path: '/reviews/records', component: ReviewRecords, meta: { title: '审核记录', access: '/reviews/records' } },
  { path: '/risks', component: Risks, meta: { title: '风险预警', access: '/risks' } },
  { path: '/tickets', component: Tickets, meta: { title: '整改闭环', access: '/tickets' } },
  { path: '/usage', component: Usage, meta: { title: '词元用量', access: '/usage' } },
  { path: '/system/users', component: Users, meta: { title: '用户管理', access: '/system/users' } },
  { path: '/system/roles', component: Roles, meta: { title: '角色管理', access: '/system/roles' } },
  { path: '/system/permissions', component: Permissions, meta: { title: '权限管理', access: '/system/permissions' } },
  { path: '/system/openapi', component: OpenApi, meta: { title: '对外接口', access: '/system/openapi' } },
  { path: '/system/models', component: ModelConfig, meta: { title: '模型配置', access: '/system/models' } },
  { path: '/system/audit', component: AuditLogs, meta: { title: '系统日志', access: '/system/audit' } },
  { path: '/eval', component: EvalConsole, meta: { title: '评测工作台', access: '/assistant', active: '/assistant' } }
]
