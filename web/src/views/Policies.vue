<template>
  <div class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建类别</el-button>
        <el-button size="small" type="primary" @click="libDlg = true">新建子库</el-button>
      </div>
      <div v-for="c in visibleTree" :key="c.id" class="cat">
        <div class="cat-name">{{ c.name }}</div>
        <template v-for="lib in c.libraries" :key="lib.id">
          <!-- 租赁分组标题只做分组，不可点击；叶子才是子库 -->
          <div v-if="isLeaseGroupStart(c, lib)" class="grp-name">资产租赁</div>
          <div class="lib" :class="{ on: libraryId === lib.id, child: lib.groupCode === 'LEASE' }" @click="pick(c, lib)">
            <span>{{ lib.name }}</span>
            <em>{{ lib.policyCount }}</em>
          </div>
        </template>
      </div>
    </aside>

    <div class="main">
      <h2 class="pt">知识库</h2>
      <p class="pdesc">{{ currentLabel }}。失效日期早于今天的归入过期政策，未填失效日期的长期有效。</p>
      <div class="bar">
        <el-radio-group v-model="validity" @change="loadPolicies">
          <el-radio-button value="effective">有效政策</el-radio-button>
          <el-radio-button value="expired">过期政策</el-radio-button>
          <el-radio-button value="all">全部</el-radio-button>
        </el-radio-group>
        <el-button type="primary" @click="openDialog">＋ 上传政策</el-button>
      </div>

      <el-empty v-if="!policies.length" description="这个子库下没有符合条件的政策" />
      <el-card v-for="p in policies" :key="p.id" shadow="never" class="card" @click="openDoc(p.id)">
        <div class="row">
          <div class="fico">{{ p.title.includes('担保') ? '金' : p.title.includes('租赁') ? '租' : '资' }}</div>
          <div style="flex: 1; min-width: 0">
            <b>{{ p.title }}</b>
            <div class="meta">{{ p.docNo || '—' }} · {{ p.issuer }} · 生效 {{ p.effectDate || '—' }} · 失效 {{ p.expireDate || '长期' }}</div>
          </div>
          <el-tag :type="p.validity === 'expired' ? 'info' : 'success'" size="small">{{ p.validity === 'expired' ? '过期' : '有效' }}</el-tag>
          <el-tag :type="statusType(p.status)" size="small">{{ statusText(p.status) }}</el-tag>
          <el-button v-if="canMove" size="small" @click.stop="openMove(p)">切换类别</el-button>
          <el-button size="small" @click.stop="openChunks(p.id)">管理分片</el-button>
          <el-button v-if="isAdmin" size="small" type="danger" plain @click.stop="removePolicy(p)">删除</el-button>
        </div>
      </el-card>
    </div>

    <el-dialog v-model="dlg" :title="step === 1 ? '上传政策' : '解析预览与校对'" width="820px" @closed="onDialogClosed">
      <template v-if="step === 1">
        <el-alert v-if="pending.length" type="info" :closable="false" show-icon style="margin-bottom: 12px"
                  :title="`有 ${pending.length} 份上次未完成的上传`">
          <el-button link type="primary" @click="resume(pending[0].fileId)">继续处理：{{ pending[0].title }}</el-button>
        </el-alert>
        <el-tabs v-model="mode">
          <el-tab-pane label="上传文件" name="file">
            <el-upload drag :auto-upload="false" :limit="1" :file-list="fileList"
                       accept=".pdf,.docx,.doc,.rtf,.md,.txt"
                       :on-change="onPick" :on-remove="onRemove" :on-exceed="onExceed">
              <div class="up-t">把 PDF / Word / RTF / md / txt 拖到这里，或点击选择</div>
              <div class="up-d">支持带文本层的 PDF、.docx、旧版 .doc、.rtf、.md、.txt。旧版 .doc 会在服务器内转换，复杂排版请校对。扫描件、扫描图片及含扫描页的 PDF 暂不支持，请把正文复制后用「粘贴全文」录入。单个文件 ≤ 50MB。</div>
            </el-upload>
          </el-tab-pane>
          <el-tab-pane label="粘贴全文" name="paste">
            <el-form label-width="90px">
              <el-form-item label="所属子库"><el-input :model-value="libraryName" disabled /></el-form-item>
              <el-form-item label="政策标题"><el-input v-model="form.title" /></el-form-item>
              <el-form-item label="文号"><el-input v-model="form.docNo" placeholder="如：演示〔2026〕3号" /></el-form-item>
              <el-form-item label="发文机关"><el-input v-model="form.issuer" /></el-form-item>
              <el-form-item label="生效日期"><el-date-picker v-model="form.effectDate" type="date" value-format="YYYY-MM-DD" /></el-form-item>
              <el-form-item label="失效日期"><el-date-picker v-model="form.expireDate" type="date" value-format="YYYY-MM-DD" placeholder="不填则长期有效" /></el-form-item>
              <el-form-item label="政策全文">
                <el-input v-model="form.sourceText" type="textarea" :rows="8" placeholder="粘贴政策全文，点「预览结构」确认分片后再入库。" />
              </el-form-item>
            </el-form>
          </el-tab-pane>
        </el-tabs>
        <el-form v-if="mode === 'file'" label-width="90px" style="margin-top: 12px">
          <el-form-item label="所属子库"><el-input :model-value="libraryName" disabled /></el-form-item>
          <el-form-item label="政策标题"><el-input v-model="form.title" placeholder="留空则取文件名" /></el-form-item>
          <el-form-item label="文号"><el-input v-model="form.docNo" placeholder="留空则尝试从正文提取" /></el-form-item>
          <el-form-item label="发文机关"><el-input v-model="form.issuer" /></el-form-item>
          <el-form-item label="生效日期"><el-date-picker v-model="form.effectDate" type="date" value-format="YYYY-MM-DD" /></el-form-item>
          <el-form-item label="失效日期"><el-date-picker v-model="form.expireDate" type="date" value-format="YYYY-MM-DD" placeholder="不填则长期有效" /></el-form-item>
        </el-form>
      </template>

      <template v-else-if="mode === 'paste'">
        <el-alert type="info" :closable="false" show-icon
                  title="以下为按当前正文解析出的结构。确认无误后入库；入库后仍可在详情页调整分片。" />
        <div class="ingest-bar" style="margin-top: 10px">
          <el-tag size="small" type="success">结构 {{ modeLabel(pastePreview.structureMode) }}</el-tag>
          <span class="meta">
            {{ pastePreview.charCount || 0 }} 字 ·
            {{ pastePreview.clauseCount || 0 }} 条 ·
            共 {{ pastePreview.previewTotal || 0 }} 片
          </span>
          <el-tag v-if="pastePreview.classification" size="small"
                  :type="pastePreview.classification === 'composite' ? 'warning' : 'info'">
            {{ classificationLabel(pastePreview.classification) }}
          </el-tag>
          <el-tag v-if="pastePreview.clauseHintRatio != null" size="small" type="info">
            条号占比 {{ Math.round(pastePreview.clauseHintRatio * 100) }}%
          </el-tag>
        </div>
        <el-alert v-if="pastePreview.segmentWarnings?.length"
                  :title="pastePreview.segmentWarnings.join('；')"
                  :type="pastePreview.segmentConflict === 'block' ? 'error' : 'warning'"
                  :closable="false" show-icon style="margin-bottom: 8px" />
        <el-alert v-if="pastePreview.classificationWarnings?.length"
                  :title="pastePreview.classificationWarnings.join('；')"
                  type="warning" :closable="false" show-icon style="margin-bottom: 10px" />
        <el-alert v-if="pasteDedup?.exact" type="error" :closable="false" show-icon style="margin-bottom: 10px">
          <template #title>
            该正文已入库：《{{ pasteDedup.exact.policyTitle || '已有政策' }}》。为避免重复分片，请直接打开已有政策。
          </template>
          <el-button link type="primary" @click="openDedupPolicy(pasteDedup.exact)">打开已有政策</el-button>
        </el-alert>
        <el-alert v-else-if="pasteNeedsAck" type="warning" :closable="false" show-icon style="margin-bottom: 10px"
                  title="发现相似或同文号的政策，确认不是重复后再入库。">
          <div v-for="c in pasteDedup.similar" :key="'s' + c.policyId" class="dedup-line">
            相似度 {{ Math.round(c.similarity * 100) }}% · 《{{ c.policyTitle }}》
            <span v-if="c.docNo" class="hint">{{ c.docNo }}</span>
          </div>
          <div v-for="c in pasteDedup.docNoMatches" :key="'d' + c.policyId" class="dedup-line">
            同文号 · 《{{ c.policyTitle }}》<span v-if="c.docNo" class="hint">{{ c.docNo }}</span>
          </div>
        </el-alert>
        <el-input v-model="form.sourceText" type="textarea" :rows="14" placeholder="粘贴政策全文" />
        <div class="hint">修改正文后请点「重新预览」，结构统计会按新正文重算。</div>
        <div class="preview-sum">
          <div class="preview-head">
            <span class="hint">
              共 {{ pastePreview.previewTotal || 0 }} 片<template v-if="(pastePreview.preview || []).length">，展示前 {{ pastePreview.preview.length }} 片</template>
            </span>
          </div>
          <el-table v-if="pastePreview.preview?.length" :data="pastePreview.preview" size="small" border>
            <el-table-column prop="seq" label="#" width="52" />
            <el-table-column label="类型" width="76">
              <template #default="{ row }">{{ unitLabel(row.unitType) || '条款' }}</template>
            </el-table-column>
            <el-table-column prop="heading" label="标题" min-width="220" show-overflow-tooltip />
            <el-table-column prop="page" label="页" width="60" />
            <el-table-column prop="chars" label="字数" width="70" />
          </el-table>
          <el-alert v-if="pastePreview.previewWarnings?.length" :title="pastePreview.previewWarnings.join('；')"
                    type="warning" :closable="false" show-icon style="margin-top: 8px" />
        </div>
        <el-form label-width="90px" style="margin-top: 12px">
          <el-form-item label="所属子库"><el-input :model-value="libraryName" disabled /></el-form-item>
          <el-form-item label="政策标题"><el-input v-model="form.title" /></el-form-item>
          <el-form-item label="文号"><el-input v-model="form.docNo" /></el-form-item>
          <el-form-item label="发文机关"><el-input v-model="form.issuer" /></el-form-item>
          <el-form-item v-if="pasteNeedsAck" label="入库原因" required>
            <el-input v-model="ackReason" placeholder="例如：修订版 / 不同单位同文号，必填" />
          </el-form-item>
          <el-form-item label="生效日期">
            <el-date-picker v-model="form.effectDate" type="date" value-format="YYYY-MM-DD" />
          </el-form-item>
          <el-form-item label="失效日期">
            <el-date-picker v-model="form.expireDate" type="date" value-format="YYYY-MM-DD" placeholder="不填则长期有效" />
          </el-form-item>
        </el-form>
      </template>

      <template v-else>
        <div class="ingest-bar">
          <el-tag :type="parseTagType(ingest.parseStatus)" size="small">{{ parseTagText(ingest.parseStatus) }}</el-tag>
          <span class="meta">{{ ingest.sourceType?.toUpperCase() }} · {{ ingest.pageCount ? ingest.pageCount + ' 页 · ' : '' }}{{ ingest.charCount || 0 }} 字</span>
          <el-tag v-if="ingest.classification" size="small"
                  :type="ingest.classification === 'composite' ? 'warning' : 'info'">
            {{ classificationLabel(ingest.classification) }}
          </el-tag>
          <el-tag v-if="ingest.clauseHintRatio != null" size="small" type="info">
            条号占比 {{ Math.round(ingest.clauseHintRatio * 100) }}%
          </el-tag>
          <el-tag v-if="ingest.ocrState && ingest.ocrState !== 'none'" size="small" type="info">
            OCR {{ ocrStateText }}
          </el-tag>
          <el-tag v-if="ingest.ocrConfidence != null" size="small" type="info">
            置信度 {{ Math.round(ingest.ocrConfidence * 100) }}%
          </el-tag>
        </div>
        <el-alert v-if="ingest.segmentWarnings?.length"
                  :title="ingest.segmentWarnings.join('；')"
                  :type="ingest.segmentConflict === 'block' ? 'error' : 'warning'"
                  :closable="false" show-icon style="margin-bottom: 10px" />
        <el-alert v-if="ingest.classificationWarnings?.length"
                  :title="ingest.classificationWarnings.join('；')"
                  type="warning" :closable="false" show-icon style="margin-bottom: 10px" />
        <div v-if="ocrBusy" class="ocr-box">
          <el-progress :percentage="ocrPercent" :stroke-width="10" :show-text="false" />
          <div class="hint">
            {{ ingest.message || 'OCR 识别中' }}（{{ ingest.ocrPagesDone || 0 }} / {{ ingest.ocrPagesTotal || 0 }} 页）。
            识别期间不能编辑正文，可随时「放弃」。
          </div>
        </div>
        <el-alert v-if="ingest.message && ingest.parseStatus !== 'failed' && ingest.parseStatus !== 'unsupported'" :title="ingest.message" type="warning" :closable="false" show-icon style="margin-bottom: 10px" />
        <el-alert v-if="ingest.parseStatus === 'unsupported'" :title="ingest.errorMessage || '暂不支持该文件'" type="warning" :closable="false" show-icon />
        <el-alert v-else-if="ingest.parseStatus === 'failed'" :title="ingest.errorMessage || '解析失败'" type="error" :closable="false" show-icon />
        <div v-else class="ingest-main">
          <div class="ingest-left">
            <el-input v-model="draft.text" type="textarea" :rows="16" :readonly="ocrBusy"
                      :placeholder="ocrBusy ? 'OCR 识别中，完成后可在此校对' : '解析出的全文，可直接修改'" />
            <div class="hint">共 {{ (draft.text || '').length }} 字。改写文本会使页码锚点失效，确认后将按最终文本重新分片。</div>
          </div>
          <div v-if="pageSrc" class="ingest-right">
            <el-image :src="pageSrc" fit="contain" class="page-img" />
            <div class="page-nav">
              <el-button size="small" :disabled="pageNo <= 1" @click="pageNo--">上一页</el-button>
              <span>{{ pageNo }} / {{ ingest.pageCount }}</span>
              <el-button size="small" :disabled="pageNo >= ingest.pageCount" @click="pageNo++">下一页</el-button>
            </div>
          </div>
        </div>
        <div v-if="ingest.previewTotal != null" class="preview-sum">
          <div class="preview-head">
            <el-tag size="small" type="success">结构 {{ modeLabel(ingest.structureMode) }}</el-tag>
            <span class="hint">
              共 {{ ingest.previewTotal }} 片<template v-if="(ingest.preview || []).length">，展示前 {{ ingest.preview.length }} 片</template>
            </span>
          </div>
          <el-table v-if="ingest.preview?.length" :data="ingest.preview" size="small" border>
            <el-table-column prop="seq" label="#" width="52" />
            <el-table-column label="类型" width="76">
              <template #default="{ row }">{{ unitLabel(row.unitType) || '条款' }}</template>
            </el-table-column>
            <el-table-column prop="heading" label="标题" min-width="220" show-overflow-tooltip />
            <el-table-column prop="page" label="页" width="60" />
            <el-table-column prop="chars" label="字数" width="70" />
          </el-table>
          <el-alert v-if="ingest.previewWarnings?.length" :title="ingest.previewWarnings.join('；')"
                    type="warning" :closable="false" show-icon style="margin-top: 8px" />
        </div>
        <el-form v-if="ingest.parseStatus !== 'failed' && ingest.parseStatus !== 'unsupported'" label-width="90px" style="margin-top: 12px">
          <el-form-item label="所属子库"><el-input :model-value="libraryName" disabled /></el-form-item>
          <el-form-item label="政策标题"><el-input v-model="draft.title" /></el-form-item>
          <el-form-item label="文号"><el-input v-model="draft.docNo" /></el-form-item>
          <el-form-item label="发文机关"><el-input v-model="draft.issuer" /></el-form-item>
          <el-form-item v-if="ingest.segmentConflict === 'block'" label="条线覆盖原因" required>
            <el-input v-model="segmentOverrideReason" placeholder="确认内容确实属于本条线时填写原因，必填" />
          </el-form-item>
        </el-form>
      </template>

      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button v-if="step === 1 && mode === 'paste'" type="primary" :loading="pasteBusy" @click="doPastePreview">预览结构</el-button>
        <el-button v-else-if="step === 1" type="primary" :disabled="!picked" :loading="busy" @click="doIngest">解析文件</el-button>
        <template v-else-if="mode === 'paste'">
          <el-button @click="step = 1">返回修改</el-button>
          <el-button :loading="pasteBusy" @click="doPastePreview">重新预览</el-button>
          <el-button type="primary" :loading="busy"
                     :disabled="pasteBlocked || (pasteNeedsAck && !ackReason.trim())"
                     @click="upload">确认入库</el-button>
        </template>
        <template v-else>
          <template v-if="ingest.parseStatus === 'unsupported'">
            <el-button :loading="busy" @click="doAbandon">放弃</el-button>
            <el-button type="primary" @click="switchToPaste">改为粘贴全文</el-button>
          </template>
          <template v-else-if="ingest.parseStatus === 'failed'">
            <el-button :loading="busy" @click="doReparse">重新解析</el-button>
            <el-button :loading="busy" @click="doStartOcr">重试 OCR</el-button>
            <el-button type="primary" @click="switchToPaste">改为粘贴全文</el-button>
          </template>
          <template v-else>
            <el-button :loading="busy" @click="doAbandon">放弃</el-button>
            <el-button type="primary" :loading="busy"
                       :disabled="ocrBusy || (ingest.segmentConflict === 'block' && !segmentOverrideReason.trim())"
                       @click="doConfirm">确认入库</el-button>
          </template>
        </template>
      </template>
    </el-dialog>

    <el-dialog v-model="catDlg" title="新建类别" width="420px">
      <el-input v-model="catName" placeholder="例如：财务制度" />
      <template #footer>
        <el-button @click="catDlg = false">取消</el-button>
        <el-button type="primary" @click="addCategory">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="libDlg" title="新建子政策法规库" width="460px">
      <el-form label-width="80px">
        <el-form-item label="所属分类">
          <el-select v-model="libForm.categoryId" style="width: 100%">
            <el-option v-for="c in visibleTree" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="子库名称"><el-input v-model="libForm.name" /></el-form-item>
        <el-form-item label="所属分组">
          <el-select v-model="libForm.groupCode" style="width: 100%">
            <el-option v-for="g in groupOptions" :key="g.value" :label="g.label" :value="g.value" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="libForm.groupCode === 'LEASE'" label="租赁条线" required>
          <el-radio-group v-model="libForm.leaseSegment">
            <el-radio value="GOVERNMENT">政府物业</el-radio>
            <el-radio value="COLLECTIVE">集体物业</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="libForm.description" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="libDlg = false">取消</el-button>
        <el-button type="primary" @click="addLibrary">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="moveDlg" title="切换政策类别" width="520px">
      <p class="dup-lead">将《{{ moveRow?.title }}》切换到：</p>
      <el-select v-model="moveTarget" style="width: 100%" placeholder="选择目标类别（子库）">
        <el-option-group v-for="c in visibleTree" :key="c.id" :label="c.name">
          <el-option v-for="lib in c.libraries" :key="lib.id" :label="lib.name" :value="lib.id"
                     :disabled="lib.id === moveRow?.libraryId" />
        </el-option-group>
      </el-select>
      <el-alert type="info" :closable="false" show-icon style="margin-top: 12px"
                title="原文、条款、分片和问答保持不变；由该政策拆解出的规则会同步迁移到目标类别对应的规则集。" />
      <template #footer>
        <el-button @click="moveDlg = false">取消</el-button>
        <el-button type="primary" :loading="moveBusy" :disabled="!moveTarget" @click="doMove">确认切换</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dupDlg" title="文件已入库" width="520px" @closed="duplicate = null">
      <div class="dup-body">
        <p class="dup-lead">
          文件「{{ duplicate?.localName || duplicate?.fileName || '所选文件' }}」的内容与已入库政策完全一致，
          系统按文件内容去重，无需重复导入。
        </p>
        <el-descriptions v-if="duplicate?.policyTitle" :column="1" border size="small">
          <el-descriptions-item label="政策">《{{ duplicate.policyTitle }}》</el-descriptions-item>
          <el-descriptions-item v-if="duplicate.docNo" label="文号">{{ duplicate.docNo }}</el-descriptions-item>
          <el-descriptions-item v-if="duplicate.ingestedAt" label="入库时间">{{ formatTime(duplicate.ingestedAt) }}</el-descriptions-item>
          <el-descriptions-item label="政策 ID">{{ duplicate.policyId }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-else type="warning" :closable="false" show-icon
                  title="已入库记录指向的政策不存在，请重新选择文件。"/>
        <el-alert v-if="duplicate?.policyTitle && !duplicateAccessible" type="warning" :closable="false" show-icon
                  style="margin-top: 8px" title="目标政策所在知识库当前账号无权访问。"/>
      </div>
      <template #footer>
        <el-button @click="reselectDuplicate">重新选择文件</el-button>
        <el-button v-if="duplicateAccessible" type="primary" @click="openDuplicatePolicy">打开已有政策</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="dedupDlg" :title="dedupIsExact ? '内容已入库' : '疑似重复入库'"
               width="560px">
      <template v-if="dedupIsExact">
        <p class="dup-lead">
          该正文与已入库政策完全一致，系统已阻止重复导入，避免生成两套条款与分片。
        </p>
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="政策">《{{ dedup.dedup.exact.policyTitle || '已有政策' }}》</el-descriptions-item>
          <el-descriptions-item v-if="dedup.dedup.exact.docNo" label="文号">{{ dedup.dedup.exact.docNo }}</el-descriptions-item>
          <el-descriptions-item v-if="dedup.dedup.exact.issuer" label="发文机关">{{ dedup.dedup.exact.issuer }}</el-descriptions-item>
          <el-descriptions-item v-if="dedup.dedup.exact.createdAt" label="入库时间">{{ formatTime(dedup.dedup.exact.createdAt) }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="!dedupCandidateAccessible(dedup.dedup.exact)" type="warning" :closable="false" show-icon
                  style="margin-top: 8px" title="目标政策所在知识库当前账号无权访问。"/>
      </template>
      <template v-else>
        <p class="dup-lead">{{ dedup?.message || '发现相似或同文号的政策，确认不是重复后再入库。' }}</p>
        <div v-for="c in dedup?.dedup?.similar || []" :key="'s' + c.policyId" class="dedup-line">
          相似度 {{ Math.round(c.similarity * 100) }}% · 《{{ c.policyTitle }}》
          <span v-if="c.docNo" class="hint">{{ c.docNo }}</span>
        </div>
        <div v-for="c in dedup?.dedup?.docNoMatches || []" :key="'d' + c.policyId" class="dedup-line">
          同文号 · 《{{ c.policyTitle }}》<span v-if="c.docNo" class="hint">{{ c.docNo }}</span>
        </div>
        <el-form-item label="入库原因" required style="margin-top: 14px">
          <el-input v-model="dedupReasonInput" type="textarea" :rows="2"
                    placeholder="例如：修订版 / 不同单位同文号，必填" />
        </el-form-item>
      </template>
      <template #footer>
        <template v-if="dedupIsExact">
          <el-button @click="dedupDlg = false">返回修改</el-button>
          <el-button v-if="dedupCandidateAccessible(dedup.dedup.exact)" type="primary"
                     @click="openDedupPolicy(dedup.dedup.exact)">打开已有政策</el-button>
        </template>
        <template v-else>
          <el-button @click="dedupDlg = false">取消</el-button>
          <el-button type="primary" :loading="busy" :disabled="!dedupReasonInput.trim()"
                     @click="retryWithAck">仍然入库</el-button>
        </template>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createCategory, createLibrary, createPolicy, changePolicyLibrary, deletePolicy, getPolicies, getPolicyTree,
         ingestPolicy, getIngest, saveIngestText, confirmIngest, abandonIngest, getPendingIngests,
         reparseIngest, startIngestOcr, previewPolicyStructure } from '../api'
import { session } from '../session'

const router = useRouter()
const tree = ref([])
const policies = ref([])
const libraryId = ref(null)
const categoryName = ref('')
const libraryName = ref('')
const validity = ref('effective')
const dlg = ref(false)
const catDlg = ref(false)
const libDlg = ref(false)
const catName = ref('')
const libForm = ref({ categoryId: null, name: '', description: '', groupCode: 'OTHER', leaseSegment: '' })
// 分组只做业务归类：租赁分组下必须再选条线，其余分组不能带条线
const groupOptions = [
  { value: 'ASSET', label: '资产处置' },
  { value: 'GUARANTEE', label: '对外担保' },
  { value: 'LEASE', label: '资产租赁' },
  { value: 'OTHER', label: '未归集' }
]
const GROUP_ORDER = { ASSET: 0, GUARANTEE: 1, LEASE: 2, OTHER: 3 }
const form = ref({ title: '', docNo: '', issuer: '', effectDate: '', expireDate: '', sourceText: '' })
// 切换类别：只改 library_id，并同步迁移该政策拆解出的规则
const moveDlg = ref(false)
const moveRow = ref(null)
const moveTarget = ref(null)
const moveBusy = ref(false)

// 文件摄取：step 1 选文件/粘贴，step 2 预览校对。fileId 是草稿，确认后才生成 policy
const mode = ref('file')
const step = ref(1)
const fileList = ref([])
const picked = ref(null)
const busy = ref(false)
const ingest = ref({})
const draft = ref({ text: '', title: '', docNo: '', issuer: '' })
const pageNo = ref(1)
const pending = ref([])
// 重复文件不是错误：弹窗说明“已入库”并给出打开/重选两个出口，不自动跳转
const dupDlg = ref(false)
const duplicate = ref(null)
// 粘贴入库的预览结果：不落库，只用于 step 2 的结构表格
const pastePreview = ref({})
const pasteBusy = ref(false)
// 入库去重：ackReason 是 L2/L3 命中后用户填写的原因；dedup 是 409 返回的明细
const ackReason = ref('')
const dedupDlg = ref(false)
const dedup = ref(null)
const dedupReasonInput = ref('')
const dedupSource = ref('paste')
// 条线强冲突时坚持入库的原因：未填写后端一律 409
const segmentOverrideReason = ref('')

const pageSrc = computed(() => ingest.value.sourceType === 'pdf'
  ? `/api/policies/ingest/${ingest.value.fileId}/page/${pageNo.value}/image`
  : '')
const ratioType = computed(() => (ingest.value.clauseHintRatio ?? 1) >= 0.8 ? 'success' : 'warning')

// 409 时是否允许跳转到已有政策：与详情页同一套知识库权限口径
const duplicateAccessible = computed(() => {
  const d = duplicate.value
  if (!d?.policyId || d.libraryId == null) return false
  return session.libraryIds.map(Number).includes(Number(d.libraryId))
})

// 粘贴预览里的去重结果：exact 硬拦，similar/docNoMatches 需要填写原因
const pasteDedup = computed(() => pastePreview.value.dedup || null)
const pasteBlocked = computed(() => !!pasteDedup.value?.exact)
const pasteNeedsAck = computed(() => !pasteBlocked.value
  && ((pasteDedup.value?.similar?.length || 0) + (pasteDedup.value?.docNoMatches?.length || 0) > 0))
const dedupIsExact = computed(() => !!dedup.value?.dedup?.exact)

function dedupCandidateAccessible(c) {
  return c?.libraryId != null && session.libraryIds.map(Number).includes(Number(c.libraryId))
}

const UNIT_LABEL = { chapter: '章', section: '节', table: '表格', preamble: '前言', paragraph: '段落', clause: '条款' }
const MODE_LABEL = { ARTICLE: '按条', ITEM: '按项', PARAGRAPH: '按段', FALLBACK: '兜底', EMPTY: '空文档' }
function unitLabel(t) {
  return UNIT_LABEL[t] || t
}
function modeLabel(m) {
  return MODE_LABEL[m] || m || '—'
}
function classificationLabel(c) {
  return { single: '单一业务政策', composite: '综合政策', unknown: '业务域未识别' }[c] || c
}

// OCR 是异步的：queued/running 时禁用编辑与确认，轮询 detail 直到 done/failed
const ocrBusy = computed(() => ['queued', 'running'].includes(ingest.value.ocrState))
const ocrPercent = computed(() => {
  const total = ingest.value.ocrPagesTotal || 0
  const done = ingest.value.ocrPagesDone || 0
  return total ? Math.min(99, Math.round(done * 100 / total)) : 0
})
const ocrStateText = computed(() => ({
  queued: '排队中', running: '识别中', done: '已识别', failed: '识别失败'
}[ingest.value.ocrState] || ''))
let pollTimer = null

const parseTagText = (s) => ({ ready: '可直接确认', needs_review: '需校对', failed: '解析失败', unsupported: '暂不支持', parsing: '解析中', confirmed: '已入库' }[s] || s || '')
const parseTagType = (s) => s === 'ready' ? 'success' : s === 'failed' ? 'danger' : (s === 'needs_review' || s === 'unsupported') ? 'warning' : 'info'

const isAdmin = computed(() => session.user?.roleCode === 'admin')
const currentLabel = computed(() => `${categoryName.value || '分类'} / ${libraryName.value || '子库'}`)
const visibleTree = computed(() => tree.value
  .map(c => ({
    ...c,
    // 按分组排序，保证租赁分组下的两个条线子库相邻
    libraries: (c.libraries || [])
      .filter(lib => session.libraryIds.includes(lib.id))
      .slice()
      .sort((a, b) => (GROUP_ORDER[a.groupCode] ?? 9) - (GROUP_ORDER[b.groupCode] ?? 9) || a.id - b.id)
  }))
  .filter(c => c.libraries.length))
function isLeaseGroupStart(category, lib) {
  if (lib.groupCode !== 'LEASE') return false
  return (category.libraries || []).find(item => item.groupCode === 'LEASE') === lib
}
// 只有一个子库时没有可切换目标，入口不展示
const canMove = computed(() => visibleTree.value.reduce((n, c) => n + c.libraries.length, 0) > 1)

onMounted(loadTree)
// 路由离开时组件卸载，OCR 轮询必须停：否则定时器继续每 2s 打接口，用户看到"页面已走、请求还在"
onUnmounted(stopPolling)
watch(() => session.libraryIds.join(','), () => reconcile())

async function loadTree() {
  tree.value = await getPolicyTree()
  reconcile()
}
function reconcile() {
  const flat = visibleTree.value.flatMap(c => c.libraries.map(lib => ({ c, lib })))
  if (flat.some(x => x.lib.id === libraryId.value)) return
  if (flat[0]) pick(flat[0].c, flat[0].lib)
  else {
    libraryId.value = null
    policies.value = []
  }
}
function pick(category, lib) {
  libraryId.value = lib.id
  categoryName.value = category.name
  libraryName.value = lib.name
  libForm.value.categoryId = category.id
  loadPolicies()
}
async function loadPolicies() {
  if (!libraryId.value) return
  policies.value = await getPolicies({ libraryId: libraryId.value, validity: validity.value })
}
function openDoc(id) {
  router.push(`/policies/${id}`)
}
function openChunks(id) {
  router.push({ path: `/policies/${id}`, query: { tab: 'chunks' } })
}
function openMove(p) {
  moveRow.value = p
  moveTarget.value = null
  moveDlg.value = true
}
async function doMove() {
  if (!moveRow.value || !moveTarget.value) return
  const target = visibleTree.value
    .flatMap(c => c.libraries.map(lib => ({ ...lib, categoryName: c.name })))
    .find(lib => lib.id === moveTarget.value)
  moveBusy.value = true
  try {
    const r = await changePolicyLibrary(moveRow.value.id, moveTarget.value)
    moveDlg.value = false
    await loadTree()
    await loadPolicies()
    const where = [target?.categoryName, r.libraryName || target?.name].filter(Boolean).join(' / ')
    const ruleHint = r.ruleSetName
      ? `，规则已同步到「${r.ruleSetName}」规则集（${r.movedRules || 0} 条）`
      : ''
    ElMessage.success(`已切换到${where || '目标类别'}${ruleHint}`)
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '切换类别失败')
  } finally {
    moveBusy.value = false
  }
}
async function removePolicy(p) {
  const expected = (p.title || '').trim()
  try {
    await ElMessageBox.prompt(
      `删除后原文、条款、分片、问答、向量和原文件都会永久删除，且无法恢复。请输入政策标题「${p.title}」确认。`,
      '删除政策',
      {
        confirmButtonText: '永久删除',
        cancelButtonText: '取消',
        type: 'warning',
        inputPlaceholder: p.title,
        inputValidator: v => (v || '').trim() === expected || '标题不匹配，未执行删除'
      }
    )
  } catch {
    return
  }
  try {
    await deletePolicy(p.id)
    await loadTree()
    await loadPolicies()
    ElMessage.success(`已删除《${p.title}》`)
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '删除失败')
  }
}
async function upload() {
  if (!form.value.title || !form.value.sourceText) {
    ElMessage.warning('标题与全文必填'); return
  }
  busy.value = true
  try {
    const p = await createPolicy({
      ...form.value,
      libraryId: libraryId.value,
      dedupReason: ackReason.value.trim() || undefined
    })
    dlg.value = false
    form.value = { title: '', docNo: '', issuer: '', effectDate: '', expireDate: '', sourceText: '' }
    pastePreview.value = {}
    ackReason.value = ''
    await loadTree()
    await loadPolicies()
    ElMessage.success(`已入库并完成分片：${p.title}`)
    router.push(`/policies/${p.id}`)
  } catch (e) {
    const data = e?.response?.data
    // 409 去重：exact 只能打开已有政策；similar/docNo 可填写原因后强制入库
    if (data?.dedup) {
      openDedup(data, 'paste')
      return
    }
    ElMessage.error(data?.message || '入库失败')
  } finally {
    busy.value = false
  }
}

