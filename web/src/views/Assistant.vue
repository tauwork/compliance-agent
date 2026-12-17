<template>
  <div class="assist">
    <div class="ai-head">
      <div>
        <h2 class="pt">AI工作台</h2>
        <p class="pdesc">政策问答和三资预审都在这个对话里完成。预审覆盖资产处置、对外担保、资产租赁，意见单随申报留痕，不替代人工决策。</p>
      </div>
      <el-button @click="router.push('/eval')">评测工作台</el-button>
    </div>

    <el-card shadow="never" :body-style="{ padding: '0' }" class="panel">
      <div class="layout">
        <!-- 左栏：历史会话 -->
        <aside class="side">
          <div class="side-top">
            <el-button type="primary" size="small" class="newbtn" @click="newChat">+ 新建对话</el-button>
          </div>
          <div class="convlist" :class="{ 'is-empty': !conversations.length }">
            <div v-for="c in conversations" :key="c.id" class="conv" :class="{ active: c.id === activeId }"
                 @click="openConv(c.id)">
              <div class="conv-row">
                <span class="conv-title">{{ c.title }}</span>
                <svg class="del" viewBox="0 0 24 24" aria-label="删除会话" @click.stop="removeConv(c)">
                  <path d="M6 7h12M10 7V5h4v2M8 7l1 13h6l1-13M11 11v6M13 11v6" />
                </svg>
              </div>
              <div class="conv-meta">
                <span>{{ relTime(c.updatedAt) }}</span>
                <span>{{ c.messageCount || 0 }} 条</span>
              </div>
            </div>
            <div v-if="!conversations.length" class="empty">暂无历史对话</div>
          </div>
        </aside>

        <!-- 右栏：当前会话 -->
        <section class="main">
          <header class="head">
            <span class="ctitle">{{ currentTitle }}</span>
            <span class="user">当前用户：{{ session.user?.displayName || '-' }}</span>
          </header>

          <div ref="chatBox" class="chat">
            <div v-if="!messages.length" class="welcome">
              <div class="welcome-inner">
                <div class="welcome-mark">合</div>
                <div class="welcome-t">您好，我是政策合规助手</div>
                <div class="welcome-d">可就三资政策提问，回答附依据原文；也可以在下方发起资产处置、对外担保或资产租赁预审</div>
                <div class="quicks">
                  <button v-for="q in quicks" :key="q" class="quick" @click="ask(q)">{{ q }}</button>
                </div>
              </div>
            </div>

            <div v-for="(m, i) in messages" :key="i" class="msg" :class="m.role">
              <div class="av">{{ m.role === 'user' ? '问' : '答' }}</div>
              <div class="bb" :class="{ wide: m.kind === 'precheck' || m.kind === 'precheck-user', 'precheck-user-bb': m.kind === 'precheck-user' }">
                <div v-if="m.kind === 'precheck'" class="pcard" :class="'is-' + (m.result || 'pass').toLowerCase()">
                  <div class="pcard-h">
                    <b>预审意见 · {{ m.declNo }}</b>
                    <el-tag v-if="m.leaseSegment" type="info" size="small">{{ segmentLabel(m.leaseSegment) }}</el-tag>
                    <el-tag :type="resultTag(m.result)" size="small">{{ resultText(m.result) }}</el-tag>
                  </div>
                  <div v-if="m.result === 'PASS'" class="pcard-pass">结论为绿。范围内规则都已评完，没有命中。意见单已随申报留痕。</div>
                  <div v-else-if="m.result === 'YELLOW' || m.result === 'UNDETERMINED'" class="plaw">存在黄灯命中或需人工核查事项，请结合下方判定视图逐条确认。</div>
                  <div v-else-if="m.result === 'UNCONFIGURED'" class="plaw">这个场景没有可执行的已发布规则，不能记绿。</div>
                  <template v-if="m.decisionView">
                    <DecisionView :view="m.decisionView" />
                    <button type="button" class="dv-raw-head" @click="m.rawOpen = !m.rawOpen">
                      原始结果（hits / 意见单明细）<span class="src-hint">{{ m.rawOpen ? '收起' : '展开' }}</span>
                    </button>
                  </template>
                  <div v-show="!m.decisionView || m.rawOpen">
                  <div v-for="(h, hi) in m.hits" :key="hi" class="phit">
                    <div v-if="h.status === 'hit'">
                      <el-tag :type="h.severity === '红' ? 'danger' : 'warning'" size="small">{{ h.severity }}</el-tag>
                      <b>{{ h.code }} {{ h.name }}</b>
                    </div>
                    <div v-else class="plaw">{{ h.name }}</div>
                    <div>{{ h.advice }}</div>
                    <div v-if="h.clauseRef" class="plaw">依据：{{ h.clauseRef }}</div>
                    <div v-if="h.sources && h.sources.length > 1" class="plaw">
                      同时依据：{{ h.sources.filter(s => s.code !== h.code).map(s => s.clauseRef || s.code).join('；') }}
                    </div>
                    <div v-if="h.quote" class="plaw">{{ h.quote }}</div>
                    <div v-if="h.severity !== '红' && h.checkHint" class="plaw">核查内容：{{ h.checkHint }}</div>
                  </div>
                  <div v-if="m.changed" class="prevs">
                    <div class="prevs-h">建议修正</div>
                    <div v-for="row in m.rows.filter(r => r.changed)" :key="row.key" class="prev">
                      <span class="pk">{{ row.label }}</span>
                      <span class="pv"><s>{{ row.before }}</s> {{ row.after }}</span>
                    </div>
                    <el-button size="small" type="primary" plain @click="applyRevision(m)">按建议再预审</el-button>
                  </div>
                  </div>
                </div>
                <div v-else-if="m.kind === 'precheck-user'" class="precheck-user-wrap">
                  <div class="txt">{{ m.text }}</div>
                  <PrecheckFormSnapshot :scenario="m.scenario" :form="m.form" />
                </div>
                <div v-else-if="m.mode === 'no-hit'" class="nohit">{{ m.text }}</div>
                <div v-else-if="m.role === 'assistant'" class="txt">
                  <template v-for="(seg, si) in splitRefs(m.text)" :key="si">
                    <span v-if="seg.type === 'text'">{{ seg.text }}</span>
                    <button v-else type="button" class="cite" :class="{ active: m.flash === seg.n }"
                            @click="jumpToSource(m, seg.n, $event)">[{{ seg.n }}]</button>
                  </template>
                </div>
                <div v-else class="txt">{{ m.text }}</div>

                <div v-if="m.mode !== 'no-hit' && m.sources?.length" class="src">
                  <button class="src-head" @click="m.open = !m.open">
                    <span class="src-k">依据条款</span>
                    <span class="src-n">{{ m.sources.length }}</span>
                    <span class="src-hint">{{ m.open ? '收起' : '展开' }}</span>
                    <svg class="src-arrow" :class="{ open: m.open }" viewBox="0 0 24 24" aria-hidden="true">
                      <path d="M9 6l6 6-6 6" />
                    </svg>
                  </button>
                  <div v-show="m.open" class="src-list">
                    <div v-for="(s, j) in m.sources" :key="j" class="src-item"
                         :class="{ flash: m.flash === srcIndex(s, j) }" :data-idx="srcIndex(s, j)">
                      <span class="src-idx">{{ srcIndex(s, j) }}</span>
                      <div class="src-body">
                        <div class="src-t">《{{ s.policy }}》{{ sourceLabel(s) }}<span v-if="s.page" class="src-p"> · P{{ s.page }}</span></div>
                        <div class="src-c">{{ brief(s.content) }}</div>
                      </div>
                    </div>
                  </div>
                </div>

                <div v-if="m.mode" class="mode">{{ modeLabel(m.mode) }}</div>
              </div>
            </div>
          </div>

          <div class="inputbar">
            <div class="scenes">
              <button v-for="s in scenes" :key="s.id" type="button" class="scene"
                      :class="{ on: scene === s.id }" @click="toggleScene(s.id)">{{ s.name }}预审</button>
            </div>
            <div v-if="scene" class="draft">
              <div class="draft-h">
                <b>{{ sceneLabel }}</b>
                <button type="button" class="draft-x" @click="scene = ''">收起</button>
              </div>
              <el-form v-if="scene === 'asset'" :model="assetForm" label-width="132px" size="small">
                <el-row :gutter="12">
                  <el-col :span="12"><el-form-item label="资产名称"><el-input v-model="assetForm.assetName" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="资产类别">
                      <el-select v-model="assetForm.assetCategory"><el-option label="房产" value="房产"/><el-option label="土地" value="土地"/><el-option label="股权" value="股权"/><el-option label="设备" value="设备"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="账面价值（万元）"><el-input-number v-model="assetForm.bookValue" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="评估值（万元）"><el-input-number v-model="assetForm.appraisedValue" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="评估基准日"><el-date-picker v-model="assetForm.assessmentDate" type="date" value-format="YYYY-MM-DD" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="处置方式">
                      <el-select v-model="assetForm.disposalMode"><el-option label="进场挂牌转让" value="进场挂牌转让"/><el-option label="非公开协议转让" value="非公开协议转让"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="豁免情形">
                      <el-select v-model="assetForm.exemption"><el-option :value="false" label="无"/><el-option :value="true" label="符合国家规定非公开协议情形"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="决策决议编号"><el-input v-model="assetForm.resolutionNo" placeholder="党委会/董事会决议编号" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="拟挂牌价（万元）"><el-input-number v-model="assetForm.listingPrice" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="成交价（万元）"><el-input-number v-model="assetForm.dealPrice" :min="0" /></el-form-item></el-col>
                </el-row>
                <MaterialChecklist v-model="assetForm.materialRows" scenario="asset" />
              </el-form>
              <el-form v-else-if="scene === 'guarantee'" :model="guaForm" label-width="156px" size="small">
                <el-row :gutter="12">
                  <el-col :span="12"><el-form-item label="被担保方"><el-input v-model="guaForm.guaranteeee" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="担保类型">
                      <el-select v-model="guaForm.guaranteeType"><el-option label="融资担保" value="融资担保"/><el-option label="履约担保" value="履约担保"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="本次担保金额（万元）"><el-input-number v-model="guaForm.guaranteeAmount" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="余额占净资产比例"><el-input-number v-model="guaForm.balanceRatio" :min="0" :max="5" :step="0.05" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="被担保方评级">
                      <el-select v-model="guaForm.guaranteeeeRating">
                        <el-option label="AAA" value="AAA"/><el-option label="AA" value="AA"/><el-option label="BBB" value="BBB"/><el-option label="BB以下" value="BB以下"/><el-option label="未评级" value="未评级"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="本集团控股子企业">
                      <el-select v-model="guaForm.isHoldingSub"><el-option :value="true" label="是"/><el-option :value="false" label="否"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="是否落实反担保">
                      <el-select v-model="guaForm.counterGuarantee"><el-option :value="true" label="已落实"/><el-option :value="false" label="未落实"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="决策决议编号"><el-input v-model="guaForm.resolutionNo" placeholder="党委会/董事会决议编号" /></el-form-item></el-col>
                </el-row>
                <MaterialChecklist v-model="guaForm.materialRows" scenario="guarantee" />
              </el-form>
              <el-form v-else :model="leaseForm" label-width="168px" size="small">
                <el-row :gutter="12">
                  <el-col :span="24">
                    <el-form-item label="业务条线" required>
                      <el-radio-group v-model="leaseForm.leaseSegment">
                        <el-radio-button value="COLLECTIVE">集体物业租赁</el-radio-button>
                        <el-radio-button value="GOVERNMENT" disabled>政府物业租赁</el-radio-button>
                      </el-radio-group>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="租赁资产名称"><el-input v-model="leaseForm.assetName" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="资产类型">
                      <el-select v-model="leaseForm.assetType"><el-option label="商铺" value="商铺"/><el-option label="仓库" value="仓库"/><el-option label="土地" value="土地"/><el-option label="广告位" value="广告位"/><el-option label="车位" value="车位"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="租期（月）"><el-input-number v-model="leaseForm.leaseTermMonths" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="租金（万元/月）"><el-input-number v-model="leaseForm.monthlyRent" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="是否续租" required>
                      <el-radio-group v-model="leaseForm.isRenewal">
                        <el-radio :value="true">是</el-radio>
                        <el-radio :value="false">否</el-radio>
                      </el-radio-group>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="本次合同是否约定免租期">
                      <el-select v-model="leaseForm.hasRentFreeClause" clearable placeholder="未填">
                        <el-option :value="true" label="是" />
                        <el-option :value="false" label="否" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="原租赁合同出租面积（㎡）"><el-input-number v-model="leaseForm.originalLeaseAreaSqm" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="原租赁合同出租期限（月）"><el-input-number v-model="leaseForm.originalLeaseTermMonths" :min="0" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="第三方评估报告状态">
                      <el-select v-model="leaseForm.thirdPartyAssessmentStatus" clearable placeholder="未填">
                        <el-option label="合格" value="QUALIFIED" />
                        <el-option label="未提供" value="NOT_PROVIDED" />
                        <el-option label="不合格" value="UNQUALIFIED" />
                        <el-option label="无法判断" value="UNVERIFIABLE" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>

                <el-divider content-position="left">合规要件（非公开 / 审批 / 价格）</el-divider>
                <el-row :gutter="12">
                  <el-col :span="12">
                    <el-form-item label="是否公开招租">
                      <el-select v-model="leaseForm.leaseMethod"><el-option label="公开招租" value="PUBLIC"/><el-option label="非公开招租" value="NON_PUBLIC"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="交易方式">
                      <el-select v-model="leaseForm.leaseTradeMethod" clearable>
                        <el-option label="公开招标" value="OPEN_BIDDING" />
                        <el-option label="竞价" value="AUCTION" />
                        <el-option label="竞争性谈判" value="COMPETITIVE_NEGOTIATION" />
                        <el-option label="单一来源谈判" value="SINGLE_SOURCE_NEGOTIATION" />
                        <el-option label="直接协议" value="DIRECT_AGREEMENT" />
                        <el-option label="其他法定方式" value="OTHER" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="单一来源例外证明">
                      <el-select v-model="leaseForm.singleSourceSupport" clearable>
                        <el-option label="已提供" value="COMPLETE" />
                        <el-option label="未提供" value="MISSING" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="直接协议例外证明">
                      <el-select v-model="leaseForm.directAgreementSupport" clearable>
                        <el-option label="已提供" value="COMPLETE" />
                        <el-option label="未提供" value="MISSING" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="非公开理由">
                      <el-select v-model="leaseForm.nonpublicReason" clearable>
                        <el-option label="R1 公益/国计民生" value="R1"/><el-option label="R2 同层级单位" value="R2"/>
                        <el-option label="R3 下属单位" value="R3"/><el-option label="R4 六个月以内" value="R4"/>
                        <el-option label="R5 涉密/侦查" value="R5"/><el-option label="R6 政府同意" value="R6"/>
                        <el-option label="未说明" value="UNSPECIFIED"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="非公开材料">
                      <el-select v-model="leaseForm.nonpublicSupport" clearable><el-option label="齐全" value="COMPLETE"/><el-option label="缺失" value="MISSING"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="单位类型">
                      <el-select v-model="leaseForm.entityType" clearable>
                        <el-option label="普通行政事业单位" value="GENERAL"/><el-option label="未脱钩经营实体" value="UNHOOKED"/><el-option label="事业单位出资企业" value="INST_ENTERPRISE"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="评估租金（万元/月）"><el-input-number v-model="leaseForm.appraisedRent" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="押金（万元）"><el-input-number v-model="leaseForm.depositAmount" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="欠租（万元）"><el-input-number v-model="leaseForm.rentArrears" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="延续执行（月）"><el-input-number v-model="leaseForm.extensionMonths" :min="0" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="约定年度调租">
                      <el-select v-model="leaseForm.rentAdjustClause"><el-option :value="true" label="是"/><el-option :value="false" label="否"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="约定不得转租">
                      <el-select v-model="leaseForm.subleaseClause"><el-option :value="true" label="是"/><el-option :value="false" label="否"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="转租分租例外证明">
                      <el-select v-model="leaseForm.subleaseSupport" clearable>
                        <el-option label="已提供" value="COMPLETE" />
                        <el-option label="未提供" value="MISSING" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="主管部门批复"><el-input v-model="leaseForm.supervisorApprovalNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="财政备案号"><el-input v-model="leaseForm.fiscalFilingNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="出资单位审批"><el-input v-model="leaseForm.investorApprovalNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="政府同意文号"><el-input v-model="leaseForm.cityApprovalNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="面积（㎡）"><el-input-number v-model="leaseForm.leaseAreaSqm" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="年租金（万元）"><el-input-number v-model="leaseForm.annualRent" :min="0" :precision="2" /></el-form-item></el-col>
                </el-row>

                <el-divider content-position="left">申报材料与合同条款（附件读取）</el-divider>
                <el-row :gutter="12">
                  <el-col :span="24">
                    <el-form-item label="读取附件">
                      <input ref="leaseFileInput" type="file" multiple accept=".pdf,.doc,.docx,.txt,.rtf,.png,.jpg,.jpeg" style="display:none" @change="onLeaseFiles" />
                      <el-select v-model="leaseAttachmentSlot" size="small" style="width: 210px; margin-right: 8px">
                        <el-option v-for="s in leaseSlots" :key="s.key" :label="s.label" :value="s.key" />
                      </el-select>
                      <el-button size="small" :loading="extractBusy" :disabled="!leaseForm.leaseSegment" @click="pickLeaseFiles">选择附件并读取</el-button>
                      <span class="extract-hint">先选业务条线再读取：只核对本条线的材料与应写明内容；读取结果只作预填，请逐项核对。</span>
                      <span v-if="leaseForm.attachmentSlots && leaseForm.attachmentSlots.length" class="extract-hint">
                        已上传槽位：{{ leaseForm.attachmentSlots.map(s => slotLabel(s)).join('、') }}
                      </span>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="内部决策履行">
                      <el-select v-model="leaseForm.internalDecisionDone" clearable>
                        <el-option label="已履行" value="DONE"/><el-option label="未履行" value="NOT_DONE"/><el-option label="未说明" value="UNKNOWN"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="权属证明材料">
                      <el-select v-model="leaseForm.ownershipProofType" clearable>
                        <el-option label="权属证书" value="CERT"/><el-option label="权属承诺函" value="COMMITMENT"/><el-option label="无" value="NONE"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="机关事务部门意见"><el-input v-model="leaseForm.officeAffairsOpinionNo" placeholder="意见文号" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="设置承租资格条件">
                      <el-select v-model="leaseForm.qualificationConditions" clearable><el-option :value="true" label="是"/><el-option :value="false" label="否"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="法制机构意见"><el-input v-model="leaseForm.legalReviewNo" placeholder="意见文号" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="物业是否共有产权">
                      <el-select v-model="leaseForm.propertyCoowned" clearable>
                        <el-option :value="true" label="是"/><el-option :value="false" label="否"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="非公开承租方主体证明">
                      <el-select v-model="leaseForm.nonpublicTenantProof" clearable>
                        <el-option :value="true" label="已提供"/><el-option :value="false" label="未提供"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="非公开意向协议">
                      <el-select v-model="leaseForm.nonpublicIntentAgreement" clearable>
                        <el-option :value="true" label="已提供"/><el-option :value="false" label="未提供"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>

                <MaterialChecklist v-model="leaseForm.materialRows" scenario="lease" :lease-segment="leaseForm.leaseSegment" />

                <div v-if="extractResult" class="extract-panel">
                  <div class="extract-head">
                    <b>附件读取结果</b>
                    <el-tag size="small" :type="extractResult.source === 'LLM' ? 'success' : 'info'">
                      {{ extractSourceText }}
                    </el-tag>
                    <span v-if="extractNote" class="extract-note">{{ extractNote }}</span>
                    <el-button link type="primary" size="small" @click="extractResult = null">收起</el-button>
                  </div>
                  <div class="extract-grid">
                    <div v-if="extractMaterialRows.length">
                      <div class="extract-sub">本条线应提交材料</div>
                      <div v-for="row in extractMaterialRows" :key="row.name" class="extract-line">
                        <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
                        <span>{{ row.name }}</span>
                      </div>
                    </div>
                    <div v-if="extractContentRows.length">
                      <div class="extract-sub">材料应写明内容</div>
                      <div v-for="row in extractContentRows" :key="row.key" class="extract-line">
                        <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
                        <span>{{ row.key }}</span>
                      </div>
                    </div>
                  </div>
                </div>

                <el-divider content-position="left">高级要件（按法条）</el-divider>
                <el-row :gutter="12">
                  <el-col :span="12">
                    <el-form-item label="物业状态">
                      <el-select v-model="leaseForm.propertyStatus">
                        <el-option label="正常" value="NORMAL"/><el-option label="已查封" value="SEIZED"/>
                        <el-option label="危险建筑" value="DANGEROUS"/><el-option label="权属纠纷" value="DISPUTE"/>
                        <el-option label="共有人未同意" value="COOWNER_REFUSED"/><el-option label="党政机关办公用房" value="OFFICE"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="资金来源">
                      <el-select v-model="leaseForm.fundingSource">
                        <el-option label="财政资金租入" value="FISCAL_RENTED"/><el-option label="融资租入" value="FINANCE_LEASE"/>
                        <el-option label="自有" value="OWN"/><el-option label="其他" value="OTHER"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="共有人同意">
                      <el-select v-model="leaseForm.coownerConsent"><el-option :value="true" label="是"/><el-option :value="false" label="否"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="物业用途">
                      <el-select v-model="leaseForm.propertyUse">
                        <el-option label="办公" value="OFFICE"/><el-option label="商业" value="COMMERCIAL"/>
                        <el-option label="住宅" value="RESIDENTIAL"/><el-option label="其他" value="OTHER"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="交易平台">
                      <el-select v-model="leaseForm.platformType">
                        <el-option label="深圳市公共资源交易平台" value="SZ_PUBLIC"/>
                        <el-option label="第三方平台" value="THIRD_PARTY"/><el-option label="未通过平台" value="NONE"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="底价依据">
                      <el-select v-model="leaseForm.bidBaseType">
                        <el-option label="指导价" value="GUIDE"/><el-option label="评估底价" value="APPRAISAL"/>
                        <el-option label="上一轮合同" value="LAST_CONTRACT"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="评估报告备案号"><el-input v-model="leaseForm.appraisalFilingNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="符合条件的意向承租人数量"><el-input-number v-model="leaseForm.bidderCount" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="公示天数"><el-input-number v-model="leaseForm.publicNoticeDays" :min="0" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="原招租底价（万元/月）"><el-input-number v-model="leaseForm.originalBaseRent" :min="0" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="单次降价幅度"><el-input-number v-model="leaseForm.priceCutRatio" :min="0" :max="1" :step="0.01" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="累计降价幅度"><el-input-number v-model="leaseForm.cumulativePriceCut" :min="0" :max="1" :step="0.01" :precision="2" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="低价书面说明">
                      <el-select v-model="leaseForm.priceBelowExplanation"><el-option :value="true" label="有"/><el-option :value="false" label="无"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="研究决策会议">
                      <el-select v-model="leaseForm.decisionMeeting"><el-option label="党组会" value="PARTY_GROUP"/><el-option label="办公会" value="OFFICE_MEETING"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="实际转租">
                      <el-select v-model="leaseForm.subleaseOccurred"><el-option :value="false" label="否"/><el-option :value="true" label="是"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="公益考核条款">
                      <el-select v-model="leaseForm.publicWelfareTerms"><el-option :value="true" label="有"/><el-option :value="false" label="无"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="年度备案号"><el-input v-model="leaseForm.annualFilingNo" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="合同到期日"><el-date-picker v-model="leaseForm.contractEndDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="超5年特殊情况说明">
                      <el-select v-model="leaseForm.specialCaseNote"><el-option :value="true" label="有"/><el-option :value="false" label="无"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="内部决策文号"><el-input v-model="leaseForm.internalDecisionNo" /></el-form-item></el-col>
                  <el-col :span="12">
                    <el-form-item label="合同类型">
                      <el-select v-model="leaseForm.contractType">
                        <el-option label="租赁" value="LEASE"/><el-option label="出借" value="LEND"/>
                        <el-option label="委托经营" value="ENTRUST"/><el-option label="承包经营" value="CONTRACT"/>
                        <el-option label="联营" value="JOINT"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="承担经营风险">
                      <el-select v-model="leaseForm.bearsOperatingRisk"><el-option :value="false" label="否"/><el-option :value="true" label="是"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="收益方式">
                      <el-select v-model="leaseForm.revenueMode"><el-option label="固定收益" value="FIXED"/><el-option label="分成" value="SHARE"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="物业类型">
                      <el-select v-model="leaseForm.propertyType">
                        <el-option label="商业" value="COMMERCIAL"/><el-option label="存量公有住房" value="PUBLIC_HOUSING"/>
                        <el-option label="政策性保障住房" value="AFFORDABLE"/><el-option label="人才安居" value="TALENT_HOUSING"/>
                        <el-option label="政策性创新型产业用房" value="INNOVATION_INDUSTRY"/><el-option label="普通厂房" value="FACTORY"/>
                        <el-option label="其他" value="OTHER"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="承租人类型">
                      <el-select v-model="leaseForm.tenantType">
                        <el-option label="本单位职工" value="STAFF"/><el-option label="符合条件个人" value="QUALIFIED_INDIVIDUAL"/>
                        <el-option label="符合条件企业" value="QUALIFIED_ENTERPRISE"/><el-option label="其他" value="OTHER"/>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="配建商业/配套">
                      <el-select v-model="leaseForm.isSupportingCommercial"><el-option :value="false" label="否"/><el-option :value="true" label="是"/></el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12"><el-form-item label="批复日期"><el-date-picker v-model="leaseForm.approvalDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="合同签订日期"><el-date-picker v-model="leaseForm.contractSignedDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
                  <el-col :span="12"><el-form-item label="合同上传日期"><el-date-picker v-model="leaseForm.uploadDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
                </el-row>
              </el-form>
              <div class="draft-ops">
                <el-button type="primary" size="small" :loading="precheckBusy"
                  :disabled="loading || (scene === 'lease' && !leaseForm.leaseSegment)" @click="runPrecheck">提交并预审</el-button>
              </div>
            </div>
            <div class="inputbox">
              <el-input v-model="question" placeholder="输入问题，回车发送" @keyup.enter="ask()" />
              <el-button type="primary" class="send" :loading="loading" :disabled="loading" @click="ask()">
                {{ loading ? '思考中…' : '发送' }}
              </el-button>
            </div>
          </div>
        </section>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { chat, deleteConversation, extractLeaseAttachments, getConversations, getMessages, submitGuarantee, submitLease, submitPrecheck } from '../api'
