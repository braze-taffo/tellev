package app.tellev.feature.wechat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * 双列滚轮弹层（微信设置里的「朋友圈记录时间范围」）：天一列（首位「不限」= -1）、小时一列。
 * 选了「不限」时小时列变灰；确认时把 (-1, 0) 回调出去，调用方直接落 [WechatSettings]。
 * 选中项带淡底色带，滚轮停下时正对中带；点某一项等于把它滚到中带。
 *
 * 滚轮的实现：列表前后各垫 [WHEEL_PAD] 个空行、fling 吸附到行首，于是停下时
 * firstVisibleItemIndex 正好等于选中项的下标（中带 = 第 3 行）。
 */
@Composable
internal fun WxTimeWheelDialog(
    title: String,
    /** 当前天数：-1 = 不限，0–30。 */
    days: Int,
    /** 当前小时：0–23。 */
    hours: Int,
    unlimited: String,
    dayLabel: (Int) -> String,
    hourLabel: (Int) -> String,
    done: String,
    onConfirm: (days: Int, hours: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val dayItems = listOf(unlimited) + (0..WX_WHEEL_MAX_DAYS).map(dayLabel)
    val hourItems = (0..23).map(hourLabel)
    var dayIdx by rememberSaveable { mutableIntStateOf(if (days < 0) 0 else days + 1) }
    var hourIdx by rememberSaveable { mutableIntStateOf(hours) }
    val unlimitedSelected = dayIdx == 0
    WxDialog(
        onDismiss = onDismiss,
        title = title,
        confirmText = done,
        onConfirm = {
            onConfirm(
                if (dayIdx == 0) -1 else dayIdx - 1,
                if (dayIdx == 0) 0 else hourIdx,
            )
        },
        content = {
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                WxWheelColumn(
                    items = dayItems,
                    selectedIndex = dayIdx,
                    onSelect = { dayIdx = it },
                    modifier = Modifier.weight(1f),
                )
                WxWheelColumn(
                    items = hourItems,
                    selectedIndex = hourIdx,
                    onSelect = { hourIdx = it },
                    enabled = !unlimitedSelected,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    )
}

/**
 * 双列滚轮时间选择（小时 0–23、分钟 0–59）：微信手动设置时间弹窗用，替代 Material 时钟表盘，
 * 上下滚动选时和分，点条目也可直接滚到位。
 */
@Composable
internal fun WxClockWheelDialog(
    title: String,
    hour: Int,
    minute: Int,
    hourLabel: String,
    minuteLabel: String,
    done: String,
    cancel: String,
    onConfirm: (hour: Int, minute: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var hourIdx by rememberSaveable { mutableIntStateOf(hour.coerceIn(0, 23)) }
    var minuteIdx by rememberSaveable { mutableIntStateOf(minute.coerceIn(0, 59)) }
    val hourItems = (0..23).map { it.toString().padStart(2, '0') }
    val minuteItems = (0..59).map { it.toString().padStart(2, '0') }
    WxDialog(
        onDismiss = onDismiss,
        title = title,
        confirmText = done,
        dismissText = cancel,
        onConfirm = { onConfirm(hourIdx, minuteIdx) },
        content = {
            Column {
                Spacer(Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        hourLabel, fontSize = 12.sp, color = Wx.fg2,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    Text(
                        minuteLabel, fontSize = 12.sp, color = Wx.fg2,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WxWheelColumn(
                        items = hourItems,
                        selectedIndex = hourIdx,
                        onSelect = { hourIdx = it },
                        modifier = Modifier.weight(1f),
                    )
                    WxWheelColumn(
                        items = minuteItems,
                        selectedIndex = minuteIdx,
                        onSelect = { minuteIdx = it },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    )
}

/** 滚轮的一列：单列条目选择器，滚动吸附、点选即滚到位。 */
@Composable
private fun WxWheelColumn(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = selectedIndex.coerceIn(0, items.lastIndex),
    )
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .drop(1)
            .collect { idx -> onSelect(idx.coerceIn(0, items.lastIndex)) }
    }
    Box(modifier.height(WHEEL_ITEM_DP.dp * WHEEL_VISIBLE)) {
        // 中带：淡底色标出当前选中的那一行（第 3 行，上下各垫 WHEEL_PAD 个空行）。
        // 画在列表下面，文字叠在带上。
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(WHEEL_ITEM_DP.dp)
                .background(Wx.bg1),
        )
        LazyColumn(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items.size + 2 * WHEEL_PAD) { p ->
                val itemIndex = p - WHEEL_PAD
                Box(
                    modifier = Modifier
                        .height(WHEEL_ITEM_DP.dp)
                        .fillMaxWidth()
                        .clickable(enabled = enabled && itemIndex in items.indices) {
                            scope.launch { listState.scrollToItem(itemIndex) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (itemIndex in items.indices) {
                        val selected = itemIndex == selectedIndex
                        Text(
                            items[itemIndex],
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                !enabled -> Wx.fg2
                                selected -> Wx.fg0
                                else -> Wx.fg1
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 滚轮一行的高度（dp）。 */
private const val WHEEL_ITEM_DP = 40

/** 可见行数（奇数，中带居中）。 */
private const val WHEEL_VISIBLE = 5

/** 中带在第 3 行：列表前后各垫这么多空行，吸附后 firstVisibleItemIndex 即选中项。 */
private const val WHEEL_PAD = 2

/** 天数滚轮的上限（「不限」之外最多回到多少天前）。 */
internal const val WX_WHEEL_MAX_DAYS = 30
