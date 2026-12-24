package app.tellev.feature.wechat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import androidx.compose.ui.platform.LocalContext
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WX_MS_CHAT
import app.tellev.core.wechat.WX_MS_CONFESS
import app.tellev.core.wechat.WX_MS_DATE
import app.tellev.core.wechat.WX_MS_FIGHT
import app.tellev.core.wechat.WX_MS_GIFT
import app.tellev.core.wechat.WX_MS_KISS
import app.tellev.core.wechat.WX_MS_MEET
import app.tellev.core.wechat.WX_MS_NIGHT
import app.tellev.core.wechat.WX_MS_OTHER
import app.tellev.core.wechat.WX_MS_PROMISE
import app.tellev.core.wechat.WX_REL_SOURCE_STORY
import app.tellev.core.wechat.WX_REL_TRIGGER_AUTO
import app.tellev.core.wechat.WX_REL_AUTO_FLOORS
import app.tellev.core.wechat.WX_REL_AUTO_MANUAL
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WxRelLog
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxRelationship
import app.tellev.core.wechat.WxRelationshipMilestone
import app.tellev.core.wechat.WechatRelationshipOps
import app.tellev.core.wechat.body
import app.tellev.core.wechat.complete
import app.tellev.core.wechat.heart
import app.tellev.core.wechat.overall
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.widget.Toast

/**
 * 攻略进度页（单联系人）与攻略总览页。数据来自 `WechatData.relationships`，只给用户看；
 * 手动触发分析（[WechatViewModel.analyzeRelationship]），结果过时（消息数 / 正文楼层数
 * 变了）时顶部出提示条。两个页面都由 [WechatScreen] 的屏幕级 WxSlideOver 承载，
 * 不放进 tab pager。
 */

