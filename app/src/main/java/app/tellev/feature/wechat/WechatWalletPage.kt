package app.tellev.feature.wechat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_WALLET_IN
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatWalletOps
import app.tellev.feature.wechat.WechatViewModel.WalletField

/**
 * 钱包页（「我」→ 钱包）：「我」的资产档案——零钱 / 总资产 / 负债（可手改）+ AI 初始化 +
 * 收支明细。零钱不落盘：由 [WechatWalletOps] 从初始基数和记账起点之后的红包 / 转账推导，
 * 删消息、改楼层时间都会自动反映。设计见 docs/WECHAT_PLUS_WALLET_DESIGN.md。
 */
@Composable
internal fun WechatWalletPage(viewModel: WechatViewModel, data: WechatData, onBack: () -> Unit) {
    val initializing by viewModel.initializingWallet.collectAsState()
    val wallet = data.wallet
    val balance = WechatWalletOps.balanceCents(data)
    // 手改金额的对话框：field 存 WalletField.name（rememberSaveable 存 enum 不稳）。
    var editField by rememberSaveable { mutableStateOf<String?>(null) }
    var editAmount by rememberSaveable { mutableStateOf("") }
    var reinitConfirm by rememberSaveable { mutableStateOf(false) }

    // WxSubPage 自带滚动列，这里直接铺内容，不能再套 verticalScroll（嵌套会崩）。
    WechatSubPage(stringResource(R.string.wx_wallet_title), onBack) {
        Column(Modifier.fillMaxWidth()) {
            // 资产卡：微信「钱包」的绿卡。点三个数字进入手改（未初始化时只有零钱一行提示）。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .shadow(2.dp, RoundedCornerShape(12.dp))
                    .background(
                        Brush.verticalGradient(listOf(Wx.brand.copy(alpha = 0.85f), Wx.brand)),
                        RoundedCornerShape(12.dp),
                    )
                    .padding(20.dp),
            ) {
                Column {
                    Text(
                        stringResource(R.string.wx_wallet_balance),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = wallet != null) {
                                editField = WalletField.BALANCE.name
                                editAmount = ""
                            }
                            .padding(vertical = 2.dp),
                    ) {
                        Text(
                            if (wallet != null) {
                                WechatWalletOps.format(balance ?: 0L)
                            } else {
                                // 短文案：大字号下长句会折行撑破卡片。
                                stringResource(R.string.wx_wallet_entry_uninit)
                            },
                            color = Color.White,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (wallet != null) {
                            Spacer(Modifier.width(8.dp))
                            WxIcon(WxIcPencil, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
                        }
                    }
                    if (wallet != null) {
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            walletFieldColumn(
                                label = stringResource(R.string.wx_wallet_total_assets),
                                // 推导值：非现金部分 + 当前零钱，随每笔收付联动（手改总额在
                                // editWallet 里重锚定）。推导不出时退回静态存储值。
                                value = WechatWalletOps.format(
                                    WechatWalletOps.totalAssetsCents(data) ?: wallet.totalAssetsCents,
                                ),
                                onClick = {
                                    editField = WalletField.ASSETS.name
                                    editAmount = ""
                                },
                            )
                            walletFieldColumn(
                                label = stringResource(R.string.wx_wallet_debt),
                                value = WechatWalletOps.format(wallet.debtCents),
                                onClick = {
                                    editField = WalletField.DEBT.name
                                    editAmount = ""
                                },
                            )
                        }
                        if (wallet.summary.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                wallet.summary,
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }
            if (wallet != null) {
                Text(
                    stringResource(R.string.wx_wallet_manual_note),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = Wx.fg2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            // AI 初始化 / 重新初始化：生成中按钮灰掉 + 转圈行。
            WxPrimaryButton(
                text = stringResource(if (wallet == null) R.string.wx_wallet_init else R.string.wx_wallet_reinit),
                enabled = !initializing,
                tonal = wallet != null,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (wallet == null) viewModel.initializeWallet() else reinitConfirm = true
            }
            if (initializing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Wx.brand)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.wx_wallet_init_running), fontSize = 13.sp, color = Wx.fg1)
                }
            }
            Spacer(Modifier.height(8.dp))

            WxSectionTitle(
                stringResource(R.string.wx_wallet_ledger),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (wallet == null) {
                Text(
                    stringResource(R.string.wx_wallet_empty),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = Wx.fg2,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                val rows = remember(wallet, data.chats, data.wallet) { ledgerRows(data) }
                if (rows.isEmpty()) {
                    Text(
                        stringResource(R.string.wx_wallet_empty),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = Wx.fg2,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    WxCellsGroup {
                        rows.forEachIndexed { index, row -> WxLedgerRow(row, showDivider = index < rows.lastIndex) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // 重新初始化的确认：整体替换档案，之后的红包 / 转账记录保留。
    if (reinitConfirm) {
        WxDialog(
            onDismiss = { reinitConfirm = false },
            text = stringResource(R.string.wx_wallet_reinit_confirm),
            confirmText = stringResource(R.string.wx_wallet_reinit),
            onConfirm = {
                reinitConfirm = false
                viewModel.initializeWallet()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    // 手改金额：零钱改的是基数，另两项直接写（VM 里校验）。
    editField?.let { name ->
        val field = WalletField.valueOf(name)
        WxDialog(
            onDismiss = { editField = null },
            title = stringResource(
                R.string.wx_wallet_edit_title,
                stringResource(
                    when (field) {
                        WalletField.BALANCE -> R.string.wx_wallet_balance
                        WalletField.ASSETS -> R.string.wx_wallet_total_assets
                        WalletField.DEBT -> R.string.wx_wallet_debt
                    },
                ),
            ),
            content = {
                WxTextField(
                    editAmount, { editAmount = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "0.00",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            },
            confirmText = stringResource(R.string.wx_save),
            onConfirm = {
                viewModel.editWallet(field, editAmount)
                editField = null
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
}

/** 资产卡里总资产 / 负债的一栏（可点改）。 */
@Composable
private fun walletFieldColumn(label: String, value: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        Text(label, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** 明细行的图标类别（色板取色是 Composable，行里存类别，画的时候再取色）。 */
private enum class WalletRowTone { REDPACKET, TRANSFER, HISTORY }

/** 收支明细的一行。 */
private data class WalletLedgerRow(
    val timeMillis: Long,
    val icon: WxIconData,
    val tone: WalletRowTone,
    val title: String,
    val counterparty: String,
    /** 「¥66.66」（不带符号，符号按方向画）。 */
    val amount: String,
    /** true 已计账（收入绿 / 支出黑），false 灰（待领取 / 已退还）。 */
    val booked: Boolean,
    val incoming: Boolean,
)

/** 全部明细行：消息推导 + AI 初始化的历史，时间倒序、无时间的排最后。 */
private fun ledgerRows(data: WechatData): List<WalletLedgerRow> {
    val rows = mutableListOf<WalletLedgerRow>()
    for (chat in data.chats) {
        for (msg in chat.messages) {
            val entry = WechatWalletOps.entryOf(data, chat, msg) ?: continue
            val title = UiStrings.get(
                when {
                    entry.type == WX_MSG_REDPACKET && entry.incoming && entry.booked -> S.wx_wallet_in_redpacket
                    entry.type == WX_MSG_REDPACKET && entry.incoming && entry.state == "pending" -> S.wx_wallet_pending_redpacket
                    entry.type == WX_MSG_REDPACKET -> S.wx_wallet_out_redpacket
                    entry.type == WX_MSG_TRANSFER && entry.incoming && entry.booked -> S.wx_wallet_in_transfer
                    entry.type == WX_MSG_TRANSFER && entry.incoming && entry.state == "returned" -> S.wx_wallet_returned_transfer
                    entry.type == WX_MSG_TRANSFER && entry.incoming -> S.wx_wallet_pending_transfer
                    entry.counterparty.isNotBlank() && msg.targetName.isNotBlank() -> S.wx_wallet_out_transfer_to
                    else -> S.wx_wallet_out_transfer
                },
                *if (entry.type == WX_MSG_TRANSFER && !entry.incoming && msg.targetName.isNotBlank()) {
                    arrayOf(msg.targetName)
                } else {
                    emptyArray()
                },
            )
            rows += WalletLedgerRow(
                timeMillis = entry.timeMillis,
                icon = if (entry.type == WX_MSG_REDPACKET) WxIcRedpacket else WxIcTransfer,
                tone = if (entry.type == WX_MSG_REDPACKET) WalletRowTone.REDPACKET else WalletRowTone.TRANSFER,
                title = title,
                counterparty = entry.counterparty,
                amount = WechatWalletOps.format(entry.cents),
                booked = entry.booked,
                incoming = entry.incoming,
            )
        }
    }
    // AI 初始化补的历史（「初始」）：展示，不动零钱。
    for (history in data.wallet?.history.orEmpty()) {
        rows += WalletLedgerRow(
            timeMillis = history.timeMillis,
            icon = WxIcWallet,
            tone = WalletRowTone.HISTORY,
            title = history.title,
            counterparty = history.counterparty,
            amount = WechatWalletOps.format(history.cents),
            booked = false,
            incoming = history.direction == WX_WALLET_IN,
        )
    }
    return rows.sortedWith(compareBy<WalletLedgerRow> { it.timeMillis == 0L }.thenByDescending { it.timeMillis })
}

/** 明细行：图标 + 事由 / 对方，右侧 ±金额与时间。 */
@Composable
private fun WxLedgerRow(row: WalletLedgerRow, showDivider: Boolean) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            WxIcon(
                row.icon,
                contentDescription = null,
                tint = when (row.tone) {
                    WalletRowTone.REDPACKET -> Wx.red
                    WalletRowTone.TRANSFER -> Wx.orange
                    WalletRowTone.HISTORY -> Wx.green
                },
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(row.title, fontSize = 16.sp, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.counterparty.isNotBlank()) {
                    Text(row.counterparty, fontSize = 12.sp, color = Wx.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    (if (row.incoming) "+" else "−") + row.amount,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = when {
                        !row.booked -> Wx.fg2
                        row.incoming -> Wx.brand
                        else -> Wx.fg0
                    },
                )
                Text(
                    if (row.timeMillis > 0L) formatPhoneClock(row.timeMillis) else UiStrings.get(S.wx_wallet_no_time),
                    fontSize = 11.sp,
                    color = Wx.fg2,
                )
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Wx.line),
            )
        }
    }
}