// 粘贴预览：先看结构再入库，避免“直接建完才发现切错”
async function doPastePreview() {
  if (!form.value.title || !form.value.sourceText) {
    ElMessage.warning('标题与全文必填'); return
  }
  pasteBusy.value = true
  try {
    ackReason.value = ''
    pastePreview.value = await previewPolicyStructure({
      text: form.value.sourceText,
      docNo: form.value.docNo,
      title: form.value.title,
      libraryId: libraryId.value
    })
    step.value = 2
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '结构预览失败')
  } finally {
    pasteBusy.value = false
  }
}

// ---------------- 入库去重（L2/L3 强制入库与 409 兜底） ----------------

function openDedup(data, source) {
  dedup.value = data
  dedupSource.value = source
  dedupReasonInput.value = ackReason.value || ''
  dedupDlg.value = true
}

function resetDedup() {
  dedup.value = null
  dedupReasonInput.value = ''
}

async function retryWithAck() {
  const reason = dedupReasonInput.value.trim()
  if (!reason) return
  ackReason.value = reason
  dedupDlg.value = false
  if (dedupSource.value === 'file') await doConfirm()
  else await upload()
}

async function openDedupPolicy(c) {
  if (!c?.policyId) return
  dedupDlg.value = false
  dlg.value = false
  await loadTree()
  await loadPolicies()
  router.push(`/policies/${c.policyId}`)
}