@Composable
internal fun WechatCrushPage(
    viewModel: WechatViewModel,
    data: WechatData,
    contact: WxContact,
    onBack: () -> Unit,
    onOpenPreview: () -> Unit,
) {
    val analyzing by viewModel.analyzingContactId.collectAsState()
    val floorCount by viewModel.storyFloorCount.collectAsState()
    val isAnalyzing = analyzing == contact.id
    val rel = data.relationships[contact.id]
    val chat = data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contact.id }
    val stale = rel != null && WechatRelationshipOps.isStale(rel, chat?.messages?.size ?: 0, floorCount)
    val logs = remember(data.relLogs, contact.id) {
        data.relLogs.filter { it.contactId == contact.id }.take(REL_LOGS_SHOWN)
    }

    // 穿透防护：从资料对话框关窗 + 本页滑入的同帧，落点可能正好压在「开始分析」上；
    // 进入后 400ms 内的点击直接忽略（不灰显，点了没反应）。
    val enteredAt = remember { android.os.SystemClock.uptimeMillis() }
    fun acceptClicks() = android.os.SystemClock.uptimeMillis() - enteredAt > 400L

    var menuOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(
            title = stringResource(R.string.wx_rel_title),
            subtitle = contact.displayName(),
            onBack = onBack,
            actions = {
                if (rel != null && !isAnalyzing) {
                    IconButton(onClick = { menuOpen = true }) {
                        WxIcon(WxIcMore, tint = Wx.fg0)
                    }
                }
            },
        )
        when {
            rel == null && isAnalyzing -> EmptyState(
                data = data,
                contact = contact,
                hint = stringResource(R.string.wx_rel_empty_hint),
                busy = true,
            )
            rel == null -> EmptyState(
                data = data,
                contact = contact,
                hint = stringResource(R.string.wx_rel_empty_hint),
                busy = false,
                startEnabled = true,
                onStart = { if (acceptClicks()) viewModel.analyzeRelationship(contact.id) },
            )
            else -> AnalysisBody(
                contact = contact,
                rel = rel,
                stale = stale,
                analyzing = isAnalyzing,
                logs = logs,
                onReanalyze = { if (acceptClicks()) viewModel.analyzeRelationship(contact.id) },
            )
        }
    }

    if (menuOpen) {
        WxActionSheet(
            onDismiss = { menuOpen = false },
            items = listOf(
                WxActionSheetItem(stringResource(R.string.wx_rel_reanalyze)),
                WxActionSheetItem(stringResource(R.string.wx_rel_preview)),
                WxActionSheetItem(stringResource(R.string.wx_rel_menu_clear)),
            ),
            cancelText = stringResource(R.string.wx_cancel),
            onSelectItem = { index ->
                menuOpen = false
                when (index) {
                    0 -> viewModel.analyzeRelationship(contact.id)
                    1 -> onOpenPreview()
                    2 -> confirmClear = true
                }
            },
        )
    }
    if (confirmClear) {
        WxDialog(
            onDismiss = { confirmClear = false },
            text = stringResource(R.string.wx_rel_clear_confirm, contact.displayName().ifBlank { contact.nickname }),
            confirmText = stringResource(R.string.wx_delete),
            destructive = true,
            onConfirm = {
                confirmClear = false
                viewModel.clearRelationship(contact.id)
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
}

/** 未分析的空态：说明文案 + 开始分析。有联系人就能分析（没聊天 = 初识低分），按钮始终可用。 */
@Composable
private fun EmptyState(
    data: WechatData,
    contact: WxContact,
    hint: String,
    busy: Boolean,
    startEnabled: Boolean = true,
    onStart: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        WxContactAvatar(data, contact.id, 72.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            contact.displayName().ifBlank { contact.nickname },
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.fg0,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(hint, fontSize = 14.sp, lineHeight = 21.sp, color = Wx.fg1, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Wx.heart, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.wx_rel_analyzing), fontSize = 13.sp, color = Wx.fg1)
            }
        } else if (startEnabled) {
            WxPrimaryButton(
                text = stringResource(R.string.wx_rel_start),
                onClick = onStart,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        Spacer(Modifier.height(64.dp))
    }
}

/** 有结果的整体：概览卡（环 + 身心 + 现状）、分项、纪念日、页脚、分析记录。 */
@Composable
private fun AnalysisBody(
    contact: WxContact,
    rel: WxRelationship,
    stale: Boolean,
    analyzing: Boolean,
    logs: List<WxRelLog>,
    onReanalyze: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .alpha(if (analyzing) 0.5f else 1f),
    ) {
        if (analyzing) {
            WxNoticeBar(text = stringResource(R.string.wx_rel_reanalyzing), busy = true)
        } else if (stale) {
            WxNoticeBar(
                text = stringResource(R.string.wx_rel_stale),
                actionText = stringResource(R.string.wx_rel_reanalyze),
                onAction = onReanalyze,
            )
        }
        HeroCard(rel)
        WxSectionTitle(stringResource(R.string.wx_rel_dims))
        WxCellsGroup {
            DimensionRow(stringResource(R.string.wx_rel_dim_trust), rel.trust, rel.trustNote)
            DimensionRow(stringResource(R.string.wx_rel_dim_affection), rel.affection, rel.affectionNote)
            DimensionRow(stringResource(R.string.wx_rel_dim_intimacy), rel.intimacy, rel.intimacyNote)
            DimensionRow(stringResource(R.string.wx_rel_dim_devotion), rel.devotion, rel.devotionNote, showDivider = false)
        }
        WxSectionTitle(stringResource(R.string.wx_rel_milestones))
        WxCellsGroup {
            if (rel.milestones.isEmpty()) {
                Text(
                    stringResource(R.string.wx_rel_milestones_empty),
                    fontSize = 14.sp,
                    color = Wx.fg1,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                )
            } else {
                rel.milestones.forEachIndexed { index, milestone ->
                    MilestoneRow(milestone, showLine = index != rel.milestones.lastIndex)
                }
            }
        }
        FooterBasis(rel, analyzing, onReanalyze)
        WxSectionTitle(stringResource(R.string.wx_rel_logs))
        WxCellsGroup {
            if (logs.isEmpty()) {
                Text(
                    stringResource(R.string.wx_rel_logs_empty),
                    fontSize = 14.sp,
                    color = Wx.fg1,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                )
            } else {
                logs.forEachIndexed { index, log ->
                    RelLogRow(log, showDivider = index != logs.lastIndex)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 分析记录的一行：时间 · 手动/自动 · 成功/失败 · 结果（无点击行为）。 */
@Composable
private fun RelLogRow(log: WxRelLog, showDivider: Boolean) {
    val triggerLabel = stringResource(
        if (log.trigger == WX_REL_TRIGGER_AUTO) R.string.wx_rel_log_auto else R.string.wx_rel_log_manual,
    )
    val okLabel = stringResource(if (log.ok) R.string.wx_rel_log_ok else R.string.wx_rel_log_fail)
    Column(Modifier.fillMaxWidth()) {
        Text(
            buildString {
                append(SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(log.atMillis)))
                append(" · ")
                append(triggerLabel)
                append(" · ")
                append(okLabel)
                if (log.message.isNotBlank()) {
                    append(" · ")
                    append(log.message)
                }
            },
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = if (log.ok) Wx.fg1 else Wx.red,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        )
        if (showDivider) {
            Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
        }
    }
}

/** 顶部概览卡：进度环 + 身 / 心小条 + 一句话现状。 */
@Composable
private fun HeroCard(rel: WxRelationship) {
    var summaryExpanded by remember(rel.summary) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(WxDim.DIALOG_CORNER.dp))
                .background(Wx.bg2)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WxProgressRing(rel.overall, rel.complete)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.wx_rel_progress), fontSize = 13.sp, color = Wx.fg1)
                    Spacer(Modifier.height(6.dp))
                    GaugeRow(stringResource(R.string.wx_rel_body), rel.body)
                    Spacer(Modifier.height(6.dp))
                    GaugeRow(stringResource(R.string.wx_rel_heart), rel.heart)
                }
            }
            if (rel.summary.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "「${rel.summary}」",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = Wx.fg1,
                    maxLines = if (summaryExpanded) 20 else 3,
                    modifier = Modifier.clickable { summaryExpanded = !summaryExpanded },
                )
            }
        }
    }
}