import MaterialChecklist from '../components/MaterialChecklist.vue'
import DecisionView from '../components/DecisionView.vue'
import PrecheckFormSnapshot from '../components/PrecheckFormSnapshot.vue'
import { session } from '../session'
import { reviseForm, revisionRows, scenarioName } from '../revise'

const router = useRouter()
const route = useRoute()
const conversations = ref([])
const messages = ref([])
const activeId = ref(null)
const question = ref('')
const loading = ref(false)
const precheckBusy = ref(false)
const extractBusy = ref(false)
const extractNote = ref('')
const extractResult = ref(null)
const leaseFileInput = ref(null)
const leaseAttachmentSlot = ref('contract')
const leaseSlots = [
  { key: 'contract', label: '本次续租合同/合同附件' },
  { key: 'prev_contract', label: '上一次租赁合同' },
  { key: 'appraisal', label: '评估报告/定价依据（选填）' },
  { key: 'minutes', label: '会议纪要' },
  { key: 'other', label: '其他' }
]
const chatBox = ref(null)
const scene = ref('')
const scenes = [
  { id: 'lease', name: '资产租赁' }
]
const assetForm = ref({
  assetName: '福田区某办公楼3-4层（演示）', assetCategory: '房产', bookValue: 680,
  appraisedValue: 720, assessmentDate: '2025-08-20', disposalMode: '非公开协议转让',
  exemption: false, resolutionNo: '', listingPrice: 650, dealPrice: null,
  materialRows: []
})
const guaForm = ref({
  guaranteeee: '某某科技（深圳）有限公司（演示）', guaranteeType: '融资担保', guaranteeAmount: 800,
  balanceRatio: 0.62, guaranteeeeRating: '未评级', isHoldingSub: false,
  counterGuarantee: false, resolutionNo: '',
  materialRows: []
})
const leaseForm = ref({
  leaseSegment: '',
  assetName: '南山某临街商铺（演示）', assetType: '商铺',
  leaseTermMonths: 84, monthlyRent: 2.8,
  leaseMethod: 'NON_PUBLIC', leaseTradeMethod: '', singleSourceSupport: '', directAgreementSupport: '',
  nonpublicReason: 'UNSPECIFIED', nonpublicSupport: 'MISSING',
  entityType: 'GENERAL', appraisedRent: 4.2, depositAmount: 5, rentArrears: 0,
  extensionMonths: 0, rentAdjustClause: true, subleaseClause: true, subleaseSupport: '',
  supervisorApprovalNo: 'P-2026-001', fiscalFilingNo: 'F-2026-001',
  investorApprovalNo: 'I-2026-001', cityApprovalNo: 'C-2026-001',
  leaseAreaSqm: 100, annualRent: 33.6,
  propertyStatus: 'NORMAL', fundingSource: 'OWN', coownerConsent: true, propertyUse: 'COMMERCIAL',
  platformType: 'NONE', bidBaseType: 'APPRAISAL', appraisalFilingNo: 'AP-2026-001',
  bidderCount: 2, publicNoticeDays: 3, originalBaseRent: 4.2, priceCutRatio: 0, cumulativePriceCut: 0,
  priceBelowExplanation: true, decisionMeeting: 'PARTY_GROUP', subleaseOccurred: false,
  publicWelfareTerms: true, annualFilingNo: 'W-2026-001', contractEndDate: '2027-12-31',
  specialCaseNote: true, internalDecisionNo: 'ID-2026-001',
  contractType: 'LEASE', bearsOperatingRisk: false, revenueMode: 'FIXED',
  propertyType: 'COMMERCIAL', tenantType: 'OTHER', isSupportingCommercial: false,
  approvalDate: '2026-06-01', contractSignedDate: '2026-07-01', uploadDate: '2026-07-05',
  internalDecisionDone: 'DONE', ownershipProofType: 'CERT', officeAffairsOpinionNo: '',
  qualificationConditions: false, legalReviewNo: '',
  propertyCoowned: false, nonpublicTenantProof: null, nonpublicIntentAgreement: null,
  isRenewal: false, originalLeaseAreaSqm: null, originalLeaseTermMonths: null,
  hasRentFreeClause: null, thirdPartyAssessmentStatus: null, attachmentSlots: [],
  extractionSource: '', extractionNote: '',
  materialRows: []
})
const sceneLabel = computed(() => `${scenarioName(scene.value)}预审`)
// 会话加载序号：新建对话/切换会话后，丢弃迟到的旧请求结果，避免 activeId 被写回
let convLoadSeq = 0
const quicks = ['资产转让什么情况下可以不进场交易？', '评估报告能用多久？', '挂牌价可以低于评估值吗？', '处置立项需要哪些决策要件？']