// ---------------- 文件摄取 ----------------

function openDialog() {
  step.value = 1
  mode.value = 'file'
  pastePreview.value = {}
  ackReason.value = ''
  loadPending()
  dlg.value = true
}

async function loadPending() {
  if (!libraryId.value) {
    pending.value = []
    return
  }
  try {
    pending.value = await getPendingIngests(libraryId.value)
  } catch {
    pending.value = []
  }
}

function onPick(f) {
  picked.value = f.raw
  fileList.value = [f]
}

function onRemove() {
  picked.value = null
  fileList.value = []
}

function onExceed() {
  ElMessage.warning('一次只能上传一个文件，请先移除已选文件')
}

async function doIngest() {
  if (!picked.value) return
  busy.value = true
  try {
    const fd = new FormData()
    fd.append('file', picked.value)
    if (libraryId.value) fd.append('libraryId', libraryId.value)
    ;['title', 'docNo', 'issuer', 'effectDate', 'expireDate'].forEach(k => {
      if (form.value[k]) fd.append(k, form.value[k])
    })
    const res = await ingestPolicy(fd)
    enterPreview(res)
    if (res.parseStatus === 'failed') ElMessage.error(res.message || '解析失败')
    else if (res.parseStatus === 'unsupported') ElMessage.warning(res.message || '该文件暂不支持导入')
  } catch (e) {
    const status = e?.response?.status
    const data = e?.response?.data
    if (status === 409 && data?.policyId) {
      duplicate.value = { ...data, localName: picked.value?.name || data.fileName || '' }
      dupDlg.value = true
      return
    }
    ElMessage.error(data?.message || '上传失败')
  } finally {
    busy.value = false
  }
}

