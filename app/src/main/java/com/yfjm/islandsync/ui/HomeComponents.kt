package com.yfjm.islandsync.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 底部胶囊导航：一个椭圆，中间竖着切两刀 → 同步 | 连接 | 设置
 * 两套主题共用这个组件，颜色可以通过参数换。
 * position 是连续页码（0..2），跟随内容滑动实时移动滑块；
 * 底栏本身也可以横向拖动，松手吸附到最近一页，点击仍然生效。
 */
@Composable
fun BottomPill(
    position: Float,
    onSelect: (Int) -> Unit,
    onScrub: (Float) -> Unit = {},
    modifier: Modifier = Modifier,
    trackColor: Color,
    activeColor: Color,
    inactiveText: Color,
    activeText: Color,
) {
    // 拖动底栏时的本地位置：手指移动时滑块立即跟手；同时通过 onScrub 驱动 pager，让页面内容一起滑动。
    var dragPos by remember { mutableStateOf<Float?>(null) }
    var settling by remember { mutableStateOf(false) }
    val shownPosition = (dragPos ?: position).coerceIn(0f, 2f)
    val latestPosition by rememberUpdatedState(position)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestScrub by rememberUpdatedState(onScrub)
    LaunchedEffect(position, dragPos) {
        val target = dragPos
        if (settling && target != null && abs(position - target) < 0.02f) {
            dragPos = null
            settling = false
        }
    }
    val clickSelect: (Int) -> Unit = { index ->
        dragPos = null
        settling = false
        onSelect(index)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 30.dp, vertical = 16.dp)
            .height(56.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(trackColor)
            .padding(4.dp),
    ) {
        val cellWidth = maxWidth / 3
        val stepPx = with(LocalDensity.current) { cellWidth.toPx() }
        val indicatorOffset = cellWidth * shownPosition
        val activeIndex = shownPosition.roundToInt().coerceIn(0, 2)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(stepPx) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragPos = latestPosition.coerceIn(0f, 2f)
                            settling = false
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val base = dragPos ?: latestPosition
                            val next = (base + dragAmount / stepPx).coerceIn(0f, 2f)
                            dragPos = next
                            latestScrub(next)
                        },
                        onDragEnd = {
                            val target = (dragPos ?: latestPosition).roundToInt().coerceIn(0, 2)
                            val current = latestPosition.roundToInt().coerceIn(0, 2)
                            if (target == current) {
                                dragPos = null
                                settling = false
                            } else {
                                settling = true
                            }
                            latestSelect(target)
                        },
                        onDragCancel = {
                            dragPos = null
                            settling = false
                        },
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(cellWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(percent = 50))
                    .background(activeColor),
            )
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PillCell(
                    label = "同步",
                    active = activeIndex == 0,
                    activeText = activeText,
                    inactiveText = inactiveText,
                    modifier = Modifier.weight(1f),
                ) { clickSelect(0) }
                PillCell(
                    label = "连接",
                    active = activeIndex == 1,
                    activeText = activeText,
                    inactiveText = inactiveText,
                    modifier = Modifier.weight(1f),
                ) { clickSelect(1) }
                PillCell(
                    label = "设置",
                    active = activeIndex == 2,
                    activeText = activeText,
                    inactiveText = inactiveText,
                    modifier = Modifier.weight(1f),
                ) { clickSelect(2) }
            }
        }
    }
}

@Composable
private fun PillCell(
    label: String,
    active: Boolean,
    activeText: Color,
    inactiveText: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val textColor by animateColorAsState(
        targetValue = if (active) activeText else inactiveText,
        animationSpec = tween(durationMillis = 200),
        label = "pillTextColor",
    )
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 15.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/**
 * 三页横向分页：左右滑动切换同步/连接/设置，底部胶囊同步选中态。
 * pageContent 收到页码 0/1/2；bottomBar 收到当前页和切页回调。
 */
@Composable
fun SwipeHomePager(
    modifier: Modifier = Modifier,
    bottomBar: @Composable (
        position: Float,
        onSelect: (Int) -> Unit,
        onScrub: (Float) -> Unit,
    ) -> Unit,
    pageContent: @Composable (Int) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val position by remember {
        derivedStateOf { pagerState.currentPage + pagerState.currentPageOffsetFraction }
    }
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f),
        ) { page -> pageContent(page) }
        bottomBar(
            position.coerceIn(0f, 2f),
            { index -> scope.launch { pagerState.animateScrollToPage(index) } },
            { target ->
                // 底栏拖动时直接同步 pager 的连续位置，页面内容跟着手指走。
                // PagerState.scrollToPage 的 pageOffsetFraction 只接受 -0.5..0.5，
                // 所以用“最近的整页 + 有符号偏移”表示连续位置。
                val page = target.roundToInt().coerceIn(0, 2)
                val fraction = (target - page).coerceIn(-0.5f, 0.5f)
                scope.launch { pagerState.scrollToPage(page, fraction) }
            },
        )
    }
}