const currentTitle = computed(() => conversations.value.find(c => c.id === activeId.value)?.title || '新对话')

function brief(text) {
  const s = text || ''
  return s.length > 72 ? s.slice(0, 72) + '…' : s
}

/** 把回答切成普通文本与 [n] 引用标记，前端只认方括号数字 */
function splitRefs(text) {
  const source = text || ''
  const out = []
  const re = /\[(\d+)\]/g
  let last = 0
  let m
  while ((m = re.exec(source))) {
    if (m.index > last) out.push({ type: 'text', text: source.slice(last, m.index) })
    out.push({ type: 'ref', n: Number(m[1]) })
    last = re.lastIndex
  }
  if (last < source.length) out.push({ type: 'text', text: source.slice(last) })
  return out
}

/** 旧消息没有 index，按数组下标兜底 */
function srcIndex(s, j) {
  return s && s.index != null ? s.index : j + 1
}

/** 依据标题：第X条（第n部分/表格），无父条款时显示前言/表格/段落 */
function sourceLabel(s) {
  if (!s) return ''
  const heading = s.heading ? '：' + s.heading : ''
  if (s.unitType === 'qa') return s.clauseNo ? s.clauseNo + '（问答）' : '问答'
  if (s.clauseNo) {
    let label = s.clauseNo
    if (s.partNo > 1) label += `（第${s.partNo}部分）`
    if (s.unitType === 'table') label += '（表格）'
    return label
  }
  if (s.unitType === 'table') return '表格' + heading
  if (s.unitType === 'preamble') return '前言'
  if (s.unitType === 'paragraph') return '段落' + heading
  if (s.unitType === 'qa') return '问答'
  return ''
}