function reselectDuplicate() {
  dupDlg.value = false
  duplicate.value = null
  fileList.value = []
  picked.value = null
}

async function openDuplicatePolicy() {
  const d = duplicate.value
  if (!d?.policyId) return
  dupDlg.value = false
  dlg.value = false
  duplicate.value = null
  await loadTree()
  await loadPolicies()
  router.push(`/policies/${d.policyId}`)
}

function formatTime(v) {
  if (!v) return ''
  return String(v).replace('T', ' ').slice(0, 16)
}

function enterPreview(res) {
  ingest.value = res
  draft.value = { text: res.text || '', title: res.title || '', docNo: res.docNo || '', issuer: res.issuer || '' }
  ackReason.value = ''
  pageNo.value = 1
  step.value = 2
  startPolling()
}

function startPolling() {
  stopPolling()
  if (!ocrBusy.value) return
  pollTimer = setInterval(refreshIngest, 2000)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

async function refreshIngest() {
  if (!ingest.value.fileId) { stopPolling(); return }
  try {
    const res = await getIngest(ingest.value.fileId)
    const busy = ['queued', 'running'].includes(res.ocrState)
    ingest.value = res
    if (busy) return
    stopPolling()
    if (res.parseStatus === 'failed') {
      ElMessage.error(res.errorMessage || 'OCR 识别失败')
      return
    }
    // 识别期间输入框只读，这里覆盖正文不会丢掉人工修改
    draft.value.text = res.text || ''
    if (res.ocrMessage) ElMessage.warning(res.ocrMessage)
    else ElMessage.success('OCR 识别完成，可校对后确认')
  } catch (e) {
    stopPolling()
    ElMessage.error(e?.response?.data?.message || '获取识别进度失败')
  }
}

async function doStartOcr() {
  busy.value = true
  try {
    const res = await startIngestOcr(ingest.value.fileId)
    ingest.value = res
    startPolling()
    if (!ocrBusy.value) ElMessage.info('文件无需 OCR 或已完成识别')
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || 'OCR 启动失败')
  } finally {
    busy.value = false
  }
}