/** 进度环：heart 色圆环 + 中央百分比；已攻略加实底徽标。 */
@Composable
private fun WxProgressRing(percent: Int, complete: Boolean) {
    // Wx.* 的取色是 @Composable getter，先在组合期读出再进画布 lambda。
    val track = Wx.line
    val fill = Wx.heart
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(96.dp)) {
            val stroke = 10.dp.toPx()
            val inset = stroke / 2
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            drawArc(
                track, -90f, 360f, false,
                style = Stroke(stroke, cap = StrokeCap.Round),
                topLeft = topLeft, size = arcSize,
            )
            drawArc(
                fill, -90f, 360f * percent.coerceIn(0, 100) / 100f, false,
                style = Stroke(stroke, cap = StrokeCap.Round),
                topLeft = topLeft, size = arcSize,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${percent.coerceIn(0, 100)}%", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Wx.fg0)
            if (complete) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.wx_rel_complete_badge),
                    fontSize = 10.sp,
                    color = Color.White,
                    modifier = Modifier
                        .background(Wx.heart, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** 身 / 心的一行小条：标签 + 迷你进度条 + 分值。 */
@Composable
private fun GaugeRow(label: String, score: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = Wx.fg1)
        Spacer(Modifier.width(8.dp))
        WxRelBar(score, barWidth = 72.dp)
        Spacer(Modifier.width(8.dp))
        Text("$score", fontSize = 13.sp, color = Wx.fg0, fontWeight = FontWeight.SemiBold)
    }
}