function modeLabel(mode) {
  if (mode === 'deepseek') return 'DeepSeek 生成'
  if (mode === 'no-hit') return '未检索到依据'
  return '条款原文直接作答（降级模式）'
}

/** 点击 [n]：展开依据条，滚动到对应条目并短暂高亮 */
function jumpToSource(m, n, ev) {
  if (!m.sources?.length) return
  m.open = true
  nextTick(() => {
    const root = ev?.currentTarget?.closest('.bb')
    const el = root?.querySelector('.src-item[data-idx="' + n + '"]')
    if (!el) return
    el.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    m.flash = n
    setTimeout(() => {
      if (m.flash === n) m.flash = null
    }, 1400)
  })
}

function parseSources(raw) {
  if (!raw) return []
  try {
    const arr = JSON.parse(raw)
    return Array.isArray(arr) ? arr : []
  } catch (e) {
    return []
  }
}

function pad(n) {
  return String(n).padStart(2, '0')
}

/** 今天显示 HH:mm，昨天显示“昨天”，更早显示 MM-DD */
function relTime(s) {
  if (!s) return ''
  const d = new Date(s)
  if (isNaN(d.getTime())) return ''
  const now = new Date()
  if (d.toDateString() === now.toDateString()) return pad(d.getHours()) + ':' + pad(d.getMinutes())
  const y = new Date(now)
  y.setDate(now.getDate() - 1)
  if (d.toDateString() === y.toDateString()) return '昨天'
  return pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

function parsePayload(raw) {
  if (!raw) return {}
  if (typeof raw === 'object') return raw
  try {
    const obj = JSON.parse(raw)
    return obj && typeof obj === 'object' ? obj : {}
  } catch (e) {
    return {}
  }
}

function normalizeHits(raw) {
  if (Array.isArray(raw)) return raw
  if (typeof raw === 'string') return parseHits(raw)
  return []
}

function textBubble(r) {
  const sources = parseSources(r.sources)
  // 依据条款：3 条以内直接展开，多了默认收起，避免长列表把气泡撑满
  return { role: r.role, text: r.content, sources, open: sources.length <= 3, mode: r.mode, flash: null }
}

function toBubbles(rows) {
  return rows.map(r => {
    if (r.kind === 'precheck_user') {
      const p = parsePayload(r.payload)
      if (!p.form) return textBubble(r)
      return {
        role: 'user',
        kind: 'precheck-user',
        text: r.content,
        scenario: p.scenario || '',
        form: p.form,
        sources: [],
        mode: r.mode,
        flash: null
      }
    }
    if (r.kind === 'precheck_result') {
      const p = parsePayload(r.payload)
      if (!p.form && !p.declNo) return textBubble(r)
      const scenario = p.scenario || ''
      const form = p.form || {}
      const hits = normalizeHits(p.hits)
      const revRows = scenario ? revisionRows(scenario, form, hits) : []
      const next = scenario ? reviseForm(scenario, form, hits).next : {}
      return {
        role: 'assistant',
        kind: 'precheck',
        scenario,
        form,
        declNo: p.declNo || '',
        result: p.result || 'PASS',
        hits,
        rows: revRows,
        decisionView: p.decisionView || null,
        rawOpen: false,
        changed: revRows.some(row => row.changed),
        next,
        sources: [],
        mode: r.mode,
        flash: null
      }
    }
    return textBubble(r)
  })
}

async function scrollBottom() {
  await nextTick()
  if (chatBox.value) chatBox.value.scrollTop = chatBox.value.scrollHeight
}

/** 只刷新列表，不动当前选中（发送后标题/时间会变） */
async function loadList() {
  conversations.value = await getConversations()
}

/** 首次进入 / 切换用户：只拉会话列表，默认停在「新对话」，不自动恢复最近会话 */
async function initList() {
  const seq = ++convLoadSeq
  await loadList()
  if (seq !== convLoadSeq) return
  activeId.value = null
  messages.value = []
}

async function openConv(id) {
  const seq = ++convLoadSeq
  activeId.value = id
  const rows = await getMessages(id)
  if (seq !== convLoadSeq) return
  messages.value = toBubbles(rows)
  await scrollBottom()
}

function toggleScene(id) {
  scene.value = scene.value === id ? '' : id
}

function currentForm() {
  if (scene.value === 'guarantee') return guaForm.value
  if (scene.value === 'lease') return leaseForm.value
  return assetForm.value
}

function subjectOf(id, form) {
  if (id === 'guarantee') return form.guaranteeee
  return form.assetName
}

const extractSourceText = computed(() => {
  const s = extractResult.value?.source
  if (s === 'LLM') return '模型抽取'
  if (s === 'RULE') return '关键词抽取'
  return '未抽取'
})

/** 本条线应提交材料：材料名 → 三态。 */
const extractMaterialRows = computed(() =>
  Object.entries(extractResult.value?.materials || {}).map(([name, status]) => ({ name, status })))

/** 材料应写明内容：「材料名｜内容」→ 三态。 */
const extractContentRows = computed(() =>
  Object.entries(extractResult.value?.contents || {}).map(([key, status]) => ({ key, status })))

function statusText(s) { return s === 'FOUND' ? '已找到' : s === 'MISSING' ? '缺失' : '未检出' }
function statusTag(s) { return s === 'FOUND' ? 'success' : s === 'MISSING' ? 'danger' : 'info' }

function pickLeaseFiles() {
  if (!leaseForm.value.leaseSegment) {
    ElMessage.warning('请先选择业务条线（政府物业 / 集体物业）')
    return
  }
  leaseFileInput.value?.click()
}

async function onLeaseFiles(e) {
  const files = Array.from(e.target.files || [])
  e.target.value = ''
  if (!files.length) return
  extractBusy.value = true
  extractNote.value = ''
  try {
    const slot = leaseAttachmentSlot.value
    const r = await extractLeaseAttachments(files, leaseForm.value.leaseSegment, files.map(() => slot))
    applyExtraction(r)
    ElMessage.success('附件读取完成，请核对预填结果')
  } catch (err) {
    ElMessage.error('附件读取失败：' + (err.response?.data?.message || err.message))
  } finally {
    extractBusy.value = false
  }
}

function applyExtraction(r) {
  extractResult.value = r
  extractNote.value = r.note || ''
  if (r.form) {
    for (const [k, v] of Object.entries(r.form)) {
      if (v !== null && v !== undefined && v !== '' && k in leaseForm.value) leaseForm.value[k] = v
    }
  }
  if (Array.isArray(r.slots)) {
    const merged = new Set([...(leaseForm.value.attachmentSlots || []), ...r.slots])
    leaseForm.value.attachmentSlots = Array.from(merged)
  }
  applyMaterialRows(r)
  leaseForm.value.extractionSource = r.source || ''
  leaseForm.value.extractionNote = r.note || ''
}

function slotLabel(key) {
  return (leaseSlots.find(s => s.key === key) || {}).label || key
}

// 抽取三态预填材料核对行：材料名与「材料名｜内容」exact match 模板，
// 匹配不上忽略（不预填即保持 null，提交后由 fail-closed 语义判定）。FOUND/MISSING 直接写入勾选。
function applyMaterialRows(r) {
  const byName = r.materials || {}
  const byContent = r.contents || {}
  for (const row of leaseForm.value.materialRows || []) {
    if (byName[row.materialName] === 'FOUND') row.submitted = true
    for (const c of row.contents || []) {
      const cst = byContent[row.materialName + '｜' + c.content]
      if (cst === 'FOUND') c.present = true
      else if (cst === 'MISSING') c.present = false
    }
  }
}

function resultText(result) {
  return { RED: '红', YELLOW: '黄灯 · 需人工复核', PASS: '绿', UNDETERMINED: '黄灯 · 需人工复核', UNCONFIGURED: '未配置可执行规则' }[result] || result
}

function resultTag(result) {
  if (result === 'RED') return 'danger'
  if (result === 'YELLOW' || result === 'UNDETERMINED') return 'warning'
  if (result === 'PASS') return 'success'
  return 'info'
}

function segmentLabel(segment) {
  return { GOVERNMENT: '政府物业租赁', COLLECTIVE: '集体物业租赁' }[segment] || '未选条线'
}

function applyRevision(m) {
  const target = m.scenario === 'guarantee' ? guaForm : m.scenario === 'lease' ? leaseForm : assetForm
  Object.assign(target.value, JSON.parse(JSON.stringify(m.next)))
  scene.value = m.scenario
}

async function runPrecheck() {
  const id = scene.value
  const form = currentForm()
  const name = subjectOf(id, form)
  if (!String(name || '').trim()) {
    ElMessage.warning(id === 'guarantee' ? '被担保方必填' : id === 'lease' ? '租赁资产名称必填' : '资产名称必填')
    return
  }
  if (id === 'lease' && !form.leaseSegment) {
    ElMessage.warning('请先选择业务条线（政府物业 / 集体物业）')
    return
  }
  if (precheckBusy.value || loading.value) return
  const snapshot = JSON.parse(JSON.stringify(form))
  precheckBusy.value = true
  messages.value.push({
    role: 'user',
    kind: 'precheck-user',
    scenario: id,
    form: snapshot,
    text: `发起${scenarioName(id)}预审：${name}` + (id === 'lease' ? `（${segmentLabel(form.leaseSegment)}）` : '')
  })
  await scrollBottom()
  try {
    const call = id === 'guarantee' ? submitGuarantee : id === 'lease' ? submitLease : submitPrecheck
    const r = await call(snapshot, activeId.value || undefined)
    if (r.conversationId) activeId.value = r.conversationId
    const hits = parseHits(r.opinion?.hits)
    const rows = revisionRows(id, snapshot, hits)
    messages.value.push({
      role: 'assistant',
      kind: 'precheck',
      scenario: id,
      form: snapshot,
      declNo: r.declaration?.declNo || '',
      leaseSegment: id === 'lease' ? form.leaseSegment : '',
      result: r.opinion?.result || 'PASS',
      hits,
      rows,
      decisionView: id === 'lease' ? r.decisionView : null,
      rawOpen: false,
      changed: rows.some(row => row.changed),
      next: reviseForm(id, snapshot, hits).next
    })
    scene.value = ''
    try { await loadList() } catch (e) { /* 列表刷新失败不影响本次预审结果展示 */ }
  } catch (e) {
    messages.value.push({ role: 'assistant', text: '预审失败：' + (e.response?.data?.message || e.message) })
  } finally {
    precheckBusy.value = false
    await scrollBottom()
  }
}

function parseHits(raw) {
  try {
    const arr = JSON.parse(raw || '[]')
    return Array.isArray(arr) ? arr : []
  } catch {
    return []
  }
}

// ===== decisionView 判定视图：渲染交给共享组件 DecisionView.vue =====

function newChat() {
  convLoadSeq++
  activeId.value = null
  messages.value = []
  question.value = ''
}

async function removeConv(c) {
  try {
    await ElMessageBox.confirm('删除后该会话不再出现在历史列表中，确定删除？', '删除会话', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning'
    })
  } catch (e) {
    return
  }
  await deleteConversation(c.id)
  const wasActive = c.id === activeId.value
  await loadList()
  if (wasActive) {
    if (conversations.value.length) await openConv(conversations.value[0].id)
    else newChat()
  }
  ElMessage.success('已删除')
}