async function resume(fileId) {
  try {
    enterPreview(await getIngest(fileId))
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '打开草稿失败')
  }
}

async function doReparse() {
  busy.value = true
  try {
    enterPreview(await reparseIngest(ingest.value.fileId))
    ElMessage.success('已按当前解析器重新解析')
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '重新解析失败')
  } finally {
    busy.value = false
  }
}

async function switchToPaste() {
  try {
    await abandonIngest(ingest.value.fileId)
  } catch {
    /* 草稿可能已被清理，不影响后续粘贴入库 */
  }
  form.value.sourceText = draft.value.text || ''
  form.value.title = draft.value.title || form.value.title
  pastePreview.value = {}
  ackReason.value = ''
  step.value = 1
  mode.value = 'paste'
}

async function doAbandon() {
  busy.value = true
  try {
    await abandonIngest(ingest.value.fileId)
    dlg.value = false
    ElMessage.info('已放弃本次上传')
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '放弃失败')
  } finally {
    busy.value = false
  }
}

async function doConfirm() {
  busy.value = true
  try {
    await saveIngestText(ingest.value.fileId, {
      text: draft.value.text,
      title: draft.value.title,
      docNo: draft.value.docNo,
      issuer: draft.value.issuer
    })
    const res = await confirmIngest(ingest.value.fileId, {
      dedupReason: ackReason.value.trim() || undefined,
      segmentOverrideReason: segmentOverrideReason.value.trim() || undefined
    })
    dlg.value = false
    ackReason.value = ''
    segmentOverrideReason.value = ''
    await loadTree()
    await loadPolicies()
    ElMessage.success(`已入库并完成分片：${res.chunks} 片`)
    router.push(`/policies/${res.policyId}`)
  } catch (e) {
    const data = e?.response?.data
    if (data?.dedup) {
      openDedup(data, 'file')
      return
    }
    ElMessage.error(data?.message || '确认入库失败')
  } finally {
    busy.value = false
  }
}