/** 进度条：line 色轨道 + heart 色填充，圆角胶囊；barWidth 空 = 撑满整行。 */
@Composable
private fun WxRelBar(score: Int, barWidth: Dp? = null, barHeight: Dp = 6.dp, color: Color = Wx.heart) {
    val track: Modifier = if (barWidth != null) Modifier.width(barWidth) else Modifier.fillMaxWidth()
    Box(
        track
            .height(barHeight)
            .clip(RoundedCornerShape(barHeight / 2))
            .background(Wx.line),
    ) {
        Box(
            Modifier
                .fillMaxWidth(score.coerceIn(0, 100) / 100f)
                .height(barHeight)
                .clip(RoundedCornerShape(barHeight / 2))
                .background(color),
        )
    }
}

/** 分项行：标签 + 分值 + 进度条 + 一句依据。 */
@Composable
private fun DimensionRow(label: String, score: Int, note: String, showDivider: Boolean = true) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 15.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
            Text("$score", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0)
        }
        Spacer(Modifier.height(6.dp))
        WxRelBar(score, barHeight = 8.dp)
        if (note.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(note, fontSize = 12.sp, lineHeight = 17.sp, color = Wx.fg2, maxLines = 2)
        }
    }
    if (showDivider) {
        Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/** 纪念日时间线的一行：图标圆点 + 竖线，右侧时间 / 标题 / 经过 / 原话与来源。 */
@Composable
private fun MilestoneRow(milestone: WxRelationshipMilestone, showLine: Boolean) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(24.dp)) {
            Box(
                Modifier
                    .size(24.dp)
                    .background(Wx.heart.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(milestoneIcon(milestone.kind), tint = Wx.heart, modifier = Modifier.size(13.dp))
            }
            if (showLine) {
                Box(Modifier.width(1.dp).fillMaxSize().background(Wx.line))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (milestone.timeMillis > 0L) {
                Text(
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(milestone.timeMillis)),
                    fontSize = 12.sp,
                    color = Wx.fg2,
                )
            } else {
                Text(stringResource(R.string.wx_rel_ms_no_time), fontSize = 12.sp, color = Wx.fg2)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(milestoneKindLabel(milestone.kind)), fontSize = 12.sp, color = Wx.fg2)
                if (milestone.title.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(milestone.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0)
                }
            }
            if (milestone.detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(milestone.detail, fontSize = 13.sp, lineHeight = 19.sp, color = Wx.fg1)
            }
            if (milestone.quote.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "「${milestone.quote}」",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Wx.fg1,
                        maxLines = 2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Wx.bg1)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    if (milestone.source.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                if (milestone.source == WX_REL_SOURCE_STORY) R.string.wx_rel_source_story else R.string.wx_rel_source_wechat,
                            ),
                            fontSize = 11.sp,
                            color = Wx.fg3,
                        )
                    }
                }
            }
        }
    }
}

/** 页脚：材料依据 + 重新分析按钮。 */
@Composable
private fun FooterBasis(rel: WxRelationship, analyzing: Boolean, onReanalyze: () -> Unit) {
    val timeText = if (rel.analyzedAtMillis > 0L) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(rel.analyzedAtMillis))
    } else {
        "--"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp)) {
        Text(
            if (rel.storyMentionCount > 0) {
                stringResource(R.string.wx_rel_basis, timeText, rel.messageCount, rel.storyMentionCount)
            } else {
                stringResource(R.string.wx_rel_basis_no_story, timeText, rel.messageCount)
            },
            fontSize = 12.sp,
            color = Wx.fg2,
        )
        Spacer(Modifier.height(12.dp))
        WxPrimaryButton(
            text = stringResource(R.string.wx_rel_reanalyze),
            enabled = !analyzing,
            tonal = true,
            onClick = onReanalyze,
        )
        Spacer(Modifier.height(24.dp))
    }
}

// ----------------------------------------------------------------------
// 攻略总览
// ----------------------------------------------------------------------