async function ask(q) {
  const text = (q || question.value || '').trim()
  if (!text || loading.value) return
  question.value = ''
  messages.value.push({ role: 'user', text })
  loading.value = true
  const seq = ++convLoadSeq
  await scrollBottom()
  try {
    // activeId 为空时由后端新建会话，返回的 conversationId 成为当前会话
    const r = await chat(text, activeId.value || undefined)
    if (seq !== convLoadSeq) return
    if (r.conversationId) activeId.value = r.conversationId
    const src = r.sources || []
    messages.value.push({ role: 'assistant', text: r.answer, sources: src, open: src.length <= 3, mode: r.mode, flash: null })
    await loadList() // 标题由首问生成、时间已更新
  } catch (e) {
    if (seq === convLoadSeq) {
      messages.value.push({ role: 'assistant', text: '查询失败：' + (e.response?.data?.message || e.message) })
    }
  } finally {
    loading.value = false
    if (seq === convLoadSeq) await scrollBottom()
  }
}

function openSceneFromRoute() {
  const s = route.query.scene
  if (s === 'asset' || s === 'guarantee' || s === 'lease') scene.value = s
}

onMounted(() => {
  initList()
  openSceneFromRoute()
})
watch(() => route.query.scene, openSceneFromRoute)

// App.vue 的用户切换不会重挂组件，必须在这里监听 userId 清空并重拉
watch(() => session.user?.id, () => {
  newChat()
  conversations.value = []
  initList()
})
</script>