function onDialogClosed() {
  stopPolling()
  step.value = 1
  fileList.value = []
  picked.value = null
  ingest.value = {}
  draft.value = { text: '', title: '', docNo: '', issuer: '' }
  pastePreview.value = {}
  ackReason.value = ''
  segmentOverrideReason.value = ''
  resetDedup()
  pageNo.value = 1
}
async function addCategory() {
  if (!catName.value.trim()) return
  await createCategory(catName.value.trim())
  catName.value = ''
  catDlg.value = false
  await loadTree()
}
async function addLibrary() {
  if (!libForm.value.name.trim() || !libForm.value.categoryId) {
    ElMessage.warning('选择分类并填写子库名称'); return
  }
  if (libForm.value.groupCode === 'LEASE' && !libForm.value.leaseSegment) {
    ElMessage.warning('租赁子库必须选择租赁条线'); return
  }
  const lib = await createLibrary({
    ...libForm.value,
    name: libForm.value.name.trim(),
    leaseSegment: libForm.value.groupCode === 'LEASE' ? libForm.value.leaseSegment : undefined
  })
  libDlg.value = false
  libForm.value = { ...libForm.value, name: '', description: '', leaseSegment: '' }
  await loadTree()
  const category = tree.value.find(c => c.id === lib.categoryId)
  const created = category?.libraries.find(l => l.id === lib.id)
  if (category && created) pick(category, created)
}
const statusType = (s) => s === 'decomposed' ? 'success' : s === 'decomposing' ? 'primary' : 'info'
const statusText = (s) => s === 'decomposed' ? '已拆解' : s === 'decomposing' ? '拆解中' : '待拆解'
</script>

