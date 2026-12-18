<template>
  <div class="page">
    <el-tabs v-if="tabReady" v-model="activeTab" class="rule-tabs">
      <el-tab-pane :label="`待审核规则 ${pendingReviews.length}`" name="review" />
      <el-tab-pane :label="`已发布规则 ${publishedRules.length}`" name="query" />
    </el-tabs>

    <div v-if="tabReady" class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建分类</el-button>
        <el-button size="small" type="primary" @click="openSet">新建规则集</el-button>
      </div>
      <div v-for="c in tree" :key="c.id" class="cat">
        <div class="cat-name">
          <span>{{ c.name }}</span>
          <span class="cat-ops">
            <el-button link size="small" @click="openRename(c)">修改</el-button>
            <el-button link size="small" type="danger" @click="removeCategory(c)">删除</el-button>
          </span>
        </div>
        <template v-for="set in c.sets" :key="set.id">
          <!-- 租赁分组标题只做分组，不可点击；叶子才是规则集 -->
          <div v-if="isLeaseGroupStart(c, set)" class="grp-name">资产租赁</div>
          <div class="lib" :class="{ on: setId === set.id, child: set.groupCode === 'LEASE' }" @click="pick(c, set)">
            <span>{{ set.name }}</span>
            <em :title="activeTab === 'review' ? '待审核规则数' : '已发布规则数'">{{ activeTab === 'review' ? reviewCountForSet(set) : publishedCountForSet(set) }}</em>
          </div>
        </template>
      </div>
    </aside>

    <div class="main">
      <template v-if="activeTab === 'review'">
      <h2 class="pt">待审核规则</h2>
      <p class="pdesc">{{ currentLabel }}。仅显示当前规则集分组下的待审核事项；同组草稿或与已发布同义务的新规则可直接合并。</p>

      <el-row :gutter="12">
        <el-col :span="6" v-for="c in reviewKpis" :key="c.label">
          <el-card shadow="never" class="kpi"><div class="k">{{ c.label }}</div><div class="v">{{ c.value }}</div></el-card>
        </el-col>
      </el-row>

      <el-card shadow="never" style="margin-top: 14px">
        <div class="bar">
          <el-radio-group v-model="reviewType" size="small">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="pending_merge" :class="{ 'merge-pending-hot': pendingMergeCount > 0 }">待合并 {{ pendingMergeCount }}</el-radio-button>
            <el-radio-button value="conflict">冲突 {{ reviewCount('conflict') }}</el-radio-button>
            <el-radio-button value="update">建议更新 {{ reviewCount('update') }}</el-radio-button>
            <el-radio-button value="new_rule">新规则 {{ reviewCount('new_rule') }}</el-radio-button>
          </el-radio-group>
          <el-radio-group v-model="reviewStatus" size="small" @change="loadResolved">
            <el-radio-button value="pending">待审核</el-radio-button>
            <el-radio-button value="resolved">已处理</el-radio-button>
          </el-radio-group>
          <el-button v-if="reviewStatus === 'pending' && filteredNewRules.length" size="small" type="primary" plain
                     @click="approveNewRules">批量通过新规则{{ batchApprovable.length ? ` ${batchApprovable.length}` : '' }}</el-button>
        </div>
        <div class="filters">
          <el-input v-model="reviewKeyword" placeholder="规则名 / 条款号" clearable style="width: 200px" />
          <span class="hint">共 {{ shownRows.length }} 组 / {{ shownReviewCount }} 条</span>
        </div>
        <el-table :data="shownRows" stripe style="margin-top: 12px" @row-click="openReviewRow"
                  empty-text="当前规则集下没有符合条件的审核事项">
          <el-table-column label="编号" width="110">
            <template #default="{ row }">
              <span class="mono">{{ rowCode(row) || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="待审规则" min-width="260">
            <template #default="{ row }">
              <div class="row-main">
                <el-tag v-if="row.kind === 'GROUP_PUBLISHED'" size="small" effect="plain" style="margin-right: 4px">现行</el-tag>
                <span :title="rowKeeperName(row)">{{ rowKeeperName(row) }}</span>
              </div>
              <div class="hint">{{ rowKeeperSubline(row) }}</div>
              <div v-if="row.kind === 'SINGLE' && reviewNameHint(row.item)" class="hint">{{ reviewNameHint(row.item) }}</div>
              <div v-for="m in rowVisibleMembers(row)" :key="m.id" class="merge-weak">
                并入 {{ memberLabel(m) }}
                <span class="weak-rel">（{{ memberRelationText(m, row) }}）</span>
              </div>
              <el-button v-if="rowHiddenMemberCount(row) || isReviewExpanded(row)" link size="small" type="primary"
                         @click.stop="toggleReviewExpand(row)">
                {{ isReviewExpanded(row) ? '收起' : `＋${rowHiddenMemberCount(row)} 条` }}
              </el-button>
            </template>
          </el-table-column>
          <el-table-column label="场景" width="190">
            <template #header>
              <div class="col-head">
                <span>场景</span>
                <el-select v-model="reviewScenario" size="small" multiple collapse-tags collapse-tags-tooltip :max-collapse-tags="1" clearable placeholder="全部" class="col-filter">
                  <el-option v-for="o in reviewScenarioOptions" :key="o.value" :label="o.label" :value="o.value" />
                </el-select>
              </div>
            </template>
            <template #default="{ row }">{{ rowScenario(row) }}</template>
          </el-table-column>
          <el-table-column label="命中后" width="190">
            <template #header>
              <div class="col-head">
                <span>命中后</span>
                <el-select v-model="reviewHit" size="small" multiple collapse-tags collapse-tags-tooltip :max-collapse-tags="1" clearable placeholder="全部" class="col-filter">
                  <el-option label="需人工复核" value="true" />
                  <el-option label="确定违规" value="false" />
                </el-select>
              </div>
            </template>
            <template #default="{ row }">
              <el-tag v-if="reviewLabel(rowReviewRequired(row))" :type="rowReviewRequired(row) ? 'warning' : 'danger'" size="small">
                {{ reviewLabel(rowReviewRequired(row)) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="本次拆出" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">{{ rowDslText(row) }}</template>
          </el-table-column>
          <el-table-column label="对照现行" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              <template v-if="rowLeft(row)">{{ rowLeft(row).code }} {{ rowLeft(row).name }}（{{ reviewLabel(rowLeft(row).reviewRequired) }}）</template>
              <span v-else class="hint">—</span>
            </template>
          </el-table-column>
          <el-table-column label="依据" min-width="260">
            <template #header>
              <div class="col-head">
                <span>依据</span>
                <el-select v-model="reviewBasis" size="small" multiple collapse-tags collapse-tags-tooltip :max-collapse-tags="1" clearable filterable placeholder="全部文件" class="col-filter">
                  <el-option v-for="d in reviewBasisOptions" :key="d" :label="d" :value="d" />
                </el-select>
              </div>
            </template>
            <template #default="{ row }">
              <el-popover v-if="rowKeeperSources(row).length" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
                <template #reference>
                  <div class="basis-cell basis-hover">{{ rowKeeperBasisText(row) }}</div>
                </template>
                <div class="clause-source-body"><RuleSourceList :sources="rowKeeperSources(row)" title="条款依据" /></div>
              </el-popover>
              <div v-else class="basis-cell" :title="rowKeeperBasisTitle(row)">{{ rowKeeperBasisText(row) }}</div>
              <template v-for="m in rowVisibleMembers(row)" :key="m.id">
                <el-popover v-if="memberSources(m).length" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
                  <template #reference>
                    <div class="basis-cell basis-weak basis-hover">并入：{{ memberBasisText(m) }}</div>
                  </template>
                  <div class="clause-source-body"><RuleSourceList :sources="memberSources(m)" title="并入条款依据" /></div>
                </el-popover>
                <div v-else class="basis-cell basis-weak" :title="memberBasisTitle(m)">并入：{{ memberBasisText(m) }}</div>
              </template>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="200">
            <template #default="{ row }">
              <template v-if="row.anchor.status === 'pending'">
                <template v-if="row.kind === 'GROUP_DRAFT'">
                  <el-button link type="primary" @click.stop="runGroupPrimary(row)">合并 {{ row.items.length }} 条</el-button>
                </template>
                <template v-else-if="row.kind === 'GROUP_PUBLISHED'">
                  <el-button link type="primary" @click.stop="runGroupPrimary(row)">并入 {{ row.members.length }} 条</el-button>
                </template>
                <template v-else-if="row.item.decisionType === 'new_rule'">
                  <el-button link type="primary" @click.stop="runPrimaryReview(row.item)">{{ reviewPrimaryLabel(row.item) }}</el-button>
                  <el-dropdown trigger="click" @command="cmd => handleReviewMore(cmd, row.item)" @click.stop>
                    <el-button link type="primary" @click.stop>更多</el-button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item v-if="row.item.merge?.relation === 'STRICTER' && row.item.merge?.candidate"
                                          command="replace_published">替换现行</el-dropdown-item>
                        <el-dropdown-item v-if="primaryKind(row.item) !== 'approve'" command="approve">通过（不合并）</el-dropdown-item>
                        <el-dropdown-item command="reject" divided>驳回</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </template>
                <template v-else>
                  <el-button v-for="action in reviewActions(row.item.decisionType)" :key="action.resolution" link size="small"
                             :type="action.type === 'primary' ? 'primary' : ''"
                             @click.stop="resolveReview(row.item, action)">{{ action.label }}</el-button>
                </template>
                <el-button link @click.stop="openReviewRow(row)">详情</el-button>
              </template>
              <span v-else class="hint">{{ resolutionText(row.anchor.resolution) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
      </template>

      <template v-else>
      <h2 class="pt">已发布规则</h2>
      <p class="pdesc">{{ currentLabel }}。仅展示已发布规则（含已停用）；预审和巡检按每条规则自己的场景判定。</p>

      <el-row :gutter="12">
        <el-col :span="6" v-for="c in cards" :key="c.label">
          <el-card shadow="never" class="kpi"><div class="k">{{ c.label }}</div><div class="v">{{ c.value }}</div></el-card>
        </el-col>
      </el-row>

      <el-card shadow="never" style="margin-top: 14px">
        <div class="bar">
          <el-radio-group v-model="source">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="ai">AI拆解</el-radio-button>
            <el-radio-button value="builtin">内置</el-radio-button>
          </el-radio-group>
        </div>
        <div class="filters">
          <el-input v-model="keyword" placeholder="编号 / 规则名" clearable style="width: 200px" />
          <el-select v-model="basisDoc" filterable style="width: 280px">
            <el-option label="全部依据文档" value="all" />
            <el-option v-for="o in basisDocOptions" :key="o.value" :label="`${o.value}（${o.count}）`" :value="o.value" />
          </el-select>
          <el-select v-model="reviewRequired" style="width: 150px">
            <el-option label="全部命中后处置" value="all" />
            <el-option label="需人工复核" :value="true" />
            <el-option label="确定违规" :value="false" />
          </el-select>
          <el-select v-model="enabled" style="width: 120px">
            <el-option label="全部启停" value="all" />
            <el-option label="已启用" value="on" />
            <el-option label="已停用" value="off" />
          </el-select>
          <el-button @click="resetFilters">重置</el-button>
          <el-button type="warning" plain @click="openMerge">合并预览</el-button>
          <span class="hint">共 {{ shown.length }} / {{ publishedInSet.length }} 条</span>
        </div>
        <el-table :data="shown" stripe style="margin-top: 12px" @row-click="openRow" empty-text="这个规则集下没有符合条件的规则">
          <el-table-column prop="code" label="编号" width="120" />
          <el-table-column label="规则" min-width="180">
            <template #default="{ row }">
              <div :title="row.name">{{ row.name }}</div>
              <div v-if="row.reviewRequired && row.checkHint" class="merge-hint">核查提示：{{ row.checkHint }}</div>
              <div v-if="mergedChildCodes(row).length" class="merge-hint">已合并 {{ mergedChildCodes(row).join('、') }}</div>
            </template>
          </el-table-column>
          <el-table-column label="场景" width="110">
            <template #default="{ row }">{{ scenarioName(row.scenario) }}</template>
          </el-table-column>
          <el-table-column label="命中后" width="120">
            <template #default="{ row }">
              <el-tag v-if="reviewLabel(row.reviewRequired)" :type="row.reviewRequired ? 'warning' : 'danger'" size="small">
                {{ reviewLabel(row.reviewRequired) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="100">
            <template #default="{ row }">
              <el-tag :type="isAi(row) ? 'success' : 'info'" size="small">{{ isAi(row) ? 'AI拆解' : '内置' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="依据" min-width="220">
            <template #default="{ row }">
              <el-popover v-if="sourceList(row).length" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
                <template #reference>
                  <div class="basis-cell basis-hover">{{ basisText(row) }}</div>
                </template>
                <div class="clause-source-body"><RuleSourceList :sources="sourceList(row)" title="条款依据" /></div>
              </el-popover>
              <div v-else class="basis-cell" :title="basisTitle(row)">{{ basisText(row) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch :model-value="row.enabled" @click.stop @change="toggle(row)" />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="190">
            <template #default="{ row }">
              <el-button link @click.stop="openRow(row)">条件</el-button>
              <el-button link type="danger" @click.stop="withdrawDraft(row)">退回草稿</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
      </template>
    </div>
    </div>

    <el-dialog v-model="open" :title="active ? `${active.code} ${active.name}` : '规则'" width="640px">
      <template v-if="active">
        <div class="meta">{{ scenarioName(active.scenario) }} · {{ basisText(active) }}</div>
        <div v-if="active.mergeKey" class="meta">
          同一义务：<span class="mono">{{ active.mergeKey }}</span>
          <template v-if="active.tier"> · {{ active.tier === 'COMPANY' ? '公司制度' : '公共规则' }}</template>
          <template v-if="active.mergedInto"> · 已并入 #{{ active.mergedInto }}</template>
        </div>
        <div v-if="layerRelation && layerRelation.tier === 'COMPANY'" class="meta" style="margin-top:6px">
          <template v-if="layerRelation.baseline">
            公共基线：{{ layerRelation.baseline.code }} {{ layerRelation.baseline.name }}（{{ layerRelationText(layerRelation.baseline.relation) }}）
          </template>
          <template v-else>公共基线：无公共基线</template>
          <el-tag v-if="layerRelation.anomaly" type="warning" size="small" style="margin-left:8px">
            公司制度宽于公共底线，执行时按公共基线处理
          </el-tag>
        </div>
        <RuleSourceList :sources="sources" title="出处" />
        <div v-if="active.reviewRequired && active.checkHint" class="hint">核查提示：{{ active.checkHint }}</div>
        <el-form label-width="90px">
          <el-form-item label="所属规则集">
            <span>{{ ruleSetName(active.setId) }}</span>
          </el-form-item>
        </el-form>
        <div v-for="(c, i) in conditions" :key="i" class="cond">
          {{ explainCondition(c) }}
        </div>
        <div v-if="!conditions.length" class="meta">这条规则没有可解析的条件。</div>
      </template>
    </el-dialog>

    <el-dialog v-model="catDlg" title="新建分类" width="420px">
      <el-input v-model="catName" placeholder="例如：财务制度" />
      <template #footer>
        <el-button @click="catDlg = false">取消</el-button>
        <el-button type="primary" @click="addCategory">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="renameDlg" title="修改分类" width="420px">
      <el-input v-model="renameName" placeholder="分类名称" />
      <template #footer>
        <el-button @click="renameDlg = false">取消</el-button>
        <el-button type="primary" @click="saveRename">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="setDlg" title="新建规则集" width="460px">
      <el-form label-width="80px">
        <el-form-item label="所属分类">
          <el-select v-model="setForm.categoryId" style="width: 100%">
            <el-option v-for="c in tree" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="setForm.name" /></el-form-item>
        <el-form-item label="所属分组">
          <el-select v-model="setForm.groupCode" style="width: 100%">
            <el-option v-for="g in groupOptions" :key="g.value" :label="g.label" :value="g.value" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="setForm.groupCode === 'LEASE'" label="租赁条线" required>
          <el-radio-group v-model="setForm.leaseSegment">
            <el-radio value="GOVERNMENT">政府物业</el-radio>
            <el-radio value="COLLECTIVE">集体物业</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="setForm.description" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="setDlg = false">取消</el-button>
        <el-button type="primary" @click="addSet">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="mergeDlg" title="规则合并" width="1100px">
      <div class="merge-intro">
        <div>
          <b>把多份政策中的重复规则合并成一条</b>
          <div class="hint">系统已按同一义务自动分组。勾选公共分支或公司规则，再点底部“合并选中”。</div>
        </div>
        <el-checkbox v-model="mergeOnlyActionable">只看可合并（已处理项自动移出）</el-checkbox>
      </div>
      <div class="merge-scroll">
        <div v-for="row in visibleMergePlans" :key="row.mergeKey" class="merge-family">
          <div class="merge-family-head">
            <el-checkbox :model-value="familyChecked(row)" :indeterminate="familyIndeterminate(row)"
                         :disabled="!familySelectable(row)" @change="toggleFamily(row, $event)" />
            <div class="merge-family-title">
              <b>{{ familyTitle(row) }}</b>
              <span class="hint">{{ familySubtitle(row) }}</span>
            </div>
            <el-button v-if="familySelectable(row)" link type="primary" size="small"
                       @click="quickMergeFamily(row)">合并此家族</el-button>
            <el-tooltip :content="row.mergeKey" placement="top">
              <span class="merge-tech">技术信息</span>
            </el-tooltip>
          </div>
          <div class="merge-family-body">
            <div class="merge-group">
              <div class="merge-group-title">公共规则 <span class="hint">{{ row.publicBranches?.length || 0 }} 个分支</span></div>
              <div v-for="b in row.publicBranches" :key="b.branchKey || b.dimension" class="merge-branch">
                <div class="merge-line">
                  <el-checkbox v-model="b.selected" :disabled="!b.selectable" @change="syncFamily(row)" />
                  <b>{{ branchTitle(b) }}</b>
                  <span v-if="branchUnmergedLosers(b).length" class="hint">
                    {{ b.rules?.length || 0 }} 条 → {{ b.winners?.length || 0 }} 条
                  </span>
                  <span v-else class="hint">
                    {{ b.winners?.length || 0 }} 条生效
                    <template v-if="branchMergedCount(b)"> · 已并入 {{ branchMergedCount(b) }} 条</template>
                  </span>
                  <el-button v-if="(b.rules?.length || 0) > (b.winners?.length || 0)" link type="primary" size="small"
                             @click="toggleBranch(b)">{{ b.expanded ? '收起' : '展开' }}</el-button>
                  <el-button v-if="b.selectable" link type="primary" size="small"
                             @click="quickMergeBranch(row, b)">合并此分支</el-button>
                  <el-tooltip :content="b.dimension" placement="top">
                    <span class="merge-tech">条件</span>
                  </el-tooltip>
                </div>
                <div v-for="w in b.winners" :key="w.code">
                  <div class="hint">{{ w.code }} {{ w.name }}（{{ reviewLabel(w.reviewRequired) }}）</div>
                  <template v-if="b.expanded">
                    <div v-for="l in losersFor(b, w)" :key="l.code" class="hint" style="padding-left:18px">
                      {{ l.effective === false ? '包含' : '并入' }}
                      {{ l.code }} {{ l.name }}（{{ reviewLabel(l.reviewRequired) }}） · {{ relationText(l.relation) }}
                    </div>
                  </template>
                </div>
              </div>
            </div>
            <div v-if="row.companyBranches?.length" class="merge-group">
              <div class="merge-group-title">公司制度</div>
              <div v-for="c in row.companyBranches" :key="c.ownerCompanyKey" class="merge-branch">
                <div class="merge-line">
                  <el-checkbox v-model="c.selected" :disabled="!companySelectable(c)" @change="toggleCompany(c)" />
                  <b>{{ c.ownerCompanyKey }}</b>
                  <span class="hint">{{ c.rules?.length || 0 }} 条</span>
                  <el-button v-if="companySelectable(c)" link type="primary" size="small"
                             @click="quickMergeCompany(row, c)">{{ companyMergeLabel(c) }}</el-button>
                </div>
                <div v-for="r in c.rules" :key="r.rule.code">
                  <div class="merge-line" style="padding-left:18px">
                    <el-checkbox v-model="r.selected" :disabled="!r.selectable"
                                 @change="syncCompany(c); syncFamily(row)" />
                    <span class="hint">
                      {{ r.rule.code }} {{ r.rule.name }}（{{ reviewLabel(r.rule.reviewRequired) }}） · 对比公共基线：{{ relationText(r.relation) }}
                      <template v-if="r.companyWinner === false && r.targetCode"> · 并入同公司规则 {{ r.targetCode }}</template>
                    </span>
                    <el-tag v-if="companyApplied(r)" size="small" type="success" effect="plain">
                      {{ companyAppliedLabel(r) }}
                    </el-tag>
                    <el-button v-if="r.selectable" link type="primary" size="small"
                               @click="quickMergeCompanyRule(row, c, r)">{{ companyRuleActionLabel(r) }}</el-button>
                  </div>
                  <div v-if="r.baseline?.length" class="hint" style="padding-left:42px">
                    公共基线：
                    <span v-for="(b, bi) in r.baseline" :key="b.code">
                      {{ bi ? '；' : '' }}{{ b.code }} {{ b.name }}（{{ reviewLabel(b.reviewRequired) }}）
                    </span>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>
        <div v-if="!visibleMergePlans.length" class="merge-empty">没有可合并的规则</div>
      </div>
      <template #footer>
        <div class="merge-footer">
          <span class="hint">
            已选 {{ selectedCount }} 项
            <template v-if="selectedCount">（{{ selectedBranchCount }} 个公共分支、{{ selectedCompanyRuleCount }} 条公司规则）</template>
          </span>
          <div class="ops">
            <el-button size="small" @click="clearMergeSelection">清空</el-button>
            <el-button size="small" @click="mergeDlg = false">关闭</el-button>
            <el-button size="small" type="primary" :disabled="selectedCount === 0" :loading="merging"
                       @click="doMerge">合并选中 {{ selectedCount }}</el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <el-dialog v-model="reviewDlg.visible" :title="reviewDialogTitle" width="880px">
      <template v-if="reviewDlg.group">
        <div class="meta">
          {{ scopeText(reviewDlg.group.anchor.scopeLabel) }} · {{ scenarioName(reviewMeta(reviewDlg.group.anchor).scenario) }}
        </div>
        <div class="merge-verdict">
          <div class="merge-verdict-head">
            <b>合并建议：{{ mergeGroupConclusion(reviewDlg.group) }}</b>
            <el-tag type="success" size="small" effect="plain">{{ mergeGroupRelationLabel(reviewDlg.group) }}</el-tag>
          </div>
          <ul class="merge-reasons">
            <li><span class="reason-label">同一义务</span>{{ mergeReasonObligation(reviewDlg.group) }}</li>
            <li><span class="reason-label">条件维度</span>{{ mergeReasonDimension(reviewDlg.group) }}</li>
            <li v-for="(line, i) in mergeCompareLines(reviewDlg.group)" :key="i">
              <span class="reason-label">{{ i === 0 ? '标准比较' : '' }}</span>{{ line }}
            </li>
            <li><span class="reason-label">双方依据</span>{{ mergeReasonBasis(reviewDlg.group) }}</li>
          </ul>
          <div v-if="reviewDlg.group.kind === 'GROUP_PUBLISHED'" class="hint">
            确认并入后，{{ mergeMemberNames(reviewDlg.group) }} 的出处会记为「{{ mergeKeeperLabel(reviewDlg.group) }}」的纳入依据，草稿不单独发布。
          </div>
        </div>
        <div class="merge-compare">
          <div class="merge-side merge-side-keeper">
            <div class="merge-side-head">
              <span class="side-badge keep">保留项 A</span>
              <b>{{ mergeKeeperLabel(reviewDlg.group) }}</b>
              <el-tag v-if="reviewLabel(mergeKeeperReviewRequired(reviewDlg.group))" size="small"
                      :type="mergeKeeperReviewRequired(reviewDlg.group) ? 'warning' : 'danger'">
                {{ reviewLabel(mergeKeeperReviewRequired(reviewDlg.group)) }}
              </el-tag>
              <el-tag v-if="reviewDlg.group.kind === 'GROUP_PUBLISHED'" size="small" effect="plain">现行</el-tag>
            </div>
            <div class="rule-dsl">{{ mergeKeeperDslText(reviewDlg.group) }}</div>
            <RuleSourceList :sources="mergeKeeperSources(reviewDlg.group)" title="保留项依据" />
            <div v-if="!mergeKeeperSources(reviewDlg.group).length" class="hint">依据：{{ mergeKeeperFallback(reviewDlg.group) }}</div>
          </div>
          <div class="merge-side-column">
            <div v-for="m in mergeDetailMembers(reviewDlg.group)" :key="m.item.id" class="merge-side merge-side-member">
              <div class="merge-side-head">
                <span class="side-badge merge">并入项 B</span>
                <b>{{ memberLabel(m.item) }}</b>
                <el-tag size="small" effect="plain">{{ relationLabel(m.relation) }}</el-tag>
              </div>
              <div class="rule-dsl">{{ explainDsl(m.rule?.dsl || m.item.proposedDsl) || '—' }}</div>
              <RuleSourceList :sources="sourceList(m.rule)" title="并入条款依据" />
              <div v-if="!sourceList(m.rule).length" class="hint">依据：{{ m.item.clauseNo || '—' }}</div>
            </div>
          </div>
        </div>
      </template>
      <template v-else-if="reviewDlg.item">
        <div class="meta">
          {{ scopeText(reviewDlg.item.scopeLabel) }} · {{ reviewDlg.item.clauseNo || '条款' }} · {{ scenarioName(reviewMeta(reviewDlg.item).scenario) }}
          <template v-if="reviewDlg.item.status !== 'pending'"> · {{ resolutionText(reviewDlg.item.resolution) }}</template>
        </div>
        <div v-if="reviewLayerRelation && reviewLayerRelation.tier === 'COMPANY'" class="meta" style="margin-top:6px">
          <template v-if="reviewLayerRelation.baseline">
            公共基线：{{ reviewLayerRelation.baseline.code }} {{ reviewLayerRelation.baseline.name }}（{{ layerRelationText(reviewLayerRelation.baseline.relation) }}）
          </template>
          <template v-else>公共基线：无公共基线</template>
          <el-tag v-if="reviewLayerRelation.anomaly" type="warning" size="small" style="margin-left:8px">
            公司制度宽于公共底线，执行时按公共基线处理
          </el-tag>
        </div>
        <div v-if="reviewSummary(reviewDlg.item)" class="hint">{{ reviewSummary(reviewDlg.item) }}</div>
        <div v-if="reviewDlg.item.itemText" class="review-text">
          <span class="review-label">条款项</span>{{ reviewDlg.item.itemText }}
        </div>
        <div v-if="reviewDlg.item.decisionType === 'new_rule'" class="review-rule">
          <div class="review-rule-head">
            <span class="hint">判断条件</span>
            <el-tag v-if="reviewLabel(reviewReviewRequired(reviewDlg.item))" size="small"
                    :type="reviewReviewRequired(reviewDlg.item) ? 'warning' : 'danger'">
              {{ reviewLabel(reviewReviewRequired(reviewDlg.item)) }}
            </el-tag>
          </div>
          <div class="rule-dsl">{{ explainDsl(reviewDlg.item.proposedDsl || reviewDlg.item.right?.dsl) || '—' }}</div>
        </div>
        <div v-else class="review-cols">
          <div>
            <div class="hint">现行</div>
            <div v-if="reviewDlg.item.left">{{ reviewDlg.item.left.code }} {{ reviewDlg.item.left.name }}（{{ reviewLabel(reviewDlg.item.left.reviewRequired) }}）</div>
            <div v-if="reviewDlg.item.left">{{ explainDsl(reviewDlg.item.left.dsl) }}</div>
            <div v-else class="hint">还没有已发布规则</div>
          </div>
          <div>
            <div class="hint">这次拆出</div>
            <div v-if="reviewDlg.item.decisionType === 'update'">{{ reviewDlg.item.proposedName }}（{{ reviewLabel(reviewDlg.item.proposedReviewRequired) }}）</div>
            <div v-else-if="reviewDlg.item.right">{{ reviewDlg.item.right.name }}（{{ reviewLabel(reviewDlg.item.right.reviewRequired) }}）</div>
            <div>{{ explainDsl(reviewDlg.item.decisionType === 'update' ? reviewDlg.item.proposedDsl : (reviewDlg.item.right && reviewDlg.item.right.dsl)) }}</div>
          </div>
        </div>
        <RuleSourceList :sources="singleDetailSources" title="待审条款依据" />
        <div v-if="!singleDetailSources.length" class="hint">依据：{{ reviewDlg.item.clauseNo || '—' }}</div>
        <div v-if="reviewCheckHint(reviewDlg.item)" class="hint" style="margin-top: 8px">
          核查提示：{{ reviewCheckHint(reviewDlg.item) }}
        </div>
        <div v-if="reviewDlg.item.merge?.mergeable" class="meta" style="margin-top: 10px">
          <b>合并判断：</b>{{ mergeTagText(reviewDlg.item) }}
          <template v-if="reviewDlg.item.merge?.candidate && reviewDlg.item.merge.relation !== 'DRAFT_GROUP'">
            · 候选已发布规则 {{ reviewDlg.item.merge.candidate.code }} {{ reviewDlg.item.merge.candidate.name }}（{{ reviewLabel(reviewDlg.item.merge.candidate.reviewRequired) }}）
          </template>
        </div>
      </template>
      <template #footer>
        <template v-if="reviewDlg.group">
          <el-button v-if="reviewDlg.group.kind === 'GROUP_DRAFT'" type="primary" @click="runGroupPrimary(reviewDlg.group)">
            合并 {{ reviewDlg.group.items.length }} 条
          </el-button>
          <el-button v-else type="primary" @click="runGroupPrimary(reviewDlg.group)">
            并入 {{ reviewDlg.group.members.length }} 条
          </el-button>
          <el-button @click="reviewDlg.visible = false">关闭</el-button>
        </template>
        <template v-else-if="reviewDlg.item && reviewDlg.item.status === 'pending'">
          <template v-if="reviewDlg.item.decisionType === 'new_rule'">
            <el-button v-if="reviewDlg.item.merge?.relation === 'STRICTER' && reviewDlg.item.merge?.candidate"
                       @click="handleReviewMore('replace_published', reviewDlg.item)">替换现行</el-button>
            <el-button v-if="primaryKind(reviewDlg.item) !== 'approve'"
                       @click="handleReviewMore('approve', reviewDlg.item)">通过（不合并）</el-button>
            <el-button @click="resolveReview(reviewDlg.item, { resolution: 'reject' })">驳回</el-button>
            <el-button type="primary" @click="runPrimaryReview(reviewDlg.item)">{{ reviewPrimaryLabel(reviewDlg.item) }}</el-button>
          </template>
          <template v-else>
            <el-button v-for="action in reviewActions(reviewDlg.item.decisionType)" :key="action.resolution"
                       :type="action.type" @click="resolveReview(reviewDlg.item, action)">{{ action.label }}</el-button>
            <el-button @click="reviewDlg.visible = false">关闭</el-button>
          </template>
        </template>
        <el-button v-else @click="reviewDlg.visible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="reviewMergeDlg.visible" title="合并草稿规则" width="760px">
      <template v-if="reviewMergeDlg.item">
        <p class="hint" style="margin: 0 0 10px">
          这些草稿属于同一义务。选择保留哪一条，其余作为纳入依据并入；只有保留项会进入发布审核。
        </p>
        <el-radio-group v-model="reviewMergeDlg.keeperRuleId" class="merge-group-list">
          <el-popover v-for="id in reviewMergeDlg.groupRuleIds" :key="id" :disabled="!ruleSources(id).length"
                      trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
            <template #reference>
              <div class="merge-group-row">
                <el-radio :value="id">
                  <b>{{ ruleLabel(rulesById.get(id)) }}</b>
                  <span v-if="id === reviewMergeDlg.defaultKeeperId" class="hint">（建议保留，最严）</span>
                </el-radio>
                <span class="hint">{{ ruleDslSummary(rulesById.get(id)) }}</span>
              </div>
            </template>
            <div class="clause-source-body"><RuleSourceList :sources="ruleSources(id)" title="条款依据" /></div>
          </el-popover>
        </el-radio-group>
        <div class="hint" style="margin-top: 10px">
          确认后将并入 {{ Math.max(0, (reviewMergeDlg.groupRuleIds || []).length - 1) }} 条草稿。
        </div>
      </template>
      <template #footer>
        <el-button @click="reviewMergeDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="reviewMergeDlg.busy" @click="confirmMergeGroup">确认合并</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { applyRuleMerge, createRuleCategory, createRuleSet, deleteRuleCategory, getMergePreview, getRuleLayerRelation, getRuleReviews, getRuleSource, getRuleTree, getRules, mergeDraftReviews, renameRuleCategory, resolveRuleReview, ruleTransition, toggleRule } from '../api'
import { scenarioName } from '../revise'
import { explainCondition, explainDsl } from '../ruleDsl'
import RuleSourceList from '../components/RuleSourceList.vue'

const tree = ref([])
const rules = ref([])
const activeTab = ref('query')
const tabReady = ref(false)
const setId = ref(null)
const categoryName = ref('')
const setName = ref('')
const source = ref('all')
const keyword = ref('')
const reviewRequired = ref('all')
const enabled = ref('all')
const basisDoc = ref('all')
const open = ref(false)
const active = ref(null)
const sources = ref([])
const layerRelation = ref(null)
const reviewLayerRelation = ref(null)
const catDlg = ref(false)
const renameDlg = ref(false)
const renameId = ref(null)
const renameName = ref('')
const setDlg = ref(false)
const catName = ref('')
const setForm = ref({ categoryId: null, name: '', description: '', groupCode: 'OTHER', leaseSegment: '' })
// 分组只做业务归类：租赁分组下必须再选条线，其余分组不能带条线
const groupOptions = [
  { value: 'ASSET', label: '资产处置' },
  { value: 'GUARANTEE', label: '对外担保' },
  { value: 'LEASE', label: '资产租赁' },
  { value: 'OTHER', label: '未归集' }
]
const GROUP_ORDER = { ASSET: 0, GUARANTEE: 1, LEASE: 2, OTHER: 3 }
function isLeaseGroupStart(category, set) {
  if (set.groupCode !== 'LEASE') return false
  return (category.sets || []).find(item => item.groupCode === 'LEASE') === set
}

const mergeDlg = ref(false)
const mergePlans = ref([])
const mergeOnlyActionable = ref(false)
const merging = ref(false)

const currentLabel = computed(() => `${categoryName.value || '分类'} / ${setName.value || '规则集'}`)
const publishedRules = computed(() => rules.value.filter(r => r.status === 'published'))
const inSet = computed(() => rules.value.filter(r => r.setId === setId.value))
// 已发布规则库口径：仅 status=published（含已停用），不含草稿/驳回/已合并
const publishedInSet = computed(() => inSet.value.filter(r => r.status === 'published'))
function sourceList(row) {
  return Array.isArray(row?.sources) ? row.sources : []
}
function policyTitleText(title) {
  const raw = String(title || '').trim()
  if (!raw) return ''
  return `《${raw.replace(/^《+/, '').replace(/》+$/, '')}》`
}
function sourceLabel(s) {
  const doc = policyTitleText(s?.policyTitle)
  const clause = s?.clauseNo || s?.clauseKey || ''
  if (doc && clause) return `${doc}${clause}`
  return doc || clause
}
function primarySource(row) {
  const list = sourceList(row)
  return list.find(s => s.sourceRole === 'PRIMARY') || list[0] || null
}
function basisText(row) {
  const list = sourceList(row)
  if (!list.length) return row?.clauseRef || '—'
  const label = sourceLabel(primarySource(row)) || row?.clauseRef || '—'
  return list.length > 1 ? `${label} 等 ${list.length} 份` : label
}
function basisLabelOf(rule, fallback = '') {
  const list = sourceList(rule)
  if (list.length) return sourceLabel(list.find(s => s.sourceRole === 'PRIMARY') || list[0]) || fallback || '—'
  return rule?.clauseRef || fallback || '—'
}
function basisTitle(row) {
  const list = sourceList(row)
  if (!list.length) return row?.clauseRef || ''
  return list.map(sourceLabel).filter(Boolean).join('；')
}
function basisDocKeys(row) {
  return [...new Set(sourceList(row).map(s => policyTitleText(s.policyTitle)).filter(Boolean))]
}
const basisDocOptions = computed(() => {
  const counts = new Map()
  for (const r of publishedInSet.value) {
    for (const key of basisDocKeys(r)) counts.set(key, (counts.get(key) || 0) + 1)
  }
  return [...counts.entries()]
    .sort((a, b) => a[0].localeCompare(b[0], 'zh'))
    .map(([value, count]) => ({ value, count }))
})
const cards = computed(() => [
  { label: '已发布规则', value: publishedInSet.value.length },
  { label: '启用中', value: publishedInSet.value.filter(r => r.enabled).length },
  { label: '已停用', value: publishedInSet.value.filter(r => !r.enabled).length },
  { label: 'AI拆解', value: publishedInSet.value.filter(r => isAi(r)).length }
])
const shown = computed(() => publishedInSet.value.filter(r => {
  if (source.value === 'ai' && !isAi(r)) return false
  if (source.value === 'builtin' && isAi(r)) return false
  if (reviewRequired.value !== 'all' && r.reviewRequired !== reviewRequired.value) return false
  if (enabled.value === 'on' && !r.enabled) return false
  if (enabled.value === 'off' && r.enabled) return false
  if (basisDoc.value !== 'all' && !basisDocKeys(r).includes(basisDoc.value)) return false
  const q = keyword.value.trim().toLowerCase()
  if (q) {
    const docs = sourceList(r).map(s => `${s.policyTitle || ''} ${s.clauseNo || ''}`).join(' ')
    const text = `${r.code || ''} ${r.name || ''} ${r.clauseRef || ''} ${docs}`.toLowerCase()
    if (!text.includes(q)) return false
  }
  return true
}))
function resetFilters() {
  keyword.value = ''
  reviewRequired.value = 'all'
  enabled.value = 'all'
  basisDoc.value = 'all'
  source.value = 'all'
}
const conditions = computed(() => {
  if (!active.value?.dsl) return []
  try {
    const parsed = JSON.parse(active.value.dsl)
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
})

function isAi(row) {
  return String(row.code || '').startsWith('D-')
}
const pendingReviews = ref([])
const resolvedReviews = ref([])
const reviewType = ref('all')
const reviewStatus = ref('pending')
const reviewKeyword = ref('')
const reviewScenario = ref([])
const reviewHit = ref([])
const reviewBasis = ref([])
const REVIEW_SCENARIO_EMPTY = '__none__'
const reviewDlg = ref({ visible: false, item: null, group: null })
const reviewExpanded = ref({})
const reviewMergeDlg = ref({ visible: false, item: null, groupRuleIds: [], keeperRuleId: null, defaultKeeperId: null, busy: false })
const selectedSet = computed(() => {
  for (const category of tree.value) {
    const set = (category.sets || []).find(item => item.id === setId.value)
    if (set) return set
  }
  return null
})
const rulesById = computed(() => new Map(rules.value.map(rule => [rule.id, rule])))
const mergedByTarget = computed(() => {
  const map = new Map()
  for (const rule of rules.value) {
    if (rule.mergedInto == null) continue
    if (!map.has(rule.mergedInto)) map.set(rule.mergedInto, [])
    map.get(rule.mergedInto).push(rule)
  }
  return map
})
function mergedChildCodes(row) {
  return (mergedByTarget.value.get(row.id) || []).map(rule => rule.code || `#${rule.id}`)
}
function mergedTargetCode(row) {
  if (row.mergedInto == null) return ''
  const target = rulesById.value.get(row.mergedInto)
  return target?.code || `#${row.mergedInto}`
}
function reviewMeta(item) {
  let scenario = item.scenario
  let leaseSegment = item.leaseSegment
  const ids = [item.publishedRuleId, item.draftRuleId, item.otherRuleId, item.left?.id, item.right?.id]
  for (const id of ids) {
    if (id == null) continue
    const rule = rulesById.value.get(id)
    if (!rule) continue
    if (!scenario && rule.scenario) scenario = rule.scenario
    if (!leaseSegment && rule.leaseSegment) leaseSegment = rule.leaseSegment
  }
  return { scenario, leaseSegment }
}
function reviewMatchesSet(item, set) {
  if (!set) return false
  const meta = reviewMeta(item)
  const group = set.groupCode
    || ({ asset: 'ASSET', guarantee: 'GUARANTEE', lease: 'LEASE' }[set.scenario] || 'OTHER')
  if (group === 'LEASE') {
    if (meta.scenario !== 'lease') return false
    return !set.leaseSegment || !meta.leaseSegment || meta.leaseSegment === set.leaseSegment
  }
  if (group === 'ASSET') return meta.scenario === 'asset'
  if (group === 'GUARANTEE') return meta.scenario === 'guarantee'
  return !meta.scenario || meta.scenario === 'other'
}
function reviewCountForSet(set) {
  return pendingReviews.value.filter(item => reviewMatchesSet(item, set)).length
}
function publishedCountForSet(set) {
  return rules.value.filter(r => r.setId === set.id && r.status === 'published').length
}
const scopedReviews = computed(() => pendingReviews.value.filter(item => reviewMatchesSet(item, selectedSet.value)))
const scopedResolved = computed(() => resolvedReviews.value.filter(item => reviewMatchesSet(item, selectedSet.value)))
const tableBase = computed(() => reviewStatus.value === 'pending' ? scopedReviews.value : scopedResolved.value)
const reviewScenarioOptions = computed(() => {
  const map = new Map()
  for (const item of tableBase.value) {
    const raw = reviewMeta(item).scenario || ''
    const value = raw || REVIEW_SCENARIO_EMPTY
    if (!map.has(value)) map.set(value, raw ? scenarioName(raw) : '—')
  }
  return [...map.entries()]
    .map(([value, label]) => ({ value, label }))
    .sort((a, b) => a.label.localeCompare(b.label, 'zh'))
})
const reviewBasisOptions = computed(() => {
  const docs = new Set()
  for (const item of tableBase.value) {
    for (const s of sourceList(reviewBasisRule(item))) {
      const title = policyTitleText(s.policyTitle)
      if (title) docs.add(title)
    }
  }
  return [...docs].sort((a, b) => a.localeCompare(b, 'zh'))
})
function reviewOwnRule(item) {
  if (!item) return null
  const id = item.decisionType === 'coverage'
    ? (item.otherRuleId ?? item.right?.id ?? item.draftRuleId ?? null)
    : (item.draftRuleId ?? item.right?.id ?? null)
  return id == null ? null : (rulesById.value.get(id) || null)
}
function needsManualMerge(item) {
  if (!item || item.status !== 'pending') return false
  if (item.decisionType === 'coverage') return !!item.merge?.candidate
  return item.decisionType === 'new_rule'
    && ['merge_group', 'merge_into'].includes(primaryKind(item))
}
const pendingMergeCount = computed(() => tableBase.value.filter(needsManualMerge).length)
function isExclusiveNewRule(item) {
  return item.decisionType === 'new_rule' && !needsManualMerge(item)
}
function reviewPassesFilter(item) {
  if (reviewType.value === 'pending_merge') {
    if (!needsManualMerge(item)) return false
  } else if (reviewType.value === 'new_rule') {
    if (!isExclusiveNewRule(item)) return false
  } else if (reviewType.value !== 'all' && item.decisionType !== reviewType.value) return false
  const q = reviewKeyword.value.trim().toLowerCase()
  if (q) {
    const text = `${reviewRuleName(item)} ${item.clauseNo || ''} ${item.left?.code || ''} ${item.left?.name || ''}`.toLowerCase()
    if (!text.includes(q)) return false
  }
  return true
}
function reviewGroupKey(item) {
  if (!item || item.status !== 'pending') return null
  if (item.decisionType !== 'new_rule' && item.decisionType !== 'coverage') return null
  const m = item.merge || {}
  if (item.decisionType === 'new_rule' && m.kind === 'DRAFT_GROUP' && (m.groupSize || 0) > 1) {
    const ids = [...(m.groupRuleIds || [])].sort((a, b) => a - b).join('-')
    return `draft:${m.keeperRuleId ?? '?'}:${ids}`
  }
  if (m.kind === 'PUBLISHED' && m.candidate?.id != null && (m.relation === 'EQUAL' || m.relation === 'LOOSER')) {
    return `published:${m.candidate.id}`
  }
  return null
}
function singleRow(item) {
  return {
    key: `item:${item.id}`,
    kind: 'SINGLE',
    item,
    anchor: item,
    keeperItem: null,
    keeperRule: reviewOwnRule(item),
    members: [],
    items: [item]
  }
}
function buildGroupRow(key, items) {
  const kind = items[0].merge?.kind
  if (kind === 'DRAFT_GROUP') {
    const keeperId = items[0].merge?.keeperRuleId
    const keeperItem = items.find(item => item.draftRuleId === keeperId) || items[0]
    const members = items.filter(item => item.id !== keeperItem.id)
    const keeperRule = reviewOwnRule(keeperItem) || rulesById.value.get(keeperId) || null
    return {
      key,
      kind: 'GROUP_DRAFT',
      group: true,
      anchor: keeperItem,
      keeperItem,
      keeperRule,
      members,
      items
    }
  }
  const candidate = items[0].merge?.candidate || {}
  const keeperRule = rulesById.value.get(candidate.id) || { ...candidate, sources: [], clauseRef: '' }
  return {
    key,
    kind: 'GROUP_PUBLISHED',
    group: true,
    anchor: items[0],
    keeperItem: null,
    keeperRule,
    members: items,
    items,
    candidate
  }
}
const unfilteredShownRows = computed(() => {
  const base = tableBase.value
  if (reviewStatus.value !== 'pending') {
    return base.filter(reviewPassesFilter).map(singleRow)
  }
  const groupMembers = new Map()
  for (const item of scopedReviews.value) {
    const key = reviewGroupKey(item)
    if (!key) continue
    if (!groupMembers.has(key)) groupMembers.set(key, [])
    groupMembers.get(key).push(item)
  }
  const rows = []
  const emitted = new Set()
  for (const item of base) {
    const key = reviewGroupKey(item)
    if (!key) {
      if (reviewPassesFilter(item)) rows.push(singleRow(item))
      continue
    }
    if (emitted.has(key)) continue
    emitted.add(key)
    const items = groupMembers.get(key) || [item]
    if (!items.some(reviewPassesFilter)) continue
    rows.push(buildGroupRow(key, items))
  }
  return rows
})
const shownRows = computed(() => unfilteredShownRows.value.filter(rowPassesFilter))
const shownReviewCount = computed(() =>
  shownRows.value.reduce((sum, row) => sum + (row.items?.length || 1), 0))
const reviewKpis = computed(() => [
  { label: '待审核', value: scopedReviews.value.length },
  { label: '可合并', value: scopedReviews.value.filter(item => item.merge?.mergeable).length },
  { label: '冲突 / 更新', value: scopedReviews.value.filter(item => ['conflict', 'update'].includes(item.decisionType)).length },
  { label: '新规则', value: scopedReviews.value.filter(isExclusiveNewRule).length }
])
function reviewCount(type) {
  if (type === 'new_rule') return tableBase.value.filter(isExclusiveNewRule).length
  return tableBase.value.filter(item => item.decisionType === type).length
}
function reviewTitle(type) {
  return { conflict: '结论冲突', update: '建议更新', new_rule: '新规则', coverage: '合并详情' }[type] || type
}
function rowCode(row) {
  if (row.kind === 'GROUP_PUBLISHED') {
    const rule = row.keeperRule || row.candidate || {}
    return rule.code || ''
  }
  if (row.kind === 'GROUP_DRAFT') {
    return row.keeperItem?.right?.code || reviewOwnRule(row.keeperItem)?.code || ''
  }
  return row.item?.right?.code || reviewOwnRule(row.item)?.code || ''
}
function reviewRuleName(item) {
  if (!item) return ''
  return item.proposedName || item.right?.name || item.left?.name || (item.decisionType === 'new_rule' ? '新规则' : '未命名规则')
}
function reviewSubline(item) {
  const code = item.right?.code || item.draftRuleId || ''
  const clause = item.clauseNo || ''
  if (item.decisionType === 'new_rule') return ['草稿', clause].filter(Boolean).join(' · ')
  return clause || (code ? `规则 ${code}` : '')
}
function reviewLabel(v) {
  return v === true ? '需人工复核' : v === false ? '确定违规' : ''
}
function reviewReviewRequired(item) {
  if (!item) return null
  return item.proposedReviewRequired ?? item.right?.reviewRequired ?? item.left?.reviewRequired ?? null
}
function reviewCheckHint(item) {
  if (!item || reviewReviewRequired(item) === false) return ''
  return item.proposedCheckHint || item.checkHint || item.right?.checkHint || ''
}
function reviewDslText(item) {
  const dsl = item.proposedDsl || item.right?.dsl || item.left?.dsl
  return explainDsl(dsl)
}
function relationLabel(rel) {
  return { EQUAL: '同标准', LOOSER: '更宽', STRICTER: '更严', INCOMPARABLE: '不可比较' }[rel]
    || (rel ? relationText(rel) : '')
}
function segmentLabel(segment) {
  return { GOVERNMENT: '政府物业', COLLECTIVE: '集体物业' }[segment] || ''
}
function stageLabel(stage) {
  const map = {
    LEASING: '公开招租', NOTICE: '招租公告', SCHEME: '招租方案', SCHEME_PUBLICITY: '方案公示',
    PLATFORM_SUBMIT: '平台提交', CONTRACT: '合同管理', CONTRACT_FILING: '合同备案',
    FILING: '备案', APPROVAL: '审批', DECISION: '内部决策', ADMISSION: '标的准入',
    EXCEPTION: '非公开例外', APPRAISAL: '评估', GENERAL: '通用'
  }
  return map[stage] || stage || ''
}
function dimensionText(dim) {
  if (!dim) return ''
  const fieldLabels = {
    lease_area_sqm: '面积', monthly_rent: '月租金', public_notice_days: '公示期限',
    lease_term_months: '租赁期限', platform_type: '发布渠道', change_type: '变更类型',
    lease_method: '招租方式', lease_trade_method: '交易方式',
    single_source_lawfulness: '单一来源合法性', direct_agreement_lawfulness: '直接协议合法性',
    sublease_support: '转租分租例外证明',
    tenant_type: '承租对象', contract_type: '合同类型',
    property_type: '物业类型', revenue_mode: '收益模式', entity_type: '主体类型',
    is_renewal: '是否续租', original_lease_area_sqm: '原租赁合同出租面积',
    original_lease_term_months: '原租赁合同出租期限', has_rent_free_clause: '是否约定免租期',
    third_party_assessment_status: '第三方评估报告状态'
  }
  const opLabels = { RANGE: '数值门槛', SET: '集合取值', EQ: '等值条件', FIELD: '字段比较', MATERIAL: '材料要求' }
  return String(dim).split(',').map(part => {
    if (part.startsWith('material:')) return `材料「${part.slice('material:'.length)}」`
    const [field, opClass] = part.split('|')
    const label = fieldLabels[field] || field
    return opLabels[opClass] ? `${label}（${opLabels[opClass]}）` : label
  }).filter(Boolean).join('、')
}
function rowKeeperName(row) {
  if (row.kind === 'GROUP_PUBLISHED') {
    const r = row.keeperRule || row.candidate || {}
    return `${r.code || ''} ${r.name || ''}`.trim() || '已发布规则'
  }
  if (row.kind === 'GROUP_DRAFT') return reviewRuleName(row.keeperItem)
  return reviewRuleName(row.item)
}
function rowKeeperSubline(row) {
  if (row.kind === 'GROUP_PUBLISHED') return '已发布规则 · 现行标准'
  if (row.kind === 'GROUP_DRAFT') return reviewSubline(row.keeperItem)
  return reviewSubline(row.item)
}
function reviewNameHint(item) {
  const m = item?.merge
  if (!m) return ''
  if (m.kind === 'OBLIGATION_BRANCHES' && (m.familySize || 0) > 1) {
    return `同一义务共 ${m.familySize} 条，条件不同需各自发布`
  }
  return ''
}
function rowScenario(row) {
  return scenarioName(reviewMeta(row.anchor).scenario) || '—'
}
function rowReviewRequired(row) {
  if (row.kind === 'GROUP_PUBLISHED') return row.keeperRule?.reviewRequired ?? row.anchor.proposedReviewRequired ?? null
  if (row.kind === 'GROUP_DRAFT') return row.keeperItem.proposedReviewRequired ?? row.keeperRule?.reviewRequired ?? null
  return reviewReviewRequired(row.item)
}
function rowPolicyDocs(row) {
  const docs = new Set()
  const list = [...rowKeeperSources(row), ...(row.members || []).flatMap(memberSources)]
  for (const s of list) {
    const title = policyTitleText(s.policyTitle)
    if (title) docs.add(title)
  }
  return docs
}
function rowPassesFilter(row) {
  if (reviewScenario.value.length) {
    const raw = reviewMeta(row.anchor).scenario || ''
    if (!reviewScenario.value.includes(raw || REVIEW_SCENARIO_EMPTY)) return false
  }
  if (reviewHit.value.length) {
    const required = rowReviewRequired(row)
    if (required == null || !reviewHit.value.includes(String(required))) return false
  }
  if (reviewBasis.value.length) {
    const docs = rowPolicyDocs(row)
    if (!reviewBasis.value.some(doc => docs.has(doc))) return false
  }
  return true
}
function rowDslText(row) {
  if (row.kind === 'GROUP_PUBLISHED') {
    const first = row.members[0]
    return explainDsl(first?.proposedDsl || reviewOwnRule(first)?.dsl) || '—'
  }
  if (row.kind === 'GROUP_DRAFT') {
    return explainDsl(row.keeperRule?.dsl || row.keeperItem.proposedDsl) || '—'
  }
  return reviewDslText(row.item) || '—'
}
function rowLeft(row) {
  if (row.kind === 'GROUP_PUBLISHED') return null
  if (row.kind === 'GROUP_DRAFT') return row.keeperItem.left || null
  return row.item.left || null
}
function reviewBasisRule(item) {
  return reviewOwnRule(item) || { sources: [], clauseRef: item?.clauseNo || '' }
}
function rowKeeperBasisRule(row) {
  if (row.kind === 'GROUP_PUBLISHED') return row.keeperRule || { sources: [], clauseRef: '' }
  if (row.kind === 'GROUP_DRAFT') return reviewBasisRule(row.keeperItem)
  return reviewBasisRule(row.item)
}
function rowKeeperBasisText(row) {
  return basisText(rowKeeperBasisRule(row))
}
function rowKeeperBasisTitle(row) {
  const rule = rowKeeperBasisRule(row)
  return basisTitle(rule) || rule.clauseRef || ''
}
function memberBasisText(item) {
  return basisText(reviewBasisRule(item))
}
function memberBasisTitle(item) {
  const rule = reviewBasisRule(item)
  return basisTitle(rule) || rule.clauseRef || ''
}
function rowKeeperSources(row) {
  return sourceList(rowKeeperBasisRule(row))
}
function memberSources(item) {
  return sourceList(reviewBasisRule(item))
}
function isReviewExpanded(row) {
  return !!reviewExpanded.value[row?.key]
}
function toggleReviewExpand(row) {
  reviewExpanded.value = { ...reviewExpanded.value, [row.key]: !reviewExpanded.value[row.key] }
}
function rowVisibleMembers(row) {
  const list = row.members || []
  if (!list.length) return []
  return isReviewExpanded(row) ? list : [list[0]]
}
function rowHiddenMemberCount(row) {
  return Math.max(0, (row.members || []).length - 1)
}
function memberLabel(item) {
  if (!item) return ''
  const code = item.right?.code || ''
  const name = reviewRuleName(item)
  return [code, name].filter(Boolean).join(' ')
}
function memberRelationText(item, row) {
  const rel = row.kind === 'GROUP_DRAFT' ? item.merge?.keeperRelation : item.merge?.relation
  return relationLabel(rel)
}
function mergeDetailMembers(row) {
  return (row.members || []).map(item => ({
    item,
    rule: reviewOwnRule(item),
    relation: row.kind === 'GROUP_DRAFT' ? item.merge?.keeperRelation : item.merge?.relation
  }))
}
function mergeKeeperLabel(row) {
  if (row.kind === 'GROUP_PUBLISHED') {
    const r = row.keeperRule || row.candidate || {}
    return `${r.code || ''} ${r.name || ''}`.trim()
  }
  return reviewRuleName(row.keeperItem)
}
function mergeKeeperReviewRequired(row) {
  if (row.kind === 'GROUP_PUBLISHED') return row.keeperRule?.reviewRequired ?? null
  return row.keeperItem.proposedReviewRequired ?? row.keeperRule?.reviewRequired ?? null
}
function mergeKeeperDslText(row) {
  const rule = row.kind === 'GROUP_PUBLISHED' ? row.keeperRule : (reviewOwnRule(row.keeperItem) || row.keeperRule)
  return explainDsl(rule?.dsl || row.keeperItem?.proposedDsl) || '—'
}
function mergeKeeperSources(row) {
  if (row.kind === 'GROUP_PUBLISHED') return sourceList(row.keeperRule)
  return sourceList(reviewOwnRule(row.keeperItem))
}
function mergeKeeperFallback(row) {
  if (row.kind === 'GROUP_PUBLISHED') return row.keeperRule?.clauseRef || '—'
  return row.keeperItem.clauseNo || '—'
}
function mergeMemberNames(row) {
  return (row.members || []).map(item => `「${memberLabel(item)}」`).join('、')
}
function mergeGroupConclusion(row) {
  const bs = (row.members || []).map(item => reviewRuleName(item)).join('、')
  const a = mergeKeeperLabel(row)
  return bs ? `${bs} 并入 ${a}` : `保留 ${a}`
}
function mergeGroupRelationLabel(row) {
  const rels = (row.members || []).map(item =>
    row.kind === 'GROUP_DRAFT' ? item.merge?.keeperRelation : item.merge?.relation).filter(Boolean)
  if (!rels.length) return '同一义务'
  return [...new Set(rels.map(relationLabel))].join(' / ')
}
function mergeReasonObligation(row) {
  const meta = reviewMeta(row.anchor)
  const parts = []
  const scenario = scenarioName(meta.scenario)
  if (scenario) parts.push(scenario)
  const seg = segmentLabel(meta.leaseSegment)
  if (seg) parts.push(seg)
  const stage = row.anchor.merge?.stage || row.members?.[0]?.merge?.stage
  if (stage && stage !== 'GENERAL') parts.push(stageLabel(stage))
  return parts.length ? `${parts.join(' · ')}，属于同一义务` : '属于同一义务'
}
function mergeReasonDimension(row) {
  const dim = row.anchor.merge?.dimension || row.members?.[0]?.merge?.dimension
  const label = dimensionText(dim)
  return label ? `条件维度一致：${label}` : '条件维度一致'
}
function mergeCompareLines(row) {
  const a = mergeKeeperLabel(row)
  return mergeDetailMembers(row).map(({ item, relation }) => {
    const b = reviewRuleName(item)
    if (relation === 'EQUAL') return `${b} 与 ${a} 判定标准相同`
    if (relation === 'LOOSER') return `${b} 条件更宽，${a} 的判定标准已覆盖它，合并后不降低标准`
    if (relation === 'STRICTER') return `${b} 比 ${a} 更严，不能直接并入`
    return `${b} 与 ${a} 的判定标准不可直接比较`
  })
}
function mergeReasonBasis(row) {
  const aSources = mergeKeeperSources(row)
  const aLabel = aSources.length ? basisLabelOf({ sources: aSources }) : mergeKeeperFallback(row)
  const parts = [`A 依据：${aLabel}`]
  for (const { item, rule } of mergeDetailMembers(row)) {
    const bSources = sourceList(rule)
    const bLabel = bSources.length ? basisLabelOf({ sources: bSources }) : (item.clauseNo || '—')
    parts.push(`${reviewRuleName(item)} 依据：${bLabel}`)
  }
  if (row.kind === 'GROUP_PUBLISHED') parts.push('并入后 B 的出处记为 A 的纳入依据')
  return parts.join('；')
}
function mergeTagText(item) {
  const m = item?.merge
  if (!m) return '—'
  if (m.kind === 'DRAFT_GROUP' && (m.groupSize || 0) > 1) return `同组 ${m.groupSize} 条`
  if (!m.candidate) {
    if ((m.familySize || 0) > 1) return `同一义务 ${m.familySize} 条`
    return '独立新规则'
  }
  if (m.relation === 'INCOMPARABLE') return '不可比较'
  const rel = { EQUAL: '同标准', STRICTER: '更严', LOOSER: '更宽' }[m.relation] || m.relation
  return `可合并·${rel}`
}
function mergeTagType(item) {
  const m = item?.merge
  if (!m || !m.mergeable) return 'info'
  if (m.kind === 'DRAFT_GROUP') return 'warning'
  if (m.relation === 'STRICTER') return 'warning'
  if (m.relation === 'INCOMPARABLE') return 'info'
  return 'success'
}
function primaryKind(row) {
  const m = row?.merge || {}
  if (row?.decisionType !== 'new_rule') return 'simple'
  if (m.kind === 'DRAFT_GROUP' && (m.groupSize || 0) > 1) return 'merge_group'
  if (m.relation === 'EQUAL' || m.relation === 'LOOSER') return 'merge_into'
  if (m.relation === 'STRICTER') return 'publish_branch'
  return 'approve'
}
function reviewPrimaryLabel(row) {
  const m = row?.merge || {}
  const kind = primaryKind(row)
  if (kind === 'merge_group') return `合并 ${m.groupSize} 条`
  if (kind === 'merge_into') return `并入 ${m.candidate?.code || '已发布规则'}`
  if (kind === 'publish_branch') return '发布为更严分支'
  return reviewActions(row.decisionType)[0]?.label || '通过'
}
function resolutionText(res) {
  return {
    approve: '已通过发布', reject: '已驳回', merge_into: '已并入已发布规则',
    replace_published: '已替换现行标准', merge_drafts: '已并入保留草稿',
    keep_published: '保留现行', replace: '已替换为新标准',
    pick_left: '采用左边', pick_right: '采用右边',
    keep_both: '两条都保留', keep_wider: '只留更宽'
  }[res] || res || '已处理'
}
function ruleLabel(rule) {
  if (!rule) return '—'
  return `${rule.code || ''} ${rule.name || ''}（${reviewLabel(rule.reviewRequired) || '-'}）`.trim()
}
function ruleDslSummary(rule) {
  return rule ? explainDsl(rule.dsl) : ''
}
function ruleSources(id) {
  return sourceList(rulesById.value.get(id))
}
const clausePopperOptions = {
  modifiers: [
    { name: 'flip', options: { fallbackStrategy: 'bestFit', padding: 8 } },
    { name: 'preventOverflow', options: { padding: 8, altAxis: true } },
    {
      name: 'clauseSourceMaxHeight',
      phase: 'beforeWrite',
      fn({ state, instance }) {
        const side = String(state.placement || '').split('-')[0]
        const ref = state.rects.reference
        const vh = window.innerHeight
        const space = side === 'top' ? ref.top - 20 : vh - ref.bottom - 20
        const maxBody = Math.max(120, space - 28)
        instance.elements.popper?.style.setProperty('--clause-pop-max-h', `${maxBody}px`)
      }
    }
  ]
}
function reviewLayerRuleId(item) {
  return item?.draftRuleId ?? item?.publishedRuleId ?? item?.right?.id ?? item?.left?.id ?? null
}
async function loadReviewLayerRelation(item) {
  reviewLayerRelation.value = null
  const ruleId = reviewLayerRuleId(item)
  if (ruleId == null) return
  try {
    const rel = await getRuleLayerRelation(ruleId)
    if (reviewDlg.value.item?.id !== item.id) return
    reviewLayerRelation.value = rel
  } catch {
    // 规则尚未落库或接口不可用时，详情页仍只展示规则本身
  }
}
function openReviewDetail(row) {
  reviewDlg.value = { visible: true, item: row, group: null }
  loadReviewLayerRelation(row)
}
function openReviewRow(row) {
  if (row.group) {
    reviewLayerRelation.value = null
    reviewDlg.value = { visible: true, item: row.anchor, group: row }
  } else {
    openReviewDetail(row.item)
  }
}
const reviewDialogTitle = computed(() => {
  const row = reviewDlg.value.group
  if (row) return `合并详情 · ${rowKeeperName(row)}`
  const item = reviewDlg.value.item
  return item ? `${reviewTitle(item.decisionType)} · ${reviewRuleName(item)}` : '审核详情'
})
const singleDetailSources = computed(() => sourceList(reviewOwnRule(reviewDlg.value.item)))
function reviewDetail(item) {
  return item.detail
}
function reviewSummary(item) {
  const text = reviewDetail(item) || ''
  if (item?.decisionType === 'new_rule' && text === `新规则：${reviewRuleName(item)}`) return ''
  return text
}
function scopeText(label) {
  const text = String(label || '').trim()
  if (!text) return '未限定适用范围'
  return text === '本文档' ? '同一政策文件' : text
}
function reviewActions(type) {
  if (type === 'conflict') return [{ resolution: 'pick_left', label: '采用左边', type: 'primary' }, { resolution: 'pick_right', label: '采用右边', type: '' }]
  if (type === 'update') return [{ resolution: 'keep_published', label: '保留现行', type: '' }, { resolution: 'replace', label: '替换为新标准', type: 'primary' }]
  if (type === 'new_rule') return [{ resolution: 'approve', label: '通过', type: 'primary' }, { resolution: 'reject', label: '驳回', type: 'danger' }]
  return []
}
function familyTitle(plan) {
  const stage = plan?.stage || ''
  const point = String(plan?.mergeKey || '').split('|')[1] || ''
  const stageLabels = {
    LEASING: '公开招租', NOTICE: '招租公告', SCHEME: '招租方案', SCHEME_PUBLICITY: '方案公示',
    PLATFORM_SUBMIT: '平台提交', CONTRACT: '合同管理', CONTRACT_FILING: '合同备案',
    FILING: '备案', APPROVAL: '审批', DECISION: '内部决策', ADMISSION: '标的准入',
    EXCEPTION: '非公开例外', APPRAISAL: '评估'
  }
  const pointLabels = {
    PATH_GATE: '招租路径', PLATFORM_NOTICE: '平台公告', SCHEME: '招租方案',
    SCHEME_PUBLICITY: '方案公示', APPROVAL: '审批', FILING: '备案', DECISION: '内部决策',
    CONTRACT: '合同管理', ADMISSION: '标的准入', EXCEPTION: '非公开例外', APPRAISAL: '评估'
  }
  return stageLabels[stage] || pointLabels[point] || '规则合并'
}
function familyProcessedCount(plan) {
  let count = 0
  for (const b of plan.publicBranches || []) {
    count += (b.rules || []).filter(r => r.effective === false || r.mergedInto != null).length
  }
  for (const c of plan.companyBranches || []) {
    count += (c.rules || []).filter(r => companyApplied(r)).length
  }
  return count
}
function familySubtitle(plan) {
  const branches = plan.allPublicBranchCount ?? (plan.publicBranches?.length || 0)
  const companies = plan.allCompanyRuleCount
    ?? (plan.companyBranches || []).reduce((n, c) => n + (c.rules?.length || 0), 0)
  const processed = plan.processedCount ?? familyProcessedCount(plan)
  return `公共规则 ${branches} 个分支 · 公司规则 ${companies} 条`
    + (processed ? ` · 已处理 ${processed} 条` : '')
}
function branchTitle(branch) {
  const dim = String(branch?.dimension || '')
  if (dim.includes('lease_area_sqm')) return '面积门槛'
  if (dim.includes('monthly_rent')) return '租金门槛'
  if (dim.includes('public_notice_days')) return '公示期限'
  if (dim.includes('lease_term_months')) return '租赁期限'
  if (dim.includes('platform_type')) return '发布渠道'
  if (dim.includes('change_type')) return '核心条款变更'
  if (dim.includes('material:')) return '申报材料'
  if (dim.includes('lease_method') && dim.includes('nonpublic_lawfulness')) return '一般非公开情形'
  return branch?.winners?.[0]?.name || '条件分支'
}
const visibleMergePlans = computed(() => {
  if (!mergeOnlyActionable.value) return mergePlans.value
  return mergePlans.value.map(plan => {
    const allBranches = plan.publicBranches || []
    const allCompanies = plan.companyBranches || []
    const publicBranches = allBranches.filter(b => b.selectable)
    const companyBranches = allCompanies
      .map(c => ({ ...c, rules: (c.rules || []).filter(r => r.selectable) }))
      .filter(c => c.rules.length > 0)
    if (!publicBranches.length && !companyBranches.length) return null
    return {
      ...plan,
      publicBranches,
      companyBranches,
      allPublicBranchCount: allBranches.length,
      allCompanyRuleCount: allCompanies.reduce((n, c) => n + (c.rules?.length || 0), 0),
      processedCount: familyProcessedCount(plan)
    }
  }).filter(Boolean)
})
function relationText(relation) {
  return { STRICTER: '更严', LOOSER: '更宽', EQUAL: '同标准', INCOMPARABLE: '不可比较', NO_BASELINE: '无公共基线' }[relation] || relation
}
function companyHasLosers(company) {
  return (company.rules || []).filter(r => r.selectable).some(r => r.companyWinner === false)
}
function companyMergeLabel(company) {
  return companyHasLosers(company) ? '合并同公司规则' : '保留公司规则'
}
function companyRuleActionLabel(row) {
  if (row?.companyWinner !== false) return '保留公司规则'
  return row?.targetCode ? `并入 ${row.targetCode}` : '并入同公司规则'
}
function companyApplied(row) {
  if (!row || !row.rule) return false
  return row.rule.effective === false || row.rule.mergedInto != null
}
function companyAppliedLabel(row) {
  const target = row?.targetCode || (row?.rule?.mergedInto != null ? `#${row.rule.mergedInto}` : '')
  return target ? `已并入 ${target}` : '已并入同公司规则'
}
function mergeSuccessMessage(result) {
  const branches = []
  const companies = []
  for (const plan of mergePlans.value) {
    for (const b of plan.publicBranches || []) {
      if (b.selected && b.selectable) branches.push(branchTitle(b))
    }
    for (const c of plan.companyBranches || []) {
      for (const r of c.rules || []) {
        if (r.selected && r.selectable) {
          companies.push({
            code: r.rule.code,
            winner: r.companyWinner !== false,
            target: r.targetCode || '',
            relation: r.relation,
            baseline: (r.baseline || []).map(b => b.code).filter(Boolean).join('、') || '公共规则'
          })
        }
      }
    }
  }
  if (!branches.length && companies.length === 1) {
    const r = companies[0]
    if (!r.winner) {
      return `公司规则 ${r.code} 已并入同公司规则 ${r.target || '保留项'}（公共基线 ${r.baseline} 仅作对照）。`
    }
    if (r.relation === 'NO_BASELINE') {
      return `已保留公司规则 ${r.code}。`
    }
    return `已保留公司规则 ${r.code}（对比公共基线 ${r.baseline}：${relationText(r.relation)}）。`
  }
  return `已合并 ${result.appliedBranches ?? branches.length} 个公共分支、`
    + `${result.appliedCompanyRules ?? companies.length} 条公司规则，变更 ${result.changed ?? 0} 条规则。`
}
async function loadReviews() {
  pendingReviews.value = await getRuleReviews(null, 'pending')
  if (reviewStatus.value === 'resolved') {
    try {
      resolvedReviews.value = await getRuleReviews(null, 'resolved')
    } catch {
      resolvedReviews.value = []
    }
  }
}
async function loadResolved() {
  if (reviewStatus.value !== 'resolved') return
  try {
    resolvedReviews.value = await getRuleReviews(null, 'resolved')
  } catch {
    resolvedReviews.value = []
  }
}
async function resolveReview(item, action) {
  try {
    await resolveRuleReview(item.id, action.resolution)
    reviewDlg.value.visible = false
    ElMessage.success('已处理')
    await Promise.all([loadReviews(), load()])
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '处理失败')
    await Promise.all([loadReviews(), load()])
  }
}
// 批量通过只处理无需手动合并的新规则；待合并规则必须逐条确认合并目标与保留项
const filteredNewRules = computed(() => {
  if (reviewStatus.value !== 'pending') return []
  return scopedReviews.value.filter(reviewPassesFilter).filter(item => item.decisionType === 'new_rule')
})
const batchApprovable = computed(() => filteredNewRules.value.filter(item => !needsManualMerge(item)))
async function approveNewRules() {
  const rows = batchApprovable.value
  const manualCount = filteredNewRules.value.length - rows.length
  if (!rows.length) {
    ElMessage.warning('当前没有可批量通过的新规则，待合并规则需逐条处理')
    return
  }
  if (manualCount > 0) {
    try {
      await ElMessageBox.confirm(
        `当前有 ${manualCount} 条待合并规则需要逐条确认合并处理。将跳过这些规则，批量通过其余 ${rows.length} 条新规则。`,
        '批量通过新规则',
        { type: 'warning', confirmButtonText: `批量通过 ${rows.length} 条`, cancelButtonText: '取消' }
      )
    } catch { return }
  }
  await publishNewRules(rows)
}
async function publishNewRules(rows) {
  let done = 0
  for (const row of rows) {
    try {
      await resolveRuleReview(row.id, 'approve')
      done += 1
    } catch (e) {
      const reason = e.response?.data?.message || e.response?.data || '发布失败'
      ElMessage.error(done ? `已发布 ${done} 条，后续处理失败：${reason}` : reason)
      await Promise.all([loadReviews(), load()])
      return
    }
  }
  reviewDlg.value.visible = false
  ElMessage.success(`已发布 ${rows.length} 条规则`)
  await Promise.all([loadReviews(), load()])
}
async function runPrimaryReview(row) {
  const kind = primaryKind(row)
  if (kind === 'merge_group') {
    openMergeGroup(row)
    return
  }
  if (kind === 'merge_into') {
    await mergeIntoPublished(row)
    return
  }
  await resolveReview(row, { resolution: 'approve' })
}
async function mergeIntoPublished(row) {
  const cand = row.merge?.candidate
  if (!cand) return
  try {
    await ElMessageBox.confirm(
      `将把「${reviewRuleName(row)}」并入已发布规则「${cand.code} ${cand.name}」作为纳入依据，草稿不单独发布。`,
      '并入已发布规则',
      { type: 'warning', confirmButtonText: '确认并入', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await resolveRuleReview(row.id, 'merge_into', { targetRuleId: cand.id })
    reviewDlg.value.visible = false
    ElMessage.success(`已并入 ${cand.code}，草稿已标记为已合并`)
    await Promise.all([loadReviews(), load()])
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '合并失败')
    await Promise.all([loadReviews(), load()])
  }
}
function runGroupPrimary(row) {
  if (row.kind === 'GROUP_DRAFT') {
    openMergeGroup(row.keeperItem)
    return
  }
  if (row.kind === 'GROUP_PUBLISHED') {
    mergeGroupIntoPublished(row)
  }
}
async function mergeGroupIntoPublished(row) {
  const cand = row.keeperRule || row.candidate
  const members = row.members || []
  if (!cand || !members.length) return
  const names = members.map(item => `「${reviewRuleName(item)}」`).join('、')
  try {
    await ElMessageBox.confirm(
      `将把 ${names} 作为纳入依据并入已发布规则「${cand.code} ${cand.name}」，草稿不单独发布。`,
      '并入已发布规则',
      { type: 'warning', confirmButtonText: '确认并入', cancelButtonText: '取消' }
    )
  } catch { return }
  for (const item of members) {
    try {
      await resolveRuleReview(item.id, 'merge_into', { targetRuleId: cand.id })
    } catch (e) {
      ElMessage.error(e.response?.data?.message || '合并失败')
      await Promise.all([loadReviews(), load()])
      return
    }
  }
  reviewDlg.value.visible = false
  ElMessage.success(`已并入 ${cand.code}，共 ${members.length} 条草稿已标记为已合并`)
  await Promise.all([loadReviews(), load()])
}
function openMergeGroup(row) {
  const m = row.merge || {}
  const ids = m.groupRuleIds || []
  const defaultKeeper = m.keeperRuleId || ids[0] || null
  reviewDlg.value.visible = false
  reviewMergeDlg.value = {
    visible: true,
    item: row,
    groupRuleIds: ids,
    keeperRuleId: defaultKeeper,
    defaultKeeperId: defaultKeeper,
    busy: false
  }
}
async function confirmMergeGroup() {
  const dlg = reviewMergeDlg.value
  if (!dlg.keeperRuleId) {
    ElMessage.warning('请选择要保留的规则')
    return
  }
  const absorbed = (dlg.groupRuleIds || []).filter(id => id !== dlg.keeperRuleId)
  if (!absorbed.length) {
    ElMessage.warning('没有可并入的草稿')
    return
  }
  dlg.busy = true
  try {
    await mergeDraftReviews(dlg.keeperRuleId, absorbed)
    ElMessage.success(`已将 ${absorbed.length} 条草稿并入保留规则，保留规则仍待审核发布`)
    dlg.visible = false
    await Promise.all([loadReviews(), load()])
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '合并失败')
    await Promise.all([loadReviews(), load()])
  } finally {
    dlg.busy = false
  }
}
async function handleReviewMore(cmd, row) {
  if (cmd === 'reject') {
    await resolveReview(row, { resolution: 'reject' })
    return
  }
  if (cmd === 'approve') {
    await resolveReview(row, { resolution: 'approve' })
    return
  }
  if (cmd === 'replace_published') {
    const cand = row.merge?.candidate
    if (!cand) return
    try {
      await ElMessageBox.confirm(
        `将用「${reviewRuleName(row)}」替换已发布规则「${cand.code} ${cand.name}」的判定标准；原规则保留编号并更新内容。`,
        '替换现行标准',
        { type: 'warning', confirmButtonText: '替换', cancelButtonText: '取消' }
      )
    } catch { return }
    try {
      await resolveRuleReview(row.id, 'replace_published', { targetRuleId: cand.id })
      reviewDlg.value.visible = false
      ElMessage.success('已替换现行标准')
      await Promise.all([loadReviews(), load()])
    } catch (e) {
      ElMessage.error(e.response?.data?.message || '替换失败')
      await Promise.all([loadReviews(), load()])
    }
  }
}
async function load() {
  const [nextTree, nextRules] = await Promise.all([getRuleTree(), getRules(), loadReviews()])
  // 按分组排序，保证租赁分组下的两个条线规则集相邻
  tree.value = nextTree.map(c => ({
    ...c,
    sets: (c.sets || []).slice().sort((a, b) =>
      (GROUP_ORDER[a.groupCode] ?? 9) - (GROUP_ORDER[b.groupCode] ?? 9) || a.id - b.id)
  }))
  rules.value = nextRules
  const flat = tree.value.flatMap(c => (c.sets || []).map(set => ({ c, set })))
  const current = flat.find(x => x.set.id === setId.value)
  if (current) pick(current.c, current.set)
  else {
    const pendingSet = pendingReviews.value.length
      ? flat.find(x => pendingReviews.value.some(item => reviewMatchesSet(item, x.set)))
      : null
    const lease = flat.find(x => x.set.scenario === 'lease' && Number(x.set.ruleCount) > 0)
    const fullest = [...flat].sort((a, b) => Number(b.set.ruleCount) - Number(a.set.ruleCount))[0]
    const preferred = pendingSet || lease || (fullest && Number(fullest.set.ruleCount) > 0 ? fullest : flat[0])
    if (preferred) pick(preferred.c, preferred.set)
  }
  if (!tabReady.value) {
    activeTab.value = pendingReviews.value.length ? 'review' : 'query'
    tabReady.value = true
  }
}
function pick(category, set) {
  setId.value = set.id
  categoryName.value = category.name
  setName.value = set.name
  setForm.value.categoryId = category.id
  basisDoc.value = 'all'
}
function layerRelationText(relation) {
  return ({ STRICTER: '更严', EQUAL: '同标准', LOOSER: '宽于底线', NO_BASELINE: '无公共基线' })[relation] || relation || ''
}
async function openRow(row) {
  active.value = row
  open.value = true
  sources.value = []
  layerRelation.value = null
  try {
    const [src, rel] = await Promise.all([
      getRuleSource(row.id).catch(() => []),
      getRuleLayerRelation(row.id).catch(() => null)
    ])
    if (active.value?.id !== row.id) return
    sources.value = src || []
    layerRelation.value = rel
  } catch {
    // 老规则可能还没有 rule_source，详情页仍展示规则本身
  }
}
function openSet() {
  if (!setForm.value.categoryId && tree.value[0]) setForm.value.categoryId = tree.value[0].id
  setDlg.value = true
}
async function toggle(row) {
  try {
    await toggleRule(row.id)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '启停失败')
  }
}
async function withdrawDraft(row) {
  try {
    await ElMessageBox.confirm(
      `将把已发布规则「${row.code} ${row.name}」退回草稿并重新进入待审核规则，不再参与预审和巡检判定。`,
      '退回草稿',
      { type: 'warning', confirmButtonText: '退回草稿', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await ruleTransition(row.id, 'draft')
    ElMessage.success('已退回草稿，请在待审核规则中重新审核')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '退回失败')
  }
}
async function transit(row, action) {
  if (action !== 'publish') {
    try {
      await ElMessageBox.confirm(`驳回「${row.name}」后，它不会参与判定。`, '驳回规则')
    } catch { return }
  }
  try {
    await ruleTransition(row.id, action)
    ElMessage.success(action === 'publish' ? '已发布' : '已驳回')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '操作失败')
  }
}
function ruleSetName(id) {
  for (const c of tree.value) {
    const set = (c.sets || []).find(s => s.id === id)
    if (set) return set.name
  }
  return '-'
}
async function addCategory() {
  if (!catName.value.trim()) return
  await createRuleCategory(catName.value.trim())
  catName.value = ''
  catDlg.value = false
  await load()
}
function openRename(category) {
  renameId.value = category.id
  renameName.value = category.name
  renameDlg.value = true
}
async function saveRename() {
  if (!renameName.value.trim()) {
    ElMessage.warning('填写分类名称')
    return
  }
  try {
    await renameRuleCategory(renameId.value, renameName.value.trim())
    renameDlg.value = false
    ElMessage.success('已修改分类名称')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '修改失败')
  }
}
async function removeCategory(category) {
  const sets = category.sets || []
  const ruleCount = sets.reduce((n, set) => n + (set.ruleCount || 0), 0)
  const detail = sets.length
    ? `分类「${category.name}」下的 ${sets.length} 个规则集会一起删除。${ruleCount ? `其中 ${ruleCount} 条规则改放到「未归集」。` : ''}`
    : `删除分类「${category.name}」。`
  try {
    await ElMessageBox.confirm(detail, '删除分类', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch { return }
  try {
    await deleteRuleCategory(category.id)
    ElMessage.success('已删除分类')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '删除失败')
  }
}
async function addSet() {
  if (!setForm.value.name.trim() || !setForm.value.categoryId) {
    ElMessage.warning('选择分类并填写规则集名称')
    return
  }
  if (setForm.value.groupCode === 'LEASE' && !setForm.value.leaseSegment) {
    ElMessage.warning('租赁规则集必须选择租赁条线')
    return
  }
  const created = await createRuleSet({
    ...setForm.value,
    name: setForm.value.name.trim(),
    leaseSegment: setForm.value.groupCode === 'LEASE' ? setForm.value.leaseSegment : undefined
  })
  setDlg.value = false
  setForm.value = { ...setForm.value, name: '', description: '', leaseSegment: '' }
  await load()
  const category = tree.value.find(c => c.id === created.categoryId)
  const set = category?.sets.find(s => s.id === created.id)
  if (category && set) pick(category, set)
}

function initMergeSelection() {
  for (const plan of mergePlans.value) {
    for (const b of plan.publicBranches || []) {
      b.selected = false
      const winnerCodes = new Set((b.winners || []).map(w => w.code))
      b.selectable = (b.rules || []).some(r => !winnerCodes.has(r.code) && r.effective !== false)
      b.expanded = b.selectable
    }
    for (const c of plan.companyBranches || []) {
      c.selected = false
      for (const r of c.rules || []) {
        r.selected = false
        r.selectable = r.rule?.effective !== false && !companyApplied(r)
      }
      syncCompany(c)
    }
  }
}
function branchMergedCount(branch) {
  return (branch.rules || []).filter(r => r.effective === false || r.mergedInto != null).length
}
function branchUnmergedLosers(branch) {
  const winnerCodes = new Set((branch.winners || []).map(w => w.code))
  return (branch.rules || []).filter(r => !winnerCodes.has(r.code) && r.effective !== false)
}
function losersFor(branch, winner) {
  return (branch.rules || []).filter(r => r.targetCode === winner.code || r.targetId === winner.id)
}
function toggleBranch(branch) {
  branch.expanded = !branch.expanded
}
function familyChildren(plan) {
  const out = [...(plan.publicBranches || [])]
  for (const c of plan.companyBranches || []) out.push(...(c.rules || []))
  return out
}
function familySelectable(plan) {
  return familyChildren(plan).some(x => x.selectable)
}
function familyChecked(plan) {
  const children = familyChildren(plan).filter(x => x.selectable)
  return children.length > 0 && children.every(x => x.selected)
}
function familyIndeterminate(plan) {
  const children = familyChildren(plan).filter(x => x.selectable)
  return children.some(x => x.selected) && !children.every(x => x.selected)
}
function toggleFamily(plan, value) {
  for (const b of plan.publicBranches || []) if (b.selectable) b.selected = value
  for (const c of plan.companyBranches || []) {
    c.selected = value
    for (const r of c.rules || []) if (r.selectable) r.selected = value
  }
}
function companySelectable(c) {
  return (c.rules || []).some(r => r.selectable)
}
function toggleCompany(c) {
  for (const r of c.rules || []) if (r.selectable) r.selected = c.selected
}
function syncCompany(c) {
  const rules = (c.rules || []).filter(r => r.selectable)
  c.selected = rules.length > 0 && rules.every(r => r.selected)
}
function syncFamily(plan) {
  for (const c of plan.companyBranches || []) syncCompany(c)
}
function clearMergeSelection() {
  for (const plan of mergePlans.value) {
    for (const b of plan.publicBranches || []) b.selected = false
    for (const c of plan.companyBranches || []) {
      c.selected = false
      for (const r of c.rules || []) r.selected = false
    }
  }
}
function buildMergeSelections() {
  const out = []
  for (const plan of mergePlans.value) {
    for (const b of plan.publicBranches || []) {
      if (b.selected && b.selectable) {
        out.push({ type: 'PUBLIC_BRANCH', mergeKey: plan.mergeKey, branchKey: b.branchKey || b.dimension })
      }
    }
    for (const c of plan.companyBranches || []) {
      for (const r of c.rules || []) {
        if (r.selected && r.selectable) {
          out.push({ type: 'COMPANY_RULE', mergeKey: plan.mergeKey, ruleId: r.rule.id })
        }
      }
    }
  }
  return out
}
const selectedBranchCount = computed(() =>
  mergePlans.value.reduce((n, plan) => n + (plan.publicBranches || []).filter(b => b.selected).length, 0))
const selectedCompanyRuleCount = computed(() =>
  mergePlans.value.reduce((n, plan) => n + (plan.companyBranches || [])
    .reduce((m, c) => m + (c.rules || []).filter(r => r.selected).length, 0), 0))
const selectedCount = computed(() => selectedBranchCount.value + selectedCompanyRuleCount.value)

async function refreshMerge(target) {
  mergePlans.value = await getMergePreview(target)
  initMergeSelection()
  mergeDlg.value = true
}
async function openMerge() {
  const target = selectedSet.value?.scenario || 'lease'
  try {
    mergeOnlyActionable.value = false
    await refreshMerge(target)
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '合并预览失败')
  }
}
function quickMergeBranch(plan, branch) {
  clearMergeSelection()
  branch.selected = true
  syncFamily(plan)
  doMerge()
}
function quickMergeCompany(plan, company) {
  clearMergeSelection()
  company.selected = true
  toggleCompany(company)
  syncFamily(plan)
  doMerge()
}
function quickMergeCompanyRule(plan, company, ruleRow) {
  clearMergeSelection()
  ruleRow.selected = true
  syncCompany(company)
  syncFamily(plan)
  doMerge()
}
function quickMergeFamily(plan) {
  clearMergeSelection()
  toggleFamily(plan, true)
  doMerge()
}
async function doMerge() {
  const target = selectedSet.value?.scenario || 'lease'
  const selections = buildMergeSelections()
  if (!selections.length) {
    ElMessage.warning('请先勾选要合并的分支或公司规则')
    return
  }
  const branchCount = selections.filter(s => s.type === 'PUBLIC_BRANCH').length
  const companyCount = selections.filter(s => s.type === 'COMPANY_RULE').length
  try {
    await ElMessageBox.confirm(
      `将合并 ${branchCount} 个公共分支、${companyCount} 条公司规则。确认执行？`,
      '应用合并',
      { type: 'warning', confirmButtonText: '执行合并', cancelButtonText: '取消' }
    )
  } catch { return }
  merging.value = true
  try {
    const result = await applyRuleMerge({ scenario: target, dryRun: false, selections })
    ElMessage.success({ message: mergeSuccessMessage(result), duration: 5000 })
    // 留在合并主界面，刷新预览让“已纳入/已并入”状态立即可见。
    await refreshMerge(target)
    await load()
  } catch (e) {
    if (e.response?.status === 409) {
      ElMessage.warning(e.response?.data?.message || '合并预览已变化，请刷新后重试')
      await openMerge()
    } else {
      ElMessage.error(e.response?.data?.message || '合并失败')
    }
  } finally {
    merging.value = false
  }
}

onMounted(() => {
  load()
})
</script>

<style scoped>
.rule-tabs { margin-bottom: 14px; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 6px 10px; }
.rule-tabs :deep(.el-tabs__header) { margin: 0; }
.rule-tabs :deep(.el-tabs__nav-wrap::after) { display: none; }
.rule-tabs :deep(.el-tabs__active-bar) { display: none; }
.rule-tabs :deep(.el-tabs__nav) { gap: 4px; }
.rule-tabs :deep(.el-tabs__item) { height: 34px; line-height: 34px; padding: 0 16px; border-radius: 8px; font-size: 14px; color: #64748b; transition: all .2s; }
.rule-tabs :deep(.el-tabs__item:hover) { color: #1e4e8c; background: #f4f8fd; }
.rule-tabs :deep(.el-tabs__item.is-active) { color: #1e4e8c; font-weight: 600; background: #eaf2fc; }
.wrap { display: flex; gap: 14px; align-items: flex-start; }
.libs { width: 220px; flex: none; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 12px; }
.lib-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.cat { margin-bottom: 12px; }
.cat-name { display: flex; align-items: center; justify-content: space-between; gap: 4px; font-size: 12px; color: #8b99ad; margin-bottom: 6px; }
.grp-name { padding: 8px 10px; border-radius: 6px; font-size: 13px; }
.cat-name > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cat-ops { display: flex; flex: none; }
.cat-ops .el-button { margin-left: 0; padding: 0 2px; height: auto; }
.lib { display: flex; justify-content: space-between; padding: 8px 10px; border-radius: 6px; cursor: pointer; font-size: 13px; }
.lib.child { position: relative; padding-left: 26px; color: #5a6b82; }
.lib.child::before { content: ''; position: absolute; left: 14px; top: 6px; bottom: 6px; border-left: 1px solid #d5deea; }
.lib:hover { background: #f2f6fb; }
.lib.on { background: #eaf2fc; color: #1e4e8c; font-weight: 700; }
.lib em { font-style: normal; color: #8b99ad; }
.review-board { margin: 14px 0; }
.review-empty { padding: 30px 0; text-align: center; color: #8b99ad; font-size: 13px; }
.review-card { border-top: 1px solid #eef1f6; padding: 12px 0; }
.review-top { display: flex; justify-content: space-between; gap: 12px; margin-bottom: 4px; }
.review-text { color: #3d4d63; line-height: 1.6; margin: 6px 0; }
.review-label { display: inline-block; font-size: 12px; color: #7b8aa0; border: 1px solid #e1e9f5; border-radius: 4px; padding: 0 6px; margin-right: 8px; background: #f8fbff; }
.review-rule { border: 1px solid #e6edf7; border-radius: 8px; background: #f8fbff; padding: 10px 12px; margin: 8px 0; }
.review-rule-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 4px; }
.review-cols { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin: 8px 0; }
.ops { display: flex; gap: 8px; }
.kpi .k { color: #7b8aa0; font-size: 12px; }
.kpi .v { font-size: 22px; font-weight: 700; margin-top: 4px; }
.bar { display: flex; align-items: center; gap: 12px; }
.bar :deep(.el-radio-button.merge-pending-hot:not(.is-active) .el-radio-button__inner) {
  color: #b06a00;
  background: #fff7e6;
}
.filters { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-top: 10px; }
.col-head { display: flex; align-items: center; gap: 6px; }
.col-head > span { flex: none; }
.col-filter { flex: 1; min-width: 0; width: auto; }
.meta { color: #7b8aa0; font-size: 13px; margin-bottom: 10px; }
.merge-hint { color: #a0aec0; font-size: 12px; line-height: 1.4; margin-top: 2px; }
.basis-cell { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.basis-hover { cursor: help; }
.basis-hover:hover { color: #1e4e8c; text-decoration: underline; }
.row-main { font-weight: 600; color: #1f2d3d; }
.merge-weak { color: #a0aec0; font-size: 12px; line-height: 1.5; margin-top: 2px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.weak-rel { color: #b6c0cd; }
.basis-weak { color: #a0aec0; font-size: 12px; margin-top: 2px; }
.merge-verdict { border: 1px solid #dce9d8; background: #f6fbf4; border-radius: 8px; padding: 10px 12px; margin-bottom: 12px; }
.merge-verdict-head { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.merge-verdict-head b { font-size: 14px; }
.merge-reasons { margin: 0; padding: 0; list-style: none; }
.merge-reasons li { font-size: 13px; color: #3d4d63; line-height: 1.7; padding-left: 18px; position: relative; }
.merge-reasons li::before { content: '✓'; position: absolute; left: 0; color: #6aa84f; }
.reason-label { display: inline-block; min-width: 64px; color: #7b8aa0; margin-right: 8px; }
.merge-compare { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; align-items: start; }
.merge-side { border: 1px solid #e6edf7; border-radius: 8px; padding: 10px 12px; background: #fff; }
.merge-side-keeper { border-color: #b9d7a8; background: #fbfef9; }
.merge-side-column { display: flex; flex-direction: column; gap: 10px; }
.merge-side-head { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-bottom: 6px; }
.side-badge { font-size: 11px; padding: 1px 6px; border-radius: 4px; }
.side-badge.keep { background: #e8f5e1; color: #3f7a2d; }
.side-badge.merge { background: #eef2f7; color: #6b7a8d; }
.rule-dsl { font-size: 13px; color: #3d4d63; line-height: 1.6; }
.cond { display: flex; gap: 8px; padding: 8px 0; border-bottom: 1px solid #f0f3f8; font-size: 13px; }
.cond span { color: #7b8aa0; }
.rule-source { border: 1px solid #e6edf7; background: #f8fbff; border-radius: 8px; padding: 10px 12px; margin-bottom: 12px; }
.source-title { font-weight: 700; margin-bottom: 6px; }
.source-row { padding: 6px 0; border-top: 1px dashed #e1e9f5; font-size: 13px; }
.source-row:first-of-type { border-top: none; }
.source-row blockquote { margin: 6px 0 0; padding: 6px 10px; background: #fff; border-left: 3px solid #a9c3e8; color: #46566d; white-space: pre-wrap; }
.evidence-quote { border-left-color: #e6a23c !important; background: #fffaf2 !important; }
.evidence-head { font-size: 12px; color: #8a6d3b; margin-bottom: 4px; display: flex; align-items: center; gap: 8px; }
.src-label { display: block; font-size: 12px; color: #8a94a6; margin-bottom: 2px; }
.merge-intro { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.merge-intro b { font-size: 14px; }
.merge-scroll { max-height: 62vh; overflow-y: auto; padding-right: 4px; }
.merge-family { border: 1px solid #e6edf7; border-radius: 10px; margin-bottom: 12px; background: #fff; }
.merge-family-head { display: flex; align-items: center; gap: 10px; padding: 10px 12px; background: #f8fbff; border-bottom: 1px solid #eef1f6; }
.merge-family-title { flex: 1; display: flex; flex-direction: column; gap: 2px; }
.merge-family-title b { font-size: 14px; }
.merge-family-body { padding: 8px 12px 10px; }
.merge-group + .merge-group { border-top: 1px dashed #eef1f6; margin-top: 8px; padding-top: 8px; }
.merge-group-title { font-size: 12px; font-weight: 700; color: #5d6f88; margin: 4px 0; }
.merge-tech { font-size: 11px; color: #b0b8c4; cursor: help; }
.merge-empty { padding: 24px; text-align: center; color: #8b99ad; }
.merge-branch { padding: 6px 0; border-top: 1px dashed #eef1f6; }
.merge-branch:first-child { border-top: none; }
.merge-line { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.merge-line .el-checkbox { margin-right: 0; }
.merge-footer { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.merge-footer .ops { display: flex; gap: 8px; }
.merge-group-list { display: block; width: 100%; }
.merge-group-row { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 4px 12px; padding: 10px 12px; border: 1px solid #e6edf7; border-radius: 8px; margin-bottom: 8px; }
.merge-group-row .el-radio { height: auto; flex: 1 1 auto; min-width: 0; white-space: normal; align-items: flex-start; }
.merge-group-row :deep(.el-radio__label) { white-space: normal; line-height: 1.55; word-break: break-word; }
.merge-group-row :deep(.el-radio__input) { margin-top: 3px; }
.merge-group-row > .hint { min-width: 0; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12px; }
</style>

<style>
.clause-source-popper { max-width: calc(100vw - 16px); }
.clause-source-body { max-height: var(--clause-pop-max-h, min(36vh, 420px)); overflow-y: auto; }
</style>