/** 总览：所有联系人按攻略进度排一列（已分析的按进度降序，未分析的排最后）。顶栏可进
 * 选择模式：勾选（一次至多 [WechatRelationshipOps.BATCH_MAX_CONTACTS] 人）后一次请求
 * 批量分析；「过滤男性」开着时男性联系人不进列表、统计也不计入。 */
@Composable
internal fun WechatCrushOverviewPage(
    viewModel: WechatViewModel,
    data: WechatData,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val floorCount by viewModel.storyFloorCount.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val analyzingBatch by viewModel.analyzingBatch.collectAsState()
    val ctx = LocalContext.current
    // 过滤男性：开 = 男性联系人不进列表，已攻略 / 未分析的统计同样不计入。
    val contacts = data.contacts.filter { !(settings.relFilterMale && it.gender == WX_GENDER_MALE) }
    val analyzed = contacts.mapNotNull { c -> data.relationships[c.id]?.let { c to it } }
    val done = analyzed.count { it.second.complete }
    val unanalyzed = contacts.size - analyzed.size

    var selecting by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    var confirmMale by rememberSaveable { mutableStateOf(false) }
    val selectedContacts = contacts.filter { it.id in selectedIds }

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) {
            selectedIds - id
        } else if (selectedIds.size >= WechatRelationshipOps.BATCH_MAX_CONTACTS) {
            Toast.makeText(
                ctx,
                ctx.getString(R.string.wx_rel_batch_max, WechatRelationshipOps.BATCH_MAX_CONTACTS),
                Toast.LENGTH_SHORT,
            ).show()
            selectedIds
        } else {
            selectedIds + id
        }
    }

    fun startBatch() {
        viewModel.analyzeRelationshipsBatch(selectedIds)
        selecting = false
        selectedIds = emptyList()
    }

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(
            title = stringResource(R.string.wx_rel_overview_title),
            subtitle = if (contacts.isEmpty()) {
                null
            } else {
                stringResource(R.string.wx_rel_overview_summary, done, contacts.size, unanalyzed)
            },
            onBack = {
                if (selecting) {
                    selecting = false
                    selectedIds = emptyList()
                } else {
                    onBack()
                }
            },
            actions = {
                if (contacts.isNotEmpty()) {
                    WxTextButton(
                        text = stringResource(if (selecting) R.string.wx_cancel else R.string.wx_rel_select),
                        onClick = {
                            selecting = !selecting
                            selectedIds = emptyList()
                        },
                    )
                }
                if (!selecting) {
                    IconButton(onClick = onOpenSettings) {
                        WxIcon(WxIcMore, tint = Wx.fg0)
                    }
                }
            },
        )
        if (contacts.isEmpty()) {
            EmptyHint(stringResource(R.string.wx_empty_contacts))
        } else {
            val sorted = analyzed.sortedByDescending { it.second.overall }.map { it.first } +
                contacts.filter { c -> data.relationships[c.id] == null }
            Column(Modifier.fillMaxSize()) {
                if (analyzingBatch) {
                    WxNoticeBar(text = stringResource(R.string.wx_rel_batch_running), busy = true)
                }
                LazyColumn(Modifier.weight(1f)) {
                    item(key = "list") {
                        WxCellsGroup {
                            sorted.forEachIndexed { index, contact ->
                                val rel = data.relationships[contact.id]
                                val chat = data.chats.firstOrNull {
                                    it.type == WX_CHAT_SINGLE && it.contactId == contact.id
                                }
                                val stale = rel != null &&
                                    WechatRelationshipOps.isStale(rel, chat?.messages?.size ?: 0, floorCount)
                                WxCell(
                                    title = contact.displayName(),
                                    desc = when {
                                        rel != null && rel.stage.isNotBlank() -> rel.stage
                                        rel != null -> stringResource(R.string.wx_rel_progress)
                                        else -> stringResource(R.string.wx_rel_unanalyzed)
                                    },
                                    onClick = {
                                        if (selecting && !analyzingBatch) toggle(contact.id) else onOpen(contact.id)
                                    },
                                    leading = {
                                        if (selecting) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                SelectionCircle(contact.id in selectedIds)
                                                Spacer(Modifier.width(8.dp))
                                                WxContactAvatar(data, contact.id, 40.dp)
                                            }
                                        } else {
                                            WxContactAvatar(data, contact.id, 40.dp)
                                        }
                                    },
                                    trailing = {
                                        if (!selecting) {
                                            if (rel != null) {
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        WxIcon(WxIcLikeFilled, tint = Wx.heart, modifier = Modifier.size(12.dp))
                                                        Spacer(Modifier.width(3.dp))
                                                        Text(
                                                            "${rel.overall}%",
                                                            fontSize = 15.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (stale) Wx.orange else Wx.fg0,
                                                        )
                                                    }
                                                    Spacer(Modifier.height(4.dp))
                                                    WxRelBar(rel.overall, barWidth = 56.dp)
                                                }
                                            } else {
                                                Text("—", fontSize = 15.sp, color = Wx.fg2)
                                            }
                                        }
                                    },
                                    showDivider = index != sorted.lastIndex,
                                    dividerInset = 16.dp + 40.dp + 12.dp,
                                )
                            }
                        }
                    }
                    item(key = "tail") { Spacer(Modifier.height(24.dp)) }
                }
                if (selecting) {
                    Column(Modifier.fillMaxWidth().background(Wx.bg0).padding(horizontal = 16.dp, vertical = 12.dp)) {
                        WxPrimaryButton(
                            text = stringResource(R.string.wx_rel_batch_analyze, selectedIds.size),
                            enabled = selectedIds.isNotEmpty() && !analyzingBatch,
                            onClick = {
                                // 勾选中含男性时先提醒：攻略维度按「攻略对象」设计，确认了才发。
                                if (selectedContacts.any { it.gender == WX_GENDER_MALE }) {
                                    confirmMale = true
                                } else {
                                    startBatch()
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (confirmMale) {
        WxDialog(
            onDismiss = { confirmMale = false },
            text = stringResource(
                R.string.wx_rel_batch_male_confirm,
                selectedContacts.filter { it.gender == WX_GENDER_MALE }.joinToString("、") { it.displayName() },
            ),
            confirmText = stringResource(R.string.wx_rel_batch_analyze_confirm),
            onConfirm = {
                confirmMale = false
                startBatch()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
}

/** 选择模式的勾选圈：空心灰圈；选中 = brand 实底白勾。 */
@Composable
private fun SelectionCircle(selected: Boolean) {
    val border = Wx.fg3
    val fill = Wx.brand
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(20.dp)) {
            if (selected) {
                drawCircle(fill)
                val stroke = 2.dp.toPx()
                val w = size.width
                val h = size.height
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.24f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.70f)
                    lineTo(w * 0.78f, h * 0.32f)
                }
                drawPath(
                    path,
                    Color.White,
                    style = Stroke(stroke, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
                )
            } else {
                drawCircle(border, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

// ----------------------------------------------------------------------
// 上下文预览（⋯ 菜单 → 推入子页）
// ----------------------------------------------------------------------

/** 详情页 ⋯ → 上下文预览：三段材料（正文 / 世界书 / 微信内容），预览 = 实际发出的内容。 */
@Composable
internal fun WechatRelPreviewPage(
    contactName: String,
    loading: Boolean,
    preview: WechatComms.RelationshipPreview?,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(
            title = stringResource(R.string.wx_rel_preview),
            subtitle = contactName,
            onBack = onBack,
        )
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Wx.heart, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            }
            preview == null -> EmptyHint(stringResource(R.string.wx_rel_error_no_chat))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                item(key = "story") { PreviewSection(stringResource(R.string.wx_rel_preview_story), preview.story) }
                item(key = "world") { PreviewSection(stringResource(R.string.wx_rel_preview_world), preview.world) }
                item(key = "wechat") { PreviewSection(stringResource(R.string.wx_rel_preview_wechat), preview.wechat) }
                item(key = "tail") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun PreviewSection(title: String, text: String) {
    WxSectionTitle(
        title + " · " + stringResource(R.string.wx_rel_preview_chars, text.length),
    )
    WxCellsGroup {
        Text(
            text.ifBlank { "—" },
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = Wx.fg1,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

// ----------------------------------------------------------------------
// 攻略分析设置（总览 ⋯ → 推入子页）
// ----------------------------------------------------------------------

/** 设置页展示的分析记录条数（存档里最多 [WechatRelationshipOps.LOG_LIMIT] 条）。 */
private const val REL_LOGS_SHOWN = 20

/** 总览页 ⋯ → 攻略分析设置：自动分析、各段注入量、分析温度、纪念日全量替换。即改即存。 */
@Composable
internal fun WechatRelSettingsPage(
    viewModel: WechatViewModel,
    settings: WechatSettings,
    onBack: () -> Unit,
) {
    val toast = rememberSavedToast()
    var autoMode by rememberSaveable { mutableStateOf(settings.relAutoMode) }
    var autoFloors by rememberSaveable { mutableStateOf(settings.relAutoFloors.toString()) }
    var chatLimit by rememberSaveable { mutableStateOf(settings.relChatLimit.toString()) }
    var groupLimit by rememberSaveable { mutableStateOf(settings.relGroupLimit.toString()) }
    var momentsLimit by rememberSaveable { mutableStateOf(settings.relMomentsLimit.toString()) }
    var temperature by rememberSaveable { mutableStateOf(settings.relTemperature.toString()) }
    var fullReplace by rememberSaveable { mutableStateOf(settings.relMilestoneFullReplace) }
    var filterMale by rememberSaveable { mutableStateOf(settings.relFilterMale) }
    var modeSheet by rememberSaveable { mutableStateOf(false) }

    DebouncedAutoSaveEffect(
        values = { listOf(autoMode, autoFloors, chatLimit, groupLimit, momentsLimit, temperature) },
        save = {
            val latest = viewModel.settings.value
            viewModel.saveSettings(
                latest.copy(
                    relAutoMode = if (autoMode == WX_REL_AUTO_FLOORS) WX_REL_AUTO_FLOORS else WX_REL_AUTO_MANUAL,
                    relAutoFloors = autoFloors.toIntOrNull()?.coerceIn(1, 500) ?: latest.relAutoFloors,
                    relChatLimit = chatLimit.toIntOrNull()?.coerceIn(1, 1000) ?: latest.relChatLimit,
                    relGroupLimit = groupLimit.toIntOrNull()?.coerceIn(1, 1000) ?: latest.relGroupLimit,
                    relMomentsLimit = momentsLimit.toIntOrNull()?.coerceIn(0, 200) ?: latest.relMomentsLimit,
                    relTemperature = temperature.toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: latest.relTemperature,
                ),
            )
        },
    )

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(title = stringResource(R.string.wx_rel_settings_title), onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.wx_rel_follow_story_hint),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            WxSectionTitle(stringResource(R.string.wx_rel_auto_mode))
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { modeSheet = true }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(stringResource(R.string.wx_rel_auto_mode), fontSize = 17.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
                    Text(
                        if (autoMode == WX_REL_AUTO_FLOORS) {
                            stringResource(R.string.wx_rel_auto_floors_value, autoFloors.toIntOrNull() ?: settings.relAutoFloors)
                        } else {
                            stringResource(R.string.wx_rel_auto_manual)
                        },
                        fontSize = 15.sp,
                        color = Wx.fg1,
                    )
                }
            }
            if (autoMode == WX_REL_AUTO_FLOORS) {
                WxTextField(
                    autoFloors, { autoFloors = it.filter(Char::isDigit).take(3) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_rel_auto_floors_hint),
                    fontSize = 13.sp,
                    color = Wx.fg2,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            WxSectionTitle(stringResource(R.string.wx_rel_chat_limit))
            WxTextField(
                chatLimit, { chatLimit = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            WxSectionTitle(stringResource(R.string.wx_rel_group_limit))
            WxTextField(
                groupLimit, { groupLimit = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            WxSectionTitle(stringResource(R.string.wx_rel_moments_limit))
            WxTextField(
                momentsLimit, { momentsLimit = it.filter(Char::isDigit).take(3) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            WxSectionTitle(stringResource(R.string.wx_rel_temperature))
            WxTextField(
                temperature, { temperature = it.filter { c -> c.isDigit() || c == '.' }.take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            WxSectionTitle(stringResource(R.string.wx_rel_milestone_replace))
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.wx_rel_milestone_replace), fontSize = 17.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
                    Switch(checked = fullReplace, onCheckedChange = {
                        fullReplace = it
                        viewModel.saveSettings(viewModel.settings.value.copy(relMilestoneFullReplace = it))
                        toast()
                    })
                }
            }
            Text(
                stringResource(R.string.wx_rel_milestone_replace_hint),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            WxSectionTitle(stringResource(R.string.wx_rel_filter_male))
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.wx_rel_filter_male), fontSize = 17.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
                    Switch(checked = filterMale, onCheckedChange = {
                        filterMale = it
                        viewModel.saveSettings(viewModel.settings.value.copy(relFilterMale = it))
                        toast()
                    })
                }
            }
            Text(
                stringResource(R.string.wx_rel_filter_male_hint),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }

    if (modeSheet) {
        WxActionSheet(
            onDismiss = { modeSheet = false },
            items = listOf(
                WxActionSheetItem(stringResource(R.string.wx_rel_auto_manual), selected = autoMode != WX_REL_AUTO_FLOORS),
                WxActionSheetItem(
                    stringResource(R.string.wx_rel_auto_floors),
                    note = stringResource(R.string.wx_rel_auto_floors_hint),
                    selected = autoMode == WX_REL_AUTO_FLOORS,
                ),
            ),
            cancelText = stringResource(R.string.wx_cancel),
            onSelectItem = { index ->
                modeSheet = false
                autoMode = if (index == 1) WX_REL_AUTO_FLOORS else WX_REL_AUTO_MANUAL
            },
        )
    }
}

// ----------------------------------------------------------------------
// 小工具
// ----------------------------------------------------------------------

/** 里程碑 kind → 图标（只决定时间线上的圆点画什么）。 */
private fun milestoneIcon(kind: String): WxIconData = when (kind) {
    WX_MS_MEET -> WxIcLocation
    WX_MS_CHAT -> WxIcComment
    WX_MS_DATE -> WxIcTime
    WX_MS_GIFT -> WxIcTransfer
    WX_MS_KISS, WX_MS_NIGHT -> WxIcLikeFilled
    WX_MS_CONFESS -> WxIcInner
    WX_MS_FIGHT -> WxIcClose
    WX_MS_PROMISE -> WxIcLink
    else -> WxIcNote
}

/** 里程碑 kind → 词条（kind 的中文名）。 */
private fun milestoneKindLabel(kind: String): Int = when (kind) {
    WX_MS_MEET -> R.string.wx_rel_ms_meet
    WX_MS_CHAT -> R.string.wx_rel_ms_chat
    WX_MS_DATE -> R.string.wx_rel_ms_date
    WX_MS_GIFT -> R.string.wx_rel_ms_gift
    WX_MS_KISS -> R.string.wx_rel_ms_kiss
    WX_MS_NIGHT -> R.string.wx_rel_ms_night
    WX_MS_CONFESS -> R.string.wx_rel_ms_confess
    WX_MS_FIGHT -> R.string.wx_rel_ms_fight
    WX_MS_PROMISE -> R.string.wx_rel_ms_promise
    else -> R.string.wx_rel_ms_other
}