<style scoped>
.wrap { display: flex; gap: 14px; align-items: flex-start; }
.libs { width: 220px; flex: none; background: #fff; border-radius: 8px; padding: 12px; }
.lib-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.cat { margin-bottom: 12px; }
.cat-name { font-size: 12px; color: #8b99ad; margin-bottom: 6px; }
.grp-name { padding: 8px 10px; border-radius: 6px; font-size: 13px; }
.lib { display: flex; justify-content: space-between; padding: 8px 10px; border-radius: 6px; cursor: pointer; font-size: 13px; }
.lib.child { position: relative; padding-left: 26px; color: #5a6b82; }
.lib.child::before { content: ''; position: absolute; left: 14px; top: 6px; bottom: 6px; border-left: 1px solid #d5deea; }
.lib:hover { background: #f2f6fb; }
.lib.on { background: #eaf2fc; color: #2C75B8; font-weight: 700; }
.lib em { font-style: normal; color: #8b99ad; }
.main { flex: 1; min-width: 0; }
.bar { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 14px; }
.card { margin-bottom: 10px; cursor: pointer; }
.row { display: flex; align-items: center; gap: 14px; }
.fico { width: 42px; height: 42px; border-radius: 8px; background: #eaf2fc; color: #2C75B8;
  display: flex; align-items: center; justify-content: center; font-size: 19px; font-weight: 800; flex-shrink: 0; }
.meta { font-size: 12px; color: #8b99ad; margin-top: 4px; }
.up-t { font-size: 14px; color: #2b3547; margin-bottom: 6px; }
.up-d { font-size: 12px; color: #8b99ad; line-height: 1.6; }
.ingest-bar { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; }
.ingest-bar .meta { margin-top: 0; }
.ocr-box { background: #f5f9ff; border: 1px solid #e2edfb; border-radius: 6px; padding: 10px 12px; margin-bottom: 10px; }
.ocr-box .hint { margin-top: 6px; }
.ingest-main { display: flex; gap: 12px; align-items: flex-start; }
.ingest-left { flex: 1; min-width: 0; }
.ingest-right { width: 280px; flex: none; }
.preview-sum { margin-top: 12px; }
.preview-head { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; }
.preview-head .hint { margin-top: 0; }
.dup-lead { margin: 0 0 12px; line-height: 1.7; color: #3d4d63; }
.dedup-line { margin-top: 6px; line-height: 1.7; color: #3d4d63; font-size: 13px; }
.dedup-line .hint { margin-left: 8px; }
.page-img { width: 280px; height: 380px; background: #f5f7fa; border: 1px solid #e6ebf2; border-radius: 6px; }
.page-nav { display: flex; align-items: center; justify-content: space-between; margin-top: 6px; font-size: 12px; color: #8b99ad; }
.hint { font-size: 12px; color: #8b99ad; margin-top: 6px; line-height: 1.6; }
</style>