<style scoped>
/* 高度接管视口：标题区之下整块铺满，输入框不再被挤到屏幕外 */
.assist { max-width: 1100px; height: calc(100vh - var(--header-h) - var(--main-pad) * 2); display: flex; flex-direction: column; }
.ai-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; }
.assist .pt { margin: 0 0 4px; }
.assist .pdesc { margin: 0 0 14px; }
.panel { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.panel :deep(.el-card__body) { flex: 1; min-height: 0; display: flex; }
.layout { flex: 1; min-height: 0; display: flex; }

/* 左栏 */
.side { width: 200px; flex: none; border-right: 1px solid #e4e9f1; background: #fafbfd;
  display: flex; flex-direction: column; min-height: 0; }
.side-top { padding: 12px 12px 10px; }
.newbtn { width: 100%; height: 32px; font-weight: 500; }
.convlist { flex: 1; overflow-y: auto; padding: 2px 8px 8px; }
.convlist::-webkit-scrollbar { width: 5px; }
.convlist::-webkit-scrollbar-thumb { background: #dbe2ec; border-radius: 3px; }
.convlist.is-empty { display: flex; align-items: center; justify-content: center; }
.conv { position: relative; padding: 7px 9px; border-radius: 7px; cursor: pointer; margin-bottom: 1px; }
.conv:hover { background: #f0f3f8; }
.conv.active { background: #eaeef4; }
.conv.active::before { content: ''; position: absolute; left: 0; top: 9px; bottom: 9px; width: 2px;
  border-radius: 2px; background: #2C75B8; }
.conv-row { display: flex; align-items: center; gap: 6px; }
.conv-title { flex: 1; min-width: 0; font-size: 13px; line-height: 1.5; color: #0A1B33;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-meta { display: flex; justify-content: space-between; font-size: 11px; color: #9aa7b8;
  margin-top: 2px; padding-left: 1px; }
.del { width: 13px; height: 13px; flex: none; stroke: #9aa7b8; fill: none; stroke-width: 1.6;
  stroke-linecap: round; stroke-linejoin: round; opacity: 0; transition: opacity .15s; cursor: pointer; }
.conv:hover .del { opacity: 1; }
.del:hover { stroke: #c0392b; }
.empty { padding: 22px 6px; text-align: center; font-size: 12px; color: #9aa7b8; line-height: 1.7; }

/* 右栏 */
.main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; background: #fff; }
.head { display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 11px 18px; border-bottom: 1px solid #e4e9f1; }
.ctitle { font-size: 14px; font-weight: 600; color: #0A1B33; white-space: nowrap; overflow: hidden;
  text-overflow: ellipsis; }
.user { font-size: 12px; color: #8b97a8; flex: none; }

.chat { flex: 1; min-height: 0; overflow-y: auto; padding: 18px 18px 6px; background: #fff; }
.chat::-webkit-scrollbar { width: 6px; }
.chat::-webkit-scrollbar-thumb { background: #dbe2ec; border-radius: 3px; }

.msg { display: flex; gap: 10px; margin-bottom: 18px; }
.msg.user { flex-direction: row-reverse; }
.msg .av { width: 30px; height: 30px; border-radius: 50%; flex: none; display: flex; align-items: center;
  justify-content: center; font-size: 12px; font-weight: 700; }
.msg.user .av { background: #0A1B33; color: #fff; }
.msg.assistant .av { background: #eaf2fc; color: #2C75B8; }
.msg .bb { max-width: min(660px, 78%); padding: 11px 14px; font-size: 13.5px; line-height: 1.75;
  background: #fff; border: 1px solid #e6ebf2; border-radius: 2px 10px 10px 10px; }
.msg .bb.wide { max-width: min(760px, 94%); }
.msg.user .bb { background: #0A1B33; border-color: #0A1B33; color: #fff;
  border-radius: 10px 2px 10px 10px; }
.msg.user .bb.precheck-user-bb { background: #fff; border-color: #e6ebf2; color: #0A1B33; }
.precheck-user-wrap .txt { font-weight: 600; color: #0A1B33; }
.txt { white-space: pre-wrap; word-break: break-word; }
.cite { display: inline; margin: 0 1px; padding: 0 2px; border: none; border-radius: 3px;
  background: transparent; color: #2C75B8; font: inherit; line-height: 1; cursor: pointer;
  vertical-align: baseline; }
.cite:hover { background: #eaf2fc; }
.cite.active { background: #2C75B8; color: #fff; }
.nohit { margin-top: 8px; padding: 6px 10px; border-radius: 6px; background: #f6f7f9;
  color: #8b97a8; font-size: 12px; }

/* 依据条款：卡片式折叠，默认收起只显示条数 */
.src { margin-top: 10px; border: 1px solid #e9eef5; border-radius: 8px; background: #fafbfd;
  overflow: hidden; }
.src-head { display: flex; align-items: center; gap: 6px; width: 100%; padding: 7px 10px;
  border: none; background: transparent; cursor: pointer; font-family: inherit; text-align: left; }
.src-head:hover { background: #f4f7fb; }
.src-k { font-size: 12.5px; color: #3e4e63; font-weight: 600; }
.src-n { min-width: 18px; height: 18px; padding: 0 5px; border-radius: 9px; background: #E6F1FB;
  color: #2C75B8; font-size: 11px; font-weight: 600; display: inline-flex; align-items: center;
  justify-content: center; }
.src-hint { margin-left: auto; font-size: 11.5px; color: #9aa7b8; }
.src-arrow { width: 12px; height: 12px; stroke: #9aa7b8; fill: none; stroke-width: 2;
  stroke-linecap: round; stroke-linejoin: round; transition: transform .18s; }
.src-arrow.open { transform: rotate(90deg); }
.src-list { padding: 0 10px 8px; }
.src-item { display: flex; gap: 8px; padding: 7px 0; border-top: 1px solid #eef1f6;
  transition: background .2s, box-shadow .2s; }
.src-item.flash { background: #fff7e6; box-shadow: inset 2px 0 0 #e6a23c; }
.src-idx { flex: none; width: 16px; height: 16px; margin-top: 2px; border-radius: 4px; background: #eef3f9;
  color: #6d7d92; font-size: 10.5px; display: inline-flex; align-items: center; justify-content: center; }
.src-body { min-width: 0; }
.src-t { font-size: 12.5px; color: #2C75B8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.src-p { color: #9aa7b8; font-weight: 400; }
.src-c { font-size: 12px; color: #6d7d92; line-height: 1.65; margin-top: 1px; }
.mode { margin-top: 8px; font-size: 11px; color: #9aa7b8; }

/* 空状态：垂直居中，让留白成为呼吸而不是空缺 */
.welcome { height: 100%; display: flex; align-items: center; justify-content: center; padding: 8px 0 40px; }
.welcome-inner { max-width: 560px; text-align: center; }
.welcome-mark { width: 40px; height: 40px; margin: 0 auto 14px; border-radius: 11px; color: #fff;
  font-weight: 700; display: flex; align-items: center; justify-content: center;
  background: linear-gradient(160deg, #2f6fbe, #173e72); }
.welcome-t { font-size: 16px; font-weight: 600; color: #0A1B33; }
.welcome-d { font-size: 13px; color: #6d7d92; margin: 8px 0 18px; line-height: 1.7; }
.quicks { display: flex; gap: 8px; flex-wrap: wrap; justify-content: center; }
.quick { padding: 7px 12px; border: 1px solid #e4e9f1; border-radius: 16px; background: #fff;
  font-family: inherit; font-size: 12.5px; color: #3e4e63; cursor: pointer; transition: all .15s; }
.quick:hover { border-color: #b9d2ea; background: #f5f9fe; color: #2C75B8; }

.pcard-h { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; }
.pcard.is-red { box-shadow: inset 3px 0 0 #e07a76; }
.pcard.is-yellow { box-shadow: inset 3px 0 0 #e0b15a; }
.pcard.is-pass { box-shadow: inset 3px 0 0 #3aaa78; }
.pcard-pass { color: #1E9E6A; }
.phit { padding: 8px 0; border-top: 1px solid #f0f3f8; }
.phit b { margin-left: 6px; }
/* decisionView 判定视图：样式在共享组件 DecisionView.vue 内 */
.dv-raw-head { margin-top: 8px; width: 100%; text-align: left; border: none; background: #f6f8fb; color: #7b8aa0;
  font-size: 12px; padding: 6px 10px; border-radius: 6px; cursor: pointer; }
.plaw { margin-top: 4px; font-size: 12px; color: #5d6f88; }
.prevs { margin-top: 8px; padding-top: 8px; border-top: 1px solid #e8f3ec; }
.prevs-h { font-size: 12px; color: #5d8f78; margin-bottom: 4px; }
.prev { display: flex; justify-content: space-between; gap: 10px; font-size: 12.5px; padding: 3px 0; }
.pk { color: #7b8aa0; }
.pv s { color: #b0b8c4; margin-right: 6px; }
.pv { color: #1E9E6A; font-weight: 600; text-align: right; }

/* 输入区：场景预审 + 对话 */
.inputbar { padding: 10px 16px 14px; border-top: 1px solid #eef1f6; background: #fff; }
.scenes { display: flex; gap: 8px; margin-bottom: 8px; }
.scene { padding: 4px 10px; border: 1px solid #e4e9f1; border-radius: 14px; background: #fff;
  font-family: inherit; font-size: 12.5px; color: #3e4e63; cursor: pointer; }
.scene.on, .scene:hover { border-color: #b9d2ea; background: #f5f9fe; color: #2C75B8; }
.draft { margin-bottom: 10px; padding: 10px 12px 4px; border: 1px solid #e4e9f1; border-radius: 10px; background: #fbfcfe;
  max-height: 280px; overflow: auto; }
.draft-h { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; }
.draft-x { border: none; background: transparent; color: #8b97a8; cursor: pointer; font-family: inherit; font-size: 12px; }
.draft :deep(.el-form-item) { margin-bottom: 10px; }
.draft :deep(.el-select), .draft :deep(.el-input-number), .draft :deep(.el-date-editor) { width: 100%; }
.draft-ops { position: sticky; bottom: 0; display: flex; justify-content: flex-end; margin: 0 -12px;
  padding: 6px 12px 8px; background: #fbfcfe; }
.inputbox { display: flex; align-items: center; gap: 8px; padding: 3px 6px 3px 12px;
  border: 1px solid #e4e9f1; border-radius: 10px; background: #fbfcfe;
  transition: border-color .15s, box-shadow .15s, background .15s; }
.inputbox:focus-within { border-color: #2C75B8; background: #fff; box-shadow: 0 0 0 3px rgba(44, 117, 184, .08); }
.inputbox :deep(.el-input) { flex: 1; }
.inputbox :deep(.el-input__wrapper) { box-shadow: none !important; background: transparent; padding: 0; }
.inputbox :deep(.el-input__inner) { height: 34px; font-size: 13.5px; }
.send { min-width: 76px; height: 34px; }

/* 附件读取结果 */
.extract-hint { margin-left: 10px; font-size: 12px; color: #8b97a8; }
.extract-panel { margin: 0 0 12px; padding: 10px 12px; border: 1px solid #e4e9f1; border-radius: 10px;
  background: #f8fbfe; }
.extract-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; font-size: 13px; }
.extract-note { flex: 1; min-width: 0; font-size: 12px; color: #8b97a8; overflow: hidden;
  text-overflow: ellipsis; white-space: nowrap; }
.extract-warn { margin-bottom: 8px; padding: 6px 10px; border-radius: 6px; background: #fdf1f0;
  color: #c0392b; font-size: 12.5px; }
.extract-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.extract-sub { font-size: 12.5px; font-weight: 600; color: #3e4e63; margin-bottom: 6px; }
.extract-line { display: flex; align-items: center; gap: 6px; font-size: 12px; color: #5d6f88;
  padding: 2px 0; }
</style>
